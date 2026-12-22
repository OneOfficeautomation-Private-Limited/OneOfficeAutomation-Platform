package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.figures.RunFigures;
import com.oneofficeautomation.controlroom.repository.Folders;

import java.time.*;
import java.util.*;

import static com.oneofficeautomation.controlroom.ControlRoom.now;

/**
 * Monitor > Overview > Status (GET /api/dashboard), monitor review OV1/OV2/OV6 (22 Dec 2026). Every figure needs the
 * permission of the page it opens and counts only what the person may see in their folders:
 * <ul>
 *   <li>runs.view: running now, waiting for a person, waiting to start, the last 24 hours by result, success rate,
 *       average successful run time, runs per day for 7 days (in the viewer's time zone), the person's own runs;</li>
 *   <li>devices.view: runners online and in all; repo.view: agents, and the person's own recent agents;</li>
 *   <li>schedules.view: schedules switched on; queues.view: work items waiting in queues the person may see;</li>
 *   <li>analytics.view: hours saved in 30 days (as Business > Value counts them).</li>
 * </ul>
 * Figures from the runs follow the rules of {@link RunFigures}: a run that ended counts when it ended (as Agent
 * activity's Completed tab, which the figures open, lists it), and stopped runs are left out of the success rate.
 * Tasks waiting for the person are always shown: they are the person's own.
 */
final class StatusFigures {
    private final ControlRoom cr;

    StatusFigures(ControlRoom cr) { this.cr = cr; }

