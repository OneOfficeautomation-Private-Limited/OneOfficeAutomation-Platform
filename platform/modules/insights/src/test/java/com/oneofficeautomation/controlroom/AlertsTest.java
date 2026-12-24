package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.repository.Lifecycle;
import com.oneofficeautomation.modules.insights.Alerts;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Alert rules: who may make them, failed runs (delivered to the inbox, held back in a storm), failure rates and silent runners that clear by themselves. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AlertsTest {
    Path data; Db db; ControlRoom cr;
    ControlRoom.User admin, carl;
    String device;
    int runs;

    interface Executable { void run() throws Exception; }
    static String code(Executable e) { return assertThrows(OoaException.class, e::run).code(); }

    @BeforeAll void start() throws Exception {
        data = Files.createTempDirectory("ooa-alerts");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        carl = RepositoryLifecycleTest.person(cr, admin, "carl", "bot_creator");
        cr.checkin(admin, "Finance/Pay.flow.json", KernelTestKit.flow("pay"), "v1", true, null);
        cr.checkin(admin, "Ops/Backup.flow.json", KernelTestKit.flow("backup"), "v1", true, null);
        Map<String, Object> d = cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "PC-1", "pc-1", "Windows 11", "0.2.0", null);
        device = (String) d.get("device_id");
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    /** A finished run, just now. */
    void run(String bot, String status, String errorCode) throws InterruptedException {
        Thread.sleep(3);   // after the rule's last check
        db.update("INSERT INTO runs (id, bot_path, version, device_id, status, inputs, requested_by, source, created, started, finished, cancel_requested, pause_requested, duration_ms, error) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)", "run_t" + (++runs), bot, 1, device, status, "{}", "admin", "manual", Instant.now(), Instant.now(), Instant.now(), false, false, 1000L,
                errorCode == null ? null : JsonLite.write(Map.of("code", errorCode, "message", "x")));
        Thread.sleep(3);
    }

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> open(String ruleId) {
        return ((List<Map<String, Object>>) cr.modules.service(Alerts.class).list(admin, Map.of("rule", ruleId)).get("alerts"));
    }

    @Test @Order(1)
    void onlyAlertManagersMakeRulesAndTheRulesAreChecked() {
        Map<String, Object> rule = new HashMap<>(Map.of("name", "Any failure", "kind", "run_failed", "notify_to", List.of("role:admin")));
        assertEquals("CR.FORBIDDEN", code(() -> cr.modules.service(Alerts.class).saveRule(carl, null, rule, null)));   // alerts.manage is for administrators
        assertEquals("CR.BAD_INPUT", code(() -> cr.modules.service(Alerts.class).saveRule(admin, null, Map.of("name", "x", "kind", "nope", "notify_to", List.of("role:admin")), null)));
        assertEquals("CR.BAD_INPUT", code(() -> cr.modules.service(Alerts.class).saveRule(admin, null, Map.of("name", "x", "kind", "run_failed"), null)));   // nobody to tell
        assertEquals("CR.BAD_INPUT", code(() -> cr.modules.service(Alerts.class).saveRule(admin, null, Map.of("name", "x", "kind", "run_failed", "notify_to", List.of("everyone")), null)));
        assertEquals("CR.BAD_INPUT", code(() -> cr.modules.service(Alerts.class).saveRule(admin, null, Map.of("name", "x", "kind", "failure_rate", "threshold", 150, "notify_to", List.of("role:admin")), null)));
        assertEquals("CR.NOT_FOUND", code(() -> cr.modules.service(Alerts.class).saveRule(admin, null, Map.of("name", "x", "kind", "runner_offline", "scope", "dev_nope", "notify_to", List.of("role:admin")), null)));
        assertEquals(List.of(), cr.modules.service(Alerts.class).rules(carl));   // carl may look (analytics.view)
    }

    @Test @Order(2)
    @SuppressWarnings("unchecked")
    void aFailedRunRaisesOneAlertSentToTheInboxUntilAcknowledged() throws Exception {
        String id = (String) cr.modules.service(Alerts.class).saveRule(admin, null, Map.of("name", "Any failure", "kind", "run_failed", "notify_to", List.of("role:admin", "ops@example.com")), null).get("id");
        run("Finance/Pay.flow.json", "failed", "WEB.TIMEOUT");
        run("Finance/Pay.flow.json", "success", null);
        cr.modules.service(Alerts.class).check();
        cr.modules.service(Alerts.class).check();   // the same failure is not raised twice
        List<Map<String, Object>> a = open(id);
        assertEquals(1, a.size());
        assertEquals("Pay failed: WEB.TIMEOUT x", a.get(0).get("message"));
        assertEquals("#/activity?run=run_t1", a.get(0).get("link"));
        Map<String, Object> delivery = (Map<String, Object>) a.get(0).get("delivery");
        assertEquals(List.of("role:admin"), delivery.get("inbox"));
        assertEquals(List.of("ops@example.com"), delivery.get("not_emailed"));   // e-mail is not set up here
        Map<String, Object> notice = db.one("SELECT title, assignee FROM human_tasks WHERE kind = 'notification'");
        assertEquals("Alert: Any failure", notice.get("title"));
        assertEquals("role:admin", notice.get("assignee"));
        assertEquals(1, cr.modules.service(Alerts.class).acknowledge(admin, List.of(a.get(0).get("id")), null).get("acknowledged"));
        assertEquals(0, open(id).size());
        // a storm of failures: 20 alerts, then one that says how many were held back
        for (int i = 0; i < 25; i++) run("Ops/Backup.flow.json", "failed", "FILE.NOT_FOUND");
        cr.modules.service(Alerts.class).check();
        List<Map<String, Object>> storm = open(id);
        assertEquals(21, storm.size());
        assertTrue(storm.stream().anyMatch(x -> String.valueOf(x.get("message")).startsWith("5 more alerts of this rule held back")));
        cr.modules.service(Alerts.class).deleteRule(admin, id, null);
        assertEquals(0, open(id).size());   // the rule's alerts are cleared; their history stays
    }

    @Test @Order(3)
    void aFailureRateAndASilentRunnerClearWhenTheyEnd() throws Exception {
        db.update("DELETE FROM runs");
        String rate = (String) cr.modules.service(Alerts.class).saveRule(admin, null, Map.of("name", "Backup failing", "kind", "failure_rate", "scope", "Ops/Backup.flow.json", "threshold", 50,
                "window_minutes", 60, "notify_to", List.of("user:admin"), "severity", "critical"), null).get("id");
        run("Ops/Backup.flow.json", "failed", "FILE.NOT_FOUND");
        run("Ops/Backup.flow.json", "failed", "FILE.NOT_FOUND");
        cr.modules.service(Alerts.class).check();
        assertEquals(0, open(rate).size());   // fewer than 3 finished runs do not count
        run("Ops/Backup.flow.json", "success", null);
        cr.modules.service(Alerts.class).check();
        assertEquals("67% of the runs of Backup failed in the last 60 minutes (2 of 3)", open(rate).get(0).get("message"));
        assertEquals("critical", open(rate).get(0).get("severity"));
        db.update("UPDATE runs SET status = 'success', error = NULL");
        cr.modules.service(Alerts.class).check();
        cr.modules.service(Alerts.class).check();
        assertEquals(1, open(rate).size(), "monitor review AL5: still open after two clean checks");
        cr.modules.service(Alerts.class).check();
        assertEquals(0, open(rate).size());
        assertEquals(1L, cr.count("SELECT COUNT(*) AS n FROM alerts WHERE rule_id = ? AND status = 'cleared'", rate));

        String silent = (String) cr.modules.service(Alerts.class).saveRule(admin, null, Map.of("name", "PC-1 silent", "kind", "runner_offline", "scope", device, "window_minutes", 5,
                "notify_to", List.of("role:admin")), null).get("id");
        db.update("UPDATE devices SET last_seen = ? WHERE id = ?", Instant.now().minusSeconds(600), device);
        cr.modules.service(Alerts.class).check();
        assertTrue(String.valueOf(open(silent).get(0).get("message")).startsWith("Runner PC-1 has not reported since"));
        db.update("UPDATE devices SET last_seen = ? WHERE id = ?", Instant.now(), device);
        for (int i = 0; i < 3; i++) cr.modules.service(Alerts.class).check();   // AL5: three clean checks
        assertEquals(0, open(silent).size());
        cr.modules.service(Alerts.class).setEnabled(admin, silent, false, null);
        db.update("UPDATE devices SET last_seen = ? WHERE id = ?", Instant.now().minusSeconds(600), device);
        cr.modules.service(Alerts.class).check();
        assertEquals(0, open(silent).size());   // a rule that is off is not checked
    }

    /** 29 Nov 2026: a schedule that did not run raises an alert; a holiday skip does not. */
    @Test @Order(10)
    void aScheduleThatDidNotRunRaisesAnAlert() throws Exception {
        Alerts alerts = cr.modules.service(Alerts.class);
        assertEquals("CR.NOT_FOUND", code(() -> alerts.saveRule(admin, null, Map.of("name", "x", "kind", "schedule_missed", "scope", "sch_nope", "notify_to", List.of("role:admin")), null)));
        String id = (String) alerts.saveRule(admin, null, Map.of("name", "Schedules", "kind", "schedule_missed", "notify_to", List.of("role:admin")), null).get("id");
        Thread.sleep(3);
        cr.audit.record("scheduler", "schedule.skip_overlap", "schedule", "sch_a", "the previous run is still going", "ok", null);
        cr.audit.record("scheduler", "schedule.skip_missed", "schedule", "sch_b", Map.of("due", "x"), "ok", null);
        cr.audit.record("scheduler", "schedule.fire", "schedule", "sch_c", "owner bob is disabled or deleted", "failed", null);
        cr.audit.record("scheduler", "schedule.skip_holiday", "schedule", "sch_d", "India", "ok", null);   // meant: no alert
        cr.audit.record("scheduler", "schedule.fire", "schedule", "sch_e", "started", "ok", null);          // started: no alert
        Thread.sleep(3);
        alerts.check();
        alerts.check();   // each problem is raised once
        List<String> msgs = open(id).stream().map(a -> String.valueOf(a.get("message"))).sorted().toList();
        assertEquals(3, msgs.size(), msgs.toString());
        assertTrue(msgs.get(0).startsWith("Schedule sch_a did not run: the previous run was still going"), msgs.get(0));
        assertTrue(msgs.get(1).startsWith("Schedule sch_b did not run: its time was missed"), msgs.get(1));
        assertTrue(msgs.get(2).contains("sch_c did not run: it could not be started: owner bob is disabled or deleted"), msgs.get(2));
        alerts.deleteRule(admin, id, null);
    }

    /** 29 Nov 2026: Teams alerts go to an address kept in the vault, as an Adaptive Card; a value that is no https address is not used. */
    @Test @Order(11)
    @SuppressWarnings("unchecked")
    void teamsAlertsUseTheAddressInTheVault() throws Exception {
        Alerts alerts = cr.modules.service(Alerts.class);
        assertEquals("CR.BAD_INPUT", code(() -> alerts.saveRule(admin, null, Map.of("name", "x", "kind", "run_failed", "notify_to", List.of("teams:no-slashes")), null)));
        assertEquals("CR.FORBIDDEN", code(() -> alerts.saveRule(admin, null, Map.of("name", "x", "kind", "run_failed", "notify_to", List.of("teams:nofolder/teams/url")), null)));
        cr.createLocker(admin, "ops", "Operations", "user:admin", null);
        db.update("INSERT INTO credentials (locker, name, attribute, ciphertext, updated, updated_by) VALUES (?,?,?,?,?,?)",
                "ops", "teams", "url", cr.vault.encrypt("http://not-https.example/hook", "ops/teams/url"), Instant.now(), "admin");
        String id = (String) alerts.saveRule(admin, null, Map.of("name", "Teams", "kind", "run_failed", "scope", "Ops/Backup.flow.json",
                "notify_to", List.of("teams:ops/teams/url", "teams:ops/missing/url")), null).get("id");
        run("Ops/Backup.flow.json", "failed", "FILE.NOT_FOUND");
        alerts.check();
        Map<String, Object> d = (Map<String, Object>) open(id).get(0).get("delivery");
        assertEquals(List.of("ops/teams/url", "ops/missing/url"), d.get("not_teams"));
        assertNotNull(d.get("teams_note"));
        alerts.deleteRule(admin, id, null);
        // the card itself
        Map<String, Object> card = Alerts.teamsCard("Critical alert: Pay", "Pay failed: X", Map.of("name", "Pay", "severity", "critical"), "#/activity?run=r1",
                "Finance/Pay.flow.json", "https://cc.example.com/");
        assertEquals("message", card.get("type"));
        Map<String, Object> att = (Map<String, Object>) ((List<Object>) card.get("attachments")).get(0);
        assertEquals("application/vnd.microsoft.card.adaptive", att.get("contentType"));
        Map<String, Object> content = (Map<String, Object>) att.get("content");
        assertEquals("AdaptiveCard", content.get("type"));
        String json = JsonLite.write(content);
        assertTrue(json.contains("Attention") && json.contains("Pay failed: X") && json.contains("\"Agent\"") && json.contains("https://cc.example.com/next/#/activity?run=r1"), json);
        assertFalse(JsonLite.write(Alerts.teamsCard("t", "m", Map.of("name", "n"), "#/x", null, "")).contains("Action.OpenUrl"));   // no public address: no button
    }

    /** 29 Nov 2026: Notify me: a person's own notices about an agent's runs or one run, without alerts.manage. */
    @Test @Order(12)
    void notifyMeTellsThePersonAboutAnAgentOrOneRun() throws Exception {
        Alerts alerts = cr.modules.service(Alerts.class);
        assertEquals("CR.BAD_INPUT", code(() -> alerts.notifyMe(carl, Map.of(), null)));
        assertEquals("CR.BAD_INPUT", code(() -> alerts.notifyMe(admin, Map.of("agent", "Ops/Backup.flow.json", "on", "sometimes"), null)));
        // either: two notices, asked twice still two
        alerts.notifyMe(admin, Map.of("agent", "Ops/Backup.flow.json", "on", "either"), null);
        Map<String, Object> again = alerts.notifyMe(admin, Map.of("agent", "Ops/Backup.flow.json", "on", "either"), null);
        assertEquals(2, ((List<?>) again.get("notices")).size());
        assertEquals(List.of("Backup fails", "Backup succeeds"), alerts.mine(admin).stream().map(n -> String.valueOf(n.get("name"))).sorted().toList());
        int before = db.query("SELECT id FROM human_tasks WHERE kind = 'notification' AND assignee = 'user:admin'").size();
        run("Ops/Backup.flow.json", "success", null);
        alerts.check();
        assertEquals(before + 1, db.query("SELECT id FROM human_tasks WHERE kind = 'notification' AND assignee = 'user:admin'").size());
        // one run: told when it ends, then the notice is gone
        db.update("INSERT INTO runs (id, bot_path, version, device_id, status, inputs, requested_by, source, created, cancel_requested, pause_requested) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                "run_long1", "Finance/Pay.flow.json", 1, device, "running", "{}", "admin", "manual", Instant.now(), false, false);
        alerts.notifyMe(admin, Map.of("run", "run_long1"), null);
        alerts.check();
        assertTrue(alerts.mine(admin).stream().anyMatch(n -> "run_ended".equals(n.get("kind"))));   // still running: still waiting
        db.update("UPDATE runs SET status = 'failed', finished = ?, error = ? WHERE id = ?", Instant.now(), JsonLite.write(Map.of("code", "WEB.TIMEOUT", "message", "slow")), "run_long1");
        alerts.check();
        assertFalse(alerts.mine(admin).stream().anyMatch(n -> "run_ended".equals(n.get("kind"))));   // told once, then removed
        Map<String, Object> told = db.one("SELECT title, description FROM human_tasks WHERE kind = 'notification' AND description LIKE 'Pay failed%'");
        assertNotNull(told);
        // only the owner removes a notice
        String id = (String) alerts.mine(admin).get(0).get("id");
        assertEquals("CR.NOT_FOUND", code(() -> alerts.removeMine(carl, id, null)));
        alerts.removeMine(admin, id, null);
        assertEquals(1, alerts.mine(admin).size());
    }

    /** Phase 3.1: the console pages the alerts list; severity and words are filtered before paging, and more says a next page exists. */
    @Test @Order(13)
    @SuppressWarnings("unchecked")
    void theAlertsListPagesAndFiltersBeforePaging() {
        Alerts alerts = cr.modules.service(Alerts.class);
        Instant t = Instant.now().minusSeconds(60);
        for (int i = 1; i <= 5; i++)
            db.update("INSERT INTO alerts (id, rule_id, rule_name, kind, subject, subject_label, message, severity, status, raised) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    "alp_" + i, "rule_page", "Paging rule", "run_failed", "s" + i, "Subject " + i, (i == 3 ? "Disk full on " : "Run failed on ") + i,
                    i % 2 == 0 ? "critical" : "warning", "open", t.plusSeconds(i));
        java.util.function.Function<Map<String, String>, Map<String, Object>> page = q -> {
            Map<String, String> m = new HashMap<>(q);
            m.put("rule", "rule_page");
            return alerts.list(admin, m);
        };
        java.util.function.Function<Map<String, Object>, List<Object>> ids = r -> ((List<Map<String, Object>>) r.get("alerts")).stream().map(a -> a.get("id")).toList();
        Map<String, Object> first = page.apply(Map.of("limit", "2"));
        assertEquals(List.of("alp_5", "alp_4"), ids.apply(first));   // newest first
        assertEquals(true, first.get("more"));
        Map<String, Object> second = page.apply(Map.of("limit", "2", "offset", "2"));
        assertEquals(List.of("alp_3", "alp_2"), ids.apply(second));
        assertEquals(true, second.get("more"));
        Map<String, Object> last = page.apply(Map.of("limit", "2", "offset", "4"));
        assertEquals(List.of("alp_1"), ids.apply(last));
        assertEquals(false, last.get("more"));
        assertEquals(false, page.apply(Map.of("limit", "5")).get("more"));   // exactly one full page: no next page
        assertEquals(List.of("alp_4", "alp_2"), ids.apply(page.apply(Map.of("severity", "critical"))));
        assertEquals(5, ids.apply(page.apply(Map.of("severity", "nope"))).size());   // an unknown severity does not filter
        assertEquals(List.of("alp_3"), ids.apply(page.apply(Map.of("q", "DISK"))));   // words in the message, any case
        assertEquals(List.of("alp_2"), ids.apply(page.apply(Map.of("q", "subject 2"))));   // or in the subject
        assertEquals(5, ids.apply(page.apply(Map.of("q", "paging rule"))).size());   // or in the rule's name
    }
}
