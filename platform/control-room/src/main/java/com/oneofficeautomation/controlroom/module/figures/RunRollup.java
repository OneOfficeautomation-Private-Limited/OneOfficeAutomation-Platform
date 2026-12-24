package com.oneofficeautomation.controlroom.module.figures;

import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.sdk.JsonLite;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Monitor review X1 (22 Dec 2026): run figures kept per quarter hour, so pages read a small table instead of every run.
 *
 * <p>Each run that ended (success, failed or stopped) is counted once, in run_rollup, under the quarter hour (UTC) it
 * ended in (or was asked for, when no end time is known), with its agent, runner, who started it, how it was started
 * (manual, schedule, trigger, ...), its work queue, how it ended and its error code. Each row keeps the runs, their run
 * time (sum, longest and a histogram for the 95th percentile), the minutes of work they saved and what that work costs,
 * and how many returned values. Quarter hours in UTC rebuild days and hours in any time zone: every zone's offset is a
 * whole number of quarter hours (UTC+5:30, UTC-8, UTC+5:45 and UTC+12:45 alike).
 *
 * <p>A run is claimed by setting runs.rollup_bucket in the same transaction that adds it, so two server nodes never count
 * it twice. The same pass fixes the run's minutes saved and cost of an hour on the run (monitor review BU5), so a later
 * rate change does not rewrite history; a changed rate is kept in savings_rates with the time it was first used.
 *
 * <p>Runs are counted when they end ({@link #runEnded}); runs that ended another way are caught up before figures are
 * read and on the server clock. Runs from before the table existed are counted the same way, newest first, a step at a
 * time in the background ({@link #catchUpInBackground}); until then figures say they are still being counted.
 */
public final class RunRollup {
    /** The length of one row's time slot. */
    public static final Duration BUCKET = Duration.ofMinutes(15);
    /** Run time histogram bounds (ms): a run under BOUNDS[i] (and not under the one before) is counted in h{i}; the last column is 4 hours or more. */
    public static final long[] BOUNDS = {1_000, 5_000, 10_000, 30_000, 60_000, 120_000, 300_000, 600_000, 900_000, 1_800_000, 3_600_000, 7_200_000, 14_400_000};
    public static final int HIST = BOUNDS.length + 1;
    /** Runs counted in one pass. */
    public static final int STEP = 2_000;
    static final String TERMINAL = "('success', 'failed', 'stopped')";
    static final String PENDING = "SELECT r.id, r.bot_path, r.device_id, r.requested_by, r.source, r.status, r.created, r.finished, r.duration_ms, r.error, r.outputs, r.minutes_saved, r.hourly_cost, i.queue_id "
            + "FROM runs r LEFT JOIN queue_items i ON i.id = r.queue_item_id WHERE r.rollup_bucket IS NULL AND r.status IN " + TERMINAL;
    static final String HCOLS = "h0, h1, h2, h3, h4, h5, h6, h7, h8, h9, h10, h11, h12, h13";
    static final String ADD = "UPDATE run_rollup SET runs = runs + ?, timed = timed + ?, ms_sum = ms_sum + ?, h0 = h0 + ?, h1 = h1 + ?, h2 = h2 + ?, h3 = h3 + ?, h4 = h4 + ?, "
            + "h5 = h5 + ?, h6 = h6 + ?, h7 = h7 + ?, h8 = h8 + ?, h9 = h9 + ?, h10 = h10 + ?, h11 = h11 + ?, h12 = h12 + ?, h13 = h13 + ?, minutes_saved = minutes_saved + ?, "
            + "money60 = money60 + ?, with_values = with_values + ? WHERE id = ?";
    static final String KEY = "bucket = ? AND bot_path = ? AND device_id = ? AND requested_by = ? AND source = ? AND queue_id = ? AND status = ? AND error_code = ?";

    private final ControlRoom cr;
    private final AtomicBoolean busy = new AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicLong version = new java.util.concurrent.atomic.AtomicLong();

    /** Changes whenever runs are counted, forgotten or counted again on this node: a cache of figures is good while it stays the same. */
    public long version() { return version.get(); }
    private volatile boolean behind = true;

    public RunRollup(ControlRoom cr) { this.cr = cr; }

    private Db db() { return cr.db; }

    /** The quarter hour (UTC) a time falls in. */
    public static Instant bucketOf(Instant t) {
        long b = BUCKET.toMillis();
        return Instant.ofEpochMilli(Math.floorDiv(t.toEpochMilli(), b) * b);
    }

    /** The first quarter hour that starts at or after t. */
    public static Instant bucketAtOrAfter(Instant t) {
        Instant b = bucketOf(t);
        return b.equals(t) ? b : b.plus(BUCKET);
    }

    /** The histogram column of a run time. */
    public static int histogramIndex(long ms) {
        for (int i = 0; i < BOUNDS.length; i++) if (ms < BOUNDS[i]) return i;
        return BOUNDS.length;
    }

    /** "How did it start" as figures group it: schedule:s1 is schedule, a run with none is manual. */
    public static String sourceGroup(String s) { if (s == null || s.isBlank()) return "manual"; int i = s.indexOf(':'); return i < 0 ? s : s.substring(0, i); }

    /** A run's error code from its stored error (JSON with a code); ERROR when unreadable, "" when there is none. */
    public static String errorCode(Object error) {
        if (error == null) return "";
        try { Object e = JsonLite.parse(String.valueOf(error)); return e instanceof Map<?, ?> em && em.get("code") != null ? String.valueOf(em.get("code")) : ""; }
        catch (IllegalArgumentException ignored) { return "ERROR"; }
    }

    /** Whether a run's outputs hold at least one value. */
    public static boolean hasValues(Object outputs) {
        if (outputs == null) return false;
        try { return JsonLite.parse(String.valueOf(outputs)) instanceof Map<?, ?> m && m.values().stream().anyMatch(v -> v != null && !"".equals(v)); }
        catch (IllegalArgumentException e) { return false; }
    }

    static Instant inst(Object v) {
        if (v == null) return null;
        if (v instanceof Instant i) return i;
        if (v instanceof java.sql.Timestamp t) return t.toInstant();
        return Instant.parse(String.valueOf(v));
    }

    /** One run ended: it is counted now and its minutes saved are fixed. Never fails the caller (the next pass counts it). */
    public void runEnded(String runId) {
        try { add(db().query(PENDING + " AND r.id = ?", runId), true); } catch (RuntimeException ignored) { /* counted by the next catch-up */ }
    }

    /** Counts up to max runs that ended and are not counted yet, newest first; true when none are left. */
    public boolean catchUp(int max) {
        if (!busy.compareAndSet(false, true)) return !behind;
        try {
            List<Map<String, Object>> rows = db().query(PENDING + " ORDER BY r.finished DESC LIMIT ?", max);
            add(rows, false);
            behind = rows.size() >= max;
            return !behind;
        } finally { busy.set(false); }
    }

    /** Whether runs may still be waiting to be counted (true until a pass found fewer than a whole step). */
    public boolean behind() { return behind; }

    /** Counts what is left, a step at a time, in a background thread (one at a time on this node). */
    public void catchUpInBackground() {
        if (!behind) return;
        Thread.ofVirtual().name("run-rollup").start(() -> {
            try { for (int i = 0; i < 10_000 && !catchUp(STEP); i++) Thread.sleep(50); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            catch (RuntimeException ignored) { /* the next read or clock tick tries again */ }
        });
    }

    /** Runs removed by the retention clean-up leave the figures too (the figures stay those of the lists they open). */
    public void forgetBefore(Instant cut) {
        version.incrementAndGet();
        db().update("DELETE FROM run_rollup WHERE bucket < ?", bucketOf(cut));
    }

    /**
     * Counts again the runs of the quarter hours in [from, to) (each keeps the minutes saved fixed on it): for a repair
     * after runs were changed in the database by hand, or by an import. The next catch-up counts them.
     */
    public void recount(Instant from, Instant to) {
        version.incrementAndGet();
        db().tx(() -> {
            db().update("DELETE FROM run_rollup WHERE bucket >= ? AND bucket < ?", bucketOf(from), bucketAtOrAfter(to));
            db().update("UPDATE runs SET rollup_bucket = NULL WHERE rollup_bucket >= ? AND rollup_bucket < ?", bucketOf(from), bucketAtOrAfter(to));
            return null;
        });
        behind = true;
    }

    /** The minutes saved and cost of an hour of one run, as figures count them (from Rates), or null when it saves nothing. */
    static int[] savingsOf(Map<String, Object> run, RunFigures.Rates rates) {
        if (!"success".equals(run.get("status"))) return null;
        if (run.get("minutes_saved") instanceof Number m) return new int[] { m.intValue(), run.get("hourly_cost") instanceof Number c ? c.intValue() : 0 };   // fixed when it ended
        return rates.of((String) run.get("bot_path"), (String) run.get("queue_id"));
    }

    private void add(List<Map<String, Object>> rows, boolean live) {
        version.incrementAndGet();
        if (rows.isEmpty()) return;
        RunFigures.Rates rates = RunFigures.Rates.load(cr);
        Instant liveSince = ControlRoom.now().minus(Duration.ofHours(1));
        for (int from = 0; from < rows.size(); from += 200) {
            List<Map<String, Object>> part = rows.subList(from, Math.min(rows.size(), from + 200));
            db().tx(() -> {
                Map<List<Object>, long[]> sums = new LinkedHashMap<>();
                Map<List<Object>, Long> max = new HashMap<>();
                Map<List<Object>, Instant> last = new HashMap<>();
                for (Map<String, Object> r : part) {
                    Instant at = inst(r.get("finished") != null ? r.get("finished") : r.get("created"));
                    Instant bucket = bucketOf(at);
                    int[] saved = savingsOf(r, rates);
                    if (db().update("UPDATE runs SET rollup_bucket = ?, minutes_saved = ?, hourly_cost = ? WHERE id = ? AND rollup_bucket IS NULL",
                            bucket, saved == null ? null : saved[0], saved == null ? null : saved[1], r.get("id")) == 0) continue;   // another node counted it
                    if (saved != null && (live || at.isAfter(liveSince))) rateUsed(rates.subjectOf((String) r.get("bot_path"), (String) r.get("queue_id")), saved, at);
                    List<Object> key = List.of(bucket, nz(r.get("bot_path")), nz(r.get("device_id")), nz(r.get("requested_by")), sourceGroup((String) r.get("source")),
                            nz(r.get("queue_id")), String.valueOf(r.get("status")), cut(errorCode(r.get("error")), 100));
                    long[] s = sums.computeIfAbsent(key, k -> new long[6 + HIST]);
                    s[0]++;
                    if (r.get("duration_ms") instanceof Number n) { s[1]++; s[2] += n.longValue(); s[3 + histogramIndex(n.longValue())]++; max.merge(key, n.longValue(), Math::max); }
                    if (saved != null) { s[3 + HIST] += saved[0]; s[4 + HIST] += (long) saved[0] * saved[1]; }
                    if (hasValues(r.get("outputs"))) s[5 + HIST]++;
                    if (r.get("outputs") != null) outputNames((String) r.get("bot_path"), r.get("outputs"), at);
                    last.merge(key, at, (a, b) -> a.isAfter(b) ? a : b);
                }
                for (var e : sums.entrySet()) upsert(e.getKey(), e.getValue(), max.getOrDefault(e.getKey(), 0L), last.get(e.getKey()));
                return null;
            });
        }
    }

    private void upsert(List<Object> key, long[] s, long msMax, Instant last) {
        Map<String, Object> row = db().one("SELECT id FROM run_rollup WHERE " + KEY, key.toArray());
        String id;
        if (row == null) {
            id = ControlRoom.newId("rr");
            List<Object> p = new ArrayList<>(List.of(id));
            p.addAll(key);
            p.add(0L); p.add(0L); p.add(0L); p.add(0L);
            for (int i = 0; i < HIST; i++) p.add(0L);
            p.add(0L); p.add(0L); p.add(0L); p.add(last);
            db().update("INSERT INTO run_rollup (id, bucket, bot_path, device_id, requested_by, source, queue_id, status, error_code, runs, timed, ms_sum, ms_max, " + HCOLS
                    + ", minutes_saved, money60, with_values, last_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)", p.toArray());
        } else id = (String) row.get("id");
        List<Object> p = new ArrayList<>();
        p.add(s[0]); p.add(s[1]); p.add(s[2]);
        for (int i = 0; i < HIST; i++) p.add(s[3 + i]);
        p.add(s[3 + HIST]); p.add(s[4 + HIST]); p.add(s[5 + HIST]); p.add(id);
        db().update(ADD, p.toArray());
        db().update("UPDATE run_rollup SET ms_max = ? WHERE id = ? AND ms_max < ?", msMax, id, msMax);
        if (last != null) db().update("UPDATE run_rollup SET last_at = ? WHERE id = ? AND (last_at IS NULL OR last_at < ?)", last, id, last);
    }

    /** The names of a run's outputs, kept per agent with when each was last seen (Business > Agents reads them, not every run). */
    private void outputNames(String bot, Object outputs, Instant at) {
        if (bot == null) return;
        Object o;
        try { o = JsonLite.parse(String.valueOf(outputs)); } catch (IllegalArgumentException e) { return; }
        if (!(o instanceof Map<?, ?> m)) return;
        int n = 0;
        for (Object k : m.keySet()) {
            if (++n > 50) break;
            String name = cut(String.valueOf(k), 200);
            if (db().update("UPDATE run_output_names SET last_seen = ? WHERE bot_path = ? AND name = ? AND last_seen < ?", at, bot, name, at) > 0) continue;
            if (db().one("SELECT bot_path FROM run_output_names WHERE bot_path = ? AND name = ?", bot, name) == null)
                db().update("INSERT INTO run_output_names (id, bot_path, name, last_seen) VALUES (?,?,?,?)", ControlRoom.newId("on"), bot, name, at);
        }
    }

    /** What is kept by an agent's path besides runs: moved with the agent (monitor review, rename and move). */
    static final List<String> BY_PATH = List.of("run_rollup", "kpi_values", "ai_calls", "alerts", "run_waits", "lock_waiters");

    /**
     * An agent moved or was renamed: its figures, output names, rate history, KPI values, AI calls and alerts go with it,
     * so they show under the new name and are scoped by the new folder's access. Call it inside the move's transaction.
     */
    public void agentMoved(String from, String to) {
        if (from.equals(to)) return;
        for (String t : BY_PATH) db().update("UPDATE " + t + " SET bot_path = ? WHERE bot_path = ?", to, from);
        // an output name already known at the new path (an earlier agent of that name) keeps the later "last seen"
        for (Map<String, Object> r : db().query("SELECT o.id, o.last_seen, n.id AS keep_id, n.last_seen AS keep_seen FROM run_output_names o "
                + "JOIN run_output_names n ON n.bot_path = ? AND n.name = o.name WHERE o.bot_path = ?", to, from)) {
            if (inst(r.get("last_seen")).isAfter(inst(r.get("keep_seen")))) db().update("UPDATE run_output_names SET last_seen = ? WHERE id = ?", inst(r.get("last_seen")), r.get("keep_id"));
            db().update("DELETE FROM run_output_names WHERE id = ?", r.get("id"));
        }
        db().update("UPDATE run_output_names SET bot_path = ? WHERE bot_path = ?", to, from);
        db().update("UPDATE savings_rates SET subject = ? WHERE subject = ?", to, from);
        version.incrementAndGet();
    }

    /** A folder moved or was renamed: every agent path below it, as agentMoved. Call it inside the move's transaction. */
    public void folderMoved(String from, String to) {
        String like = com.oneofficeautomation.controlroom.Db.likeBelow(from);
        Set<String> paths = new TreeSet<>();
        for (String t : BY_PATH) for (Map<String, Object> r : db().query("SELECT DISTINCT bot_path FROM " + t + " WHERE bot_path LIKE ? ESCAPE '!'", like)) paths.add((String) r.get("bot_path"));
        for (Map<String, Object> r : db().query("SELECT DISTINCT bot_path FROM run_output_names WHERE bot_path LIKE ? ESCAPE '!'", like)) paths.add((String) r.get("bot_path"));
        for (Map<String, Object> r : db().query("SELECT DISTINCT subject FROM savings_rates WHERE subject LIKE ? ESCAPE '!'", like)) paths.add((String) r.get("subject"));
        for (String p : paths) if (p.startsWith(from + "/")) agentMoved(p, to + p.substring(from.length()));
        version.incrementAndGet();
    }

    /** Keeps a rate the first time it is used, and each time it changes (monitor review BU5: "rate changed on"). */
    private void rateUsed(String subject, int[] rate, Instant at) {
        Map<String, Object> latest = db().one("SELECT since, minutes_saved, hourly_cost FROM savings_rates WHERE subject = ? ORDER BY since DESC LIMIT 1", subject);
        if (latest != null) {
            if (!at.isAfter(inst(latest.get("since")))) return;
            if (latest.get("minutes_saved") instanceof Number m && m.intValue() == rate[0] && latest.get("hourly_cost") instanceof Number c && c.intValue() == rate[1]) return;
        }
        db().update("INSERT INTO savings_rates (id, subject, since, minutes_saved, hourly_cost) VALUES (?,?,?,?,?)", ControlRoom.newId("sr"), subject, at, rate[0], rate[1]);
    }

    private static String nz(Object v) { return v == null ? "" : String.valueOf(v); }
    private static String cut(String s, int n) { return s.length() <= n ? s : s.substring(0, n); }
}
