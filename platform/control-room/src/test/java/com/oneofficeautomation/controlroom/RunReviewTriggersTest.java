package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.function.Executable;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Run review, trigger items (21 Dec 2026): a trigger sends its runs to a pool, with its runner as first choice (S19);
 * runs as a person picked when it is made (S20); keeps to its limits: runs at once, duplicates, gathering events,
 * active hours (S21); and a webhook secret is replaced with the old one working for a while (S22).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RunReviewTriggersTest {
    Db db; ControlRoom cr; ControlRoom.User admin; String device, spare, pool;

    static String code(Executable e) { return assertThrows(OoaException.class, e).code(); }

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-run-review-trg");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        cr.checkin(admin, "Ops/Hook.flow.json", KernelTestKit.flow("Hook"), "v1", true, null);
        device = (String) cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "PC-1", "pc-1", "Windows 11", "0.2.0", null).get("device_id");
        spare = (String) cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "PC-2", "pc-2", "Windows 11", "0.2.0", null).get("device_id");
        pool = (String) cr.platform.savePool(admin, null, "spare pool", "", List.of(spare), null).get("id");
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    Map<String, Object> hook(Map<String, Object> extra) {
        Map<String, Object> t = new HashMap<>(Map.of("name", "H " + UUID.randomUUID(), "bot_path", "Ops/Hook.flow.json", "device_id", device, "kind", "webhook"));
        t.putAll(extra);
        return cr.createTrigger(admin, t, null);
    }

    Map<String, Object> call(String tid, String secret, String body) {
        return cr.webhook(tid, h -> h.equalsIgnoreCase("X-OOA-Secret") ? secret : null, body.getBytes(StandardCharsets.UTF_8), "application/json", null).body();
    }

    Map<String, Object> trg(String tid) { return db.one("SELECT * FROM triggers WHERE id = ?", tid); }
    long runsOf(String tid) { return db.query("SELECT f.id FROM trigger_firings f WHERE f.trigger_id = ? AND f.outcome = 'started'", tid).size(); }

    @Test void aTriggerFallsBackToItsPoolWhenItsRunnerIsDisabled() {
        Map<String, Object> made = hook(Map.of("pool_id", pool));
        String tid = (String) made.get("id");
        db.update("UPDATE devices SET enabled = FALSE WHERE id = ?", device);
        try {
            Map<String, Object> r = call(tid, (String) made.get("secret"), "{}");
            assertEquals(spare, db.one("SELECT device_id FROM runs WHERE id = ?", r.get("run_id")).get("device_id"), "the pool's runner took it");
            assertNotNull(db.one("SELECT seq FROM audit WHERE action = 'trigger.failover' AND object_id = ?", tid));
        } finally { db.update("UPDATE devices SET enabled = TRUE WHERE id = ?", device); }
        // only a pool: no runner given
        String onlyPool = (String) hook(new HashMap<>(Map.of("device_id", "", "pool_id", pool))).get("id");
        assertNull(trg(onlyPool).get("device_id"));
        assertEquals("CR.NOT_FOUND", code(() -> hook(Map.of("pool_id", "no-pool"))));
    }

    @Test void runAsIsCheckedWhenTheTriggerIsMade() {
        RepositoryLifecycleTest.person(cr, admin, "sam", "bot_creator");
        // the maker needs sam's grant to run as sam (X2/S20)
        assertEquals("CR.FORBIDDEN", code(() -> cr.createTrigger(RepositoryLifecycleTest.person(cr, admin, "maker", "bot_creator"),
                new HashMap<>(Map.of("name", "As sam", "bot_path", "Ops/Hook.flow.json", "device_id", device, "kind", "webhook", "run_as", "sam")), null)));
    }

    @Test void duplicatesAreIgnoredAndRunsAtOnceAreLimited() {
        Map<String, Object> made = hook(Map.of("dedupe_minutes", 10, "dedupe_field", "payload.order"));
        String tid = (String) made.get("id"), secret = (String) made.get("secret");
        assertNotNull(call(tid, secret, "{\"order\":\"A1\"}").get("run_id"));
        assertEquals(Boolean.TRUE, call(tid, secret, "{\"order\":\"A1\"}").get("duplicate"));
        assertNotNull(call(tid, secret, "{\"order\":\"B2\"}").get("run_id"), "another order starts");
        assertEquals(1, db.query("SELECT id FROM trigger_firings WHERE trigger_id = ? AND outcome = 'duplicate'", tid).size());

        Map<String, Object> busy = hook(Map.of("max_running", 1));
        String bid = (String) busy.get("id");
        assertNotNull(call(bid, (String) busy.get("secret"), "{}").get("run_id"));
        assertNotNull(call(bid, (String) busy.get("secret"), "{}").get("held_until"), "one run is going: the next waits");
        assertEquals(1, db.query("SELECT id FROM trigger_pending WHERE trigger_id = ? AND status = 'held'", bid).size());
        // the first run ends; the held event starts when it is due
        db.update("UPDATE runs SET status = 'success' WHERE id IN (SELECT run_id FROM trigger_firings WHERE trigger_id = ?)", bid);
        db.update("UPDATE trigger_pending SET next_try = ? WHERE trigger_id = ?", ControlRoom.now().minusSeconds(1), bid);
        assertEquals(1, cr.triggerPollers.releaseDue());
        assertEquals(2, runsOf(bid));
        assertEquals(0, db.query("SELECT id FROM trigger_pending WHERE trigger_id = ?", bid).size());
        assertEquals("CR.BAD_INPUT", code(() -> hook(Map.of("max_running", 500))));
    }

    @Test void eventsAreGatheredIntoOneRunAndActiveHoursHoldThem() {
        Map<String, Object> made = hook(Map.of("batch_seconds", 60));
        String tid = (String) made.get("id"), secret = (String) made.get("secret");
        for (int i = 0; i < 3; i++) assertNotNull(call(tid, secret, "{\"n\":" + i + "}").get("batched_until"));
        assertEquals(0, runsOf(tid));
        db.update("UPDATE trigger_pending SET next_try = ? WHERE trigger_id = ?", ControlRoom.now().minusSeconds(1), tid);
        cr.triggerPollers.releaseDue();
        assertEquals(1, runsOf(tid), "three events, one run");
        assertEquals(0, db.query("SELECT id FROM trigger_pending WHERE trigger_id = ?", tid).size());

        // active hours: closed at 03:00 for 09:00-17:00; open at 10:00; a window over midnight
        Map<String, Object> t = Map.of("active_from", "09:00", "active_to", "17:00", "time_zone", "UTC");
        assertEquals(Instant.parse("2027-01-10T09:00:00Z"), ControlRoom.triggerOpens(t, Instant.parse("2027-01-10T03:00:00Z")));
        assertNull(ControlRoom.triggerOpens(t, Instant.parse("2027-01-10T10:00:00Z")));
        assertEquals(Instant.parse("2027-01-11T09:00:00Z"), ControlRoom.triggerOpens(t, Instant.parse("2027-01-10T17:30:00Z")));
        Map<String, Object> night = Map.of("active_from", "22:00", "active_to", "06:00");
        assertNull(ControlRoom.triggerOpens(night, Instant.parse("2027-01-10T23:00:00Z")));
        assertEquals("CR.BAD_INPUT", code(() -> hook(Map.of("active_from", "09:00"))));
        assertEquals("CR.BAD_INPUT", code(() -> hook(Map.of("active_from", "9am", "active_to", "17:00"))));
    }

    @Test void aReplacedWebhookSecretKeepsTheOldOneForTheOverlap() {
        Map<String, Object> made = hook(Map.of());
        String tid = (String) made.get("id"), old = (String) made.get("secret");
        Map<String, Object> repl = cr.replaceWebhookSecret(admin, tid, 2, null);
        String fresh = (String) repl.get("secret");
        assertNotEquals(old, fresh);
        assertNotNull(call(tid, fresh, "{}").get("run_id"));
        assertNotNull(call(tid, old, "{}").get("run_id"), "the old secret still works during the overlap");
        db.update("UPDATE triggers SET old_secret_until = ? WHERE id = ?", ControlRoom.now().minusSeconds(1), tid);
        assertEquals("CR.FORBIDDEN", code(() -> call(tid, old, "{}")));
        cr.replaceWebhookSecret(admin, tid, 0, null);
        assertEquals("CR.FORBIDDEN", code(() -> call(tid, fresh, "{}")), "no overlap: the replaced secret stops at once");
        assertNotNull(db.one("SELECT seq FROM audit WHERE action = 'trigger.secret_replace' AND object_id = ?", tid));
        assertEquals("CR.BAD_INPUT", code(() -> cr.replaceWebhookSecret(admin, tid, 500, null)));
    }
}
