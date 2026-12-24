package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.modules.insights.AlertSender;
import com.oneofficeautomation.modules.insights.Analytics;
import com.oneofficeautomation.modules.insights.Alerts;
import com.oneofficeautomation.modules.insights.Dashboards;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The defects the testers found in Monitor (end-to-end test, 23 Dec 2026), each with what fixed it. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class MonitorEndToEndFixesTest {
    Path data; Db db; ControlRoom cr; Alerts alerts;
    ControlRoom.User admin, fay, vic, rita;
    String device;
    int runs;
    final List<String[]> posts = Collections.synchronizedList(new ArrayList<>());   // url, signature, body

    interface Executable { void run() throws Exception; }
    static String code(Executable e) { return assertThrows(OoaException.class, e::run).code(); }

    @BeforeAll void start() throws Exception {
        data = Files.createTempDirectory("ooa-mon-e2e");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        fay = RepositoryLifecycleTest.person(cr, admin, "fay", "bot_creator");
        vic = RepositoryLifecycleTest.person(cr, admin, "vic", "viewer");
        cr.platform.createRole(admin, "alerters", "Manage alert rules", List.of("analytics.view", "alerts.manage", "repo.view"), null);
        rita = RepositoryLifecycleTest.person(cr, admin, "rita", "alerters");
        db.update("UPDATE users SET email = ? WHERE username = 'fay'", "fay@corp.example");
        db.update("UPDATE users SET email = ? WHERE username = 'admin'", "admin@corp.example");
        cr.checkin(admin, "Secret/Pay.flow.json", KernelTestKit.flow("pay"), "v1", true, null);
        cr.checkin(admin, "Open/Report.flow.json", KernelTestKit.flow("report"), "v1", true, null);
        // Secret: only administrators
        db.update("INSERT INTO folder_permissions (folder, principal, access, updated, updated_by) VALUES (?,?,?,?,?)", "Secret", "role:admin", "manage", ControlRoom.now(), "admin");
        Map<String, Object> d = cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "PC-1", "pc-1", "Windows 11", "0.2.0", null);
        device = (String) d.get("device_id");
        alerts = cr.modules.service(Alerts.class);
        alerts.sender().poster((url, headers, body) -> { posts.add(new String[] {url, headers.get("X-OOA-Signature"), body, headers.get("X-OOA-Timestamp")}); return new AlertSender.Outcome(true, 200, false, null); });
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    void run(String bot, String status) throws InterruptedException {
        Thread.sleep(3);
        db.update("INSERT INTO runs (id, bot_path, version, device_id, status, inputs, requested_by, source, created, started, finished, cancel_requested, pause_requested, duration_ms, error) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)", "mr_run" + (++runs), bot, 1, device, status, "{}", "admin", "manual", Instant.now(), Instant.now(), Instant.now(), false, false, 1000L,
                status.equals("failed") ? JsonLite.write(Map.of("code", "WEB.TIMEOUT", "message", "slow")) : null);
        Thread.sleep(3);
    }

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> list(ControlRoom.User u, Map<String, String> q) { return (List<Map<String, Object>>) alerts.list(u, q).get("alerts"); }

    Map<String, Object> ruleOf(String id) { return db.one("SELECT * FROM alert_rules WHERE id = ?", id); }

    /** M-2: a rule about an agent the manager may not see answers "not found" to every change by id. */
    @Test @Order(1)
    void hiddenRulesCannotBeChangedById() {
        String id = (String) alerts.saveRule(admin, null, Map.of("name", "Pay fails", "kind", "run_failed", "scope", "Secret/Pay.flow.json", "notify_to", List.of("user:admin")), null).get("id");
        String waits = (String) alerts.saveRule(admin, null, Map.of("name", "Pay waits", "kind", "run_waiting", "scope", "Secret/Pay.flow.json", "notify_to", List.of("user:admin")), null).get("id");
        assertTrue(alerts.rules(rita).stream().noneMatch(r -> Set.of(id, waits).contains(r.get("id"))));
        assertEquals("CR.NOT_FOUND", code(() -> alerts.saveRule(rita, id, Map.of("name", "Taken", "kind", "run_failed", "notify_to", List.of("user:rita")), null)));
        assertEquals("CR.NOT_FOUND", code(() -> alerts.setEnabled(rita, id, false, null)));
        assertEquals("CR.NOT_FOUND", code(() -> alerts.snooze(rita, id, 60, null)));
        assertEquals("CR.NOT_FOUND", code(() -> alerts.test(rita, id, null)));
        assertEquals("CR.NOT_FOUND", code(() -> alerts.deleteRule(rita, id, null)));
        assertEquals("Pay fails", ruleOf(id).get("name"));
        alerts.deleteRule(admin, id, null); alerts.deleteRule(admin, waits, null);
    }

    /** M-3: rules, Notify me, open failure-rate alerts and widgets follow a moved agent and a renamed folder. */
    @Test @Order(2)
    void rulesAndWidgetsFollowAMove() throws Exception {
        String id = (String) alerts.saveRule(admin, null, Map.of("name", "Report rate", "kind", "failure_rate", "scope", "Open/Report.flow.json", "notify_to", List.of("user:admin")), null).get("id");
        alerts.notifyMe(admin, Map.of("agent", "Open/Report.flow.json", "on", "success"), null);
        Dashboards dashboards = cr.modules.service(Dashboards.class);
        String dash = (String) dashboards.save(admin, null, Map.of("name", "Ops", "widgets", List.of(Map.of("title", "Runs", "type", "number", "source", "runs", "metric", "runs", "bot", "Open/Report.flow.json"))), null).get("id");
        for (int i = 0; i < 3; i++) run("Open/Report.flow.json", "failed");
        alerts.check();
        assertEquals(1, list(admin, Map.of("rule", id)).size());
        cr.folders.rename(admin, "Open", "Shared", null);
        assertEquals("Shared/Report.flow.json", ruleOf(id).get("scope"));
        cr.moveBot(admin, "Shared/Report.flow.json", "Daily", null);
        assertEquals("Daily/Report.flow.json", ruleOf(id).get("scope"));
        assertEquals("Report succeeds", alerts.mine(admin).get(0).get("name"));
        assertTrue(String.valueOf(db.one("SELECT widgets FROM dashboards WHERE id = ?", dash).get("widgets")).contains("Daily/Report.flow.json"));
        alerts.check();
        assertEquals(1L, cr.count("SELECT COUNT(*) AS n FROM alerts WHERE rule_id = ?", id), "still the same alert");
        cr.moveBot(admin, "Daily/Report.flow.json", "Shared", null);
        cr.folders.rename(admin, "Shared", "Open", null);
        alerts.removeMine(admin, (String) alerts.mine(admin).get(0).get("id"), null);
        // M-24: deleting a rule says in its alerts' history why they ended
        String alert = (String) list(admin, Map.of("rule", id)).get(0).get("id");
        alerts.deleteRule(admin, id, null);
        assertEquals("the rule was deleted", db.one("SELECT detail FROM alert_events WHERE alert_id = ? AND action = 'cleared'", alert).get("detail"));
        db.update("DELETE FROM runs");
    }

    /** M-6, M-16: the CSVs. */
    @Test @Order(3)
    void csvs() throws Exception {
        db.update("INSERT INTO runs (id, bot_path, version, status, inputs, requested_by, source, created, finished, cancel_requested, pause_requested) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                "no_runner", "Open/Report.flow.json", 1, "failed", "{}", "admin", "manual", ControlRoom.now(), ControlRoom.now(), false, false);   // whole milliseconds, as runs are created: the database would round more digits up, past the period's end
        String csv = cr.modules.service(Analytics.class).csv(admin, "run_history", Map.of("days", "1"));
        assertTrue(csv.contains("no_runner"), csv);
        db.update("DELETE FROM runs");
        for (String n : List.of("a", "b")) db.update("INSERT INTO alerts (id, rule_id, rule_name, kind, subject, message, severity, status, raised) VALUES (?,?,?,?,?,?,?,?,?)",
                "csv_" + n, "r_csv", "100%_done", "queue_overdue", n, "m", "warning", "open", Instant.now());
        assertFalse(alerts.csvExport(admin, Map.of("rule", "r_csv"), null).contains("\r\n\r\n"));
        assertEquals(2, list(admin, Map.of("q", "100%_d")).size());
        assertEquals(0, list(admin, Map.of("q", "1%d")).size(), "% and _ are letters in a search");
        db.update("DELETE FROM alerts WHERE rule_id = 'r_csv'");
    }

    /** M-8: held alerts are told when the snooze ends, if still open; "cleared" goes only to whoever was told. */
    @Test @Order(4)
    void messagesAroundASnooze() throws Exception {
        cr.platform.updateSettings(admin, Map.of("alert_clear_after_checks", 1), null);
        try {
            String id = (String) alerts.saveRule(admin, null, Map.of("name", "Rate", "kind", "failure_rate", "scope", "Open/Report.flow.json",
                    "notify_to", List.of("user:admin"), "webhook_url", "https://hooks.example.com/rate"), null).get("id");
            alerts.snooze(admin, id, 60, null);
            for (int i = 0; i < 3; i++) run("Open/Report.flow.json", "failed");
            alerts.check();
            String sends = "SELECT COUNT(*) AS n FROM alert_sends WHERE rule_id = ? AND purpose = ?";
            assertEquals(0L, cr.count(sends, id, "raised"));
            // it ends while snoozed: nobody was told of it, so nobody is told it ended
            db.update("UPDATE runs SET status = 'success', error = NULL");
            alerts.check();
            assertEquals(0, list(admin, Map.of("rule", id)).size());
            assertEquals(0L, cr.count(sends, id, "cleared"));
            // back, still true when the snooze ends: told then, once
            db.update("UPDATE runs SET status = 'failed'");
            alerts.check();
            assertEquals(0L, cr.count(sends, id, "raised"));
            alerts.snooze(admin, id, 0, null);
            alerts.check(); alerts.check();
            assertEquals(1L, cr.count(sends, id, "raised"));
            assertFalse(String.valueOf(list(admin, Map.of("rule", id)).get(0).get("delivery")).contains("held"));
            // told, then snoozed, then it ends: the webhook hears that it ended
            alerts.snooze(admin, id, 60, null);
            db.update("UPDATE runs SET status = 'success'");
            alerts.check();
            assertEquals(1L, cr.count(sends, id, "cleared"));
            alerts.deleteRule(admin, id, null);
        } finally {
            cr.platform.updateSettings(admin, Map.of("alert_clear_after_checks", 3), null);
            db.update("DELETE FROM runs");
        }
    }

    /** A post waits until its alert's delivery is stored, so "sent" is never written over with "waiting to be sent". */
    @Test @Order(4)
    void aPostWaitsForItsAlertsDelivery() throws Exception {
        String post = alerts.sender().enqueue("al_hold", "r_hold", "webhook", "raised", Map.of("event", "alert.raised"));
        alerts.sender().sendDue();
        assertEquals("pending", db.one("SELECT status FROM alert_sends WHERE id = ?", post).get("status"));
        assertEquals(0, ((Number) db.one("SELECT attempts FROM alert_sends WHERE id = ?", post).get("attempts")).intValue());
        db.update("DELETE FROM alert_sends WHERE id = ?", post);
    }

    /** M-12, M-22: a save over someone else's change is refused, and so is input that means nothing. */
    @Test @Order(5)
    void savesAreChecked() throws Exception {
        Map<String, Object> made = alerts.saveRule(admin, null, Map.of("name", "Any", "kind", "failure_rate", "notify_to", List.of("user:admin")), null);
        String id = (String) made.get("id"), seen = (String) made.get("updated");
        Thread.sleep(20);   // versions are told apart by their time: not two saves in one tick of the clock
        assertNotNull(alerts.saveRule(admin, id, Map.of("name", "First", "kind", "failure_rate", "notify_to", List.of("user:admin"), "updated", seen), null).get("updated"));
        assertEquals("ALERT.RULE_CHANGED", code(() -> alerts.saveRule(admin, id, Map.of("name", "Second", "kind", "failure_rate", "notify_to", List.of("user:admin"), "updated", seen), null)));
        assertEquals("First", ruleOf(id).get("name"));
        assertEquals("CR.BAD_INPUT", code(() -> alerts.saveRule(admin, id, Map.of("name", "x", "kind", "failure_rate", "notify_to", List.of("user:nobody")), null)));
        assertEquals("CR.BAD_INPUT", code(() -> alerts.saveRule(admin, id, Map.of("name", "x", "kind", "failure_rate", "notify_to", List.of("role:nobody")), null)));
        assertEquals("CR.BAD_INPUT", code(() -> alerts.saveRule(admin, id, Map.of("name", "x", "kind", "failure_rate", "notify_to", List.of("user:admin"), "threshold", "NaN"), null)));
        assertEquals("CR.BAD_INPUT", code(() -> alerts.saveRule(admin, null, Map.of("name", "My notice: x", "kind", "failure_rate", "notify_to", List.of("user:admin")), null)));
        assertEquals("CR.BAD_INPUT", code(() -> cr.platform.setMinutesSaved(admin, "Open/Report.flow.json", "x", null)));
        assertEquals("CR.BAD_INPUT", code(() -> cr.modules.service(Dashboards.class).save(admin, null, Map.of("name", "D", "shared_with", List.of("team:none"),
                "widgets", List.of(Map.of("title", "Runs", "type", "number", "source", "runs", "metric", "runs"))), null)));
        alerts.deleteRule(admin, id, null);
    }

    /** M-15, M-21: other people's own notices are not in the list or its count; undoing an acknowledgement lets the alert go. */
    @Test @Order(6)
    void ownNoticesAndUndo() throws Exception {
        long before = (long) alerts.list(admin, Map.of()).get("open");
        alerts.notifyMe(fay, Map.of("agent", "Open/Report.flow.json", "on", "failure"), null);
        Thread.sleep(5);
        run("Open/Report.flow.json", "failed");
        alerts.check();
        assertEquals(before, alerts.list(admin, Map.of()).get("open"));
        Map<String, Object> own = list(fay, Map.of()).stream().filter(a -> String.valueOf(a.get("rule_name")).startsWith("My notice: ")).findFirst().orElseThrow();
        String alert = (String) own.get("id");
        alerts.actions().acknowledge(admin, List.of(alert), null, null);
        alerts.actions().undo(admin, alert, null);
        assertNull(db.one("SELECT taken_by FROM alerts WHERE id = ?", alert).get("taken_by"));
        alerts.actions().take(admin, alert, false, null);
        alerts.actions().acknowledge(admin, List.of(alert), null, null);
        alerts.actions().undo(admin, alert, null);
        assertEquals("admin", db.one("SELECT taken_by FROM alerts WHERE id = ?", alert).get("taken_by"), "they said they were on it");
        alerts.removeMine(fay, (String) alerts.mine(fay).get(0).get("id"), null);
    }

    /** M-10: an empty value is not counted as a value. */
    @Test @Order(7)
    void anEmptyKpiIsNotAValue() {
        for (String[] k : new String[][] {{"k1", "ok"}, {"k2", ""}, {"k3", null}})
            db.update("INSERT INTO kpi_values (id, run_id, bot_path, name, num, text_value, ts) VALUES (?,?,?,?,?,?,?)", k[0], k[0], "Open/Report.flow.json", "outcome", null, k[1], Instant.now());
        Map<String, Object> f = cr.modules.service(Dashboards.class).figures(admin, Map.of("type", "number", "source", "kpi", "kpi", "outcome", "agg", "count"), ZoneOffset.UTC);
        assertEquals(0, new java.math.BigDecimal("1").compareTo((java.math.BigDecimal) f.get("value")), String.valueOf(f));
    }
}
