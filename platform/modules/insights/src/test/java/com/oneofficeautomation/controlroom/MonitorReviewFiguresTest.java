package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.modules.insights.Analytics;
import com.oneofficeautomation.modules.insights.Dashboards;
import com.oneofficeautomation.modules.insights.OverviewMail;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Monitor review (22 Dec 2026), Insights' part: Runs (Operations), Value, Business > Agents and dashboard widgets read
 * the kernel's run figures: folder-limited viewers see only their folders (OV1/BU11), figures match the lists they open
 * (OV2/X3), days are the viewer's in UTC+5:30 and UTC-8 (X2/OP1/BU9), lists of single runs are newest first (X1),
 * stopped runs are left out of every success rate (BU3), a rate change keeps history and is dated (BU5), Business >
 * Agents is paged on the server (BU10), and a runner's online history comes from its samples (OP7).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@SuppressWarnings("unchecked")
class MonitorReviewFiguresTest {
    Db db; ControlRoom cr; ControlRoom.User admin, carl; String device;
    Analytics analytics;

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-monitor-figures");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        carl = RepositoryLifecycleTest.person(cr, admin, "carl", "bot_creator");
        for (String p : List.of("Fin/Pay.flow.json", "Ops/Backup.flow.json", "Ops/Mail.flow.json", "Ops/Files.flow.json"))
            cr.checkin(admin, p, KernelTestKit.flow(p.replaceAll("\\W", "")), "v1", true, null);
        device = (String) cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "PC-1", "pc-1", "Windows 11", "0.2.0", null).get("device_id");
        analytics = cr.modules.service(Analytics.class);
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    @BeforeEach void clean() { db.update("DELETE FROM runs"); db.update("DELETE FROM run_rollup"); db.update("DELETE FROM run_output_names"); db.update("DELETE FROM savings_rates"); }

    String run(String bot, String status, Instant finished, Object outputs) {
        String id = ControlRoom.id("run");
        db.update("INSERT INTO runs (id, bot_path, version, device_id, status, requested_by, source, created, finished, duration_ms, outputs, error, pause_requested, cancel_requested) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)", id, bot, 1, device, status, "admin", "manual", finished.minusSeconds(30), finished, 30_000L,
                outputs == null ? null : JsonLite.write(outputs), status.equals("failed") ? JsonLite.write(Map.of("code", "WEB.TIMEOUT", "message", "x")) : null, false, false);
        return id;
    }

    @Test void folderLimitedViewersSeeOnlyTheirFoldersAndFiguresMatchTheLists() {
        Instant now = Instant.now();
        run("Fin/Pay.flow.json", "success", now.minusSeconds(4000), null);
        run("Fin/Pay.flow.json", "failed", now.minusSeconds(3500), null);
        run("Ops/Backup.flow.json", "success", now.minusSeconds(3000), null);
        run("Ops/Backup.flow.json", "failed", now.minusSeconds(2000), null);
        String newest = run("Ops/Backup.flow.json", "stopped", now.minusSeconds(1000), null);
        Map<String, Object> all = (Map<String, Object>) analytics.overview(admin, Map.of("days", "1")).get("totals");
        assertEquals(5L, all.get("runs"));
        assertEquals(50.0, all.get("success_rate"), "stopped runs are left out");
        // the Failed figure opens Agent activity's Completed tab with the same period: the same runs
        Map<String, Object> failedList = cr.runsPage(admin, Map.of("filter", "history", "status", "failed", "from", now.minus(Duration.ofDays(1)).toString()));
        assertEquals(all.get("failed"), ((Number) failedList.get("total")).longValue());
        try {
            cr.folders.setPermissions(admin, "Fin", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
            Map<String, Object> his = analytics.overview(carl, Map.of("days", "1", "previous", "0"));
            assertEquals(3L, ((Map<String, Object>) his.get("totals")).get("runs"));
            assertFalse(his.containsKey("previous"), "previous=0 leaves out the period before");
            assertFalse(String.valueOf(his).contains("Fin/Pay"));
            // Value and Business > Agents are folder-limited too
            assertEquals(1L, analytics.value(carl, Map.of("days", "1")).get("successful_runs"));
            assertEquals(2L, analytics.value(admin, Map.of("days", "1")).get("successful_runs"));
        } finally { cr.folders.setPermissions(admin, "Fin", List.of(), null); }
        // single runs are listed newest first
        String csv = analytics.csv(admin, "run_history", Map.of("days", "1"));
        assertTrue(csv.split("\r\n")[1].startsWith(newest), csv);
    }

    @Test void theOverviewExportsAsCsvAndIsEmailedAsADashboard() {
        Instant now = Instant.now();
        run("Fin/Pay.flow.json", "failed", now.minusSeconds(500), null);
        run("Ops/Backup.flow.json", "success", now.minusSeconds(400), null);
        String csv = analytics.csv(admin, "overview", Map.of("days", "1"));
        assertTrue(csv.startsWith("section,item,runs,success,failed"), csv);
        assertTrue(csv.contains("Totals,All runs,2,1,1,0,50.0"), csv);
        assertTrue(csv.contains("Why runs failed,WEB.TIMEOUT"), csv);
        try {   // folder-limited as the page
            cr.folders.setPermissions(admin, "Fin", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
            assertFalse(analytics.csv(carl, "overview", Map.of("days", "1")).contains("Pay"));
        } finally { cr.folders.setPermissions(admin, "Fin", List.of(), null); }
        Dashboards d = cr.modules.service(Dashboards.class);
        Map<String, Object> first = OverviewMail.dashboard(d, admin, Map.of("days", 7), null);
        assertEquals("Overview, last 7 days", first.get("name"));
        assertEquals(first.get("id"), OverviewMail.dashboard(d, admin, Map.of("days", 7), null).get("id"), "made once, then reused");
        d.mailSave(admin, (String) first.get("id"), Map.of("recipients", "user:carl", "every", "day", "at_time", "08:00", "time_zone", "Asia/Kolkata"), null);
        assertEquals(1, d.mailList(admin, (String) first.get("id")).size(), "the dashboards' own e-mail schedule");
        List<Map<String, Object>> w = (List<Map<String, Object>>) d.data(admin, (String) first.get("id"), "UTC").get("widgets");
        assertEquals(0, new java.math.BigDecimal("50.0").compareTo((java.math.BigDecimal) w.get(2).get("value")), "success rate, as the Overview: " + w.get(2));
    }

    @Test void daysAreTheViewersInHalfHourAndBehindUtcZones() {
        run("Ops/Backup.flow.json", "success", Instant.parse("2026-12-20T18:31:00Z"), null);   // 00:01 on the 21st in Kolkata
        run("Ops/Backup.flow.json", "success", Instant.parse("2026-12-21T07:50:00Z"), null);   // 23:50 on the 20th in Los Angeles
        Map<String, String> p = new HashMap<>(Map.of("from", "2026-12-19", "to", "2026-12-22"));
        p.put("tz", "Asia/Kolkata");
        assertEquals(List.of("2026-12-21"), days(analytics.overview(admin, p)));
        p.put("tz", "America/Los_Angeles");
        assertEquals(List.of("2026-12-20"), days(analytics.overview(admin, p)));
        Map<String, Object> agent = analytics.agent(admin, "Ops/Backup.flow.json", p);
        assertEquals(List.of("2026-12-20"), ((List<Map<String, Object>>) agent.get("by_day")).stream().map(d -> d.get("day")).toList());
        p.put("tz", "UTC");
        assertEquals(List.of("2026-12-20", "2026-12-21"), days(analytics.overview(admin, p)));
    }

    static List<Object> days(Map<String, Object> o) { return ((List<Map<String, Object>>) o.get("by_day")).stream().map(d -> d.get("day")).toList(); }

    @Test void aRateChangeKeepsHistoryAndIsDated() {
        cr.platform.setMinutesSaved(admin, "Ops/Backup.flow.json", 10, null);
        String first = run("Ops/Backup.flow.json", "success", Instant.now().minusSeconds(600), null);
        cr.figures.rollup.runEnded(first);
        cr.platform.setMinutesSaved(admin, "Ops/Backup.flow.json", 30, null);
        cr.figures.rollup.runEnded(run("Ops/Backup.flow.json", "success", Instant.now().minusSeconds(60), null));
        Map<String, Object> v = analytics.value(admin, Map.of("days", "1"));
        assertEquals(0.7, v.get("hours"), "10 + 30 minutes: the first run keeps its rate");
        Map<String, Object> agent = ((List<Map<String, Object>>) v.get("agents")).get(0);
        assertNotNull(agent.get("rate_changed"), "Value says when the rate changed");
        assertEquals(30, agent.get("minutes_each"));
        assertTrue(analytics.csv(admin, "value_agents", Map.of("days", "1")).startsWith("agent,successful_runs,minutes_each,hours_saved"));
        cr.platform.setMinutesSaved(admin, "Ops/Backup.flow.json", null, null);
    }

    @Test void widgetsUseTheSameSuccessRuleAndFolders() {
        Instant now = Instant.now();
        run("Ops/Backup.flow.json", "success", now.minusSeconds(300), null);
        run("Ops/Backup.flow.json", "failed", now.minusSeconds(200), null);
        run("Ops/Backup.flow.json", "stopped", now.minusSeconds(100), null);
        run("Fin/Pay.flow.json", "failed", now.minusSeconds(100), null);
        Dashboards d = cr.modules.service(Dashboards.class);
        Map<String, Object> rate = d.figures(admin, Map.of("type", "number", "source", "runs", "metric", "success_rate"), ZoneOffset.UTC);
        assertEquals(0, new java.math.BigDecimal("33.3").compareTo((java.math.BigDecimal) rate.get("value")), "1 of 3 finished; the stopped run left out: " + rate);
        try {
            cr.folders.setPermissions(admin, "Fin", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
            Map<String, Object> his = d.figures(carl, Map.of("type", "number", "source", "runs", "metric", "success_rate"), ZoneOffset.UTC);
            assertEquals(0, new java.math.BigDecimal("50.0").compareTo((java.math.BigDecimal) his.get("value")), "Fin's failure is not counted for carl: " + his);
        } finally { cr.folders.setPermissions(admin, "Fin", List.of(), null); }
    }

    @Test void businessAgentsArePagedSortedAndSearchedOnTheServer() {
        Instant now = Instant.now();
        run("Ops/Backup.flow.json", "success", now.minusSeconds(300), Map.of("files", 3));
        run("Ops/Backup.flow.json", "success", now.minusSeconds(250), Map.of("files", 4));
        run("Ops/Mail.flow.json", "success", now.minusSeconds(200), Map.of("sent", 1));
        run("Ops/Files.flow.json", "success", now.minusSeconds(100), Map.of("moved", ""));
        Map<String, Object> page = analytics.businessAgents(admin, Map.of("days", "1", "limit", "2", "sort", "values"));
        assertEquals(3, page.get("total"));
        List<Map<String, Object>> agents = (List<Map<String, Object>>) page.get("agents");
        assertEquals(2, agents.size());
        assertEquals("Ops/Backup.flow.json", agents.get(0).get("bot_path"));
        assertEquals(2L, agents.get(0).get("runs_with_values"));
        assertEquals(List.of("files"), agents.get(0).get("values"));
        assertEquals(1, ((List<?>) analytics.businessAgents(admin, Map.of("days", "1", "q", "sent")).get("agents")).size());
        assertEquals(3, analytics.csv(admin, "business_agents", Map.of("days", "1")).split("\r\n").length - 1);
    }

    @Test void aRunnersOnlineHistoryComesFromItsSamples() {
        Instant now = Instant.now();
        db.update("DELETE FROM runner_samples");
        for (int m : new int[] {60, 55, 50, 10, 5}) db.update("INSERT INTO runner_samples (device_id, ts, cpu_pct, mem_pct) VALUES (?,?,?,?)", device, now.minusSeconds(60L * m), 5, 5);
        Map<String, Object> h = analytics.runnerHistory(admin, Map.of("device", device, "from", now.minus(Duration.ofHours(2)).toString()));
        List<String> states = ((List<Map<String, Object>>) h.get("spans")).stream().map(s -> (String) s.get("state")).toList();
        assertEquals(List.of("offline", "online", "offline", "online"), states);
        assertTrue(((Number) h.get("online_share")).doubleValue() > 10 && ((Number) h.get("online_share")).doubleValue() < 30, String.valueOf(h.get("online_share")));
        assertTrue(analytics.csv(admin, "runner_status", Map.of()).contains("PC-1"));
    }
}
