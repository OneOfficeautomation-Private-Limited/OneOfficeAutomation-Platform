package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.module.figures.RunFigures;
import com.oneofficeautomation.controlroom.module.figures.RunRollup;
import com.oneofficeautomation.packages.FirstPartyPackages;
import org.junit.jupiter.api.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Monitor review (22 Dec 2026), the kernel's part: Status figures follow folders and permissions (OV1) and match the
 * lists they open (OV2/X3); the quarter-hour rollup counts each run once, newest first, exactly at a period's edges, in
 * any time zone including UTC+5:30 and UTC-8 (X1/X2); minutes saved are fixed on each run so a rate change does not
 * rewrite history, and the change is dated (BU5).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class MonitorReviewStatusTest {
    Db db; ControlRoom cr; ControlRoom.User admin, jane; String device;

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-monitor-status");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        jane = RepositoryLifecycleTest.person(cr, admin, "jane", "bot_creator");
        for (String p : List.of("Fin/Pay.flow.json", "Ops/Backup.flow.json"))
            cr.checkin(admin, p, KernelTestKit.flow(p.replaceAll("\\W", "")), "v1", true, null);
        device = (String) cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "PC-1", "pc-1", "Windows 11", "0.2.0", null).get("device_id");
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    @BeforeEach void clean() { db.update("DELETE FROM runs"); db.update("DELETE FROM run_rollup"); db.update("DELETE FROM savings_rates"); }

    String run(String bot, String status, Instant finished, Long ms) {
        String id = ControlRoom.id("run");
        db.update("INSERT INTO runs (id, bot_path, version, device_id, status, requested_by, source, created, finished, duration_ms, pause_requested, cancel_requested) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                id, bot, 1, device, status, "admin", "manual", finished.minusSeconds(60), finished, ms, false, false);
        return id;
    }

    @Test @Order(1) void statusFollowsFoldersAndMatchesTheListsItOpens() {
        Instant now = Instant.now();
        run("Fin/Pay.flow.json", "success", now.minusSeconds(3600), 1000L);
        run("Fin/Pay.flow.json", "failed", now.minusSeconds(3000), 1000L);
        run("Ops/Backup.flow.json", "success", now.minusSeconds(2000), 3000L);
        run("Ops/Backup.flow.json", "stopped", now.minusSeconds(1000), 500L);
        run("Ops/Backup.flow.json", "success", now.minus(Duration.ofDays(2)), 500L);   // outside the 24 hours
        Map<String, Object> all = cr.dashboard(admin, "UTC");
        assertEquals(2L, all.get("success_24h"));
        assertEquals(1L, all.get("failed_24h"));
        assertEquals(1L, all.get("stopped_24h"));
        assertEquals(66.7, all.get("success_rate_24h"), "successful of finished; stopped runs left out");
        assertEquals(2000L, all.get("avg_duration_ms_24h"), "successful runs only");
        assertEquals(2L, all.get("bots"));
        // the figure and the Completed list it opens count the same runs (ended in the last 24 hours)
        Map<String, String> list = Map.of("filter", "history", "status", "success", "from", now.minus(Duration.ofDays(1)).toString());
        assertEquals(all.get("success_24h"), ((Number) cr.runsPage(admin, list).get("total")).longValue());
        try {
            cr.folders.setPermissions(admin, "Fin", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
            Map<String, Object> hers = cr.dashboard(jane, "UTC");
            assertEquals(1L, hers.get("success_24h"), "Fin's runs are not counted for jane");
            assertEquals(0L, hers.get("failed_24h"));
            assertEquals(1L, hers.get("bots"));
            assertEquals(hers.get("success_24h"), ((Number) cr.runsPage(jane, list).get("total")).longValue());
            long week = ((List<Map<String, Object>>) cr.dashboard(jane, "UTC").get("days")).stream().mapToLong(d -> ((Number) d.get("success")).longValue()).sum();
            assertEquals(2L, week, "the 7-day chart is folder-limited too");
        } finally { cr.folders.setPermissions(admin, "Fin", List.of(), null); }
    }

    @Test @Order(2) void figuresNeedThePermissionOfThePageTheyOpen() {
        cr.platform.createRole(admin, "values_only", "Only shared values", List.of("globals.view"), null);
        ControlRoom.User tom = RepositoryLifecycleTest.person(cr, admin, "tom", "values_only");
        Map<String, Object> his = cr.dashboard(tom, "UTC");
        for (String k : List.of("running", "success_24h", "days", "devices_online", "bots", "schedules", "queue_items_waiting", "hours_saved_30d"))
            assertFalse(his.containsKey(k), k + " needs its page's permission");
        assertTrue(his.containsKey("open_tasks"));
    }

    @Test @Order(3) void halfHourAndBehindUtcZonesBuildTheRightDays() {
        // 18:25 UTC is 23:55 in Kolkata (UTC+5:30); 18:31 is 00:01 the next day there; 07:50 UTC is 23:50 the day before in Los Angeles (UTC-8)
        run("Ops/Backup.flow.json", "success", Instant.parse("2026-12-20T18:25:00Z"), 1L);
        run("Ops/Backup.flow.json", "success", Instant.parse("2026-12-20T18:31:00Z"), 1L);
        run("Ops/Backup.flow.json", "success", Instant.parse("2026-12-21T07:50:00Z"), 1L);
        RunFigures.Query q = RunFigures.Query.of(Instant.parse("2026-12-19T00:00:00Z"), Instant.parse("2026-12-23T00:00:00Z"));
        RunFigures.Result r = cr.figures.rows(admin, q, List.of("bucket"));
        assertEquals(Map.of("2026-12-20", 1L, "2026-12-21", 2L), days(r, ZoneId.of("Asia/Kolkata")));
        assertEquals(Map.of("2026-12-20", 3L), days(r, ZoneId.of("America/Los_Angeles")));
        assertEquals(Map.of("2026-12-20", 2L, "2026-12-21", 1L), days(r, ZoneOffset.UTC));
        // a quarter-hour zone (UTC+5:45) too
        assertEquals(Map.of("2026-12-21", 3L), days(r, ZoneId.of("Asia/Kathmandu")));
    }

    static Map<String, Long> days(RunFigures.Result r, ZoneId z) {
        Map<String, Long> m = new TreeMap<>();
        r.by(x -> RunFigures.dayOf(x.bucket(), z)).forEach((d, s) -> m.put(d, s.runs));
        return m;
    }

    @Test @Order(4) void periodEdgesAreExactAndEachRunCountsOnce() {
        run("Ops/Backup.flow.json", "success", Instant.parse("2026-12-20T10:05:00Z"), 1L);
        run("Ops/Backup.flow.json", "failed", Instant.parse("2026-12-20T11:20:00Z"), 1L);
        RunFigures.Query q = RunFigures.Query.of(Instant.parse("2026-12-20T10:07:00Z"), Instant.parse("2026-12-20T12:00:00Z"));
        assertEquals(1, cr.figures.rows(admin, q, List.of()).total().runs, "a run that ended before a mid-quarter-hour start is left out");
        assertEquals(2, cr.figures.rows(admin, q.period(Instant.parse("2026-12-20T10:03:00Z"), Instant.parse("2026-12-20T11:21:00Z")), List.of()).total().runs);
        assertEquals(0, cr.figures.rows(admin, q.period(Instant.parse("2026-12-20T10:06:00Z"), Instant.parse("2026-12-20T11:19:00Z")), List.of()).total().runs);
        // reading again, or catching up again, counts nothing twice
        cr.figures.rollup.catchUp(RunRollup.STEP);
        assertEquals(2L, ((Number) db.one("SELECT SUM(runs) AS n FROM run_rollup").get("n")).longValue());
    }

    @Test @Order(5) void olderRunsAreCountedNewestFirstAndSaySo() {
        Instant base = Instant.now().minus(Duration.ofDays(3));
        for (int i = 0; i < RunRollup.STEP + 300; i++) run("Ops/Backup.flow.json", "success", base.plusSeconds(i), 10L);
        assertFalse(cr.figures.rollup.catchUp(RunRollup.STEP), "more than one step waits");
        String newest = (String) db.one("SELECT id FROM runs ORDER BY finished DESC LIMIT 1").get("id");
        String oldest = (String) db.one("SELECT id FROM runs ORDER BY finished LIMIT 1").get("id");
        assertNotNull(db.one("SELECT rollup_bucket FROM runs WHERE id = ?", newest).get("rollup_bucket"), "the newest runs are counted first");
        assertNull(db.one("SELECT rollup_bucket FROM runs WHERE id = ?", oldest).get("rollup_bucket"));
        assertTrue(cr.figures.rollup.catchUp(RunRollup.STEP));
        RunFigures.Result all = cr.figures.rows(admin, RunFigures.Query.of(base.minusSeconds(60), Instant.now()), List.of());
        assertFalse(all.counting());
        assertEquals(RunRollup.STEP + 300, all.total().runs);
    }

    @Test @Order(6) void minutesSavedAreFixedWhenARunEndsAndARateChangeIsDated() {
        cr.platform.setMinutesSaved(admin, "Ops/Backup.flow.json", 10, null);
        Instant t1 = Instant.now().minusSeconds(600);
        String first = run("Ops/Backup.flow.json", "success", t1, 1L);
        cr.figures.rollup.runEnded(first);
        assertEquals(10, ((Number) db.one("SELECT minutes_saved FROM runs WHERE id = ?", first).get("minutes_saved")).intValue());
        cr.platform.setMinutesSaved(admin, "Ops/Backup.flow.json", 30, null);
        String second = run("Ops/Backup.flow.json", "success", Instant.now().minusSeconds(60), 1L);
        cr.figures.rollup.runEnded(second);
        RunFigures.Result r = cr.figures.rows(admin, RunFigures.Query.of(t1.minusSeconds(3600), Instant.now().plusSeconds(1)), List.of());
        assertEquals(40L, r.total().minutes, "the first run keeps its 10 minutes after the change to 30");
        Map<String, Instant> changed = cr.figures.rateChanges(t1.minusSeconds(3600));
        assertTrue(changed.containsKey("Ops/Backup.flow.json"), "the change is dated: " + changed);
        assertEquals(0.7, cr.dashboard(admin, "UTC").get("hours_saved_30d"));
        cr.platform.setMinutesSaved(admin, "Ops/Backup.flow.json", null, null);
    }

    @Test @Order(8) void movingAnAgentOrAFolderTakesItsFiguresAlong() {
        cr.checkin(admin, "Old/Report.flow.json", KernelTestKit.flow("Report"), "v1", true, null);
        cr.platform.setMinutesSaved(admin, "Old/Report.flow.json", 5, null);
        String r = run("Old/Report.flow.json", "success", Instant.now().minusSeconds(120), 1L);
        db.update("UPDATE runs SET outputs = ? WHERE id = ?", "{\"amount\": 3}", r);
        cr.figures.rollup.runEnded(r);
        db.update("INSERT INTO kpi_values (id, run_id, bot_path, name, num, ts) VALUES (?,?,?,?,?,?)", "k1", r, "Old/Report.flow.json", "amount", 3, Instant.now());
        db.update("INSERT INTO ai_calls (id, run_id, bot_path, requested_by, ts) VALUES (?,?,?,?,?)", "ai1", r, "Old/Report.flow.json", "admin", Instant.now());
        // an output name already known at the new path (an earlier agent of that name) is kept once
        db.update("INSERT INTO run_output_names (id, bot_path, name, last_seen) VALUES (?,?,?,?)", "on-old", "Ops/Report.flow.json", "amount", Instant.now().minus(Duration.ofDays(9)));
        long before = cr.figures.rollup.version();
        cr.moveBot(admin, "Old/Report.flow.json", "Ops", null);
        assertTrue(cr.figures.rollup.version() > before, "cached figures are dropped");
        for (String t : List.of("run_rollup", "kpi_values", "ai_calls", "run_output_names"))
            assertEquals(0L, ((Number) db.one("SELECT COUNT(*) AS n FROM " + t + " WHERE bot_path = ?", "Old/Report.flow.json").get("n")).longValue(), t);
        assertEquals(1L, ((Number) db.one("SELECT COUNT(*) AS n FROM run_output_names WHERE bot_path = ? AND name = ?", "Ops/Report.flow.json", "amount").get("n")).longValue());
        assertEquals(1L, ((Number) db.one("SELECT COUNT(*) AS n FROM savings_rates WHERE subject = ?", "Ops/Report.flow.json").get("n")).longValue(), "the rate history moved");
        RunFigures.Query week = RunFigures.Query.of(Instant.now().minus(Duration.ofDays(1)), Instant.now().plusSeconds(1));
        assertEquals(1L, cr.figures.rows(admin, week.bot("Ops/Report.flow.json"), List.of()).total().runs);
        // a folder move: the figures follow, and so does the new folder's access
        cr.folders.rename(admin, "Ops", "Team", null);
        assertEquals(1L, cr.figures.rows(admin, week.bot("Team/Report.flow.json"), List.of()).total().runs);
        assertEquals(1L, ((Number) db.one("SELECT COUNT(*) AS n FROM ai_calls WHERE bot_path = ?", "Team/Report.flow.json").get("n")).longValue());
        assertEquals(1L, ((Number) db.one("SELECT COUNT(*) AS n FROM kpi_values WHERE bot_path = ?", "Team/Report.flow.json").get("n")).longValue());
        assertEquals(1L, ((Number) db.one("SELECT COUNT(*) AS n FROM savings_rates WHERE subject = ?", "Team/Report.flow.json").get("n")).longValue());
        try {
            cr.folders.setPermissions(admin, "Team", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
            assertEquals(0L, cr.figures.rows(jane, week, List.of("bot_path")).by(x -> x.get("bot_path")).getOrDefault("Team/Report.flow.json", new RunFigures.Sums()).runs,
                    "jane may not see Team, so its runs are not counted for her");
        } finally { cr.folders.setPermissions(admin, "Team", List.of(), null); }
        cr.platform.setMinutesSaved(admin, "Team/Report.flow.json", null, null);
    }

    @Test @Order(7) void theRetentionCleanUpLeavesTheFiguresToo() {
        run("Ops/Backup.flow.json", "success", Instant.now().minus(Duration.ofDays(40)), 1L);
        cr.figures.rollup.catchUp(RunRollup.STEP);
        cr.figures.rollup.forgetBefore(Instant.now().minus(Duration.ofDays(30)));
        assertNull(db.one("SELECT SUM(runs) AS n FROM run_rollup").get("n"));
    }
}
