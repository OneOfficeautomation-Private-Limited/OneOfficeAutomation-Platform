package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.module.Times;
import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.sdk.OoaException;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.*;

import static com.oneofficeautomation.controlroom.ControlRoom.*;

/**
 * Run review part 2, section 3 (U1-U7): Run > Upcoming runs worked out on the server. Every run each enabled schedule
 * will start in a range (not only its next one), with the schedule's one-run changes (skipped, moved) and holiday
 * calendar (skipped, or moved to a working day) marked; optionally the times workflow Wait steps go on. Only schedules
 * and workflows of agents the person may see (folder scope). Schedules whose next time has passed without a run are
 * listed apart as missed. The times come from the schedules' own timing (ControlRoom.nextRun), so the page and the
 * clock agree. Nothing is stored.
 *
 * <p>In this package (not runs/) because it uses the schedule timing helpers, which are package-private.</p>
 */
public final class UpcomingRuns {
    /** At most this many runs are worked out for one call ("more" says there were more); ranges up to 31 days. */
    static final int CAP = 5000;
    static final Duration MAX_RANGE = Duration.ofDays(31);
    /** A schedule whose next time passed more than this long ago without a run is missed (the clock looks every few seconds). */
    static final Duration MISSED_AFTER = Duration.ofMinutes(2);

    private final ControlRoom cr;
    private final Db db;

    public UpcomingRuns(ControlRoom cr) { this.cr = cr; this.db = cr.db; }

    private static Set<String> csvSet(String v) {
        Set<String> out = new LinkedHashSet<>();
        if (v != null) for (String p : v.split(",")) if (!p.isBlank()) out.add(p.trim());
        return out;
    }

    private static int intOr(String v, int dflt) {
        try { return v == null || v.isBlank() ? dflt : Integer.parseInt(v.trim()); } catch (NumberFormatException e) { return dflt; }
    }

    private static Instant time(String v, String what) {
        if (v == null || v.isBlank()) return null;
        try { return Instant.parse(v.trim()); }
        catch (RuntimeException e) { throw new OoaException("CR.BAD_INPUT", what + " is not a time: " + v, "Send a time such as 2026-12-22T09:00:00Z."); }
    }

    /** Where a schedule runs, as the filter keys it: runner:ID, pool:ID or default (the run-as person's default runner). */
    static String whereKey(Map<String, Object> s) {
        return s.get("pool_id") != null ? "pool:" + s.get("pool_id") : s.get("device_id") != null && !String.valueOf(s.get("device_id")).isBlank() ? "runner:" + s.get("device_id") : "default";
    }

