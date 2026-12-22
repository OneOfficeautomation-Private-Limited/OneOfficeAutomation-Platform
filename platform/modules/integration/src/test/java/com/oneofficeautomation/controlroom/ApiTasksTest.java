package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.modules.integration.ApiTasks;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Run review part 2, A1-A10 (22 Dec 2026): Agent APIs keep to folders, tokens overlap and expire, caller addresses and
 * calls a minute are limited, an Idempotency-Key returns the first run, an API changes in place with an active owner,
 * and every call, refused ones with the reason, is in its history.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ApiTasksTest {
    Db db; ControlRoom cr; ControlRoom.User admin, fran; ApiTasks apis;

    @SuppressWarnings("unchecked")
    static Map<String, Object> greet(String id) {
        return (Map<String, Object>) JsonLite.parse("{\"kind\":\"TaskBot\",\"id\":\"" + id + "\",\"name\":\"" + id + "\",\"description\":\"t\","
            + "\"variables\":[{\"name\":\"name\",\"type\":\"String\",\"direction\":\"input\"},{\"name\":\"msg\",\"type\":\"String\",\"direction\":\"output\"}],"
            + "\"steps\":[{\"id\":\"s1\",\"action\":\"core/set\",\"args\":{\"variable\":\"msg\",\"value\":\"Hello ${name}\"}}]}");
    }

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-apitasks");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        apis = cr.modules.service(ApiTasks.class);
        cr.checkin(admin, "Sales/Greet.flow.json", greet("sales-greet"), "v1", true, null);
        cr.checkin(admin, "HR/Greet.flow.json", greet("hr-greet"), "v1", true, null);
        fran = RepositoryLifecycleTest.person(cr, admin, "fran", "bot_creator");
        RepositoryLifecycleTest.person(cr, admin, "olly", "bot_creator");
        RepositoryLifecycleTest.person(cr, admin, "vic", "viewer");
        cr.folders.setPermissions(admin, "HR", List.of(Map.of("principal", "user:admin", "access", "manage"), Map.of("principal", "user:olly", "access", "run")), null);
        RepositoryLifecycleTest.person(cr, admin, "api-maker", "bot_creator");
        cr.folders.setPermissions(admin, "Sales", List.of(Map.of("principal", "user:api-maker", "access", "run"), Map.of("principal", "user:fran", "access", "run"), Map.of("principal", "user:olly", "access", "run"),
            Map.of("principal", "user:admin", "access", "manage")), null);
    }

    @AfterAll void stop() { db.close(); }

    Map<String, Object> make(String name, String path) {
        return apis.create(admin, new HashMap<>(Map.of("name", name, "bot_path", path, "serverless", true, "timeout_seconds", 30)), null);
    }

    static String code(Executable e) { return assertThrows(OoaException.class, e::run).code(); }
    interface Executable { void run(); }

    @Test
    void foldersDecideWhatIsListedAndChanged() {
        Map<String, Object> hr = make("HR greet", "HR/Greet.flow.json"), sales = make("Sales greet", "Sales/Greet.flow.json");
        String hrId = (String) hr.get("id");
        List<String> hers = apis.list(fran).stream().map(t -> (String) t.get("id")).toList();
        assertTrue(hers.contains(sales.get("id")));
        assertFalse(hers.contains(hrId), "HR is not hers: not listed");
        assertEquals("CR.NOT_FOUND", code(() -> apis.get(fran, hrId)));
        assertEquals("CR.NOT_FOUND", code(() -> apis.newToken(fran, hrId, Map.of(), null)));
        assertEquals("CR.NOT_FOUND", code(() -> apis.setEnabled(fran, hrId, false, null)));
        assertEquals("CR.NOT_FOUND", code(() -> apis.delete(fran, hrId, "tidy", null)));
        assertEquals("CR.NOT_FOUND", code(() -> apis.update(fran, hrId, Map.of("name", "x"), null)));
        assertEquals("CR.NOT_FOUND", code(() -> apis.history(fran, hrId, Map.of())));
        assertEquals("CR.FORBIDDEN", code(() -> apis.list(ControlRoom.user(db.one("SELECT * FROM users WHERE username = 'vic'")))));
        // the refusals are audited with the API's name
        assertTrue(db.query("SELECT details FROM audit WHERE action = 'apitask.delete' AND result = 'denied' AND object_id = ?", hrId).stream()
            .anyMatch(r -> String.valueOf(r.get("details")).contains("HR greet")));
        // bulk: per-item results, the refused one does not stop the others
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> res = (List<Map<String, Object>>) apis.bulk(fran, Map.of("action", "off", "ids", List.of(hrId, sales.get("id")), "reason", "maintenance"), null).get("results");
        assertEquals(List.of(false, true), res.stream().map(r -> r.get("ok")).toList());
        assertEquals(Boolean.TRUE, db.one("SELECT enabled FROM api_tasks WHERE id = ?", hrId).get("enabled"));
        assertEquals(Boolean.FALSE, db.one("SELECT enabled FROM api_tasks WHERE id = ?", sales.get("id")).get("enabled"));
        assertTrue(String.valueOf(db.one("SELECT details FROM audit WHERE action = 'apitask.disable' AND object_id = ?", sales.get("id")).get("details")).contains("maintenance"));
    }

    @Test
    void aNewTokenMayOverlapTheOldOneAndTokensExpire() {
        Map<String, Object> t = make("Overlap", "Sales/Greet.flow.json");
        String id = (String) t.get("id"), first = (String) t.get("token");
        String second = (String) apis.newToken(admin, id, Map.of("overlap_minutes", 60, "reason", "rotation"), null).get("token");
        assertTrue(apis.run(id, first, Map.of("name", "A"), "10.0.0.1").getKey(), "the old token still works within the overlap");
        assertTrue(apis.run(id, second, Map.of("name", "B"), "10.0.0.1").getKey());
        String third = (String) apis.newToken(admin, id, Map.of(), null).get("token");
        assertEquals("CR.UNAUTHENTICATED", code(() -> apis.run(id, second, Map.of(), null)), "no overlap: the old token stops at once");
        assertEquals("CR.UNAUTHENTICATED", code(() -> apis.run(id, first, Map.of(), null)));
        // an expiry in the past is refused when set; an expired token is refused with its reason
        assertEquals("CR.BAD_INPUT", code(() -> apis.update(admin, id, Map.of("token_expires", "2020-01-01"), null)));
        apis.update(admin, id, Map.of("token_expires", Instant.now().plusSeconds(3600).toString()), null);
        assertTrue(apis.run(id, third, Map.of(), null).getKey());
        db.update("UPDATE api_tasks SET token_expires = ? WHERE id = ?", Instant.now().minusSeconds(5), id);
        OoaException e = assertThrows(OoaException.class, () -> apis.run(id, third, Map.of(), null));
        assertEquals("CR.UNAUTHENTICATED", e.code());
        assertTrue(e.getMessage().contains("expired"), e.getMessage());
        Map<String, Object> h = apis.history(admin, id, Map.of());
        assertTrue(String.valueOf(h.get("refused_by_reason")).contains("token expired"), String.valueOf(h.get("refused_by_reason")));
        assertTrue(String.valueOf(h.get("refused_by_reason")).contains("wrong token"));
        assertTrue(String.valueOf(db.one("SELECT details FROM audit WHERE action = 'apitask.new_token' AND object_id = ? ORDER BY seq", id).get("details")).contains("rotation"));
    }

    @Test
    void callerAddressesAndCallsAMinute() {
        Map<String, Object> t = make("Allow", "Sales/Greet.flow.json");
        String id = (String) t.get("id"), token = (String) t.get("token");
        assertEquals("CR.BAD_INPUT", code(() -> apis.update(admin, id, Map.of("allow_from", "example.com"), null)));
        assertEquals("CR.BAD_INPUT", code(() -> apis.update(admin, id, Map.of("allow_from", "10.0.0.0/33"), null)));
        Map<String, Object> v = apis.update(admin, id, Map.of("allow_from", "203.0.113.7\n10.1.2.3/16, 2001:db8::/32"), null);
        assertEquals(List.of("203.0.113.7", "10.1.0.0/16", "2001:db8:0:0:0:0:0:0/32"), v.get("allow_from"));
        assertTrue(apis.run(id, token, Map.of(), "203.0.113.7").getKey());
        assertTrue(apis.run(id, token, Map.of(), "10.1.200.9").getKey());
        assertTrue(apis.run(id, token, Map.of(), "2001:db8:5::1").getKey());
        assertTrue(apis.run(id, token, Map.of(), "::ffff:10.1.0.5").getKey(), "an IPv4 address written as IPv6");
        assertEquals("CR.FORBIDDEN", code(() -> apis.run(id, token, Map.of(), "10.2.0.1")));
        assertEquals("CR.FORBIDDEN", code(() -> apis.run(id, token, Map.of(), "2001:db9::1")));
        assertEquals("CR.FORBIDDEN", code(() -> apis.run(id, token, Map.of(), null)));
        apis.update(admin, id, Map.of("allow_from", ""), null);
        // at most 2 calls a minute
        Map<String, Object> l = make("Limited", "Sales/Greet.flow.json");
        String lid = (String) l.get("id"), lt = (String) l.get("token");
        apis.update(admin, lid, Map.of("per_minute", 2), null);
        apis.run(lid, lt, Map.of(), null);
        apis.run(lid, lt, Map.of(), null);
        assertEquals("CR.RATE_LIMITED", code(() -> apis.run(lid, lt, Map.of(), null)));
        Map<String, Object> h = apis.history(admin, lid, Map.of());
        assertEquals(2L, ((Number) ((Map<?, ?>) h.get("counts")).get("ok")).longValue());
        assertEquals(1L, ((Number) ((Map<?, ?>) h.get("counts")).get("refused")).longValue());
        assertEquals(1, ((Number) apis.get(admin, lid).get("refused")).intValue());
    }

    @Test
    void anIdempotencyKeyReturnsTheFirstRun() {
        Map<String, Object> t = make("Once", "Sales/Greet.flow.json");
        String id = (String) t.get("id"), token = (String) t.get("token");
        var a = apis.run(id, token, Map.of("name", "A"), null, "order-17", false);
        var b = apis.run(id, token, Map.of("name", "A"), null, "order-17", false);
        assertEquals(a.getValue().get("run_id"), b.getValue().get("run_id"));
        assertEquals(Boolean.TRUE, b.getValue().get("repeated"));
        var c = apis.run(id, token, Map.of("name", "A"), null, "order-18", false);
        assertNotEquals(a.getValue().get("run_id"), c.getValue().get("run_id"));
        assertEquals(2L, cr.count("SELECT COUNT(*) AS n FROM runs WHERE source = 'api_task:" + id + "'"));
        // after 24 hours the key starts a new run
        db.update("UPDATE api_task_calls SET called = ? WHERE task_id = ?", Instant.now().minusSeconds(25 * 3600), id);
        var d = apis.run(id, token, Map.of("name", "A"), null, "order-17", false);
        assertNotEquals(a.getValue().get("run_id"), d.getValue().get("run_id"));
        // async: 202 at once with the address to ask again
        var e = apis.run(id, token, Map.of("name", "A"), null, null, true);
        assertFalse(e.getKey());
        assertEquals("/api/apitasks/" + id + "/runs/" + e.getValue().get("run_id"), e.getValue().get("poll_url"));
    }

    @Test
    void changeInPlaceAndTheOwner() {
        Map<String, Object> t = make("Change me", "Sales/Greet.flow.json");
        String id = (String) t.get("id"), token = (String) t.get("token");
        Map<String, Object> v = apis.update(admin, id, Map.of("name", "Changed", "timeout_seconds", 45, "owner", "fran"), null);
        assertEquals("Changed", v.get("name"));
        assertEquals(45, ((Number) v.get("timeout_seconds")).intValue());
        assertEquals("fran", v.get("owner"));
        assertEquals("admin", v.get("created_by"), "who made it is kept");
        assertEquals("CR.BAD_INPUT", code(() -> apis.update(admin, id, Map.of("timeout_seconds", 999), null)));
        assertEquals("CR.FORBIDDEN", code(() -> apis.update(admin, id, Map.of("owner", "vic"), null)), "a viewer may not start runs");
        assertEquals("CR.NOT_FOUND", code(() -> apis.update(admin, id, Map.of("device_id", "nope"), null)));
        ControlRoom.User maker = new ControlRoom.User("api-maker", "api-maker", "bot_creator", "api-maker", false);
        String own = (String) apis.create(maker, new HashMap<>(Map.of("name", "Maker's", "bot_path", "Sales/Greet.flow.json", "device_id", v.get("device_id"))), null).get("id");
        assertEquals("CR.FORBIDDEN", code(() -> apis.update(maker, own, Map.of("owner", "admin"), null)), "or its calls would run as the administrator");
        assertEquals("api-maker", db.one("SELECT created_by FROM api_tasks WHERE id = ?", own).get("created_by"));
        var r = apis.run(id, token, Map.of("name", "Z"), null);
        assertEquals("fran", db.one("SELECT requested_by FROM runs WHERE id = ?", r.getValue().get("run_id")).get("requested_by"), "calls run as the owner");
        // an owner without Run on the folder is refused
        Map<String, Object> hr = make("HR change", "HR/Greet.flow.json");
        assertEquals("CR.FORBIDDEN", code(() -> apis.update(admin, (String) hr.get("id"), Map.of("owner", "fran"), null)));
        // a disabled owner: calls are refused with the reason; a disabled person cannot be made the owner
        db.update("UPDATE users SET enabled = FALSE WHERE username = 'fran'");
        try {
            assertEquals(Boolean.FALSE, apis.get(admin, id).get("owner_enabled"));
            OoaException e = assertThrows(OoaException.class, () -> apis.run(id, token, Map.of(), null));
            assertTrue(e.getMessage().contains("disabled"), e.getMessage());
            assertEquals("CR.FORBIDDEN", code(() -> apis.update(admin, (String) hr.get("id"), Map.of("owner", "fran"), null)));
            apis.update(admin, id, Map.of("owner", "olly"), null);
            assertTrue(apis.run(id, token, Map.of(), null).getKey());
        } finally { db.update("UPDATE users SET enabled = TRUE WHERE username = 'fran'"); }
        assertTrue(String.valueOf(db.one("SELECT details FROM audit WHERE action = 'apitask.change' AND object_id = ? ORDER BY seq", id).get("details")).contains("Changed"));
        // delete with a reason: the API and its history go, the audit keeps the name and reason
        apis.delete(admin, id, "no longer used", null);
        assertEquals(0L, cr.count("SELECT COUNT(*) AS n FROM api_task_calls WHERE task_id = '" + id + "'"));
        String d = String.valueOf(db.one("SELECT details FROM audit WHERE action = 'apitask.delete' AND object_id = ? AND result = 'ok'", id).get("details"));
        assertTrue(d.contains("Changed") && d.contains("no longer used"), d);
    }
}
