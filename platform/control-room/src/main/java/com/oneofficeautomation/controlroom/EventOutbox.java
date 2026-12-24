package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.sdk.JsonLite;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static com.oneofficeautomation.controlroom.ControlRoom.*;

/**
 * The event outbox (manage review PL8): every delivery of an event to a subscription is a row in event_outbox, written
 * before it is sent, so nothing is lost when the in-memory queue is full or the server stops. A node claims a due row
 * (status sending, with a time after which another node may take it back), sends it, writes the attempt to
 * event_delivery_attempts, and then marks it delivered, due again after the back-off, or failed. Failed deliveries can be
 * sent again on request. While a subscription is turned off or paused its rows wait. The leader's clock gives back claims
 * of a node that stopped, and removes delivered and failed rows after Settings events_delivery_log_days.
 * <p>
 * An event that did not fit in the in-memory queue is written as one fan-out row (subscription "*"); the sender turns it
 * into the per-subscription rows.
 */
final class EventOutbox {
    static final int BATCH = 50, MAX_INFLIGHT = 200, MAX_DATA = 99_000;
    static final long CLAIM_MS = 120_000, IDLE_STOP_MS = 60_000;
    /** The statuses the deliveries list filters on; "pending" includes those being sent now. */
    static final List<String> STATUSES = List.of("pending", "delivered", "failed");

    private final ControlRoom cr;
    private final Db db;
    private final EventSubscriptions events;
    private final AtomicInteger inflight = new AtomicInteger();
    private final Object wake = new Object();
    private volatile boolean kicked;
    private Thread loop;
    private volatile long cleanedAt;

    EventOutbox(ControlRoom cr, EventSubscriptions events) { this.cr = cr; this.db = cr.db; this.events = events; }

    private String node() { return cr.cluster == null ? "node" : cr.cluster.nodeId; }

    // ---------- in ----------

    /** One row per subscription the event goes to (its data already completed by the dispatcher). */
    void add(EventSubscriptions.Event e, List<EventSubscriptions.Sub> subs) {
        if (subs.isEmpty()) return;
        String data = dataJson(e.data());
        Instant now = now();
        for (EventSubscriptions.Sub s : subs)
            db.update("INSERT INTO event_outbox (id, event_id, sub_id, event_type, event_time, data, status, attempts, round_tries, next_try, created) VALUES (?,?,?,?,?,?,'pending',0,0,?,?)",
                id("evd"), e.id(), s.id(), e.type(), e.time(), data, now, now);
        kick();
    }

    /** An event the in-memory queue had no room for: kept as one row, turned into deliveries by the sender. */
    void addRaw(EventSubscriptions.Event e) {
        Instant now = now();
        db.update("INSERT INTO event_outbox (id, event_id, sub_id, event_type, event_time, data, status, attempts, round_tries, next_try, created) VALUES (?,?,'*',?,?,?,'fanout',0,0,?,?)",
            id("evd"), e.id(), e.type(), e.time(), dataJson(e.data()), now, now);
        kick();
    }

