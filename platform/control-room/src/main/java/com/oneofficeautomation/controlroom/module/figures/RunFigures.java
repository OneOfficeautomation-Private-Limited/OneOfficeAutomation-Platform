package com.oneofficeautomation.controlroom.module.figures;

import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;

import java.time.Instant;
import java.time.ZoneId;
import java.util.*;
import java.util.function.Function;

/**
 * Monitor review X1/X3 (22 Dec 2026): the one place run figures are worked out, for Status, Overview, Runs, Value and
 * dashboard widgets, so a figure and the list it opens count the same runs the same way.
 *
 * <p>The rules:
 * <ul>
 *   <li>A run that ended counts in the period it ended in (as Agent activity's Completed tab counts it); a run still going
 *       or waiting counts in the period it was asked for.</li>
 *   <li>Success rate: successful runs of the finished ones (successful and failed); stopped runs are left out.</li>
 *   <li>Hours saved: each successful run's minutes saved, fixed on the run when it ended (its work queue's minutes when
 *       the queue has its own, otherwise its agent's, otherwise the default in Settings); money: those minutes at the
 *       cost of an hour fixed with them.</li>
 *   <li>Only runs of agents in folders the person may see, worked out in SQL.</li>
 * </ul>
 *
 * <p>Whole quarter hours inside a period come from the rollup ({@link RunRollup}); the part-quarter-hours at its ends,
 * and runs still going, are read from the runs themselves, so a figure is exact for any period.
 */
public final class RunFigures {
    /** The ways figures can be grouped (columns of run_rollup). */
    public static final Set<String> DIMS = Set.of("bucket", "bot_path", "device_id", "requested_by", "source", "queue_id", "status", "error_code");
    static final String SUMS = "SUM(runs) AS runs, SUM(timed) AS timed, SUM(ms_sum) AS ms_sum, MAX(ms_max) AS ms_max, SUM(h0) AS h0, SUM(h1) AS h1, SUM(h2) AS h2, SUM(h3) AS h3, "
            + "SUM(h4) AS h4, SUM(h5) AS h5, SUM(h6) AS h6, SUM(h7) AS h7, SUM(h8) AS h8, SUM(h9) AS h9, SUM(h10) AS h10, SUM(h11) AS h11, SUM(h12) AS h12, SUM(h13) AS h13, "
            + "SUM(minutes_saved) AS minutes_saved, SUM(money60) AS money60, SUM(with_values) AS with_values, MAX(last_at) AS last_at";
    static final String RAW = "SELECT r.id, r.bot_path, r.device_id, r.requested_by, r.source, r.status, r.created, r.finished, r.duration_ms, r.error, r.outputs, "
            + "r.minutes_saved, r.hourly_cost, i.queue_id FROM runs r LEFT JOIN queue_items i ON i.id = r.queue_item_id";
    static final String ACTIVE = "SELECT r.bot_path, r.device_id, r.requested_by, r.source, r.created, i.queue_id FROM runs r LEFT JOIN queue_items i ON i.id = r.queue_item_id";
    /** A run that suspended and was resumed is one run, the latest of its chain (as Agent activity lists it). */
    static final String NOT_RESUMED = "NOT EXISTS (SELECT 1 FROM run_waits rw WHERE rw.run_id = r.id AND rw.resumed_run_id IS NOT NULL)";
    /** Runs still going read at most (a figure says so when there are more). */
    public static final int ACTIVE_MAX = 100_000;

    private final ControlRoom cr;
    public final RunRollup rollup;

    public RunFigures(ControlRoom cr) { this.cr = cr; this.rollup = new RunRollup(cr); }

    private Db db() { return cr.db; }

    /** Today's minutes saved and cost of an hour of every agent and work queue (Settings' defaults for the others). */
    public Rates rates() { return Rates.load(cr); }

    // ------------------------------------------------------------------ the rules

