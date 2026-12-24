package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.function.Executable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Run review, batch 2 (21 Dec 2026): the other defects. A long run's events come a page at a time (R2); Run again
 * keeps the pool and settings (R3); the schedule clock keeps last_run for real starts and says why a time was
 * skipped (S4), keeps an "every N minutes" rhythm (S5) and judges holidays by the due time (S6); queue bulk actions
 * say what changed (Q1); the service-level clock counts every unfinished item (Q2); the CSV export follows the list
 * and says when it was cut (Q6); a task's comment is kept and cancelled tasks show under Done (Q16, Q17); a pool in
 * use is not deleted (R15).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RunReviewDefectsTest {
    Db db; ControlRoom cr; ControlRoom.User admin, jane; String device;

    static String code(Executable e) { return assertThrows(OoaException.class, e).code(); }

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-run-review-2");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        jane = RepositoryLifecycleTest.person(cr, admin, "jane", "bot_creator");
        for (String p : List.of("Ops/Backup.flow.json", "Ops/Pay.flow.json"))
            cr.checkin(admin, p, KernelTestKit.flow(p.replaceAll("\\W", "")), "v1", true, null);
        device = (String) cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "PC-1", "pc-1", "Windows 11", "0.2.0", null).get("device_id");
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    String schedule(Map<String, Object> extra) {
        Map<String, Object> s = new HashMap<>(Map.of("name", "S " + UUID.randomUUID(), "bot_path", "Ops/Backup.flow.json", "device_id", device, "kind", "daily", "at_time", "03:00", "time_zone", "UTC"));
        s.putAll(extra);
        return (String) cr.createSchedule(admin, s, null).get("id");
    }

    Map<String, Object> row(String sid) { return db.one("SELECT * FROM schedules WHERE id = ?", sid); }
    static Instant at(Object v) { return v == null ? null : Instant.parse(String.valueOf(v)); }

    @Test void aLongRunsEventsComeAPageAtATime() {
        String id = cr.startRun(admin.username(), admin.role(), "Ops/Backup.flow.json", device, Map.of(), "manual", null).get("run_id").toString();
        int n = ControlRoom.RUN_EVENTS_PAGE + 5;
        for (int i = 1; i <= n; i++) db.update("INSERT INTO run_events (run_id, seq, event) VALUES (?,?,?)", id, 1000L + i, "{\"type\":\"log\",\"n\":" + i + "}");
        Map<String, Object> first = cr.run(admin, id, 0);
        assertEquals(Boolean.TRUE, first.get("more"));
        assertEquals(((Number) first.get("events_total")).longValue(), n);
        assertEquals(ControlRoom.RUN_EVENTS_PAGE, ((List<?>) first.get("events")).size());
        Map<String, Object> second = cr.run(admin, id, ((Number) first.get("last_seq")).longValue());
        assertEquals(Boolean.FALSE, second.get("more"));
        assertEquals(5, ((List<?>) second.get("events")).size());
        assertNull(second.get("events_total"), "counted once, on the first page");
    }

    @Test void runAgainKeepsThePoolAndSettings() {
        String spare = (String) cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "PC-R", "pc-r", "Windows 11", "0.2.0", null).get("device_id");
        String pool = (String) cr.platform.savePool(admin, null, "rerun pool", "", List.of(spare), null).get("id");
        String first = cr.startRun(admin.username(), admin.role(), "Ops/Backup.flow.json", null, pool, Map.of(), "manual", null, 7, null, null, null).get("run_id").toString();
        assertEquals(pool, db.one("SELECT pool_id FROM runs WHERE id = ?", first).get("pool_id"));
        String again = cr.rerun(admin, first, null).get("run_id").toString();
        Map<String, Object> r = db.one("SELECT pool_id, priority, device_id FROM runs WHERE id = ?", again);
        assertEquals(pool, r.get("pool_id"), "sent to the pool again, not to the runner the first run happened to get");
        assertEquals(7, ((Number) r.get("priority")).intValue());
    }

    @Test void theScheduleClockKeepsRealStartsAndSaysWhyNot() {
        // S5: every 10 minutes, 25 minutes late: the next time keeps the rhythm of the due time and lies ahead
        String every = schedule(Map.of("kind", "every", "every_minutes", 10));
        Instant due = ControlRoom.now().minus(Duration.ofMinutes(25)).truncatedTo(ChronoUnit.SECONDS);
        db.update("UPDATE schedules SET next_run = ?, last_run = NULL WHERE id = ?", due, every);
        cr.tickSchedules();
        Map<String, Object> s = row(every);
        Instant next = at(s.get("next_run"));
        assertTrue(next.isAfter(ControlRoom.now().minusSeconds(1)), "ahead of now");
        assertEquals(0, Duration.between(due, next).toMinutes() % 10, "on the rhythm of the due time");
        assertEquals(0, Duration.between(due, next).toSeconds() % 60);
        assertNotNull(s.get("last_run"), "S4: a run started, so last_run is set");

        // S6: due late yesterday (a holiday), checked today: skipped, by the due time
        Instant lateYesterday = ControlRoom.now().atZone(ZoneOffset.UTC).toLocalDate().minusDays(1).atTime(23, 59).toInstant(ZoneOffset.UTC);
        String yesterday = lateYesterday.atZone(ZoneOffset.UTC).toLocalDate().toString();
        cr.platform.saveCalendar(admin, "Review holidays", List.of(yesterday), null);
        String holiday = schedule(Map.of("holiday_calendar", "Review holidays", "missed_runs", "once"));
        db.update("UPDATE schedules SET next_run = ?, last_run = NULL WHERE id = ?", lateYesterday, holiday);
        long before = cr.count("SELECT COUNT(*) AS n FROM runs WHERE source = ?", "schedule:" + holiday);
        cr.tickSchedules();
        s = row(holiday);
        assertEquals(before, cr.count("SELECT COUNT(*) AS n FROM runs WHERE source = ?", "schedule:" + holiday), "nothing started on the holiday");
        assertNull(s.get("last_run"), "S4: no run, so no last run");
        assertEquals(lateYesterday, at(s.get("last_skipped")));
        assertTrue(String.valueOf(s.get("last_skip_reason")).contains("holiday"));

        // S4: an owner who cannot start runs any more: the time is skipped with the reason, last_run stays empty
        ControlRoom.User gone = RepositoryLifecycleTest.person(cr, admin, "gone", "bot_creator");
        String owned = (String) cr.createSchedule(gone, new HashMap<>(Map.of("name", "Gone's", "bot_path", "Ops/Backup.flow.json", "device_id", device, "kind", "daily", "at_time", "03:00", "time_zone", "UTC")), null).get("id");
        db.update("UPDATE users SET enabled = FALSE WHERE username = 'gone'");
        db.update("UPDATE schedules SET next_run = ?, last_run = NULL WHERE id = ?", ControlRoom.now().minusSeconds(30), owned);
        cr.tickSchedules();
        s = row(owned);
        assertNull(s.get("last_run"));
        assertTrue(String.valueOf(s.get("last_skip_reason")).contains("gone"), String.valueOf(s.get("last_skip_reason")));
        assertTrue(at(s.get("next_run")).isAfter(ControlRoom.now()), "the clock moves on");
    }

    @Test void everyAfterSteppingIsExact() {
        Map<String, Object> s = Map.of("every_minutes", 15);
        Instant due = Instant.parse("2026-12-21T10:00:00Z");
        assertEquals(Instant.parse("2026-12-21T10:15:00Z"), ControlRoom.everyAfter(s, due, Instant.parse("2026-12-21T10:00:20Z")));
        assertEquals(Instant.parse("2026-12-21T11:15:00Z"), ControlRoom.everyAfter(s, due, Instant.parse("2026-12-21T11:00:00Z")));
        assertEquals(Instant.parse("2026-12-21T11:15:00Z"), ControlRoom.everyAfter(s, due, Instant.parse("2026-12-21T11:14:59Z")));
    }

    @SuppressWarnings("unchecked")
    @Test void queueBulkActionsServiceLevelAndExport() {
        String q = (String) cr.platform.saveQueue(admin, null, Map.of("name", "Bulk", "bot_path", "Ops/Backup.flow.json", "sla_minutes", 60), null).get("id");
        cr.platform.addItems(admin, q, List.of(Map.of("_reference", "a", "n", 1), Map.of("_reference", "b", "n", 2),
                Map.of("_reference", "c", "n", "=HYPERLINK(1)"), Map.of("_reference", "d", "n", 4)), null);
        List<Map<String, Object>> items = (List<Map<String, Object>>) cr.platform.items(admin, q, null, null, 10, 0).get("items");
        Map<String, String> byRef = new HashMap<>();
        for (Map<String, Object> i : items) byRef.put(String.valueOf(i.get("reference")), String.valueOf(i.get("id")));
        db.update("UPDATE queue_items SET status = 'in_progress' WHERE id = ?", byRef.get("a"));
        db.update("UPDATE queue_items SET status = 'review' WHERE id = ?", byRef.get("b"));
        db.update("UPDATE queue_items SET status = 'deferred' WHERE id = ?", byRef.get("c"));
        db.update("UPDATE queue_items SET status = 'success', tags = ',paid,' WHERE id = ?", byRef.get("d"));
        // Q1: retry on all four changes the deferred one only
        Map<String, Object> r = cr.platform.updateItems(admin, q, new ArrayList<>(byRef.values()), "retry", null);
        assertEquals(1, r.get("changed"));
        assertEquals(3, r.get("skipped"));
        db.update("UPDATE queue_items SET status = 'deferred' WHERE id = ?", byRef.get("c"));
        // Q2: two hours old, every unfinished status counts (in progress, to validate, deferred), finished ones do not
        db.update("UPDATE queue_items SET created = ? WHERE queue_id = ?", ControlRoom.now().minus(Duration.ofHours(2)), q);
        Map<String, Object> view = listed(q);
        assertEquals(3L, ((Number) view.get("overdue")).longValue(), String.valueOf(view));
        cr.platform.saveQueue(admin, q, Map.of("name", "Bulk", "bot_path", "Ops/Backup.flow.json", "sla_minutes", 60, "sla_pause_deferred", true), null);
        assertEquals(2L, ((Number) listed(q).get("overdue")).longValue(), "paused while deferred");
        assertEquals("'new', 'in_progress', 'retry', 'review'", Platform.slaStatuses(true));
        // Q6: the export follows the filters, has the run, tags and error columns, and keeps formulas as text
        Map<String, Object> all = cr.platform.exportCsv(admin, q, null, null, null, null);
        String csv = (String) all.get("csv");
        assertTrue(csv.lines().findFirst().orElse("").startsWith("id,reference,priority,status,attempts,created,finished,defer_until,run_id,device_id,tags,error_kind,error,moved_from,reason,n"), csv);
        assertEquals(4, all.get("rows"));
        assertEquals(Boolean.FALSE, all.get("cut"));
        assertTrue(csv.contains("'=HYPERLINK(1)"), csv);
        assertEquals(1, cr.platform.exportCsv(admin, q, null, null, "paid", null).get("rows"), "the tag filter");
        assertEquals(1, cr.platform.exportCsv(admin, q, null, "hyperlink", null, null).get("rows"), "the search");
        assertEquals(1, cr.platform.exportCsv(admin, q, "deferred", null, null, null).get("rows"), "the status");
    }

    Map<String, Object> listed(String q) { return cr.platform.queues(admin).stream().filter(x -> q.equals(x.get("id"))).findFirst().orElseThrow(); }

    @Test void taskCommentsAreKeptAndCancelledTasksShowUnderDone() {
        db.update("INSERT INTO human_tasks (id, kind, title, assignee, status, created) VALUES (?,?,?,?,?,?)", "ht_form", "form", "A form", "user:jane", "open", Instant.now());
        db.update("UPDATE human_tasks SET form = ? WHERE id = 'ht_form'", "{\"fields\":[]}");
        cr.tasks.complete(jane, "ht_form", null, Map.of(), "  Checked with finance  ", null);
        assertEquals("Checked with finance", db.one("SELECT task_comment FROM human_tasks WHERE id = 'ht_form'").get("task_comment"));
        Map<String, Object> audit = db.one("SELECT details FROM audit WHERE action = 'task.complete' AND object_id = 'ht_form'");
        assertTrue(String.valueOf(audit.get("details")).contains("Checked with finance"));
        db.update("INSERT INTO human_tasks (id, kind, title, assignee, status, created, completed, outcome, completed_by, task_comment) VALUES (?,?,?,?,?,?,?,?,?,?)",
                "ht_gone", "approval", "Cancelled one", "user:jane", "cancelled", Instant.now(), Instant.now(), "cancelled", "workflow", "the workflow was cancelled: test");
        List<String> done = cr.tasks.tasks(jane, "completed", false).stream().map(t -> String.valueOf(t.get("id"))).toList();
        assertTrue(done.containsAll(List.of("ht_form", "ht_gone")), String.valueOf(done));
    }

    @Test void aPoolInUseIsNotDeleted() {
        String spare = (String) cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "PC-P", "pc-p", "Windows 11", "0.2.0", null).get("device_id");
        String pool = (String) cr.platform.savePool(admin, null, "busy pool", "", List.of(spare), null).get("id");
        String sid = schedule(Map.of("name", "Pool user", "pool_id", pool, "device_id", ""));
        assertTrue(cr.platform.pools(admin).stream().filter(p -> pool.equals(p.get("id"))).findFirst().orElseThrow().get("used_by").toString().contains("Schedule: Pool user"));
        OoaException e = assertThrows(OoaException.class, () -> cr.platform.deletePool(admin, pool, null));
        assertEquals("CR.CONFLICT", e.code());
        assertTrue(e.getMessage().contains("Pool user"));
        cr.deleteSchedule(admin, sid, null);
        cr.platform.deletePool(admin, pool, null);
        assertTrue(String.valueOf(db.one("SELECT details FROM audit WHERE action = 'pool.delete' AND object_id = ?", pool).get("details")).contains("busy pool"));
    }

    @Test void scheduleBoundsWindowOnceRetryAndPriority() {
        // S9: a daily window moves "every" times into it; nothing after the last day; a first day holds it back
        Map<String, Object> w = new HashMap<>(Map.of("kind", "every", "every_minutes", 30, "time_zone", "UTC", "window_from", "08:00", "window_to", "18:00"));
        assertEquals(Instant.parse("2027-01-11T08:00:00Z"), ControlRoom.nextRun(w, Instant.parse("2027-01-10T17:45:00Z")));
        assertEquals(Instant.parse("2027-01-10T09:30:00Z"), ControlRoom.nextRun(w, Instant.parse("2027-01-10T09:00:00Z")));
        Map<String, Object> night = new HashMap<>(Map.of("kind", "every", "every_minutes", 60, "time_zone", "UTC", "window_from", "22:00", "window_to", "06:00"));
        assertEquals(Instant.parse("2027-01-10T23:00:00Z"), ControlRoom.nextRun(night, Instant.parse("2027-01-10T22:00:00Z")));
        assertEquals(Instant.parse("2027-01-10T22:00:00Z"), ControlRoom.nextRun(night, Instant.parse("2027-01-10T12:00:00Z")));
        Map<String, Object> daily = new HashMap<>(Map.of("kind", "daily", "at_time", "09:00", "time_zone", "UTC", "starts_on", "2027-02-01", "ends_on", "2027-02-02"));
        assertEquals(Instant.parse("2027-02-01T09:00:00Z"), ControlRoom.nextRun(daily, Instant.parse("2027-01-10T00:00:00Z")));
        assertNull(ControlRoom.nextRun(daily, Instant.parse("2027-02-02T09:00:00Z")), "nothing after the last day");
        assertEquals("CR.BAD_SCHEDULE", code(() -> schedule(Map.of("ends_on", "2020-01-01"))));
        assertEquals("CR.BAD_SCHEDULE", code(() -> schedule(Map.of("window_from", "08:00", "window_to", "18:00"))), "a window is for every N minutes only");
        // S9: run once
        Instant at = ControlRoom.now().plus(Duration.ofDays(2)).truncatedTo(ChronoUnit.SECONDS);
        String once = (String) cr.createSchedule(admin, new HashMap<>(Map.of("name", "Once", "bot_path", "Ops/Backup.flow.json", "device_id", device, "kind", "once", "run_at", at.toString())), null).get("id");
        assertEquals(at, at(row(once).get("next_run")));
        db.update("UPDATE schedules SET next_run = ? WHERE id = ?", ControlRoom.now().minusSeconds(5), once);
        db.update("UPDATE schedules SET timing_rule = ? WHERE id = ?", ControlRoom.now().minusSeconds(5).toString(), once);
        cr.tickSchedules();
        assertNull(row(once).get("next_run"), "a run-once schedule has no next time after it ran");
        assertNotNull(row(once).get("last_run"));
        // S11: priority, above 5 needs pools.manage
        ControlRoom.User planner = RepositoryLifecycleTest.person(cr, admin, "planner", "bot_creator");
        assertEquals("CR.FORBIDDEN", code(() -> cr.createSchedule(planner, new HashMap<>(Map.of("name", "Hi", "bot_path", "Ops/Pay.flow.json", "device_id", device, "kind", "daily", "at_time", "03:00", "priority", 8)), null)));
        String prio = schedule(Map.of("priority", 8));
        db.update("UPDATE schedules SET next_run = ? WHERE id = ?", ControlRoom.now().minusSeconds(5), prio);
        cr.tickSchedules();
        assertEquals(8, ((Number) db.one("SELECT priority FROM runs WHERE source = ? ORDER BY created DESC LIMIT 1", "schedule:" + prio).get("priority")).intValue());
        // S8: a start that fails is tried again after the retry minutes, then the owner is told
        ControlRoom.User owner = RepositoryLifecycleTest.person(cr, admin, "owner8", "bot_creator");
        String retry = (String) cr.createSchedule(owner, new HashMap<>(Map.of("name", "Retry me", "bot_path", "Ops/Backup.flow.json", "device_id", device, "kind", "daily", "at_time", "03:00",
                "start_retry_minutes", 5, "notify_failed", true)), null).get("id");
        db.update("UPDATE schedules SET device_id = 'no-such-runner', next_run = ? WHERE id = ?", ControlRoom.now().minusSeconds(5), retry);
        cr.tickSchedules();
        Map<String, Object> r = row(retry);
        assertEquals(1, ((Number) r.get("start_retries")).intValue());
        Instant again = at(r.get("next_run"));
        assertTrue(Math.abs(Duration.between(ControlRoom.now().plus(Duration.ofMinutes(5)), again).toSeconds()) < 30, String.valueOf(again));
        for (int i = 0; i < 3; i++) { db.update("UPDATE schedules SET next_run = ? WHERE id = ?", ControlRoom.now().minusSeconds(5), retry); cr.tickSchedules(); }
        assertNull(row(retry).get("start_retries"), "after the last try");
        assertNotNull(db.one("SELECT id FROM human_tasks WHERE assignee = 'user:owner8' AND kind = 'notification'"), "the owner is told");
    }

    @Test void aPoolWithNoFreeRunnerQueuesTheRunAndARunnerTakesIt() {
        String quiet = (String) cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "PC-W", "pc-w", "Windows 11", "0.2.0", null).get("device_id");
        db.update("UPDATE devices SET last_seen = NULL WHERE id = ?", quiet);   // offline: no runner of the pool is free
        String pool = (String) cr.platform.savePool(admin, null, "waiting pool", "", List.of(quiet), null).get("id");
        Map<String, Object> started = cr.startRun(admin.username(), admin.role(), "Ops/Backup.flow.json", null, pool, Map.of(), "manual", null, 0, null, null, null);
        String rid = (String) started.get("run_id");
        assertEquals(pool, started.get("waiting_for_pool"));
        assertNull(db.one("SELECT device_id FROM runs WHERE id = ?", rid).get("device_id"), "waits on the pool");
        assertTrue(cr.runsPage(admin, Map.of("filter", "progress")).toString().contains(pool));
        // the runner comes back and polls: it takes the run
        cr.bindPoolRun(quiet, "0.2.0");
        assertEquals(quiet, db.one("SELECT device_id FROM runs WHERE id = ?", rid).get("device_id"));
        // R17: the runner shows its waiting run
        Map<String, Object> listed = cr.devices(admin).stream().filter(d -> quiet.equals(d.get("id"))).findFirst().orElseThrow();
        assertEquals(1, listed.get("queued"));
        assertNotNull(listed.get("oldest_queued"));
        assertEquals(0, listed.get("failed_24h"));
        // a pool set to fail refuses at once
        cr.platform.poolOptions(admin, pool, Map.of("when_none", "fail"));
        db.update("UPDATE runs SET status = 'stopped' WHERE id = ?", rid);
        assertEquals("CR.NO_RUNNER", code(() -> cr.startRun(admin.username(), admin.role(), "Ops/Backup.flow.json", null, pool, Map.of(), "manual", null, 0, null, null, null)));
        assertEquals("CR.BAD_INPUT", code(() -> cr.platform.poolOptions(admin, pool, Map.of("distribution", "random"))));
    }

    @Test void calendarsMoveRunsToWorkingDaysAndKnowYearlyDates() {
        cr.platform.saveCalendar(admin, "Closed", List.of("*-12-25", "2027-03-15"), List.of("SAT", "SUN"), true, null);
        assertEquals("CR.BAD_INPUT", code(() -> cr.platform.saveCalendar(admin, "Bad", List.of("*-13-01"), null, false, null)));
        Map<String, Object> cal = db.one("SELECT dates, weekend FROM holiday_calendars WHERE name = 'Closed'");
        assertFalse(Platform.workingDay(cal, java.time.LocalDate.parse("2031-12-25"), false), "yearly date");
        assertFalse(Platform.workingDay(cal, java.time.LocalDate.parse("2027-03-13"), true), "a Saturday counts with weekends");
        assertTrue(Platform.workingDay(cal, java.time.LocalDate.parse("2027-03-13"), false));
        assertTrue(Platform.expandYearly(List.of("*-12-25")).contains(java.time.LocalDate.now(java.time.ZoneOffset.UTC).getYear() + "-12-25"));
        // next working day: Monday 15 March 2027 is closed, the run moves to Tuesday at the same time
        Map<String, Object> s = new HashMap<>(Map.of("id", "sch-x", "holiday_calendar", "Closed", "time_zone", "UTC", "calendar_action", "next"));
        assertEquals(Instant.parse("2027-03-16T09:00:00Z"), cr.platform.movedToWorkingDay(s, Instant.parse("2027-03-15T09:00:00Z"), 1));
        assertEquals(Instant.parse("2027-03-12T09:00:00Z"), cr.platform.movedToWorkingDay(s, Instant.parse("2027-03-15T09:00:00Z"), -1), "Friday before the weekend");
        // skip_weekend: a schedule skips weekend days too; plain skip does not
        assertTrue(cr.platform.isHoliday(Map.of("holiday_calendar", "Closed", "time_zone", "UTC", "calendar_action", "skip_weekend"), Instant.parse("2027-03-13T09:00:00Z")));
        assertFalse(cr.platform.isHoliday(Map.of("holiday_calendar", "Closed", "time_zone", "UTC"), Instant.parse("2027-03-13T09:00:00Z")));
        // a due run on a calendar day with "next" moves (recorded as a moved run) and does not start now
        String sid = schedule(Map.of("holiday_calendar", "Closed", "calendar_action", "next"));
        Instant today = ControlRoom.now();
        cr.platform.saveCalendar(admin, "Closed", List.of(today.atZone(java.time.ZoneOffset.UTC).toLocalDate().toString()), List.of("SAT", "SUN"), true, null);
        db.update("UPDATE schedules SET next_run = ? WHERE id = ?", today.minusSeconds(5), sid);
        long before = db.query("SELECT id FROM runs WHERE source = ?", "schedule:" + sid).size();
        cr.tickSchedules();
        assertEquals(before, db.query("SELECT id FROM runs WHERE source = ?", "schedule:" + sid).size(), "not started on the closed day");
        assertNotNull(db.one("SELECT id FROM schedule_run_changes WHERE schedule_id = ? AND change_kind = 'move'", sid));
        assertTrue(String.valueOf(row(sid).get("last_skip_reason")).contains("moved to"));
        assertEquals("CR.BAD_INPUT", code(() -> schedule(Map.of("calendar_action", "sometimes"))));
    }
}