    /** The event's data as JSON, cut to fit the column: run log lines are halved until it fits, else only the short values stay. */
    static String dataJson(Map<String, Object> d) {
        String s = JsonLite.write(d);
        if (s.length() <= MAX_DATA) return s;
        Map<String, Object> m = new LinkedHashMap<>(d);
        if (m.get("lines") instanceof List<?> l) {
            List<Object> keep = new ArrayList<>(l);
            while (!keep.isEmpty()) {
                keep = new ArrayList<>(keep.subList(0, keep.size() / 2));
                m.put("lines", keep);
                m.put("truncated", true);
                s = JsonLite.write(m);
                if (s.length() <= MAX_DATA) return s;
            }
        }
        Map<String, Object> small = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : d.entrySet())
            if (e.getValue() instanceof Number || e.getValue() instanceof Boolean || (e.getValue() instanceof String v && v.length() <= 500)) small.put(e.getKey(), e.getValue());
        small.put("truncated", true);
        return JsonLite.write(small);
    }

    // ---------- the sender ----------

    /** Wakes the sender (starting it when it is not running). */
    void kick() {
        kicked = true;
        synchronized (this) {
            if (loop == null) {
                Thread t = new Thread(this::run, "ooa-events-outbox" + (cr.tenant == null ? "" : "-" + cr.tenant));
                t.setDaemon(true);
                loop = t;
                t.start();
            }
        }
        synchronized (wake) { wake.notifyAll(); }
    }

    private void run() {
        long idleSince = System.currentTimeMillis();
        while (true) {
            int n = 0;
            try { n = fanOut() + claimAndSend(); } catch (RuntimeException ignored) { /* the database is away: tried again */ }
            long t = System.currentTimeMillis(), due;
            try { due = n > 0 ? 0 : nextDueMs(); } catch (RuntimeException e) { due = Long.MAX_VALUE; }
            boolean busy = n > 0 || due != Long.MAX_VALUE || inflight.get() > 0;
            if (busy) idleSince = t;
            else if (t - idleSince > IDLE_STOP_MS) {
                synchronized (this) { if (!kicked) { loop = null; return; } }
            }
            synchronized (wake) {
                try { if (!kicked && n < BATCH) wake.wait(Math.max(20, Math.min(due, 2000))); }
                catch (InterruptedException e) { synchronized (this) { loop = null; } return; }
                kicked = false;
            }
        }
    }

    /** Milliseconds until the next delivery is due (0: now), or Long.MAX_VALUE when none waits. */
    long nextDueMs() {
        Map<String, Object> f = db.one("SELECT COUNT(*) AS n FROM event_outbox WHERE status = 'fanout'");
        if (((Number) f.get("n")).longValue() > 0) return 0;
        Map<String, Object> r = db.one("SELECT MIN(o.next_try) AS t FROM event_outbox o JOIN event_subscriptions s ON s.id = o.sub_id WHERE o.status = 'pending' "
            + "AND s.enabled = TRUE AND s.paused_at IS NULL");
        if (r == null || r.get("t") == null) return Long.MAX_VALUE;
        return Math.max(0, Instant.parse(String.valueOf(r.get("t"))).toEpochMilli() - System.currentTimeMillis());
    }

    /** Turns fan-out rows into one delivery per subscription that takes the event. */
    @SuppressWarnings("unchecked")
    int fanOut() {
        int n = 0;
        for (Map<String, Object> r : db.query("SELECT id, event_id, event_type, event_time, data FROM event_outbox WHERE status = 'fanout' ORDER BY created LIMIT 50")) {
            String id = (String) r.get("id");
            if (db.update("UPDATE event_outbox SET status = 'fanning', claimed_by = ?, claimed_until = ? WHERE id = ? AND status = 'fanout'", node(), now().plusMillis(CLAIM_MS), id) != 1) continue;
            Object data = r.get("data") == null ? null : JsonLite.parse(String.valueOf(r.get("data")));
            EventSubscriptions.Event e = new EventSubscriptions.Event((String) r.get("event_id"), (String) r.get("event_type"), (String) r.get("event_time"),
                data instanceof Map<?, ?> m ? new LinkedHashMap<>((Map<String, Object>) m) : new LinkedHashMap<>());
            events.dispatch(e);
            db.update("DELETE FROM event_outbox WHERE id = ?", id);
            n++;
        }
        return n;
    }

    /** Claims the deliveries that are due (subscription on and not paused) and hands them to the senders. */
    int claimAndSend() {
        if (inflight.get() >= MAX_INFLIGHT) return 0;
        int n = 0;
        for (Map<String, Object> r : db.query("SELECT o.id FROM event_outbox o JOIN event_subscriptions s ON s.id = o.sub_id WHERE o.status = 'pending' AND o.next_try <= ? "
                + "AND s.enabled = TRUE AND s.paused_at IS NULL ORDER BY o.next_try LIMIT 50", now())) {
            String id = (String) r.get("id");
            if (db.update("UPDATE event_outbox SET status = 'sending', claimed_by = ?, claimed_until = ? WHERE id = ? AND status = 'pending'", node(), now().plusMillis(CLAIM_MS), id) != 1) continue;
            inflight.incrementAndGet();
            n++;
            try { events.senders.execute(() -> sendOne(id)); }
            catch (RuntimeException e) { inflight.decrementAndGet(); release(id, 5_000); }
        }
        return n;
    }

    private void release(String id, long afterMs) {
        try { db.update("UPDATE event_outbox SET status = 'pending', claimed_by = NULL, claimed_until = NULL, next_try = ? WHERE id = ? AND status = 'sending'", now().plusMillis(afterMs), id); }
        catch (RuntimeException ignored) { /* the leader gives the claim back later */ }
    }

    /** One attempt of one claimed delivery, written to the attempts log, then delivered, due again, or failed. */
    @SuppressWarnings("unchecked")
    void sendOne(String id) {
        try {
            Map<String, Object> r = db.one("SELECT * FROM event_outbox WHERE id = ?", id);
            if (r == null || !"sending".equals(r.get("status"))) return;
            String subId = (String) r.get("sub_id");
            EventSubscriptions.Sub s = events.current(subId);
            if (s == null) { release(id, 5_000); return; }   // turned off or its secret cannot be read: it waits
            Object data = r.get("data") == null ? null : JsonLite.parse(String.valueOf(r.get("data")));
            EventSubscriptions.Event e = new EventSubscriptions.Event((String) r.get("event_id"), (String) r.get("event_type"), (String) r.get("event_time"),
                data instanceof Map<?, ?> m ? new LinkedHashMap<>((Map<String, Object>) m) : new LinkedHashMap<>());
            long t0 = System.currentTimeMillis();
            EventSubscriptions.Outcome o = events.send(s, e);
            int ms = (int) Math.min(Integer.MAX_VALUE, System.currentTimeMillis() - t0);
            int attempts = ((Number) r.get("attempts")).intValue() + 1, tries = ((Number) r.get("round_tries")).intValue() + 1;
            String status = o.ok() || o.status() != 0 ? String.valueOf(o.status()) : "error";
            String error = cut(o.error());
            db.update("INSERT INTO event_delivery_attempts (id, delivery_id, at, status, error, duration_ms, node) VALUES (?,?,?,?,?,?,?)", id("eva"), id, now(), status, error, ms, node());
            long[] backoff = events.backoffMs;
            if (o.ok()) {
                db.update("UPDATE event_outbox SET status = 'delivered', attempts = ?, round_tries = ?, last_status = ?, last_error = NULL, delivered_at = ?, claimed_by = NULL, claimed_until = NULL WHERE id = ?",
                    attempts, tries, status, now(), id);
                events.deliveredOne(subId, status);
            } else if (o.retry() && tries <= backoff.length) {
                db.update("UPDATE event_outbox SET status = 'pending', attempts = ?, round_tries = ?, last_status = ?, last_error = ?, next_try = ?, claimed_by = NULL, claimed_until = NULL WHERE id = ?",
                    attempts, tries, status, error, now().plusMillis(backoff[tries - 1]), id);
            } else {
                db.update("UPDATE event_outbox SET status = 'failed', attempts = ?, round_tries = ?, last_status = ?, last_error = ?, claimed_by = NULL, claimed_until = NULL WHERE id = ?",
                    attempts, tries, status, error, id);
                events.failedOne(subId, status, o.error() + (tries > 1 ? " (after " + tries + " attempts)" : ""));
            }
        } catch (RuntimeException x) {
            release(id, 5_000);
        } finally {
            inflight.decrementAndGet();
            kick();
        }
    }

    private static String cut(String s) { return s == null ? null : s.length() > 990 ? s.substring(0, 990) : s; }

    /** Deliveries still to be sent (waiting, being sent, or between attempts) for subscriptions that are on and not paused, and fan-out rows. */
    long waiting() {
        Map<String, Object> a = db.one("SELECT COUNT(*) AS n FROM event_outbox o JOIN event_subscriptions s ON s.id = o.sub_id WHERE o.status IN ('pending', 'sending') "
            + "AND s.enabled = TRUE AND s.paused_at IS NULL");
        Map<String, Object> b = db.one("SELECT COUNT(*) AS n FROM event_outbox WHERE status IN ('fanout', 'fanning')");
        return ((Number) a.get("n")).longValue() + ((Number) b.get("n")).longValue();
    }

    /**
     * The leader's clock: claims older than their time go back (a node stopped while sending), delivered and failed rows
     * older than Settings events_delivery_log_days go (once an hour), and the sender starts when deliveries wait (after a restart).
     */
    void maintain() {
        Instant now = now();
        db.update("UPDATE event_outbox SET status = 'pending', claimed_by = NULL, claimed_until = NULL WHERE status = 'sending' AND claimed_until < ?", now);
        db.update("UPDATE event_outbox SET status = 'fanout', claimed_by = NULL, claimed_until = NULL WHERE status = 'fanning' AND claimed_until < ?", now);
        if (System.currentTimeMillis() - cleanedAt > 3_600_000) {
            cleanedAt = System.currentTimeMillis();
            int days = Math.max(1, cr.platform.intSetting("events_delivery_log_days"));
            Instant before = now.minusSeconds(days * 86_400L);
            db.update("DELETE FROM event_delivery_attempts WHERE delivery_id IN (SELECT id FROM event_outbox WHERE status IN ('delivered', 'failed') AND created < ?)", before);
            db.update("DELETE FROM event_outbox WHERE status IN ('delivered', 'failed') AND created < ?", before);
        }
        if (waiting() > 0) kick();
    }

    /** A subscription is deleted: its deliveries and their attempts go with it. */
    void forget(String subId) {
        db.update("DELETE FROM event_delivery_attempts WHERE delivery_id IN (SELECT id FROM event_outbox WHERE sub_id = ?)", subId);
        db.update("DELETE FROM event_outbox WHERE sub_id = ?", subId);
    }
}
