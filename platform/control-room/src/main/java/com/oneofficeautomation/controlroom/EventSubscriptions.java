package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static com.oneofficeautomation.controlroom.ControlRoom.*;

/**
 * Event subscriptions (gap G38; webhooks, a SIEM or log platform fed with run logs): One CommandCenter posts
 * its events, as they happen, to the addresses administrators subscribe (Manage > Event subscriptions).
 * <p>
 * Each event is one JSON POST with an event id (for de-duplication), its type, time and node, and data. With the json
 * format the body is signed: X-OOA-Signature is "sha256=" and the HMAC-SHA256, in hex, of the X-OOA-Timestamp value, a
 * dot and the body, keyed with the subscription's secret. With the splunk format the body is in the shape Splunk's HTTP
 * Event Collector takes and the secret is the collector token (Authorization: Splunk). Delivery runs on its own threads,
 * so it never holds up a run or a request. Each delivery is kept in the outbox table first (EventOutbox, manage review
 * PL8), so none is lost when the in-memory queue is full or the server stops; one node claims and sends it. A failed
 * delivery is tried again after 2 s, 10 s, 30 s and 2 min (HTTP 408, 429, 5xx or no answer; other answers are final),
 * each attempt is logged, failed ones can be sent again, and a subscription whose deliveries fail
 * events_pause_after_failures times in a row is paused with an alert.
 * <p>
 * Addresses are https:// unless Settings events_allow_http is on, and must be public internet addresses unless Settings
 * events_internal_allow lists the host or its address range, or events_allow_private allows every private address (a SaaS
 * tenant's are always public only). The address is checked again before every attempt, and the connection goes to the
 * address that was checked (PinnedHttp, PL7), so a name that answers differently a moment later (DNS rebinding) cannot
 * send the event elsewhere. Redirects are not followed.
 */
public final class EventSubscriptions {
    /** Every event type, in the order the console lists them. */
    public static final List<String> TYPES = List.of(
        "run.queued", "run.started", "run.finished", "run.failed", "run.paused", "run.resumed", "run.log",
        "queue.item_added", "queue.item_started", "queue.item_finished", "queue.item_abandoned",
        "runner.online", "runner.offline", "runner.restarted", "alert.raised", "alert.cleared", "audit.entry");
    static final List<String> FORMATS = List.of("json", "splunk");
    static final int INBOX = 5000;

    private final ControlRoom cr;
    private final Db db;
    /** The waits before the second, third... attempt (tests shorten them). */
    volatile long[] backoffMs = { 2_000, 10_000, 30_000, 120_000 };
    private final ArrayBlockingQueue<Event> inbox = new ArrayBlockingQueue<>(INBOX);
    final ScheduledThreadPoolExecutor senders;
    /** Events taken from the in-memory queue and not yet in the outbox. */
    private final AtomicInteger dispatching = new AtomicInteger();
    /** The deliveries kept in the database (PL8). */
    final EventOutbox outbox;
    /** Looks host names up (tests give names that answer as they choose). */
    interface Resolver { InetAddress[] resolve(String host) throws UnknownHostException; }
    volatile Resolver resolver = InetAddress::getAllByName;
    final AtomicLong delivered = new AtomicLong(), failed = new AtomicLong(), dropped = new AtomicLong();
    private final Map<String, Stats> stats = new ConcurrentHashMap<>();
    private volatile List<Sub> subs;
    private volatile long subsAt;
    private volatile Thread dispatcher;
    /** Trace export (Phase 4.11): each finished run's trace to an OpenTelemetry collector, set on the same page. */
    public final TraceExport traces;
    /** The runners seen online at the leader's last look (null until its first look, which only takes note). */
    private Set<String> online;

    record Event(String id, String type, String time, Map<String, Object> data) { }
    record Sub(String id, String name, String url, List<String> events, String format, String secret, List<String> filters) { }
    static final class Stats { final AtomicLong delivered = new AtomicLong(), failed = new AtomicLong(), dropped = new AtomicLong(); volatile long written; volatile boolean failing; }

    EventSubscriptions(ControlRoom cr) {
        this.cr = cr;
        this.db = cr.db;
        senders = new ScheduledThreadPoolExecutor(4, r -> { Thread t = new Thread(r, "ooa-events-send"); t.setDaemon(true); return t; });
        senders.setRemoveOnCancelPolicy(true);
        traces = new TraceExport(cr);
        outbox = new EventOutbox(cr, this);
    }

    // ===================== events in =====================

    /** True when an enabled subscription takes this type (cheap: a copy of the subscriptions kept for 5 seconds). */
    public boolean wanted(String type) {
        for (Sub s : subscriptions()) if (matches(s.events(), type)) return true;
        return false;
    }

    /** Tells the modules (ModuleContext.onEvent), then queues the event for the subscriptions that take it; never fails and never waits. */
    public void emit(String type, Map<String, Object> data) {
        try {
            if (cr.modules != null) cr.modules.event(type, data);
            if (!wanted(type)) return;
            Event e = new Event(id("evt"), type, now().toString(), new LinkedHashMap<>(data));
            if (!inbox.offer(e)) {
                // no room in memory: kept in the outbox as it is, and sent to its subscriptions from there (PL8)
                try { outbox.addRaw(e); } catch (RuntimeException x) { dropped.incrementAndGet(); }
                return;
            }
            startDispatcher();
        } catch (RuntimeException ignored) { /* events never fail the work they describe */ }
    }

