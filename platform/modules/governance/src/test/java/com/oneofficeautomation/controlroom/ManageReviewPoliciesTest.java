package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.modules.governance.Policies;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Manage review 22 Dec 2026, Policies: PO1 a renamed or moved folder keeps its policies (and missing folders are
 * shown), PO2 What it stopped keeps to the period and the policy's folders, PO3 one policy per folder and unique names
 * hold under concurrent saves, folders are checked, and every save is a version that can be restored.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ManageReviewPoliciesTest {
    Db db; ControlRoom cr; ControlRoom.User admin;
    Policies policies;

    static String code(Runnable r) {
        try { r.run(); return "ok"; } catch (OoaException e) { return e.code(); }
    }

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-review-policies");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        policies = cr.modules.service(Policies.class);
        for (String f : List.of("Fin", "Fin/Pay", "Ops", "Legal", "Race", "Spot", "Spot/In", "Ver", "Ver2"))
            cr.folders.create(admin, f, null, null);
    }

    @AfterAll void stop() { db.close(); }

    @Test @SuppressWarnings("unchecked")
    void po1RenameAndMoveKeepPolicies() {
        String ai = (String) policies.save(admin, null, Map.of("name", "Fin AI", "kind", "ai", "folders", List.of("Fin")), null).get("id");
        String sub = (String) policies.save(admin, null, Map.of("name", "Pay code", "kind", "code", "folders", List.of("Fin/Pay")), null).get("id");
        cr.checkin(admin, "Fin/Pay/Run.flow.json", RepositoryLifecycleTest.flow("run"), "v1", true, null);

        cr.folders.rename(admin, "Fin", "Finance", null);
        assertEquals(List.of("Finance"), policies.get(admin, ai).get("folders"));
        assertEquals(List.of("Finance/Pay"), policies.get(admin, sub).get("folders"), "a folder below the renamed one moves too");
        assertEquals("Fin AI", policies.guardrailsFor("Finance/Pay/Run.flow.json").get("name"), "the agent keeps its AI guardrails");
        assertEquals(List.of(), policies.get(admin, ai).get("missing_folders"));

        // a move into another folder
        cr.folders.rename(admin, "Finance/Pay", "Ops/Pay", null);
        assertEquals(List.of("Ops/Pay"), policies.get(admin, sub).get("folders"));
        assertEquals("Pay code", cr.modules.service(com.oneofficeautomation.modules.governance.CodeAnalysis.class).policyFor("Ops/Pay/Run.flow.json").get("name"));
        List<Map<String, Object>> v = policies.versions(admin, sub);
        assertTrue(String.valueOf(v.get(0).get("note")).contains("Finance/Pay moved to Ops/Pay"), "the move is a version of its own");
        assertTrue(db.query("SELECT action FROM audit WHERE action = 'policy.folders_moved' AND object_id = ?", sub).size() >= 2);

        // a folder that has gone is shown as missing, and kept when the policy is saved again
        cr.folders.create(admin, "Gone", null, null);
        String gone = (String) policies.save(admin, null, Map.of("name", "Gone code", "kind", "code", "folders", List.of("Gone")), null).get("id");
        cr.folders.delete(admin, "Gone", null);
        assertEquals(List.of("Gone"), policies.get(admin, gone).get("missing_folders"));
        assertEquals("ok", code(() -> policies.save(admin, gone, Map.of("name", "Gone code", "folders", List.of("Gone")), null)));
    }

    @Test @SuppressWarnings("unchecked")
    void po2StoppedKeepsToThePeriodAndFolders() {
        String id = (String) policies.save(admin, null, Map.of("name", "Legal AI", "kind", "ai", "folders", List.of("Legal")), null).get("id");
        Instant t = Instant.now().minus(Duration.ofDays(3));
        run("lr1", "Legal/A.flow.json", "{\"code\":\"AI.MODEL_NOT_ALLOWED\",\"message\":\"no\"}", t);
        run("lr2", "Legal/A.flow.json", "{\"code\":\"EXCEL.NOT_FOUND\",\"message\":\"AI.MODEL_NOT_ALLOWED in the text\"}", t);
        run("lr3", "LegalOther/A.flow.json", "{\"code\":\"AI.MODEL_NOT_ALLOWED\",\"message\":\"no\"}", t);   // not below Legal/
        db.update("INSERT INTO ai_calls (id, run_id, bot_path, ts, masked) VALUES (?,?,?,?,?)", "lc1", "lr1", "Legal/A.flow.json", t, "{\"EMAIL\":2}");
        db.update("INSERT INTO ai_calls (id, run_id, bot_path, ts, masked) VALUES (?,?,?,?,?)", "lc2", "lr1", "Legal/A.flow.json", t.plus(Duration.ofDays(2)), "{\"EMAIL\":7}");
        Map<String, Object> s = policies.stopped(admin, id, Map.of("days", "30"));
        assertEquals(1, s.get("stopped_total"));
        assertEquals(Map.of("EMAIL", 9L), s.get("masked"));
        // a period that ends before the later masked call does not count it (the end time was ignored before)
        Map<String, Object> early = policies.stopped(admin, id, Map.of("from", t.minusSeconds(60).toString(), "to", t.plusSeconds(60).toString()));
        assertEquals(Map.of("EMAIL", 2L), early.get("masked"));
        assertEquals(1L, early.get("calls_masked"));
    }

    @Test
    void po3OnePolicyPerFolderUnderConcurrencyAndFoldersChecked() throws Exception {
        assertEquals("CR.BAD_INPUT", code(() -> policies.save(admin, null, Map.of("name", "Nowhere", "kind", "code", "folders", List.of("No/Such")), null)), "a folder that does not exist");
        policies.save(admin, null, Map.of("name", "Spot code", "kind", "code", "folders", List.of("Spot")), null);
        assertEquals("CR.CONFLICT", code(() -> policies.save(admin, null, Map.of("name", "Spot again", "kind", "code", "folders", List.of("Spot")), null)));
        assertEquals("ok", code(() -> policies.save(admin, null, Map.of("name", "Spot inner", "kind", "code", "folders", List.of("Spot/In")), null)), "a folder below has its own");

        // many saves of the same folder (and the same name) at once: exactly one wins each
        ExecutorService pool = Executors.newFixedThreadPool(6);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<String>> folderTries = new ArrayList<>(), nameTries = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            int n = i;
            folderTries.add(pool.submit(() -> { go.await(); return code(() -> policies.save(admin, null, Map.of("name", "Race " + n, "kind", "ai", "folders", List.of("Race")), null)); }));
        }
        for (int i = 0; i < 6; i++)
            nameTries.add(pool.submit(() -> { go.await(); return code(() -> policies.save(admin, null, Map.of("name", "Same name", "kind", "code"), null)); }));
        go.countDown();
        int folderOk = 0, nameOk = 0;
        for (Future<String> f : folderTries) if ("ok".equals(f.get(30, TimeUnit.SECONDS))) folderOk++;
        for (Future<String> f : nameTries) if ("ok".equals(f.get(30, TimeUnit.SECONDS))) nameOk++;
        pool.shutdown();
        assertEquals(1, folderOk, "one AI guardrails policy for Race");
        assertEquals(1, nameOk, "one policy called Same name");
        assertEquals(1L, ((Number) db.one("SELECT COUNT(*) AS n FROM policies WHERE kind = 'ai' AND folders LIKE '%\"Race\"%'").get("n")).longValue());
        assertEquals(1L, ((Number) db.one("SELECT COUNT(*) AS n FROM policies WHERE LOWER(name) = 'same name'").get("n")).longValue());
    }

    @Test @SuppressWarnings("unchecked")
    void po3VersionsAndRestore() {
        Map<String, Object> p = policies.save(admin, null, Map.of("name", "Versioned", "kind", "code", "description", "first", "folders", List.of("Ver")), null);
        String id = (String) p.get("id");
        assertEquals(1, p.get("version"));
        Map<String, Object> p2 = policies.save(admin, id, Map.of("name", "Versioned", "description", "second", "folders", List.of("Ver", "Ver2"), "version", 1), null);
        assertEquals(2, p2.get("version"));
        // a save that started from version 1 is now stale
        assertEquals("CR.CONFLICT", code(() -> policies.save(admin, id, Map.of("name", "Versioned", "description", "stale", "version", 1), null)));
        List<Map<String, Object>> v = policies.versions(admin, id);
        assertEquals(List.of(2, 1), v.stream().map(x -> ((Number) x.get("version")).intValue()).toList());

        // restore version 1: description and folders come back; a folder gone since is left out
        cr.folders.create(admin, "Ver3", null, null);
        policies.save(admin, id, Map.of("name", "Versioned", "description", "third", "folders", List.of("Ver3")), null);
        db.update("UPDATE policy_versions SET folders = ? WHERE policy_id = ? AND version = 1", "[\"Ver\",\"Vanished\"]", id);
        Map<String, Object> r = policies.restore(admin, id, 1, null);
        assertEquals("first", r.get("description"));
        assertEquals(List.of("Ver"), r.get("folders"));
        assertEquals(List.of("Vanished"), r.get("left_out"));
        assertEquals(4, r.get("version"));
        assertEquals("restored from version 1", policies.versions(admin, id).get(0).get("note"));
        assertEquals("CR.NOT_FOUND", code(() -> policies.restore(admin, id, 99, null)));
    }

    void run(String id, String bot, String error, Instant created) {
        db.update("INSERT INTO runs (id, bot_path, version, device_id, status, requested_by, source, created, error, cancel_requested, pause_requested) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
            id, bot, 1, "dev_x", "failed", "admin", "manual", created, error, false, false);
    }
}
