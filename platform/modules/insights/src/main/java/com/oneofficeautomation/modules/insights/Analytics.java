package com.oneofficeautomation.modules.insights;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.figures.RunFigures;
import com.oneofficeautomation.controlroom.module.figures.RunFigures.Sums;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.time.*;
import java.util.*;
import java.util.function.Function;

import static com.oneofficeautomation.controlroom.module.ModuleContext.*;

/**
 * Operations analytics over the runs of a period (default: the last 30 days), optionally for some agents, runners,
 * people or ways of starting: totals and success rate, run time, how long runs take (distribution, average, 95th
 * percentile), runs per day, the agents run most, the longest and those that fail most, use per runner and per source,
 * and each agent's own statistics. Only agents the caller may see (folder permissions) are counted. Every list can be
 * downloaded as CSV.
 *
 * <p>Monitor review X1-X3 (22 Dec 2026): the figures come from the kernel's run figures (RunFigures: a quarter-hour
 * rollup, the folder check in SQL, one rule for success rate, hours saved and periods); a run that ended counts in the
 * period it ended in, as Agent activity's Completed tab lists it. Days, weeks and hours are the viewer's (tz). Only lists
 * of single runs (run history, an agent's last run, its outputs) read the runs themselves, newest first.
 */
public final class Analytics {
    /** At most this many runs are read one by one (run history CSV, and other lists of single runs). */
    public static final int MAX_ROWS = 200_000;
    /** How many points a runner's busy trend has across the period (Runners tab, 29 Nov 2026). */
    public static final int TREND_POINTS = 20;
    /** How long a page's figures are kept for the same person and filters (monitor review OV4: pages refresh every 30-60 s). */
    public static final Duration KEPT = Duration.ofSeconds(30);
    /** How often a runner's CPU and memory are kept while it is seen (the kernel's runner care, every 5 minutes). */
    static final long SAMPLE_MS = 300_000;

    /** A runner pool's runners, or null for all runners (no pool given); an unknown pool is refused. */
    Set<String> poolDevices(String pool) {
        if (pool == null || pool.isBlank()) return null;
        Map<String, Object> p = db.one("SELECT devices FROM device_pools WHERE id = ?", pool.trim());
        if (p == null) throw new OoaException("CR.NOT_FOUND", "Runner pool not found", "Pick a pool from the list.");
        Set<String> out = new HashSet<>();
        for (String d : String.valueOf(p.get("devices") == null ? "" : p.get("devices")).split(",")) if (!d.isBlank()) out.add(d.trim());
        return out;
    }
    public static final long[] BUCKETS = {60_000, 300_000, 900_000, 3_600_000};
    public static final List<String> BUCKET_LABELS = List.of("under 1 min", "1-5 min", "5-15 min", "15-60 min", "over 1 hour");
    public static final List<String> REPORTS = List.of("most_run", "longest", "most_failed", "by_runner", "by_day", "by_source", "run_history", "runners",
            "value_agents", "business_agents", "runner_status", "overview");
    private final ModuleContext ctx;
    private final Db db;
    private final Map<String, Map.Entry<Instant, Map<String, Object>>> kept = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile Map.Entry<Instant, Map<String, Set<String>>> kpiNames;

    public Analytics(ModuleContext ctx) { this.ctx = ctx; this.db = ctx.db(); }

    /** One run as lists of single runs show it. */
    record Run(String id, String bot, String device, String deviceName, String status, String created, Long ms, String source, String user, String errorCode) {}

    /** The period asked for: from and to (a date includes its whole day), or the last days (30) up to now; [from, to). */
    public static Instant[] period(Map<String, String> q) {
        Instant to = q.get("to") == null || q.get("to").isBlank() ? now().plusMillis(1) : instant(q.get("to"), true);
        Instant from = q.get("from") == null || q.get("from").isBlank() ? to.minus(Duration.ofDays(intOr(q.get("days"), 30))) : instant(q.get("from"), false);
        if (from.isAfter(to)) throw new OoaException("CR.BAD_INPUT", "The start of the period is after its end", "Pick a start before the end.");
        return new Instant[] {from, to};
    }

    /** The figures' query for a request: its period and its agent, runner, person and how-started filters. */
    static RunFigures.Query query(Map<String, String> q) {
        Instant[] pd = period(q);
        return new RunFigures.Query(pd[0], pd[1], listParam(q.get("bot")), listParam(q.get("device")), listParam(q.get("user")), listParam(q.get("source")), true);
    }

    private RunFigures figures() { return ctx.runFigures(); }