    /**
     * An audit entry was written: audit.entry, and the run events the audit trail already records (queued, finished,
     * failed, paused, resumed). Called inside the audit's transaction, so it only queues.
     */
    void onAudit(Map<String, Object> entry) {
        String action = String.valueOf(entry.get("action")), id = entry.get("object_id") == null ? null : String.valueOf(entry.get("object_id"));
        Map<String, Object> a = new LinkedHashMap<>(entry);
        if ("run".equals(entry.get("object_type")) && id != null) a.put("run_id", id);
        if ("bot".equals(entry.get("object_type")) && id != null) a.put("bot_path", id);
        emit("audit.entry", a);
        if (!"run".equals(entry.get("object_type")) || id == null) return;
        switch (action) {
            case "run.start" -> emit("run.queued", Map.of("run_id", id, "requested_by", String.valueOf(entry.get("actor"))));
            case "run.pause" -> emit("run.paused", Map.of("run_id", id, "by", String.valueOf(entry.get("actor"))));
            case "run.resume" -> emit("run.resumed", Map.of("run_id", id, "by", String.valueOf(entry.get("actor"))));
            case "run.finish", "run.lost" -> {
                traces.runEnded(id);   // Phase 4.11: its trace to the OpenTelemetry collector, when trace export is on
                String status = action.equals("run.lost") ? "failed" : statusOf(entry.get("details"));
                Map<String, Object> d = new LinkedHashMap<>(Map.of("run_id", id, "status", status));
                if (action.equals("run.lost")) d.put("error_code", "AGENT.LOST");
                emit("run.finished", d);
                if (status.equals("failed")) emit("run.failed", d);
            }
            default -> { }
        }
    }

    private static String statusOf(Object details) {
        try { if (JsonLite.parse(String.valueOf(details)) instanceof Map<?, ?> m && m.get("status") != null) return String.valueOf(m.get("status")); }
        catch (RuntimeException ignored) { }
        return "failed";
    }

    /**
     * The leader's look at the runners (every clock tick): runner.offline for those that stopped reporting. The first
     * look only takes note, so a node that just became leader does not announce every runner.
     */
    synchronized void checkRunners() {
        Set<String> now = new HashSet<>();
        Map<String, String> names = new HashMap<>();
        for (Map<String, Object> d : db.query("SELECT id, name FROM devices WHERE enabled = TRUE AND last_seen > ?", ControlRoom.now().minus(ControlRoom.ONLINE))) {
            now.add((String) d.get("id")); names.put((String) d.get("id"), (String) d.get("name"));
        }
        Set<String> before = online;
        online = now;
        if (before == null) return;
        for (String id : before) if (!now.contains(id)) {
            Map<String, Object> d = db.one("SELECT name, last_seen FROM devices WHERE id = ?", id);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("runner_id", id); m.put("name", d == null ? null : d.get("name")); m.put("last_seen", d == null || d.get("last_seen") == null ? null : String.valueOf(d.get("last_seen")));
            emit("runner.offline", m);
        }
        try { outbox.maintain(); } catch (RuntimeException ignored) { /* the next tick */ }
    }

    private void startDispatcher() {
        if (dispatcher != null) return;
        synchronized (this) {
            if (dispatcher != null) return;
            Thread t = new Thread(this::dispatchLoop, "ooa-events" + (cr.tenant == null ? "" : "-" + cr.tenant));
            t.setDaemon(true);
            t.start();
            dispatcher = t;
        }
    }

    private void dispatchLoop() {
        while (true) {
            Event e;
            try { e = inbox.take(); dispatching.incrementAndGet(); } catch (InterruptedException x) { return; }
            try { dispatch(e); } catch (RuntimeException ignored) { dropped.incrementAndGet(); /* one bad event never stops the others */ }
            finally { dispatching.decrementAndGet(); }
        }
    }

    /** Adds what the filters and the receiver need (the agent's path of a run or work item), then keeps one delivery per subscription in the outbox. */
    void dispatch(Event e) {
        enrich(e.data());
        Object bot = e.data().get("bot_path");
        List<Sub> to = new ArrayList<>();
        for (Sub s : subscriptions())
            if (matches(s.events(), e.type()) && passes(s.filters(), bot == null ? null : String.valueOf(bot))) to.add(s);
        outbox.add(e, to);
    }

    private void enrich(Map<String, Object> d) {
        if (d.get("run_id") != null && d.get("bot_path") == null) {
            Map<String, Object> r = db.one("SELECT bot_path, device_id, requested_by, source, status, duration_ms FROM runs WHERE id = ?", String.valueOf(d.get("run_id")));
            if (r != null) {
                d.put("bot_path", r.get("bot_path"));
                d.putIfAbsent("runner_id", r.get("device_id"));
                d.putIfAbsent("requested_by", r.get("requested_by"));
                d.putIfAbsent("source", r.get("source"));
                if (r.get("duration_ms") != null) d.putIfAbsent("duration_ms", ((Number) r.get("duration_ms")).longValue());
            }
        }
        if (d.get("queue_id") != null && d.get("queue") == null) {
            Map<String, Object> q = db.one("SELECT name, bot_path FROM queues WHERE id = ?", String.valueOf(d.get("queue_id")));
            if (q != null) { d.put("queue", q.get("name")); d.putIfAbsent("bot_path", q.get("bot_path")); }
        }
    }

