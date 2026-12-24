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

/**
 * Run review part 2, section 3 (U1, U7, U8): Upcoming runs lists every run of every schedule in a range, with skipped,
 * moved and holiday marks, workflow waits on request, missed times apart, and only what the person may see.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class UpcomingRunsTest {
    Db db; ControlRoom cr; ControlRoom.User admin; String device;
    final Instant day = Instant.now().truncatedTo(ChronoUnit.DAYS).plus(1, ChronoUnit.DAYS);   // tomorrow 00:00 UTC

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-upcoming");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        cr.checkin(admin, "Ops/Often.flow.json", KernelTestKit.flow("often"), "v1", true, null);
        cr.checkin(admin, "Fin/Pay.flow.json", KernelTestKit.flow("pay"), "v1", true, null);
        device = (String) cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "PC-1", "pc-1", "Windows 11", "0.2.0", null).get("device_id");
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    String schedule(String name, String bot, Map<String, Object> timing) {
        Map<String, Object> s = new HashMap<>(Map.of("name", name, "bot_path", bot, "device_id", device, "time_zone", "UTC"));
        s.putAll(timing);
        return (String) cr.createSchedule(admin, s, null).get("id");
    }

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> items(ControlRoom.User u, Map<String, String> q) { return (List<Map<String, Object>>) new UpcomingRuns(cr).list(u, q).get("items"); }

    Map<String, String> range(int days, String... more) {
        Map<String, String> q = new HashMap<>(Map.of("from", day.toString(), "to", day.plus(days, ChronoUnit.DAYS).toString(), "limit", "500"));
        for (int i = 0; i + 1 < more.length; i += 2) q.put(more[i], more[i + 1]);
        return q;
    }

    @Test void everyFiveMinutesListsEveryRunOfTheDayPagedAndCut() {
        String sid = schedule("Five", "Ops/Often.flow.json", Map.of("kind", "every", "every_minutes", 5));
        Map<String, Object> page = new UpcomingRuns(cr).list(admin, range(1, "q", "five", "limit", "100"));
        assertEquals(288, page.get("total"), "every 5 minutes for a day, not once");
        List<?> first = (List<?>) page.get("items");
        assertEquals(100, first.size());
        Map<?, ?> r = (Map<?, ?>) first.get(0);
        assertEquals(sid, r.get("schedule_id"));
        assertEquals("runner:" + device, r.get("where"));
        assertEquals("PC-1", r.get("where_name"));
        assertEquals(false, r.get("can_change_one"), "single runs of every-N-minutes schedules cannot be changed");
        assertEquals(88, ((List<?>) new UpcomingRuns(cr).list(admin, range(1, "q", "five", "offset", "200", "limit", "100")).get("items")).size());
        // 1 minute over 31 days is more than the cap: it says so
        String often = schedule("Each minute", "Ops/Often.flow.json", Map.of("kind", "every", "every_minutes", 1));
        Map<String, Object> big = new UpcomingRuns(cr).list(admin, range(40, "q", "each minute"));
        assertEquals(Boolean.TRUE, big.get("more"));
        assertEquals(UpcomingRuns.CAP, big.get("total"));
        // a filter by another runner leaves nothing
        assertTrue(items(admin, range(1, "q", "five", "where", "pool:none")).isEmpty());
        cr.deleteSchedule(admin, sid, null);
        cr.deleteSchedule(admin, often, null);
    }

    @Test void holidaysAndOneRunChangesAreMarked() {
        String tomorrow = day.atZone(ZoneOffset.UTC).toLocalDate().toString();
        cr.platform.saveCalendar(admin, "Upcoming days", List.of(tomorrow), null);
        String sid = schedule("Daily nine", "Ops/Often.flow.json", Map.of("kind", "daily", "at_time", "09:00", "holiday_calendar", "Upcoming days"));
        List<Map<String, Object>> runs = items(admin, range(3, "q", "daily nine"));
        assertEquals(3, runs.size());
        assertEquals("holiday", runs.get(0).get("mark"));
        assertNull(runs.get(1).get("mark"));
        assertEquals(true, runs.get(1).get("can_change_one"));
        // skip the second run with a reason: it is marked, with the reason
        cr.changeScheduleRun(admin, sid, Map.of("change", "skip", "at", runs.get(1).get("at"), "reason", "Stock count"), null);
        runs = items(admin, range(3, "q", "daily nine"));
        assertEquals("skipped", runs.get(1).get("mark"));
        assertEquals("Stock count", runs.get(1).get("reason"));
        // move the third run an hour later: listed at its new time, marked moved
        Instant third = Instant.parse((String) runs.get(2).get("at"));
        cr.changeScheduleRun(admin, sid, Map.of("change", "move", "at", third.toString(), "to", third.plus(1, ChronoUnit.HOURS).toString()), null);
        runs = items(admin, range(3, "q", "daily nine"));
        assertEquals("moved", runs.get(2).get("mark"));
        assertEquals(third.toString(), runs.get(2).get("moved_from"));
        assertEquals(third.plus(1, ChronoUnit.HOURS).toString(), runs.get(2).get("at"));
        // the mark filter
        assertEquals(1, items(admin, range(3, "q", "daily nine", "mark", "holiday")).size());
        cr.deleteSchedule(admin, sid, null);
    }

    @Test void missedTimesAreApartAndWorkflowWaitsComeOnRequest() {
        String sid = schedule("Late one", "Ops/Often.flow.json", Map.of("kind", "daily", "at_time", "10:00"));
        cr.setScheduleEnabled(admin, sid, true, null);
        db.update("UPDATE schedules SET next_run = ? WHERE id = ?", ControlRoom.now().minus(1, ChronoUnit.HOURS), sid);
        Map<String, Object> out = new UpcomingRuns(cr).list(admin, Map.of("q", "late one"));
        assertTrue(((List<?>) out.get("missed")).stream().anyMatch(m -> sid.equals(((Map<?, ?>) m).get("schedule_id"))), "a passed time is missed");
        assertTrue(((List<?>) out.get("items")).stream().allMatch(m -> Instant.parse((String) ((Map<?, ?>) m).get("at")).isAfter(ControlRoom.now().minusSeconds(5))), "nothing in the past is upcoming");
        cr.deleteSchedule(admin, sid, null);

        db.update("INSERT INTO workflow_runs (id, path, version, status, stage, data, history, started_by, created, updated, wake_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                "wf_up1", "Fin/Pay.process.json", 1, "waiting", "wait-a-day", "{}", "[]", "admin", ControlRoom.now(), ControlRoom.now(), day.plus(2, ChronoUnit.HOURS));
        assertTrue(items(admin, range(1)).stream().noneMatch(r -> "workflow".equals(r.get("source"))), "only on request");
        List<Map<String, Object>> withWaits = items(admin, range(1, "waits", "1", "source", "workflow"));
        assertEquals(1, withWaits.size());
        assertEquals("wf_up1", withWaits.get(0).get("workflow_run_id"));
        assertEquals("wait-a-day", withWaits.get(0).get("stage"));
        db.update("DELETE FROM workflow_runs WHERE id = ?", "wf_up1");
    }

    @Test void onlySchedulesAndWaitsOfFoldersThePersonMaySee() {
        String fin = schedule("Fin hourly", "Fin/Pay.flow.json", Map.of("kind", "every", "every_minutes", 60));
        String ops = schedule("Ops hourly", "Ops/Often.flow.json", Map.of("kind", "every", "every_minutes", 60));
        db.update("INSERT INTO workflow_runs (id, path, version, status, stage, data, history, started_by, created, updated, wake_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                "wf_up2", "Fin/Pay.process.json", 1, "waiting", "w", "{}", "[]", "admin", ControlRoom.now(), ControlRoom.now(), day.plus(3, ChronoUnit.HOURS));
        ControlRoom.User jane = RepositoryLifecycleTest.person(cr, admin, "up-jane", "bot_creator");
        cr.folders.setPermissions(admin, "Fin", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
        try {
            List<Map<String, Object>> hers = items(jane, range(1, "waits", "1"));
            assertTrue(hers.stream().noneMatch(r -> fin.equals(r.get("schedule_id")) || "wf_up2".equals(r.get("workflow_run_id"))), "Fin is hidden from her");
            assertEquals(24, hers.stream().filter(r -> ops.equals(r.get("schedule_id"))).count());
            assertTrue(items(admin, range(1, "waits", "1")).stream().anyMatch(r -> fin.equals(r.get("schedule_id"))));
            ControlRoom.User nobody = new ControlRoom.User("nobody", "nobody", "nobody", "nobody", false);
            assertThrows(OoaException.class, () -> new UpcomingRuns(cr).list(nobody, Map.of()));
        } finally {
            cr.folders.setPermissions(admin, "Fin", List.of(), null);
            db.update("DELETE FROM workflow_runs WHERE id = ?", "wf_up2");
            cr.deleteSchedule(admin, fin, null);
            cr.deleteSchedule(admin, ops, null);
        }
    }
}
