package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Gap G31 in One CommandCenter: tags, unique references, unlock, delete, copy and move, exception kinds, encrypted data, agents' commands. */
class WorkQueueUpgradesTest {
    Db db;
    ControlRoom cr;
    ControlRoom.User admin;
    String qid;
    static final Map<String, Object> DEVICE = Map.of("id", "dev1", "name", "runner-1");

    @BeforeEach void setUp() throws Exception {
        Path data = Files.createTempDirectory("ooa-g31");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        qid = (String) cr.platform.saveQueue(admin, null, Map.of("name", "Invoices", "max_attempts", 3), null).get("id");
    }

    @AfterEach void tearDown() { db.close(); }

    static String code(org.junit.jupiter.api.function.Executable e) { return assertThrows(OoaException.class, e).code(); }

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> items(String queue, String tag) { return (List<Map<String, Object>>) cr.platform.items(admin, queue, null, null, tag, 100, 0).get("items"); }

    String add(Map<String, Object> item) { return (String) ((List<?>) cr.platform.addItems(admin, qid, List.of(item), null).get("ids")).get(0); }

    void run(String id, String status) {
        db.update("INSERT INTO runs (id, bot_path, version, device_id, status, inputs, requested_by, source, created, cancel_requested, pause_requested) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                id, "Invoices.flow.json", 1, "dev1", status, "{}", "admin", "test", Instant.now(), false, false);
    }

    Map<String, Object> bot(String runId, Map<String, Object> request) { return cr.platform.queueTools.fromBot(DEVICE, Map.of("run_id", runId, "request", request)); }

    ControlRoom.User user(String name, String role) {
        Map<String, Object> u = cr.createUser(admin, name, name, role, null);
        return new ControlRoom.User(String.valueOf(u.getOrDefault("id", name)), name, role, name, false);
    }

    boolean audited(String action) { return db.one("SELECT seq FROM audit WHERE action = ?", action) != null; }

    @Test void tagsAndUniqueReferences() {
        String a = add(Map.of("n", 1, "_tags", List.of("north", "Urgent")));
        add(Map.of("n", 2, "_tags", "south"));
        assertEquals(List.of(a), items(qid, "urgent").stream().map(i -> i.get("id")).toList(), "tags are found ignoring case");
        assertEquals(List.of("north", "Urgent"), items(qid, "urgent").get(0).get("tags"));
        assertTrue(items(qid, "north,south").isEmpty(), "every tag given");
        assertEquals(1, cr.platform.queueTools.retag(admin, "admin", qid, List.of(a), List.of("late"), List.of("north"), null));
        assertEquals(List.of("Urgent", "late"), cr.platform.item(admin, qid, a).get("tags"));
        assertTrue(audited("queue.items_tag"));

        // references added as unique
        Map<String, Object> first = cr.platform.addItems(admin, qid, List.of(Map.of("_reference", "INV-1", "amount", 1, "_if_exists", "error")), null);
        String inv1 = (String) ((List<?>) first.get("ids")).get(0);
        assertEquals("CR.DUPLICATE_REFERENCE", code(() -> cr.platform.addItems(admin, qid, List.of(Map.of("_reference", "X", "_if_exists", "error"), Map.of("_reference", "INV-1", "_if_exists", "error")), null)));
        assertTrue(items(qid, null).stream().noneMatch(i -> "X".equals(i.get("reference"))), "the whole batch is refused");
        Map<String, Object> skip = cr.platform.addItems(admin, qid, List.of(Map.of("_reference", "INV-1", "amount", 2, "_if_exists", "skip")), null);
        assertEquals(0, skip.get("added")); assertEquals(1, skip.get("skipped")); assertEquals(List.of(inv1), skip.get("ids"));
        Map<String, Object> upd = cr.platform.addItems(admin, qid, List.of(Map.of("_reference", "INV-1", "amount", 3, "_if_exists", "update", "_tags", List.of("fixed"))), null);
        assertEquals(1, upd.get("updated"));
        assertEquals(Map.of("amount", new java.math.BigDecimal(3)), cr.platform.item(admin, qid, inv1).get("data"));
        // without _if_exists, as before: references may repeat
        assertEquals(1, cr.platform.addItems(admin, qid, List.of(Map.of("_reference", "INV-1", "amount", 4)), null).get("added"));
        // changing a unique reference to one in use is refused
        String inv2 = (String) ((List<?>) cr.platform.addItems(admin, qid, List.of(Map.of("_reference", "INV-2", "_if_exists", "error")), null).get("ids")).get(0);
        assertEquals("CR.DUPLICATE_REFERENCE", code(() -> cr.platform.updateItem(admin, qid, inv2, Map.of("reference", "INV-1"), null)));
        cr.platform.updateItem(admin, qid, inv2, Map.of("reference", "INV-9"), null);
        assertEquals("INV-9", db.one("SELECT unique_ref FROM queue_items WHERE id = ?", inv2).get("unique_ref"));
    }

    /** Phase 3.1: the console pages a queue's items from the server: a total, and pages that do not overlap. */
    @Test @SuppressWarnings("unchecked")
    void itemsComeInPagesWithATotal() {
        List<Map<String, Object>> five = new ArrayList<>();
        for (int i = 1; i <= 5; i++) five.add(Map.of("n", i, "_tags", i % 2 == 0 ? "even" : "odd"));
        cr.platform.addItems(admin, qid, new ArrayList<Object>(five), null);   // one batch: the items share a time, so the order needs a tiebreak
        Set<Object> seen = new HashSet<>();
        for (int offset = 0; offset < 6; offset += 2) {
            Map<String, Object> page = cr.platform.items(admin, qid, null, null, null, 2, offset);
            assertEquals(5L, ((Number) page.get("total")).longValue(), "the total counts every item, not the page");
            List<Map<String, Object>> rows = (List<Map<String, Object>>) page.get("items");
            assertEquals(offset < 4 ? 2 : 1, rows.size());
            rows.forEach(r -> assertTrue(seen.add(r.get("id")), "an item is on one page only"));
        }
        assertEquals(5, seen.size());
        Map<String, Object> even = cr.platform.items(admin, qid, null, null, "even", 1, 1);
        assertEquals(2L, ((Number) even.get("total")).longValue(), "the total counts the items the filters keep");
        assertEquals(1, ((List<?>) even.get("items")).size());
    }

    @Test void unlockDeleteCopyAndMove() {
        String a = add(Map.of("n", 1, "_reference", "R1", "_tags", "eu", "_priority", 5));
        String b = add(Map.of("n", 2, "_reference", "R2"));
        run("run_live", "running");
        db.update("UPDATE queue_items SET status = 'in_progress', attempts = 1, run_id = 'run_live' WHERE id = ?", a);
        assertEquals(0, cr.platform.queueTools.unlock(admin, "admin", qid, List.of(a), null, null), "its run is still going");
        db.update("UPDATE runs SET status = 'failed' WHERE id = 'run_live'");
        assertEquals(1, cr.platform.queueTools.unlock(admin, "admin", qid, List.of(a, b), null, null), "b is not in progress");
        Map<String, Object> ua = db.one("SELECT status, attempts, run_id FROM queue_items WHERE id = ?", a);
        assertEquals("new", ua.get("status")); assertEquals(1, ((Number) ua.get("attempts")).intValue(), "attempts kept"); assertNull(ua.get("run_id"));
        assertTrue(audited("queue.items_unlock"));

        // copy keeps data, reference, tags and priority, with new ids; move takes them out
        String other = (String) cr.platform.saveQueue(admin, null, Map.of("name", "Archive"), null).get("id");
        Map<String, Object> copied = cr.platform.queueTools.transfer(admin, "admin", qid, "Archive", Map.of(), false, null);
        assertEquals(2, copied.get("count"));
        Map<String, Object> c1 = items(other, "eu").get(0);
        assertNotEquals(a, c1.get("id")); assertEquals("R1", c1.get("reference")); assertEquals(5, ((Number) c1.get("priority")).intValue());
        assertEquals(0, ((Number) c1.get("attempts")).intValue());
        assertEquals(Map.of("count", 0, "skipped", 2), cr.platform.queueTools.transfer(admin, "admin", qid, other, Map.of(), true, null), "the archive has both references");
        String third = (String) cr.platform.saveQueue(admin, null, Map.of("name", "Third"), null).get("id");
        assertEquals(1, cr.platform.queueTools.transfer(admin, "admin", qid, third, Map.of("tags", List.of("eu")), true, null).get("count"));
        assertEquals(List.of(b), items(qid, null).stream().map(i -> i.get("id")).toList());
        assertTrue(audited("queue.items_copy") && audited("queue.items_move"));

        // delete: finished items only unless forced
        db.update("UPDATE queue_items SET status = 'success', finished = ? WHERE queue_id = ?", Instant.now(), other);
        String waiting = add(Map.of("n", 3));
        assertEquals("CR.BAD_INPUT", code(() -> cr.platform.queueTools.deleteMatching(admin, "admin", qid, Map.of("status", "new"), null)));
        assertEquals(0, cr.platform.queueTools.deleteMatching(admin, "admin", qid, Map.of("status", "any"), null));
        assertEquals(2, cr.platform.queueTools.deleteMatching(admin, "admin", qid, Map.of("status", "new", "force", true, "ids", List.of(b, waiting)), null));
        assertEquals(0, cr.platform.queueTools.deleteMatching(admin, "admin", other, Map.of("older_than_hours", 1), null), "they finished just now");
        assertEquals(2, cr.platform.queueTools.deleteMatching(admin, "admin", other, Map.of(), null));
        assertTrue(audited("queue.items_delete"));
    }

    @Test void permissionsOfPeople() {
        String a = add(Map.of("n", 1));
        ControlRoom.User vic = user("vic", "viewer");
        assertEquals("CR.FORBIDDEN", code(() -> cr.platform.queueTools.deleteMatching(vic, "vic", qid, Map.of(), null)));
        assertEquals("CR.FORBIDDEN", code(() -> cr.platform.queueTools.unlock(vic, "vic", qid, List.of(a), null, null)));
        assertEquals("CR.FORBIDDEN", code(() -> cr.platform.queueTools.retag(vic, "vic", qid, List.of(a), "x", null, null)));
        // a member-only target queue: a runner who is no member may not add to it
        ControlRoom.User rita = user("rita", "bot_runner");
        String closed = (String) cr.platform.saveQueue(admin, null, Map.of("name", "Closed"), null).get("id");
        cr.platform.setQueueMembers(admin, closed, List.of(Map.of("principal", "user:admin", "role", "owner")), null);
        assertEquals("CR.FORBIDDEN", code(() -> cr.platform.queueTools.transfer(rita, "rita", qid, closed, Map.of(), false, null)));
    }

    /** Phase 3.11: a bulk change needs permission to work queues and, on a queue with members, to be an owner or participant. */
    @Test void bulkChangeNeedsPermissionAndMembership() {
        String a = add(Map.of("n", 1));
        ControlRoom.User vic = user("vic", "viewer");
        assertEquals("CR.FORBIDDEN", code(() -> cr.platform.changeItems(vic, qid, List.of(a), 1, null, null)), "a viewer may not change items");
        ControlRoom.User rita = user("rita", "bot_runner");
        assertEquals(1, cr.platform.changeItems(rita, qid, List.of(a), 3, null, null).get("changed"), "a queue without members follows the roles");
        cr.platform.setQueueMembers(admin, qid, List.of(Map.of("principal", "user:admin", "role", "owner"), Map.of("principal", "user:rita", "role", "consumer")), null);
        assertEquals("CR.FORBIDDEN", code(() -> cr.platform.changeItems(rita, qid, List.of(a), 4, null, null)), "a consumer processes items but does not change them");
        cr.platform.setQueueMembers(admin, qid, List.of(Map.of("principal", "user:admin", "role", "owner"), Map.of("principal", "user:rita", "role", "participant")), null);
        assertEquals(1, cr.platform.changeItems(rita, qid, List.of(a), 4, null, null).get("changed"), "a participant may");
        assertEquals(4, ((Number) cr.platform.item(admin, qid, a).get("priority")).intValue());
        // ids of another queue are not touched
        String other = (String) cr.platform.saveQueue(admin, null, Map.of("name", "Other"), null).get("id");
        String b = (String) ((List<?>) cr.platform.addItems(admin, other, List.of(Map.of("n", 2)), null).get("ids")).get(0);
        assertEquals(0, cr.platform.changeItems(admin, qid, List.of(b), 9, null, null).get("changed"));
        assertEquals(0, ((Number) cr.platform.item(admin, other, b).get("priority")).intValue());
        assertTrue(audited("queue.items_change"));
    }

    @Test @SuppressWarnings("unchecked")
    void agentsCommandsWithExceptionKinds() {
        run("run_1", "running");
        assertEquals("added", bot("run_1", Map.of("op", "add_item", "queue", "Invoices", "data", Map.of("amount", 10), "reference", "INV-1", "tags", List.of("eu"))).get("outcome"));
        assertEquals("CR.DUPLICATE_REFERENCE", code(() -> bot("run_1", Map.of("op", "add_item", "queue", "Invoices", "data", Map.of(), "reference", "INV-1"))), "error is the default");
        bot("run_1", Map.of("op", "add_items", "queue", "Invoices", "items", List.of(Map.of("data", Map.of("amount", 20)), Map.of("data", Map.of("amount", 30), "reference", "INV-1")), "if_exists", "skip"));
        assertEquals(false, bot("run_1", Map.of("op", "get_next", "queue", "Invoices", "tags", List.of("none"))).get("found"));
        Map<String, Object> got = bot("run_1", Map.of("op", "get_next", "queue", "Invoices", "tags", List.of("EU")));
        assertEquals(true, got.get("found")); assertEquals("INV-1", got.get("reference"));
        String id = (String) got.get("item_id");
        assertEquals("run_1", db.one("SELECT run_id FROM queue_items WHERE id = ?", id).get("run_id"));
        // business: final at once; system: retried while attempts remain
        assertEquals(false, bot("run_1", Map.of("op", "fail", "queue", "Invoices", "item_id", id, "error", "no PO", "kind", "business")).get("will_retry"));
        Map<String, Object> it = cr.platform.item(admin, qid, id);
        assertEquals("failed", it.get("status")); assertEquals("business", it.get("error_kind"));
        assertEquals("QUEUE.BUSINESS_EXCEPTION", ((Map<String, Object>) it.get("error")).get("code"));
        String id2 = (String) bot("run_1", Map.of("op", "get_next", "queue", "Invoices")).get("item_id");
        assertEquals(true, bot("run_1", Map.of("op", "fail", "queue", "Invoices", "item_id", id2, "error", "portal down")).get("will_retry"));
        assertEquals("retry", cr.platform.item(admin, qid, id2).get("status"));
        assertEquals("system", cr.platform.item(admin, qid, id2).get("error_kind"));
        // an agent may unlock the item it took itself
        String id3 = (String) bot("run_1", Map.of("op", "get_next", "queue", "Invoices")).get("item_id");
        bot("run_1", Map.of("op", "unlock_item", "queue", "Invoices", "item_id", id3));
        assertEquals("new", cr.platform.item(admin, qid, id3).get("status"));
        assertTrue(db.one("SELECT actor FROM audit WHERE action = 'queue.items_unlock'").get("actor").toString().startsWith("agent:runner-1 for admin"));
        // listing, counts, completing
        List<Object> rows = (List<Object>) bot("run_1", Map.of("op", "list_items", "queue", "Invoices", "status", "failed")).get("rows");
        assertEquals(1, rows.size()); assertEquals("business", ((List<Object>) rows.get(0)).get(8));
        String id4 = (String) bot("run_1", Map.of("op", "get_next", "queue", "Invoices")).get("item_id");
        bot("run_1", Map.of("op", "complete", "queue", "Invoices", "item_id", id4, "result", Map.of("ok", true)));
        // a count is a Long on H2 and PostgreSQL and an Integer on SQL Server: compare the number
        assertEquals(1L, ((Number) ((Map<String, Object>) bot("run_1", Map.of("op", "counts", "queue", "Invoices")).get("counts")).get("success")).longValue());
        // only running agents, and only known queues
        assertEquals("CR.NOT_FOUND", code(() -> bot("run_1", Map.of("op", "counts", "queue", "Nope"))));
        run("run_done", "success");
        assertEquals("CR.FORBIDDEN", code(() -> bot("run_done", Map.of("op", "counts", "queue", "Invoices"))));
    }

    @Test void aDispatchedRunKeepsTheMarkItsAgentMade() {
        String a = add(Map.of("n", 1));
        db.update("UPDATE queue_items SET status = 'failed', error_kind = 'business', attempts = 1 WHERE id = ?", a);
        db.update("INSERT INTO runs (id, bot_path, version, device_id, status, inputs, requested_by, source, created, cancel_requested, pause_requested, queue_item_id) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                "run_q", "Invoices.flow.json", 1, "dev1", "failed", "{}", "admin", "queue", Instant.now(), false, false, a);
        cr.platform.itemFinished("run_q", "failed", Map.of("code", "X"), null);
        assertEquals("failed", db.one("SELECT status FROM queue_items WHERE id = ?", a).get("status"), "not put back for a retry");
        // a run that fails on its own: a system exception, retried as before
        String b = add(Map.of("n", 2));
        ValidationQueueTest.finish(cr, db, b, "run_b", null);
        db.update("UPDATE queue_items SET status = 'in_progress', attempts = 1 WHERE id = ?", b);
        db.update("INSERT INTO runs (id, bot_path, version, device_id, status, inputs, requested_by, source, created, cancel_requested, pause_requested, queue_item_id) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                "run_c", "Invoices.flow.json", 1, "dev1", "failed", "{}", "admin", "queue", Instant.now(), false, false, b);
        cr.platform.itemFinished("run_c", "failed", Map.of("code", "BUSINESS.BAD"), null);
        Map<String, Object> rb = db.one("SELECT status, error_kind FROM queue_items WHERE id = ?", b);
        assertEquals("retry", rb.get("status"), "an error code alone does not make a business exception");
        assertEquals("system", rb.get("error_kind"));
    }

    @Test @SuppressWarnings("unchecked")
    void encryptedItemData() {
        String plain = add(Map.of("iban", "DE89370400440532013000"));
        cr.platform.saveQueue(admin, qid, Map.of("name", "Invoices", "max_attempts", 3, "encrypt_data", true), null);
        String later = add(Map.of("iban", "GB29NWBK60161331926819", "_reference", "R1"));
        for (String id : List.of(plain, later)) {
            String stored = (String) db.one("SELECT data FROM queue_items WHERE id = ?", id).get("data");
            assertTrue(stored.startsWith("v1:") && !stored.contains("DE89") && !stored.contains("GB29"), "not readable in the table: " + stored);
        }
        assertEquals("GB29NWBK60161331926819", ((Map<String, Object>) cr.platform.item(admin, qid, later).get("data")).get("iban"), "readable through the API");
        assertTrue(items(qid, null).stream().anyMatch(i -> String.valueOf(i.get("data")).contains("GB29")), "the list shows the data decrypted");
        assertTrue(audited("queue.encrypt_on"));
        // a person without the right to view the queue reads nothing
        String closedQueue = qid;
        cr.platform.setQueueMembers(admin, closedQueue, List.of(Map.of("principal", "user:admin", "role", "owner")), null);
        ControlRoom.User rita = user("rita", "bot_runner");
        assertEquals("CR.FORBIDDEN", code(() -> cr.platform.item(rita, qid, later)));
        // agents get it decrypted, copies to a plain queue are plain, and turning it off decrypts in place
        run("run_1", "running");
        assertEquals("DE89370400440532013000", ((Map<String, Object>) bot("run_1", Map.of("op", "get_next", "queue", "Invoices")).get("data")).get("iban"));
        String plainQ = (String) cr.platform.saveQueue(admin, null, Map.of("name", "Plain"), null).get("id");
        cr.platform.queueTools.transfer(admin, "admin", qid, plainQ, Map.of(), false, null);
        assertTrue(String.valueOf(db.one("SELECT data FROM queue_items WHERE queue_id = ?", plainQ).get("data")).contains("GB29"));
        cr.platform.saveQueue(admin, qid, Map.of("name", "Invoices", "max_attempts", 3, "encrypt_data", false), null);
        assertEquals("GB29NWBK60161331926819", ((Map<String, Object>) JsonLite.parse((String) db.one("SELECT data FROM queue_items WHERE id = ?", later).get("data"))).get("iban"));
        // the CSV export is readable too
        assertTrue(cr.platform.exportCsv(admin, qid, null).contains("GB29NWBK60161331926819"));
    }

    /** 29 Nov 2026: a queue's retry policy (a wait, doubled, up to a longest wait) and its dead-letter queue. */
    @Test void retryWaitsAndADeadLetterQueue() {
        String dlq = (String) cr.platform.saveQueue(admin, null, Map.of("name", "Invoices to fix", "max_attempts", 1), null).get("id");
        assertEquals("CR.BAD_INPUT", code(() -> cr.platform.saveQueue(admin, qid, Map.of("name", "Invoices", "max_attempts", 3, "retry_delay_seconds", 90_000), null)));
        assertEquals("CR.BAD_INPUT", code(() -> cr.platform.saveQueue(admin, qid, Map.of("name", "Invoices", "max_attempts", 3, "retry_delay_seconds", 60, "retry_max_delay_seconds", 30), null)));
        assertEquals("CR.BAD_INPUT", code(() -> cr.platform.saveQueue(admin, qid, Map.of("name", "Invoices", "max_attempts", 3, "dead_letter_queue", qid), null)));
        cr.platform.saveQueue(admin, qid, Map.of("name", "Invoices", "max_attempts", 3, "retry_delay_seconds", 60, "retry_doubling", true,
                "retry_max_delay_seconds", 100, "dead_letter_queue", dlq), null);
        // the waits: 60, then 120 capped at 100
        Map<String, Object> q = db.one("SELECT * FROM queues WHERE id = ?", qid);
        assertEquals(60, Platform.retryWait(q, 1));
        assertEquals(100, Platform.retryWait(q, 2));
        run("run_1", "running");
        String id = add(Map.of("n", 1));
        assertEquals(id, bot("run_1", Map.of("op", "get_next", "queue", "Invoices")).get("item_id"));
        assertEquals(true, bot("run_1", Map.of("op", "fail", "queue", "Invoices", "item_id", id, "error", "portal down")).get("will_retry"));
        Map<String, Object> row = db.one("SELECT status, defer_until FROM queue_items WHERE id = ?", id);
        assertEquals("retry", row.get("status"));
        assertNotNull(row.get("defer_until"));
        assertEquals(false, bot("run_1", Map.of("op", "get_next", "queue", "Invoices")).get("found"), "waiting: not taken yet");
        db.update("UPDATE queue_items SET defer_until = ? WHERE id = ?", Instant.now().minusSeconds(1), id);
        assertEquals(id, bot("run_1", Map.of("op", "get_next", "queue", "Invoices")).get("item_id"), "the wait is over");
        assertEquals(true, bot("run_1", Map.of("op", "fail", "queue", "Invoices", "item_id", id, "error", "portal down")).get("will_retry"));
        db.update("UPDATE queue_items SET defer_until = ? WHERE id = ?", Instant.now().minusSeconds(1), id);
        bot("run_1", Map.of("op", "get_next", "queue", "Invoices"));
        assertEquals(false, bot("run_1", Map.of("op", "fail", "queue", "Invoices", "item_id", id, "error", "portal down")).get("will_retry"), "third try: no more");
        // failed for good: moved to the dead-letter queue, still failed, saying where it came from
        Map<String, Object> moved = db.one("SELECT queue_id, status, moved_from FROM queue_items WHERE id = ?", id);
        assertEquals(dlq, moved.get("queue_id"));
        assertEquals("failed", moved.get("status"));
        assertEquals(qid, moved.get("moved_from"));
        assertTrue(audited("queue.item_dead_letter"));
        // an item of a queue without a policy is retried at once, as before
        cr.platform.saveQueue(admin, qid, Map.of("name", "Invoices", "max_attempts", 3, "retry_delay_seconds", 0, "dead_letter_queue", ""), null);
        String id2 = add(Map.of("n", 2));
        bot("run_1", Map.of("op", "get_next", "queue", "Invoices"));
        bot("run_1", Map.of("op", "fail", "queue", "Invoices", "item_id", id2, "error", "x"));
        assertNull(db.one("SELECT defer_until FROM queue_items WHERE id = ?", id2).get("defer_until"));
        assertEquals(id2, bot("run_1", Map.of("op", "get_next", "queue", "Invoices")).get("item_id"));
    }
}
