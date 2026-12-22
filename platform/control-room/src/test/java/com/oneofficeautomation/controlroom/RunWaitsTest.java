package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.repository.Lifecycle;
import com.oneofficeautomation.controlroom.runs.RunWaits;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** G36: suspended runs in One CommandCenter: waits, the callback URL, the clock that resumes, cancel, resume now, the upgrade. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RunWaitsTest {
    Db db; ControlRoom cr; ControlRoom.User admin;
    Map<String, Object> dev;
    static final String BOT = "Long/Approve.flow.json";

    @SuppressWarnings("unchecked")
    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-waits");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        Map<String, Object> flow = (Map<String, Object>) JsonLite.parse("""
            {"kind":"TaskBot","id":"approve","name":"approve","description":"t","variables":[
              {"name":"invoice","type":"String","direction":"input"},{"name":"note","type":"String","direction":"in_out","default":""}],
             "steps":[{"id":"w","action":"core/log","args":{"message":"wait here"}}]}""");
        cr.checkin(admin, BOT, flow, "v1", true, null);
        cr.platform.updateSettings(admin, Map.of("public_url", "https://cc.example.com/"), null);
        Map<String, Object> r = cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "Long-PC", "long-pc", "Windows 11", "0.2.0", null);
        dev = cr.device((String) r.get("device_id"), (String) r.get("secret"));
    }
    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    String running() {
        String id = (String) cr.startRun("admin", "admin", BOT, (String) dev.get("id"), Map.of("invoice", "INV-1", "note", "first"), "manual", null).get("run_id");
        for (int i = 0; i < 50 && !"running".equals(status(id)); i++) assertNotNull(cr.claimNext(dev));   // resumed runs of other tests may be queued first
        assertEquals("running", status(id));
        return id;
    }
    Map<String, Object> suspend(String run, Map<String, Object> args) {
        Map<String, Object> a = new HashMap<>(args);
        a.put("step_id", "w");
        a.putIfAbsent("values", Map.of("note", "changed", "invoice", "INV-1"));
        return cr.runRequest(dev, run, "suspend", a);
    }
    void finishSuspended(String run) { cr.finish(dev, run, Map.of("status", "suspended", "error", Map.of("code", "RUN.SUSPENDED", "message", "x"))); }
    String status(String run) { return (String) db.one("SELECT status FROM runs WHERE id = ?", run).get("status"); }
    Map<String, Object> waitOf(String run) { return db.one("SELECT * FROM run_waits WHERE run_id = ? AND step_id IS NOT NULL", run); }
    /** Makes the clock's "now" later than the wait's time. */
    void due(String waitId) { db.update("UPDATE run_waits SET resume_at = ? WHERE id = ?", Instant.now().minusSeconds(1), waitId); }
    String token(String url) { return url.substring(url.lastIndexOf('/') + 1); }

    @Test @SuppressWarnings("unchecked")
    void aTimeWaitResumesTheSameVersionAtTheStepWithTheSavedValues() {
        String run = running();
        Map<String, Object> s = suspend(run, Map.of("kind", "time", "ref", "60"));
        assertNotNull(s.get("resume_at"));
        finishSuspended(run);
        assertEquals("suspended", status(run));
        assertEquals(0, cr.runWaits.tick(), "not due yet");
        // a newer production version must not be used by the resumed run
        int version = ((Number) db.one("SELECT version FROM runs WHERE id = ?", run).get("version")).intValue();
        cr.checkout(admin, BOT, null);
        cr.checkin(admin, BOT, (Map<String, Object>) cr.content(BOT, "production").get("flow"), "v2", true, null);
        due((String) s.get("wait_id"));
        assertEquals(1, cr.runWaits.tick());
        Map<String, Object> w = waitOf(run);
        assertEquals("resumed", w.get("status"));
        String next = (String) w.get("resumed_run_id");
        Map<String, Object> nr = db.one("SELECT * FROM runs WHERE id = ?", next);
        assertEquals("queued", nr.get("status"));
        assertEquals(version, ((Number) nr.get("version")).intValue(), "same version as the suspended run");
        assertNotEquals(version, ((Number) db.one("SELECT production_version FROM bots WHERE path = ?", BOT).get("production_version")).intValue());
        assertEquals("manual", nr.get("source"));
        Map<String, Object> inputs = (Map<String, Object>) JsonLite.parse((String) nr.get("inputs"));
        assertEquals("changed", inputs.get("note"), "an input changed before the wait keeps its new value");
        Map<String, Object> job = cr.claimNext(dev);
        assertEquals(next, job.get("run_id"));
        Map<String, Object> resume = (Map<String, Object>) job.get("resume");
        assertEquals("w", resume.get("step_id"));
        assertEquals("changed", ((Map<String, Object>) resume.get("values")).get("note"));
        assertEquals("time", ((Map<String, Object>) resume.get("answer")).get("resumed_by"));
        assertEquals(run, cr.run(admin, next, 0).get("resumed_from"), "the run's page shows where it came from");
        assertEquals(next, cr.run(admin, run, 0).get("resumed_as"));
        assertEquals(0, cr.runWaits.tick(), "resumed once");
        cr.finish(dev, next, Map.of("status", "success", "outputs", Map.of()));
        assertEquals("success", status(next));
        assertEquals(run, cr.runWaits.rootRun(next));
    }

    @Test @SuppressWarnings("unchecked")
    void aCallbackUrlResumesOnceWithItsBody() {
        String run = running();
        Map<String, Object> cb = cr.runRequest(dev, run, "create_callback", Map.of());
        String url = (String) cb.get("url");
        assertTrue(url.startsWith("https://cc.example.com/api/callbacks/"), url);
        String token = token(url);
        Map<String, Object> row = db.one("SELECT token_hash FROM run_waits WHERE id = ?", cb.get("callback_id"));
        assertNotEquals(token, row.get("token_hash"), "only the hash is kept");
        assertEquals(RunWaits.sha256(token), row.get("token_hash"));
        suspend(run, Map.of("kind", "callback", "ref", cb.get("callback_id"), "timeout_seconds", 3600));
        finishSuspended(run);
        assertEquals("CR.NOT_FOUND", assertThrows(OoaException.class, () -> cr.runWaits.callback(token + "x", new byte[0], null)).code());
        assertEquals("CR.NOT_FOUND", assertThrows(OoaException.class, () -> cr.runWaits.callback("../bad", new byte[0], null)).code());
        assertEquals("CR.TOO_LARGE", assertThrows(OoaException.class, () -> cr.runWaits.callback(token, new byte[RunWaits.MAX_CALLBACK_BODY + 1], null)).code());
        assertEquals("CR.BAD_JSON", assertThrows(OoaException.class, () -> cr.runWaits.callback(token, "{nope".getBytes(StandardCharsets.UTF_8), null)).code());
        assertEquals(true, cr.runWaits.callback(token, "{\"approved\":true,\"by\":\"erp\"}".getBytes(StandardCharsets.UTF_8), "203.0.113.9").get("accepted"));
        assertEquals("CR.CONFLICT", assertThrows(OoaException.class, () -> cr.runWaits.callback(token, "{}".getBytes(StandardCharsets.UTF_8), null)).code(), "once only");
        cr.runWaits.tick();
        Map<String, Object> w = waitOf(run);
        assertEquals("resumed", w.get("status"));
        Map<String, Object> answer = (Map<String, Object>) JsonLite.parse((String) w.get("payload"));
        assertEquals("callback", answer.get("resumed_by"));
        assertEquals(Map.of("approved", true, "by", "erp"), answer.get("result"));
        assertEquals(1, ((Number) db.one("SELECT COUNT(*) AS n FROM audit WHERE action = 'run.callback' AND object_id = ?", run).get("n")).intValue());
        assertTrue(cr.runWaits.list(admin, "all", 50).stream().anyMatch(x -> run.equals(x.get("run_id")) && x.get("ref") == null), "the console never sees the callback's id");
    }

    @Test void aCallBeforeTheRunSuspendsIsNotLostAndUnusedCallbacksEndWithTheirRun() {
        String run = running();
        Map<String, Object> cb = cr.runRequest(dev, run, "create_callback", Map.of());
        cr.runWaits.callback(token((String) cb.get("url")), "{\"early\":1}".getBytes(StandardCharsets.UTF_8), null);
        assertEquals(0, cr.runWaits.tick(), "the run is still running: nothing to resume yet");
        assertEquals(true, suspend(run, Map.of("kind", "callback", "ref", cb.get("callback_id"))).get("already"));
        finishSuspended(run);
        assertEquals(1, cr.runWaits.tick());
        String other = running();
        Map<String, Object> unused = cr.runRequest(dev, other, "create_callback", Map.of());
        cr.finish(dev, other, Map.of("status", "success"));
        assertEquals("cancelled", db.one("SELECT status FROM run_waits WHERE id = ?", unused.get("callback_id")).get("status"));
        assertEquals("CR.CONFLICT", assertThrows(OoaException.class, () -> cr.runWaits.callback(token((String) unused.get("url")), new byte[0], null)).code());
    }

    @Test @SuppressWarnings("unchecked")
    void taskQueueItemAndJobWaitsResumeWhenTheyEnd() {
        String run = running();
        String task = (String) cr.runRequest(dev, run, "create_task", Map.of("title", "Approve INV-1", "assignee", "role:admin", "data", Map.of("amount", 10))).get("task_id");
        suspend(run, Map.of("kind", "task", "ref", task));
        finishSuspended(run);
        assertEquals(0, cr.runWaits.tick());
        cr.tasks.complete(admin, task, "approved", null, "fine", null);
        assertEquals(1, cr.runWaits.tick());
        Map<String, Object> answer = (Map<String, Object>) JsonLite.parse((String) waitOf(run).get("payload"));
        assertEquals("approved", ((Map<String, Object>) answer.get("result")).get("outcome"));

        db.update("INSERT INTO queues (id, name, max_attempts, processing, created) VALUES (?,?,?,?,?)", "q_long", "Long items", 1, false, Instant.now());
        db.update("INSERT INTO queue_items (id, queue_id, data, status, priority, attempts, created, updated) VALUES ('item_long', 'q_long', '{}', 'new', 0, 0, ?, ?)", Instant.now(), Instant.now());
        String r2 = running();
        suspend(r2, Map.of("kind", "queue_item", "ref", "item_long"));
        finishSuspended(r2);
        assertEquals(0, cr.runWaits.tick());
        db.update("UPDATE queue_items SET status = 'success', result = '{\"ok\":true}' WHERE id = 'item_long'");
        assertEquals(1, cr.runWaits.tick());

        String target = running(), r3 = running();
        suspend(r3, Map.of("kind", "job", "ref", target));
        finishSuspended(r3);
        assertEquals(0, cr.runWaits.tick());
        cr.finish(dev, target, Map.of("status", "failed", "error", Map.of("code", "X", "message", "y")));
        assertEquals(1, cr.runWaits.tick());
        Map<String, Object> jobAnswer = (Map<String, Object>) JsonLite.parse((String) waitOf(r3).get("payload"));
        assertEquals("failed", ((Map<String, Object>) jobAnswer.get("result")).get("status"));
    }

    @Test @SuppressWarnings("unchecked")
    void aTimeoutResumesWithTimedOut() {
        String run = running();
        Map<String, Object> s = suspend(run, Map.of("kind", "time", "ref", "3600", "timeout_seconds", 5));
        finishSuspended(run);
        db.update("UPDATE run_waits SET timeout_at = ? WHERE id = ?", Instant.now().minusSeconds(1), s.get("wait_id"));
        assertEquals(1, cr.runWaits.tick());
        Map<String, Object> w = waitOf(run);
        assertEquals("timed_out", w.get("status"));
        Map<String, Object> answer = (Map<String, Object>) JsonLite.parse((String) w.get("payload"));
        assertEquals(true, answer.get("timed_out"));
        assertEquals("timeout", answer.get("resumed_by"));
    }

    @Test void aSuspendedEndWithoutAWaitFailsAndChecksRefuseBadWaits() {
        String run = running();
        finishSuspended(run);
        assertEquals("failed", status(run));
        assertTrue(String.valueOf(db.one("SELECT error FROM runs WHERE id = ?", run).get("error")).contains("LONGRUN.NOT_REGISTERED"));
        String r2 = running();
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> suspend(r2, Map.of("kind", "forever"))).code());
        assertEquals("CR.NOT_FOUND", assertThrows(OoaException.class, () -> suspend(r2, Map.of("kind", "task", "ref", "task_nope"))).code());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> suspend(r2, Map.of("kind", "time", "ref", "999999999"))).code());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> suspend(r2, Map.of("kind", "job", "ref", r2))).code(), "not for itself");
        assertEquals("LONGRUN.TOO_LARGE", assertThrows(OoaException.class, () -> suspend(r2, Map.of("kind", "time", "ref", "5", "values", Map.of("big", "x".repeat(RunWaits.MAX_VALUES))))).code());
        suspend(r2, Map.of("kind", "time", "ref", "5"));
        assertEquals("CR.CONFLICT", assertThrows(OoaException.class, () -> suspend(r2, Map.of("kind", "time", "ref", "5"))).code(), "suspended once");
    }

    @Test void stopCancelsTheWaitAndResumeNowStartsTheNextRun() {
        String run = running();
        Map<String, Object> s = suspend(run, Map.of("kind", "time", "ref", "3600"));
        finishSuspended(run);
        assertTrue(cr.runWaits.list(admin, null, 50).stream().anyMatch(w -> s.get("wait_id").equals(w.get("id"))), "listed as suspended");
        cr.control(admin, run, "stop", null);
        assertEquals("stopped", status(run));
        assertEquals("cancelled", waitOf(run).get("status"));
        assertEquals("CR.CONFLICT", assertThrows(OoaException.class, () -> cr.runWaits.resumeNow(admin, (String) s.get("wait_id"), null, null)).code());

        String r2 = running();
        Map<String, Object> s2 = suspend(r2, Map.of("kind", "time", "ref", "3600"));
        finishSuspended(r2);
        String next = (String) cr.runWaits.resumeNow(admin, (String) s2.get("wait_id"), Map.of("why", "month end"), "10.0.0.1").get("run_id");
        assertEquals("queued", status(next));
        assertTrue(String.valueOf(waitOf(r2).get("payload")).contains("\"admin\""));
        assertEquals(1, ((Number) db.one("SELECT COUNT(*) AS n FROM audit WHERE action = 'run.resume' AND object_id = ? AND actor = 'admin'", next).get("n")).intValue());
        assertEquals(1, ((Number) db.one("SELECT COUNT(*) AS n FROM audit WHERE action = 'run.wait_cancel' AND object_id = ?", run).get("n")).intValue());
    }

    /** Phase 3.7: a run waiting for a task shows in In progress as waiting for a person; others waiting stay only in Suspended. */
    @Test @SuppressWarnings("unchecked")
    void runsWaitingForAPersonShowInProgressWithWhatTheyWaitFor() {
        String person = running();
        String task = (String) cr.runRequest(dev, person, "create_task", Map.of("title", "Approve INV-9", "assignee", "role:admin")).get("task_id");
        suspend(person, Map.of("kind", "task", "ref", task));
        finishSuspended(person);
        String timed = running();
        suspend(timed, Map.of("kind", "time", "ref", "3600"));
        finishSuspended(timed);
        java.util.function.Function<Map<String, String>, List<Map<String, Object>>> page = q -> (List<Map<String, Object>>) cr.runsPage(admin, q).get("runs");
        java.util.function.Function<List<Map<String, Object>>, Set<Object>> ids = l -> new HashSet<>(l.stream().map(r -> r.get("id")).toList());

        Set<Object> progress = ids.apply(page.apply(Map.of("filter", "progress", "limit", "500")));
        assertTrue(progress.contains(person), "a run waiting for a person is in progress");
        assertFalse(progress.contains(timed), "a run waiting for a time goes on by itself: Suspended only");
        assertFalse(ids.apply(page.apply(Map.of("filter", "active", "limit", "500"))).contains(person), "filter=active keeps its meaning");
        Map<String, Object> only = cr.runsPage(admin, Map.of("filter", "progress", "status", "waiting_person", "limit", "500"));
        assertTrue(ids.apply((List<Map<String, Object>>) only.get("runs")).contains(person));
        assertFalse(ids.apply((List<Map<String, Object>>) only.get("runs")).contains(timed));
        assertEquals(((List<?>) only.get("runs")).size(), ((Number) only.get("total")).intValue(), "the count uses the same rule");
        assertTrue(ids.apply(page.apply(Map.of("filter", "progress", "status", "running,waiting_person", "limit", "500"))).contains(person), "with other statuses too");

        // every suspended run on the page carries what it waits for, read for the page at once
        List<Map<String, Object>> suspended = page.apply(Map.of("filter", "suspended", "limit", "500"));
        Map<String, Object> p = suspended.stream().filter(r -> person.equals(r.get("id"))).findFirst().orElseThrow();
        assertEquals(Map.of("kind", "task", "ref", task), p.get("waiting_for"));
        Map<String, Object> t = suspended.stream().filter(r -> timed.equals(r.get("id"))).findFirst().orElseThrow();
        assertEquals("time", ((Map<String, Object>) t.get("waiting_for")).get("kind"));
        for (Map<String, Object> r : suspended)   // a run whose wait is over (resumed as a new run) keeps its status and waits for nothing
            assertEquals(db.one("SELECT id FROM run_waits WHERE run_id = ? AND status = 'waiting' AND step_id IS NOT NULL", r.get("id")) != null, r.get("waiting_for") != null, String.valueOf(r));
        assertNull(page.apply(Map.of("filter", "progress", "status", "running", "limit", "500")).stream().filter(r -> "running".equals(r.get("status"))).findFirst()
            .map(r -> r.get("waiting_for")).orElse(null), "running runs carry no wait");
        cr.control(admin, person, "stop", null);
        cr.control(admin, timed, "stop", null);
        assertFalse(ids.apply(page.apply(Map.of("filter", "progress", "limit", "500"))).contains(person), "stopped: no longer waiting");
    }

    /**
     * Phase 3.6: each Home figure counts what the list it opens shows: runs waiting for a person, and failed or
     * succeeded runs by when they ended (a run asked for two days ago that failed an hour ago is in the last 24 hours).
     */
    @Test @SuppressWarnings("unchecked")
    void homeFiguresMatchTheListsTheyOpen() {
        String person = running();
        String task = (String) cr.runRequest(dev, person, "create_task", Map.of("title", "Approve INV-10", "assignee", "role:admin")).get("task_id");
        suspend(person, Map.of("kind", "task", "ref", task));
        finishSuspended(person);
        String late = running();
        cr.finish(dev, late, Map.of("status", "failed", "error", Map.of("code", "X.FAILED", "message", "x")));
        db.update("UPDATE runs SET created = ?, finished = ? WHERE id = ?", Instant.now().minusSeconds(2 * 86_400), Instant.now().minusSeconds(3600), late);
        String old = running();
        cr.finish(dev, old, Map.of("status", "success"));
        db.update("UPDATE runs SET created = ?, finished = ? WHERE id = ?", Instant.now().minusSeconds(3 * 86_400), Instant.now().minusSeconds(2 * 86_400), old);
        // the runs were counted in the figures when they ended (monitor review X1); moved back in time by hand, they are counted again
        cr.figures.rollup.recount(Instant.now().minusSeconds(4 * 86_400), Instant.now().plusSeconds(60));

        Map<String, Object> d = cr.dashboard(admin, null);
        String since = Instant.now().minusSeconds(86_400).toString();
        java.util.function.Function<Map<String, String>, Map<String, Object>> list = q -> cr.runsPage(admin, q);
        java.util.function.Function<Map<String, Object>, Set<Object>> ids = m -> new HashSet<>(((List<Map<String, Object>>) m.get("runs")).stream().map(r -> r.get("id")).toList());
        Map<String, Object> failed = list.apply(Map.of("filter", "history", "status", "failed", "from", since, "limit", "500"));
        assertTrue(ids.apply(failed).contains(late), "ended in the last 24 hours, though asked for before");
        assertEquals(((Number) d.get("failed_24h")).longValue(), ((Number) failed.get("total")).longValue(), "Failed: the figure and its list");
        Map<String, Object> succeeded = list.apply(Map.of("filter", "history", "status", "success", "from", since, "limit", "500"));
        assertFalse(ids.apply(succeeded).contains(old), "ended two days ago");
        assertEquals(((Number) d.get("success_24h")).longValue(), ((Number) succeeded.get("total")).longValue(), "Succeeded: the figure and its list");
        Map<String, Object> waiting = list.apply(Map.of("filter", "progress", "status", "waiting_person", "limit", "500"));
        assertTrue(ids.apply(waiting).contains(person));
        assertEquals(((Number) d.get("waiting_person")).longValue(), ((Number) waiting.get("total")).longValue(), "Waiting for a person: the figure and its list");
        // In progress and Suspended still go by when a run was asked for
        assertFalse(ids.apply(list.apply(Map.of("filter", "suspended", "from", Instant.now().plusSeconds(60).toString(), "limit", "500"))).contains(person));
        cr.control(admin, person, "stop", null);
        assertEquals(((Number) cr.dashboard(admin, null).get("waiting_person")).longValue(),
            ((Number) list.apply(Map.of("filter", "progress", "status", "waiting_person", "limit", "500")).get("total")).longValue());
    }

    @Test void aDatabaseAt36GetsTheWaitsTable() throws Exception {
        try (Db old = SchemaUpgradeTest.fresh()) {
            SchemaUpgradeTest.upTo(old, 36);
            assertFalse(SchemaUpgradeTest.has(old, "SELECT 1 FROM run_waits WHERE 1 = 0"));
            old.migrate();
            assertEquals(Db.LATEST, old.schemaVersion());
            assertTrue(SchemaUpgradeTest.has(old, "SELECT id, run_id, bot_path, version, step_id, saved_values, kind, ref, token_hash, resume_at, timeout_at, status, "
                + "resumed_run_id, payload, created, created_by, run_as, device_id, pool_id, finished FROM run_waits WHERE 1 = 0"));
            assertTrue(Db.ddl("CREATE UNIQUE INDEX run_waits_token ON run_waits (token_hash) WHERE token_hash IS NOT NULL", true).contains("WHERE"), "SQL Server keeps the filter");
        }
    }

    @Test @SuppressWarnings("unchecked")
    void aRunThatSuspendsAndResumesIsOneRunInTheList() {
        // RU-063: a run that suspends twice is listed once, as its latest part, which names where the chain started
        String first = running();
        Map<String, Object> s1 = suspend(first, Map.of("kind", "time", "ref", "60"));
        finishSuspended(first);
        due((String) s1.get("wait_id"));
        assertEquals(1, cr.runWaits.tick());
        String second = (String) waitOf(first).get("resumed_run_id");
        Map<String, Object> job = null;
        for (int i = 0; i < 50 && !second.equals(job == null ? null : job.get("run_id")); i++) job = cr.claimNext(dev);
        assertEquals(second, job.get("run_id"));
        Map<String, Object> s2 = suspend(second, Map.of("kind", "time", "ref", "60"));
        finishSuspended(second);
        due((String) s2.get("wait_id"));
        assertEquals(1, cr.runWaits.tick());
        String third = (String) waitOf(second).get("resumed_run_id");
        java.util.function.Function<Map<String, String>, List<Map<String, Object>>> page = q -> (List<Map<String, Object>>) cr.runsPage(admin, q).get("runs");
        List<String> ids = page.apply(Map.of("limit", "500")).stream().map(r -> (String) r.get("id")).toList();
        assertTrue(ids.contains(third), "the latest part is listed");
        assertFalse(ids.contains(first) || ids.contains(second), "the parts that were carried on are not listed again");
        Map<String, Object> row = page.apply(Map.of("limit", "500")).stream().filter(r -> third.equals(r.get("id"))).findFirst().orElseThrow();
        assertEquals(second, row.get("resumed_from"));
        assertEquals(first, row.get("first_run"));
        assertFalse(page.apply(Map.of("filter", "suspended", "limit", "500")).stream().anyMatch(r -> first.equals(r.get("id")) || second.equals(r.get("id"))));
        List<String> all = page.apply(Map.of("limit", "500", "resumed", "show")).stream().map(r -> (String) r.get("id")).toList();
        assertTrue(all.containsAll(List.of(first, second, third)), "resumed=show lists every part");
        assertFalse(cr.runs(admin, "suspended", 500).stream().anyMatch(r -> first.equals(r.get("id"))));
    }
}
