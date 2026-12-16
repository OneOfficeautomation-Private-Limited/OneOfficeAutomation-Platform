package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.modules.notifications.Notifications;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Notifications (G2 N1): the kernel's events become notifications, each person sees only those about what they may
 * see, read state is their own, a runner that comes back clears its notice, old ones go, and switched off nothing is kept.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class NotificationsTest {
    Path data; Db db; ControlRoom cr;
    ControlRoom.User admin, carl, vera;
    Notifications n;
    String device;
    int runs;

    @BeforeAll void start() throws Exception {
        data = Files.createTempDirectory("ooa-notifications");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        carl = RepositoryLifecycleTest.person(cr, admin, "carl", "bot_creator");
        vera = RepositoryLifecycleTest.person(cr, admin, "vera", "viewer");
        cr.checkin(admin, "Finance/Pay.flow.json", KernelTestKit.flow("pay"), "v1", true, null);
        cr.checkin(admin, "Secret/Payroll.flow.json", KernelTestKit.flow("payroll"), "v1", true, null);
        // only the administrator may open Secret
        cr.folders.setPermissions(admin, "Secret", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
        Map<String, Object> d = cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "PC-1", "pc-1", "Windows 11", "0.2.0", null);
        device = (String) d.get("device_id");
        n = cr.modules.service(Notifications.class);
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    String failedRun(String bot) {
        String id = "run_n" + (++runs);
        db.update("INSERT INTO runs (id, bot_path, version, device_id, status, inputs, requested_by, source, created, started, finished, cancel_requested, pause_requested, duration_ms, error) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)", id, bot, 1, device, "failed", "{}", "admin", "manual", Instant.now(), Instant.now(), Instant.now(), false, false, 1000L,
                JsonLite.write(Map.of("code", "WEB.TIMEOUT", "message", "The page did not answer")));
        cr.events.emit("run.failed", Map.of("run_id", id, "status", "failed"));   // through the kernel's event stream, as a real run's end
        n.drain();
        return id;
    }

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> list(ControlRoom.User u, Map<String, String> q) { return (List<Map<String, Object>>) n.list(u, q).get("notifications"); }

    @Test @Order(1)
    void aFailedRunIsToldToThePeopleWhoMaySeeTheAgent() {
        String id = failedRun("Finance/Pay.flow.json");
        failedRun("Secret/Payroll.flow.json");
        List<Map<String, Object>> mine = list(admin, Map.of());
        assertEquals(2, mine.size());
        Map<String, Object> first = list(carl, Map.of()).stream().filter(x -> x.get("title").equals("Run failed: Pay")).findFirst().orElseThrow();
        assertEquals("error", first.get("severity"));
        assertEquals("WEB.TIMEOUT: The page did not answer", first.get("message"));
        assertEquals("#/activity?run=" + id, first.get("link"));
        assertEquals(false, first.get("read"));
        // vera (and carl) may not open Secret: told only about Pay
        assertEquals(List.of("Run failed: Pay"), list(vera, Map.of()).stream().map(x -> x.get("title")).toList());
        assertEquals(1, n.unread(vera));
    }

    @Test @Order(2)
    void readStateIsEachPersonsOwn() {
        String payId = (String) list(carl, Map.of()).stream().filter(x -> x.get("title").equals("Run failed: Pay")).findFirst().orElseThrow().get("id");
        assertEquals(1, n.markRead(carl, List.of(payId), false).get("read"));
        assertEquals(0, n.markRead(carl, List.of(payId), false).get("read"));   // once
        assertEquals(0, n.unread(carl));   // Pay was his only one (he may not open Secret)
        assertEquals(1, n.unread(vera));   // vera's is still unread
        assertEquals(0, n.markRead(vera, List.of(list(admin, Map.of()).stream().filter(x -> x.get("title").equals("Run failed: Payroll")).findFirst().orElseThrow().get("id")), false).get("read"));   // not hers to see
        assertEquals(1, n.markRead(vera, List.of(), true).get("read"));
        assertEquals(0, n.unread(vera));
    }

    @Test @Order(3)
    void aSilentRunnerIsCriticalForRunnerManagersAndClearsWhenItIsBack() {
        cr.events.emit("runner.offline", Map.of("runner_id", device, "name", "PC-1"));
        cr.events.emit("runner.offline", Map.of("runner_id", device, "name", "PC-1"));   // one notice while it is away
        n.drain();
        assertEquals(1, list(admin, Map.of("filter", "attention")).stream().filter(x -> x.get("event").equals("runner.offline")).count());
        assertTrue(list(carl, Map.of()).stream().noneMatch(x -> x.get("event").equals("runner.offline")));   // not a runner manager
        int before = n.unread(admin);
        cr.events.emit("runner.online", Map.of("runner_id", device, "name", "PC-1"));
        n.drain();
        Map<String, Object> off = list(admin, Map.of()).stream().filter(x -> x.get("event").equals("runner.offline")).findFirst().orElseThrow();
        assertNotNull(off.get("cleared"));
        assertEquals("Runner back: PC-1", list(admin, Map.of()).get(0).get("title"));
        assertEquals("success", list(admin, Map.of()).get(0).get("severity"));
        assertEquals(before, n.unread(admin));   // the cleared notice no longer counts; the "back" one does
        cr.events.emit("runner.online", Map.of("runner_id", device, "name", "PC-1"));   // back without a notice: nothing to say
        n.drain();
        assertEquals(1, list(admin, Map.of()).stream().filter(x -> x.get("event").equals("runner.online")).count());
    }

    @Test @Order(4)
    void alertsGoToTheAgentsViewersOrToMonitor() {
        cr.events.emit("alert.raised", Map.of("alert_id", "alert_1", "rule", "Payroll failing", "severity", "critical", "message", "3 of 4 runs failed", "bot_path", "Secret/Payroll.flow.json"));
        cr.events.emit("alert.raised", Map.of("alert_id", "alert_2", "rule", "Queue overdue", "severity", "warning", "message", "Invoices waited 2 hours"));
        n.drain();
        Map<String, Object> a = list(admin, Map.of()).stream().filter(x -> "alert_1".equals(x.get("alert_id"))).findFirst().orElseThrow();
        assertEquals("critical", a.get("severity"));
        assertEquals("Alert: Payroll failing", a.get("title"));
        assertTrue(list(vera, Map.of()).stream().noneMatch(x -> "alert_1".equals(x.get("alert_id"))));   // about an agent she may not see
        assertTrue(list(admin, Map.of()).stream().anyMatch(x -> "alert_2".equals(x.get("alert_id"))));
    }

    @Test @Order(5)
    void unknownEventsAreIgnoredAndOldOnesGo() {
        int all = list(admin, Map.of("limit", "100")).size();
        cr.events.emit("run.started", Map.of("run_id", "x"));
        n.drain();
        assertEquals(all, list(admin, Map.of("limit", "100")).size());
        db.update("UPDATE notifications SET created = ? WHERE title = 'Run failed: Pay'", Instant.now().minusSeconds(31L * 86400));
        assertEquals(1, n.cleanUp());   // 30 days by default
        assertEquals(all - 1, list(admin, Map.of("limit", "100")).size());
        assertEquals(0L, cr.count("SELECT COUNT(*) AS n FROM notification_reads r LEFT JOIN notifications x ON x.id = r.notification_id WHERE x.id IS NULL"));
    }

    @Test @Order(6)
    void switchedOffNothingIsKeptAndTheListSaysSo() {
        cr.platform.updateSettings(admin, Map.of("notifications_on", 0), null);
        int all = ((Number) cr.count("SELECT COUNT(*) AS n FROM notifications")).intValue();
        failedRun("Finance/Pay.flow.json");
        assertEquals(all, ((Number) cr.count("SELECT COUNT(*) AS n FROM notifications")).intValue());
        assertEquals(Map.of("enabled", false), n.list(admin, Map.of()));
        cr.platform.updateSettings(admin, Map.of("notifications_on", 1), null);
        failedRun("Finance/Pay.flow.json");
        assertEquals(all + 1, ((Number) cr.count("SELECT COUNT(*) AS n FROM notifications")).intValue());
        assertThrows(Exception.class, () -> cr.platform.updateSettings(admin, Map.of("notification_retention_days", 0), null));
    }
}