    static boolean matches(List<String> events, String type) {
        for (String p : events) if (p.equals(type) || p.equals("*") || (p.endsWith("*") && type.startsWith(p.substring(0, p.length() - 1)))) return true;
        return false;
    }

    /** Folder or agent path prefixes; an event that names no agent (a runner, most audit entries) always passes. */
    static boolean passes(List<String> filters, String bot) {
        if (filters.isEmpty() || bot == null) return true;
        String b = bot.toLowerCase(Locale.ROOT);
        for (String f : filters) if (b.startsWith(f.toLowerCase(Locale.ROOT))) return true;
        return false;
    }

    // ===================== delivery =====================

    Sub current(String subId) {
        for (Sub s : subscriptions()) if (s.id().equals(subId)) return s;
        return null;
    }

    /** A delivery succeeded (EventOutbox): the counters, and the subscription's last answer. */
    void deliveredOne(String subId, String status) {
        Stats st = stats.computeIfAbsent(subId, k -> new Stats());
        delivered.incrementAndGet(); st.delivered.incrementAndGet();
        record(subId, st, true, status, null);
    }

    /** A delivery failed for good (EventOutbox): the counters, the last answer, and the pause after too many in a row. */
    void failedOne(String subId, String status, String error) {
        Stats st = stats.computeIfAbsent(subId, k -> new Stats());
        failed.incrementAndGet(); st.failed.incrementAndGet();
        record(subId, st, false, status, error);
        pauseIfFailing(subId);
    }

    /**
     * Pauses a subscription whose deliveries failed Settings events_pause_after_failures times in a row (0: never): its
     * deliveries wait until an administrator resumes it, an alert is raised and the audit trail says why.
     */
    void pauseIfFailing(String subId) {
        int limit = cr.platform.intSetting("events_pause_after_failures");
        if (limit <= 0) return;
        Map<String, Object> r = db.one("SELECT name, failures, last_error, paused_at FROM event_subscriptions WHERE id = ?", subId);
        if (r == null || r.get("paused_at") != null || ((Number) r.get("failures")).intValue() < limit) return;
        String reason = "Paused after " + r.get("failures") + " deliveries failed in a row" + (r.get("last_error") == null ? "" : ": " + r.get("last_error"));
        if (reason.length() > 490) reason = reason.substring(0, 490);
        if (db.update("UPDATE event_subscriptions SET paused_at = ?, paused_reason = ? WHERE id = ? AND paused_at IS NULL", now(), reason, subId) != 1) return;
        changed();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("name", r.get("name")); details.put("failures", r.get("failures")); details.put("last_error", r.get("last_error"));
        cr.audit.record("system", "events.subscription_pause", "event_subscription", subId, details, "failed", null);
        Map<String, Object> alert = new LinkedHashMap<>();
        alert.put("rule", "Event subscription paused"); alert.put("subject", String.valueOf(r.get("name"))); alert.put("severity", "critical");
        alert.put("kind", "event_subscription"); alert.put("subscription_id", subId);
        alert.put("message", "The event subscription " + r.get("name") + " was paused: " + r.get("failures") + " deliveries failed in a row. "
            + "Its events wait. Check the receiver, then resume it in Manage > Event subscriptions.");
        alert.put("link", "#/event-subscriptions");
        emit("alert.raised", alert);
    }

    record Outcome(boolean ok, int status, boolean retry, String error) { }

    /** Sends one event once, to the address that was checked, and says how it went. */
    Outcome send(Sub s, Event e) {
        List<InetAddress> to;
        try { to = checkedAddresses(s.url()); }
        catch (OoaException x) { return new Outcome(false, 0, false, x.getMessage()); }
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("id", e.id()); envelope.put("type", e.type()); envelope.put("time", e.time()); envelope.put("node", cr.cluster.nodeId);
        if (cr.tenant != null) envelope.put("tenant", cr.tenant);
        envelope.put("data", e.data());
        String ts = String.valueOf(Instant.now().getEpochSecond());
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json"); headers.put("User-Agent", "OOA-Events/1");
        headers.put("X-OOA-Event", e.type()); headers.put("X-OOA-Event-Id", e.id()); headers.put("X-OOA-Timestamp", ts);
        String body;
        if ("splunk".equals(s.format())) {
            body = splunk(envelope, e, Instant.parse(e.time()));
            if (s.secret() != null) headers.put("Authorization", "Splunk " + s.secret());
        } else {
            body = JsonLite.write(envelope);
            if (s.secret() != null) headers.put("X-OOA-Signature", "sha256=" + sign(s.secret(), ts, body));
        }
        try {
            int c = PinnedHttp.post(URI.create(s.url().trim()), to, headers, body.getBytes(StandardCharsets.UTF_8), 10_000, 15_000);
            if (c / 100 == 2) return new Outcome(true, c, false, null);
            return new Outcome(false, c, c == 408 || c == 429 || c >= 500, "The receiver answered HTTP " + c);
        } catch (IOException | RuntimeException x) {
            return new Outcome(false, 0, true, "No answer: " + com.oneofficeautomation.sdk.NetErrors.reason(x, null));
        }
    }

