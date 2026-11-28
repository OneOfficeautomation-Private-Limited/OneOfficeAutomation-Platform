package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Schedules (29 Nov 2026): the timing changed in place, a schedule's history, and overlaps with other schedules. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ScheduleEditHistoryTest {
    Db db; ControlRoom cr; ControlRoom.User admin; String device;

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-sched-edit");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        cr.checkin(admin, "Finance/Pay.flow.json", KernelTestKit.flow("pay"), "v1", true, null);
        cr.checkin(admin, "Ops/Backup.flow.json", KernelTestKit.flow("backup"), "v1", true, null);
        device = (String) cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "PC-1", "pc-1", "Windows 11", "0.2.0", null).get("device_id");
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    String daily(String name, String bot, String at) {
        return (String) cr.createSchedule(admin, Map.of("name", name, "bot_path", bot, "device_id", device, "kind", "daily", "at_time", at, "time_zone", "UTC"), null).get("id");
    }

    @Test void timingChangesInPlaceAndOverlapsAreFound() {
        String pay = daily("Pay at nine", "Finance/Pay.flow.json", "09:00");
        String backup = daily("Backup at nine", "Ops/Backup.flow.json", "09:05");
        // a 10-minute run of each (no runs yet): 09:00 and 09:05 overlap on the same runner
        Map<String, Object> draft = new HashMap<>(Map.of("id", pay, "bot_path", "Finance/Pay.flow.json", "device_id", device, "kind", "daily", "at_time", "09:00", "time_zone", "UTC"));
        List<?> found = (List<?>) cr.scheduleConflicts(admin, draft).get("conflicts");
        assertFalse(found.isEmpty());
        assertEquals("Backup at nine", ((Map<?, ?>) found.get(0)).get("schedule"));
        // the timing changes in place: no overlap any more, the next run moves, and the change is audited
        Object before = db.one("SELECT next_run FROM schedules WHERE id = ?", pay).get("next_run");
        cr.updateSchedule(admin, pay, Map.of("kind", "daily", "at_time", "15:00", "time_zone", "UTC"), null);
        Map<String, Object> now = db.one("SELECT at_time, next_run FROM schedules WHERE id = ?", pay);
        assertEquals("15:00", now.get("at_time"));
        assertNotEquals(String.valueOf(before), String.valueOf(now.get("next_run")));
        assertNotNull(db.one("SELECT seq FROM audit WHERE action = 'schedule.timing' AND object_id = ?", pay));
        draft.put("at_time", "15:00");
        assertTrue(((List<?>) cr.scheduleConflicts(admin, draft).get("conflicts")).isEmpty());
        // a bad timing is refused and changes nothing
        assertEquals("CR.BAD_SCHEDULE", assertThrows(OoaException.class, () -> cr.updateSchedule(admin, pay, Map.of("kind", "daily", "at_time", "25:00"), null)).code());
        assertEquals("15:00", db.one("SELECT at_time FROM schedules WHERE id = ?", pay).get("at_time"));
        // a pool or runner is needed to compare with anything
        assertTrue(((List<?>) cr.scheduleConflicts(admin, Map.of("kind", "daily", "at_time", "09:00")).get("conflicts")).isEmpty());
        cr.deleteSchedule(admin, backup, null);
    }

    @Test void historyHasTheRunsAndTheSkips() throws Exception {
        String sid = daily("History", "Finance/Pay.flow.json", "07:00");
        db.update("INSERT INTO runs (id, bot_path, version, device_id, status, inputs, requested_by, source, created, started, finished, cancel_requested, pause_requested, duration_ms) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)", "run_h1", "Finance/Pay.flow.json", 1, device, "success", "{}", "admin", "schedule:" + sid,
                Instant.now().minusSeconds(60), Instant.now().minusSeconds(60), Instant.now().minusSeconds(30), false, false, 30_000L);
        Thread.sleep(5);
        cr.audit.record("scheduler", "schedule.skip_holiday", "schedule", sid, "India", "ok", null);
        cr.audit.record("scheduler", "schedule.fire", "schedule", sid, "started", "ok", null);   // a start is a run, not listed twice
        List<?> h = (List<?>) cr.scheduleHistory(admin, sid, 10).get("history");
        assertEquals(2, h.size(), h.toString());
        assertEquals("skipped: holiday", ((Map<?, ?>) h.get(0)).get("what"));
        assertEquals("run", ((Map<?, ?>) h.get(1)).get("what"));
        assertEquals("run_h1", ((Map<?, ?>) h.get(1)).get("run_id"));
        assertEquals("CR.NOT_FOUND", assertThrows(OoaException.class, () -> cr.scheduleHistory(admin, "sch_nope", 10)).code());
    }
}
