package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.function.Executable;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The end-to-end check of the Run pages (23 Dec 2026): one test per defect it found. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RunEndToEndFixesTest {
    static final String WORK = "Ops/Work.flow.json", PAY = "Ops/Pay.flow.json", HIDDEN = "Secret/Pay.flow.json";
    Db db; ControlRoom cr; ControlRoomServer server; ControlRoom.User admin, lim; String device, pool;

    static String code(Executable e) { return assertThrows(OoaException.class, e).code(); }

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-run-e2e");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        server = new ControlRoomServer(cr, "127.0.0.1", 0);
        server.start();
        admin = RepositoryLifecycleTest.boot(cr);
        for (String p : List.of(WORK, PAY, HIDDEN)) cr.checkin(admin, p, KernelTestKit.flow(p.replaceAll("^.*/|\\.flow\\.json$", "") + (p.equals(HIDDEN) ? " hidden" : "")), "v1", true, null);
        device = (String) cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "Alpha", "alpha", "Windows 11", "0.2.0", null).get("device_id");
        pool = (String) cr.platform.savePool(admin, null, "e2e pool", "", List.of(device), null).get("id");
        lim = RepositoryLifecycleTest.person(cr, admin, "lim", "bot_creator");
        cr.folders.setPermissions(admin, "Secret", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); server.stop(); db.close(); }

    long n(String table, String name) { return cr.count("SELECT COUNT(*) AS n FROM " + (table.equals("schedules") ? "schedules" : table.equals("queues") ? "queues" : table.equals("triggers") ? "triggers" : "device_pools") + " WHERE name = ?", name); }

    Map<String, Object> schedule(Object... more) {
        Map<String, Object> s = new HashMap<>(Map.of("name", "S " + UUID.randomUUID(), "bot_path", WORK, "device_id", device, "kind", "every", "every_minutes", 60, "time_zone", "UTC"));
        for (int i = 0; i < more.length; i += 2) s.put((String) more[i], more[i + 1]);
        return s;
    }

    @Test void workIsHandedOnlyToSomeoneThePersonMayRunAs() {
        String sid = (String) cr.createSchedule(lim, schedule(), null).get("id");
        assertEquals("CR.FORBIDDEN", code(() -> cr.updateSchedule(lim, sid, Map.of("owner", "admin"), null)));
        cr.bulkSchedules(lim, new HashMap<>(Map.of("ids", List.of(sid), "action", "owner", "owner", "admin")), null);
        assertEquals("lim", db.one("SELECT created_by FROM schedules WHERE id = ?", sid).get("created_by"), "nor for several at once");
        String tid = (String) cr.createTrigger(lim, new HashMap<>(Map.of("name", "Hook", "kind", "webhook", "bot_path", WORK, "device_id", device)), null).get("id");
        assertEquals("CR.FORBIDDEN", code(() -> cr.updateTrigger(lim, tid, Map.of("owner", "admin"), null)));
        cr.bulkTriggers(lim, new HashMap<>(Map.of("ids", List.of(tid), "action", "owner", "owner", "admin")), null);
        assertEquals("lim", db.one("SELECT created_by FROM triggers WHERE id = ?", tid).get("created_by"));
        cr.updateSchedule(lim, sid, Map.of("owner", "lim", "name", "Same owner"), null);   // the form sends the owner back unchanged
        String theirs = (String) cr.createSchedule(admin, schedule(), null).get("id");
        assertEquals("CR.FORBIDDEN", code(() -> cr.updateSchedule(lim, theirs, Map.of("bot_path", PAY), null)), "another agent would run as the administrator");
        cr.runAsGrants.grant(admin, "admin", "user:lim", null);
        try { cr.updateSchedule(lim, sid, Map.of("owner", "admin"), null); } finally { cr.runAsGrants.revoke(admin, "admin", "user:lim", null); }
        assertEquals("admin", db.one("SELECT created_by FROM schedules WHERE id = ?", sid).get("created_by"), "with the grant it goes over");
    }

    @Test void stoppingAQueuedRunEndsItsWorkItemToo() {
        String qid = (String) cr.platform.saveQueue(admin, null, new HashMap<>(Map.of("name", "Stops", "bot_path", WORK, "pool_id", pool, "max_attempts", 1)), null).get("id");
        String item = (String) ((List<?>) cr.platform.addItems(admin, qid, new ArrayList<>(List.of(Map.of("_reference", "X1"))), null).get("ids")).get(0);
        String run = (String) cr.startRun("admin", admin.role(), WORK, device, Map.of(), "queue:" + qid, null).get("run_id");
        db.update("UPDATE runs SET queue_item_id = ? WHERE id = ?", item, run);
        db.update("UPDATE queue_items SET status = 'in_progress', run_id = ?, attempts = 1 WHERE id = ?", run, item);
        cr.control(admin, run, "stop", null);
        assertEquals("stopped", db.one("SELECT status FROM runs WHERE id = ?", run).get("status"));
        assertEquals("failed", db.one("SELECT status FROM queue_items WHERE id = ?", item).get("status"), "as when a running run is stopped");
        assertEquals("CR.CONFLICT", code(() -> cr.control(admin, run, "stop", null)), "an ended run has nothing to stop");
    }

    @Test void aRefusedFormSavesNothing() {
        for (Object[] bad : new Object[][] {{"priority", 99}, {"overlap", "start"}, {"calendar_action", "x"}, {"missed_grace_minutes", 9999}, {"start_retry_minutes", -1}, {"inputs", "abc"}, {"window_from", "08:00", "window_to", "08:00"}}) {
            Map<String, Object> s = schedule("name", "Refused schedule");
            for (int i = 0; i < bad.length; i += 2) s.put((String) bad[i], bad[i + 1]);
            code(() -> cr.createSchedule(admin, s, null));
            assertEquals(0, n("schedules", "Refused schedule"), String.valueOf(bad[0]));
        }
        assertEquals("CR.BAD_INPUT", code(() -> cr.createSchedule(admin, schedule("name", "  "), null)));
        assertEquals("CR.BAD_INPUT", code(() -> cr.createSchedule(admin, schedule("name", null), null)));
        String sid = (String) cr.createSchedule(admin, schedule("name", "Kept schedule"), null).get("id");
        code(() -> cr.updateSchedule(admin, sid, Map.of("name", "Half saved", "priority", 99), null));
        assertEquals("Kept schedule", db.one("SELECT name FROM schedules WHERE id = ?", sid).get("name"));

        code(() -> cr.platform.saveQueue(admin, null, new HashMap<>(Map.of("name", "Refused queue", "max_runners", -1)), null));
        for (Map<String, Object> b : List.<Map<String, Object>>of(Map.of("sla_minutes", -5), Map.of("sla_minutes", "x"), Map.of("max_attempts", "x"), Map.of("max_attempts", 11))) {
            Map<String, Object> q = new HashMap<>(b); q.put("name", "Refused queue");
            assertEquals("CR.BAD_INPUT", code(() -> cr.platform.saveQueue(admin, null, q, null)), b.toString());
        }
        assertEquals(0, n("queues", "Refused queue"));
        code(() -> cr.platform.savePool(admin, null, Map.of("name", "Refused pool", "when_none", "x"), null));
        assertEquals(0, n("device_pools", "Refused pool"));
        Map<String, Object> hook = new HashMap<>(Map.of("name", "Refused trigger", "kind", "webhook", "bot_path", WORK, "device_id", device, "max_running", 5000));
        code(() -> cr.createTrigger(admin, hook, null));
        assertEquals(0, n("triggers", "Refused trigger"));
    }

    @Test void whatIsSavedIsAudited() {
        String sid = (String) cr.createSchedule(admin, schedule("name", "Audited"), null).get("id");
        cr.updateSchedule(admin, sid, Map.of("name", "Audited 2", "enabled", false), null);
        List<String> actions = db.query("SELECT action FROM audit WHERE object_id = ? ORDER BY seq", sid).stream().map(r -> (String) r.get("action")).toList();
        assertTrue(actions.containsAll(List.of("schedule.create", "schedule.update")), actions.toString());
        assertEquals(Boolean.TRUE, cr.audit.verify().get("valid"), "and the chain is whole");
    }

    @Test void savingAtTheSameTimeNeverWaitsForEver() {
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(60), () -> {
            List<Thread> all = new ArrayList<>();
            List<Throwable> failed = Collections.synchronizedList(new ArrayList<>());
            for (int t = 0; t < 4; t++) all.add(Thread.ofPlatform().start(() -> {
                try { for (int i = 0; i < 15; i++) { String id = (String) cr.createSchedule(admin, schedule(), null).get("id"); cr.updateSchedule(admin, id, Map.of("name", "N " + i, "kind", "every", "every_minutes", 30, "time_zone", "UTC", "enabled", false), null); } }
                catch (Throwable e) { failed.add(e); }
            }));
            for (Thread t : all) t.join();
            assertEquals(List.of(), failed);
        });
        assertEquals(Boolean.TRUE, cr.audit.verify().get("valid"));
    }

    @Test void onlyPeopleWhoManagePoolsJumpTheQueue() {
        assertEquals(5, cr.runPriority(lim, 5));
        assertEquals("CR.FORBIDDEN", code(() -> cr.runPriority(lim, 9)));
        assertEquals(10, cr.runPriority(admin, 10));
        assertEquals("CR.BAD_INPUT", code(() -> cr.runPriority(admin, 9999)));
        assertEquals("CR.BAD_INPUT", code(() -> cr.runPriority(admin, "high")));
    }

    @Test void refusedStartsAndStopsOfAHiddenAgentAreAuditedAndDoNotNameIt() {
        assertEquals("CR.FORBIDDEN", code(() -> cr.startRun("lim", lim.role(), HIDDEN, device, Map.of(), "manual", "10.0.0.1")));
        assertNotNull(db.one("SELECT seq FROM audit WHERE actor = 'lim' AND action = 'run.start' AND result = 'denied'"));
        String run = (String) cr.startRun("admin", admin.role(), HIDDEN, device, Map.of(), "manual", null).get("run_id");
        OoaException e = assertThrows(OoaException.class, () -> cr.control(lim, run, "stop", null));
        assertEquals("CR.NOT_FOUND", e.code());
        assertFalse(e.getMessage().contains("Secret"));
        assertNotNull(db.one("SELECT seq FROM audit WHERE actor = 'lim' AND action = 'run.stop' AND result = 'denied'"));
        assertEquals("queued", db.one("SELECT status FROM runs WHERE id = ?", run).get("status"));
    }

    @Test void searchTakesPercentAndUnderscoreAsWritten() {
        cr.startRun("admin", admin.role(), WORK, device, Map.of(), "manual", null);
        assertEquals(0, ((List<?>) cr.runsPage(admin, new HashMap<>(Map.of("q", "%"))).get("runs")).size());
        assertFalse(((List<?>) cr.runsPage(admin, new HashMap<>(Map.of("q", "WORK"))).get("runs")).isEmpty());
    }

    @Test void tasksAndDelegationsNeedSomeoneWhoExists() {
        Map<String, Object> run = Map.of("id", "run_none", "bot_path", WORK);
        assertEquals("CR.NOT_FOUND", code(() -> cr.runWaits.createTask(run, new HashMap<>(Map.of("title", "T", "assignee", "user:nobody")), "agent")));
        assertEquals("CR.NOT_FOUND", code(() -> cr.tasks.delegate(admin, Map.of("to", "role:zz", "starts", "2026-12-23", "ends", "2026-12-24"), null)));
    }

    @Test void databaseWordsStayInTheServerLog() {
        cr.platform.saveQueue(admin, null, new HashMap<>(Map.of("name", "Twice")), null);
        OoaException e = assertThrows(OoaException.class, () -> cr.platform.saveQueue(admin, null, new HashMap<>(Map.of("name", "Twice")), null));
        assertEquals("There is already a work queue named Twice", e.getMessage());
        assertEquals("There is already a runner pool named e2e pool", assertThrows(OoaException.class, () -> cr.platform.savePool(admin, null, "e2e pool", "", List.of(), null)).getMessage());
        OoaException dup = assertThrows(OoaException.class, () -> db.update("INSERT INTO queues (id, name, max_attempts, processing, created) VALUES (?,?,?,?,?)", "q_dup", "Twice", 1, false, Instant.now()));
        assertEquals("Something with the same name or id already exists", dup.getMessage());
        OoaException longText = assertThrows(OoaException.class, () -> db.update("UPDATE queues SET name = ? WHERE name = ?", "x".repeat(500), "Twice"));
        assertEquals("CR.BAD_INPUT", longText.code());
    }

    @Test void valuesOfTheWrongKindAreTheCallersToCorrect() throws Exception {
        String token = (String) cr.login("admin", "Admin-Passw0rd-2026", null).get("token");
        String qid = (String) cr.platform.saveQueue(admin, null, new HashMap<>(Map.of("name", "Kinds")), null).get("id");
        String run = (String) cr.startRun("admin", admin.role(), WORK, device, Map.of(), "manual", null).get("run_id");
        for (String[] r : new String[][] {{"POST", "runs", "{\"bot_path\":5}"}, {"POST", "runs", "{\"bot_path\":\"" + WORK + "\",\"device_id\":\"" + device + "\",\"inputs\":[1]}"}, {"GET", "runs/" + run + "?after=abc", ""},
                {"POST", "queues/" + qid + "/items", "{\"items\":\"x\"}"}, {"POST", "queues/" + qid + "/items", "{\"items\":[{\"a\":1,\"_priority\":\"high\"}]}"}, {"POST", "tasks/bulk", "{\"ids\":\"x\",\"action\":\"claim\"}"},
                {"POST", "devices/registration-key", "{\"hours\":\"x\"}"}, {"POST", "devices/registration-key", "{\"hours\":-4}"}, {"POST", "pools", "{\"name\":5}"}, {"PUT", "locks/definitions", "{\"name\":\"L\",\"capacity\":\"x\"}"}}) {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/api/" + r[1])).header("Authorization", "Bearer " + token).header("Content-Type", "application/json");
            HttpResponse<String> a = HttpClient.newHttpClient().send(b.method(r[0], r[2].isEmpty() ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(r[2])).build(), HttpResponse.BodyHandlers.ofString());
            assertTrue(a.statusCode() >= 400 && a.statusCode() < 500, r[0] + " " + r[1] + " " + r[2] + ": " + a.statusCode() + " " + a.body());
        }
        HttpResponse<String> day = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/api/schedules/timeline?from=2026-12-23&days=1")).header("Authorization", "Bearer " + token).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, day.statusCode(), "a plain day is a time too");
    }
}
