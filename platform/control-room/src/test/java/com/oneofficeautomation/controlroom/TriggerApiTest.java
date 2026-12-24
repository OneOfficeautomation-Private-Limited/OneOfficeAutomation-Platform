package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.repository.Lifecycle;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/** The trigger API: every kind, validation, monitoring fields, pause and resume, runner reports and server polling. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TriggerApiTest {
    static final HttpClient HTTP = HttpClient.newHttpClient();
    Db db; ControlRoom cr; ControlRoomServer server; HttpServer fake;
    String base, token, deviceId, deviceSecret;
    final List<Object> orders = new CopyOnWriteArrayList<>();

    record R(int status, Map<String, Object> body) {
        @SuppressWarnings("unchecked") String code() { return String.valueOf(((Map<String, Object>) body.getOrDefault("error", Map.of())).get("code")); }
    }

    @SuppressWarnings("unchecked")
    R call(String method, String path, Object body, Map<String, String> headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(JsonLite.write(body)))
                .header("Content-Type", "application/json");
        if (headers == null) b.header("Authorization", "Bearer " + token); else headers.forEach(b::header);
        HttpResponse<String> r = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
        Object parsed = r.body().isBlank() ? Map.of() : JsonLite.parse(r.body());
        return new R(r.statusCode(), parsed instanceof Map ? (Map<String, Object>) parsed : Map.of("list", parsed));
    }
    R call(String m, String p, Object b) throws Exception { return call(m, p, b, null); }
    R agent(String p, Object b) throws Exception { return call("POST", "/api/agent/" + p, b, Map.of("X-OOA-Device", deviceId, "X-OOA-Device-Secret", deviceSecret)); }

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-trigger-api");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        String pw = cr.bootstrap();
        String t0 = (String) cr.login("admin", pw, null).get("token");
        cr.changePassword(cr.session(t0), pw, "Admin-Passw0rd-2026", t0, null);
        token = (String) cr.login("admin", "Admin-Passw0rd-2026", null).get("token");
        ControlRoom.User admin = cr.session(token);
        @SuppressWarnings("unchecked") Map<String, Object> flow = (Map<String, Object>) JsonLite.parse("{\"kind\":\"TaskBot\",\"id\":\"on_event\",\"name\":\"On event\",\"description\":\"Reacts to triggers\","
                + "\"variables\":[{\"name\":\"note\",\"type\":\"String\",\"direction\":\"output\"},{\"name\":\"trigger_event\",\"type\":\"Dictionary\",\"direction\":\"input\"},"
                + "{\"name\":\"trigger_item\",\"type\":\"Dictionary\",\"direction\":\"input\"},{\"name\":\"trigger_window\",\"type\":\"String\",\"direction\":\"input\"},"
                + "{\"name\":\"trigger_key\",\"type\":\"String\",\"direction\":\"input\"},{\"name\":\"trigger_click\",\"type\":\"String\",\"direction\":\"input\"}],"
                + "\"steps\":[{\"id\":\"1\",\"action\":\"core/set\",\"args\":{\"variable\":\"note\",\"value\":\"ok\"}}]}");
        cr.checkin(admin, "Ops/On event.flow.json", flow, "first", true, null);
        Map<String, Object> dev = cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "PC-1", "pc-1", "Windows 11", "0.2.0", null);
        deviceId = (String) dev.get("device_id"); deviceSecret = (String) dev.get("secret");
        cr.createLocker(admin, "api", "API tokens", "user:admin", null);
        cr.setCredential(admin, "api", "orders", "token", "tok-xyz", null);
        server = new ControlRoomServer(cr, "127.0.0.1", 0);
        server.start();
        base = "http://127.0.0.1:" + server.port();
        fake = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        fake.createContext("/orders", ex -> {
            String auth = String.valueOf(ex.getRequestHeaders().getFirst("Authorization"));
            byte[] b = (auth.equals("Bearer tok-xyz") ? JsonLite.write(Map.of("items", orders)) : "{\"error\":\"unauthorized\"}").getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(auth.equals("Bearer tok-xyz") ? 200 : 401, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        fake.start();
    }

    @AfterAll void stop() { server.stop(); fake.stop(0); cr.triggerPollers.stop(); db.close(); }

    Map<String, Object> body(String kind, Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>(Map.of("name", kind + " trigger", "bot_path", "Ops/On event.flow.json", "device_id", deviceId, "kind", kind));
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    String create(Map<String, Object> body) throws Exception {
        R r = call("POST", "/api/triggers", body);
        assertEquals(200, r.status(), body.get("kind") + ": " + r.body());
        return (String) r.body().get("id");
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> listed(String id) throws Exception {
        for (Object o : (List<Object>) call("GET", "/api/triggers", null).body().get("triggers")) if (id.equals(((Map<String, Object>) o).get("id"))) return (Map<String, Object>) o;
        throw new AssertionError("trigger " + id + " not listed");
    }

    @Test void everyKindCanBeCreatedAndIsListedWithItsSettings() throws Exception {
        Path dir = Files.createTempDirectory("ooa-in");
        Map<String, Map<String, Object>> bodies = new LinkedHashMap<>();
        for (String k : List.of("file", "file_changed", "file_deleted", "folder_created", "folder_deleted")) bodies.put(k, body(k, "folder", dir.toString(), "pattern", "*.csv", "recursive", true));
        bodies.put("window_opened", body("window_opened", "title", "*Invoice*"));
        bodies.put("window_closed", body("window_closed", "config", Map.of("title", "re:^ERP")));
        bodies.put("process_started", body("process_started", "process", "excel.exe"));
        bodies.put("process_stopped", body("process_stopped", "process", "excel.exe"));
        bodies.put("service_started", body("service_started", "service", "Spooler"));
        bodies.put("service_stopped", body("service_stopped", "service", "Spooler"));
        bodies.put("hotkey", body("hotkey", "hotkey", "ctrl+alt+f9"));
        bodies.put("email", body("email", "host", "imap.example.com", "username", "ap@example.com", "password_ref", "mail/imap/password", "subject_contains", "Invoice", "interval_seconds", 120));
        bodies.put("outlook", body("outlook", "token_ref", "m365/graph/token", "mailbox", "ap@contoso.com"));
        bodies.put("servicenow", body("servicenow", "instance_url", "https://acme.service-now.com", "table", "incident", "query", "priority=1", "username", "svc", "password_ref", "snow/api/password"));
        bodies.put("http_poll", body("http_poll", "url", "https://api.example.com/orders", "items_path", "$.items[*]", "id_field", "id", "auth_ref", "api/orders/token", "headers", Map.of("X-Tenant", "t1")));
        bodies.put("webhook", body("webhook"));
        Map<String, String> ids = new LinkedHashMap<>();
        for (var e : bodies.entrySet()) ids.put(e.getKey(), create(e.getValue()));

        Map<String, Object> email = listed(ids.get("email"));
        assertEquals("server", email.get("evaluated_on"));
        assertEquals(0, ((Number) email.get("fire_count")).intValue());
        // switched on; the server's poller may already have tried the made-up mailbox (first tick 7 s after start)
        assertTrue(List.of("active", "error").contains(email.get("status")), String.valueOf(email.get("status")));
        @SuppressWarnings("unchecked") Map<String, Object> cfg = (Map<String, Object>) email.get("config");
        assertEquals(993, ((Number) cfg.get("port")).intValue(), "SSL default port");
        assertEquals("mail/imap/password", cfg.get("password_ref"));
        assertEquals(120, ((Number) cfg.get("interval_seconds")).intValue());
        assertEquals("CTRL+ALT+F9", ((Map<?, ?>) listed(ids.get("hotkey")).get("config")).get("hotkey"));
        assertEquals(true, listed(ids.get("service_started")).get("windows_only"));
        assertEquals("runner", listed(ids.get("file_deleted")).get("evaluated_on"));
        assertEquals("re:^ERP", ((Map<?, ?>) listed(ids.get("window_closed")).get("config")).get("title"), "settings may also come under config");

        // the runner learns about its runner-side triggers only
        R hb = agent("heartbeat", Map.of("agent_version", "0.2.0"));
        String local = JsonLite.write(hb.body().get("local_triggers"));
        for (String k : List.of("file", "file_deleted", "window_opened", "process_stopped", "service_started", "hotkey")) assertTrue(local.contains(ids.get(k)), k);
        for (String k : List.of("email", "outlook", "servicenow", "http_poll", "webhook")) assertFalse(local.contains(ids.get(k)), k);
        assertTrue(JsonLite.write(hb.body().get("file_triggers")).contains(ids.get("file")), "older runners still get their file triggers");
        assertFalse(JsonLite.write(hb.body().get("file_triggers")).contains(ids.get("file_deleted")));
    }

    @Test void invalidTriggersAreRefused() throws Exception {
        Map<String, Map<String, Object>> bad = new LinkedHashMap<>();
        bad.put("unknown kind", body("teleport"));
        bad.put("plain password", body("email", "host", "h", "username", "u", "password_ref", "hunter2"));
        bad.put("too frequent", body("http_poll", "url", "https://x.example.com", "id_field", "id", "interval_seconds", 5));
        bad.put("auth header", body("http_poll", "url", "https://x.example.com", "id_field", "id", "headers", Map.of("Authorization", "Bearer x")));
        bad.put("not http", body("http_poll", "url", "file:///etc/passwd", "id_field", "id"));
        bad.put("no title", body("window_opened"));
        bad.put("bad regex", body("window_opened", "title", "re:("));
        bad.put("path as process", body("process_started", "process", "C:\\x\\excel.exe"));
        bad.put("bad service", body("service_started", "service", "Spool;er"));
        bad.put("bad hotkey", body("hotkey", "hotkey", "CTRL+ALT+F9!"));
        bad.put("key press without key", body("key_pressed", "window", "*Invoice*"));
        bad.put("plain typing key", body("key_pressed", "key", "A"));
        bad.put("shifted typing key", body("key_pressed", "key", "SHIFT+A"));
        bad.put("two keys", body("key_pressed", "key", "CTRL+A+B"));
        bad.put("unknown key", body("key_pressed", "key", "CTRL+FOO"));
        bad.put("debounce too long", body("key_pressed", "key", "F9", "debounce_ms", 120000));
        bad.put("click without window", body("mouse_clicked", "element_name", "Submit"));
        bad.put("unknown button", body("mouse_clicked", "window", "*Invoice*", "button", "fourth"));
        bad.put("click process path", body("mouse_clicked", "process", "C:\\apps\\erp.exe"));
        bad.put("servicenow without credentials", body("servicenow", "instance_url", "https://a.service-now.com", "table", "incident"));
        bad.put("outlook app without mailbox", body("outlook", "tenant_id", "t", "client_id", "c", "client_secret_ref", "a/b/c"));
        bad.put("no folder", body("folder_deleted"));
        for (var e : bad.entrySet()) {
            R r = call("POST", "/api/triggers", e.getValue());
            assertEquals(400, r.status(), e.getKey());
            assertEquals("CR.BAD_TRIGGER", r.code(), e.getKey() + ": " + r.body());
        }
    }

    @SuppressWarnings("unchecked")
    @Test void runnerReportsFireAgentsAndAreMonitored() throws Exception {
        String id = create(body("window_opened", "title", "*Invoice*"));
        R fired = agent("trigger-fired", Map.of("trigger_id", id, "event", Map.of("title", "Invoice 42 - Notepad")));
        assertEquals(200, fired.status(), String.valueOf(fired.body()));
        Map<String, Object> run = db.one("SELECT source, inputs FROM runs WHERE id = ?", fired.body().get("run_id"));
        assertEquals("trigger:" + id, run.get("source"));
        Map<String, Object> inputs = (Map<String, Object>) JsonLite.parse((String) run.get("inputs"));
        assertEquals("Invoice 42 - Notepad", inputs.get("trigger_window"));
        assertEquals("window_opened", ((Map<String, Object>) inputs.get("trigger_event")).get("kind"));
        assertFalse(inputs.containsKey("trigger_file"), "only declared inputs are passed");
        Map<String, Object> t = listed(id);
        assertEquals(1, ((Number) t.get("fire_count")).intValue());
        assertNotNull(t.get("last_fired"));

        assertEquals(200, agent("trigger-status", Map.of("trigger_id", id, "error", "Window triggers work on Windows runners only")).status());
        assertEquals("error", listed(id).get("status"));
        assertTrue(String.valueOf(listed(id).get("last_error")).contains("Windows"));
        Map<String, Object> clear = new HashMap<>(); clear.put("trigger_id", id); clear.put("error", null);
        agent("trigger-status", clear);
        assertNull(listed(id).get("last_error"));

        assertEquals(200, call("POST", "/api/triggers/" + id + "/pause", null).status());
        assertEquals("paused", listed(id).get("status"));
        assertEquals(404, agent("trigger-fired", Map.of("trigger_id", id, "event", Map.of("title", "x"))).status(), "paused triggers do not fire");
        assertFalse(JsonLite.write(agent("heartbeat", Map.of()).body().get("local_triggers")).contains(id), "and are not watched");
        assertEquals(200, call("POST", "/api/triggers/" + id + "/resume", null).status());
        assertEquals("active", listed(id).get("status"));

        String server = create(body("http_poll", "url", "https://api.example.com/x", "id_field", "id"));
        assertEquals("CR.BAD_TRIGGER", agent("trigger-fired", Map.of("trigger_id", server, "event", Map.of())).code(), "runners cannot fire server triggers");
        assertEquals("CR.NOT_FOUND", call("POST", "/api/triggers/nope/pause", null).code());
    }

    @SuppressWarnings("unchecked")
    @Test void keyPressAndClickTriggersAreRunnerTriggersWithNamedKeysOnly() throws Exception {
        String key = create(body("key_pressed", "key", "ctrl + return", "window", "*Invoice*"));
        Map<String, Object> cfg = (Map<String, Object>) listed(key).get("config");
        assertEquals("CTRL+ENTER", cfg.get("key"), "the combination is stored in one spelling");
        assertEquals("*Invoice*", cfg.get("window"));
        assertEquals(500, ((Number) cfg.get("debounce_ms")).intValue(), "debounce defaults to half a second");
        assertEquals(true, listed(key).get("windows_only"));
        String click = create(body("mouse_clicked", "process", "erp.exe", "element_name", "Submit", "element_type", "Button", "debounce_ms", 1000));
        Map<String, Object> ccfg = (Map<String, Object>) listed(click).get("config");
        assertEquals("left", ccfg.get("button"));
        assertEquals("Button", ccfg.get("element_type"));
        assertEquals("F9", ((Map<String, Object>) listed(create(body("key_pressed", "key", "f9"))).get("config")).get("key"), "F-keys work alone");

        String local = JsonLite.write(agent("heartbeat", Map.of()).body().get("local_triggers"));
        assertTrue(local.contains(key) && local.contains(click), "the runner watches them");

        R fired = agent("trigger-fired", Map.of("trigger_id", key, "event", Map.of("key", "CTRL+ENTER", "window", "Invoice 42 - ERP", "process", "erp.exe")));
        assertEquals(200, fired.status(), String.valueOf(fired.body()));
        Map<String, Object> in = (Map<String, Object>) JsonLite.parse((String) db.one("SELECT inputs FROM runs WHERE id = ?", fired.body().get("run_id")).get("inputs"));
        assertEquals("CTRL+ENTER", in.get("trigger_key"));
        assertEquals("Invoice 42 - ERP", ((Map<String, Object>) in.get("trigger_event")).get("window"));

        fired = agent("trigger-fired", Map.of("trigger_id", click, "event", Map.of("button", "left", "window", "ERP", "process", "erp.exe", "element_name", "Submit", "element_type", "Button")));
        in = (Map<String, Object>) JsonLite.parse((String) db.one("SELECT inputs FROM runs WHERE id = ?", fired.body().get("run_id")).get("inputs"));
        assertEquals("Submit", in.get("trigger_click"), "the clicked element's name");
        fired = agent("trigger-fired", Map.of("trigger_id", click, "event", Map.of("button", "left", "window", "ERP main", "process", "erp.exe", "element_name", "")));
        in = (Map<String, Object>) JsonLite.parse((String) db.one("SELECT inputs FROM runs WHERE id = ?", fired.body().get("run_id")).get("inputs"));
        assertEquals("ERP main", in.get("trigger_click"), "else the window title");
    }

    @Test @SuppressWarnings("unchecked")
    void anOutlookTriggerSignsInWithMicrosoftAndReadsTheMailboxWithIt() throws Exception {
        ControlRoom.User admin = cr.session(token);
        List<String> seen = new CopyOnWriteArrayList<>();
        String claims = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("{\"tid\":\"t-9\",\"preferred_username\":\"ap@contoso.com\"}".getBytes(StandardCharsets.UTF_8));
        HttpServer ms = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ms.createContext("/", ex -> {
            String path = ex.getRequestURI().getPath();
            ex.getRequestBody().readAllBytes();
            seen.add(path + " " + ex.getRequestHeaders().getFirst("Authorization"));
            String out = path.endsWith("/devicecode") ? "{\"device_code\":\"DEV-9\",\"user_code\":\"WXYZ-1234\",\"expires_in\":900,\"interval\":1}"
                    : path.equals("/organizations/oauth2/v2.0/token") ? "{\"access_token\":\"acc-1\",\"refresh_token\":\"ref-1\",\"expires_in\":3600,\"id_token\":\"x." + claims + ".y\"}"
                    : path.equals("/t-9/oauth2/v2.0/token") ? "{\"access_token\":\"acc-2\",\"refresh_token\":\"ref-2\",\"expires_in\":3600}"
                    : path.startsWith("/v1.0/me/") ? "{\"value\":[{\"id\":\"m1\",\"receivedDateTime\":\"2026-11-15T08:00:00Z\"}]}" : "{}";
            byte[] b = out.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        ms.start();
        String url = "http://127.0.0.1:" + ms.getAddress().getPort();
        System.setProperty("ooa.microsoft.login.url", url);
        System.setProperty("ooa.microsoft.graph.url", url + "/v1.0");
        try {
            // offered once a Microsoft app is known (OOA's own, or Settings > E-mail, proxy and SIEM > Microsoft app ID)
            assertEquals(false, call("GET", "/api/triggers/ms-signin", null).body().get("ready"));
            cr.platform.updateSettings(admin, Map.of("microsoft_app_id", "11111111-2222-3333-4444-555555555555"), null);
            assertEquals(true, call("GET", "/api/triggers/ms-signin", null).body().get("ready"));
            R started = call("POST", "/api/triggers/ms-signin", Map.of());
            assertEquals("WXYZ-1234", started.body().get("userCode"));
            assertFalse(JsonLite.write(started.body()).contains("DEV-9"), "the device code stays on the server");
            String signIn = (String) started.body().get("id");
            db.update("UPDATE ms_signins SET next_poll = ? WHERE id = ?", java.time.Instant.now().minusSeconds(5), signIn);
            R done = call("GET", "/api/triggers/ms-signin/" + signIn, null);
            assertEquals(Map.of("status", "signed_in", "account", "ap@contoso.com"), done.body());

            // only the person who signed in may put the sign-in in a trigger
            String temp = String.valueOf(cr.createUser(admin, "otto", "otto", "admin", null).get("temporary_password"));
            String t0 = (String) cr.login("otto", temp, null).get("token");
            cr.changePassword(cr.session(t0), temp, "Otto-Passw0rd-2026", t0, null);
            String otto = (String) cr.login("otto", "Otto-Passw0rd-2026", null).get("token");
            assertEquals(404, call("GET", "/api/triggers/ms-signin/" + signIn, null, Map.of("Authorization", "Bearer " + otto)).status(), "nor follow it");
            R refused = call("POST", "/api/triggers", body("outlook", "ms_signin", signIn), Map.of("Authorization", "Bearer " + otto));
            assertEquals(403, refused.status(), String.valueOf(refused.body()));
            assertEquals(400, call("POST", "/api/triggers", body("outlook", "ms_signin", "not-a-sign-in")).status());

            String id = create(body("outlook", "ms_signin", signIn));
            Map<String, Object> cfg = (Map<String, Object>) listed(id).get("config");
            assertEquals(signIn, cfg.get("ms_signin"));
            assertEquals("ap@contoso.com", cfg.get("ms_account"));
            assertFalse(JsonLite.write(listed(id)).contains("ref-1"), "the lasting sign-in is never shown");
            R polled = call("POST", "/api/triggers/" + id + "/poll", null);
            assertEquals(200, polled.status(), String.valueOf(polled.body()));
            assertTrue(seen.stream().anyMatch(x -> x.startsWith("/v1.0/me/mailFolders/inbox/messages") && x.endsWith("Bearer acc-1")), String.valueOf(seen));
            // the person who signed in leaves: the trigger says so instead of reading with their access
            cr.db.update("UPDATE ms_signins SET started_by = 'otto' WHERE id = ?", signIn);
            cr.db.update("UPDATE users SET enabled = FALSE WHERE username = 'otto'");
            assertTrue(String.valueOf(call("POST", "/api/triggers/" + id + "/poll", null).body()).contains("is not an active user"));
            cr.deleteTrigger(admin, id, null);
        } finally {
            System.clearProperty("ooa.microsoft.login.url");
            System.clearProperty("ooa.microsoft.graph.url");
            cr.platform.updateSettings(admin, Map.of("microsoft_app_id", ""), null);
            ms.stop(0);
        }
    }

    @SuppressWarnings("unchecked")
    @Test void universalPollerStartsOneRunPerNewItem() throws Exception {
        orders.clear();
        orders.add(Map.of("id", 1, "customer", "Acme"));
        String url = "http://127.0.0.1:" + fake.getAddress().getPort() + "/orders";
        String id = create(body("http_poll", "url", url, "items_path", "$.items", "id_field", "id", "auth_ref", "api/orders/token", "interval_seconds", 15));
        assertEquals(0, ((Number) call("POST", "/api/triggers/" + id + "/poll", null).body().get("fired")).intValue(), "the first check only remembers");
        orders.add(Map.of("id", 2, "customer", "Globex"));
        orders.add(Map.of("id", 3, "customer", "Initech"));
        assertEquals(2, ((Number) call("POST", "/api/triggers/" + id + "/poll", null).body().get("fired")).intValue());
        assertEquals(0, ((Number) call("POST", "/api/triggers/" + id + "/poll", null).body().get("fired")).intValue());
        List<Map<String, Object>> runs = db.query("SELECT inputs FROM runs WHERE source = ? ORDER BY created", "trigger:" + id);
        assertEquals(2, runs.size());
        Map<String, Object> item = (Map<String, Object>) ((Map<String, Object>) JsonLite.parse((String) runs.get(0).get("inputs"))).get("trigger_item");
        assertTrue(Set.of("Globex", "Initech").contains(item.get("customer")), String.valueOf(item));
        Map<String, Object> t = listed(id);
        assertEquals(2, ((Number) t.get("fire_count")).intValue());
        assertNotNull(t.get("last_fired"));
        assertFalse(((Map<String, Object>) t.get("config")).containsKey("_seen"), "internal state is not shown");
        assertFalse(JsonLite.write(t).contains("tok-xyz"), "secrets never appear");
        assertTrue(JsonLite.write(call("GET", "/api/audit?q=trigger:", null).body()).contains("credential.read"), "vault use by triggers is audited");

        // a vault folder the owner may not use: the poll fails and says why
        String denied = create(body("http_poll", "url", url, "items_path", "$.items", "id_field", "id", "auth_ref", "other/orders/token"));
        R r = call("POST", "/api/triggers/" + denied + "/poll", null);
        assertTrue(String.valueOf(r.body().get("error")).contains("may not use vault folder"), String.valueOf(r.body()));
        assertEquals("error", listed(denied).get("status"));
        call("POST", "/api/triggers/" + denied + "/resume", null);
        assertNull(listed(denied).get("last_error"), "resume clears the error");

        // the server clock polls due triggers on its own
        orders.add(Map.of("id", 4, "customer", "Umbrella"));
        db.update("UPDATE triggers SET enabled = FALSE WHERE id <> ?", id);   // only this one should reach out
        cr.triggerPollers.reset(id);
        cr.triggerPollers.tick();
        long end = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < end && db.query("SELECT id FROM runs WHERE source = ?", "trigger:" + id).size() < 3) Thread.sleep(100);
        assertEquals(3, db.query("SELECT id FROM runs WHERE source = ?", "trigger:" + id).size());
    }

    String signIn(String user, String role) {
        ControlRoom.User admin = cr.session(token);
        String temp = String.valueOf(cr.createUser(admin, user, user, role, null).get("temporary_password"));
        String t0 = (String) cr.login(user, temp, null).get("token");
        String pw = Character.toUpperCase(user.charAt(0)) + user.substring(1) + "-Passw0rd-2026";
        cr.changePassword(cr.session(t0), temp, pw, t0, null);
        return (String) cr.login(user, pw, null).get("token");
    }

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> firings(R r) { return (List<Map<String, Object>>) r.body().get("firings"); }

    /** Phase 3.9: each firing is kept with its run or why it could not start; filtered, paged, purged, and deleted with the trigger. */
    @Test void aTriggersHistoryKeepsEachFiringWithItsRunOrWhyItFailed() throws Exception {
        ControlRoom.User admin = cr.session(token);
        String id = create(body("window_opened", "title", "*History*"));
        R empty = call("GET", "/api/triggers/" + id + "/history", null);
        assertEquals(200, empty.status(), String.valueOf(empty.body()));
        assertEquals(0, ((Number) empty.body().get("total")).intValue());
        assertEquals(90, ((Number) empty.body().get("days")).intValue(), "kept 90 days at first");

        String r1 = (String) agent("trigger-fired", Map.of("trigger_id", id, "event", Map.of("title", "History 1"))).body().get("run_id");
        String r2 = (String) agent("trigger-fired", Map.of("trigger_id", id, "event", Map.of("title", "History 2"))).body().get("run_id");
        assertNotNull(r1); assertNotNull(r2);
        // the agent is gone: the start fails, is kept with the error and audited
        db.update("UPDATE triggers SET bot_path = 'Ops/Gone.flow.json' WHERE id = ?", id);
        assertNotEquals(200, agent("trigger-fired", Map.of("trigger_id", id, "event", Map.of("title", "History 3"))).status());
        db.update("UPDATE triggers SET bot_path = 'Ops/On event.flow.json' WHERE id = ?", id);
        db.update("UPDATE runs SET status = 'success', started = ?, finished = ?, duration_ms = 1500 WHERE id = ?", java.time.Instant.now(), java.time.Instant.now(), r1);

        R h = call("GET", "/api/triggers/" + id + "/history", null);
        assertEquals(3, ((Number) h.body().get("total")).intValue());
        assertEquals(2, ((Number) h.body().get("started")).intValue());
        assertEquals(1, ((Number) h.body().get("failed")).intValue());
        List<Map<String, Object>> rows = firings(h);
        for (int i = 1; i < rows.size(); i++)
            assertFalse(java.time.Instant.parse(String.valueOf(rows.get(i - 1).get("fired"))).isBefore(java.time.Instant.parse(String.valueOf(rows.get(i).get("fired")))), "newest first");
        Map<String, Object> failed = rows.stream().filter(r -> "failed".equals(r.get("outcome"))).findFirst().orElseThrow();
        assertNull(failed.get("run_id"));
        assertNotNull(failed.get("detail"), "why it could not start");
        assertEquals("trigger:" + id, failed.get("source"));
        Map<String, Object> done = rows.stream().filter(r -> r1.equals(r.get("run_id"))).findFirst().orElseThrow();
        assertEquals("started", done.get("outcome"));
        assertEquals("success", done.get("run_status"), "the run's status is joined");
        assertNotNull(done.get("run_finished"));
        assertEquals(1500, ((Number) done.get("duration_ms")).intValue());
        assertEquals("queued", rows.stream().filter(r -> r2.equals(r.get("run_id"))).findFirst().orElseThrow().get("run_status"));
        assertFalse(JsonLite.write(h.body()).contains("History 1"), "the event's data is not kept");
        assertEquals(1, cr.count("SELECT COUNT(*) AS n FROM audit WHERE action = 'trigger.fire' AND object_id = ? AND result = 'failed'", id), "the failed start is audited");

        // outcome filter and paging
        R onlyFailed = call("GET", "/api/triggers/" + id + "/history?outcome=failed", null);
        assertEquals(1, ((Number) onlyFailed.body().get("total")).intValue());
        assertEquals(List.of("failed"), firings(onlyFailed).stream().map(r -> r.get("outcome")).toList());
        assertEquals(2, ((Number) onlyFailed.body().get("started")).intValue(), "the counts cover every firing kept");
        R second = call("GET", "/api/triggers/" + id + "/history?limit=1&offset=1", null);
        assertEquals(1, firings(second).size());
        assertEquals(3, ((Number) second.body().get("total")).intValue());
        assertEquals(rows.get(1).get("id"), firings(second).get(0).get("id"));
        assertEquals(400, call("GET", "/api/triggers/" + id + "/history?outcome=maybe", null).status());
        assertEquals(404, call("GET", "/api/triggers/nope/history", null).status());

        // permission and folder: a viewer may read it; a role without triggers.view may not; nor someone the agent's folder hides it from
        String vera = signIn("vera", "viewer");
        assertEquals(200, call("GET", "/api/triggers/" + id + "/history", null, Map.of("Authorization", "Bearer " + vera)).status());
        cr.platform.saveRole(admin, "runs_only", "Sees runs", List.of("runs.view"), null);
        String nick = signIn("nick", "runs_only");
        assertEquals(403, call("GET", "/api/triggers/" + id + "/history", null, Map.of("Authorization", "Bearer " + nick)).status());
        cr.folders.setPermissions(admin, "Ops", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
        try {
            R hidden = call("GET", "/api/triggers/" + id + "/history", null, Map.of("Authorization", "Bearer " + vera));
            // run review X1: a trigger of a folder the person may not see is not found, as its agent is
            assertEquals(404, hidden.status(), String.valueOf(hidden.body()));
            assertEquals(200, call("GET", "/api/triggers/" + id + "/history", null).status(), "the folder's own people still may");
        } finally { cr.folders.setPermissions(admin, "Ops", List.of(), null); }

        // purged by age (0 = kept always), and deleted with the trigger
        db.update("UPDATE trigger_firings SET fired = ? WHERE id = ?", java.time.Instant.now().minus(java.time.Duration.ofDays(100)), failed.get("id"));
        java.lang.reflect.Field last = Platform.class.getDeclaredField("lastPurge");
        last.setAccessible(true);
        cr.platform.updateSettings(admin, Map.of("trigger_history_retention_days", 0), null);
        last.set(cr.platform, java.time.Instant.EPOCH);
        cr.platform.purgeIfDue();
        assertEquals(3, cr.count("SELECT COUNT(*) AS n FROM trigger_firings WHERE trigger_id = ?", id), "0 keeps them");
        assertEquals(0, ((Number) call("GET", "/api/triggers/" + id + "/history", null).body().get("days")).intValue());
        cr.platform.updateSettings(admin, Map.of("trigger_history_retention_days", 90), null);
        last.set(cr.platform, java.time.Instant.EPOCH);
        cr.platform.purgeIfDue();
        assertEquals(2, cr.count("SELECT COUNT(*) AS n FROM trigger_firings WHERE trigger_id = ?", id), "older than 90 days: removed");
        cr.deleteTrigger(admin, id, null);
        assertEquals(0, cr.count("SELECT COUNT(*) AS n FROM trigger_firings WHERE trigger_id = ?", id), "its history goes with it");
    }
}