    Map<String, Object> figures(User by, String timeZone) {
        Map<String, Object> m = new LinkedHashMap<>();
        ZoneId zone;
        try { zone = timeZone == null || timeZone.isBlank() ? ZoneOffset.UTC : ZoneId.of(timeZone); } catch (DateTimeException e) { zone = ZoneOffset.UTC; }
        Instant now = now();
        boolean counting = false;
        if (cr.can(by, "runs.view")) {
            List<Object> sp = new ArrayList<>();
            String scope = cr.folders.scopeClause(by, "view", "r.bot_path", sp);
            String and = scope == null ? "" : " AND " + scope;
            // one grouped count for what is going on now
            long running = 0, queued = 0;
            for (Map<String, Object> r : cr.db.query("SELECT r.status, COUNT(*) AS n FROM runs r WHERE r.status IN ('running', 'queued')" + (scope == null ? "" : " AND " + scope) + " GROUP BY r.status", sp.toArray())) {
                if ("running".equals(r.get("status"))) running = ((Number) r.get("n")).longValue(); else queued = ((Number) r.get("n")).longValue();
            }
            m.put("running", running);
            m.put("queued", queued);
            m.put("waiting_person", cr.count("SELECT COUNT(*) AS n FROM runs r WHERE " + ControlRoom.WAITING_PERSON + and, sp.toArray()));   // Phase 3.6: runs a person must act on
            RunFigures.Result day = cr.figures.rows(by, RunFigures.Query.of(now.minus(Duration.ofDays(1)), now).finishedOnly(), List.of());
            counting |= day.counting();
            RunFigures.Sums t = day.total();
            m.put("success_24h", t.success);
            m.put("failed_24h", t.failed);
            m.put("stopped_24h", t.stopped);
            m.put("success_rate_24h", t.successRate());
            RunFigures.Sums ok = day.by(RunFigures.Row::status).getOrDefault("success", new RunFigures.Sums());
            m.put("avg_duration_ms_24h", ok.timed == 0 ? null : ok.msSum / ok.timed);   // successful runs only, as the label says
            // runs per day for the last 7 days in the viewer's time zone, by outcome (ended runs on the day they ended)
            LocalDate today = LocalDate.ofInstant(now, zone);
            Map<LocalDate, long[]> perDay = new TreeMap<>();
            for (int i = 6; i >= 0; i--) perDay.put(today.minusDays(i), new long[4]);
            RunFigures.Result week = cr.figures.rows(by, RunFigures.Query.of(today.minusDays(6).atStartOfDay(zone).toInstant(), now.plusMillis(1)), List.of("bucket"));
            for (RunFigures.Row r : week.rows()) {
                long[] c = perDay.get(r.bucket().atZone(zone).toLocalDate());
                if (c == null) continue;
                RunFigures.Sums s = r.sums();
                c[0] += s.success; c[1] += s.failed; c[2] += s.stopped; c[3] += s.active;
            }
            List<Map<String, Object>> days = new ArrayList<>();
            perDay.forEach((d, c) -> days.add(Map.of("date", d.toString(), "success", c[0], "failed", c[1], "stopped", c[2], "active", c[3])));
            m.put("days", days);
            List<Object> mp = new ArrayList<>(List.of(by.username()));
            String ms = cr.folders.scopeClause(by, "view", "bot_path", mp);
            m.put("my_recent_runs", cr.db.query("SELECT id, bot_path, status, created, finished FROM runs WHERE requested_by = ?" + (ms == null ? "" : " AND " + ms) + " ORDER BY created DESC LIMIT 6", mp.toArray()));
        }
        if (cr.can(by, "devices.view")) {
            m.put("devices_online", cr.count("SELECT COUNT(*) AS n FROM devices WHERE enabled = TRUE AND last_seen > ?", now.minus(ControlRoom.ONLINE)));
            m.put("devices_total", cr.count("SELECT COUNT(*) AS n FROM devices"));
        }
        if (cr.can(by, "repo.view")) {
            List<Object> bp = new ArrayList<>();
            String bs = cr.folders.scopeClause(by, "view", "path", bp);
            m.put("bots", cr.count("SELECT COUNT(*) AS n FROM bots WHERE deleted_at IS NULL" + (bs == null ? "" : " AND " + bs), bp.toArray()));
            Map<String, Map<String, String>> perms = cr.folders.entries();
            List<String> mine = cr.teams.principalsOf(by.username(), by.role());
            List<Map<String, Object>> agents = new ArrayList<>();
            for (Map<String, Object> b : cr.db.query("SELECT path, latest_version, production_version, locked_by, updated FROM bots WHERE deleted_at IS NULL AND (updated_by = ? OR locked_by = ?) ORDER BY updated DESC LIMIT 20", by.username(), by.username())) {
                if (cr.folders.accessToFolder(mine, by.role(), Folders.folderOf((String) b.get("path")), perms).equals("none")) continue;
                agents.add(b);
                if (agents.size() == 6) break;
            }
            m.put("my_recent_agents", agents);
        }
        if (cr.can(by, "schedules.view")) {
            List<Object> sp = new ArrayList<>();
            String ss = cr.folders.scopeClause(by, "view", "bot_path", sp);
            m.put("schedules", cr.count("SELECT COUNT(*) AS n FROM schedules WHERE enabled = TRUE" + (ss == null ? "" : " AND " + ss), sp.toArray()));
        }
        if (cr.can(by, "queues.view")) {
            long waiting = 0;
            for (Map<String, Object> r : cr.db.query("SELECT queue_id, COUNT(*) AS n FROM queue_items WHERE status IN ('new', 'retry') GROUP BY queue_id"))
                if (cr.platform.queueAllows(by, (String) r.get("queue_id"), "view")) waiting += ((Number) r.get("n")).longValue();
            m.put("queue_items_waiting", waiting);
        }
        if (cr.can(by, "analytics.view")) {
            // hours saved as Business > Value counts them: each successful run's minutes, fixed when it ended
            RunFigures.Result month = cr.figures.rows(by, RunFigures.Query.of(now.minus(Duration.ofDays(30)), now).finishedOnly(), List.of());
            counting |= month.counting();
            m.put("hours_saved_30d", RunFigures.hours(month.total().minutes));
        }
        m.put("open_tasks", cr.tasks.openTaskCount(by));
        m.put("counting", counting);
        m.put("user", cr.me(by));
        return m;
    }
}
