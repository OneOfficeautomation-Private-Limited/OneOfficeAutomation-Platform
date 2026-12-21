package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.function.Executable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Run review, batch 4 (21 Dec 2026): usability items. Queues: deleting as a right of its own (Q11), cheaper lists and
 * literal search (Q12), exception and defer reasons (Q13). Inbox: acting for someone else (Q22), the data a task shows
 * (Q23), taking a shared task on open and who has it open (Q24). Locks: a reason on release (R30) and their own view
 * permission (R31).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RunReviewBatch4Test {
    Db db; ControlRoom cr; ControlRoom.User admin;

    static String code(Executable e) { return assertThrows(OoaException.class, e).code(); }

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-run-review-4");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        cr.checkin(admin, "Ops/Work.flow.json", KernelTestKit.flow("Work"), "v1", true, null);
    }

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
}
