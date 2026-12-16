package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Schedules (29 Nov 2026, step 4 of the pending list): one run skipped or moved, without changing the timing. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ScheduleRunChangesTest {
    Db db; ControlRoom cr; ControlRoom.User admin; String device;

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-sched-runs");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        cr.checkin(admin, "Finance/Pay.flow.json", KernelTestKit.flow("pay"), "v1", true, null);
        cr.checkin(admin, "Ops/Backup.flow.json", KernelTestKit.flow("backup"), "v1", true, null);
        device = (String) cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "PC-1", "pc-1", "Windows 11", "0.2.0", null).get("device_id");
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    /** A daily schedule a few hours from now, so its first run is still to come. */
    String daily(String name, String bot, int hoursAhead) {
        String at = Instant.now().plus(hoursAhead, ChronoUnit.HOURS).atZone(ZoneOffset.UTC).toLocalTime().truncatedTo(ChronoUnit.MINUTES).toString();
        return (String) cr.createSchedule(admin, Map.of("name", name, "bot_path", bot, "device_id", device, "kind", "daily", "at_time", at, "time_zone", "UTC"), null).get("id");
    }

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> upcoming(String sid) { return (List<Map<String, Object>>) cr.scheduleUpcoming(admin, sid, 5).get("runs"); }

    String nextRun(String sid) { return Instant.parse(String.valueOf(db.one("SELECT next_run FROM schedules WHERE id = ?", sid).get("next_run"))).toString(); }

    @Test void skipAndUndoOneRun() {
        String sid = daily("Pay", "Finance/Pay.flow.json", 3);
        List<Map<String, Object>> runs = upcoming(sid);
        assertEquals(5, runs.size());
        String first = (String) runs.get(0).get("time"), second = (String) runs.get(1).get("time");
        assertEquals(first, nextRun(sid));
        // skip the first run: the timing stays, the next run is the second one
        String cid = (String) cr.changeScheduleRun(admin, sid, Map.of("change", "skip", "at", first, "reason", "Bank holiday"), null).get("id");
        assertEquals(second, nextRun(sid));
        Map<String, Object> skipped = upcoming(sid).get(0);
        assertEquals("skipped", skipped.get("change"));
        assertEquals("Bank holiday", skipped.get("reason"));
        assertEquals(cid, skipped.get("change_id"));
        // the same run cannot be changed twice; undo brings it back
        assertEquals("CR.BAD_SCHEDULE", assertThrows(OoaException.class, () -> cr.changeScheduleRun(admin, sid, Map.of("change", "skip", "at", first), null)).code());
        cr.undoScheduleRunChange(admin, sid, cid, null);
        assertEquals(first, nextRun(sid));
        assertNull(upcoming(sid).get(0).get("change"));
        // both are in the schedule's history
        List<?> h = (List<?>) cr.scheduleHistory(admin, sid, 10).get("history");
        assertTrue(h.toString().contains("one run skipped") && h.toString().contains("change to one run undone"), h.toString());
        // a time that is not one of its runs, and a bad change, are refused
        assertEquals("CR.BAD_SCHEDULE", assertThrows(OoaException.class,
                () -> cr.changeScheduleRun(admin, sid, Map.of("change", "skip", "at", Instant.parse(first).plusSeconds(60).toString()), null)).code());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> cr.changeScheduleRun(admin, sid, Map.of("change", "pause", "at", first), null)).code());
        cr.deleteSchedule(admin, sid, null);
        assertNull(db.one("SELECT id FROM schedule_run_changes WHERE schedule_id = ?", sid));
    }

    @Test void aMovedRunStartsAtItsNewTimeOnly() throws Exception {
        String sid = daily("Moved", "Finance/Pay.flow.json", 4);
        List<Map<String, Object>> runs = upcoming(sid);
        String first = (String) runs.get(0).get("time"), second = (String) runs.get(1).get("time");
        Instant soon = Instant.now().plusSeconds(2).truncatedTo(ChronoUnit.SECONDS).plusSeconds(1);
        cr.changeScheduleRun(admin, sid, Map.of("change", "move", "at", first, "to", soon.toString(), "reason", "Earlier for the audit"), null);
        assertEquals(soon.toString(), nextRun(sid));
        Map<String, Object> moved = upcoming(sid).get(0);
        assertEquals("moved", moved.get("change"));
        assertEquals(first, moved.get("moved_from"));
        assertEquals(soon.toString(), moved.get("time"));
        // at the new time the clock starts it; afterwards the run's old time is passed over
        while (Instant.now().isBefore(soon)) Thread.sleep(100);
        cr.tickSchedules();
        assertEquals(1, ((Number) db.one("SELECT COUNT(*) AS n FROM runs WHERE source = ?", "schedule:" + sid).get("n")).intValue());
        assertEquals(second, nextRun(sid));
        // a move to the past, or more than 90 days ahead, is refused
        assertEquals("CR.BAD_SCHEDULE", assertThrows(OoaException.class,
                () -> cr.changeScheduleRun(admin, sid, Map.of("change", "move", "at", second, "to", Instant.now().minusSeconds(60).toString()), null)).code());
        assertEquals("CR.BAD_SCHEDULE", assertThrows(OoaException.class,
                () -> cr.changeScheduleRun(admin, sid, Map.of("change", "move", "at", second, "to", Instant.now().plus(91, ChronoUnit.DAYS).toString()), null)).code());
        cr.deleteSchedule(admin, sid, null);
    }

    @Test void aMoveIsCheckedForOverlapsAndATimingChangeDropsTheChanges() {
        String pay = daily("Pay at five", "Finance/Pay.flow.json", 5);
        String backup = daily("Backup", "Ops/Backup.flow.json", 6);
        String first = (String) upcoming(pay).get(0).get("time");
        String backupFirst = (String) upcoming(backup).get(0).get("time");
        // moving Pay onto Backup's time overlaps it (each taken as 10 minutes); the check stores nothing
        Map<String, Object> check = cr.changeScheduleRun(admin, pay, Map.of("change", "move", "at", first, "to", backupFirst, "check", true), null);
        List<?> conflicts = (List<?>) check.get("conflicts");
        assertFalse(conflicts.isEmpty());
        assertEquals("Backup", ((Map<?, ?>) conflicts.get(0)).get("schedule"));
        assertNull(db.one("SELECT id FROM schedule_run_changes WHERE schedule_id = ?", pay));
        // saved anyway, it says so; changing the timing then drops the change (it belonged to the old timing)
        assertFalse(((List<?>) cr.changeScheduleRun(admin, pay, Map.of("change", "move", "at", first, "to", backupFirst), null).get("conflicts")).isEmpty());
        cr.updateSchedule(admin, pay, Map.of("kind", "daily", "at_time", "03:00", "time_zone", "UTC"), null);
        assertNull(db.one("SELECT id FROM schedule_run_changes WHERE schedule_id = ?", pay));
        // a schedule that repeats every few minutes has no single runs to change
        String every = (String) cr.createSchedule(admin, Map.of("name", "Often", "bot_path", "Ops/Backup.flow.json", "device_id", device, "kind", "every", "every_minutes", 30, "time_zone", "UTC"), null).get("id");
        assertEquals(false, cr.scheduleUpcoming(admin, every, 3).get("can_change"));
        assertEquals("CR.BAD_SCHEDULE", assertThrows(OoaException.class,
                () -> cr.changeScheduleRun(admin, every, Map.of("change", "skip", "at", Instant.now().plusSeconds(1800).toString()), null)).code());
        for (String s : List.of(pay, backup, every)) cr.deleteSchedule(admin, s, null);
    }
}
