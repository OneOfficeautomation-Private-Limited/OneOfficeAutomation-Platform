package com.oneofficeautomation.cli;

import com.oneofficeautomation.controlroom.*;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/** One CommandCenter platform features: API keys, roles, settings, runner pools, work queues, callbacks, calendars, toolkits. */
class PlatformTest {
    static UnifiedServerTest.Res call(String base, String method, String path, Object body, String bearer) throws Exception {
        return UnifiedServerTest.call(base, method, path, body, bearer, null);
    }

    @SuppressWarnings("unchecked")
    @Test void queuesPoolsKeysRolesAndCallbacks() throws Exception {
        Path data = Files.createTempDirectory("ooa-pf-data"), agentHome = Files.createTempDirectory("ooa-pf-agent");
        Db db = Db.embedded(data);
        ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        String pw = cr.bootstrap();
        ControlRoomServer server = new ControlRoomServer(cr, "127.0.0.1", 0);
        server.start();
        String base = "http://127.0.0.1:" + server.port();
        List<String> callbacks = new CopyOnWriteArrayList<>();
        HttpServer hook = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        hook.createContext("/done", ex -> { callbacks.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)); ex.sendResponseHeaders(204, -1); ex.close(); });
        hook.start();
        com.oneofficeautomation.agent.Agent agent = null;
        try {
            String t0 = (String) call(base, "POST", "/api/auth/login", Map.of("username", "admin", "password", pw), null).json().get("token");
            call(base, "POST", "/api/auth/password", Map.of("current", pw, "new", "Platform-Passw0rd-1"), t0);
            String admin = (String) call(base, "POST", "/api/auth/login", Map.of("username", "admin", "password", "Platform-Passw0rd-1"), null).json().get("token");

            // ---- API keys ----
            Map<String, Object> key = call(base, "POST", "/api/apikeys", Map.of("name", "ci", "days", 30), admin).json();
            String apiKey = (String) key.get("key");
            assertTrue(apiKey.startsWith("ooak_"));
            assertEquals("admin", call(base, "GET", "/api/auth/me", null, apiKey).json().get("username"), "an API key signs in as its owner");
            assertFalse(call(base, "GET", "/api/apikeys", null, admin).body().contains(apiKey), "only the hash is stored");

            // ---- custom role ----
            assertEquals(200, call(base, "PUT", "/api/roles/queue_clerk", Map.of("description", "Adds work", "permissions", List.of("queues.view", "queues.work")), admin).status());
            String tmp = (String) call(base, "POST", "/api/users", Map.of("username", "clerk1", "role", "queue_clerk"), admin).json().get("temporary_password");
            String clerkT = (String) call(base, "POST", "/api/auth/login", Map.of("username", "clerk1", "password", tmp), null).json().get("token");
            call(base, "POST", "/api/auth/password", Map.of("current", tmp, "new", "Clerk-Passw0rd-11"), clerkT);
            String clerk = (String) call(base, "POST", "/api/auth/login", Map.of("username", "clerk1", "password", "Clerk-Passw0rd-11"), null).json().get("token");
            assertEquals(List.of("queues.view", "queues.work"), call(base, "GET", "/api/auth/me", null, clerk).json().get("permissions"));
            assertEquals(403, call(base, "GET", "/api/users", null, clerk).status(), "a custom role grants only its permissions");
            assertEquals(409, call(base, "DELETE", "/api/roles/queue_clerk", null, admin).status(), "roles in use cannot be deleted");

            // ---- settings ----
            assertEquals("Maintenance on Friday", call(base, "PUT", "/api/settings", Map.of("announcement", "Maintenance on Friday"), admin).json().get("announcement"));
            assertEquals(400, call(base, "PUT", "/api/settings", Map.of("no_such", 1), admin).status());

            // ---- agent, runner, pool ----
            Map<String, Object> flow = (Map<String, Object>) JsonLite.parse("{\"kind\":\"TaskBot\",\"id\":\"invoice_worker\",\"name\":\"Invoice worker\","
                    + "\"variables\":[{\"name\":\"work_item\",\"type\":\"Dictionary\",\"direction\":\"input\"},{\"name\":\"total\",\"type\":\"Number\",\"direction\":\"output\"}],"
                    + "\"steps\":[{\"id\":\"s1\",\"action\":\"core/if\",\"args\":{\"condition\":{\"op\":\"eq\",\"left\":\"$work_item.kind\",\"right\":\"bad\"}},"
                    + "\"children\":[{\"id\":\"s2\",\"action\":\"core/throw\",\"args\":{\"code\":\"BUSINESS.BAD_ITEM\",\"message\":\"bad item\"}}],\"else\":[]},"
                    + "{\"id\":\"s3\",\"action\":\"core/set\",\"args\":{\"variable\":\"total\",\"value\":\"$work_item.amount\"}}]}");
            call(base, "POST", "/api/repo/checkin", Map.of("production", true, "path", "Finance/Invoice worker.flow.json", "flow", flow, "comment", "v1"), admin);
            agent = Ooa.startLocalAgent(cr, base, agentHome.resolve("agent.json"), agentHome.resolve("work"));
            String deviceId = (String) ((Map<String, Object>) ((List<Object>) call(base, "GET", "/api/devices", null, admin).json().get("devices")).get(0)).get("id");
            String pool = (String) call(base, "POST", "/api/pools", Map.of("name", "Finance runners", "devices", List.of(deviceId)), admin).json().get("id");

            // ---- run on a pool, with priority and a callback, started with the API key ----
            String hookUrl = "http://127.0.0.1:" + hook.getAddress().getPort() + "/done";
            Map<String, Object> started = call(base, "POST", "/api/runs", Map.of("bot_path", "Finance/Invoice worker.flow.json", "pool_id", pool, "priority", 5,
                    "callback_url", hookUrl, "inputs", Map.of("work_item", Map.of("amount", 42))), apiKey).json();
            String runId = (String) started.get("run_id");
            assertNotNull(runId, String.valueOf(started));
            assertTrue(ControlRoomE2ETest.until(() -> callbacks.stream().anyMatch(c -> c.contains(runId) && c.contains("\"status\":\"success\"") && c.contains("42")), 60000),
                    "the callback receives the result: " + callbacks);

            // ---- work queue processed by the pool, with a retry for a failing item ----
            String qid = (String) call(base, "POST", "/api/queues", Map.of("name", "Invoices", "bot_path", "Finance/Invoice worker.flow.json", "pool_id", pool,
                    "max_attempts", 2, "sla_minutes", 60), admin).json().get("id");
            Map<String, Object> added = call(base, "POST", "/api/queues/" + qid + "/items", Map.of("items", List.of(
                    Map.of("_reference", "INV-1", "amount", 10), Map.of("_reference", "INV-2", "kind", "bad"), Map.of("_reference", "INV-3", "amount", 30, "_priority", 9))), clerk).json();
            assertEquals(3, ((Number) added.get("added")).intValue(), String.valueOf(added));
            assertEquals(403, call(base, "DELETE", "/api/queues/" + qid, null, clerk).status(), "the clerk can add work but not delete queues");
            assertEquals(200, call(base, "POST", "/api/queues/" + qid + "/start", null, admin).status());
            assertTrue(ControlRoomE2ETest.until(() -> {
                Map<String, Object> counts = (Map<String, Object>) ((Map<String, Object>) ((List<Object>) call(base, "GET", "/api/queues", null, admin).json().get("queues")).get(0)).get("counts");
                return ((Number) counts.get("success")).intValue() == 2 && ((Number) counts.get("failed")).intValue() == 1;
            }, 120000), "two items succeed, the bad one fails after its retry: " + call(base, "GET", "/api/queues", null, admin).body());
            List<Object> failed = (List<Object>) call(base, "GET", "/api/queues/" + qid + "/items?status=failed", null, admin).json().get("items");
            Map<String, Object> bad = (Map<String, Object>) failed.get(0);
            assertEquals("INV-2", bad.get("reference"));
            assertEquals(2, ((Number) bad.get("attempts")).intValue(), "failed items are retried up to max attempts");
            assertTrue(String.valueOf(bad.get("error")).contains("BUSINESS.BAD_ITEM"));
            Map<String, Object> inv3 = (Map<String, Object>) ((List<Object>) call(base, "GET", "/api/queues/" + qid + "/items?q=INV-3", null, admin).json().get("items")).get(0);
            assertTrue(String.valueOf(inv3.get("result")).contains("30"), "the agent's outputs are kept with the item");
            call(base, "POST", "/api/queues/" + qid + "/items/retry", Map.of("ids", List.of(bad.get("id"))), clerk);
            assertEquals("new", ((Map<String, Object>) ((List<Object>) call(base, "GET", "/api/queues/" + qid + "/items?q=INV-2", null, admin).json().get("items")).get(0)).get("status"),
                    "a failed item can be sent back to the queue");
            call(base, "POST", "/api/queues/" + qid + "/stop", null, admin);

            // ---- G31: an agent works a central queue through its runner (ooa.workload with central on), and the item routes ----
            String bq = (String) call(base, "POST", "/api/queues", Map.of("name", "Claims", "max_attempts", 2), admin).json().get("id");
            Map<String, Object> claimer = (Map<String, Object>) JsonLite.parse("{\"kind\":\"TaskBot\",\"id\":\"claimer\",\"name\":\"Claimer\","
                    + "\"variables\":[{\"name\":\"got\",\"type\":\"Any\",\"direction\":\"output\"},{\"name\":\"dup\",\"type\":\"Any\",\"direction\":\"output\"},{\"name\":\"retry\",\"type\":\"Any\",\"direction\":\"output\"}],"
                    + "\"steps\":[{\"id\":\"a\",\"action\":\"ooa.workload/add_item\",\"args\":{\"queue\":\"Claims\",\"central\":true,\"data\":{\"claim\":\"C-1\"},\"reference\":\"C-1\",\"tags\":[\"motor\"]}},"
                    + "{\"id\":\"b\",\"action\":\"ooa.workload/add_item\",\"args\":{\"queue\":\"Claims\",\"central\":true,\"data\":{\"claim\":\"C-1\"},\"reference\":\"C-1\",\"if_exists\":\"skip\"},\"out\":{\"outcome\":\"dup\"}},"
                    + "{\"id\":\"c\",\"action\":\"ooa.workload/get_next\",\"args\":{\"queue\":\"Claims\",\"central\":true,\"tags\":[\"motor\"],\"wait_seconds\":5},\"out\":{\"item_id\":\"got\"}},"
                    + "{\"id\":\"d\",\"action\":\"ooa.workload/fail\",\"args\":{\"queue\":\"Claims\",\"central\":true,\"item_id\":\"$got\",\"error\":\"no policy\",\"kind\":\"business\"},\"out\":{\"will_retry\":\"retry\"}}]}");
            call(base, "POST", "/api/repo/checkin", Map.of("production", true, "path", "Claims/Claimer.flow.json", "flow", claimer, "comment", "v1"), admin);
            String claimRun = (String) call(base, "POST", "/api/runs", Map.of("bot_path", "Claims/Claimer.flow.json", "pool_id", pool), admin).json().get("run_id");
            assertTrue(ControlRoomE2ETest.until(() -> "success".equals(call(base, "GET", "/api/runs/" + claimRun, null, admin).json().get("status")), 120000),
                    "the agent worked the central queue: " + call(base, "GET", "/api/runs/" + claimRun, null, admin).body());
            Map<String, Object> claim = (Map<String, Object>) ((List<Object>) call(base, "GET", "/api/queues/" + bq + "/items?tag=motor", null, admin).json().get("items")).get(0);
            assertEquals("failed", claim.get("status"), "a business exception is final");
            assertEquals("business", claim.get("error_kind"));
            assertEquals(List.of("motor"), claim.get("tags"));
            assertEquals(1, ((List<Object>) call(base, "GET", "/api/queues/" + bq + "/items", null, admin).json().get("items")).size(), "the second add was skipped");
            String cid = (String) claim.get("id");
            assertEquals(1, ((Number) call(base, "POST", "/api/queues/" + bq + "/items/tag", Map.of("ids", List.of(cid), "add", List.of("checked")), clerk).json().get("changed")).intValue());
            assertEquals(0, ((Number) call(base, "POST", "/api/queues/" + bq + "/items/unlock", Map.of("ids", List.of(cid)), clerk).json().get("unlocked")).intValue(), "not in progress");
            assertEquals(1, ((Number) call(base, "POST", "/api/queues/" + bq + "/items/copy", Map.of("to_queue", "Invoices", "ids", List.of(cid)), clerk).json().get("count")).intValue());
            assertEquals(1, ((Number) call(base, "POST", "/api/queues/" + bq + "/items/purge", Map.of("status", "failed"), clerk).json().get("deleted")).intValue());

            // ---- holiday calendars and schedule ownership ----
            assertEquals(200, call(base, "PUT", "/api/calendars/India%202026", Map.of("dates", List.of("2026-12-25", "2026-01-26")), admin).status());
            assertEquals(400, call(base, "PUT", "/api/calendars/Bad", Map.of("dates", List.of("25/12/2026")), admin).status());
            UnifiedServerTest.Res schRes = call(base, "POST", "/api/schedules", Map.of("name", "Nightly", "bot_path", "Finance/Invoice worker.flow.json", "pool_id", pool,
                    "kind", "daily", "at_time", "02:00", "time_zone", "UTC", "holiday_calendar", "India 2026"), admin);
            String sid = (String) schRes.json().get("id");
            assertNotNull(sid, schRes.body());
            assertEquals(200, call(base, "PUT", "/api/schedules/" + sid, Map.of("name", "Nightly invoices"), admin).status());
            assertTrue(call(base, "GET", "/api/schedules", null, admin).body().contains("Nightly invoices"));

            // ---- toolkits ----
            Map<String, Object> core = (Map<String, Object>) ((List<Object>) call(base, "GET", "/api/toolkits", null, admin).json().get("toolkits")).stream()
                    .filter(t -> "core".equals(((Map<String, Object>) t).get("id"))).findFirst().orElseThrow();
            assertEquals(1, ((Number) core.get("used_by")).intValue(), "the toolkit list shows how many agents use each toolkit");
            assertEquals(400, call(base, "PATCH", "/api/toolkits/core", Map.of("enabled", false), admin).status(), "core cannot be switched off");
            Map<String, Object> f2 = (Map<String, Object>) JsonLite.parse("{\"kind\":\"TaskBot\",\"id\":\"text_agent\",\"name\":\"Text\",\"variables\":[{\"name\":\"r\",\"type\":\"String\"}],"
                    + "\"steps\":[{\"id\":\"s1\",\"action\":\"ooa.string/change_case\",\"args\":{\"text\":\"a\",\"case\":\"upper\"},\"out\":{\"result\":\"r\"}}]}");
            call(base, "POST", "/api/repo/checkin", Map.of("production", true, "path", "Text.flow.json", "flow", f2, "comment", "v1"), admin);
            call(base, "PATCH", "/api/toolkits/ooa.string", Map.of("enabled", false), admin);
            UnifiedServerTest.Res refused = call(base, "POST", "/api/runs", Map.of("bot_path", "Text.flow.json", "device_id", deviceId), admin);
            assertEquals("CR.TOOLKIT_DISABLED", ((Map<String, Object>) refused.json().get("error")).get("code"), "agents using a switched-off toolkit do not run");
            assertEquals(List.of("Text.flow.json"), call(base, "GET", "/api/toolkits/ooa.string/used-by", null, admin).json().get("agents"));

            // ---- revoked keys stop working ----
            call(base, "DELETE", "/api/apikeys/" + key.get("id"), null, admin);
            assertEquals(401, call(base, "GET", "/api/auth/me", null, apiKey).status());
        } finally {
            if (agent != null) agent.stop();
            hook.stop(0);
            server.stop();
            db.close();
        }
    }

    /** Phase 3.11: the priority and data fields of several work items at once, all or nothing, items in progress skipped. */
    @SuppressWarnings("unchecked")
    @Test void bulkChangeOfWorkItems() throws Exception {
        Path data = Files.createTempDirectory("ooa-pf-change");
        Db db = Db.embedded(data);
        ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        String pw = cr.bootstrap();
        String t0 = (String) cr.login("admin", pw, null).get("token");
        cr.changePassword(cr.session(t0), pw, "Admin-Passw0rd-2026", t0, null);
        String token = (String) cr.login("admin", "Admin-Passw0rd-2026", null).get("token");
        ControlRoom.User admin = cr.session(token);
        ControlRoomServer server = new ControlRoomServer(cr, "127.0.0.1", 0);
        server.start();
        String base = "http://127.0.0.1:" + server.port();
        try {
            Platform p = cr.platform;
            // ---- without a model: priority and free fields; an item in progress is skipped ----
            String qid = (String) p.saveQueue(admin, null, Map.of("name", "Free", "max_attempts", 2), null).get("id");
            List<Object> ids = (List<Object>) p.addItems(admin, qid, List.of(Map.of("_reference", "A", "vendor", "Acme", "note", "x"),
                    Map.of("_reference", "B", "vendor", "Bolt", "_priority", 5), Map.of("_reference", "C", "vendor", "Core")), null).get("ids");
            db.update("UPDATE queue_items SET status = 'in_progress' WHERE id = ?", ids.get(2));
            Map<String, Object> r = p.changeItems(admin, qid, ids, 7, Map.of("vendor", "Zeta", "checked", true), null);
            assertEquals(Map.of("changed", 2, "skipped", 1), r);
            Map<String, Object> a = p.item(admin, qid, (String) ids.get(0));
            assertEquals(7, ((Number) a.get("priority")).intValue());
            assertEquals(Map.of("vendor", "Zeta", "note", "x", "checked", true), a.get("data"), "set is merged into the data");
            assertEquals("A", a.get("reference"), "the reference stays");
            Map<String, Object> c = p.item(admin, qid, (String) ids.get(2));
            assertEquals(0, ((Number) c.get("priority")).intValue(), "in progress: not changed");
            assertEquals("Core", ((Map<String, Object>) c.get("data")).get("vendor"));
            // a null value clears a field
            Map<String, Object> clear = new HashMap<>(); clear.put("note", null);
            p.changeItems(admin, qid, List.of(ids.get(0)), null, clear, null);
            assertFalse(((Map<String, Object>) p.item(admin, qid, (String) ids.get(0)).get("data")).containsKey("note"));

            // ---- the audit: count, priorities before and after, names of the fields, never their values ----
            Map<String, Object> audit = db.one("SELECT details FROM audit WHERE action = 'queue.items_change' ORDER BY seq LIMIT 1");
            Map<String, Object> detail = (Map<String, Object>) JsonLite.parse((String) audit.get("details"));
            assertEquals(2, ((Number) detail.get("count")).intValue());
            assertEquals(1, ((Number) detail.get("skipped")).intValue());
            assertEquals(Set.of("vendor", "checked"), new HashSet<>((List<Object>) detail.get("fields")));
            Map<String, Object> prio = (Map<String, Object>) detail.get("priority");
            assertEquals(7, ((Number) prio.get("now")).intValue());
            assertEquals(Map.of("0", 1, "5", 1), ((Map<String, Object>) prio.get("was")).entrySet().stream()
                    .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, e -> ((Number) e.getValue()).intValue())), "the old priorities as a count per value");
            assertFalse(String.valueOf(audit.get("details")).contains("Zeta"), "data values are not audited");

            // ---- the priority is a whole number that fits INT, here and for one item ----
            for (Object bad : List.of(1.5, 3_000_000_000L, "high"))
                assertEquals("CR.BAD_INPUT", assertThrows(com.oneofficeautomation.sdk.OoaException.class, () -> p.changeItems(admin, qid, ids, bad, null, null)).code(), String.valueOf(bad));
            assertEquals("CR.BAD_INPUT", assertThrows(com.oneofficeautomation.sdk.OoaException.class,
                    () -> p.updateItem(admin, qid, (String) ids.get(1), Map.of("priority", 2.5), null)).code(), "the single update checks it too");
            p.updateItem(admin, qid, (String) ids.get(1), Map.of("priority", new java.math.BigDecimal("4.0")), null);
            assertEquals(4, ((Number) p.item(admin, qid, (String) ids.get(1)).get("priority")).intValue(), "4.0 is a whole number");
            // nothing to change, the reference, and more than 1000 items are refused
            assertEquals("CR.BAD_INPUT", assertThrows(com.oneofficeautomation.sdk.OoaException.class, () -> p.changeItems(admin, qid, ids, null, Map.of(), null)).code());
            assertEquals("CR.BAD_INPUT", assertThrows(com.oneofficeautomation.sdk.OoaException.class, () -> p.changeItems(admin, qid, ids, null, Map.of("_reference", "Z"), null)).code());
            List<Object> many = new ArrayList<>();
            for (int i = 0; i <= Platform.MAX_CHANGE_ITEMS; i++) many.add("item_" + i);
            assertEquals("CR.TOO_LARGE", assertThrows(com.oneofficeautomation.sdk.OoaException.class, () -> p.changeItems(admin, qid, many, 1, null, null)).code());

            // ---- with a model and encrypted data: values checked by the field's kind, all or nothing, sealed again ----
            String model = (String) p.saveWorkItemModel(admin, null, Map.of("name", "Invoice", "fields", List.of(
                    Map.of("name", "invoice_no", "type", "text", "required", true), Map.of("name", "amount", "type", "number"), Map.of("name", "paid", "type", "boolean"))), null).get("id");
            String mq = (String) p.saveQueue(admin, null, Map.of("name", "Invoices", "max_attempts", 2, "model_id", model, "encrypt_data", true), null).get("id");
            List<Object> inv = (List<Object>) p.addItems(admin, mq, List.of(Map.of("_reference", "INV-1", "invoice_no", "1", "amount", 10),
                    Map.of("_reference", "INV-2", "invoice_no", "2", "amount", 20)), null).get("ids");
            assertEquals(2, p.changeItems(admin, mq, inv, null, Map.of("paid", "yes", "amount", "99.5"), null).get("changed"));
            Map<String, Object> d1 = (Map<String, Object>) p.item(admin, mq, (String) inv.get(0)).get("data");
            assertEquals(true, d1.get("paid"));
            assertEquals(0, new java.math.BigDecimal("99.5").compareTo(new java.math.BigDecimal(String.valueOf(d1.get("amount")))));
            for (Object id : inv) {
                String stored = (String) db.one("SELECT data FROM queue_items WHERE id = ?", id).get("data");
                assertTrue(stored.startsWith("v1:") && !stored.contains("99.5"), "still sealed: " + stored);
            }
            // one item breaking the model stops the whole change, and the error names it
            db.update("UPDATE queue_items SET data = ? WHERE id = ?", cr.platform.queueTools.seal(true, (String) inv.get(1), "{\"amount\":20}"), inv.get(1));
            com.oneofficeautomation.sdk.OoaException e = assertThrows(com.oneofficeautomation.sdk.OoaException.class, () -> p.changeItems(admin, mq, inv, 3, Map.of("amount", 1), null));
            assertEquals("CR.BAD_ITEM", e.code());
            assertTrue(e.getMessage().contains("INV-2") && e.getMessage().contains("invoice_no"), e.getMessage());
            assertEquals(0, ((Number) p.item(admin, mq, (String) inv.get(0)).get("priority")).intValue(), "nothing changed on INV-1");
            assertEquals("CR.BAD_ITEM", assertThrows(com.oneofficeautomation.sdk.OoaException.class, () -> p.changeItems(admin, mq, List.of(inv.get(0)), null, Map.of("colour", "red"), null)).code(),
                    "a field the model does not have");
            assertEquals("CR.BAD_ITEM", assertThrows(com.oneofficeautomation.sdk.OoaException.class, () -> p.changeItems(admin, mq, List.of(inv.get(0)), null, Map.of("amount", "lots"), null)).code());

            // ---- the route ----
            UnifiedServerTest.Res ok = call(base, "POST", "/api/queues/" + qid + "/items/change", Map.of("ids", List.of(ids.get(0)), "priority", 2), token);
            assertEquals(200, ok.status(), ok.body());
            assertEquals(1, ((Number) ok.json().get("changed")).intValue());
            assertEquals(413, call(base, "POST", "/api/queues/" + qid + "/items/change", Map.of("ids", many, "priority", 1), token).status());
            assertEquals(400, call(base, "POST", "/api/queues/" + qid + "/items/change", Map.of("ids", List.of(ids.get(0)), "priority", 1.5), token).status());
            assertEquals(404, call(base, "POST", "/api/queues/nope/items/change", Map.of("ids", List.of(ids.get(0)), "priority", 1), token).status());
        } finally {
            server.stop();
            db.close();
        }
    }
}