    /** Success rate: successful of finished runs (stopped runs left out), to one decimal; null when none finished. */
    public static Double successRate(long success, long failed) {
        return success + failed == 0 ? null : Math.round(1000.0 * success / (success + failed)) / 10.0;
    }

    /** Hours to one decimal from minutes. */
    public static double hours(long minutes) { return Math.round(minutes / 6.0) / 10.0; }

    /** Money (whole units) from minutes x the cost of an hour. */
    public static long money(long money60) { return Math.round(money60 / 60.0); }

    /** The minutes saved and cost of an hour, own or default, of agents and work queues (read once per use). */
    public static final class Rates {
        public final int defaultMinutes, defaultCost;
        public final Map<String, Integer> minutes = new HashMap<>(), cost = new HashMap<>(), estimate = new HashMap<>();
        public final Map<String, Map<String, Object>> queues = new LinkedHashMap<>();

        private Rates(int defaultMinutes, int defaultCost) { this.defaultMinutes = defaultMinutes; this.defaultCost = defaultCost; }

        public static Rates load(ControlRoom cr) {
            Rates r = new Rates(cr.platform.intSetting("default_minutes_saved"), cr.platform.intSetting("hourly_cost"));
            for (Map<String, Object> b : cr.db.query("SELECT path, minutes_saved, hourly_cost, estimated_runs_month FROM bots WHERE minutes_saved IS NOT NULL OR hourly_cost IS NOT NULL OR estimated_runs_month IS NOT NULL")) {
                String p = (String) b.get("path");
                if (b.get("minutes_saved") instanceof Number n) r.minutes.put(p, n.intValue());
                if (b.get("hourly_cost") instanceof Number n) r.cost.put(p, n.intValue());
                if (b.get("estimated_runs_month") instanceof Number n) r.estimate.put(p, n.intValue());
            }
            for (Map<String, Object> q : cr.db.query("SELECT id, name, minutes_saved, hourly_cost FROM queues ORDER BY name")) r.queues.put((String) q.get("id"), q);
            return r;
        }

        public int minutesOf(String bot) { return minutes.getOrDefault(bot, defaultMinutes); }
        public int costOf(String bot) { return cost.getOrDefault(bot, defaultCost); }

        /** The work queue whose own minutes count for a run, or null when its agent's count. */
        public Map<String, Object> queueOf(String queueId) {
            Map<String, Object> q = queueId == null || queueId.isEmpty() ? null : queues.get(queueId);
            return q != null && q.get("minutes_saved") instanceof Number ? q : null;
        }

        /** One successful run's minutes saved and cost of an hour: its queue's when the queue has its own, else its agent's or the defaults. */
        public int[] of(String bot, String queueId) {
            Map<String, Object> q = queueOf(queueId);
            if (q != null) return new int[] { ((Number) q.get("minutes_saved")).intValue(), q.get("hourly_cost") instanceof Number n ? n.intValue() : defaultCost };
            return new int[] { minutesOf(bot), costOf(bot) };
        }

        /** Whose rate it is: the agent's path or queue:{id}. */
        public String subjectOf(String bot, String queueId) { return queueOf(queueId) != null ? "queue:" + queueId : bot; }
    }

    // ------------------------------------------------------------------ the figures of a group of runs

    /** What a group of runs adds up to. */
    public static final class Sums {
        public long runs, success, failed, stopped, active, timed, msSum, msMax, minutes, money60, withValues;
        public final long[] hist = new long[RunRollup.HIST];
        public Instant last;

        public void add(Sums o) {
            runs += o.runs; success += o.success; failed += o.failed; stopped += o.stopped; active += o.active; timed += o.timed; msSum += o.msSum;
            msMax = Math.max(msMax, o.msMax); minutes += o.minutes; money60 += o.money60; withValues += o.withValues;
            for (int i = 0; i < hist.length; i++) hist[i] += o.hist[i];
            if (o.last != null && (last == null || o.last.isAfter(last))) last = o.last;
        }

