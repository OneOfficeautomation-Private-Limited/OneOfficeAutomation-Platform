package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Full product test, layer 5 (work queues on several runners): lost runners, item order and imports that lose nothing. */
class QueueReliabilityTest {
    Db db;
    ControlRoom cr;
    ControlRoom.User admin;
    String qid;

    @BeforeEach void setUp() throws Exception {
        Path data = Files.createTempDirectory("ooa-queue-rel");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        qid = (String) cr.platform.saveQueue(admin, null, Map.of("name", "Orders", "max_attempts", 2), null).get("id");
        db.update("INSERT INTO devices (id, name, secret_hash, enabled, last_seen, registered) VALUES (?,?,?,?,?,?)", "dev1", "M1", "x", true, Instant.now(), Instant.now());
    }

    @AfterEach void tearDown() { db.close(); }

    Map<String, Object> device() { return db.one("SELECT * FROM devices WHERE id = 'dev1'"); }

    String running(String run, Instant started) {
        String item = (String) ((List<?>) cr.platform.addItems(admin, qid, List.of(Map.of("n", run)), null).get("ids")).get(0);
        db.update("INSERT INTO runs (id, bot_path, version, device_id, status, inputs, requested_by, source, created, started, cancel_requested, pause_requested, queue_item_id) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                run, "Orders.flow.json", 1, "dev1", "running", "{}", "admin", "queue:" + qid, started, started, false, false, item);
        db.update("UPDATE queue_items SET status = 'in_progress', attempts = 1, run_id = ?, device_id = 'dev1' WHERE id = ?", run, item);
        return item;
    }

    String status(String table, String id) { return (String) db.one("SELECT status FROM " + table + " WHERE id = ?", id).get("status"); }

    @Test void aRunnerStartedAgainGivesUpTheRunsItHadBefore() {
        String old = running("run_old", Instant.now().minusSeconds(60)), now = running("run_now", Instant.now().minusSeconds(5));
        Map<String, Object> beat = cr.heartbeat(device(), Map.of("agent_version", "1", "running", List.of(), "up_seconds", 20));
        assertEquals("failed", status("runs", "run_old"));
        assertTrue(String.valueOf(db.one("SELECT error FROM runs WHERE id = 'run_old'").get("error")).contains("started again"));
        assertEquals("retry", status("queue_items", old), "its item is tried again");
        assertEquals("running", status("runs", "run_now"), "a run handed out since the start is on its way: " + beat);
        assertEquals("in_progress", status("queue_items", now));
    }

    @Test void aRunWhoseResultIsStillWaitingIsNotLostAndOlderRunnersAreLeftAlone() {
        running("run_a", Instant.now().minusSeconds(60));
        cr.heartbeat(device(), Map.of("agent_version", "1", "running", List.of("run_a"), "up_seconds", 3));
        assertEquals("running", status("runs", "run_a"), "the runner still has its result to send");
        cr.heartbeat(device(), Map.of("agent_version", "1", "running", List.of()));
        assertEquals("running", status("runs", "run_a"), "a runner that does not say how long it is up decides nothing");
    }

    @Test void aRunGivenUpWhileTheLineWasCutIsStoppedOnItsRunner() {
        running("run_cut", Instant.now().minusSeconds(200));
        cr.loseRun("run_cut", Instant.now(), "lost", "check");
        Map<String, Object> beat = cr.heartbeat(device(), Map.of("agent_version", "1", "running", List.of("run_cut", "run_unknown"), "up_seconds", 500));
        assertEquals(List.of("run_cut"), beat.get("cancel"));
    }

    @Test void aLostRunIsFollowedUpLikeAnyFailedOneAndOnlyOnce() {
        String item = running("run_l", Instant.now().minusSeconds(200));
        List<String> ended = new ArrayList<>();
        cr.loseRun("run_l", Instant.now(), "lost", "check");
        cr.loseRun("run_l", Instant.now(), "lost", "check");
        for (Map<String, Object> a : db.query("SELECT action FROM audit WHERE action = 'run.lost'")) ended.add((String) a.get("action"));
        assertEquals(1, ended.size());
        assertEquals("retry", status("queue_items", item));
        assertEquals("system", db.one("SELECT error_kind FROM queue_items WHERE id = ?", item).get("error_kind"));
    }

    @Test void anItemAnAgentTookItselfComesBackWhenItsRunFails() {
        String other = running("run_t", Instant.now().minusSeconds(60));
        db.update("UPDATE runs SET queue_item_id = NULL WHERE id = 'run_t'");
        cr.platform.itemFinished("run_t", "success", null, Map.of());
        assertEquals("in_progress", status("queue_items", other), "a run that ended well may have handed the item to another agent");
        cr.loseRun("run_t", Instant.now(), "lost", "check");
        assertEquals("retry", status("queue_items", other));
        db.update("UPDATE queue_items SET status = 'in_progress', attempts = 2 WHERE id = ?", other);
        cr.platform.itemFinished("run_t", "failed", Map.of("code", "X"), null);
        assertEquals("failed", status("queue_items", other), "no attempts left");
    }

    @Test void twoServersHandOutEachItemOnce() throws Exception {
        ControlRoom other = new ControlRoom(db, Files.createTempDirectory("ooa-queue-rel2"), FirstPartyPackages.registry(), null);   // a second server on the same database
        try {
            List<Object> all = new ArrayList<>();
            for (int i = 0; i < 80; i++) all.add(Map.of("n", i));
            cr.platform.addItems(admin, qid, all, null);
            for (int i = 0; i < 8; i++)
                db.update("INSERT INTO runs (id, bot_path, version, device_id, status, inputs, requested_by, source, created, started, cancel_requested, pause_requested) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                        "run_w" + i, "Taker.flow.json", 1, "dev1", "running", "{}", "admin", "manual", Instant.now(), Instant.now(), false, false);
            List<Object> taken = Collections.synchronizedList(new ArrayList<>());
            List<Throwable> wrong = Collections.synchronizedList(new ArrayList<>());
            List<Thread> threads = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                String run = "run_w" + i;
                ControlRoom server = i % 2 == 0 ? cr : other;
                Thread t = new Thread(() -> {
                    try {
                        for (int k = 0; k < 200; k++) {
                            Map<String, Object> r = server.platform.queueTools.fromBot(Map.of("id", "dev1", "name", "M1"), Map.of("run_id", run, "request", Map.of("op", "get_next", "queue", "Orders")));
                            if (!Boolean.TRUE.equals(r.get("found"))) return;
                            taken.add(r.get("item_id"));
                        }
                    } catch (Throwable e) { wrong.add(e); }
                });
                threads.add(t);
                t.start();
            }
            for (Thread t : threads) t.join(60_000);
            assertEquals(List.of(), wrong);
            assertEquals(80, taken.size());
            assertEquals(80, new HashSet<>(taken).size(), "no item was given out twice");
        } finally { other.triggerPollers.stop(); }
    }

    @Test void itemsKeepTheOrderTheyWereAddedIn() {
        StringBuilder csv = new StringBuilder("n\n");
        for (int i = 0; i < 500; i++) csv.append(i).append('\n');
        cr.platform.importCsv(admin, qid, csv.toString(), null);
        List<Integer> got = new ArrayList<>();
        for (Map<String, Object> i : db.query("SELECT data FROM queue_items WHERE queue_id = ? ORDER BY created", qid)) got.add(Integer.parseInt(String.valueOf(((Map<?, ?>) JsonLite.parse((String) i.get("data"))).get("n"))));
        assertEquals(java.util.stream.IntStream.range(0, 500).boxed().toList(), got);
        assertEquals(500L, ((Number) db.one("SELECT COUNT(DISTINCT created) AS n FROM queue_items WHERE queue_id = ?", qid).get("n")).longValue());
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> first(String csv) {
        db.update("DELETE FROM queue_items");
        cr.platform.importCsv(admin, qid, csv, null);
        return (Map<String, Object>) JsonLite.parse((String) db.one("SELECT data FROM queue_items").get("data"));
    }

    String refused(String csv) { return assertThrows(OoaException.class, () -> cr.platform.importCsv(admin, qid, csv, null)).getMessage(); }

    @Test void aFileIsReadWithTheSeparatorItUses() {
        assertEquals(Map.of("a", "1,5", "b", "x"), first("a;b\r\n1,5;x\r\n"));
        assertEquals(Map.of("a", "1", "b", "x;y"), first("a\tb\n1\tx;y\n"));
        assertEquals(Map.of("a", "1", "b", "2"), first("sep=;\na;b\n1;2\n"));
        assertEquals(Map.of("a;c", "1", "b", "2"), first("\"a;c\",b\n1,2\n"), "a separator inside quotes does not count");
        assertEquals(Map.of("note", "x"), first("note\nx\n"));
        assertEquals(Map.of("a", "1", "b", "2"), first("a,b\n1,2,,\n,\n"), "empty cells after the last column and empty rows are no loss");
    }

    @Test void aFileThatWouldLoseDataIsRefusedWithTheRow() {
        assertTrue(refused("a,b\n1,2\n1,2,3\n").contains("Row 3 has more values"));
        assertTrue(refused("a,a\n1,2\n").contains("a is in the CSV twice"));
        assertTrue(refused("a,\n1,2\n").contains("Column 2 has values but no name"));
        assertTrue(refused("a,b\n\"x,2\n3,4\n").contains("never closed"));
        assertEquals(0, cr.count("SELECT COUNT(*) AS n FROM queue_items"));
    }

    @Test void excelDatesKeepTheirTime() {
        assertEquals("2027-01-31", Platform.dateCell(LocalDateTime.of(2027, 1, 31, 0, 0), 46418));
        assertEquals("2027-01-31T14:30:00", Platform.dateCell(LocalDateTime.of(2027, 1, 31, 14, 30), 46418.6));
        assertEquals("08:05:00", Platform.dateCell(LocalDateTime.of(1899, 12, 31, 8, 5), 0.336));
    }

    @Test void aWrongChangeToAnItemIsRefusedNotIgnored() {
        String id = (String) ((List<?>) cr.platform.addItems(admin, qid, List.of(Map.of("n", 1)), null).get("ids")).get(0);
        assertThrows(OoaException.class, () -> cr.platform.updateItem(admin, qid, id, Map.of("data", "x"), null));
        assertTrue(assertThrows(OoaException.class, () -> cr.platform.updateItem(admin, qid, id, Map.of("status", "flying"), null)).getMessage().contains("status"));
        cr.platform.updateItem(admin, qid, id, Map.of("data", Map.of("n", 2), "priority", 5), null);
        String seen = String.valueOf(db.one("SELECT updated FROM queue_items WHERE id = ?", id).get("updated"));
        cr.platform.updateItem(admin, qid, id, Map.of("priority", 6, "updated", seen), null);
        OoaException late = assertThrows(OoaException.class, () -> cr.platform.updateItem(admin, qid, id, Map.of("priority", 7, "updated", "2020-01-01T00:00:00Z"), null));
        assertEquals("CR.CONFLICT", late.code());
        assertTrue(late.getMessage().contains("since you opened it"), late.getMessage());
        assertEquals(6, ((Number) db.one("SELECT priority FROM queue_items WHERE id = ?", id).get("priority")).intValue());
        assertThrows(OoaException.class, () -> cr.platform.saveQueue(admin, null, Map.of("name", "Half", "max_attempts", 1.5), null));
    }
}