    /**
     * GET schedules/upcoming?from&to&q&where&source&mark&waits&offset&limit&sort. from/to are times (default: now and
     * 7 days on; the range starts no earlier than now and spans at most 31 days). where: runner:ID, pool:ID, default;
     * source: schedule, workflow; mark: none, skipped, moved, holiday; waits=1 adds workflow Wait steps (with runs.view).
     * Returns {items, total, more, counts, missed, places, can_manage, from, to}.
     */
    public Map<String, Object> list(User by, Map<String, String> q) {
        cr.require(by, "schedules.view", "view schedules");
        Instant now = now();
        Instant from = time(q.get("from"), "from"), to = time(q.get("to"), "to");
        Instant start = from == null || from.isBefore(now) ? now : from;
        Instant until = to == null ? start.plus(Duration.ofDays(7)) : to;
        if (!until.isAfter(start)) throw new OoaException("CR.BAD_INPUT", "The end of the range is not after its start", "Pick an end time later than the start (and later than now).");
        if (Duration.between(start, until).compareTo(MAX_RANGE) > 0) until = start.plus(MAX_RANGE);
        String text = q.getOrDefault("q", "").trim().toLowerCase(Locale.ROOT);
        Set<String> where = csvSet(q.get("where")), sources = csvSet(q.get("source")), marks = csvSet(q.get("mark"));
        boolean waits = "1".equals(q.get("waits")) || "true".equals(q.get("waits"));
        boolean manage = cr.can(by, "schedules.manage");

        Map<String, String> runnerNames = new HashMap<>(), poolNames = new HashMap<>();
        for (Map<String, Object> d : db.query("SELECT id, name FROM devices")) runnerNames.put((String) d.get("id"), (String) d.get("name"));
        for (Map<String, Object> p : db.query("SELECT id, name FROM device_pools")) poolNames.put((String) p.get("id"), (String) p.get("name"));

        List<Object> sp = new ArrayList<>();
        String scope = cr.folders.scopeClause(by, "view", "bot_path", sp);
        List<Map<String, Object>> schedules = scheduleRows(db.query("SELECT * FROM schedules WHERE enabled = TRUE" + (scope == null ? "" : " AND " + scope) + " ORDER BY name", sp.toArray()));
        Map<String, List<Map<String, Object>>> changes = new HashMap<>();
        if (!schedules.isEmpty())
            for (Map<String, Object> c : db.query("SELECT * FROM schedule_run_changes ORDER BY original_at"))
                changes.computeIfAbsent((String) c.get("schedule_id"), k -> new ArrayList<>()).add(c);

        List<Map<String, Object>> rows = new ArrayList<>(), missed = new ArrayList<>();
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String k : List.of("schedule", "workflow", "skipped", "moved", "holiday")) counts.put(k, 0);
        Map<String, String> places = new TreeMap<>();
        Map<String, Boolean> mayRun = new HashMap<>();
        boolean cut = false;
        boolean wantSchedules = sources.isEmpty() || sources.contains("schedule");
        for (Map<String, Object> s : schedules) {
            String place = whereKey(s);
            places.put(place, placeName(place, s, runnerNames, poolNames));
            if (!where.isEmpty() && !where.contains(place)) continue;
            if (!text.isEmpty() && !(s.get("name") + " " + s.get("bot_path") + " " + Objects.toString(s.get("run_as"), "")).toLowerCase(Locale.ROOT).contains(text)) continue;
            boolean change = manage && mayRun.computeIfAbsent((String) s.get("bot_path"), b -> {
                try { cr.folders.require(by, b, "run", "change this agent's schedules"); return true; } catch (OoaException e) { return false; }
            });
            Instant due = s.get("next_run") == null ? null : instantOf(s.get("next_run"));
            if (due != null && due.isBefore(now.minus(MISSED_AFTER))) {   // U7: shown apart, not as upcoming
                Map<String, Object> m = base(s, runnerNames, poolNames, change);
                m.put("at", due.toString());
                m.put("mark", "missed");
                missed.add(m);
            }
            if (!wantSchedules || cut) continue;
            List<Map<String, Object>> mine = expand(s, start, until, due, changes.getOrDefault((String) s.get("id"), List.of()), runnerNames, poolNames, change);
            for (Map<String, Object> r : mine) {
                String mark = r.get("mark") == null ? "none" : (String) r.get("mark");
                if (!mark.equals("none")) counts.merge(mark, 1, Integer::sum);
                counts.merge("schedule", 1, Integer::sum);
                if (!marks.isEmpty() && !marks.contains(mark)) continue;
                rows.add(r);
                if (rows.size() >= CAP) { cut = true; break; }
            }
        }
        if (waits && (sources.isEmpty() || sources.contains("workflow")) && where.isEmpty() && cr.can(by, "runs.view") && !cut) {
            List<Object> wp = new ArrayList<>(List.of(start, until));
            String ws = cr.folders.scopeClause(by, "view", "path", wp);
            for (Map<String, Object> w : db.query("SELECT id, path, stage, wake_at, started_by FROM workflow_runs WHERE status = 'waiting' AND wake_at IS NOT NULL AND wake_at >= ? AND wake_at < ?"
                    + (ws == null ? "" : " AND " + ws), wp.toArray())) {
                if (!text.isEmpty() && !(w.get("path") + " " + Objects.toString(w.get("stage"), "") + " " + Objects.toString(w.get("started_by"), "")).toLowerCase(Locale.ROOT).contains(text)) continue;
                counts.merge("workflow", 1, Integer::sum);
                if (!marks.isEmpty() && !marks.contains("none")) continue;
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("source", "workflow");
                r.put("workflow_run_id", w.get("id"));
                r.put("bot_path", w.get("path"));
                r.put("stage", w.get("stage"));
                r.put("run_as", w.get("started_by"));
                r.put("at", instantOf(w.get("wake_at")).toString());
                rows.add(r);
                if (rows.size() >= CAP) { cut = true; break; }
            }
        }
        Comparator<Map<String, Object>> byTime = Times.by("at");
        rows.sort(String.valueOf(q.get("sort")).startsWith("-") ? byTime.reversed() : byTime);
        missed.sort(byTime);
        int offset = Math.max(0, intOr(q.get("offset"), 0)), limit = Math.max(1, Math.min(500, intOr(q.get("limit"), 100)));
        List<Map<String, Object>> page = offset >= rows.size() ? List.of() : rows.subList(offset, Math.min(rows.size(), offset + limit));
        List<Map<String, Object>> placeList = new ArrayList<>();
        places.forEach((k, v) -> placeList.add(Map.of("value", k, "label", v)));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", new ArrayList<>(page));
        out.put("total", rows.size());
        out.put("more", cut);
        out.put("counts", counts);
        out.put("missed", missed);
        out.put("places", placeList);
        out.put("can_manage", manage);
        out.put("from", start.toString());
        out.put("to", until.toString());
        return out;
    }

    private static Instant instantOf(Object v) {
        if (v instanceof java.sql.Timestamp t) return t.toInstant();
        if (v instanceof Instant i) return i;
        if (v instanceof java.time.OffsetDateTime o) return o.toInstant();
        if (v instanceof java.time.LocalDateTime l) return l.atZone(java.time.ZoneOffset.UTC).toInstant();
        String s = String.valueOf(v).trim().replace(' ', 'T');
        return Instant.parse(s.endsWith("Z") || s.matches(".*[+-]\\d\\d:\\d\\d$") ? s : s + "Z");
    }

    private static String placeName(String key, Map<String, Object> s, Map<String, String> runners, Map<String, String> pools) {
        if (key.startsWith("pool:")) return "Pool " + pools.getOrDefault(key.substring(5), key.substring(5));
        if (key.startsWith("runner:")) return runners.getOrDefault(key.substring(7), key.substring(7));
        return "A person's default runner";
    }

    private static Map<String, Object> base(Map<String, Object> s, Map<String, String> runners, Map<String, String> pools, boolean change) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("source", "schedule");
        r.put("schedule_id", s.get("id"));
        r.put("schedule", s.get("name"));
        r.put("bot_path", s.get("bot_path"));
        r.put("kind", s.get("kind"));
        String place = whereKey(s);
        r.put("where", place);
        r.put("where_name", placeName(place, s, runners, pools));
        r.put("priority", s.get("priority"));
        r.put("run_as", s.get("run_as") != null ? s.get("run_as") : s.get("created_by"));
        r.put("time_zone", s.get("time_zone"));
        r.put("may_change", change);
        r.put("can_change_one", change && !"every".equals(s.get("kind")));   // single runs of "every N minutes" cannot be skipped or moved
        return r;
    }

    /**
     * One schedule's runs in [start, until): its regular times (an "every N minutes" schedule keeps the rhythm of its
     * stored next time), each marked skipped (a one-run change) or holiday (with where the calendar moves it), and runs
     * moved into the range at their new time (marked moved, with where they came from).
     */
    List<Map<String, Object>> expand(Map<String, Object> s, Instant start, Instant until, Instant storedNext, List<Map<String, Object>> changes,
                                     Map<String, String> runners, Map<String, String> pools, boolean change) {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<Instant, Map<String, Object>> byOriginal = new HashMap<>();
        for (Map<String, Object> c : changes) byOriginal.put(instantOf(c.get("original_at")), c);
        Map<String, Boolean> holidays = new HashMap<>();
        ZoneId zone;
        try { zone = ZoneId.of(String.valueOf(s.getOrDefault("time_zone", "UTC"))); } catch (RuntimeException e) { return out; }
        Map<String, Object> t = new HashMap<>(s);
        List<Instant> times = new ArrayList<>();
        try {
            Instant at;
            if ("every".equals(s.get("kind")) && storedNext != null) {
                at = storedNext;
                for (int i = 0; at != null && at.isBefore(start) && i < 200_000; i++) at = nextRun(t, at);
            } else at = nextRun(t, start.minusMillis(1));
            while (at != null && at.isBefore(until) && times.size() <= CAP) { times.add(at); at = nextRun(t, at); }
        } catch (RuntimeException ignored) { /* a timing that cannot be read has no runs here */ }
        for (Instant at : times) {
            Map<String, Object> c = byOriginal.get(at);
            if (c != null && "move".equals(c.get("change_kind"))) continue;   // listed at its new time below
            Map<String, Object> r = base(s, runners, pools, change);
            r.put("at", at.toString());
            if (c != null) {
                r.put("mark", "skipped");
                r.put("change_id", c.get("id")); r.put("reason", c.get("reason")); r.put("by", c.get("created_by"));
            } else if (s.get("holiday_calendar") != null && holidays.computeIfAbsent(at.atZone(zone).toLocalDate().toString(), d -> cr.platform.isHoliday(s, at))) {
                r.put("mark", "holiday");
                r.put("reason", "a day of the holiday calendar " + s.get("holiday_calendar"));
                String action = String.valueOf(s.get("calendar_action"));
                if (action.equals("next") || action.equals("previous")) {
                    try { Instant moved = cr.platform.movedToWorkingDay(s, at, action.equals("next") ? 1 : -1); if (moved != null) r.put("moves_to", moved.toString()); }
                    catch (RuntimeException ignored) { /* no working day found: it is skipped */ }
                }
            }
            out.add(r);
        }
        for (Map<String, Object> c : changes) {
            if (!"move".equals(c.get("change_kind")) || c.get("new_at") == null) continue;
            Instant to = instantOf(c.get("new_at"));
            if (to.isBefore(start) || !to.isBefore(until)) continue;
            Map<String, Object> r = base(s, runners, pools, change);
            r.put("at", to.toString());
            r.put("mark", "moved");
            r.put("moved_from", instantOf(c.get("original_at")).toString());
            r.put("change_id", c.get("id")); r.put("reason", c.get("reason")); r.put("by", c.get("created_by"));
            out.add(r);
        }
        return out;
    }
}