        void count(String status, long n) {
            runs += n;
            switch (status) { case "success" -> success += n; case "failed" -> failed += n; case "stopped" -> stopped += n; default -> active += n; }
        }

        public Double successRate() { return RunFigures.successRate(success, failed); }

        /** The 95th percentile run time from the histogram: the upper edge of its band (the longest run when that is shorter). */
        public Long p95() {
            if (timed == 0) return null;
            long need = (long) Math.ceil(0.95 * timed), seen = 0;
            for (int i = 0; i < hist.length; i++) {
                seen += hist[i];
                if (seen >= need) return i < RunRollup.BOUNDS.length ? Math.min(RunRollup.BOUNDS[i], msMax) : msMax;
            }
            return msMax;
        }

        /** Runs by how long they took: under 1 minute, 1-5, 5-15, 15-60 minutes, over an hour. */
        public long[] distribution() {
            long[] d = new long[5];
            int[] band = {0, 0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 4};
            for (int i = 0; i < hist.length; i++) d[band[i]] += hist[i];
            return d;
        }

        /** The figures as pages show them: runs, success, failed, stopped, active, success_rate, total_ms, avg_ms, p95_ms, max_ms. */
        public Map<String, Object> stats() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("runs", runs); m.put("success", success); m.put("failed", failed); m.put("stopped", stopped); m.put("active", active);
            m.put("success_rate", successRate());
            m.put("total_ms", msSum);
            m.put("avg_ms", timed == 0 ? null : msSum / timed);
            m.put("p95_ms", p95());
            m.put("max_ms", timed == 0 ? null : msMax);
            return m;
        }
    }

    /** One group: the values of the dimensions asked for, and its sums. */
    public record Row(Map<String, Object> dims, Sums sums) {
        public String get(String dim) { Object v = dims.get(dim); return v == null ? null : String.valueOf(v); }
        public Instant bucket() { return (Instant) dims.get("bucket"); }
        public String status() { return get("status"); }
    }

    /**
     * Which runs: a period [from, to), and optionally agents, runners, people who started them and how they were started
     * (manual, schedule, trigger, ...). Runs still going count when withActive.
     */
    public record Query(Instant from, Instant to, List<String> bots, List<String> devices, List<String> users, List<String> sources, boolean withActive) {
        public Query { bots = bots == null ? List.of() : bots; devices = devices == null ? List.of() : devices; users = users == null ? List.of() : users; sources = sources == null ? List.of() : sources; }
        public static Query of(Instant from, Instant to) { return new Query(from, to, List.of(), List.of(), List.of(), List.of(), true); }
        public Query bot(String path) { return new Query(from, to, List.of(path), devices, users, sources, withActive); }
        public Query period(Instant f, Instant t) { return new Query(f, t, bots, devices, users, sources, withActive); }
        public Query finishedOnly() { return new Query(from, to, bots, devices, users, sources, false); }
    }

    /** The groups and whether some runs are still being counted (the rollup is catching up with older runs). */
    public record Result(List<Row> rows, boolean counting) {
        public Sums total() { Sums s = new Sums(); for (Row r : rows) s.add(r.sums()); return s; }
        public <K> Map<K, Sums> by(Function<Row, K> key) {
            Map<K, Sums> m = new LinkedHashMap<>();
            for (Row r : rows) { K k = key.apply(r); if (k != null) m.computeIfAbsent(k, x -> new Sums()).add(r.sums()); }
            return m;
        }
    }

    /**
     * The runs of a query that the person may see (folder access), grouped by the dimensions asked for (status is always
     * among them). Runs that ended but are not counted yet are counted first (a step; the rest in the background).
     */
    public Result rows(User by, Query q, Collection<String> dims0) {
        boolean done = rollup.catchUp(RunRollup.STEP);
        if (!done) rollup.catchUpInBackground();
        List<String> dims = new ArrayList<>(new TreeSet<>(dims0));
        if (!DIMS.containsAll(dims)) throw new IllegalArgumentException("Not a run figure dimension: " + dims);
        if (!dims.contains("status")) dims.add("status");
        Map<List<Object>, Sums> out = new LinkedHashMap<>();
        Instant a = RunRollup.bucketAtOrAfter(q.from()), z = RunRollup.bucketOf(q.to());
        Rates rates = null;
        if (a.isBefore(z)) {
            fromRollup(by, q, dims, a, z, out);
            rates = raw(by, q, dims, q.from(), a, out, rates);
            raw(by, q, dims, z, q.to(), out, rates);
        } else raw(by, q, dims, q.from(), q.to(), out, null);
        if (q.withActive()) active(by, q, dims, out);
        List<Row> rows = new ArrayList<>();
        for (var e : out.entrySet()) {
            Map<String, Object> d = new LinkedHashMap<>();
            for (int i = 0; i < dims.size(); i++) d.put(dims.get(i), e.getKey().get(i));
            rows.add(new Row(d, e.getValue()));
        }
        return new Result(rows, !done);
    }

    /** The filters of a query on a run table (prefix r. or none), with the person's folders; parameters added to p. */
    private String where(User by, Query q, String t, List<Object> p, boolean rollupTable) {
        List<String> w = new ArrayList<>();
        in(w, p, t + "bot_path", q.bots());
        in(w, p, t + "device_id", q.devices());
        in(w, p, t + "requested_by", q.users());
        if (!q.sources().isEmpty()) {
            if (rollupTable) in(w, p, "source", q.sources());
            else {
                List<String> any = new ArrayList<>();
                for (String s : q.sources()) {
                    if (s.equals("manual")) { any.add("r.source IS NULL OR r.source = ? OR r.source LIKE ?"); }
                    else any.add("r.source = ? OR r.source LIKE ?");
                    p.add(s); p.add(s + ":%");
                }
                w.add("(" + String.join(" OR ", any) + ")");
            }
        }
        String scope = cr.folders.scopeClause(by, "view", t + "bot_path", p);
        if (scope != null) w.add(scope);
        return w.isEmpty() ? "" : " AND " + String.join(" AND ", w);
    }

    private static void in(List<String> w, List<Object> p, String col, List<String> values) {
        if (values.isEmpty()) return;
        w.add(col + " IN (" + String.join(", ", Collections.nCopies(values.size(), "?")) + ")");
        p.addAll(values);
    }

    private void fromRollup(User by, Query q, List<String> dims, Instant a, Instant z, Map<List<Object>, Sums> out) {
        List<Object> p = new ArrayList<>(List.of(a, z));
        String where = "bucket >= ? AND bucket < ?" + where(by, q, "", p, true);
        String cols = String.join(", ", dims);
        String sql = "SELECT " + cols + ", " + SUMS + " FROM run_rollup WHERE " + where + " GROUP BY " + cols;
        for (Map<String, Object> r : db().query(sql, p.toArray())) {
            List<Object> key = new ArrayList<>();
            for (String d : dims) key.add(d.equals("bucket") ? RunRollup.inst(r.get("bucket")) : r.get(d) == null ? "" : String.valueOf(r.get(d)));
            Sums s = new Sums();
            s.count(String.valueOf(r.get("status")), num(r.get("runs")));
            s.timed = num(r.get("timed")); s.msSum = num(r.get("ms_sum")); s.msMax = num(r.get("ms_max"));
            for (int i = 0; i < RunRollup.HIST; i++) s.hist[i] = num(r.get("h" + i));
            s.minutes = num(r.get("minutes_saved")); s.money60 = num(r.get("money60")); s.withValues = num(r.get("with_values"));
            s.last = RunRollup.inst(r.get("last_at"));
            out.computeIfAbsent(key, k -> new Sums()).add(s);
        }
    }

    /** Runs that ended in [from, to), read one by one (the part-quarter-hours at a period's ends). */
    private Rates raw(User by, Query q, List<String> dims, Instant from, Instant to, Map<List<Object>, Sums> out, Rates rates) {
        if (!from.isBefore(to)) return rates;
        List<Object> p = new ArrayList<>(List.of(from, to, from, to));
        String where = "r.status IN " + RunRollup.TERMINAL + " AND ((r.finished >= ? AND r.finished < ?) OR (r.finished IS NULL AND r.created >= ? AND r.created < ?))" + where(by, q, "r.", p, false);
        for (Map<String, Object> r : db().query(RAW + " WHERE " + where, p.toArray())) {
            Instant at = RunRollup.inst(r.get("finished") != null ? r.get("finished") : r.get("created"));
            String status = String.valueOf(r.get("status"));
            Sums s = new Sums();
            s.count(status, 1);
            if (r.get("duration_ms") instanceof Number n) { s.timed = 1; s.msSum = n.longValue(); s.msMax = n.longValue(); s.hist[RunRollup.histogramIndex(n.longValue())]++; }
            if (status.equals("success")) {
                int[] saved;
                if (r.get("minutes_saved") instanceof Number m) saved = new int[] { m.intValue(), r.get("hourly_cost") instanceof Number c ? c.intValue() : 0 };
                else { if (rates == null) rates = Rates.load(cr); saved = RunRollup.savingsOf(r, rates); }
                s.minutes = saved[0]; s.money60 = (long) saved[0] * saved[1];
            }
            if (RunRollup.hasValues(r.get("outputs"))) s.withValues = 1;
            s.last = at;
            out.computeIfAbsent(keyOf(dims, r, at, status), k -> new Sums()).add(s);
        }
        return rates;
    }

    /** Runs still going or waiting, asked for in the period. */
    private void active(User by, Query q, List<String> dims, Map<List<Object>, Sums> out) {
        List<Object> p = new ArrayList<>(List.of(q.from(), q.to()));
        String where = "r.status NOT IN " + RunRollup.TERMINAL + " AND " + NOT_RESUMED + " AND r.created >= ? AND r.created < ?" + where(by, q, "r.", p, false);
        p.add(ACTIVE_MAX);
        for (Map<String, Object> r : db().query(ACTIVE + " WHERE " + where + " LIMIT ?", p.toArray())) {
            Instant at = RunRollup.inst(r.get("created"));
            Sums s = new Sums();
            s.count("active", 1);
            s.last = at;
            out.computeIfAbsent(keyOf(dims, r, at, "active"), k -> new Sums()).add(s);
        }
    }

    private static List<Object> keyOf(List<String> dims, Map<String, Object> r, Instant at, String status) {
        List<Object> key = new ArrayList<>();
        for (String d : dims) key.add(switch (d) {
            case "bucket" -> RunRollup.bucketOf(at);
            case "status" -> status;
            case "source" -> RunRollup.sourceGroup((String) r.get("source"));
            case "error_code" -> status.equals("active") ? "" : RunRollup.errorCode(r.get("error"));
            default -> r.get(d) == null ? "" : String.valueOf(r.get(d));
        });
        return key;
    }

    private static long num(Object v) { return v instanceof Number n ? n.longValue() : 0; }

    /** The local day (yyyy-mm-dd) a quarter hour starts in, in a time zone. */
    public static String dayOf(Instant bucket, ZoneId zone) { return bucket.atZone(zone).toLocalDate().toString(); }

    /** The latest rate change (a rate used after another) of each agent or queue (queue:{id}) since a time: subject to when. */
    public Map<String, Instant> rateChanges(Instant since) {
        Map<String, Instant> out = new HashMap<>();
        Set<String> seen = new HashSet<>();
        for (Map<String, Object> r : db().query("SELECT subject, since FROM savings_rates ORDER BY subject, since")) {
            String s = (String) r.get("subject");
            Instant at = RunRollup.inst(r.get("since"));
            if (!seen.add(s) && !at.isBefore(since)) out.put(s, at);   // not its first rate: a change
        }
        return out;
    }
}