    /**
     * Single runs of the period that match the filters and that the caller may see (folders in SQL), newest first, at
     * most MAX_ROWS; capped[0] is set when there were more (counted, not guessed from the page).
     */
    public List<Run> runs(User by, Map<String, String> q, boolean[] capped) {
        ctx.require(by, "analytics.view", "view operations analytics");
        Instant[] pd = period(q);
        List<String> parts = new ArrayList<>(List.of("r.created >= ?", "r.created < ?"));
        List<Object> p = new ArrayList<>(List.of(pd[0], pd[1]));
        // bot, device, user and source take one value or several as a comma list (tables and filters, item 2d)
        for (String[] f : new String[][] {{"bot", "r.bot_path"}, {"device", "r.device_id"}, {"user", "r.requested_by"}}) {
            List<String> v = listParam(q.get(f[0]));
            if (!v.isEmpty()) parts.add(sqlIn(f[1], v, p));
        }
        List<String> sources = listParam(q.get("source"));
        if (!sources.isEmpty()) {
            List<String> any = new ArrayList<>();
            for (String s : sources) { any.add(s.equals("manual") ? "r.source IS NULL OR r.source = ? OR r.source LIKE ?" : "r.source = ? OR r.source LIKE ?"); p.add(s); p.add(s + ":%"); }
            parts.add("(" + String.join(" OR ", any) + ")");
        }
        String scope = ctx.folderScope(by, "view", "r.bot_path", p);
        if (scope != null) parts.add(scope);
        String where = String.join(" AND ", parts);
        if (capped != null) capped[0] = ctx.count("SELECT COUNT(*) AS n FROM runs r WHERE " + where, p.toArray()) > MAX_ROWS;
        List<Object> lp = new ArrayList<>(p);
        lp.add(MAX_ROWS);
        List<Run> out = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT r.id, r.bot_path, r.device_id, d.name AS device_name, r.status, r.created, r.duration_ms, r.source, r.requested_by, r.error " +
                "FROM runs r LEFT JOIN devices d ON d.id = r.device_id WHERE " + where + " ORDER BY r.created DESC LIMIT ?", lp.toArray()))
            out.add(new Run((String) r.get("id"), (String) r.get("bot_path"), (String) r.get("device_id"), (String) r.get("device_name"), (String) r.get("status"), String.valueOf(r.get("created")),
                    r.get("duration_ms") instanceof Number n ? n.longValue() : null, (String) r.get("source"), (String) r.get("requested_by"), errorCode(r.get("error"))));
        return out;
    }

    public List<Run> runs(User by, Map<String, String> q) { return runs(by, q, null); }

    /** A run's error code from its stored error (JSON with a code); ERROR when the error cannot be read, null when there is none. */
    public static String errorCode(Object error) {
        if (error == null) return null;
        try { Object e = JsonLite.parse(String.valueOf(error)); return e instanceof Map<?, ?> em && em.get("code") != null ? String.valueOf(em.get("code")) : null; }
        catch (IllegalArgumentException ignored) { return "ERROR"; }
    }

    public static String sourceGroup(String s) { if (s == null) return "manual"; int i = s.indexOf(':'); return i < 0 ? s : s.substring(0, i); }

    public static long percentile(List<Long> sorted, double pct) {
        if (sorted.isEmpty()) return 0;
        int i = (int) Math.ceil(pct / 100.0 * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(sorted.size() - 1, i)));
    }

    public static Comparator<Map<String, Object>> by(String k) { return Comparator.comparingDouble((Map<String, Object> m) -> m.get(k) instanceof Number n ? n.doubleValue() : -1).reversed(); }

    public static ZoneId zone(String tz) {
        try { return tz == null || tz.isBlank() ? ZoneOffset.UTC : ZoneId.of(tz); } catch (DateTimeException e) { return ZoneOffset.UTC; }
    }

    /** Runner ids to names (a removed runner keeps its id). */
    private Map<String, String> runnerNames() {
        Map<String, String> m = new HashMap<>();
        for (Map<String, Object> d : db.query("SELECT id, name FROM devices")) m.put((String) d.get("id"), (String) d.get("name"));
        return m;
    }

    /** Groups as rows: {keyName: key, runs, success, ...} (keys left out when null). */
    private static <K> List<Map<String, Object>> rowsOf(Map<K, Sums> groups, String keyName) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (var e : groups.entrySet()) { Map<String, Object> m = new LinkedHashMap<>(); m.put(keyName, e.getKey()); m.putAll(e.getValue().stats()); out.add(m); }
        return out;
    }

    /** Figures kept KEPT for the same person and request, so open pages (refreshing every 30-60 s) share one count. */
    private Map<String, Object> keptFor(User by, String what, Map<String, String> q, java.util.function.Supplier<Map<String, Object>> work) {
        figures().rollup.catchUp(com.oneofficeautomation.controlroom.module.figures.RunRollup.STEP);
        // the runs counted on this node, so a run that ended (or a clean-up) shows at once; other nodes' runs within KEPT
        String key = by.username() + "|" + by.role() + "|" + what + "|" + figures().rollup.version() + "|" + new TreeMap<>(q);
        Map.Entry<Instant, Map<String, Object>> hit = kept.get(key);
        if (hit != null && hit.getKey().isAfter(now().minus(KEPT))) return hit.getValue();
        Map<String, Object> m = work.get();
        if (kept.size() > 500) kept.clear();
        kept.put(key, Map.entry(now(), m));
        return m;
    }

    /** Runs per day (in the zone) with their figures, from quarter-hour groups. */
    static List<Map<String, Object>> byDay(RunFigures.Result rows, ZoneId zone) {
        TreeMap<String, Sums> days = new TreeMap<>(rows.by(r -> RunFigures.dayOf(r.bucket(), zone)));
        return rowsOf(days, "day");
    }

    /** When runs ran (an activity heatmap): runs and failed runs per weekday (Monday first) and hour, in the viewer's time zone. */
    static Map<String, Object> byHour(RunFigures.Result rows, ZoneId zone) {
        long[][] all = new long[7][24], failed = new long[7][24];
        for (RunFigures.Row r : rows.rows()) {
            ZonedDateTime t = r.bucket().atZone(zone);
            int d = t.getDayOfWeek().getValue() - 1, h = t.getHour();
            all[d][h] += r.sums().runs;
            failed[d][h] += r.sums().failed;
        }
        List<Object> a = new ArrayList<>(), f = new ArrayList<>();
        for (int d = 0; d < 7; d++) { a.add(Arrays.stream(all[d]).boxed().toList()); f.add(Arrays.stream(failed[d]).boxed().toList()); }
        return Map.of("time_zone", zone.getId(), "runs", a, "failed", f);
    }

    /** The Operations page: everything for the period at once (previous=0 leaves out the period before, which Overview does not show). */
    public Map<String, Object> overview(User by, Map<String, String> q) {
        ctx.require(by, "analytics.view", "view operations analytics");
        return keptFor(by, "overview", q, () -> overviewNow(by, q));
    }

    private Map<String, Object> overviewNow(User by, Map<String, String> q) {
        RunFigures.Query query = query(q);
        ZoneId zone = zone(q.get("tz"));
        int top = Math.max(1, Math.min(100, intOr(q.get("top"), 10)));
        RunFigures.Result time = figures().rows(by, query, List.of("bucket"));
        RunFigures.Result bots = figures().rows(by, query, List.of("bot_path", "error_code"));
        Sums total = time.total();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("totals", total.stats());
        long[] counts = total.distribution();
        List<Object> dist = new ArrayList<>();
        for (int i = 0; i < counts.length; i++) dist.add(Map.of("bucket", BUCKET_LABELS.get(i), "runs", counts[i]));
        m.put("duration_distribution", dist);
        m.put("by_day", byDay(time, zone));
        List<Map<String, Object>> perBot = rowsOf(bots.by(r -> r.get("bot_path")), "bot_path");
        m.put("most_run", perBot.stream().sorted(by("runs")).limit(top).toList());
        m.put("longest", perBot.stream().filter(x -> x.get("avg_ms") != null).sorted(by("avg_ms")).limit(top).toList());
        m.put("most_failed", mostFailed(bots, perBot).stream().limit(top).toList());
        m.put("failure_reasons", failureReasons(bots).stream().limit(top).toList());
        m.put("by_hour", byHour(time, zone));
        // the same figures for the period just before, as long as this one (for "compared with before")
        if (!"0".equals(q.get("previous"))) {
            Instant from = query.from(), to = query.to();
            m.put("previous", figures().rows(by, query.period(from.minus(Duration.between(from, to)), from), List.of()).total().stats());
        }
        Map<String, String> names = runnerNames();
        RunFigures.Result runners = figures().rows(by, query, List.of("device_id"));
        m.put("by_runner", rowsOf(runners.by(r -> r.get("device_id").isEmpty() ? "(none)" : names.getOrDefault(r.get("device_id"), r.get("device_id"))), "runner")
                .stream().sorted(by("total_ms")).toList());
        m.put("by_source", rowsOf(figures().rows(by, query, List.of("source")).by(r -> r.get("source")), "source").stream().sorted(by("runs")).toList());
        boolean counting = time.counting() || bots.counting();
        m.put("period", Map.of("runs_counted", total.runs, "capped", counting, "counting", counting, "from", query.from().toString(), "to", query.to().toString()));
        return m;
    }

    static List<Map<String, Object>> mostFailed(RunFigures.Result bots, List<Map<String, Object>> perBot) {
        Map<String, Map<String, Long>> codes = new HashMap<>();
        for (RunFigures.Row r : bots.rows()) if (r.sums().failed > 0)
            codes.computeIfAbsent(r.get("bot_path"), k -> new HashMap<>()).merge(r.get("error_code").isEmpty() ? "UNKNOWN" : r.get("error_code"), r.sums().failed, Long::sum);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> b : perBot) {
            if (((Number) b.get("failed")).longValue() == 0) continue;
            Map<String, Object> m = new LinkedHashMap<>(b);
            long finished = ((Number) b.get("success")).longValue() + ((Number) b.get("failed")).longValue();
            m.put("failure_rate", Math.round(1000.0 * ((Number) b.get("failed")).longValue() / finished) / 10.0);
            m.put("top_errors", codes.getOrDefault((String) b.get("bot_path"), Map.of()).entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed()).limit(3)
                    .map(e -> e.getKey() + " (" + e.getValue() + ")").toList());
            out.add(m);
        }
        out.sort(by("failed"));
        return out;
    }

    /** Why runs failed, across all agents (the top failure reasons): each error code with its runs, agents and last time. */
    static List<Map<String, Object>> failureReasons(RunFigures.Result bots) {
        Map<String, Map<String, Long>> agents = new HashMap<>();
        Map<String, Instant> last = new HashMap<>();
        for (RunFigures.Row r : bots.rows()) {
            if (r.sums().failed == 0) continue;
            String code = r.get("error_code").isEmpty() ? "UNKNOWN" : r.get("error_code");
            agents.computeIfAbsent(code, k -> new HashMap<>()).merge(r.get("bot_path"), r.sums().failed, Long::sum);
            if (r.sums().last != null) last.merge(code, r.sums().last, (a, b) -> a.isAfter(b) ? a : b);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (var e : agents.entrySet()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", e.getKey());
            m.put("runs", e.getValue().values().stream().mapToLong(Long::longValue).sum());
            m.put("agents", e.getValue().size());
            m.put("agent", e.getValue().entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null));   // the one failing with it most
            m.put("last", last.get(e.getKey()) == null ? null : last.get(e.getKey()).toString());
            out.add(m);
        }
        out.sort(by("runs"));
        return out;
    }

    /**
     * Runner capacity (utilisation): for the period, each runner's busy
     * time (its runs' running time inside the period, a run still going counted up to now), its share of the time it was
     * there to work and how long its runs waited to start; the share of runner time in use per weekday and hour and the
     * busy hours per day (in the time zone tz); how long runs waited to start (average and 95%); and the busy time as
     * full-time people (40 hours a week). Runner figures: every run counts, and no agent is named.
     *
     * <p>Monitor review OP4: a runner's available time is the time it was seen (its 5-minute samples) in the period, not
     * "switched on now"; with no samples kept (history off) it is the whole period for the runners switched on. Runs are
     * read in time order, at most MAX_ROWS, and capped says when there were more.
     */
    /** Run states that are still going: only these count as busy until now when a run has no finish time. */
    private static final Set<String> ACTIVE = Set.of("running", "paused", "claimed", "starting");

    public Map<String, Object> capacity(User by, Map<String, String> q) {
        ctx.require(by, "analytics.view", "view runner capacity");
        Instant[] pd = period(q);
        Instant from = pd[0], to = pd[1].isAfter(now()) ? now() : pd[1];
        ZoneId zone = zone(q.get("tz"));
        long[][] busy = new long[7][24], slots = new long[7][24];
        Map<String, Long> perDay = new TreeMap<>();
        Map<String, long[]> per = new LinkedHashMap<>();   // device: busy ms, runs, wait ms total, waited runs
        List<Long> waits = new ArrayList<>();
        // a runner pool (29 Nov 2026, step 8): only its runners count, in every figure
        Set<String> pool = poolDevices(q.get("pool"));
        for (Map<String, Object> d : db.query("SELECT id FROM devices WHERE enabled = ?", true))
            if (pool == null || pool.contains((String) d.get("id"))) per.put((String) d.get("id"), new long[4]);
        int enabled = per.size();
        long period0 = Math.max(1, Duration.between(from, to).toMillis()), bucket = Math.max(1, period0 / TREND_POINTS);
        Map<String, long[]> trend = new HashMap<>();   // device: busy ms in each of TREND_POINTS equal parts of the period
        boolean capped = false;
        List<Map<String, Object>> busyRuns = db.query("SELECT device_id, status, created, started, finished FROM runs WHERE started IS NOT NULL AND started < ? AND (finished IS NULL OR finished > ?) ORDER BY started LIMIT " + (MAX_ROWS + 1), to, from);
        if (busyRuns.size() > MAX_ROWS) { capped = true; busyRuns = busyRuns.subList(0, MAX_ROWS); }
        for (Map<String, Object> r : busyRuns) {
            // a run that ended without a finish time (a lost runner) is not busy until now; only runs still going are (13 Nov 2026: 189.9%)
            if (r.get("finished") == null && !ACTIVE.contains(String.valueOf(r.get("status")))) continue;
            if (pool != null && !pool.contains((String) r.get("device_id"))) continue;
            if (r.get("device_id") == null) continue;
            Instant s = Instant.parse(String.valueOf(r.get("started"))), e = r.get("finished") == null ? to : Instant.parse(String.valueOf(r.get("finished")));
            long[] c = per.computeIfAbsent((String) r.get("device_id"), k -> new long[4]);
            long[] tr = trend.computeIfAbsent((String) r.get("device_id"), k -> new long[TREND_POINTS]);
            for (long t0 = Math.max(s.toEpochMilli(), from.toEpochMilli()), t1 = Math.min(e.toEpochMilli(), to.toEpochMilli()); t0 < t1; ) {
                int i = (int) Math.min(TREND_POINTS - 1, (t0 - from.toEpochMilli()) / bucket);
                long end = i == TREND_POINTS - 1 ? t1 : Math.min(t1, from.toEpochMilli() + (i + 1) * bucket);
                tr[i] += end - t0;
                t0 = end;
            }
            Instant created = Instant.parse(String.valueOf(r.get("created")));
            if (!created.isBefore(from)) { c[1]++; long w = Math.max(0, Duration.between(created, s).toMillis()); c[2] += w; c[3]++; waits.add(w); }
            Instant a = s.isBefore(from) ? from : s, z = e.isAfter(to) ? to : e;
            while (a.isBefore(z)) {   // split the running time into the hours it falls in
                ZonedDateTime t = a.atZone(zone);
                Instant next = t.truncatedTo(java.time.temporal.ChronoUnit.HOURS).plusHours(1).toInstant();
                Instant end = next.isBefore(z) ? next : z;
                long ms = Duration.between(a, end).toMillis();
                busy[t.getDayOfWeek().getValue() - 1][t.getHour()] += ms;
                perDay.merge(t.toLocalDate().toString(), ms, Long::sum);
                c[0] += ms;
                a = end;
            }
        }
        for (ZonedDateTime t = from.atZone(zone).truncatedTo(java.time.temporal.ChronoUnit.HOURS); t.toInstant().isBefore(to); t = t.plusHours(1))
            slots[t.getDayOfWeek().getValue() - 1][t.getHour()]++;
        // per runner: how each runner's runs of the period ended, its last run and its most common error (grouped in SQL)
        Map<String, long[]> ends = new HashMap<>();   // device: succeeded, failed, stopped
        Map<String, String> lastRun = new HashMap<>();
        Map<String, Map<String, Long>> errors = new HashMap<>();
        Map<String, Long> allErrors = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT device_id, status, COUNT(*) AS n, MAX(created) AS last FROM runs WHERE device_id IS NOT NULL AND created >= ? AND created < ? GROUP BY device_id, status", from, to)) {
            String dev = (String) r.get("device_id"), status = String.valueOf(r.get("status"));
            if (pool != null && !pool.contains(dev)) continue;
            per.computeIfAbsent(dev, k -> new long[4]);
            long n = ((Number) r.get("n")).longValue();
            long[] e = ends.computeIfAbsent(dev, k -> new long[3]);
            if (status.equals("success")) e[0] += n; else if (status.equals("failed")) e[1] += n; else if (status.equals("stopped")) e[2] += n;
            String last = String.valueOf(r.get("last"));
            if (last.compareTo(lastRun.getOrDefault(dev, "")) > 0) lastRun.put(dev, last);
        }
        for (Map<String, Object> r : db.query("SELECT device_id, error FROM runs WHERE device_id IS NOT NULL AND status = 'failed' AND created >= ? AND created < ? ORDER BY created DESC LIMIT " + MAX_ROWS, from, to)) {
            String dev = (String) r.get("device_id");
            if (pool != null && !pool.contains(dev)) continue;
            String code = Objects.requireNonNullElse(errorCode(r.get("error")), "UNKNOWN");
            errors.computeIfAbsent(dev, k -> new HashMap<>()).merge(code, 1L, Long::sum);
            allErrors.merge(code, 1L, Long::sum);
        }
        Map<String, Map<String, Object>> devices = new HashMap<>();
        for (Map<String, Object> d : db.query("SELECT id, name, os, enabled, last_seen FROM devices")) devices.put((String) d.get("id"), d);
        int online = 0, offline = 0;
        for (Map<String, Object> d : devices.values()) {
            if (!Boolean.TRUE.equals(d.get("enabled"))) continue;
            if (d.get("last_seen") != null && Instant.parse(d.get("last_seen").toString()).isAfter(now().minus(ONLINE))) online++; else offline++;
        }
        long period = period0, total = 0;
        Map<String, long[]> usage = new HashMap<>();   // device: cpu sum, cpu n, cpu peak, mem sum, mem n, mem peak, samples
        for (Map<String, Object> x : db.query("SELECT device_id, COUNT(*) AS n, SUM(cpu_pct) AS cs, COUNT(cpu_pct) AS cn, MAX(cpu_pct) AS cp, SUM(mem_pct) AS ms, COUNT(mem_pct) AS mn, MAX(mem_pct) AS mp "
                + "FROM runner_samples WHERE ts >= ? AND ts < ? GROUP BY device_id", from, to)) {
            long[] u = usage.computeIfAbsent((String) x.get("device_id"), k -> new long[7]);
            u[0] = num(x.get("cs")); u[1] = num(x.get("cn")); u[2] = num(x.get("cp")); u[3] = num(x.get("ms")); u[4] = num(x.get("mn")); u[5] = num(x.get("mp")); u[6] = num(x.get("n"));
        }
        // OP4: the time each runner was there to work: its samples (one per 5 minutes while it is seen), or the whole period without history
        boolean sampled = usage.values().stream().anyMatch(u -> u[6] > 0);
        long sampleMs = SAMPLE_MS;
        long availableAll = 0;
        List<Map<String, Object>> runners = new ArrayList<>();
        for (var e : per.entrySet()) {
            long[] c = e.getValue();
            total += c[0];
            long[] u = usage.get(e.getKey());
            Map<String, Object> d = devices.get(e.getKey());
            boolean switchedOn = d != null && Boolean.TRUE.equals(d.get("enabled"));
            long available = sampled ? Math.min(period, Math.max(c[0], (u == null ? 0 : u[6]) * sampleMs)) : switchedOn || c[0] > 0 ? period : 0;
            availableAll += available;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("device_id", e.getKey()); m.put("busy_ms", c[0]); m.put("runs", c[1]);
            m.put("available_ms", available);
            m.put("use", available == 0 ? null : Math.min(100.0, Math.round(1000.0 * c[0] / available) / 10.0));   // a share of its time there: never above 100%
            m.put("avg_wait_ms", c[3] == 0 ? null : c[2] / c[3]);
            m.put("name", d == null ? null : d.get("name"));
            m.put("os", d == null ? null : d.get("os"));
            boolean on = d != null && d.get("last_seen") != null && Instant.parse(d.get("last_seen").toString()).isAfter(now().minus(ONLINE));
            m.put("status", d == null ? "removed" : !Boolean.TRUE.equals(d.get("enabled")) ? "disabled" : on ? "online" : "offline");
            long[] end = ends.getOrDefault(e.getKey(), new long[3]);
            m.put("success", end[0]); m.put("failed", end[1]); m.put("stopped", end[2]);
            m.put("last_run", lastRun.get(e.getKey()));
            m.put("top_error", errors.getOrDefault(e.getKey(), Map.of()).entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null));
            // its CPU and memory over the period (kept every 5 minutes) and how busy it was across the period
            m.put("cpu_avg", u == null || u[1] == 0 ? null : u[0] / u[1]);
            m.put("cpu_peak", u == null || u[1] == 0 ? null : u[2]);
            m.put("mem_avg", u == null || u[4] == 0 ? null : u[3] / u[4]);
            m.put("mem_peak", u == null || u[4] == 0 ? null : u[5]);
            long[] tr = trend.getOrDefault(e.getKey(), new long[TREND_POINTS]);
            List<Double> points = new ArrayList<>();
            for (int i = 0; i < TREND_POINTS; i++) {
                long len = i == TREND_POINTS - 1 ? period0 - bucket * (TREND_POINTS - 1) : bucket;
                points.add(Math.min(100.0, Math.round(1000.0 * tr[i] / Math.max(1, len)) / 10.0));
            }
            m.put("trend", points);
            runners.add(m);
        }
        runners.sort(by("busy_ms"));
        List<Object> heat = new ArrayList<>();
        for (int d = 0; d < 7; d++) {
            List<Object> row = new ArrayList<>();
            for (int h = 0; h < 24; h++) row.add(slots[d][h] == 0 || enabled == 0 ? null : Math.min(100.0, Math.round(1000.0 * busy[d][h] / (3_600_000.0 * slots[d][h] * enabled)) / 10.0));
            heat.add(row);
        }
        Collections.sort(waits);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("from", from.toString()); m.put("to", to.toString());
        m.put("runners", runners);
        m.put("enabled_runners", enabled);
        m.put("busy_ms", total);
        m.put("available_ms", availableAll);
        m.put("use", availableAll == 0 ? null : Math.min(100.0, Math.round(1000.0 * total / (double) availableAll) / 10.0));
        m.put("full_time_people", Math.round(10.0 * total / (period * 40.0 / 168.0)) / 10.0);
        m.put("avg_wait_ms", waits.isEmpty() ? null : waits.stream().mapToLong(Long::longValue).sum() / waits.size());
        m.put("p95_wait_ms", waits.isEmpty() ? null : percentile(waits, 95));
        m.put("waiting_now", ctx.count("SELECT COUNT(*) AS n FROM runs WHERE status = 'queued'"));
        m.put("online", online);
        m.put("offline", offline);
        m.put("schedules", ctx.count("SELECT COUNT(*) AS n FROM schedules WHERE enabled = TRUE"));
        Map<String, Object> next = db.one("SELECT MIN(next_run) AS next_run FROM schedules WHERE enabled = TRUE");
        m.put("next_schedule", next == null || next.get("next_run") == null ? null : String.valueOf(next.get("next_run")));
        List<Map<String, Object>> top = new ArrayList<>();
        allErrors.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed()).limit(10)
            .forEach(x -> top.add(Map.of("code", x.getKey(), "runs", x.getValue())));
        m.put("top_errors", top);
        m.put("heat", Map.of("time_zone", zone.getId(), "use", heat));
        m.put("pool", q.get("pool") == null || q.get("pool").isBlank() ? null : q.get("pool"));
        List<Object> days = new ArrayList<>();
        for (var e : perDay.entrySet()) days.add(Map.of("day", e.getKey(), "busy_ms", e.getValue()));
        m.put("by_day", days);
        m.put("capped", capped);
        return m;
    }

    private static long num(Object v) { return v instanceof Number n ? n.longValue() : 0; }

    /**
     * Work queue insights (queue monitoring, service levels and queue composition):
     * for each queue the caller may see, the items waiting now, overdue and at risk (waiting more than three
     * quarters of the target time), the oldest waiting; for the period, items added and finished, completed and failed,
     * the share finished within the target time, items finished an hour, average handling time (the run's running time)
     * and wait to start, the failures by error code, items added and finished per day (in tz); and the runners needed to
     * clear what waits within the target time (waiting items x average handling time / target time).
     *
     * <p>Monitor review OP8: counts, oldest items and items added are grouped queries across all queues (they were about
     * seven queries per queue each minute); only overdue and at risk stay per queue, for queues with a target time.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> queues(User by, Map<String, String> q) {
        ctx.require(by, "queues.view", "view work queues");
        Instant[] pd = period(q);
        Instant from = pd[0], to = pd[1], now = now();
        ZoneId zone = zone(q.get("tz"));
        double hours = Math.max(1.0 / 60, Duration.between(from, to).toMinutes() / 60.0);
        List<Map<String, Object>> shown = new ArrayList<>();
        for (Map<String, Object> qu : db.query("SELECT id, name, sla_minutes, processing, bot_path, pool_id, sla_pause_deferred FROM queues ORDER BY name"))
            if (ctx.queueAllows(by, (String) qu.get("id"), "view")) shown.add(qu);
        if (shown.isEmpty()) return Map.of("queues", List.of(), "from", from.toString(), "to", to.toString(), "time_zone", zone.getId());
        Set<String> ids = new HashSet<>();
        for (Map<String, Object> qu : shown) ids.add((String) qu.get("id"));
        // counts by status and the oldest waiting item, every queue at once
        Map<String, Map<String, Object>> counts = new HashMap<>();
        Map<String, String> oldest = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT queue_id, status, COUNT(*) AS n, MIN(created) AS t FROM queue_items GROUP BY queue_id, status")) {
            String id = (String) r.get("queue_id");
            if (!ids.contains(id)) continue;
            counts.computeIfAbsent(id, k -> emptyCounts()).put((String) r.get("status"), r.get("n"));
            String st = String.valueOf(r.get("status"));
            if ((st.equals("new") || st.equals("retry")) && r.get("t") != null) oldest.merge(id, String.valueOf(r.get("t")), (a, b) -> a.compareTo(b) <= 0 ? a : b);
        }
        // items added in the period, per queue and day
        Map<String, Long> added = new HashMap<>();
        Map<String, Map<String, long[]>> days = new HashMap<>();   // queue: day: added, finished
        for (Map<String, Object> r : db.query("SELECT queue_id, created FROM queue_items WHERE created >= ? AND created < ?", from, to)) {
            String id = (String) r.get("queue_id");
            if (!ids.contains(id)) continue;
            added.merge(id, 1L, Long::sum);
            days.computeIfAbsent(id, k -> new TreeMap<>()).computeIfAbsent(Instant.parse(String.valueOf(r.get("created"))).atZone(zone).toLocalDate().toString(), k -> new long[2])[0]++;
        }
        // items finished in the period with their runs, every queue at once
        Map<String, long[]> done = new HashMap<>();   // ok, failed, in time, handled, handle ms, waited, wait ms
        Map<String, Map<String, Long>> errors = new HashMap<>();
        Map<String, Integer> sla = new HashMap<>();
        for (Map<String, Object> qu : shown) sla.put((String) qu.get("id"), qu.get("sla_minutes") instanceof Number n ? n.intValue() : 0);
        for (Map<String, Object> r : db.query("SELECT i.queue_id, i.status, i.error, i.created, i.finished, r.started, r.duration_ms FROM queue_items i LEFT JOIN runs r ON r.id = i.run_id "
                + "WHERE i.finished >= ? AND i.finished < ? AND i.status IN ('success', 'failed')", from, to)) {
            String id = (String) r.get("queue_id");
            if (!ids.contains(id)) continue;
            long[] c = done.computeIfAbsent(id, k -> new long[7]);
            Instant created = Instant.parse(String.valueOf(r.get("created"))), finished = Instant.parse(String.valueOf(r.get("finished")));
            days.computeIfAbsent(id, k -> new TreeMap<>()).computeIfAbsent(finished.atZone(zone).toLocalDate().toString(), k -> new long[2])[1]++;
            if ("success".equals(r.get("status"))) c[0]++;
            else {
                c[1]++;
                String code = "UNKNOWN";
                if (r.get("error") != null) { try { Object e = JsonLite.parse((String) r.get("error")); if (e instanceof Map<?, ?> em && em.get("code") != null) code = String.valueOf(em.get("code")); } catch (RuntimeException ignored) { code = "ERROR"; } }
                errors.computeIfAbsent(id, k -> new HashMap<>()).merge(code, 1L, Long::sum);
            }
            int s = sla.getOrDefault(id, 0);
            if (s > 0 && !finished.isAfter(created.plus(Duration.ofMinutes(s)))) c[2]++;
            if (r.get("duration_ms") instanceof Number d) { c[3]++; c[4] += d.longValue(); }
            if (r.get("started") != null) { c[5]++; c[6] += Math.max(0, Duration.between(created, Instant.parse(String.valueOf(r.get("started")))).toMillis()); }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> qu : shown) {
            String id = (String) qu.get("id");
            int s = sla.get(id);
            Map<String, Object> m = new LinkedHashMap<>(qu);
            Map<String, Object> cnt = counts.getOrDefault(id, emptyCounts());
            m.put("counts", cnt);
            long waiting = num(cnt.get("new")) + num(cnt.get("retry"));
            m.put("waiting", waiting);
            m.put("oldest_waiting", oldest.get(id));
            if (s > 0) {
                String open = ModuleContext.queueSlaStatuses(qu.get("sla_pause_deferred"));   // run review Q2
                m.put("overdue", ctx.count("SELECT COUNT(*) AS n FROM queue_items WHERE queue_id = ? AND status IN (" + open + ") AND created < ?", id, now.minus(Duration.ofMinutes(s))));
                m.put("at_risk", ctx.count("SELECT COUNT(*) AS n FROM queue_items WHERE queue_id = ? AND status IN (" + open + ") AND created >= ? AND created < ?",
                        id, now.minus(Duration.ofMinutes(s)), now.minus(Duration.ofSeconds(s * 45L))));
            }
            m.put("added", added.getOrDefault(id, 0L));
            long[] c = done.getOrDefault(id, new long[7]);
            long finished = c[0] + c[1];
            m.put("finished", finished); m.put("success", c[0]); m.put("failed", c[1]);
            m.put("success_rate", RunFigures.successRate(c[0], c[1]));
            m.put("in_time_rate", s == 0 || finished == 0 ? null : Math.round(1000.0 * c[2] / finished) / 10.0);
            m.put("per_hour", Math.round(10.0 * finished / hours) / 10.0);
            Long aht = c[3] == 0 ? null : c[4] / c[3];
            m.put("avg_handling_ms", aht);
            m.put("avg_wait_ms", c[5] == 0 ? null : c[6] / c[5]);
            m.put("runners_needed", s > 0 && aht != null && waiting > 0 ? (long) Math.ceil((double) waiting * aht / (s * 60_000.0)) : null);
            m.put("errors", errors.getOrDefault(id, Map.of()).entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed()).limit(5).map(e -> Map.of("code", e.getKey(), "items", e.getValue())).toList());
            List<Object> byDay = new ArrayList<>();
            for (var e : days.getOrDefault(id, Map.of()).entrySet()) byDay.add(Map.of("day", e.getKey(), "added", e.getValue()[0], "finished", e.getValue()[1]));
            m.put("by_day", byDay);
            out.add(m);
        }
        return Map.of("queues", out, "from", from.toString(), "to", to.toString(), "time_zone", zone.getId());
    }

    /** A queue's item counts with every status present (as the kernel's queue counts give them). */
    private static Map<String, Object> emptyCounts() {
        Map<String, Object> c = new LinkedHashMap<>();
        for (String s : List.of("new", "in_progress", "success", "failed", "retry", "deferred", "abandoned")) c.put(s, 0L);
        return c;
    }

    /**
     * Value (return on investment): for the period, the hours of manual work the agents' successful runs saved and the
     * money (hours x the cost of an hour), per agent, work queue and top folder, per day (in tz), the same totals for the
     * period before, and the hours as full-time people (40 hours a week). A run counts once, so work queues are not
     * counted again. Only agents the caller may see.
     *
     * <p>Monitor review BU3-BU5: counted by the figures' one rule (RunFigures): each successful run's minutes saved and
     * cost of an hour were fixed on the run when it ended, so a later rate change does not rewrite history; an agent or
     * queue whose rate changed says when (rate_changed). Read from the rollup (no cap); counting says older runs are still
     * being counted.
     */
    public Map<String, Object> value(User by, Map<String, String> q) {
        ctx.require(by, "analytics.view", "view the value of automation");
        return valueNow(by, q);   // not kept: a changed rate shows at once (the page does not refresh by itself)
    }

    private Map<String, Object> valueNow(User by, Map<String, String> q) {
        RunFigures.Query query = query(q).finishedOnly();
        RunFigures.Rates s = figures().rates();
        ZoneId zone = zone(q.get("tz"));
        RunFigures.Result res = figures().rows(by, query, List.of("bot_path", "queue_id", "bucket", "status"));
        List<RunFigures.Row> ok = res.rows().stream().filter(r -> "success".equals(r.status())).toList();
        RunFigures.Result okRes = new RunFigures.Result(ok, res.counting());
        Sums total = okRes.total();
        Map<String, Sums> agents = new TreeMap<>(okRes.by(r -> r.get("bot_path")));
        Map<String, Sums> folders = new TreeMap<>(okRes.by(r -> r.get("bot_path").contains("/") ? r.get("bot_path").substring(0, r.get("bot_path").indexOf('/')) : "(top)"));
        Map<String, Sums> days = new TreeMap<>(okRes.by(r -> RunFigures.dayOf(r.bucket(), zone)));
        Map<String, Sums> queues = okRes.by(r -> r.get("queue_id").isEmpty() ? null : r.get("queue_id"));
        Instant[] pd = { query.from(), query.to() };
        Map<String, Instant> changed = figures().rateChanges(pd[0]);
        double periodDays = Math.max(1.0 / 1440, Duration.between(pd[0], pd[1]).toMinutes() / 1440.0);
        List<Map<String, Object>> perAgent = new ArrayList<>();
        for (var e : agents.entrySet()) {
            Map<String, Object> m = valueRow(e.getValue());
            String bot = e.getKey();
            m.put("bot_path", bot);
            m.put("minutes_each", s.minutesOf(bot));
            m.put("own_value", s.minutes.containsKey(bot));
            m.put("hourly_cost", s.costOf(bot));
            m.put("own_cost", s.cost.containsKey(bot));
            Integer est = s.estimate.get(bot);
            m.put("estimated_runs_month", est);
            m.put("estimated_hours_month", est == null ? null : Math.round(est * s.minutesOf(bot) / 6.0) / 10.0);
            m.put("actual_hours_month", Math.round(e.getValue().minutes / 60.0 * 30 / periodDays * 10) / 10.0);
            Instant ch = changed.get(bot);
            m.put("rate_changed", ch != null && ch.isBefore(pd[1]) ? ch.toString() : null);
            perAgent.add(m);
        }
        perAgent.sort(by("minutes"));
        List<Map<String, Object>> perQueue = new ArrayList<>();
        for (var e : s.queues.entrySet()) {
            if (!ctx.queueAllows(by, e.getKey(), "view")) continue;
            Map<String, Object> m = valueRow(queues.getOrDefault(e.getKey(), new Sums()));
            m.put("queue_id", e.getKey());
            m.put("name", e.getValue().get("name"));
            m.put("minutes_each", e.getValue().get("minutes_saved"));
            m.put("hourly_cost", e.getValue().get("hourly_cost"));
            Instant ch = changed.get("queue:" + e.getKey());
            m.put("rate_changed", ch != null && ch.isBefore(pd[1]) ? ch.toString() : null);
            perQueue.add(m);
        }
        List<Map<String, Object>> perFolder = new ArrayList<>();
        for (var e : folders.entrySet()) { Map<String, Object> m = valueRow(e.getValue()); m.put("folder", e.getKey()); perFolder.add(m); }
        perFolder.sort(by("minutes"));
        List<Map<String, Object>> perDay = new ArrayList<>();
        for (var e : days.entrySet()) { Map<String, Object> m = valueRow(e.getValue()); m.put("day", e.getKey()); perDay.add(m); }
        // the period before, as long as this one
        long[] prev = saved(by, query.period(pd[0].minus(Duration.between(pd[0], pd[1])), pd[0]));
        // this year so far (in tz), for the goal, and at this pace by its end
        ZonedDateTime nowZ = now().atZone(zone);
        Instant jan1 = nowZ.withDayOfYear(1).truncatedTo(java.time.temporal.ChronoUnit.DAYS).toInstant();
        long[] ytd = saved(by, query.period(jan1, now().plusMillis(1)));
        double yearShare = Math.max(1e-6, Duration.between(jan1, now()).toMinutes() / (double) Duration.between(jan1, nowZ.plusYears(1).withDayOfYear(1).truncatedTo(java.time.temporal.ChronoUnit.DAYS).toInstant()).toMinutes());
        Map<String, Object> goal = new LinkedHashMap<>();
        goal.put("hours", ctx.intSetting("value_goal_hours"));
        goal.put("money", ((Number) ctx.setting("value_goal_money")).longValue());
        goal.put("year_hours", RunFigures.hours(ytd[0]));
        goal.put("year_money", RunFigures.money(ytd[1]));
        goal.put("pace_hours", Math.round(ytd[0] / 6.0 / yearShare) / 10.0);
        goal.put("pace_money", Math.round(ytd[1] / 60.0 / yearShare));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("currency", String.valueOf(ctx.setting("currency")));
        m.put("hourly_cost", s.defaultCost);
        m.put("default_minutes_saved", s.defaultMinutes);
        m.put("successful_runs", total.success);
        m.put("hours", RunFigures.hours(total.minutes));
        m.put("money", RunFigures.money(total.money60));
        m.put("full_time_people", Math.round(10.0 * (total.minutes / 60.0) / (periodDays * 24 * 40.0 / 168.0)) / 10.0);
        m.put("previous_hours", RunFigures.hours(prev[0]));
        m.put("previous_money", RunFigures.money(prev[1]));
        m.put("agents", perAgent);
        m.put("queues", perQueue);
        m.put("folders", perFolder);
        m.put("by_day", perDay);
        m.put("goal", goal);
        m.put("counting", res.counting());
        m.put("from", pd[0].toString());
        m.put("to", pd[1].toString());
        return m;
    }

    /** Minutes saved and minutes x cost of an hour over a period, counted as value() counts them. */
    private long[] saved(User by, RunFigures.Query query) {
        Sums t = figures().rows(by, query, List.of()).by(RunFigures.Row::status).getOrDefault("success", new Sums());
        return new long[] { t.minutes, t.money60 };
    }

    private static Map<String, Object> valueRow(Sums c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("runs", c.success); m.put("minutes", c.minutes);
        m.put("hours", RunFigures.hours(c.minutes));
        m.put("money", RunFigures.money(c.money60));
        m.put("run_hours", Math.round(c.msSum / 360_000.0) / 10.0);
        return m;
    }

    public static String dayIn(String created, ZoneId zone) {
        try { return Instant.parse(created).atZone(zone).toLocalDate().toString(); } catch (DateTimeException e) { return created.substring(0, Math.min(10, created.length())); }
    }

    /** One agent: its totals and timing, runs per day (in tz), the errors it fails with, its runners and its last runs. */
    public Map<String, Object> agent(User by, String path, Map<String, String> q) {
        ctx.requirePathAccess(by, path, "view", "view agent statistics");
        ctx.require(by, "analytics.view", "view agent statistics");
        RunFigures.Query query = query(q).bot(path);
        RunFigures.Result res = figures().rows(by, query, List.of("bucket", "device_id", "error_code"));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("bot_path", path);
        m.put("totals", res.total().stats());
        m.put("by_day", byDay(res, zone(q.get("tz"))));
        Map<String, Long> codes = new TreeMap<>();
        for (RunFigures.Row r : res.rows()) if (r.sums().failed > 0) codes.merge(r.get("error_code").isEmpty() ? "UNKNOWN" : r.get("error_code"), r.sums().failed, Long::sum);
        m.put("errors", codes.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed()).map(e -> Map.of("code", e.getKey(), "runs", e.getValue())).toList());
        Map<String, String> names = runnerNames();
        m.put("by_runner", rowsOf(res.by(r -> r.get("device_id").isEmpty() ? "(none)" : names.getOrDefault(r.get("device_id"), r.get("device_id"))), "runner"));
        // its last run and last failure in the period, newest first (single runs)
        Map<String, Object> last = db.one("SELECT id, status, created FROM runs WHERE bot_path = ? AND created >= ? AND created < ? ORDER BY created DESC LIMIT 1", path, query.from(), query.to());
        Map<String, Object> fail = db.one("SELECT id, created, error FROM runs WHERE bot_path = ? AND status = 'failed' AND created >= ? AND created < ? ORDER BY created DESC LIMIT 1", path, query.from(), query.to());
        m.put("last_run", last == null ? null : Map.of("id", last.get("id"), "status", String.valueOf(last.get("status")), "created", String.valueOf(last.get("created"))));
        m.put("last_failure", fail == null ? null : Map.of("id", fail.get("id"), "created", String.valueOf(fail.get("created")), "code", String.valueOf(errorCode(fail.get("error")))));
        m.put("counting", res.counting());
        return m;
    }

    /**
     * Business > Agents: every agent the caller may see whose runs in the period returned outputs, with the outputs'
     * names (KPI-marked first), its runs, the runs that returned a value, and its last run.
     *
     * <p>Monitor review BU10: from the figures (runs and runs with values per agent) and the output names kept as runs
     * end, not from every run; searched (q), sorted (sort: agent, runs, values, last; dir) and paged (page, limit) on the
     * server; total is every agent that matches.
     */
    public Map<String, Object> businessAgents(User by, Map<String, String> q) {
        ctx.require(by, "analytics.view", "view business agents");
        RunFigures.Query query = query(q);
        Map<String, Sums> counts = figures().rows(by, query, List.of("bot_path")).by(r -> r.get("bot_path"));
        Map<String, Set<String>> names = new TreeMap<>();
        for (Map<String, Object> r : db.query("SELECT bot_path, name FROM run_output_names WHERE last_seen >= ? AND last_seen < ?", query.from(), query.to())) {
            String bot = (String) r.get("bot_path");
            if (counts.containsKey(bot)) names.computeIfAbsent(bot, k -> new TreeSet<>()).add((String) r.get("name"));
        }
        Map<String, Set<String>> kpis = kpiNames();
        String text = q.get("q") == null ? "" : q.get("q").trim().toLowerCase(Locale.ROOT);
        List<Map<String, Object>> out = new ArrayList<>();
        for (var e : names.entrySet()) {
            Set<String> marked = kpis.getOrDefault(e.getKey(), Set.of());
            List<String> values = new ArrayList<>(e.getValue());
            if (!text.isEmpty() && !e.getKey().toLowerCase(Locale.ROOT).contains(text) && values.stream().noneMatch(v -> v.toLowerCase(Locale.ROOT).contains(text))) continue;
            values.sort(Comparator.comparing((String v) -> !marked.contains(v)).thenComparing(Comparator.naturalOrder()));
            Sums c = counts.get(e.getKey());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("bot_path", e.getKey());
            m.put("values", values);
            m.put("kpis", values.stream().filter(marked::contains).toList());
            m.put("runs", c.runs);
            m.put("runs_with_values", c.withValues);
            m.put("last_run", c.last == null ? null : c.last.toString());
            out.add(m);
        }
        Comparator<Map<String, Object>> cmp = switch (String.valueOf(q.getOrDefault("sort", "values"))) {
            case "agent" -> Comparator.comparing((Map<String, Object> m) -> botName(String.valueOf(m.get("bot_path"))).toLowerCase(Locale.ROOT));
            case "runs" -> Comparator.comparingLong((Map<String, Object> m) -> ((Number) m.get("runs")).longValue());
            case "last" -> Comparator.comparing((Map<String, Object> m) -> String.valueOf(m.get("last_run")));
            default -> Comparator.comparingLong((Map<String, Object> m) -> ((Number) m.get("runs_with_values")).longValue());
        };
        boolean desc = !"asc".equals(q.get("dir")) && !"agent".equals(q.get("sort")) || "desc".equals(q.get("dir"));
        out.sort((desc ? cmp.reversed() : cmp).thenComparing(m -> String.valueOf(m.get("bot_path"))));
        int limit = Math.max(1, Math.min(1000, intOr(q.get("limit"), 1000))), page = Math.max(1, intOr(q.get("page"), 1));
        int total = out.size(), start = Math.min(total, (page - 1) * limit);
        return Map.of("agents", out.subList(start, Math.min(total, start + limit)), "total", total);
    }

    /** KPI names per agent, kept a minute (monitor review BU6: they were read from every KPI value on each request). */
    Map<String, Set<String>> kpiNames() {
        Map.Entry<Instant, Map<String, Set<String>>> k = kpiNames;
        if (k != null && k.getKey().isAfter(now().minusSeconds(60))) return k.getValue();
        Map<String, Set<String>> m = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT DISTINCT bot_path, name FROM kpi_values")) m.computeIfAbsent((String) r.get("bot_path"), x -> new HashSet<>()).add((String) r.get("name"));
        kpiNames = Map.entry(now(), m);
        return m;
    }

    /**
     * An agent's data profile: for each output it returned in the period, its kind (number, text,
     * yes/no, list or mixed), how often it had a value, its ten most common values and how many different values; for
     * numbers the smallest, largest, average and total, and the total per day (in tz). Also the latest 20 runs' values.
     * The latest 5,000 runs of the period with outputs are read (capped says when there were more).
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> variables(User by, String path, Map<String, String> q) {
        ctx.requirePathAccess(by, path, "view", "view agent statistics");
        ctx.require(by, "analytics.view", "view agent statistics");
        Instant[] pd = period(q);
        Map<String, List<Object>> values = new TreeMap<>();
        Map<String, Map<String, Double>> perDay = new HashMap<>();
        List<Map<String, Object>> recent = new ArrayList<>();
        ZoneId zone = zone(q.get("tz"));
        int n = 0;
        List<Map<String, Object>> rows = db.query("SELECT id, status, created, outputs FROM runs WHERE bot_path = ? AND created >= ? AND created < ? AND outputs IS NOT NULL ORDER BY created DESC LIMIT 5001", path, pd[0], pd[1]);
        boolean capped = rows.size() > 5000;
        for (Map<String, Object> r : capped ? rows.subList(0, 5000) : rows) {
            Object o;
            try { o = JsonLite.parse((String) r.get("outputs")); } catch (IllegalArgumentException e) { continue; }
            if (!(o instanceof Map<?, ?> m)) continue;
            n++;
            if (recent.size() < 20) recent.add(Map.of("id", r.get("id"), "status", String.valueOf(r.get("status")), "created", String.valueOf(r.get("created")), "outputs", m));
            String day = dayIn(String.valueOf(r.get("created")), zone);
            for (var e : ((Map<String, Object>) m).entrySet()) {
                values.computeIfAbsent(e.getKey(), k -> new ArrayList<>()).add(e.getValue());
                if (e.getValue() instanceof Number num) perDay.computeIfAbsent(e.getKey(), k -> new TreeMap<>()).merge(day, num.doubleValue(), Double::sum);
            }
        }
        List<Object> out = new ArrayList<>();
        for (var e : values.entrySet()) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("variable", e.getKey());
            List<Object> vals = e.getValue();
            long set = vals.stream().filter(x -> x != null && !"".equals(x)).count();
            v.put("runs_with_value", set);
            v.put("runs", n);
            List<Double> nums = vals.stream().filter(x -> x instanceof Number).map(x -> ((Number) x).doubleValue()).toList();
            if (!nums.isEmpty() && nums.size() == set) {
                v.put("min", nums.stream().mapToDouble(d -> d).min().orElse(0));
                v.put("max", nums.stream().mapToDouble(d -> d).max().orElse(0));
                v.put("avg", Math.round(nums.stream().mapToDouble(d -> d).average().orElse(0) * 100) / 100.0);
                v.put("sum", Math.round(nums.stream().mapToDouble(d -> d).sum() * 100) / 100.0);
                List<Map<String, Object>> days = new ArrayList<>();
                perDay.getOrDefault(e.getKey(), Map.of()).forEach((d, x) -> days.add(Map.of("day", d, "sum", Math.round(x * 100) / 100.0)));
                v.put("by_day", days);
            }
            Set<String> kinds = new HashSet<>();
            for (Object x : vals) if (x != null && !"".equals(x)) kinds.add(x instanceof Number ? "number" : x instanceof Boolean ? "yes/no" : x instanceof List ? "list" : x instanceof Map ? "record" : "text");
            v.put("kind", kinds.isEmpty() ? "empty" : kinds.size() == 1 ? kinds.iterator().next() : "mixed");
            Map<String, Long> counts = new HashMap<>();
            for (Object x : vals) if (x != null && !(x instanceof Map) && !(x instanceof List)) { String s = String.valueOf(x); counts.merge(s.length() > 60 ? s.substring(0, 60) + "\u2026" : s, 1L, Long::sum); }
            v.put("distinct", counts.size());
            v.put("common", counts.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed()).limit(10).map(c -> Map.of("value", c.getKey(), "runs", c.getValue())).toList());
            out.add(v);
        }
        return Map.of("bot_path", path, "runs", n, "variables", out, "recent", recent, "capped", capped);
    }

    /** Who acts for One CommandCenter itself in the Audit trail (anything else that is not a runner is a person, known or not). */
    public static final Set<String> SYSTEM_ACTORS = Set.of("system", "scheduler", "workflow", "webhook", "mcp", "api task", "api key", "ooa vault rekey");

    /** A runner by its name: "agent:PC-1 for alice" is the runner PC-1 acting for alice. */
    public static String runnerOf(String actor) { int i = actor.indexOf(" for "); return actor.startsWith("agent:") && i > 0 ? actor.substring(0, i) : actor; }

    /**
     * Audit figures: for the period, the audit entries by kind of activity (the part of the action
     * before the dot), by who, with each one's kind (a person, a runner or the system; a runner once, whoever it acted
     * for), by result and by day (in tz); the people who acted (sign-in attempts with unknown names count too), the
     * sign-ins and failed sign-ins, the busiest day; and the latest entries that failed or were denied. Filters: actor
     * (a runner with everyone it acted for), kind and result. Needs the Audit trail's permission.
     */
    public Map<String, Object> audit(User by, Map<String, String> q) {
        ctx.require(by, "audit.view", "view audit figures");
        Instant[] pd = period(q);
        ZoneId zone = zone(q.get("tz"));
        List<String> parts = new ArrayList<>(List.of("ts >= ?", "ts <= ?"));
        List<Object> p = new ArrayList<>(List.of(pd[0], pd[1]));
        // who, kind and result take one value or several as a comma list
        List<String> actors0 = listParam(q.get("actor"));
        if (!actors0.isEmpty()) {
            List<String> any = new ArrayList<>();
            for (String actor : actors0) {
                if (actor.startsWith("agent:")) { any.add("actor = ? OR actor LIKE ?"); p.add(actor); p.add(actor.replaceAll("[%_\\[\\]\\\\]", "_") + " for %"); }
                else { any.add("actor = ?"); p.add(actor); }
            }
            parts.add("(" + String.join(" OR ", any) + ")");
        }
        List<String> kinds0 = listParam(q.get("kind"));
        if (!kinds0.isEmpty()) {
            List<String> any = new ArrayList<>();
            for (String k : kinds0) { any.add("action LIKE ?"); p.add(k.replaceAll("[%_\\\\]", "") + ".%"); }
            parts.add("(" + String.join(" OR ", any) + ")");
        }
        List<String> results0 = listParam(q.get("result"));
        if (!results0.isEmpty()) parts.add(sqlIn("result", results0, p));
        String where = String.join(" AND ", parts);
        Map<String, Long> kinds = new HashMap<>(), results = new HashMap<>(), days = new TreeMap<>();
        Map<String, Long> actors = new HashMap<>();
        Set<String> acted = new HashSet<>();
        long entries = 0, signIns = 0, failedSignIns = 0;
        for (Map<String, Object> a : db.query("SELECT ts, actor, action, result FROM audit WHERE " + where + " ORDER BY seq DESC LIMIT " + MAX_ROWS, p.toArray())) {
            entries++;
            String action = String.valueOf(a.get("action")), actor = runnerOf(String.valueOf(a.get("actor"))), result = String.valueOf(a.get("result"));
            int dot = action.indexOf('.');
            kinds.merge(dot < 0 ? action : action.substring(0, dot), 1L, Long::sum);
            results.merge(result, 1L, Long::sum);
            actors.merge(actor, 1L, Long::sum);
            if (isOf(actor).equals("person")) acted.add(actor);
            days.merge(Instant.parse(String.valueOf(a.get("ts"))).atZone(zone).toLocalDate().toString(), 1L, Long::sum);
            if (action.equals("auth.login") || action.startsWith("auth.sso") || action.startsWith("auth.saml")) { signIns++; if (!result.equals("ok")) failedSignIns++; }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("from", pd[0].toString()); m.put("to", pd[1].toString());
        m.put("time_zone", zone.getId());
        m.put("entries", entries);
        m.put("capped", entries >= MAX_ROWS);
        m.put("people", acted.size());
        m.put("sign_ins", signIns);
        m.put("failed_sign_ins", failedSignIns);
        m.put("by_kind", counted(kinds, "kind"));
        List<Map<String, Object>> who = counted(actors, "actor");
        for (Map<String, Object> w : who) {
            String a = (String) w.get("actor");
            w.put("is", isOf(a));
        }
        m.put("by_actor", who);
        m.put("by_result", counted(results, "result"));
        List<Map<String, Object>> perDay = new ArrayList<>();
        for (var e : days.entrySet()) perDay.add(new LinkedHashMap<>(Map.of("day", e.getKey(), "entries", e.getValue())));
        m.put("by_day", perDay);
        m.put("busiest_day", perDay.stream().max(Comparator.comparingLong(x -> (Long) x.get("entries"))).orElse(null));
        p.add(20);
        m.put("not_done", db.query("SELECT seq, ts, actor, action, object_type, object_id, details, result FROM audit WHERE " + where + " AND result <> 'ok' ORDER BY seq DESC LIMIT ?", p.toArray()));
        return m;
    }

    public static String isOf(String actor) { return actor.startsWith("agent:") ? "runner" : SYSTEM_ACTORS.contains(actor) || actor.startsWith("system") ? "system" : "person"; }

    /** Counts as a list, the largest first: [{key: name, entries: n}]. */
    private static List<Map<String, Object>> counted(Map<String, Long> counts, String key) {
        List<Map<String, Object>> out = new ArrayList<>();
        counts.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
            .forEach(e -> { Map<String, Object> x = new LinkedHashMap<>(); x.put(key, e.getKey()); x.put("entries", e.getValue()); out.add(x); });
        return out;
    }
    // ---------- the analytics data API (Operational Insights step 3): pages of rows for Power BI, Tableau or a data warehouse ----------

    public static final int PAGE_MAX = 1000;

    /** A page cursor: the last row's time and id, so the next page starts after it even when times repeat. */
    public static String cursor(Object ts, Object id) { return Base64.getUrlEncoder().withoutPadding().encodeToString((ts + "|" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
    public static String[] uncursor(String c) {
        if (c == null || c.isBlank()) return new String[] { Instant.EPOCH.toString(), "" };
        try { String[] p = new String(Base64.getUrlDecoder().decode(c), java.nio.charset.StandardCharsets.UTF_8).split("\\|", 2); Instant.parse(p[0]); return p; }
        catch (RuntimeException e) { throw new OoaException("CR.BAD_INPUT", "Not a page cursor: use the next value of the page before"); }
    }
    public static int limit(Map<String, String> q) { return Math.max(1, Math.min(PAGE_MAX, intOr(q.get("limit"), 500))); }

    /**
     * Runs, a page at a time, oldest first: id, agent, version, status, times, run time, runner, how started, who, the
     * error code and the outputs (business values). Only agents the caller may see. Filters: from, to (default: all).
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> dataRuns(User by, Map<String, String> q) {
        ctx.require(by, "analytics.view", "read run data");
        Instant from = q.get("from") == null ? Instant.EPOCH : instant(q.get("from"), false), to = q.get("to") == null ? now() : instant(q.get("to"), true);
        String[] after = uncursor(q.get("after"));
        int n = limit(q);
        List<Map<String, Object>> rows = db.query("SELECT r.id, r.bot_path, r.version, r.status, r.created, r.started, r.finished, r.duration_ms, d.name AS runner, r.source, r.requested_by, r.error, r.outputs "
            + "FROM runs r LEFT JOIN devices d ON d.id = r.device_id WHERE r.created >= ? AND r.created <= ? AND (r.created > ? OR (r.created = ? AND r.id > ?)) ORDER BY r.created, r.id LIMIT ?",
            from, to, Instant.parse(after[0]), Instant.parse(after[0]), after[1], n);
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            if (!ctx.mayView(by, (String) r.get("bot_path"))) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("id")); m.put("agent", r.get("bot_path")); m.put("version", r.get("version")); m.put("status", r.get("status"));
            m.put("created", r.get("created")); m.put("started", r.get("started")); m.put("finished", r.get("finished")); m.put("duration_ms", r.get("duration_ms"));
            m.put("runner", r.get("runner")); m.put("source", sourceGroup((String) r.get("source"))); m.put("started_by", r.get("requested_by")); m.put("error_code", errorCode(r.get("error")));
            Object out = null;
            if (r.get("outputs") != null) try { out = JsonLite.parse(String.valueOf(r.get("outputs"))); } catch (IllegalArgumentException ignored) { }
            m.put("outputs", out instanceof Map<?, ?> ? out : Map.of());
            items.add(m);
        }
        Map<String, Object> last = rows.isEmpty() ? null : rows.get(rows.size() - 1);
        return page(items, rows.size() == n && last != null ? cursor(String.valueOf(last.get("created")), last.get("id")) : null);
    }

    /** KPI values agents recorded, a page at a time, oldest first: run, agent, name, number or text, time. */
    public Map<String, Object> dataKpis(User by, Map<String, String> q) {
        ctx.require(by, "analytics.view", "read KPI data");
        Instant from = q.get("from") == null ? Instant.EPOCH : instant(q.get("from"), false), to = q.get("to") == null ? now() : instant(q.get("to"), true);
        String[] after = uncursor(q.get("after"));
        int n = limit(q);
        List<Map<String, Object>> rows = db.query("SELECT id, run_id, bot_path, name, num, text_value, ts FROM kpi_values WHERE ts >= ? AND ts <= ? AND (ts > ? OR (ts = ? AND id > ?)) ORDER BY ts, id LIMIT ?",
            from, to, Instant.parse(after[0]), Instant.parse(after[0]), after[1], n);
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            if (!ctx.mayView(by, (String) r.get("bot_path"))) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("run_id", r.get("run_id")); m.put("agent", r.get("bot_path")); m.put("name", r.get("name")); m.put("number", r.get("num")); m.put("text", r.get("text_value")); m.put("time", r.get("ts"));
            items.add(m);
        }
        Map<String, Object> last = rows.isEmpty() ? null : rows.get(rows.size() - 1);
        return page(items, rows.size() == n && last != null ? cursor(String.valueOf(last.get("ts")), last.get("id")) : null);
    }

    /** Audit entries, a page at a time, oldest first, after a sequence number. Needs the Audit trail's permission. */
    public Map<String, Object> dataAudit(User by, Map<String, String> q) {
        ctx.require(by, "audit.view", "read audit data");
        long after = q.get("after") == null || q.get("after").isBlank() ? 0 : Long.parseLong(q.get("after").replaceAll("[^0-9]", "0"));
        int n = limit(q);
        List<Map<String, Object>> rows = db.query("SELECT seq, ts, actor, action, object_type, object_id, details, result, ip FROM audit WHERE seq > ? ORDER BY seq LIMIT ?", after, n);
        return page(rows, rows.size() == n ? String.valueOf(rows.get(rows.size() - 1).get("seq")) : null);
    }

    private static Map<String, Object> page(List<Map<String, Object>> items, String next) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("items", items);
        m.put("next", next);
        return m;
    }

    /**
     * Monitor review OP7: a runner's online and offline history over a period (default 7 days), from the samples kept
     * every 5 minutes while it is seen: a gap of more than 11 minutes between samples is a time it was offline. Needs
     * the Runners permission (devices.view), as the runner list does.
     */
    public Map<String, Object> runnerHistory(User by, Map<String, String> q) {
        ctx.require(by, "devices.view", "view runner history");
        String device = q.get("device");
        if (device == null || device.isBlank()) throw new OoaException("CR.BAD_INPUT", "Name the runner (device)", "Open the history from a runner's row.");
        Map<String, String> p = new HashMap<>(q);
        if (p.get("days") == null && p.get("from") == null) p.put("days", "7");
        Instant[] pd = period(p);
        Instant to = pd[1].isAfter(now()) ? now() : pd[1];
        long gap = 2 * SAMPLE_MS + 60_000;
        List<Map<String, Object>> spans = new ArrayList<>();
        Instant spanStart = null, last = null;
        long online = 0;
        for (Map<String, Object> r : db.query("SELECT ts FROM runner_samples WHERE device_id = ? AND ts >= ? AND ts < ? ORDER BY ts", device, pd[0], to)) {
            Instant t = Instant.parse(String.valueOf(r.get("ts")));
            if (last != null && Duration.between(last, t).toMillis() > gap) {
                Instant end = last.plusMillis(SAMPLE_MS);
                spans.add(span(spanStart, end, "online")); online += Duration.between(spanStart, end).toMillis();
                spans.add(span(end, t, "offline"));
                spanStart = t;
            }
            if (spanStart == null) {
                if (t.isAfter(pd[0].plusMillis(gap))) spans.add(span(pd[0], t, "offline"));
                spanStart = t;
            }
            last = t;
        }
        if (spanStart != null) {
            Instant end = Duration.between(last, to).toMillis() > gap ? last.plusMillis(SAMPLE_MS) : to;
            spans.add(span(spanStart, end, "online")); online += Duration.between(spanStart, end).toMillis();
            if (end.isBefore(to)) spans.add(span(end, to, "offline"));
        }
        long all = Math.max(1, Duration.between(pd[0], to).toMillis());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("device_id", device);
        m.put("from", pd[0].toString()); m.put("to", to.toString());
        m.put("spans", spans);
        m.put("kept", spanStart != null);   // false: no samples in the period (history off, or never seen)
        m.put("online_share", spanStart == null ? null : Math.round(1000.0 * online / all) / 10.0);
        return m;
    }

    private static Map<String, Object> span(Instant from, Instant to, String state) { return Map.of("from", from.toString(), "to", to.toString(), "state", state); }

    /** A report as CSV: most_run, longest, most_failed, by_runner, by_day, by_source, run_history, runners, value_agents, business_agents or runner_status. */
    @SuppressWarnings("unchecked")
    public String csv(User by, String report, Map<String, String> q) {
        if (!REPORTS.contains(report)) throw new OoaException("CR.BAD_INPUT", "Reports: " + String.join(", ", REPORTS), "Pick one of the reports listed.");
        StringBuilder sb = new StringBuilder();
        if (report.equals("run_history")) {
            sb.append(ModuleContext.csvRow(List.of("run_id", "agent", "runner", "status", "created", "duration_ms", "source", "started_by", "error_code")));
            for (Run r : runs(by, q)) sb.append(ModuleContext.csvRow(Arrays.asList(r.id(), botName(r.bot()), r.deviceName() != null ? r.deviceName() : r.device() == null ? "" : r.device(), r.status(), r.created(),
                    r.ms() == null ? "" : String.valueOf(r.ms()), r.source() == null ? "" : r.source(), r.user() == null ? "" : r.user(), r.errorCode() == null ? "" : r.errorCode())));
            return sb.toString();
        }
        if (report.equals("runners")) {   // the Runners tab's table (29 Nov 2026): each runner's work, load and CPU and memory in the period
            sb.append(ModuleContext.csvRow(List.of("runner", "status", "runs", "busy_ms", "time_in_use_pct", "avg_wait_ms", "cpu_avg_pct", "cpu_peak_pct", "mem_avg_pct", "mem_peak_pct",
                    "success", "failed", "stopped", "top_error")));
            for (Map<String, Object> r : (List<Map<String, Object>>) capacity(by, q).get("runners")) {
                List<String> cells = new ArrayList<>();
                cells.add(r.get("name") == null ? String.valueOf(r.get("device_id")) : String.valueOf(r.get("name")));
                for (String k : List.of("status", "runs", "busy_ms", "use", "avg_wait_ms", "cpu_avg", "cpu_peak", "mem_avg", "mem_peak", "success", "failed", "stopped", "top_error"))
                    cells.add(r.get(k) == null ? "" : String.valueOf(r.get(k)));
                sb.append(ModuleContext.csvRow(cells));
            }
            return sb.toString();
        }
        if (report.equals("value_agents")) {   // monitor review BU10: Business > Value's agents
            sb.append(ModuleContext.csvRow(List.of("agent", "successful_runs", "minutes_each", "hours_saved", "hourly_cost", "money", "run_hours", "rate_changed")));
            for (Map<String, Object> r : (List<Map<String, Object>>) value(by, q).get("agents"))
                sb.append(ModuleContext.csvRow(Arrays.asList(botName(String.valueOf(r.get("bot_path"))), String.valueOf(r.get("runs")), String.valueOf(r.get("minutes_each")), String.valueOf(r.get("hours")),
                        String.valueOf(r.get("hourly_cost")), String.valueOf(r.get("money")), String.valueOf(r.get("run_hours")), r.get("rate_changed") == null ? "" : String.valueOf(r.get("rate_changed")))));
            return sb.toString();
        }
        if (report.equals("business_agents")) {   // BU10: Business > Agents, every page
            Map<String, String> all = new HashMap<>(q);
            all.remove("page"); all.put("limit", "1000");
            sb.append(ModuleContext.csvRow(List.of("agent", "outputs", "kpis", "runs", "runs_with_values", "last_run")));
            for (Map<String, Object> r : (List<Map<String, Object>>) businessAgents(by, all).get("agents"))
                sb.append(ModuleContext.csvRow(Arrays.asList(botName(String.valueOf(r.get("bot_path"))), String.join("; ", (List<String>) r.get("values")), String.join("; ", (List<String>) r.get("kpis")),
                        String.valueOf(r.get("runs")), String.valueOf(r.get("runs_with_values")), r.get("last_run") == null ? "" : String.valueOf(r.get("last_run")))));
            return sb.toString();
        }
        if (report.equals("overview")) {   // monitor review OV5: the Overview's figures for the period, folder-limited as the page
            Map<String, String> all = new HashMap<>(q);
            all.put("top", "100"); all.put("previous", "0");
            Map<String, Object> o = overview(by, all);
            sb.append(ModuleContext.csvRow(List.of("section", "item", "runs", "success", "failed", "stopped", "success_rate", "avg_ms", "p95_ms")));
            Map<String, Object> t = (Map<String, Object>) o.get("totals");
            java.util.function.Function<Map<String, Object>, List<String>> nums = m -> Arrays.asList(Objects.toString(m.get("runs"), ""), Objects.toString(m.get("success"), ""),
                    Objects.toString(m.get("failed"), ""), Objects.toString(m.get("stopped"), ""), Objects.toString(m.get("success_rate"), ""), Objects.toString(m.get("avg_ms"), ""), Objects.toString(m.get("p95_ms"), ""));
            List<String> row = new ArrayList<>(List.of("Totals", "All runs")); row.addAll(nums.apply(t)); sb.append(ModuleContext.csvRow(row));
            for (Map<String, Object> r : (List<Map<String, Object>>) o.get("most_failed")) {
                row = new ArrayList<>(List.of("Agents that fail most", botName(String.valueOf(r.get("bot_path"))))); row.addAll(nums.apply(r)); sb.append(ModuleContext.csvRow(row));
            }
            for (Map<String, Object> r : (List<Map<String, Object>>) o.getOrDefault("failure_reasons", List.of()))
                sb.append(ModuleContext.csvRow(Arrays.asList("Why runs failed", String.valueOf(r.get("code")), "", "", String.valueOf(r.get("runs")), "", "", "", "")));
            for (Map<String, Object> r : (List<Map<String, Object>>) o.get("by_day")) {
                row = new ArrayList<>(List.of("By day", String.valueOf(r.get("day")))); row.addAll(nums.apply(r)); sb.append(ModuleContext.csvRow(row));
            }
            return sb.toString();
        }
        if (report.equals("runner_status")) {   // OP7: Runner status, needs the Runners permission as the page's list does
            ctx.require(by, "devices.view", "view runners");
            sb.append(ModuleContext.csvRow(List.of("runner", "status", "out_of_service", "last_seen", "onerunner_version", "os")));
            for (Map<String, Object> d : db.query("SELECT name, nickname, enabled, maintenance, last_seen, agent_version, os FROM devices ORDER BY name")) {
                boolean on = d.get("last_seen") != null && Instant.parse(d.get("last_seen").toString()).isAfter(now().minus(ONLINE));
                String status = !Boolean.TRUE.equals(d.get("enabled")) ? "switched off" : on ? "online" : "offline";
                sb.append(ModuleContext.csvRow(Arrays.asList(d.get("nickname") != null && !String.valueOf(d.get("nickname")).isBlank() ? String.valueOf(d.get("nickname")) : String.valueOf(d.get("name")),
                        status, d.get("maintenance") == null ? "" : String.valueOf(d.get("maintenance")), d.get("last_seen") == null ? "" : String.valueOf(d.get("last_seen")),
                        d.get("agent_version") == null ? "" : String.valueOf(d.get("agent_version")), d.get("os") == null ? "" : String.valueOf(d.get("os")))));
            }
            return sb.toString();
        }
        Map<String, String> all = new HashMap<>(q);
        all.put("top", "100");
        List<Map<String, Object>> rows = (List<Map<String, Object>>) overview(by, all).get(report);
        String key = switch (report) { case "by_runner" -> "runner"; case "by_day" -> "day"; case "by_source" -> "source"; default -> "bot_path"; };
        List<String> head = new ArrayList<>(List.of(key.equals("bot_path") ? "agent" : key, "runs", "success", "failed", "stopped", "success_rate", "total_ms", "avg_ms", "p95_ms", "max_ms"));
        if (report.equals("most_failed")) { head.add("failure_rate"); head.add("top_errors"); }
        sb.append(ModuleContext.csvRow(head));
        for (Map<String, Object> r : rows) {
            List<String> cells = new ArrayList<>();
            cells.add(key.equals("bot_path") ? botName(String.valueOf(r.get(key))) : String.valueOf(r.get(key)));
            for (String k : head.subList(1, head.size())) { Object v = r.get(k); cells.add(v == null ? "" : v instanceof List<?> l ? String.join("; ", l.stream().map(String::valueOf).toList()) : String.valueOf(v)); }
            sb.append(ModuleContext.csvRow(cells));
        }
        return sb.toString();
    }

    public static String botName(String path) { return path == null ? "" : path.replaceAll("\\.(flow|process|form)\\.json$", ""); }
}
