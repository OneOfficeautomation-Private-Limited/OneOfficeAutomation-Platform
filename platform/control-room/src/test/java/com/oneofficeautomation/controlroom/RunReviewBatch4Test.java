package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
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
 * Run review, batch 4 (21 Dec 2026): usability items. Queues: deleting as a right of its own (Q11), cheaper lists and
 * literal search (Q12), exception and defer reasons (Q13). Inbox: acting for someone else (Q22), the data a task shows
 * (Q23), taking a shared task on open and who has it open (Q24). Locks: a reason on release (R30) and their own view
 * permission (R31). Schedules: overlap rules and the missed-time grace (S12), changing what runs in place, bulk changes
 * and paged history (S13), the timeline (S14). Triggers: settings changed in place (S23) and bulk actions (S24).
 * Runners: the list on the server (R22) and enabling or disabling several in one call (R23).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RunReviewBatch4Test {
    Db db; ControlRoom cr; ControlRoom.User admin; String device, other, pool;

    static String code(Executable e) { return assertThrows(OoaException.class, e).code(); }

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-run-review-4");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        cr.checkin(admin, "Ops/Work.flow.json", KernelTestKit.flow("Work"), "v1", true, null);
        cr.checkin(admin, "Ops/Pay.flow.json", KernelTestKit.flow("Pay"), "v1", true, null);
        device = (String) cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "Alpha", "alpha", "Windows 11", "0.2.0", null).get("device_id");
        other = (String) cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "Bravo", "bravo", "Windows Server 2022", "0.2.0", null).get("device_id");
        pool = (String) cr.platform.savePool(admin, null, "batch4 pool", "", List.of(other), null).get("id");
    }

    String schedule(Map<String, Object> extra) {
        Map<String, Object> s = new HashMap<>(Map.of("name", "S " + UUID.randomUUID(), "bot_path", "Ops/Work.flow.json", "device_id", device, "kind", "every", "every_minutes", 10, "time_zone", "UTC"));
        s.putAll(extra);
        return (String) cr.createSchedule(admin, s, null).get("id");
    }

    long runsOf(String sid, String status) { return cr.count("SELECT COUNT(*) AS n FROM runs WHERE source = ? AND status = ?", "schedule:" + sid, status); }

    void due(String sid) { db.update("UPDATE schedules SET next_run = ? WHERE id = ?", ControlRoom.now().minusSeconds(30).truncatedTo(ChronoUnit.SECONDS), sid); }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    String queue(Map<String, Object> extra) {
        Map<String, Object> q = new HashMap<>(Map.of("name", "Q " + UUID.randomUUID(), "bot_path", "Ops/Work.flow.json", "max_attempts", 2));
        q.putAll(extra);
        return (String) cr.platform.saveQueue(admin, null, q, null).get("id");
    }

    @SuppressWarnings("unchecked")
    List<String> add(String qid, List<Map<String, Object>> items) { return (List<String>) cr.platform.addItems(admin, qid, new ArrayList<>(items), null).get("ids"); }

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> items(String qid, Map<String, String> f) { return (List<Map<String, Object>>) cr.platform.items(admin, qid, new HashMap<>(f), 100, 0).get("items"); }

    @Test void deletingItemsIsARightOfItsOwnAndThePageIsToldWhatThePersonMayDo() {
        ControlRoom.User pat = RepositoryLifecycleTest.person(cr, admin, "pat", "bot_creator"), rita = RepositoryLifecycleTest.person(cr, admin, "rita", "bot_creator");
        String qid = queue(Map.of());
        cr.platform.setQueueMembers(admin, qid, List.of(Map.of("principal", "user:admin", "role", "owner"), Map.of("principal", "user:pat", "role", "participant"),
                Map.of("principal", "user:rita", "role", "remover")), null);
        List<String> ids = add(qid, List.of(Map.of("_reference", "D1"), Map.of("_reference", "D2")));
        assertEquals("CR.FORBIDDEN", code(() -> cr.platform.deleteItems(pat, qid, List.of(ids.get(0)), null)), "a participant adds but no longer deletes");
        assertEquals(1, cr.platform.deleteItems(rita, qid, List.of(ids.get(0)), null), "a remover deletes");
        assertEquals("CR.FORBIDDEN", code(() -> cr.platform.queueTools.deleteMatching(pat, "pat", qid, new HashMap<>(Map.of("status", "new", "force", true)), null)));
        @SuppressWarnings("unchecked") List<String> patRights = (List<String>) cr.platform.queue(pat, qid).get("rights");
        assertEquals(List.of("view", "add"), patRights);
        @SuppressWarnings("unchecked") List<String> ownerRights = (List<String>) cr.platform.queue(admin, qid).get("rights");
        assertTrue(ownerRights.containsAll(List.of("view", "add", "process", "delete", "manage")));
    }

    @Test void theQueueListReadsEveryQueueAtOnceAndSearchTakesPercentAndUnderscoreAsWritten() {
        String qid = queue(Map.of());
        add(qid, List.of(Map.of("_reference", "INV_100"), Map.of("_reference", "INVX100"), Map.of("_reference", "50% off")));
        assertEquals(List.of("INV_100"), items(qid, Map.of("q", "inv_1")).stream().map(i -> i.get("reference")).toList(), "_ is not any character");
        assertEquals(List.of("50% off"), items(qid, Map.of("q", "50%")).stream().map(i -> i.get("reference")).toList());
        Map<String, Object> listed = cr.platform.queues(admin).stream().filter(q -> q.get("id").equals(qid)).findFirst().orElseThrow();
        assertEquals(3L, ((Number) ((Map<?, ?>) listed.get("counts")).get("new")).longValue());
        // a queue with members another person is not in is left out of their list
        String closed = queue(Map.of());
        cr.platform.setQueueMembers(admin, closed, List.of(Map.of("principal", "user:admin", "role", "owner")), null);
        ControlRoom.User vic = RepositoryLifecycleTest.person(cr, admin, "vic", "bot_creator");
        assertTrue(cr.platform.queues(vic).stream().noneMatch(q -> q.get("id").equals(closed)));
        assertTrue(cr.platform.queues(vic).stream().anyMatch(q -> q.get("id").equals(qid)));
    }

    @Test void queuesHaveExceptionAndDeferReasonsThatItemsKeepAndFiltersUse() {
        String qid = queue(Map.of("exception_reasons", List.of("Missing document", "Amount over limit"), "defer_reasons", "Waiting for the customer\nSystem closed"));
        Map<String, Object> q = cr.platform.queue(admin, qid);
        assertEquals(List.of("Missing document", "Amount over limit"), q.get("exception_reasons"));
        assertEquals(List.of("Waiting for the customer", "System closed"), q.get("defer_reasons"));
        List<String> ids = add(qid, List.of(Map.of("_reference", "R1"), Map.of("_reference", "R2")));
        cr.platform.updateItems(admin, qid, List.of(ids.get(0)), "defer", null, null, true, "Waiting for the customer");
        assertEquals("Waiting for the customer", db.one("SELECT reason FROM queue_items WHERE id = ?", ids.get(0)).get("reason"));
        assertEquals(List.of("R1"), items(qid, Map.of("reason", "Waiting for the customer")).stream().map(i -> i.get("reference")).toList());
        assertTrue(String.valueOf(cr.platform.itemHistory(admin, qid, ids.get(0)).get(0).get("detail")).contains("Waiting for the customer"));
        // retried, it starts afresh
        cr.platform.updateItems(admin, qid, List.of(ids.get(0)), "retry", null);
        assertNull(db.one("SELECT reason FROM queue_items WHERE id = ?", ids.get(0)).get("reason"));
        // every matching item, with a reason
        cr.platform.updateMatching(admin, qid, Map.of("q", "R"), "defer", null, "System closed", null);
        assertEquals(2, items(qid, Map.of("reason", "System closed")).size());
        assertEquals("CR.BAD_INPUT", code(() -> cr.platform.saveQueue(admin, qid, Map.of("name", "x", "exception_reasons", List.of("y".repeat(101))), null)));
    }

    String task(String assignee, String data, String form) {
        String id = "t-" + UUID.randomUUID();
        db.update("INSERT INTO human_tasks (id, kind, title, assignee, status, created, data, form) VALUES (?,?,?,?,?,?,?,?)", id, "approval", "Pay " + id, assignee, "open", ControlRoom.now(), data, form);
        return id;
    }

    Map<String, Object> listed(ControlRoom.User u, String id, boolean all) {
        return cr.tasks.tasks(u, "open", all, 500, 0, null, null).stream().filter(t -> t.get("id").equals(id)).findFirst().orElseThrow();
    }

    @Test void actingOnSomeoneElsesTaskNeedsItsOwnPermissionAndAReasonAndSaysOnWhoseBehalf() {
        ControlRoom.User ann = RepositoryLifecycleTest.person(cr, admin, "anna", "bot_creator"), ben = RepositoryLifecycleTest.person(cr, admin, "benn", "bot_creator");
        String t = task("user:anna", "{}", null);
        assertEquals("CR.FORBIDDEN", code(() -> cr.tasks.complete(ben, t, "approved", Map.of(), "x", null)), "not her task, no permission");
        // the administrator acts for her: a reason is needed, and the record says on whose behalf
        assertEquals("user:anna", listed(admin, t, true).get("on_behalf_of"));
        assertEquals("CR.BAD_INPUT", code(() -> cr.tasks.complete(admin, t, "approved", Map.of(), "", null)));
        cr.tasks.complete(admin, t, "approved", Map.of(), "Anna is on leave", null);
        Map<String, Object> a = db.one("SELECT details FROM audit WHERE action = 'task.complete' AND object_id = ?", t);
        assertTrue(String.valueOf(a.get("details")).contains("on_behalf_of"), String.valueOf(a.get("details")));
        // her own task: no reason needed, no on_behalf_of
        String own = task("user:anna", "{}", null);
        assertNull(listed(ann, own, false).get("on_behalf_of"));
        cr.tasks.complete(ann, own, "approved", Map.of(), "", null);
        // a step that forbids it
        String locked = task("user:anna", "{}", null);
        db.update("UPDATE human_tasks SET others_may_act = 0 WHERE id = ?", locked);
        assertEquals(false, listed(admin, locked, true).get("can_act"));
        assertEquals("CR.FORBIDDEN", code(() -> cr.tasks.complete(admin, locked, "approved", Map.of(), "because", null)));
        assertFalse(Rbac.allowed("bot_creator", "tasks.act_for"));
        assertTrue(Rbac.ADMIN_ONLY.contains("tasks.act_for"));
    }

    @Test void aTaskShowsItsDataWithoutInternalKeysAndMasksSensitiveFields() {
        String form = "{\"fields\":[{\"id\":\"account\",\"type\":\"text\",\"label\":\"Account\",\"sensitive\":true},{\"id\":\"amount\",\"type\":\"number\",\"label\":\"Amount\"}]}";
        String t = task("user:admin", "{\"account\":\"DE001234\",\"amount\":120,\"_task\":\"x\",\"api_token\":\"abc\",\"note\":null}", form);
        @SuppressWarnings("unchecked") Map<String, Object> d = (Map<String, Object>) listed(admin, t, false).get("data");
        assertEquals("••••••", d.get("account"));
        assertEquals("••••••", d.get("api_token"));
        assertEquals(120L, ((Number) d.get("amount")).longValue());
        assertFalse(d.containsKey("_task"));
        assertTrue(d.containsKey("note"));
        assertNull(d.get("note"), "an empty value stays empty");
    }

    @Test void aSharedTaskIsTakenOnOpenUnlessItsStepSaysNotAndOthersLookingAreShown() {
        ControlRoom.User cara = RepositoryLifecycleTest.person(cr, admin, "cara", "bot_creator"), dino = RepositoryLifecycleTest.person(cr, admin, "dino", "bot_creator");
        String shared = task("role:bot_creator", "{}", null), mine = task("user:cara", "{}", null), off = task("role:bot_creator", "{}", null);
        db.update("UPDATE human_tasks SET take_on_open = 0 WHERE id = ?", off);
        assertEquals(true, listed(cara, shared, false).get("take_on_open"));
        assertEquals(false, listed(cara, mine, false).get("take_on_open"), "one person's task: nothing to take");
        assertEquals(false, listed(cara, off, false).get("take_on_open"));
        assertEquals(List.of(), cr.tasks.look(cara, shared));
        assertEquals(List.of("cara"), cr.tasks.look(dino, shared));
        assertEquals(List.of("dino"), cr.tasks.look(cara, shared));
        ControlRoom.User eve = RepositoryLifecycleTest.person(cr, admin, "evey", "viewer");
        assertEquals("CR.FORBIDDEN", code(() -> cr.tasks.look(eve, mine)));
    }

    @Test void locksHaveTheirOwnViewPermissionAndAReleaseKeepsItsReason() {
        assertTrue(Rbac.allowed("viewer", "locks.view"));
        assertTrue(Rbac.allowed("bot_runner", "locks.view"));
        // a custom role that could see runners keeps seeing locks after the upgrade (the V58 statement)
        db.update("INSERT INTO roles (name, description, permissions, created_by, created) VALUES (?,?,?,?,?)", "watcher", null, "runs.view,devices.view", "admin", ControlRoom.now());
        db.update("UPDATE roles SET permissions = CONCAT(permissions, ',locks.view') WHERE CONCAT(',', permissions, ',') LIKE '%,devices.view,%' AND CONCAT(',', permissions, ',') NOT LIKE '%,locks.view,%'");
        assertEquals("runs.view,devices.view,locks.view", db.one("SELECT permissions FROM roles WHERE name = 'watcher'").get("permissions"));
        ControlRoom.User vic = RepositoryLifecycleTest.person(cr, admin, "vico", "viewer");
        assertNotNull(cr.locks.list(vic));
        // R30: release with a reason
        db.update("INSERT INTO environment_locks (lock_key, name, run_id, acquired, expires) VALUES (?,?,?,?,?)", "erp login", "ERP login", "run-x", ControlRoom.now(), ControlRoom.now().plusSeconds(600));
        cr.locks.adminRelease(admin, "ERP login", "Run stuck after the outage", null);
        assertTrue(String.valueOf(db.one("SELECT details FROM audit WHERE action = 'lock.release' AND object_id = 'ERP login'").get("details")).contains("Run stuck after the outage"));
    }

    @Test void theWiderOverlapColumnIsWrittenForEachEngine() {
        assertEquals("ALTER TABLE schedules ALTER COLUMN overlap SET DATA TYPE VARCHAR(20)", Db.ddl("ALTER TABLE schedules ALTER COLUMN overlap SET DATA TYPE VARCHAR(20)", false));
        assertEquals("ALTER TABLE schedules ALTER COLUMN overlap NVARCHAR(20) NULL", Db.ddl("ALTER TABLE schedules ALTER COLUMN overlap SET DATA TYPE VARCHAR(20)", true));
    }

    @Test void aScheduleKeepsOneRunWaitingOrStopsThePreviousOneAndHasItsOwnGraceForMissedTimes() {
        String sid = schedule(Map.of("overlap", "wait_one"));
        due(sid); cr.tickSchedules();
        assertEquals(1, runsOf(sid, "queued"), "the first run starts (it waits for the runner)");
        due(sid); cr.tickSchedules();
        assertEquals(1, runsOf(sid, "queued"), "wait_one: no second run while one waits");
        assertFalse(Instant.parse(String.valueOf(db.one("SELECT next_run FROM schedules WHERE id = ?", sid).get("next_run"))).isAfter(ControlRoom.now()),
                "the due time is kept, so it starts once the run before it ends");
        cr.updateSchedule(admin, sid, new HashMap<>(Map.of("overlap", "stop_previous")), null);
        due(sid); cr.tickSchedules();
        assertEquals(1, runsOf(sid, "stopped"), "stop_previous: the waiting run is stopped");
        assertEquals(1, runsOf(sid, "queued"), "and the new one starts");
        assertNotNull(db.one("SELECT seq FROM audit WHERE action = 'schedule.stop_previous' AND object_id = ?", sid));
        // the grace for a missed time: 1-1440 minutes, or none for One CommandCenter's setting
        assertEquals("CR.BAD_INPUT", code(() -> cr.updateSchedule(admin, sid, new HashMap<>(Map.of("missed_grace_minutes", 5000)), null)));
        cr.updateSchedule(admin, sid, new HashMap<>(Map.of("missed_grace_minutes", 45)), null);
        assertEquals(45, ((Number) db.one("SELECT missed_grace_minutes FROM schedules WHERE id = ?", sid).get("missed_grace_minutes")).intValue());
        assertEquals("CR.BAD_SCHEDULE", code(() -> cr.updateSchedule(admin, sid, new HashMap<>(Map.of("overlap", "sometimes")), null)));
    }

    @SuppressWarnings("unchecked")
    @Test void aSchedulesAgentRunnerAndInputsChangeInPlaceAndManyChangeAtOnce() {
        String sid = schedule(Map.of("kind", "daily", "at_time", "03:00"));
        Map<String, Object> what = new HashMap<>(Map.of("bot_path", "Ops/Pay.flow.json", "pool_id", pool, "inputs", Map.of("region", "north")));
        what.put("device_id", null);   // only what is sent changes: the runner is taken off by sending none
        cr.updateSchedule(admin, sid, what, null);
        Map<String, Object> s = db.one("SELECT * FROM schedules WHERE id = ?", sid);
        assertEquals("Ops/Pay.flow.json", s.get("bot_path"));
        assertEquals(pool, s.get("pool_id"));
        assertNull(s.get("device_id"), "a pool instead of the runner");
        String change = String.valueOf(db.one("SELECT details FROM audit WHERE action = 'schedule.change' AND object_id = ?", sid).get("details"));
        assertTrue(change.contains("Ops/Work.flow.json") && change.contains("Ops/Pay.flow.json"), "was and now are kept: " + change);
        assertFalse(change.contains("north"), "input values are not written to the audit");
        assertEquals("CR.NOT_FOUND", code(() -> cr.updateSchedule(admin, sid, new HashMap<>(Map.of("bot_path", "Ops/Missing.flow.json")), null)));
        assertEquals("CR.NOT_FOUND", code(() -> cr.updateSchedule(admin, sid, new HashMap<>(Map.of("device_id", "dev-none")), null)));

        String a = schedule(Map.of("kind", "daily", "at_time", "06:00")), b = schedule(Map.of("kind", "daily", "at_time", "07:00"));
        Map<String, Object> r = cr.bulkSchedules(admin, new HashMap<>(Map.of("ids", List.of(a, b), "action", "time_zone", "time_zone", "Asia/Tokyo")), null);
        assertEquals(2, ((Number) r.get("changed")).intValue());
        assertEquals("Asia/Tokyo", db.one("SELECT time_zone FROM schedules WHERE id = ?", a).get("time_zone"));
        cr.platform.saveCalendar(admin, "Batch4 days", List.of("2027-01-01"), null);
        cr.bulkSchedules(admin, new HashMap<>(Map.of("ids", List.of(a, b), "action", "calendar", "holiday_calendar", "Batch4 days")), null);
        assertEquals("Batch4 days", db.one("SELECT holiday_calendar FROM schedules WHERE id = ?", b).get("holiday_calendar"));
        Map<String, Object> moved = new HashMap<>(Map.of("ids", List.of(a, b), "action", "runner", "device_id", other));
        moved.put("pool_id", null);
        cr.bulkSchedules(admin, moved, null);
        assertEquals(other, db.one("SELECT device_id FROM schedules WHERE id = ?", a).get("device_id"));
        assertEquals("CR.BAD_INPUT", code(() -> cr.bulkSchedules(admin, new HashMap<>(Map.of("ids", List.of(a), "action", "time_zone", "time_zone", "Mars/Base")), null)));

        // the history a page at a time
        for (int i = 0; i < 3; i++) { due(a); cr.tickSchedules(); }
        Map<String, Object> first = cr.scheduleHistory(admin, a, 2, 0), rest = cr.scheduleHistory(admin, a, 2, 2);
        assertEquals(2, ((List<?>) first.get("history")).size());
        assertEquals(Boolean.TRUE, first.get("more"));
        assertFalse(((List<Map<String, Object>>) rest.get("history")).isEmpty());
        assertTrue(((List<Map<String, Object>>) first.get("history")).stream().noneMatch(((List<?>) rest.get("history"))::contains), "a page never repeats a row of the one before");
    }

    @SuppressWarnings("unchecked")
    @Test void theTimelineListsEachSchedulesRunsByRunnerForADayOrAWeek() {
        String hourly = schedule(Map.of("kind", "every", "every_minutes", 60, "name", "Hourly timeline"));
        Instant day = ControlRoom.now().truncatedTo(ChronoUnit.DAYS).plus(1, ChronoUnit.DAYS);
        List<Map<String, Object>> runs = (List<Map<String, Object>>) cr.scheduleTimeline(admin, day, 1).get("runs");
        List<Map<String, Object>> mine = runs.stream().filter(r -> hourly.equals(r.get("schedule_id"))).toList();
        assertEquals(24, mine.size(), "every hour of the day");
        assertEquals(device, mine.get(0).get("device_id"));
        assertTrue(((Number) mine.get(0).get("minutes")).intValue() > 0);
        List<Map<String, Object>> week = (List<Map<String, Object>>) cr.scheduleTimeline(admin, day, 7).get("runs");
        assertTrue(week.stream().filter(r -> hourly.equals(r.get("schedule_id"))).count() >= 24 * 7 || Boolean.TRUE.equals(cr.scheduleTimeline(admin, day, 7).get("cut")));
        ControlRoom.User nobody = RepositoryLifecycleTest.person(cr, admin, "tl-viewer", "viewer");
        assertTrue(((List<?>) cr.scheduleTimeline(nobody, day, 1).get("runs")).stream().noneMatch(r -> hourly.equals(((Map<?, ?>) r).get("schedule_id")))
                || cr.can(nobody, "schedules.view"), "a person sees only the schedules they may see");
    }

    @Test void aTriggersSettingsChangeInPlaceKeepingWhatWasNotSentAndAuditingWasAndNow() {
        Map<String, Object> made = cr.createTrigger(admin, new HashMap<>(Map.of("name", "Orders poll", "kind", "http_poll", "bot_path", "Ops/Work.flow.json", "device_id", device,
                "url", "https://api.example.com/orders", "items_path", "$.items[*]", "id_field", "id", "interval_seconds", 60)), null);
        String tid = (String) made.get("id");
        cr.updateTrigger(admin, tid, new HashMap<>(Map.of("config", Map.of("interval_seconds", 300))), null);
        String config = String.valueOf(db.one("SELECT config FROM triggers WHERE id = ?", tid).get("config"));
        assertTrue(config.contains("300") && config.contains("https://api.example.com/orders"), "the URL is kept: " + config);
        assertNotNull(db.one("SELECT seq FROM audit WHERE action = 'trigger.change' AND object_id = ?", tid));
        assertEquals("CR.BAD_TRIGGER", code(() -> cr.updateTrigger(admin, tid, new HashMap<>(Map.of("config", Map.of("interval_seconds", 1))), null)), "checked like a new trigger");

        String folder = (String) cr.createTrigger(admin, new HashMap<>(Map.of("name", "Inbox files", "kind", "file", "bot_path", "Ops/Work.flow.json", "device_id", device,
                "folder", "C:\\In", "pattern", "*.pdf")), null).get("id");
        cr.updateTrigger(admin, folder, new HashMap<>(Map.of("config", Map.of("pattern", "*.xml"))), null);
        Map<String, Object> f = db.one("SELECT folder, pattern FROM triggers WHERE id = ?", folder);
        assertEquals("C:\\In", f.get("folder"));
        assertEquals("*.xml", f.get("pattern"));
    }

    @SuppressWarnings("unchecked")
    @Test void manyTriggersArePausedResumedGivenAwayOrDeletedInOneCallWithAResultForEach() {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 2; i++) ids.add((String) cr.createTrigger(admin, new HashMap<>(Map.of("name", "Bulk " + i, "kind", "webhook", "bot_path", "Ops/Work.flow.json", "device_id", device)), null).get("id"));
        Map<String, Object> r = cr.bulkTriggers(admin, new HashMap<>(Map.of("ids", List.of(ids.get(0), ids.get(1), "trg-none"), "action", "disable")), null);
        assertEquals(2, ((Number) r.get("changed")).intValue());
        List<Map<String, Object>> results = (List<Map<String, Object>>) r.get("results");
        assertEquals(Boolean.FALSE, results.get(2).get("ok"), "an unknown id says so");
        assertEquals(Boolean.FALSE, db.one("SELECT enabled FROM triggers WHERE id = ?", ids.get(0)).get("enabled"));
        cr.bulkTriggers(admin, new HashMap<>(Map.of("ids", ids, "action", "enable")), null);
        assertEquals(Boolean.TRUE, db.one("SELECT enabled FROM triggers WHERE id = ?", ids.get(1)).get("enabled"));
        RepositoryLifecycleTest.person(cr, admin, "trg-owner", "bot_creator");
        cr.bulkTriggers(admin, new HashMap<>(Map.of("ids", ids, "action", "owner", "owner", "trg-owner")), null);
        assertEquals("trg-owner", db.one("SELECT created_by FROM triggers WHERE id = ?", ids.get(0)).get("created_by"));
        assertEquals("CR.BAD_INPUT", code(() -> cr.bulkTriggers(admin, new HashMap<>(Map.of("ids", ids, "action", "explode")), null)));
        ControlRoom.User viewer = RepositoryLifecycleTest.person(cr, admin, "trg-viewer", "viewer");
        assertEquals("CR.FORBIDDEN", code(() -> cr.bulkTriggers(viewer, new HashMap<>(Map.of("ids", ids, "action", "delete")), null)));
        cr.bulkTriggers(admin, new HashMap<>(Map.of("ids", ids, "action", "delete")), null);
        assertNull(db.one("SELECT id FROM triggers WHERE id = ?", ids.get(0)));
    }

    @SuppressWarnings("unchecked")
    @Test void theRunnerListIsSearchedSortedAndPagedOnTheServerAndManyAreDisabledInOneCall() {
        Map<String, Object> page = cr.devicesPage(admin, new HashMap<>(Map.of("sort", "-name", "limit", "1")));
        assertEquals(1, ((List<?>) page.get("devices")).size());
        assertTrue(((Number) page.get("total")).intValue() >= 2);
        assertEquals("Bravo", ((List<Map<String, Object>>) page.get("devices")).get(0).get("name"), "sorted by name, the other way");
        List<Map<String, Object>> byOs = (List<Map<String, Object>>) cr.devicesPage(admin, new HashMap<>(Map.of("searchIn", "os", "q", "server"))).get("devices");
        assertEquals(List.of("Bravo"), byOs.stream().map(d -> d.get("name")).toList());
        List<Map<String, Object>> inPool = (List<Map<String, Object>>) cr.devicesPage(admin, new HashMap<>(Map.of("pool", pool))).get("devices");
        assertEquals(List.of("Bravo"), inPool.stream().map(d -> d.get("name")).toList());
        List<Map<String, Object>> byPoolName = (List<Map<String, Object>>) cr.devicesPage(admin, new HashMap<>(Map.of("searchIn", "pools", "q", "batch4"))).get("devices");
        assertEquals(List.of("Bravo"), byPoolName.stream().map(d -> d.get("name")).toList());
        assertTrue(((Map<String, Object>) page.get("counts")).values().stream().mapToInt(n -> ((Number) n).intValue()).sum() >= 2, "a count per state of every runner");

        String sid = schedule(Map.of("device_id", other));
        due(sid); cr.tickSchedules();
        Map<String, Object> r = cr.setDevicesEnabled(admin, List.of(device, other, "dev-none"), false, null);
        assertEquals(2, ((Number) r.get("changed")).intValue());
        List<Map<String, Object>> results = (List<Map<String, Object>>) r.get("results");
        assertEquals(1, ((Number) results.get(1).get("queued")).intValue(), "the run waiting on Bravo is counted");
        assertEquals(Boolean.FALSE, results.get(2).get("ok"));
        List<Map<String, Object>> off = (List<Map<String, Object>>) cr.devicesPage(admin, new HashMap<>(Map.of("status", "disabled"))).get("devices");
        assertTrue(off.size() >= 2);
        cr.setDevicesEnabled(admin, List.of(device, other), true, null);
        ControlRoom.User viewer = RepositoryLifecycleTest.person(cr, admin, "dev-viewer", "viewer");
        assertEquals("CR.FORBIDDEN", code(() -> cr.setDevicesEnabled(viewer, List.of(device), false, null)));
        assertNotNull(db.one("SELECT seq FROM audit WHERE action = 'device.disable'"));
    }

    String suspendedRun(String kind, Instant timeout) {
        String run = cr.startRun(admin.username(), admin.role(), "Ops/Work.flow.json", device, Map.of(), "manual", null).get("run_id").toString();
        db.update("UPDATE runs SET status = 'suspended', finished = ? WHERE id = ?", ControlRoom.now(), run);
        String wid = "w-" + UUID.randomUUID().toString().substring(0, 12);
        db.update("INSERT INTO run_waits (id, run_id, bot_path, version, step_id, kind, ref, status, created, created_by, timeout_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                wid, run, "Ops/Work.flow.json", 1, "s1", kind, kind.equals("task") ? "task-1" : null, "waiting", ControlRoom.now(), "admin", timeout);
        return wid;
    }

    @SuppressWarnings("unchecked")
    @Test void suspendedRunsArePagedAndFilteredOnTheServerAndStoppedManyAtOnce() {
        String soon = suspendedRun("task", ControlRoom.now().plus(java.time.Duration.ofHours(3))), later = suspendedRun("callback", ControlRoom.now().plus(java.time.Duration.ofDays(5))),
                never = suspendedRun("task", null);
        Map<String, Object> all = cr.runWaits.page(admin, new HashMap<>(Map.of("offset", "0", "limit", "2")));
        assertTrue(((Number) all.get("total")).intValue() >= 3);
        assertEquals(2, ((List<?>) all.get("waits")).size());
        List<String> tasks = ((List<Map<String, Object>>) cr.runWaits.page(admin, new HashMap<>(Map.of("offset", "0", "kind", "task"))).get("waits")).stream().map(w -> (String) w.get("id")).toList();
        assertTrue(tasks.contains(soon) && tasks.contains(never) && !tasks.contains(later));
        List<String> due = ((List<Map<String, Object>>) cr.runWaits.page(admin, new HashMap<>(Map.of("offset", "0", "soon", "24", "sort", "soon"))).get("waits")).stream().map(w -> (String) w.get("id")).toList();
        assertTrue(due.contains(soon) && !due.contains(later) && !due.contains(never), "times out within 24 hours");
        assertNull(((List<Map<String, Object>>) cr.runWaits.page(admin, new HashMap<>(Map.of("offset", "0", "kind", "callback"))).get("waits")).get(0).get("ref"), "a callback's own id is not shown");

        Map<String, Object> r = cr.runWaits.bulk(admin, List.of(soon, never, "w-none"), "stop", null, null);
        assertEquals(2, ((Number) r.get("changed")).intValue());
        assertEquals(Boolean.FALSE, ((List<Map<String, Object>>) r.get("results")).get(2).get("ok"));
        assertEquals("cancelled", db.one("SELECT status FROM run_waits WHERE id = ?", soon).get("status"));
        assertEquals("CR.BAD_INPUT", code(() -> cr.runWaits.bulk(admin, List.of(later), "explode", null, null)));
        ControlRoom.User viewer = RepositoryLifecycleTest.person(cr, admin, "wait-viewer", "viewer");
        assertEquals("CR.FORBIDDEN", code(() -> cr.runWaits.bulk(viewer, List.of(later), "stop", null, null)));
    }

    @Test void theActivityFiguresComeInOneCallAndAreKeptAFewSeconds() {
        Map<String, Object> first = cr.runSummary(admin);
        for (String k : List.of("running", "queued", "failed", "succeeded", "ended", "completed", "waiting_person", "suspended")) assertTrue(first.containsKey(k), k);
        long queued = ((Number) first.get("queued")).longValue();
        cr.startRun(admin.username(), admin.role(), "Ops/Work.flow.json", device, Map.of(), "manual", null);
        assertSame(first, cr.runSummary(admin), "kept for a few seconds: open pages share one count");
        ControlRoom.User other = RepositoryLifecycleTest.person(cr, admin, "sum-creator", "bot_creator");
        assertTrue(((Number) cr.runSummary(other).get("queued")).longValue() >= queued + 1, "another person's figures are counted for them");
        ControlRoom.User viewer = RepositoryLifecycleTest.person(cr, admin, "sum-viewer", "viewer");
        assertFalse(cr.runSummary(viewer).containsKey("next") && !cr.can(viewer, "schedules.view"), "the next schedule only for those who see schedules");
    }

    @SuppressWarnings("unchecked")
    @Test void theScheduleAndTriggerListsAreSearchedFilteredSortedAndPagedOnTheServer() {
        String tag = "X5b " + UUID.randomUUID().toString().substring(0, 6);
        String a = schedule(Map.of("name", tag + " alpha")), b = schedule(Map.of("name", tag + " bravo")), c = schedule(Map.of("name", tag + " charlie", "pool_id", pool));
        cr.bulkSchedules(admin, new HashMap<>(Map.of("ids", List.of(b), "action", "disable")), null);
        due(a); cr.tickSchedules();   // alpha has a run (queued): its last run is "other", the rest "never"
        Map<String, Object> p = cr.schedulesPage(admin, Map.of("q", tag.toLowerCase(), "offset", "0", "limit", "2", "sort", "-name"));
        assertEquals(3, ((Number) p.get("total")).intValue());
        List<Map<String, Object>> rows = (List<Map<String, Object>>) p.get("schedules");
        assertEquals(List.of(tag + " charlie", tag + " bravo"), rows.stream().map(r -> r.get("name")).toList(), "newest name first, two on a page");
        assertEquals(tag + " alpha", ((List<Map<String, Object>>) cr.schedulesPage(admin, Map.of("q", tag, "offset", "2", "limit", "2", "sort", "-name")).get("schedules")).get(0).get("name"));
        assertEquals(1, ((Number) cr.schedulesPage(admin, Map.of("q", tag, "state", "off", "offset", "0")).get("total")).intValue(), "disabled only");
        assertEquals(c, ((List<Map<String, Object>>) cr.schedulesPage(admin, Map.of("q", tag, "where", "pool:" + pool, "offset", "0")).get("schedules")).get(0).get("id"));
        Map<String, Object> never = cr.schedulesPage(admin, Map.of("q", tag, "last", "never", "offset", "0"));
        assertEquals(2, ((Number) never.get("total")).intValue(), "the one that ran is not 'never'");
        assertEquals(a, cr.schedules(admin).stream().filter(s -> a.equals(s.get("id"))).findFirst().orElseThrow().get("id"));
        assertNotNull(cr.schedules(admin).stream().filter(s -> a.equals(s.get("id"))).findFirst().orElseThrow().get("last_run_id"), "the last run comes from the one grouped query");
        Map<String, Object> grouped = cr.schedulesPage(admin, Map.of("q", tag, "group", "status", "offset", "0"));
        assertEquals(tag + " bravo", ((List<Map<String, Object>>) grouped.get("schedules")).get(2).get("name"), "grouped by status: the disabled one last");
        Map<String, Object> facets = (Map<String, Object>) p.get("facets");
        assertTrue(((List<String>) facets.get("places")).contains("pool:" + pool) && ((List<String>) facets.get("agents")).contains("Ops/Work.flow.json"));

        String t1 = (String) cr.createTrigger(admin, new HashMap<>(Map.of("name", tag + " hook", "kind", "webhook", "bot_path", "Ops/Work.flow.json", "device_id", device)), null).get("id");
        String t2 = (String) cr.createTrigger(admin, new HashMap<>(Map.of("name", tag + " hook two", "kind", "webhook", "bot_path", "Ops/Work.flow.json", "device_id", device)), null).get("id");
        cr.bulkTriggers(admin, new HashMap<>(Map.of("ids", List.of(t2), "action", "disable")), null);
        Map<String, Object> tp = cr.triggersPage(admin, Map.of("q", tag, "offset", "0", "limit", "1"));
        assertEquals(2, ((Number) tp.get("total")).intValue());
        assertEquals(1, ((List<?>) tp.get("triggers")).size());
        assertEquals(t2, ((List<Map<String, Object>>) cr.triggersPage(admin, Map.of("q", tag, "health", "paused", "offset", "0")).get("triggers")).get(0).get("id"));
        assertEquals(t1, ((List<Map<String, Object>>) cr.triggersPage(admin, Map.of("q", tag, "health", "listening", "kind", "webhook", "offset", "0")).get("triggers")).get(0).get("id"));
        assertTrue(((List<String>) tp.get("kinds")).contains("webhook"));
        ControlRoom.User viewer = RepositoryLifecycleTest.person(cr, admin, "x5b-viewer", "viewer");
        if (!cr.can(viewer, "schedules.view")) assertEquals("CR.FORBIDDEN", code(() -> cr.schedulesPage(viewer, Map.of("offset", "0"))));
    }

    @SuppressWarnings("unchecked")
    @Test void aRunningRunKeepsItsProgressOnTheRunAndTheChangeTokenMovesWithIt() {
        String run = "run-r7b-" + UUID.randomUUID().toString().substring(0, 8);
        db.update("INSERT INTO runs (id, bot_path, version, device_id, status, requested_by, source, created, started, cancel_requested, pause_requested) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                run, "Ops/Work.flow.json", 1, device, "running", "admin", "manual", ControlRoom.now(), ControlRoom.now(), false, false);
        String before = (String) cr.runChanges(admin).get("token");
        List<Object> first = List.of(
                Map.of("seq", 1, "type", "run.started", "data", Map.of("totalSteps", 4)),
                Map.of("seq", 2, "type", "step.started", "stepId", "s1", "data", Map.of("action", "set_variable")),
                Map.of("seq", 3, "type", "step.finished", "stepId", "s1"));
        for (Object e : first) db.update("INSERT INTO run_events (run_id, seq, event) VALUES (?,?,?)", run, ((Number) ((Map<String, Object>) e).get("seq")).longValue(), com.oneofficeautomation.sdk.JsonLite.write(e));
        cr.keepProgress(run, first);
        Map<String, Object> p = cr.progress(run);
        assertEquals(4, p.get("total")); assertEquals(1, p.get("finished")); assertEquals("s1", p.get("step_id"));
        assertEquals(1, ((Number) db.one("SELECT progress_done FROM runs WHERE id = ?", run).get("progress_done")).intValue(), "kept on the run");
        cr.keepProgress(run, List.of(Map.of("seq", 5, "type", "step.started", "stepId", "s3", "data", Map.of("action", "delay")),
                Map.of("seq", 4, "type", "step.finished", "stepId", "s2")));
        cr.keepProgress(run, List.of(Map.of("seq", 4, "type", "step.started", "stepId", "s2", "data", Map.of("action", "log"))));   // late, older: does not move it back
        p = cr.progress(run);
        assertEquals(2, p.get("finished")); assertEquals("s3", p.get("step_id")); assertEquals("delay", p.get("action"));
        assertEquals(1, cr.progressFromEvents(run).get("finished"), "the later batches were not stored as events here: 2 can only come from the run row");
        assertNotEquals(before, cr.runChanges(admin).get("token"), "a new run and its steps change the token");
        String same = (String) cr.runChanges(admin).get("token");
        assertEquals(same, cr.runChanges(admin).get("token"), "nothing changed: the same token");
        ControlRoom.User viewer = RepositoryLifecycleTest.person(cr, admin, "r7b-viewer", "viewer");
        if (!cr.can(viewer, "runs.view")) assertEquals("CR.FORBIDDEN", code(() -> cr.runChanges(viewer)));
    }

    @SuppressWarnings("unchecked")
    @Test void theUsersPageIsToldWhatStopsWorkingWhenAPersonIsDisabled() {
        ControlRoom.User maker = RepositoryLifecycleTest.person(cr, admin, "owns-maker", "bot_creator");
        assertEquals(List.of(), cr.userOwns(admin, "owns-maker").get("owns"));
        String sid = schedule(Map.of("name", "Owned nightly"));
        db.update("UPDATE schedules SET created_by = ? WHERE id = ?", "owns-maker", sid);
        List<String> owns = (List<String>) cr.userOwns(admin, "owns-maker").get("owns");
        assertTrue(owns.contains("schedule Owned nightly"), String.valueOf(owns));
        assertEquals("CR.IN_USE", code(() -> cr.deleteUser(admin, "owns-maker", null)), "still refused for delete");
        assertEquals("CR.FORBIDDEN", code(() -> cr.userOwns(maker, "admin")));
        assertEquals("CR.NOT_FOUND", code(() -> cr.userOwns(admin, "nobody-here")));
    }
}
