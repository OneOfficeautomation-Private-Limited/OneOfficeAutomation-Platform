package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.modules.insights.AlertSender;
import com.oneofficeautomation.modules.insights.AlertTiming;
import com.oneofficeautomation.modules.insights.Alerts;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Monitor review, alerts (AL1-AL12, 22 Dec 2026): folder-limited recipients and viewers, webhook secrecy and signing,
 * acknowledging as its own permission, flapping and clearing, one open alert per subject, every new event read, the
 * five kinds added 21 Dec, snooze, quiet hours and escalation, previews and CSV.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class MonitorReviewAlertsTest {
    Path data; Db db; ControlRoom cr; Alerts alerts;
    ControlRoom.User admin, fay, vic, rita;
    String device;
    int runs;
    final List<String[]> posts = Collections.synchronizedList(new ArrayList<>());   // url, signature, body

    interface Executable { void run() throws Exception; }
    static String code(Executable e) { return assertThrows(OoaException.class, e::run).code(); }

    @BeforeAll void start() throws Exception {
        data = Files.createTempDirectory("ooa-mr-alerts");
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

    @SuppressWarnings("unchecked")
    Map<String, Object> delivery(Map<String, Object> a) { return (Map<String, Object>) a.get("delivery"); }

    Map<String, Object> ofAgent(String rule, String bot) {
        return list(admin, Map.of("rule", rule, "status", "all")).stream().filter(a -> bot.equals(a.get("bot_path"))).findFirst().orElseThrow();
    }

    /** AL1/AL3/AL7: people are told and shown only what they may see; "any agent" rules that send outside need every folder. */
    @Test @Order(1)
    void foldersLimitWhoIsToldAndWhoSees() throws Exception {
        String id = (String) alerts.saveRule(admin, null, Map.of("name", "Any failure", "kind", "run_failed",
                "notify_to", List.of("user:fay", "user:admin", "role:bot_creator", "fay@corp.example", "ops@outside.example")), null).get("id");
        run("Secret/Pay.flow.json", "failed");
        run("Open/Report.flow.json", "failed");
        alerts.check();
        Map<String, Object> secret = delivery(ofAgent(id, "Secret/Pay.flow.json"));
        assertEquals(List.of("user:admin"), secret.get("inbox"));
        assertEquals(List.of("user:fay", "role:bot_creator", "fay@corp.example"), secret.get("left_out"));
        Map<String, Object> open = delivery(ofAgent(id, "Open/Report.flow.json"));
        assertEquals(List.of("user:fay", "user:admin", "role:bot_creator"), open.get("inbox"));
        assertNull(open.get("left_out"));
        // the list, its pages and its open count only hold what the person may see (in SQL: a full page)
        List<Map<String, Object>> fays = list(fay, Map.of("rule", id, "limit", "1"));
        assertEquals(1, fays.size());
        assertEquals("Open/Report.flow.json", fays.get(0).get("bot_path"));
        assertEquals(false, alerts.list(fay, Map.of("rule", id, "limit", "1")).get("more"));
        assertEquals(2L, alerts.list(admin, Map.of()).get("open"));
        assertEquals(1L, alerts.list(fay, Map.of()).get("open"));
        assertFalse(list(fay, Map.of()).stream().anyMatch(a -> a.containsKey("open_key")));
        // AL3: an AI budget alert only for people who see model connections
        db.update("INSERT INTO alerts (id, rule_id, rule_name, kind, subject, message, severity, status, raised) VALUES (?,?,?,?,?,?,?,?,?)",
                "al_budget", "r_budget", "Budget", "ai_budget", "gpt@2026-12", "The model connection gpt has used 90%", "warning", "open", Instant.now());
        assertTrue(list(admin, Map.of()).stream().anyMatch(a -> "al_budget".equals(a.get("id"))));
        assertFalse(list(fay, Map.of()).stream().anyMatch(a -> "al_budget".equals(a.get("id"))));
        assertEquals("CR.NOT_FOUND", code(() -> alerts.actions().history(fay, ofAgent(id, "Secret/Pay.flow.json").get("id").toString())));
        // AL1: a rule manager who may not see every folder cannot send "any agent" alerts outside
        assertEquals("ALERT.OUTSIDE_NEEDS_ALL_FOLDERS", code(() -> alerts.saveRule(rita, null, Map.of("name", "x", "kind", "run_failed", "notify_to", List.of("ops@outside.example")), null)));
        assertEquals("ALERT.OUTSIDE_NEEDS_ALL_FOLDERS", code(() -> alerts.saveRule(rita, null, Map.of("name", "x", "kind", "failure_rate", "webhook_url", "https://hooks.example.com/x"), null)));
        String ritas = (String) alerts.saveRule(rita, null, Map.of("name", "Mine", "kind", "run_failed", "notify_to", List.of("user:rita")), null).get("id");
        alerts.deleteRule(rita, ritas, null);
        alerts.deleteRule(admin, id, null);
        db.update("DELETE FROM alerts WHERE id = 'al_budget'");
    }

    /** AL1: Notify me checks its owner again when it tells: losing access to the agent stops the notices. */
    @Test @Order(2)
    void notifyMeChecksItsOwnerAgain() throws Exception {
        alerts.notifyMe(fay, Map.of("agent", "Open/Report.flow.json", "on", "failure"), null);
        db.update("INSERT INTO folder_permissions (folder, principal, access, updated, updated_by) VALUES (?,?,?,?,?)", "Open", "role:admin", "manage", ControlRoom.now(), "admin");
        try {
            run("Open/Report.flow.json", "failed");
            alerts.check();
            String rule = (String) alerts.mine(fay).get(0).get("id");
            Map<String, Object> a = db.one("SELECT delivery FROM alerts WHERE rule_id = ?", rule);
            assertTrue(String.valueOf(a.get("delivery")).contains("\"left_out\":[\"user:fay\"]"), String.valueOf(a.get("delivery")));
            alerts.removeMine(fay, rule, null);
        } finally {
            db.update("DELETE FROM folder_permissions WHERE folder = 'Open'");
        }
    }

    /** AL2/AL10: webhook addresses are kept in the vault, never listed, signed, sent from the database, their outcome recorded. */
    @Test @Order(3)
    @SuppressWarnings("unchecked")
    void webhooksAreSecretSignedAndRecorded() throws Exception {
        Map<String, Object> saved = alerts.saveRule(admin, null, Map.of("name", "Hook", "kind", "run_failed", "scope", "Open/Report.flow.json",
                "webhook_url", "https://hooks.example.com/alerts?token=abc"), null);
        String id = (String) saved.get("id"), secret = (String) saved.get("webhook_secret");
        assertNotNull(secret, "the signing secret is shown once");
        Map<String, Object> row = db.one("SELECT webhook_url, webhook_vault FROM alert_rules WHERE id = ?", id);
        assertNull(row.get("webhook_url"));
        assertFalse(String.valueOf(row.get("webhook_vault")).contains("hooks.example.com"));
        Map<String, Object> listed = alerts.rules(admin).stream().filter(r -> id.equals(r.get("id"))).findFirst().orElseThrow();
        assertEquals(true, listed.get("has_webhook"));
        assertFalse(JsonLite.write(listed).contains("hooks.example.com"));
        Map<String, Object> viewers = alerts.rules(vic).stream().filter(r -> id.equals(r.get("id"))).findFirst().orElseThrow();
        assertFalse(viewers.containsKey("has_webhook"), "only rule managers learn there is a webhook");
        // an edit without the address keeps it, and the secret
        assertNull(alerts.saveRule(admin, id, Map.of("name", "Hook", "kind", "run_failed", "scope", "Open/Report.flow.json"), null).get("webhook_secret"));
        // a plain address of an earlier release moves into the vault when read
        db.update("UPDATE alert_rules SET webhook_vault = NULL, webhook_url = ? WHERE id = ?", "https://hooks.example.com/old", id);
        alerts.rules(admin);
        assertNull(db.one("SELECT webhook_url FROM alert_rules WHERE id = ?", id).get("webhook_url"));
        String fresh = (String) alerts.saveRule(admin, id, Map.of("name", "Hook", "kind", "run_failed", "scope", "Open/Report.flow.json", "new_secret", true), null).get("webhook_secret");
        assertNotNull(fresh);
        posts.clear();
        run("Open/Report.flow.json", "failed");
        alerts.check();
        Map<String, Object> a = list(admin, Map.of("rule", id)).get(0);
        // the background sender may already have sent it
        assertTrue(List.of("waiting to be sent", "sent (HTTP 200)").contains(String.valueOf(delivery(a).get("webhook"))), String.valueOf(delivery(a)));
        // sent in the background after the check, or here: wait until nothing is left to send
        for (int i = 0; i < 100 && cr.count("SELECT COUNT(*) AS n FROM alert_sends WHERE rule_id = ? AND status = 'pending'", id) > 0; i++) { alerts.sender().sendDue(); Thread.sleep(100); }
        assertEquals(1, posts.size());
        assertEquals("https://hooks.example.com/old", posts.get(0)[0]);
        assertEquals("sha256=" + EventSubscriptions.sign(fresh, posts.get(0)[3], posts.get(0)[2]), posts.get(0)[1]);
        assertTrue(posts.get(0)[2].contains("\"event\":\"alert.raised\""));
        assertEquals("sent (HTTP 200)", delivery(list(admin, Map.of("rule", id)).get(0)).get("webhook"));
        // a receiver that keeps failing: tried again, then recorded as failed
        alerts.sender().poster((url, headers, body) -> new AlertSender.Outcome(false, 503, true, "The receiver answered HTTP 503"));
        run("Open/Report.flow.json", "failed");
        alerts.check();
        // tried again until it gives up (the background sender may take a turn too)
        for (int i = 0; i < 100 && cr.count("SELECT COUNT(*) AS n FROM alert_sends WHERE rule_id = ? AND status = 'pending'", id) > 0; i++) {
            db.update("UPDATE alert_sends SET next_try = ? WHERE status = 'pending'", Instant.now().minusSeconds(1));
            alerts.sender().sendDue();
            Thread.sleep(50);
        }
        Map<String, Object> failed = list(admin, Map.of("rule", id)).get(0);
        assertTrue(String.valueOf(delivery(failed).get("webhook")).startsWith("failed after 4 attempts: The receiver answered HTTP 503"), String.valueOf(delivery(failed)));
        alerts.sender().poster((url, headers, body) -> { posts.add(new String[] {url, headers.get("X-OOA-Signature"), body, headers.get("X-OOA-Timestamp")}); return new AlertSender.Outcome(true, 200, false, null); });
        // a test is sent at once and says how it went
        assertEquals("sent (HTTP 200)", alerts.test(admin, id, null).get("webhook"));
        alerts.saveRule(admin, id, Map.of("name", "Hook", "kind", "run_failed", "scope", "Open/Report.flow.json", "remove_webhook", true, "notify_to", List.of("user:admin")), null);
        assertNull(db.one("SELECT webhook_vault FROM alert_rules WHERE id = ?", id).get("webhook_vault"));
        alerts.deleteRule(admin, id, null);
    }

    /** AL4: acknowledging needs its permission; a comment, undo, who is on it, and the history. */
    @Test @Order(4)
    @SuppressWarnings("unchecked")
    void acknowledgingIsItsOwnPermission() throws Exception {
        String id = (String) alerts.saveRule(admin, null, Map.of("name", "Report fails", "kind", "run_failed", "scope", "Open/Report.flow.json", "notify_to", List.of("user:admin")), null).get("id");
        run("Open/Report.flow.json", "failed");
        alerts.check();
        String alert = (String) list(admin, Map.of("rule", id)).get(0).get("id");
        assertEquals("CR.FORBIDDEN", code(() -> alerts.actions().acknowledge(vic, List.of(alert), null, null)));   // the viewer role sees, does not acknowledge
        assertEquals("CR.FORBIDDEN", code(() -> alerts.actions().take(fay, alert, false, null)));
        assertEquals(Map.of("taken_by", "admin"), alerts.actions().take(admin, alert, false, null));
        alerts.actions().comment(admin, alert, "Looking at the network", null);
        assertEquals(1, alerts.actions().acknowledge(admin, List.of(alert), "Proxy restarted", null).get("acknowledged"));
        Map<String, Object> a = db.one("SELECT status, ack_comment, taken_by FROM alerts WHERE id = ?", alert);
        assertEquals("acknowledged", a.get("status"));
        assertEquals("Proxy restarted", a.get("ack_comment"));
        alerts.actions().undo(admin, alert, null);
        assertEquals("open", db.one("SELECT status FROM alerts WHERE id = ?", alert).get("status"));
        List<Map<String, Object>> h = (List<Map<String, Object>>) alerts.actions().history(admin, alert).get("history");
        assertEquals(List.of("raised", "taken", "comment", "acknowledged", "reopened"), h.stream().map(x -> x.get("action")).toList());
        // AL11: the list as CSV, with its filters, audited
        String csv = alerts.csvExport(admin, Map.of("rule", id, "status", "all"), null);
        assertTrue(csv.startsWith("Raised,Severity,Status,Rule,Alert"), csv);
        assertTrue(csv.contains("Report failed: WEB.TIMEOUT slow"), csv);
        assertNotNull(db.one("SELECT seq FROM audit WHERE action = 'alert.export'"));
        alerts.deleteRule(admin, id, null);
    }

    /** AL5: a state that flaps stays one alert; it clears after the clean checks, says so (bell, webhook), and is raised again only after. */
    @Test @Order(5)
    void flappingStaysOneAlertAndClearsAfterCleanChecks() throws Exception {
        db.update("DELETE FROM runs");
        String id = (String) alerts.saveRule(admin, null, Map.of("name", "Report failing", "kind", "failure_rate", "scope", "Open/Report.flow.json", "threshold", 50,
                "notify_to", List.of("user:admin"), "webhook_url", "https://hooks.example.com/rate"), null).get("id");
        for (int i = 0; i < 3; i++) run("Open/Report.flow.json", "failed");
        alerts.check();
        assertEquals(1, list(admin, Map.of("rule", id)).size());
        db.update("UPDATE runs SET status = 'success', error = NULL");
        alerts.check();   // one clean check
        db.update("UPDATE runs SET status = 'failed'");
        alerts.check();   // back: the count starts over, no second alert
        db.update("UPDATE runs SET status = 'success'");
        alerts.check(); alerts.check();
        assertEquals(1, list(admin, Map.of("rule", id)).size(), "two clean checks: still open");
        assertEquals(1L, cr.count("SELECT COUNT(*) AS n FROM alerts WHERE rule_id = ?", id));
        alerts.check();
        assertEquals(0, list(admin, Map.of("rule", id)).size());
        Map<String, Object> cleared = db.one("SELECT id, open_key FROM alerts WHERE rule_id = ? AND status = 'cleared'", id);
        assertNull(cleared.get("open_key"));
        assertEquals(1L, cr.count("SELECT COUNT(*) AS n FROM alert_sends WHERE alert_id = ? AND purpose = 'cleared'", cleared.get("id")), "the webhook is told it cleared");
        assertEquals(1L, cr.count("SELECT COUNT(*) AS n FROM alert_events WHERE alert_id = ? AND action = 'cleared'", cleared.get("id")));
        alerts.deleteRule(admin, id, null);
    }

    /** AL6: the database keeps one open alert per rule and subject; event rules read every new row, not the first 1,000. */
    @Test @Order(6)
    void oneOpenAlertPerSubjectAndEveryNewRowRead() throws Exception {
        db.update("INSERT INTO alerts (id, rule_id, rule_name, kind, subject, message, severity, status, raised, open_key) VALUES (?,?,?,?,?,?,?,?,?,?)",
                "al_k1", "r_k", "K", "runner_offline", "dev_x", "m", "warning", "open", Instant.now(), "r_k|dev_x");
        assertEquals("CR.CONFLICT", code(() -> db.update("INSERT INTO alerts (id, rule_id, rule_name, kind, subject, message, severity, status, raised, open_key) VALUES (?,?,?,?,?,?,?,?,?,?)",
                "al_k2", "r_k", "K", "runner_offline", "dev_x", "m", "warning", "open", Instant.now(), "r_k|dev_x")));
        db.update("DELETE FROM alerts WHERE id = 'al_k1'");
        db.update("DELETE FROM runs");
        // off while the runs are written, so the leader's clock does not check half of them
        String id = (String) alerts.saveRule(admin, null, Map.of("name", "Storm", "kind", "run_failed", "scope", "Open/Report.flow.json", "notify_to", List.of("user:admin"), "enabled", false), null).get("id");
        try {
        Thread.sleep(5);
        Instant t = Instant.now().minusSeconds(5);   // all finished before the check
        for (int i = 0; i < 1205; i++)
            db.update("INSERT INTO runs (id, bot_path, version, device_id, status, inputs, requested_by, source, created, finished, cancel_requested, pause_requested) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                    "storm_" + i, "Open/Report.flow.json", 1, device, "failed", "{}", "admin", "manual", t, t.plusMillis(i % 600), false, false);
        db.update("UPDATE alert_rules SET last_checked = ?, enabled = ? WHERE id = ?", t.minusSeconds(1), true, id);
        alerts.check();
        // every failed run is either its own alert or counted in a "held back" one (the leader's clock may check too)
        int counted = 0;
        for (Map<String, Object> a : db.query("SELECT subject, message FROM alerts WHERE rule_id = ?", id)) {
            String m = String.valueOf(a.get("message"));
            counted += String.valueOf(a.get("subject")).startsWith("burst@") ? Integer.parseInt(m.substring(0, m.indexOf(' '))) : 1;
        }
        assertEquals(1205, counted, "all 1,205 read, in pages of 1,000");
        } finally {
            alerts.deleteRule(admin, id, null);
            db.update("DELETE FROM runs");
        }
    }

    /** AL12: the five kinds added 21 Dec 2026 raise and clear. */
    @Test @Order(7)
    void theFiveKindsOf21December() throws Exception {
        cr.platform.updateSettings(admin, Map.of("alert_clear_after_checks", 1), null);
        try {
            Instant old = Instant.now().minus(Duration.ofMinutes(30));
            db.update("INSERT INTO runs (id, bot_path, version, device_id, status, inputs, requested_by, source, created, cancel_requested, pause_requested) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    "wait_1", "Open/Report.flow.json", 1, device, "queued", "{}", "admin", "manual", old, false, false);
            db.update("INSERT INTO devices (id, name, agent_version, secret_hash, enabled, last_seen, registered) VALUES (?,?,?,?,?,?,?)", "dev_new", "PC-NEW", "0.3.0", "x", true, Instant.now(), Instant.now());
            db.update("UPDATE devices SET last_seen = ? WHERE id = ?", old, device);
            db.update("INSERT INTO device_pools (id, name, devices, created) VALUES (?,?,?,?)", "pool_1", "Night", device, Instant.now());
            db.update("INSERT INTO triggers (id, name, bot_path, device_id, kind, enabled) VALUES (?,?,?,?,?,?)", "trg_1", "Inbox", "Open/Report.flow.json", device, "email", true);
            db.update("INSERT INTO trigger_pending (id, trigger_id, created, attempts, status) VALUES (?,?,?,?,?)", "tp_1", "trg_1", Instant.now(), 3, "dead");
            db.update("INSERT INTO queues (id, name, max_attempts, processing, created, dispatch_error) VALUES (?,?,?,?,?,?)", "q_1", "Invoices", 3, true, Instant.now(), "no runner");
            Map<String, String> found = new LinkedHashMap<>();
            for (String[] k : new String[][] {{"run_waiting", "waited to start"}, {"runner_old_version", "runs version 0.2.0; others run 0.3.0"},
                    {"pool_no_runner", "No runner of the pool Night"}, {"trigger_events_kept", "1 event of the trigger Inbox could not start a run (1 given up)"},
                    {"queue_held", "could not start its agent: no runner"}}) {
                String id = (String) alerts.saveRule(admin, null, Map.of("name", k[0], "kind", k[0], "notify_to", List.of("user:admin")), null).get("id");
                alerts.check();
                List<Map<String, Object>> a = list(admin, Map.of("rule", id));
                assertEquals(1, a.size(), k[0]);
                assertTrue(String.valueOf(a.get(0).get("message")).contains(k[1]), k[0] + ": " + a.get(0).get("message"));
                found.put(k[0], id);
            }
            // the conditions end: each clears
            db.update("UPDATE runs SET status = 'running' WHERE id = 'wait_1'");
            db.update("UPDATE devices SET agent_version = '0.3.0', last_seen = ? WHERE id = ?", Instant.now(), device);
            db.update("DELETE FROM trigger_pending");
            db.update("UPDATE queues SET dispatch_error = NULL");
            alerts.check();
            for (var e : found.entrySet()) { assertEquals(0, list(admin, Map.of("rule", e.getValue())).size(), e.getKey()); alerts.deleteRule(admin, e.getValue(), null); }
        } finally {
            cr.platform.updateSettings(admin, Map.of("alert_clear_after_checks", 3), null);
        }
    }

    /** AL8: snoozed rules and quiet hours raise and list but tell nobody; an alert not acknowledged escalates once. */
    @Test @Order(8)
    void snoozeQuietHoursAndEscalation() throws Exception {
        String id = (String) alerts.saveRule(admin, null, Map.of("name", "Report", "kind", "run_failed", "scope", "Open/Report.flow.json", "notify_to", List.of("user:admin"),
                "escalate_minutes", 10, "escalate_to", List.of("role:admin")), null).get("id");
        assertEquals("CR.BAD_INPUT", code(() -> alerts.saveRule(admin, id, Map.of("name", "Report", "kind", "run_failed", "notify_to", List.of("user:admin"), "escalate_minutes", 10), null)));
        alerts.snooze(admin, id, 60, null);
        run("Open/Report.flow.json", "failed");
        alerts.check();
        Map<String, Object> a = list(admin, Map.of("rule", id)).get(0);
        assertTrue(String.valueOf(delivery(a).get("held")).startsWith("Nobody was told: the rule is snoozed until"), String.valueOf(delivery(a)));
        String mine = "%" + a.get("id") + "%";   // this alert's own notices
        assertEquals(0, db.query("SELECT id FROM human_tasks WHERE kind = 'notification' AND data LIKE ?", mine).size());
        alerts.snooze(admin, id, 0, null);
        // not acknowledged for longer than 10 minutes: sent to the second list, once
        db.update("UPDATE alerts SET raised = ? WHERE id = ?", Instant.now().minus(Duration.ofMinutes(15)), a.get("id"));
        alerts.check();
        alerts.check();
        assertNotNull(db.one("SELECT escalated FROM alerts WHERE id = ?", a.get("id")).get("escalated"));
        assertEquals(1, db.query("SELECT id FROM human_tasks WHERE kind = 'notification' AND data LIKE ?", mine).size(), "the escalation list is told, once");
        assertEquals(1L, cr.count("SELECT COUNT(*) AS n FROM alert_events WHERE alert_id = ? AND action = 'escalated'", a.get("id")));
        // quiet hours, past midnight, on chosen days
        ZoneId z = ZoneId.of("Asia/Kolkata");
        Map<String, Object> rule = new HashMap<>(Map.of("quiet_from", "22:00", "quiet_to", "06:00", "quiet_zone", "Asia/Kolkata", "quiet_days", "FRI"));
        assertNotNull(AlertTiming.held(rule, ZonedDateTime.of(2026, 12, 25, 23, 0, 0, 0, z).toInstant()));    // Friday night
        assertNotNull(AlertTiming.held(rule, ZonedDateTime.of(2026, 12, 26, 5, 0, 0, 0, z).toInstant()));     // Saturday early: Friday's window
        assertNull(AlertTiming.held(rule, ZonedDateTime.of(2026, 12, 26, 23, 0, 0, 0, z).toInstant()));       // Saturday night
        assertNull(AlertTiming.held(rule, ZonedDateTime.of(2026, 12, 25, 12, 0, 0, 0, z).toInstant()));
        assertEquals("CR.BAD_INPUT", code(() -> alerts.saveRule(admin, id, Map.of("name", "Report", "kind", "run_failed", "notify_to", List.of("user:admin"), "quiet_from", "22:00"), null)));
        alerts.deleteRule(admin, id, null);
    }

    /** AL9 and AL11: an "any agent" failure rate counts each agent; a preview shows what a rule matches now, as the person may see it. */
    @Test @Order(9)
    @SuppressWarnings("unchecked")
    void perAgentRatesAndPreview() throws Exception {
        db.update("DELETE FROM runs");
        for (int i = 0; i < 3; i++) run("Secret/Pay.flow.json", "failed");
        for (int i = 0; i < 20; i++) run("Open/Report.flow.json", "success");
        Map<String, Object> p = alerts.preview(admin, Map.of("kind", "failure_rate", "threshold", 50, "window_minutes", 60));
        assertEquals(1, p.get("count"), "pooled it would be 13%; Pay alone fails every time");
        assertTrue(String.valueOf(((List<Map<String, Object>>) p.get("matches")).get(0).get("message")).startsWith("100% of the runs of Pay failed"));
        assertEquals(1, alerts.preview(admin, Map.of("kind", "run_failed")).get("count") instanceof Integer n && n >= 3 ? 1 : 0);
        Map<String, Object> ritas = alerts.preview(rita, Map.of("kind", "failure_rate", "threshold", 50));
        assertEquals(0, ritas.get("count"));
        assertEquals(1, ritas.get("hidden"));
        assertEquals(0, alerts.preview(admin, Map.of("kind", "failure_rate", "threshold", 50, "min_runs", 4)).get("count"));
        assertEquals("CR.FORBIDDEN", code(() -> alerts.preview(fay, Map.of("kind", "run_failed"))));
    }
}
