package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.function.Executable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Run review, batch 1 (21 Dec 2026): security and lost work in the Run section. Folder permissions reach runs,
 * schedules and triggers after they are made (X1); running as someone else needs their grant, checked at every
 * start (X2, S1, S17); a task is completed once and the inbox limit applies to the person's own tasks (Q14, Q15);
 * trigger events whose run could not start are kept and tried again, and one trigger is checked once at a time
 * (S15, S16); a queue whose agent cannot start keeps its items (Q3); exports keep formulas as text (X3); a calendar
 * in use is not deleted (S3).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RunReviewSecurityTest {
    Db db; ControlRoom cr; ControlRoom.User admin, jane, bob, carl, vic; String device;

    static String code(Executable e) { return assertThrows(OoaException.class, e).code(); }

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-run-review");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        jane = RepositoryLifecycleTest.person(cr, admin, "jane", "bot_creator");
        bob = RepositoryLifecycleTest.person(cr, admin, "bob", "bot_creator");
        carl = RepositoryLifecycleTest.person(cr, admin, "carl", "bot_creator");
        vic = RepositoryLifecycleTest.person(cr, admin, "vic", "viewer");
        for (String p : List.of("Fin/Pay.flow.json", "Fin/Shared/Rates.flow.json", "Ops/Backup.flow.json", "A_B/Under.flow.json", "AxB/Lookalike.flow.json"))
            cr.checkin(admin, p, KernelTestKit.flow(p.replaceAll("\\W", "")), "v1", true, null);
        device = (String) cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "PC-1", "pc-1", "Windows 11", "0.2.0", null).get("device_id");
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    String schedule(ControlRoom.User by, String name, String bot, String runAs) {
        Map<String, Object> s = new HashMap<>(Map.of("name", name, "bot_path", bot, "device_id", device, "kind", "daily", "at_time", "03:00", "time_zone", "UTC"));
        if (runAs != null) s.put("run_as", runAs);
        return (String) cr.createSchedule(by, s, null).get("id");
    }

    String trigger(String name, String bot) {
        return (String) cr.createTrigger(admin, Map.of("name", name, "kind", "webhook", "bot_path", bot, "device_id", device), null).get("id");
    }

    String run(String bot) {
        String id = ControlRoom.id("run");
        db.update("INSERT INTO runs (id, bot_path, version, device_id, status, requested_by, source, created, pause_requested, cancel_requested) VALUES (?,?,?,?,?,?,?,?,?,?)",
                id, bot, 1, device, "success", "admin", "manual", Instant.now(), false, false);
        return id;
    }

    static List<String> ids(List<Map<String, Object>> rows) { return rows.stream().map(r -> String.valueOf(r.get("id"))).toList(); }

    @SuppressWarnings("unchecked")
    @Test void folderPermissionsReachRunsSchedulesAndTriggers() {
        String finSched = schedule(admin, "Fin pay", "Fin/Pay.flow.json", null), opsSched = schedule(admin, "Ops backup", "Ops/Backup.flow.json", null);
        String sharedSched = schedule(admin, "Shared rates", "Fin/Shared/Rates.flow.json", null);
        String finTrig = trigger("Fin hook", "Fin/Pay.flow.json"), opsTrig = trigger("Ops hook", "Ops/Backup.flow.json");
        String finRun = run("Fin/Pay.flow.json"), opsRun = run("Ops/Backup.flow.json"), sharedRun = run("Fin/Shared/Rates.flow.json");
        String underRun = run("A_B/Under.flow.json"), lookalikeRun = run("AxB/Lookalike.flow.json");
        // before any folder has permissions, everyone with the role sees everything
        assertTrue(ids(cr.schedules(jane)).containsAll(List.of(finSched, opsSched)));
        cr.folders.setPermissions(admin, "Fin", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
        cr.folders.setPermissions(admin, "Fin/Shared", List.of(Map.of("principal", "role:bot_creator", "access", "run")), null);
        cr.folders.setPermissions(admin, "A_B", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
        try {
            // lists: Fin is hidden from jane, its sub-folder with its own permissions is not, and A_B's _ is not a wildcard
            List<String> scheds = ids(cr.schedules(jane));
            assertTrue(scheds.contains(opsSched) && scheds.contains(sharedSched), scheds.toString());
            assertFalse(scheds.contains(finSched), "a schedule of a folder jane may not see");
            List<String> trigs = ids(cr.triggers(jane));
            assertTrue(trigs.contains(opsTrig) && !trigs.contains(finTrig), trigs.toString());
            List<String> runs = ids((List<Map<String, Object>>) cr.runsPage(jane, new HashMap<>(Map.of("limit", "500"))).get("runs"));
            assertTrue(runs.containsAll(List.of(opsRun, sharedRun, lookalikeRun)), runs.toString());
            assertFalse(runs.contains(finRun) || runs.contains(underRun), runs.toString());
            List<String> legacy = ids(cr.runs(jane, "", 500));
            assertFalse(legacy.contains(finRun), "the older list too");
            assertEquals(((Number) cr.runsPage(jane, new HashMap<>()).get("total")).intValue(), ((List<?>) cr.runsPage(jane, new HashMap<>(Map.of("limit", "500"))).get("runs")).size(),
                    "the count is of what jane may see");
            assertTrue(ids(cr.runs(admin, "", 500)).contains(finRun), "the owner of the folder sees it");
            // one run, schedule or trigger of a hidden folder is not found; every action on it is refused
            assertEquals("CR.NOT_FOUND", code(() -> cr.run(jane, finRun, 0)));
            assertThrows(OoaException.class, () -> cr.control(jane, finRun, "stop", null));
            for (Executable e : List.<Executable>of(() -> cr.schedule(jane, finSched), () -> cr.scheduleHistory(jane, finSched, 10), () -> cr.scheduleUpcoming(jane, finSched, 3),
                    () -> cr.updateSchedule(jane, finSched, Map.of("name", "Mine"), null), () -> cr.setScheduleEnabled(jane, finSched, false, null),
                    () -> cr.deleteSchedule(jane, finSched, null), () -> cr.runScheduleNow(jane, finSched, null),
                    () -> cr.updateTrigger(jane, finTrig, Map.of("name", "Mine"), null), () -> cr.setTriggerEnabled(jane, finTrig, false, null),
                    () -> cr.deleteTrigger(jane, finTrig, null), () -> cr.triggerHistory(jane, finTrig, Map.of()), () -> cr.checkTriggerNow(jane, finTrig),
                    () -> cr.triggerPending(jane, finTrig), () -> cr.trigger(jane, finTrig)))
                assertEquals("CR.NOT_FOUND", code(e));
            // jane may see the shared folder's schedule; with Run there she may change it
            cr.updateSchedule(jane, sharedSched, Map.of("name", "Shared rates (jane)"), null);
            // a bulk change reports each schedule: the hidden one is not changed
            Map<String, Object> bulk = cr.bulkSchedules(jane, Map.of("ids", List.of(finSched, opsSched), "action", "disable"), null);
            assertEquals(1, bulk.get("changed"));
            List<Map<String, Object>> results = (List<Map<String, Object>>) bulk.get("results");
            assertEquals(false, results.get(0).get("ok"));
            assertEquals(true, results.get(1).get("ok"));
            assertEquals(Boolean.TRUE, db.one("SELECT enabled FROM schedules WHERE id = ?", finSched).get("enabled"));
            // the home page's failures and busiest agents leave out what jane may not see
            db.update("UPDATE runs SET status = 'failed', finished = ? WHERE id = ?", Instant.now(), finRun);
            Map<String, Object> home = cr.dashboard(jane, "UTC");
            assertFalse(String.valueOf(home.get("recent_failures")).contains(finRun));
            assertFalse(String.valueOf(home.get("top_bots")).contains("Fin/Pay"));
        } finally {
            cr.folders.setPermissions(admin, "Fin", List.of(), null);
            cr.folders.setPermissions(admin, "Fin/Shared", List.of(), null);
            cr.folders.setPermissions(admin, "A_B", List.of(), null);
        }
    }

    @Test void runningAsSomeoneElseNeedsTheirGrant() {
        // jane may not name bob as the run-as person until bob (or an administrator) lets her
        assertEquals("CR.FORBIDDEN", code(() -> schedule(jane, "As bob", "Ops/Backup.flow.json", "bob")));
        assertEquals("CR.FORBIDDEN", code(() -> cr.runAsGrants.list(jane, "bob")), "only bob and administrators see bob's grants");
        cr.runAsGrants.grant(bob, "bob", "user:jane", null);
        assertEquals("CR.BAD_INPUT", code(() -> cr.runAsGrants.grant(bob, "bob", "user:bob", null)));
        assertEquals("CR.NOT_FOUND", code(() -> cr.runAsGrants.grant(bob, "bob", "user:nobody", null)));
        String sid = schedule(jane, "As bob", "Ops/Backup.flow.json", "bob");
        assertEquals(1, cr.runAsGrants.list(bob, "bob").size());
        assertEquals(Boolean.TRUE, cr.runAsGrants.usedBy(admin, "bob").get(0).get("allowed"));
        // handed to carl, who may not run as bob: refused, and nothing changed
        assertEquals("CR.FORBIDDEN", code(() -> cr.updateSchedule(jane, sid, Map.of("owner", "carl", "name", "Renamed"), null)));
        assertEquals("As bob", db.one("SELECT name FROM schedules WHERE id = ?", sid).get("name"));
        // handed to someone who may not start runs at all: refused
        assertEquals("CR.FORBIDDEN", code(() -> cr.updateSchedule(admin, sid, Map.of("owner", "vic"), null)));
        assertEquals(false, ((List<?>) cr.bulkSchedules(admin, Map.of("ids", List.of(sid), "action", "owner", "owner", "vic"), null).get("results")).stream()
                .map(r -> ((Map<?, ?>) r).get("ok")).findFirst().orElseThrow());
        assertEquals("jane", db.one("SELECT created_by FROM schedules WHERE id = ?", sid).get("created_by"));
        // bob takes his grant back: at its next time the schedule does not start a run, and says why
        cr.runAsGrants.revoke(bob, "bob", "user:jane", null);
        assertEquals(Boolean.FALSE, cr.runAsGrants.usedBy(bob, "bob").get(0).get("allowed"));
        db.update("UPDATE schedules SET next_run = ? WHERE id = ?", Instant.now().minusSeconds(5), sid);
        long before = cr.count("SELECT COUNT(*) AS n FROM runs WHERE source = ?", "schedule:" + sid);
        cr.tickSchedules();
        assertEquals(before, cr.count("SELECT COUNT(*) AS n FROM runs WHERE source = ?", "schedule:" + sid));
        assertTrue(String.valueOf(db.one("SELECT details FROM audit WHERE action = 'schedule.fire' AND object_id = ? ORDER BY seq DESC LIMIT 1", sid).get("details")).contains("may not run agents as bob"));
        // Run now by jane is checked the same way; an administrator may run as anyone
        assertEquals("CR.FORBIDDEN", code(() -> cr.runScheduleNow(jane, sid, null)));
        assertNotNull(cr.runScheduleNow(admin, sid, null).get("run_id"));
        // a trigger's run-as is checked when it is set
        String tid = trigger("Hook as bob", "Ops/Backup.flow.json");
        assertEquals("CR.FORBIDDEN", code(() -> cr.updateTrigger(jane, tid, Map.of("run_as", "bob"), null)));
        cr.updateTrigger(admin, tid, Map.of("run_as", "bob"), null);
        assertEquals("CR.FORBIDDEN", code(() -> cr.updateTrigger(admin, tid, Map.of("owner", "carl"), null)), "carl may not run as bob");
        assertEquals("admin", db.one("SELECT created_by FROM triggers WHERE id = ?", tid).get("created_by"));
        // a grant to a team works for its members
        cr.runAsGrants.grant(admin, "bob", "role:bot_creator", null);
        cr.updateTrigger(admin, tid, Map.of("owner", "carl"), null);
        assertEquals("carl", db.one("SELECT created_by FROM triggers WHERE id = ?", tid).get("created_by"));
        cr.runAsGrants.revoke(admin, "bob", "role:bot_creator", null);
    }

    @Test void theUpgradeKeepsTodaysRunAsOwners() throws Exception {
        try (Db old = SchemaUpgradeTest.fresh()) {
            SchemaUpgradeTest.upTo(old, 57);
            old.update("INSERT INTO schedules (id, name, bot_path, device_id, kind, time_zone, enabled, created_by, run_as) VALUES ('s1','S','A/B.flow.json','d','daily','UTC',TRUE,'jane','bob')");
            old.update("INSERT INTO schedules (id, name, bot_path, device_id, kind, time_zone, enabled, created_by, run_as) VALUES ('s2','S2','A/B.flow.json','d','daily','UTC',TRUE,'jane','bob')");
            old.update("INSERT INTO triggers (id, name, bot_path, device_id, kind, enabled, created_by, run_as) VALUES ('t1','T','A/B.flow.json','d','webhook',TRUE,'jane','bob')");
            old.update("INSERT INTO triggers (id, name, bot_path, device_id, kind, enabled, created_by, run_as) VALUES ('t2','T2','A/B.flow.json','d','webhook',TRUE,'carl','carl')");
            old.migrate();
            assertEquals(Db.LATEST, old.schemaVersion());
            List<Map<String, Object>> g = old.query("SELECT run_as, principal FROM run_as_grants ORDER BY principal");
            assertEquals(1, g.size(), g.toString());
            assertEquals("user:jane", g.get(0).get("principal"));
        }
    }

    @Test void theInboxLimitAppliesToThePersonsOwnTasksAndATaskIsCompletedOnce() {
        Instant t0 = Instant.now().minus(1, ChronoUnit.DAYS);
        for (int i = 0; i < 520; i++)
            db.update("INSERT INTO human_tasks (id, kind, title, assignee, status, created) VALUES (?,?,?,?,?,?)", "ht_other" + i, "notification", "Other " + i, "user:carl", "open", t0.plusSeconds(i));
        db.update("INSERT INTO human_tasks (id, kind, title, assignee, status, created) VALUES (?,?,?,?,?,?)", "ht_jane", "notification", "For jane", "user:carl, role:bot_creator", "open", Instant.now());
        db.update("INSERT INTO human_tasks (id, kind, title, assignee, status, created) VALUES (?,?,?,?,?,?)", "ht_perm", "notification", "By permission", "perm:queues.manage", "open", Instant.now());
        db.update("INSERT INTO human_tasks (id, kind, title, assignee, status, created) VALUES (?,?,?,?,?,?)", "ht_vic", "notification", "Viewers", "role:viewer", "open", Instant.now());
        List<String> mine = ids(cr.tasks.tasks(jane, "open", false));
        assertTrue(mine.contains("ht_jane") && mine.contains("ht_perm"), "520 older tasks of others no longer push hers out: " + mine.size());
        assertFalse(mine.contains("ht_vic"));
        assertFalse(mine.stream().anyMatch(i -> i.startsWith("ht_other")));
        assertTrue(cr.tasks.openTaskCount(jane) >= 2);
        assertEquals(2, cr.tasks.tasks(carl, "open", false, 2, 0).size(), "a page at a time");
        assertEquals(500, cr.tasks.tasks(admin, "open", true).size(), "an administrator's all is still limited");
        // completed once: the second (another tab) is told
        cr.tasks.complete(jane, "ht_jane", null, Map.of(), null, null);
        assertEquals("CR.CONFLICT", code(() -> cr.tasks.complete(carl, "ht_jane", null, Map.of(), null, null)));
        assertEquals("jane", db.one("SELECT completed_by FROM human_tasks WHERE id = 'ht_jane'").get("completed_by"));
        // claimed by bob in between: jane's completion does not overwrite it
        db.update("INSERT INTO human_tasks (id, kind, title, assignee, status, created) VALUES (?,?,?,?,?,?)", "ht_race", "notification", "Race", "role:bot_creator", "open", Instant.now());
        cr.tasks.claim(bob, "ht_race", false, null);
        assertEquals("CR.FORBIDDEN", code(() -> cr.tasks.complete(jane, "ht_race", null, Map.of(), null, null)));
        assertEquals(List.of("ht_jane"), ids(cr.tasks.tasks(jane, "completed", false)));
    }

    @SuppressWarnings("unchecked")
    @Test void triggerEventsWhoseRunCouldNotStartAreKeptAndTriedAgain() {
        String tid = trigger("Keeps events", "Ops/Backup.flow.json");
        Map<String, Object> t = db.one("SELECT * FROM triggers WHERE id = ?", tid);
        Map<String, Object> event = Map.of("trigger_event", Map.of("subject", "Invoice 42"));
        // kept encrypted; it starts at its next try
        assertTrue(cr.triggerPollers.keep(t, event, "trigger:" + tid, "the runner was busy"));
        Map<String, Object> row = db.one("SELECT * FROM trigger_pending WHERE trigger_id = ?", tid);
        assertFalse(String.valueOf(row.get("event")).contains("Invoice 42"), "the event is not kept in clear");
        assertEquals(0, cr.triggerPollers.retryDue(), "not due yet");
        db.update("UPDATE trigger_pending SET next_try = ? WHERE id = ?", Instant.now().minusSeconds(1), row.get("id"));
        assertEquals(1, cr.triggerPollers.retryDue());
        assertNull(db.one("SELECT id FROM trigger_pending WHERE id = ?", row.get("id")), "gone once its run started");
        assertEquals(1L, cr.count("SELECT COUNT(*) AS n FROM runs WHERE source = ?", "trigger:" + tid));
        // an owner who may not start runs: tried 1 + 4 times, then set aside
        db.update("UPDATE triggers SET created_by = 'vic' WHERE id = ?", tid);
        t = db.one("SELECT * FROM triggers WHERE id = ?", tid);
        cr.triggerPollers.keep(t, event, "trigger:" + tid, "first try failed");
        String pid = (String) db.one("SELECT id FROM trigger_pending WHERE trigger_id = ?", tid).get("id");
        for (int i = 0; i < 4; i++) {
            db.update("UPDATE trigger_pending SET next_try = ? WHERE id = ?", Instant.now().minusSeconds(1), pid);
            assertEquals(0, cr.triggerPollers.retryDue());
        }
        Map<String, Object> dead = db.one("SELECT * FROM trigger_pending WHERE id = ?", pid);
        assertEquals("dead", dead.get("status"));
        assertEquals(5, ((Number) dead.get("attempts")).intValue());
        assertNull(dead.get("next_try"));
        Map<String, Object> listed = cr.triggers(admin).stream().filter(x -> tid.equals(x.get("id"))).findFirst().orElseThrow();
        assertEquals(1L, ((Number) listed.get("set_aside")).longValue());
        List<Map<String, Object>> pending = cr.triggerPending(admin, tid);
        assertEquals(1, pending.size());
        assertFalse(pending.get(0).containsKey("event"), "people see when and why, not the event");
        // fixed, it is tried again by hand and starts; discard removes another
        db.update("UPDATE triggers SET created_by = 'admin' WHERE id = ?", tid);
        assertEquals(true, cr.actOnTriggerPending(admin, tid, pid, "retry", null).get("started"));
        cr.triggerPollers.keep(t, event, "trigger:" + tid, "x");
        String other = (String) db.one("SELECT id FROM trigger_pending WHERE trigger_id = ?", tid).get("id");
        assertEquals("CR.BAD_INPUT", code(() -> cr.actOnTriggerPending(admin, tid, other, "explode", null)));
        cr.actOnTriggerPending(admin, tid, other, "discard", null);
        assertTrue(cr.triggerPending(admin, tid).isEmpty());
        // deleting the trigger takes its kept events with it
        cr.triggerPollers.keep(t, event, "trigger:" + tid, "x");
        cr.deleteTrigger(admin, tid, null);
        assertEquals(0L, cr.count("SELECT COUNT(*) AS n FROM trigger_pending WHERE trigger_id = ?", tid));
    }

    @Test void oneTriggerIsCheckedOnceAtATime() {
        db.update("INSERT INTO triggers (id, name, bot_path, device_id, kind, enabled, created_by, config) VALUES (?,?,?,?,?,?,?,?)",
                "trg_poll", "Watch", "Ops/Backup.flow.json", device, "http_poll", true, "admin", JsonLite.write(Map.of("url", "http://127.0.0.1:1/none")));
        db.update("UPDATE triggers SET polling_until = ? WHERE id = 'trg_poll'", Instant.now().plusSeconds(60));
        Map<String, Object> busy = cr.checkTriggerNow(admin, "trg_poll");
        assertEquals(true, busy.get("busy"));
        assertEquals(0, busy.get("fired"));
        // a claim left by a server that stopped runs out
        db.update("UPDATE triggers SET polling_until = ? WHERE id = 'trg_poll'", Instant.now().minusSeconds(1));
        Map<String, Object> checked = cr.checkTriggerNow(admin, "trg_poll");
        assertNull(checked.get("busy"));
        assertNull(db.one("SELECT polling_until FROM triggers WHERE id = 'trg_poll'").get("polling_until"), "released after the check");
    }

    @Test void aQueueWhoseAgentCannotStartKeepsItsItems() {
        String spare = (String) cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "PC-Q", "pc-q", "Windows 11", "0.2.0", null).get("device_id");
        String pool = (String) cr.platform.savePool(admin, null, "queue pool", "", List.of(spare), null).get("id");
        String q = (String) cr.platform.saveQueue(admin, null, Map.of("name", "Claims", "bot_path", "Ops/Backup.flow.json", "pool_id", pool), null).get("id");
        cr.platform.addItems(admin, q, List.of(Map.of("reference", "c1", "data", Map.of("n", 1)), Map.of("reference", "c2", "data", Map.of("n", 2))), null);
        cr.platform.setProcessing(admin, q, true, null);
        db.update("UPDATE queues SET run_as = 'vic' WHERE id = ?", q);   // vic may not start runs
        assertEquals(0, cr.platform.dispatch());
        for (Map<String, Object> i : db.query("SELECT status, attempts, device_id FROM queue_items WHERE queue_id = ?", q)) {
            assertEquals("new", i.get("status"), "the item did not fail: its run never started");
            assertEquals(0, ((Number) i.get("attempts")).intValue(), "and it kept its tries");
            assertNull(i.get("device_id"));
        }
        Map<String, Object> held = db.one("SELECT dispatch_error, dispatch_held_until FROM queues WHERE id = ?", q);
        assertNotNull(held.get("dispatch_error"));
        assertTrue(Instant.parse(String.valueOf(held.get("dispatch_held_until"))).isAfter(Instant.now()));
        db.update("UPDATE queues SET run_as = 'admin' WHERE id = ?", q);
        assertEquals(0, cr.platform.dispatch(), "it waits out the hold");
        db.update("UPDATE queues SET dispatch_held_until = ? WHERE id = ?", Instant.now().minusSeconds(1), q);
        assertEquals(1, cr.platform.dispatch(), "then takes the next item (one runner in the pool)");
        assertNull(db.one("SELECT dispatch_error FROM queues WHERE id = ?", q).get("dispatch_error"), "and the hold is cleared");
    }

    @Test void exportsKeepFormulasAsText() {
        assertEquals("\"'=HYPERLINK(\"\"x\"\")\",'+1+2,'@SUM(A1),'\tx,-5,3.5,\"a,b\",plain\r\n",
                Platform.Csv.row(List.of("=HYPERLINK(\"x\")", "+1+2", "@SUM(A1)", "\tx", "-5", "3.5", "a,b", "plain")));
        assertEquals("'-cmd", Licensing.csv("-cmd"));
        assertEquals("-5", Licensing.csv("-5"));
    }

    @Test void aCalendarInUseIsNotDeleted() {
        cr.platform.saveCalendar(admin, "Company holidays", List.of("2027-01-01"), null);
        cr.platform.saveCalendar(admin, "Unused", List.of("2027-01-01"), null);
        String sid = schedule(admin, "Uses calendar", "Ops/Backup.flow.json", null);
        cr.updateSchedule(admin, sid, Map.of("holiday_calendar", "Company holidays"), null);
        Map<String, Object> cal = cr.platform.calendars(admin).stream().filter(c -> "Company holidays".equals(c.get("name"))).findFirst().orElseThrow();
        assertEquals(1L, ((Number) cal.get("used_by")).longValue());
        OoaException e = assertThrows(OoaException.class, () -> cr.platform.deleteCalendar(admin, "Company holidays", null));
        assertEquals("CR.CONFLICT", e.code());
        assertTrue(e.getMessage().contains("Uses calendar"), e.getMessage());
        cr.platform.deleteCalendar(admin, "Unused", null);
        cr.updateSchedule(admin, sid, Map.of("holiday_calendar", ""), null);
        cr.platform.deleteCalendar(admin, "Company holidays", null);
    }
}
