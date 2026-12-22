package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.modules.notifications.Notifications;
import com.oneofficeautomation.modules.notifications.Preferences;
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
        // RU-057: started again by its supervisor; the notice says why it had stopped
        cr.events.emit("runner.restarted", Map.of("runner_id", device, "name", "PC-1", "reason", "2026-12-17T10:07:14 exit code 1: OutOfMemoryError"));
        n.drain();
        Map<String, Object> again = list(admin, Map.of()).get(0);
        assertEquals("Runner started again: PC-1", again.get("title"));
        assertTrue(String.valueOf(again.get("message")).contains("exit code 1: OutOfMemoryError"), String.valueOf(again));
        assertTrue(list(carl, Map.of()).stream().noneMatch(x -> x.get("event").equals("runner.restarted")));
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

    /** N2: each person's choices from the bell's cog, the workspace's and roles' defaults, and an administrator's lock. */
    @Test @Order(7) @SuppressWarnings("unchecked")
    void preferencesHideEventsAndAdministratorsSetDefaultsAndLocks() {
        cr.platform.updateSettings(admin, Map.of("notifications_on", 1), null);
        failedRun("Finance/Pay.flow.json");
        Preferences p = n.preferences;
        // the catalogue's defaults: in the app always; e-mail at once for critical; the summary for errors and warnings
        Map<String, Object> mine = p.mine(carl);
        Map<String, Object> runFailed = ((List<Map<String, Object>>) mine.get("events")).stream().filter(e -> e.get("event").equals("run.failed")).findFirst().orElseThrow();
        assertEquals(List.of(true, false, true, false, "default"), List.of(runFailed.get("in_app"), runFailed.get("email_now"), runFailed.get("summary"), runFailed.get("locked"), runFailed.get("from")));
        assertEquals(true, p.forPerson(carl).get("runner.offline").emailNow());
        assertEquals(false, mine.get("may_set_defaults"));

        // carl turns failed runs off in the app: they leave his list and count, not vera's
        int before = n.unread(carl);
        assertTrue(before > 0);
        p.setMine(carl, Map.of("event", "run.failed", "in_app", false));
        assertTrue(list(carl, Map.of()).stream().noneMatch(x -> "run.failed".equals(x.get("event"))));
        assertEquals(0, n.unread(carl));
        assertTrue(list(vera, Map.of()).stream().anyMatch(x -> "run.failed".equals(x.get("event"))));
        assertEquals("person", p.forPerson(carl).get("run.failed").from());
        // a channel left out keeps its value
        assertEquals(true, p.forPerson(carl).get("run.failed").summary());
        p.setMine(carl, Map.of("event", "run.failed", "reset", true));
        assertEquals("default", p.forPerson(carl).get("run.failed").from());
        assertEquals(before, n.unread(carl));

        // only administrators set defaults; a role's default applies to its people
        assertEquals("CR.FORBIDDEN", assertThrows(com.oneofficeautomation.sdk.OoaException.class, () -> p.setDefault(carl, Map.of("event", "run.failed"), null)).code());
        assertEquals("CR.FORBIDDEN", assertThrows(com.oneofficeautomation.sdk.OoaException.class, () -> p.defaults(vera)).code());
        p.setDefault(admin, Map.of("scope", "role", "role", "viewer", "event", "run.failed", "email_now", true), null);
        assertEquals(true, p.forPerson(vera).get("run.failed").emailNow());
        assertEquals("role", p.forPerson(vera).get("run.failed").from());
        assertEquals(false, p.forPerson(carl).get("run.failed").emailNow(), "carl is not a viewer");
        assertEquals("CR.BAD_INPUT", assertThrows(com.oneofficeautomation.sdk.OoaException.class, () -> p.setDefault(admin, Map.of("scope", "role", "role", "nobody", "event", "run.failed"), null)).code());
        assertEquals("CR.BAD_INPUT", assertThrows(com.oneofficeautomation.sdk.OoaException.class, () -> p.setMine(carl, Map.of("event", "no.such"))).code());

        // the workspace locks failed runs off in the app: nobody can turn them back on
        p.setMine(carl, Map.of("event", "run.failed", "in_app", true, "email_now", true));
        p.setDefault(admin, Map.of("scope", "workspace", "event", "run.failed", "in_app", false, "locked", true), null);
        Preferences.Choice c = p.forPerson(carl).get("run.failed");
        assertEquals(List.of(false, true, "workspace"), List.of(c.inApp(), c.locked(), c.from()), "the lock wins over carl's own choice");
        assertEquals("CR.FORBIDDEN", assertThrows(com.oneofficeautomation.sdk.OoaException.class, () -> p.setMine(carl, Map.of("event", "run.failed", "in_app", true))).code());
        assertTrue(list(vera, Map.of()).stream().noneMatch(x -> "run.failed".equals(x.get("event"))));
        Map<String, Object> d = p.defaults(admin);
        assertEquals(2, ((List<Object>) d.get("rows")).size());
        assertEquals("ok", db.one("SELECT result FROM audit WHERE action = 'notification.defaults' ORDER BY seq DESC LIMIT 1").get("result"));

        // the lock removed: carl's own choice counts again
        p.setDefault(admin, Map.of("scope", "workspace", "event", "run.failed", "reset", true), null);
        assertEquals("person", p.forPerson(carl).get("run.failed").from());
        assertEquals(true, p.forPerson(carl).get("run.failed").inApp());
    }

    /**
     * N3: e-mail goes through the mail account an administrator picks (none picked: nothing); a critical event is
     * e-mailed at once; the summary brings what a person chose for it, once; the checks find an expiring credential,
     * a waiting run and a missed schedule, each said once.
     */
    @Test @Order(8) @SuppressWarnings("unchecked")
    void emailsGoThroughThePickedMailAccountAndChecksFindLateThings() throws Exception {
        cr.platform.updateSettings(admin, Map.of("notifications_on", 1), null);
        db.update("UPDATE users SET email = ? WHERE username = ?", "admin@example.com", "admin");
        db.update("UPDATE users SET email = ? WHERE username = ?", "carl@example.com", "carl");
        n.mailings.inline = true;
        try (LicenseMailAndUsageTest.FakeSmtp smtp = new LicenseMailAndUsageTest.FakeSmtp()) {
            cr.createLocker(admin, "notices", "Notification mailbox", "user:admin", null);
            cr.setCredential(admin, "notices", "box", "password", "box-pw", null);
            Map<String, Object> acct = cr.mailAccounts.save(admin, null, Map.of("name", "Notices", "provider", "imap", "address", "notices@example.com",
                    "host", "127.0.0.1", "port", 993, "ssl", false, "secret_ref", "notices/box/password",
                    "smtp_host", "127.0.0.1", "smtp_port", smtp.port(), "smtp_security", "none"), null);
            String id = (String) acct.get("id");

            // none picked yet: a critical event is kept but not e-mailed
            assertFalse(n.mailings.ready());
            cr.events.emit("runner.offline", Map.of("runner_id", "dev_mail1", "name", "PC-MAIL-1"));
            n.drain();
            assertTrue(smtp.messages.isEmpty());

            Map<String, Object> picker = n.mailings.settings(admin);
            Map<String, Object> mine = ((List<Map<String, Object>>) picker.get("accounts")).stream().filter(a -> id.equals(a.get("id"))).findFirst().orElseThrow();
            assertEquals(true, mine.get("can_send"));
            assertThrows(Exception.class, () -> n.mailings.settings(carl), "only administrators see the picker");
            cr.platform.updateSettings(admin, Map.of("notification_mail_account", id), null);
            assertTrue(n.mailings.ready());

            // critical: e-mail at once to the people who see runners (admin), signed in as the account's user
            cr.events.emit("runner.offline", Map.of("runner_id", "dev_mail2", "name", "PC-MAIL-2"));
            n.drain();
            assertEquals(1, smtp.messages.size());
            assertEquals(List.of("admin@example.com"), smtp.rcpts);
            assertEquals("Runner stopped reporting: PC-MAIL-2", LicenseMailAndUsageTest.subject(smtp.messages.get(0)));
            assertTrue(smtp.messages.get(0).contains("From: notices@example.com"), smtp.messages.get(0));
            assertEquals("\0notices@example.com\0box-pw", new String(Base64.getDecoder().decode(smtp.auths.get(0))));

            // the summary: carl hourly; the first look starts it, the next brings what came since
            n.preferences.setMine(carl, Map.of("event", "run.failed", "summary", true, "email_now", false));
            n.mailings.setEvery(carl, "hourly");
            assertThrows(Exception.class, () -> n.mailings.setEvery(carl, "weekly"));
            db.update("UPDATE notification_mail SET last_sent = ? WHERE username = ?", Instant.now().minusSeconds(7200), "carl");
            db.update("UPDATE notifications SET created = ?", Instant.now().minusSeconds(3 * 3600));   // the earlier tests' notices are older than the last summary
            failedRun("Finance/Pay.flow.json");
            int before = smtp.messages.size();
            n.mailings.summaries();
            List<String> toCarl = new ArrayList<>();
            for (int i = before; i < smtp.messages.size(); i++) if (smtp.messages.get(i).contains("To: carl@example.com")) toCarl.add(smtp.messages.get(i));
            assertEquals(1, toCarl.size(), "one summary for carl");
            assertEquals("Summary: 1 notification", LicenseMailAndUsageTest.subject(toCarl.get(0)));
            String text = new String(Base64.getMimeDecoder().decode(toCarl.get(0).substring(toCarl.get(0).indexOf("\n\n") + 2)), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(text.contains("- Run failed: Pay (error)"), text);
            assertTrue(text.contains("WEB.TIMEOUT: The page did not answer"), text);
            assertTrue(text.matches("(?s).*\\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d UTC.*"), text);
            int after = smtp.messages.size();
            n.mailings.summaries();
            assertEquals(after, smtp.messages.size(), "nothing new, nothing sent");
            assertEquals("hourly", ((Map<String, Object>) ((Map<String, Object>) withMailOf(carl)).get("mail")).get("summary_every"));

            // the checks: a credential ending tomorrow, a run waiting an hour, a schedule an hour late; each said once
            db.update("UPDATE credential_meta SET expires = ? WHERE locker = 'notices' AND name = 'box'", java.time.LocalDate.now(java.time.ZoneOffset.UTC).plusDays(1).toString());
            db.update("INSERT INTO runs (id, bot_path, version, device_id, status, inputs, requested_by, source, created, cancel_requested, pause_requested) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    "run_wait1", "Finance/Pay.flow.json", 1, device, "queued", "{}", "admin", "manual", Instant.now().minusSeconds(3600), false, false);
            db.update("INSERT INTO schedules (id, name, bot_path, device_id, kind, every_minutes, time_zone, enabled, next_run, created_by) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    "sch_late1", "Morning pay", "Finance/Pay.flow.json", device, "every", 60, "UTC", true, Instant.now().minusSeconds(3600), "admin");
            int kept = n.checks.run();
            assertEquals(3, kept);
            assertEquals(0, n.checks.run(), "each said once");
            List<String> titles = list(admin, Map.of("limit", "50")).stream().map(x -> String.valueOf(x.get("title"))).toList();
            assertTrue(titles.contains("Saved credential expires tomorrow: notices / box"), titles.toString());
            assertTrue(titles.contains("Run waiting for a runner: Pay"), titles.toString());
            assertTrue(titles.contains("Schedule did not start: Morning pay"), titles.toString());
            // carl manages no vault folders: not told about the credential; he sees the agent: told about the run
            List<String> carls = list(carl, Map.of("limit", "50")).stream().map(x -> String.valueOf(x.get("title"))).toList();
            assertFalse(carls.contains("Saved credential expires tomorrow: notices / box"));
            assertTrue(carls.contains("Run waiting for a runner: Pay"));

            // a check switched off says nothing
            cr.platform.updateSettings(admin, Map.of("notification_waiting_run_minutes", 0), null);
            db.update("INSERT INTO runs (id, bot_path, version, device_id, status, inputs, requested_by, source, created, cancel_requested, pause_requested) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    "run_wait2", "Finance/Pay.flow.json", 1, device, "queued", "{}", "admin", "manual", Instant.now().minusSeconds(3600), false, false);
            assertEquals(0, n.checks.run());
            db.update("DELETE FROM runs WHERE id IN ('run_wait1', 'run_wait2')");
            db.update("DELETE FROM schedules WHERE id = 'sch_late1'");
        } finally {
            n.mailings.inline = false;
            cr.platform.updateSettings(admin, Map.of("notification_mail_account", ""), null);
        }
    }

    /**
     * N4: an alert rule's named people and roles are told in the bell (only about agents they may see: monitor review AL1); a
     * Notify me notice only its owner; alerts already in Task inboxes move to the bell once, other notification tasks stay.
     */
    @Test @Order(9) @SuppressWarnings("unchecked")
    void namedPeopleAndNoticesReachTheBellAndInboxAlertsMoveOnce() {
        cr.platform.updateSettings(admin, Map.of("notifications_on", 1), null);
        // a rule naming vera (a viewer: no Monitor, may not open Secret) about a Secret agent
        cr.events.emit("alert.raised", Map.of("alert_id", "al_n4a", "rule", "Payroll late", "severity", "warning", "subject", "Payroll",
                "bot_path", "Secret/Payroll.flow.json", "to", List.of("user:vera", "nonsense")));
        // carl's own Notify me notice
        cr.events.emit("alert.raised", Map.of("alert_id", "al_n4b", "rule", "Pay fails", "severity", "warning", "subject", "Pay",
                "bot_path", "Finance/Pay.flow.json", "to", List.of("user:carl"), "personal", true, "link", "#/activity?run=run_x"));
        n.drain();
        List<String> veras = list(vera, Map.of("limit", "50")).stream().map(x -> String.valueOf(x.get("title"))).toList();
        // monitor review AL1: being named does not show vera an alert about an agent vera may not see
        assertFalse(veras.contains("Alert: Payroll late (Payroll)"), veras.toString());
        assertFalse(veras.contains("Notice: Pay fails (Pay)"));
        Map<String, Object> notice = list(carl, Map.of("limit", "50")).stream().filter(x -> "Notice: Pay fails (Pay)".equals(x.get("title"))).findFirst().orElseThrow();
        assertEquals("notice.mine", notice.get("event"));
        assertEquals("#/activity?run=run_x", notice.get("link"));
        // others who may see Pay are not told about carl's own notice
        assertFalse(list(admin, Map.of("limit", "50")).stream().anyMatch(x -> "Notice: Pay fails (Pay)".equals(x.get("title"))));

        // end-to-end test: a rule's test tells only the people it names
        cr.events.emit("alert.raised", Map.of("alert_id", "al_t1", "rule", "Try", "severity", "warning", "subject", "Test", "to", List.of("user:carl"), "test", true));
        n.drain();
        assertTrue(list(carl, Map.of("limit", "50")).stream().anyMatch(x -> "Alert: Try (Test)".equals(x.get("title"))));
        assertFalse(list(admin, Map.of("limit", "50")).stream().anyMatch(x -> "Alert: Try (Test)".equals(x.get("title"))));
        // ... and a notice follows its agent, so the new folder's access counts
        cr.folders.renameHooks.agentMoved("Finance", "Accounts");
        assertEquals("Accounts/Pay.flow.json", db.one("SELECT bot_path FROM notifications WHERE alert_id = 'al_n4b'").get("bot_path"));
        cr.folders.renameHooks.agentMoved("Accounts/Pay.flow.json", "Finance/Pay.flow.json");
        assertEquals("Finance/Pay.flow.json", db.one("SELECT bot_path FROM notifications WHERE alert_id = 'al_n4b'").get("bot_path"));

        // the move: an alert task for role:viewer moves; a workflow's notification task stays
        db.update("INSERT INTO human_tasks (id, workflow_run_id, stage, kind, title, description, data, assignee, status, created) VALUES (?,?,?,?,?,?,?,?,?,?)",
                "task_n4a", null, null, "notification", "Critical alert: Disk full", "The disk is full", JsonLite.write(Map.of("alert_id", "al_old", "link", "#/devices")),
                "role:viewer", "open", Instant.now().minusSeconds(600));
        db.update("INSERT INTO human_tasks (id, workflow_run_id, stage, kind, title, description, data, assignee, status, created) VALUES (?,?,?,?,?,?,?,?,?,?)",
                "task_n4b", "wf_1", "s1", "notification", "Step done", "A workflow step", "{}", "user:vera", "open", Instant.now());
        assertEquals(1, n.moveInboxAlerts());
        assertEquals(0, n.moveInboxAlerts(), "once");
        Map<String, Object> moved = list(vera, Map.of("limit", "50")).stream().filter(x -> "Alert: Disk full".equals(x.get("title"))).findFirst().orElseThrow();
        assertEquals("critical", moved.get("severity"));
        assertEquals("#/devices", moved.get("link"));
        assertEquals("completed", db.one("SELECT status FROM human_tasks WHERE id = 'task_n4a'").get("status"));
        assertEquals("moved_to_bell", db.one("SELECT outcome FROM human_tasks WHERE id = 'task_n4a'").get("outcome"));
        assertEquals("open", db.one("SELECT status FROM human_tasks WHERE id = 'task_n4b'").get("status"));
        // a person can turn their notices off in the app like any event
        assertTrue(n.preferences.mine(carl).get("events").toString().contains("notice.mine"));
    }

    private Object withMailOf(ControlRoom.User u) {
        return Map.of("mail", n.mailings.mine(u));
    }
}