    /** Splunk's collector takes several events in one body: a run's log lines each become one event. */
    @SuppressWarnings("unchecked")
    private String splunk(Map<String, Object> envelope, Event e, Instant time) {
        StringBuilder sb = new StringBuilder();
        if (e.type().equals("run.log") && e.data().get("lines") instanceof List<?> lines) {
            for (Object line : lines) {
                Map<String, Object> one = new LinkedHashMap<>(envelope);
                Map<String, Object> d = new LinkedHashMap<>(e.data());
                d.remove("lines");
                d.put("line", line);
                one.put("data", d);
                sb.append(hec(one, time));
            }
            if (sb.length() > 0) return sb.toString();
        }
        return hec(envelope, time);
    }

    private String hec(Map<String, Object> event, Instant time) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("time", time.toEpochMilli() / 1000.0);
        m.put("host", cr.cluster.nodeId);
        m.put("source", "ooa-command-center");
        m.put("sourcetype", "ooa:event");
        m.put("event", event);
        return JsonLite.write(m);
    }

    /** The signature a receiver checks: HMAC-SHA256 of "timestamp.body" with the secret, in lower-case hex. */
    public static String sign(String secret, String timestamp, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception x) { throw new IllegalStateException(x); }
    }

    /** Writes how delivery goes: every failure, and a success when it ends failures or 5 seconds after the last write. */
    private void record(String subId, Stats st, boolean ok, String status, String error) {
        long t = System.currentTimeMillis();
        try {
            if (ok) {
                if (!st.failing && t - st.written < 5000) {
                    // failures count in a row: another node's failures end with this success too
                    db.update("UPDATE event_subscriptions SET failures = 0 WHERE id = ? AND failures > 0", subId);
                    return;
                }
                db.update("UPDATE event_subscriptions SET last_status = ?, last_error = NULL, last_delivery = ?, failures = 0 WHERE id = ?", status, now(), subId);
            } else {
                String err = error == null ? null : error.length() > 990 ? error.substring(0, 990) : error;
                db.update("UPDATE event_subscriptions SET last_status = ?, last_error = ?, last_delivery = ?, failures = failures + 1 WHERE id = ?", status, err, now(), subId);
            }
            st.failing = !ok;
            st.written = t;
        } catch (RuntimeException ignored) { /* the counters in memory still say it */ }
    }

    /** Events waiting to be sent (queued, in the outbox, or between attempts), for the metrics. */
    int pending() {
        long kept;
        try { kept = outbox.waiting(); } catch (RuntimeException e) { kept = 0; }
        return (int) Math.min(Integer.MAX_VALUE, inbox.size() + dispatching.get() + kept);
    }

    // ===================== addresses =====================

    /** The outbound rules: https unless Settings allows http; public addresses unless Settings allows the host or private ones. */
    void checkAddress(String url) { checkedAddresses(url); }

    /**
     * Checks the address and returns the addresses its host name answers with, every one of them allowed; the event is
     * then sent to one of these (PL7), never to what the name answers a moment later. Private, local and link-local
     * addresses need Settings events_internal_allow to list the host name (link-local excepted) or the address range, or
     * events_allow_private (every private address). A SaaS tenant's receivers are public only.
     */
    List<InetAddress> checkedAddresses(String url) {
        String u = url == null ? "" : url.trim();
        boolean allowHttp = cr.platform.intSetting("events_allow_http") == 1;
        if (!u.matches("(?i)https://[^\\s/?#]+[^\\s]*") && !(allowHttp && u.matches("(?i)http://[^\\s/?#]+[^\\s]*")))
            throw new OoaException("CR.BAD_INPUT", allowHttp ? "The address starts with https:// or http://" : "The address starts with https://",
                "Plain http:// is allowed only when Settings (E-mail, proxy and SIEM > Event subscriptions) allows it (test systems)");
        if (u.length() > 1000) throw new OoaException("CR.BAD_INPUT", "The address is longer than 1000 characters", "Use a shorter receiver address.");
        if (cr.tenant != null) NetGuard.check(cr, u, "The event receiver");
        boolean all = cr.tenant == null && cr.platform.intSetting("events_allow_private") == 1;
        InternalAllow allow = cr.tenant == null ? InternalAllow.parse(String.valueOf(cr.platform.setting("events_internal_allow"))) : InternalAllow.NONE;
        String host = NetGuard.hostOf(u);
        if (host.isEmpty()) throw blocked(host);
        if (!all && (host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".internal")) && !allow.names(host)) throw blocked(host);
        InetAddress[] found;
        try { found = resolver.resolve(host); }
        catch (UnknownHostException x) { throw new OoaException("CR.BAD_INPUT", "The name " + host + " is not known", "Check the receiver address for typing errors, and that this server's DNS can find it."); }
        if (found == null || found.length == 0) throw new OoaException("CR.BAD_INPUT", "The name " + host + " is not known", "Check the receiver address for typing errors, and that this server's DNS can find it.");
        if (!all) for (InetAddress a : found) if (!NetGuard.isPublic(a) && !allow.allows(host, a)) throw blocked(host);
        return List.of(found);
    }

    private static OoaException blocked(String host) {
        return new OoaException("EVENTS.ADDRESS_BLOCKED", "The event receiver at " + (host.isEmpty() ? "(no address)" : host) + " is not a public internet address",
            "Events go to public addresses only. To send them inside your own network, add the host name or its address range to Settings > E-mail, proxy and SIEM > "
                + "Receivers allowed in your network.");
    }

    /**
     * Settings events_internal_allow (PL7): the receivers inside your own network that events may go to. Host names
     * (exact, or *.example.com for every name under it) allow the addresses that name answers with, except link-local
     * ones (cloud metadata); addresses and CIDR ranges (10.20.0.0/16, fd00::/8) allow those addresses for any name.
     * Separated by commas, spaces or new lines; at most 200.
     */
    static final class InternalAllow {
        static final InternalAllow NONE = new InternalAllow(List.of(), null);
        private final List<String> hosts;
        private final IpAllowList ranges;

        private InternalAllow(List<String> hosts, IpAllowList ranges) { this.hosts = hosts; this.ranges = ranges; }

        static InternalAllow parse(String text) {
            List<String> hosts = new ArrayList<>();
            StringBuilder ips = new StringBuilder();
            int n = 0;
            for (String raw : String.valueOf(text == null ? "" : text).split("[,;\\s]+")) {
                String e = raw.trim().toLowerCase(Locale.ROOT);
                if (e.isEmpty() || e.equals("null")) continue;
                if (++n > 200) throw new OoaException("CR.BAD_INPUT", "The receivers allowed in your network are at most 200 entries", "Use address ranges (CIDR) or *.domain names to cover several.");
                if (e.contains(":") || e.matches("\\d{1,3}(\\.\\d{1,3}){3}(/\\d{1,3})?")) { ips.append(e).append(' '); continue; }
                if (!e.matches("(\\*\\.)?[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*"))
                    throw new OoaException("CR.BAD_INPUT", "'" + raw.trim() + "' is not a host name, *.domain, address or CIDR range",
                        "Examples: siem.corp.example.com, *.corp.example.com, 10.20.0.0/16");
                hosts.add(e);
            }
            return new InternalAllow(List.copyOf(hosts), IpAllowList.parse(ips.toString()));
        }

        /** Whether the host name itself is listed. */
        boolean names(String host) {
            for (String h : hosts) if (h.startsWith("*.") ? host.endsWith(h.substring(1)) : host.equals(h)) return true;
            return false;
        }

        /** Whether the private address a, which host answered with, is allowed. */
        boolean allows(String host, InetAddress a) {
            if (ranges != null && !ranges.isEmpty() && ranges.allows(a.getHostAddress())) return true;
            return names(host) && !a.isLinkLocalAddress() && !a.isAnyLocalAddress() && !a.isMulticastAddress();
        }
    }

    // ===================== subscriptions (Manage > Event subscriptions) =====================

    /** The enabled subscriptions, with their secrets decrypted, kept for 5 seconds (a change on this node clears the copy). */
    List<Sub> subscriptions() {
        List<Sub> c = subs;
        if (c != null && System.currentTimeMillis() - subsAt < 5000) return c;
        List<Sub> out = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT id, name, url, events, format, secret, filters FROM event_subscriptions WHERE enabled = TRUE")) {
            String id = (String) r.get("id"), secret = null;
            try { if (r.get("secret") instanceof String s && !s.isEmpty()) secret = cr.vault.decrypt(s, "event-subscription:" + id); }
            catch (RuntimeException e) { continue; }   // a secret this vault cannot open: nothing is sent unsigned
            out.add(new Sub(id, (String) r.get("name"), (String) r.get("url"), csv(r.get("events")), (String) r.get("format"), secret, csv(r.get("filters"))));
        }
        subs = List.copyOf(out);
        subsAt = System.currentTimeMillis();
        return subs;
    }

    private void changed() { subs = null; }

    public Map<String, Object> list(User by) {
        cr.require(by, "events.manage", "manage event subscriptions");
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Map<String, Object>> counts = new HashMap<>();
        for (Map<String, Object> c : db.query("SELECT sub_id, status, COUNT(*) AS n FROM event_outbox GROUP BY sub_id, status")) {
            String st = String.valueOf(c.get("status"));
            counts.computeIfAbsent((String) c.get("sub_id"), k -> new LinkedHashMap<>(Map.of("waiting", 0L, "failed", 0L)))
                .merge(st.equals("failed") ? "failed" : st.equals("delivered") ? "delivered" : "waiting", ((Number) c.get("n")).longValue(), (x, y) -> (Long) x + (Long) y);
        }
        for (Map<String, Object> r : db.query("SELECT * FROM event_subscriptions ORDER BY name")) {
            Map<String, Object> v = view(r);
            v.put("deliveries", counts.getOrDefault((String) r.get("id"), Map.of("waiting", 0L, "failed", 0L)));
            out.add(v);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("subscriptions", out);
        m.put("types", TYPES);
        m.put("allow_http", cr.platform.intSetting("events_allow_http") == 1);
        m.put("allow_private", cr.platform.intSetting("events_allow_private") == 1);
        m.put("allow_internal", String.valueOf(cr.platform.setting("events_internal_allow")).trim());
        m.put("pause_after_failures", cr.platform.intSetting("events_pause_after_failures"));
        m.put("metrics_token", cr.metrics.tokenSet());
        m.put("node", cr.cluster.nodeId);
        return m;
    }

    private Map<String, Object> view(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (String k : List.of("id", "name", "url", "format", "enabled", "last_status", "last_error", "last_delivery", "failures", "created", "created_by", "paused_at", "paused_reason")) m.put(k, r.get(k));
        m.put("events", csv(r.get("events")));
        m.put("filters", csv(r.get("filters")));
        m.put("has_secret", r.get("secret") != null);
        Stats st = stats.get((String) r.get("id"));
        m.put("this_node", Map.of("delivered", st == null ? 0 : st.delivered.get(), "failed", st == null ? 0 : st.failed.get(), "dropped", st == null ? 0 : st.dropped.get()));
        return m;
    }

    /**
     * Creates (id null) or changes a subscription: name, url, events, format (json, splunk), filters, enabled, secret.
     * A new json subscription without a secret gets one made here; it is in the answer this once ("secret"). With
     * rotate_secret true a new one is made the same way. A splunk subscription needs the collector token as its secret.
     */
    public Map<String, Object> save(User by, String id, Map<String, Object> b, String ip) {
        cr.require(by, "events.manage", "manage event subscriptions");
        Map<String, Object> old = id == null ? null : db.one("SELECT * FROM event_subscriptions WHERE id = ?", id);
        if (id != null && old == null) throw notFound("Event subscription");
        String name = text(b, old, "name", 120);
        if (name.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Give the subscription a name");
        String url = text(b, old, "url", 1000);
        checkAddress(url);
        List<String> events = b.containsKey("events") ? list(b.get("events")) : csv(old.get("events"));
        if (events.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Choose at least one event", "Event types: " + String.join(", ", TYPES));
        for (String e : events) if (!e.equals("*") && TYPES.stream().noneMatch(t -> matches(List.of(e), t)))
            throw new OoaException("CR.BAD_INPUT", "Unknown event type '" + e + "'", "Event types: " + String.join(", ", TYPES) + " (a type may end in *, for example queue.item_*)");
        String format = text(b, old, "format", 20);
        if (format.isEmpty()) format = "json";
        if (!FORMATS.contains(format)) throw new OoaException("CR.BAD_INPUT", "The format is json or splunk");
        List<String> filters = b.containsKey("filters") ? list(b.get("filters")) : old == null ? List.of() : csv(old.get("filters"));
        for (String f : filters) if (!f.matches("[/" + com.oneofficeautomation.controlroom.repository.RepoNames.NAME_CHARS + "]{1,200}")) throw new OoaException("CR.BAD_INPUT", "Not a folder or agent path: " + f, "Example: Finance/ or Finance/Invoices.flow.json");
        boolean enabled = b.containsKey("enabled") ? !Boolean.FALSE.equals(b.get("enabled")) : old == null || Boolean.TRUE.equals(old.get("enabled"));
        String given = b.get("secret") instanceof String s && !s.isBlank() ? s.trim() : null;
        if (given != null && (given.length() < 16 || given.length() > 500)) throw new OoaException("CR.BAD_INPUT", "The secret is 16 to 500 characters");
        boolean rotate = Boolean.TRUE.equals(b.get("rotate_secret"));
        boolean hadSecret = old != null && old.get("secret") != null;
        if (format.equals("splunk") && given == null && !hadSecret) throw new OoaException("CR.BAD_INPUT", "A Splunk subscription needs the HTTP Event Collector token as its secret");
        if (format.equals("splunk") && rotate) throw new OoaException("CR.BAD_INPUT", "Splunk makes the collector token; paste the new one as the secret");
        String made = given == null && (rotate || (old == null && format.equals("json"))) ? "whsec_" + Security.token(32) : null;
        String sid = id == null ? id("evsub") : id;
        String secret = given != null ? given : made;
        try (com.oneofficeautomation.controlroom.Vault.Held held = cr.vault.hold()) {   // manage review V3: no key rotation between encrypt and store
            String stored = secret == null ? null : cr.vault.encrypt(secret, "event-subscription:" + sid);
            String fmt = format;
            db.tx(() -> {
                if (old == null) db.update("INSERT INTO event_subscriptions (id, name, url, events, format, secret, enabled, filters, failures, created, created_by) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    sid, name, url, String.join(",", events), fmt, stored, enabled, filters.isEmpty() ? null : String.join(",", filters), 0, now(), by.username());
                else {
                    db.update("UPDATE event_subscriptions SET name = ?, url = ?, events = ?, format = ?, enabled = ?, filters = ? WHERE id = ?",
                        name, url, String.join(",", events), fmt, enabled, filters.isEmpty() ? null : String.join(",", filters), sid);
                    if (stored != null) db.update("UPDATE event_subscriptions SET secret = ? WHERE id = ?", stored, sid);
                    if (enabled && !Boolean.TRUE.equals(old.get("enabled"))) db.update("UPDATE event_subscriptions SET failures = 0 WHERE id = ?", sid);
                }
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("name", name); details.put("url", url); details.put("events", events); details.put("format", fmt); details.put("filters", filters); details.put("enabled", enabled);
                if (stored != null) details.put("secret", old == null ? "set" : "changed");   // never the secret itself
                cr.audit.record(by.username(), old == null ? "events.subscription_create" : "events.subscription_update", "event_subscription", sid, details, "ok", ip);
                return null;
            });
        }
        changed();
        Map<String, Object> out = view(db.one("SELECT * FROM event_subscriptions WHERE id = ?", sid));
        if (made != null) out.put("secret", made);   // shown this once
        return out;
    }

    public void setEnabled(User by, String id, boolean enabled, String ip) {
        cr.require(by, "events.manage", "manage event subscriptions");
        int n = enabled ? db.update("UPDATE event_subscriptions SET enabled = TRUE, failures = 0, paused_at = NULL, paused_reason = NULL WHERE id = ?", id)
            : db.update("UPDATE event_subscriptions SET enabled = FALSE WHERE id = ?", id);
        if (n == 0) throw notFound("Event subscription");
        cr.audit.record(by.username(), enabled ? "events.subscription_enable" : "events.subscription_disable", "event_subscription", id, null, "ok", ip);
        changed();
        if (enabled) outbox.kick();
    }

    /** Resumes a paused subscription (PL8): its waiting deliveries are sent, and failures count from 0 again. */
    public void resume(User by, String id, String ip) {
        cr.require(by, "events.manage", "manage event subscriptions");
        Map<String, Object> r = db.one("SELECT name, paused_at FROM event_subscriptions WHERE id = ?", id);
        if (r == null) throw notFound("Event subscription");
        db.update("UPDATE event_subscriptions SET paused_at = NULL, paused_reason = NULL, failures = 0 WHERE id = ?", id);
        cr.audit.record(by.username(), "events.subscription_resume", "event_subscription", id, Map.of("name", r.get("name")), "ok", ip);
        changed();
        outbox.kick();
    }

    /**
     * A subscription's deliveries, newest first (PL8): status (pending: waiting or being sent, delivered, failed), the
     * event, attempts and the receiver's last answer. Paged with offset and limit (at most 200); total counts them all.
     */
    public Map<String, Object> deliveries(User by, String id, Map<String, String> q) {
        cr.require(by, "events.manage", "manage event subscriptions");
        if (db.one("SELECT id FROM event_subscriptions WHERE id = ?", id) == null) throw notFound("Event subscription");
        String status = q == null ? null : q.get("status");
        if (status != null && status.isBlank()) status = null;
        if (status != null && !EventOutbox.STATUSES.contains(status))
            throw new OoaException("CR.BAD_INPUT", "Unknown delivery status '" + status + "'", "Use one of " + String.join(", ", EventOutbox.STATUSES) + ".");
        int limit = Math.max(1, Math.min(200, intOf(q == null ? null : q.get("limit"), 50))), offset = Math.max(0, intOf(q == null ? null : q.get("offset"), 0));
        String where = status == null ? "sub_id = ?" : status.equals("pending") ? "sub_id = ? AND status IN ('pending', 'sending')" : "sub_id = ? AND status = ?";
        List<Object> p = new ArrayList<>(List.of(id));
        if (status != null && !status.equals("pending")) p.add(status);
        long total = ((Number) db.one("SELECT COUNT(*) AS n FROM event_outbox WHERE " + where, p.toArray()).get("n")).longValue();
        List<Object> page = new ArrayList<>(p);
        page.add(limit); page.add(offset);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT id, event_id, event_type, event_time, status, attempts, next_try, last_status, last_error, created, delivered_at FROM event_outbox WHERE "
                + where + " ORDER BY created DESC, id DESC LIMIT ? OFFSET ?", page.toArray())) {
            Map<String, Object> m = new LinkedHashMap<>(r);
            if ("sending".equals(m.get("status"))) m.put("status", "pending");
            rows.add(m);
        }
        Map<String, Object> counts = new LinkedHashMap<>(Map.of("pending", 0L, "delivered", 0L, "failed", 0L));
        for (Map<String, Object> c : db.query("SELECT status, COUNT(*) AS n FROM event_outbox WHERE sub_id = ? GROUP BY status", id)) {
            String st = String.valueOf(c.get("status"));
            counts.merge(st.equals("sending") ? "pending" : st, ((Number) c.get("n")).longValue(), (x, y) -> (Long) x + (Long) y);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("deliveries", rows); out.put("total", total); out.put("counts", counts);
        out.put("keep_days", cr.platform.intSetting("events_delivery_log_days"));
        return out;
    }

    /** One delivery with the event it carries and each attempt's answer. */
    public Map<String, Object> delivery(User by, String id, String deliveryId) {
        cr.require(by, "events.manage", "manage event subscriptions");
        Map<String, Object> r = db.one("SELECT * FROM event_outbox WHERE id = ? AND sub_id = ?", deliveryId, id);
        if (r == null) throw notFound("Delivery");
        Map<String, Object> out = new LinkedHashMap<>(r);
        out.remove("claimed_by"); out.remove("claimed_until"); out.remove("round_tries");
        if ("sending".equals(out.get("status"))) out.put("status", "pending");
        try { out.put("data", r.get("data") == null ? null : JsonLite.parse(String.valueOf(r.get("data")))); } catch (RuntimeException e) { /* kept as text */ }
        out.put("attempts_log", db.query("SELECT at, status, error, duration_ms, node FROM event_delivery_attempts WHERE delivery_id = ? ORDER BY at", deliveryId));
        return out;
    }

    /** Sends one delivered or failed delivery again (the same event id, so receivers can tell). */
    public Map<String, Object> redeliver(User by, String id, String deliveryId, String ip) {
        cr.require(by, "events.manage", "manage event subscriptions");
        Map<String, Object> r = db.one("SELECT status, event_type, event_id FROM event_outbox WHERE id = ? AND sub_id = ?", deliveryId, id);
        if (r == null) throw notFound("Delivery");
        if (db.update("UPDATE event_outbox SET status = 'pending', round_tries = 0, next_try = ?, claimed_by = NULL, claimed_until = NULL WHERE id = ? AND status IN ('delivered', 'failed')",
                now(), deliveryId) == 0)
            throw new OoaException("CR.CONFLICT", "That delivery is still waiting to be sent", "Wait for its attempts to end, then send it again if it failed.");
        cr.audit.record(by.username(), "events.redeliver", "event_subscription", id, Map.of("delivery", deliveryId, "event", String.valueOf(r.get("event_id")), "type", String.valueOf(r.get("event_type"))), "ok", ip);
        outbox.kick();
        return Map.of("ok", true, "redelivered", 1);
    }

    /** Sends every failed delivery of the subscription again. */
    public Map<String, Object> redeliverFailed(User by, String id, String ip) {
        cr.require(by, "events.manage", "manage event subscriptions");
        if (db.one("SELECT id FROM event_subscriptions WHERE id = ?", id) == null) throw notFound("Event subscription");
        int n = db.update("UPDATE event_outbox SET status = 'pending', round_tries = 0, next_try = ?, claimed_by = NULL, claimed_until = NULL WHERE sub_id = ? AND status = 'failed'", now(), id);
        cr.audit.record(by.username(), "events.redeliver_failed", "event_subscription", id, Map.of("deliveries", n), "ok", ip);
        if (n > 0) outbox.kick();
        return Map.of("ok", true, "redelivered", n);
    }

    private static int intOf(String v, int dflt) {
        try { return v == null || v.isBlank() ? dflt : Integer.parseInt(v.trim()); } catch (NumberFormatException e) { return dflt; }
    }

    public void delete(User by, String id, String ip) {
        cr.require(by, "events.manage", "manage event subscriptions");
        Map<String, Object> r = db.one("SELECT name FROM event_subscriptions WHERE id = ?", id);
        if (r == null) throw notFound("Event subscription");
        db.update("DELETE FROM event_subscriptions WHERE id = ?", id);
        outbox.forget(id);
        cr.audit.record(by.username(), "events.subscription_delete", "event_subscription", id, Map.of("name", r.get("name")), "ok", ip);
        stats.remove(id);
        changed();
    }

    /** Sends a test event (type "test") to the subscription now, once, and says what the receiver answered. Works while it is disabled too. */
    public Map<String, Object> test(User by, String id, String ip) {
        cr.require(by, "events.manage", "manage event subscriptions");
        Map<String, Object> r = db.one("SELECT id, name, url, events, format, secret, filters FROM event_subscriptions WHERE id = ?", id);
        if (r == null) throw notFound("Event subscription");
        String secret = r.get("secret") instanceof String s && !s.isEmpty() ? cr.vault.decrypt(s, "event-subscription:" + id) : null;
        Sub sub = new Sub(id, (String) r.get("name"), (String) r.get("url"), csv(r.get("events")), (String) r.get("format"), secret, csv(r.get("filters")));
        Event e = new Event(id("evt"), "test", now().toString(), new LinkedHashMap<>(Map.of("message", "Test event from One CommandCenter", "by", by.username(), "subscription", String.valueOf(r.get("name")))));
        Outcome o = send(sub, e);
        record(id, stats.computeIfAbsent(id, k -> new Stats()), o.ok(), o.ok() || o.status() != 0 ? String.valueOf(o.status()) : "error", o.error());
        cr.audit.record(by.username(), "events.test", "event_subscription", id, o.ok() ? Map.of("status", o.status()) : Map.of("error", String.valueOf(o.error())), o.ok() ? "ok" : "failed", ip);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", o.ok()); out.put("event_id", e.id());
        if (o.status() != 0) out.put("status", o.status());
        if (!o.ok()) out.put("error", o.error());
        return out;
    }

    private static String text(Map<String, Object> b, Map<String, Object> old, String k, int max) {
        Object v = b.containsKey(k) ? b.get(k) : old == null ? null : old.get(k);
        String s = v == null ? "" : String.valueOf(v).trim();
        if (s.length() > max) throw new OoaException("CR.BAD_INPUT", "The " + k + " is longer than " + max + " characters");
        return s;
    }

    private static List<String> list(Object v) {
        List<String> out = new ArrayList<>();
        if (v instanceof List<?> l) { for (Object o : l) if (o != null && !String.valueOf(o).isBlank() && !out.contains(String.valueOf(o).trim())) out.add(String.valueOf(o).trim()); }
        else if (v != null) for (String s : String.valueOf(v).split(",")) if (!s.isBlank() && !out.contains(s.trim())) out.add(s.trim());
        return out;
    }

    public static List<String> csv(Object v) { return v == null ? List.of() : list(String.valueOf(v)); }
}
