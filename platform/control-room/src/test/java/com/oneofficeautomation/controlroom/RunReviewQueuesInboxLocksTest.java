package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.function.Executable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Run review, batch 3 (21 Dec 2026): work queues (Q7 action on every match, Q8 sort and filters, Q9 item history,
 * Q10 runners per queue, share, hours, deadlines), the inbox (Q18 forward and delegation, Q19 several at once, Q20
 * priority, at risk, search, Q21 timeline) and environment locks (R26 waiters, R27 left-behind locks, R28 catalogue
 * and release with a reason, R29 counted locks with definitions).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RunReviewQueuesInboxLocksTest {
    Db db; ControlRoom cr; ControlRoom.User admin; Map<String, Object> dev, dev2;

    static String code(Executable e) { return assertThrows(OoaException.class, e).code(); }

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-run-review-3");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        cr.checkin(admin, "Ops/Work.flow.json", KernelTestKit.flow("Work"), "v1", true, null);
        dev = runner("Q-PC1");
        dev2 = runner("Q-PC2");
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    Map<String, Object> runner(String name) {
        Map<String, Object> r = cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), name, name.toLowerCase(), "Windows 11", "0.2.0", null);
        return cr.device((String) r.get("device_id"), (String) r.get("secret"));
    }

    String queue(Map<String, Object> extra) {
        Map<String, Object> q = new HashMap<>(Map.of("name", "Q " + UUID.randomUUID(), "bot_path", "Ops/Work.flow.json", "max_attempts", 2));
        q.putAll(extra);
        return (String) cr.platform.saveQueue(admin, null, q, null).get("id");
    }

    List<String> add(String qid, List<Map<String, Object>> items) {
        @SuppressWarnings("unchecked") List<String> ids = (List<String>) cr.platform.addItems(admin, qid, new ArrayList<>(items), null).get("ids");
        return ids;
    }

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> items(String qid, Map<String, String> f) { return (List<Map<String, Object>>) cr.platform.items(admin, qid, new HashMap<>(f), 100, 0).get("items"); }

    @Test void itemsSortFilterAndChangeAllThatMatch() {
        String qid = queue(Map.of("sla_minutes", 60));
        List<String> ids = add(qid, List.of(Map.of("_reference", "A", "_priority", 1, "amount", 10, "kind", "paid"), Map.of("_reference", "B", "_priority", 5, "amount", 20, "kind", "open"),
                Map.of("_reference", "C", "_priority", 3, "amount", 30, "kind", "paid")));
        assertEquals(List.of("B", "C", "A"), items(qid, Map.of("sort", "-priority")).stream().map(i -> i.get("reference")).toList());
        assertEquals(List.of("A", "C", "B"), items(qid, Map.of("sort", "priority")).stream().map(i -> i.get("reference")).toList());
        assertEquals(List.of("A", "C"), items(qid, Map.of("f.kind", "paid", "sort", "reference")).stream().map(i -> i.get("reference")).toList(), "a data field");
        assertEquals(List.of("B"), items(qid, Map.of("f.amount", "20")).stream().map(i -> i.get("reference")).toList(), "a number field");
        // overdue: older than the queue's 60 minutes
        db.update("UPDATE queue_items SET created = ? WHERE id = ?", ControlRoom.now().minus(Duration.ofMinutes(90)), ids.get(0));
        db.update("UPDATE queue_items SET created = ? WHERE id = ?", ControlRoom.now().minus(Duration.ofMinutes(50)), ids.get(1));
        assertEquals(List.of("A"), items(qid, Map.of("sla", "overdue")).stream().map(i -> i.get("reference")).toList());
        assertEquals(List.of("B"), items(qid, Map.of("sla", "at_risk")).stream().map(i -> i.get("reference")).toList());
        // Q7: defer every "paid" item: one audit record with the filter, a history line on each item
        db.update("UPDATE queue_items SET status = 'failed' WHERE queue_id = ?", qid);
        Map<String, Object> r = cr.platform.updateMatching(admin, qid, Map.of("f.kind", "paid"), "retry", null, null);
        assertEquals(2, r.get("matched")); assertEquals(2, r.get("changed"));
        assertEquals("failed", db.one("SELECT status FROM queue_items WHERE id = ?", ids.get(1)).get("status"), "B did not match");
        assertNotNull(db.one("SELECT seq FROM audit WHERE action = 'queue.items_retry_matching' AND object_id = ?", qid));
        assertEquals("admin", db.one("SELECT updated_by FROM queue_items WHERE id = ?", ids.get(0)).get("updated_by"));
        // Q9: history: the retry by admin, and an attempt (a run of the item)
        db.update("INSERT INTO runs (id, bot_path, version, device_id, status, inputs, requested_by, source, created, cancel_requested, pause_requested, queue_item_id, error) "
                + "VALUES ('run-h1', 'Ops/Work.flow.json', 1, ?, 'failed', '{}', 'admin', ?, ?, FALSE, FALSE, ?, ?)", dev.get("id"), "queue:" + qid, ControlRoom.now().minusSeconds(60), ids.get(0),
                "{\"code\":\"EXCEL.NOT_FOUND\",\"message\":\"x\"}");
        List<Map<String, Object>> h = cr.platform.itemHistory(admin, qid, ids.get(0));
        assertEquals("retried", h.get(0).get("action"));
        assertEquals("admin", h.get(0).get("actor"));
        assertEquals("attempt", h.get(1).get("kind"));
        assertEquals("EXCEL.NOT_FOUND", h.get(1).get("error"));
        assertEquals("Q-PC1", h.get(1).get("runner"));
    }

    @Test void encryptedQueuesRefuseFieldFiltersAndBadSortsAreIgnored() {
        String qid = queue(Map.of("encrypt_data", true));
        add(qid, List.of(Map.of("_reference", "S1", "secret", "x")));
        assertEquals("CR.BAD_INPUT", code(() -> items(qid, Map.of("f.secret", "x"))));
        assertEquals(1, items(qid, Map.of("sort", "data; DROP TABLE runs")).size(), "an unknown sort is newest first");
        assertEquals("CR.BAD_INPUT", code(() -> items(qid, Map.of("f.bad name", "x"))));
    }

    @Test void queuesTakeTurnsKeepToTheirRunnersAndHoursAndDeadlinesGoFirst() {
        String pool = (String) cr.platform.savePool(admin, null, "Q pool", "", List.of(dev.get("id"), dev2.get("id")), null).get("id");
        String a = queue(Map.of("pool_id", pool, "max_runners", 1)), b = queue(Map.of("pool_id", pool));
        add(a, List.of(Map.of("_reference", "a1"), Map.of("_reference", "a2")));
        add(b, List.of(Map.of("_reference", "b1"), Map.of("_reference", "b2", "_deadline", ControlRoom.now().plus(Duration.ofMinutes(10)).toString())));
        cr.platform.setProcessing(admin, a, true, null);
        cr.platform.setProcessing(admin, b, true, null);
        assertEquals(2, cr.platform.dispatch());
        assertEquals(1, cr.count("SELECT COUNT(*) AS n FROM queue_items WHERE queue_id = ? AND status = 'in_progress'", a), "queue a: at most one runner");
        assertEquals(1, cr.count("SELECT COUNT(*) AS n FROM queue_items WHERE queue_id = ? AND status = 'in_progress'", b), "queue b got the other runner");
        assertEquals("in_progress", db.one("SELECT status FROM queue_items WHERE queue_id = ? AND reference = 'b2'", b).get("status"), "the item near its deadline went first");
        // hours: a queue closed now starts nothing
        String hour = ControlRoom.now().atZone(ZoneOffset.UTC).plusHours(2).toLocalTime().withMinute(0).toString().substring(0, 5);
        String hour2 = ControlRoom.now().atZone(ZoneOffset.UTC).plusHours(3).toLocalTime().withMinute(0).toString().substring(0, 5);
        Map<String, Object> closed = new HashMap<>(Map.of("window_from", hour, "window_to", hour2, "time_zone", "UTC"));
        assertFalse(Platform.queueOpen(closed, ControlRoom.now()));
        assertTrue(Platform.queueOpen(Map.of(), ControlRoom.now()));
        assertEquals("CR.BAD_INPUT", code(() -> queue(Map.of("window_from", "09:00"))));
        assertEquals("CR.BAD_INPUT", code(() -> queue(Map.of("max_runners", -1))));
        assertEquals("CR.BAD_INPUT", code(() -> add(b, List.of(Map.of("_deadline", "tomorrow")))));
    }

    String task(String assignee, Instant created, Instant due, String title) {
        String id = ControlRoom.id("task");
        db.update("INSERT INTO human_tasks (id, kind, title, assignee, status, created, due) VALUES (?,?,?,?,?,?,?)", id, "approval", title, assignee, "open", created, due);
        return id;
    }

    @Test void inboxForwardDelegateBulkSearchAtRiskAndTimeline() {
        ControlRoom.User ann = RepositoryLifecycleTest.person(cr, admin, "ann", "bot_creator"), ben = RepositoryLifecycleTest.person(cr, admin, "ben", "bot_creator");
        Instant now = ControlRoom.now();
        String t1 = task("user:ann", now.minus(Duration.ofHours(10)), now.plus(Duration.ofHours(1)), "Approve invoice 1001");
        String t2 = task("user:ann", now, now.plus(Duration.ofHours(10)), "Approve order 7");
        Map<String, Map<String, Object>> mine = new HashMap<>();
        for (Map<String, Object> t : cr.tasks.tasks(ann, "open", false)) mine.put((String) t.get("id"), t);
        assertEquals(true, mine.get(t1).get("at_risk"), "less than a quarter of its time left");
        assertEquals(false, mine.get(t2).get("at_risk"));
        assertEquals(List.of(t1), cr.tasks.tasks(ann, "open", false, 50, 0, "invoice", null).stream().map(t -> t.get("id")).toList(), "server search");
        // Q18: ben cannot see ann's tasks; a delegation from today makes them his, marked as ann's
        assertTrue(cr.tasks.tasks(ben, "open", false).isEmpty());
        String today = LocalDate.now(ZoneOffset.UTC).toString();
        cr.tasks.delegate(ann, Map.of("to", "ben", "starts", today, "ends", today, "reason", "away"), null);
        List<Map<String, Object>> bens = cr.tasks.tasks(ben, "open", false);
        assertEquals(2, bens.size());
        assertEquals("ann", bens.get(0).get("delegated_from"));
        assertEquals("CR.BAD_INPUT", code(() -> cr.tasks.delegate(ann, Map.of("to", "ann", "starts", today, "ends", today), null)));
        // forward needs a reason; afterwards the task is ben's own
        assertEquals("CR.BAD_INPUT", code(() -> cr.tasks.reassign(ann, t2, "ben", " ", null)));
        cr.tasks.reassign(ann, t2, "ben", "Ben owns orders", null);
        assertEquals("user:ben", db.one("SELECT assignee FROM human_tasks WHERE id = ?", t2).get("assignee"));
        for (Map<String, Object> d : cr.tasks.delegations(ann, false)) cr.tasks.endDelegation(ann, (String) d.get("id"), null);
        assertEquals(List.of(t2), cr.tasks.tasks(ben, "open", false).stream().map(t -> t.get("id")).toList());
        // Q19: approve several at once with one comment; a task that is not an approval says why
        String note = ControlRoom.id("task");
        db.update("INSERT INTO human_tasks (id, kind, title, assignee, status, created) VALUES (?,?,?,?,?,?)", note, "notification", "FYI", "user:ben", "open", now);
        List<Map<String, Object>> res = cr.tasks.bulk(ben, List.of(t2, note), "approve", "Fine", null);
        assertEquals(true, res.get(0).get("ok"));
        assertEquals(false, res.get(1).get("ok"));
        assertEquals("Fine", db.one("SELECT task_comment FROM human_tasks WHERE id = ?", t2).get("task_comment"));
        assertEquals(true, cr.tasks.bulk(ben, List.of(note), "done", null, null).get(0).get("ok"));
        // every sort, both ways, on every database
        for (String sort : TaskInbox.TASK_SORT.keySet()) for (String way : List.of("", "-"))
            for (String st : List.of("open", "completed")) assertNotNull(cr.tasks.tasks(ben, st, false, 10, 0, null, way + sort));
        // Q21: the timeline: made, forwarded, completed
        List<String> steps = cr.tasks.timeline(ben, t2).stream().map(e -> String.valueOf(e.get("action"))).toList();
        assertEquals(List.of("task.create", "task.forward", "task.complete"), steps);
        assertEquals("CR.FORBIDDEN", code(() -> cr.tasks.timeline(RepositoryLifecycleTest.person(cr, admin, "cat", "bot_creator"), t2)));
    }

    String running(Map<String, Object> d) {
        String id = (String) cr.startRun("admin", "admin", "Ops/Work.flow.json", (String) d.get("id"), Map.of(), "manual", null).get("run_id");
        assertNotNull(cr.claimNext(d));
        return id;
    }

    Map<String, Object> ask(Map<String, Object> d, String run, String op, String name) { return cr.locks.forRun(d, run, new HashMap<>(Map.of("op", op, "name", name))); }

    @Test void countedLocksWaitersCatalogueAndReleaseWithReason() {
        cr.locks.define(admin, Map.of("name", "Licence pool", "capacity", 2, "default_lease", 600, "wait_limit", 60), null);
        Map<String, Object> dev = runner("L-PC1"), dev2 = runner("L-PC2"), dev3 = runner("L-PC3");   // runners of their own: no queued runs from other tests
        String r1 = running(dev), r2 = running(dev2), r3 = running(dev3);
        assertEquals(true, ask(dev, r1, "acquire", "Licence pool").get("acquired"));
        assertEquals(true, ask(dev2, r2, "acquire", "licence POOL").get("acquired"), "two places");
        Map<String, Object> third = ask(dev3, r3, "acquire", "Licence pool");
        assertEquals(false, third.get("acquired"));
        assertNotNull(third.get("waiting_since"), "R26: recorded as waiting");
        Map<String, Object> c = cr.locks.check("Licence pool", "nobody");
        assertEquals(true, c.get("held")); assertEquals(2, c.get("capacity")); assertEquals(2, c.get("in_use"));
        List<Map<String, Object>> held = cr.locks.list(admin);
        assertEquals(2, held.size());
        assertEquals(1, held.get(0).get("waiting"));
        assertEquals(false, held.get(0).get("orphaned"));
        // the default lease came from the definition
        Instant exp = Instant.parse(String.valueOf(db.one("SELECT expires FROM environment_locks WHERE run_id = ?", r1).get("expires")));
        assertTrue(exp.isBefore(ControlRoom.now().plusSeconds(700)) && exp.isAfter(ControlRoom.now().plusSeconds(500)));
        // past the wait limit the run is told to stop waiting
        db.update("UPDATE lock_waiters SET since = ? WHERE run_id = ?", ControlRoom.now().minusSeconds(120), r3);
        assertEquals(true, ask(dev3, r3, "acquire", "Licence pool").get("wait_over"));
        // R27: a lock whose run ended is flagged
        db.update("UPDATE runs SET status = 'failed' WHERE id = ?", r2);
        assertTrue(cr.locks.list(admin).stream().anyMatch(l -> r2.equals(l.get("run_id")) && Boolean.TRUE.equals(l.get("orphaned"))));
        // capacity does not change while it is held
        assertEquals("CR.CONFLICT", code(() -> cr.locks.define(admin, Map.of("name", "Licence pool", "capacity", 3), null)));
        // R28: release with a reason; the catalogue then shows it free with its last holder
        assertEquals("CR.BAD_INPUT", code(() -> cr.locks.adminReleaseMany(admin, List.of("Licence pool"), "", null)));
        assertEquals(2, cr.locks.adminReleaseMany(admin, List.of("Licence pool"), "maintenance window", null).get("released"));
        List<Map<String, Object>> cat = cr.locks.catalogue(admin, Map.of("state", "free"));
        Map<String, Object> entry = cat.stream().filter(l -> "Licence pool".equals(l.get("name"))).findFirst().orElseThrow();
        assertEquals(2, entry.get("capacity"));
        assertNotNull(entry.get("last_run"));
        assertTrue(cr.locks.catalogue(admin, Map.of("state", "held")).stream().noneMatch(l -> "Licence pool".equals(l.get("name"))));
        // an ordinary lock still works as before, and appears in the catalogue after use
        assertEquals(true, ask(dev, r1, "acquire", "Mailbox").get("acquired"));
        assertEquals(true, ask(dev, r1, "release", "Mailbox").get("released"));
        assertTrue(cr.locks.catalogue(admin, Map.of("q", "mail")).stream().anyMatch(l -> "Mailbox".equals(l.get("name")) && Boolean.FALSE.equals(l.get("defined"))));
    }
}
