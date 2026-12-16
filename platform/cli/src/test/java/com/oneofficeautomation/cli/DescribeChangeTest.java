package com.oneofficeautomation.cli;

import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.ControlRoomServer;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.modules.chat.ChangeNote;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.oneofficeautomation.cli.StudioControlRoomTest.call;
import static com.oneofficeautomation.cli.StudioControlRoomTest.freePort;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 4.4: Suggest in Studio's check-in dialog. Signed in, One CommandCenter's Studio assistant writes the note with
 * the person's allowed model (purpose studio_change_note, recorded as the Studio assistant's), and its "no" (AI switched
 * off) stands. A One CommandCenter without the route, or Studio on its own, falls back to Studio's own connection. The
 * note is one or two sentences of at most 300 characters, and only names, commands and field names reach the model.
 */
class DescribeChangeTest {
    static final String LONG_ANSWER = "**What changed:** The agent now reads the invoice sheet before it logs the total. It also checks the amount column. "
            + "It writes a longer message to the log, with more detail than before, and it keeps going after errors in the email step, which used to stop the run. "
            + "Finally it was tidied.";

    /** A model that records each request and answers with the given text. */
    static HttpServer model(List<Map<String, Object>> asked, String answer) throws Exception {
        HttpServer model = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        model.createContext("/v1/chat/completions", ex -> {
            @SuppressWarnings("unchecked") Map<String, Object> req = (Map<String, Object>) JsonLite.parse(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            asked.add(req);
            byte[] out = JsonLite.write(Map.of("choices", List.of(Map.of("message", Map.of("role", "assistant", "content", answer))),
                    "usage", Map.of("prompt_tokens", 40, "completion_tokens", 30))).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        model.start();
        return model;
    }

    /** What the dialog sends: names, commands and field names; a value slipped in is never passed on. */
    static Map<String, Object> outline(boolean first) {
        Map<String, Object> step = new LinkedHashMap<>(Map.of("change", first ? "added" : "changed", "name", "Log message", "action", "core/log", "fields", List.of("message")));
        step.put("args", Map.of("message", "secret-value-4711"));   // not part of the outline: must not reach the model
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("agent", "Invoice intake");
        o.put("first", first);
        o.put("steps", List.of(step, Map.of("change", "added", "name", "Get cell", "action", "ooa.excel/get_cell")));
        o.put("variables", List.of(Map.of("change", "changed", "name", "total", "fields", List.of("Default"), "before", "secret-value-4711")));
        o.put("settings", List.of("Description"));
        o.put("flow", Map.of("steps", List.of(Map.of("id", "x", "args", Map.of("to", "secret-value-4711")))));
        return o;
    }

    static String sentAll(List<Map<String, Object>> asked) { return JsonLite.write(asked); }

    @SuppressWarnings("unchecked")
    @Test void oneCommandCentersAssistantWritesTheNoteAndItsNoStands() throws Exception {
        Path data = Files.createTempDirectory("ooa-cr-describe"), ws = Files.createTempDirectory("ooa-ws-describe");
        Db db = Db.embedded(data);
        ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        String pw = cr.bootstrap();
        List<Map<String, Object>> asked = new CopyOnWriteArrayList<>();
        HttpServer model = model(asked, LONG_ANSWER);
        ControlRoomServer server = new ControlRoomServer(cr, "127.0.0.1", 0);
        server.start();
        String crUrl = "http://127.0.0.1:" + server.port();
        int port = freePort();
        new StudioServer(ws, port, Path.of("/nonexistent")).start();
        String studio = "http://127.0.0.1:" + port;
        try {
            String t0 = (String) call(crUrl, "POST", "/api/auth/login", Map.of("username", "admin", "password", pw), null).get("token");
            call(crUrl, "POST", "/api/auth/password", Map.of("current", pw, "new", "Admin-Passw0rd-2026"), t0);
            String admin = (String) call(crUrl, "POST", "/api/auth/login", Map.of("username", "admin", "password", "Admin-Passw0rd-2026"), null).get("token");
            ControlRoom.User adminUser = cr.session(admin);
            String tmp = (String) call(crUrl, "POST", "/api/users", Map.of("username", "alice", "role", "bot_creator"), admin).get("temporary_password");
            String t = (String) call(crUrl, "POST", "/api/auth/login", Map.of("username", "alice", "password", tmp), null).get("token");
            call(crUrl, "POST", "/api/auth/password", Map.of("current", tmp, "new", "alice-Passw0rd-99"), t);
            assertEquals(true, call(studio, "POST", "/api/cr/connect", Map.of("url", crUrl, "username", "alice", "password", "alice-Passw0rd-99"), null).get("connected"));

            // no model for the Studio assistant yet: no Suggest, with the reason
            Map<String, Object> none = call(studio, "GET", "/api/assistant/describe-change", null, null);
            assertEquals(false, none.get("available"), String.valueOf(none));
            assertEquals("cc", none.get("via"));
            assertTrue(String.valueOf(none.get("reason")).contains("No AI model"), String.valueOf(none));

            cr.platform.saveModelConnection(adminUser, Map.of("name", "company", "provider", "openai_compatible", "model", "company-model",
                    "base_url", "http://127.0.0.1:" + model.getAddress().getPort() + "/v1"), null);
            cr.platform.updateSettings(adminUser, Map.of("studio_connection", "company"), null);
            Map<String, Object> info = call(studio, "GET", "/api/assistant/describe-change", null, null);
            assertEquals(true, info.get("available"), String.valueOf(info));

            Map<String, Object> r = call(studio, "POST", "/api/assistant/describe-change", outline(false), null);
            assertEquals(200, r.get("_status"), String.valueOf(r));
            assertEquals("cc", r.get("via"));
            String note = String.valueOf(r.get("note"));
            assertEquals("The agent now reads the invoice sheet before it logs the total. It also checks the amount column.", note, "two plain sentences, no label or markdown");
            assertEquals("company-model", asked.get(0).get("model"), "the company's Studio assistant model answered");
            String sent = sentAll(asked);
            assertFalse(sent.contains("secret-value-4711"), "values never reach the model");
            assertTrue(sent.contains("Log message") && sent.contains("core/log") && sent.contains("message") && sent.contains("Description") && sent.contains("total"), sent);
            Map<String, Object> call = db.one("SELECT bot_path, purpose FROM ai_calls WHERE requested_by = ?", "alice");
            assertEquals("Studio assistant", call.get("bot_path"), "counted in the person's Studio assistant allowance");
            assertEquals(ChangeNote.PURPOSE, call.get("purpose"));

            // a new agent: "First version: …"
            Map<String, Object> firstNote = call(studio, "POST", "/api/assistant/describe-change", outline(true), null);
            assertTrue(String.valueOf(firstNote.get("note")).startsWith("First version: "), String.valueOf(firstNote));
            assertTrue(String.valueOf(firstNote.get("note")).length() <= 300);
            String system = String.valueOf(((List<Map<String, Object>>) asked.get(1).get("messages")).get(0).get("content"));
            assertTrue(system.contains("first version") && system.contains("300 characters"), system);

            // nothing changed: nothing to describe, and no model call
            int before = asked.size();
            Map<String, Object> empty = call(studio, "POST", "/api/assistant/describe-change", Map.of("agent", "Invoice intake", "first", false, "steps", List.of()), null);
            assertEquals("ASSISTANT.EMPTY", ((Map<String, Object>) empty.get("error")).get("code"), String.valueOf(empty));
            assertEquals(before, asked.size());

            // AI switched off in One CommandCenter: no Suggest, and Studio does not go round it with its own connection
            Files.writeString(ws.resolve("model-connections.json"), JsonLite.write(Map.of("default", "own", "connections",
                    List.of(Map.of("name", "own", "provider", "openai_compatible", "model", "own-model", "base_url", "http://127.0.0.1:" + model.getAddress().getPort() + "/v1")))));
            cr.platform.updateSettings(adminUser, Map.of("ai_enabled", 0), null);
            Map<String, Object> off = call(studio, "GET", "/api/assistant/describe-change", null, null);
            assertEquals(false, off.get("available"), String.valueOf(off));
            assertTrue(String.valueOf(off.get("reason")).contains("switched off"), String.valueOf(off));
            Map<String, Object> refused = call(studio, "POST", "/api/assistant/describe-change", outline(false), null);
            assertEquals("AI.DISABLED", ((Map<String, Object>) refused.get("error")).get("code"), String.valueOf(refused));
            assertEquals(before, asked.size(), "no model was asked");
        } finally { server.stop(); model.stop(0); }
    }

    @Test void onItsOwnStudioUsesItsOwnConnection() throws Exception {
        Path ws = Files.createTempDirectory("ooa-ws-describe-own");
        List<Map<String, Object>> asked = new CopyOnWriteArrayList<>();
        HttpServer model = model(asked, "\"Added a check of the amount column before the total is logged.\"");
        int port = freePort();
        new StudioServer(ws, port, Path.of("/nonexistent")).start();
        String studio = "http://127.0.0.1:" + port;
        try {
            Map<String, Object> none = call(studio, "GET", "/api/assistant/describe-change", null, null);
            assertEquals(false, none.get("available"));
            assertEquals("studio", none.get("via"));
            assertTrue(String.valueOf(none.get("reason")).contains("model connection"), String.valueOf(none));

            Files.writeString(ws.resolve("model-connections.json"), JsonLite.write(Map.of("default", "own", "connections",
                    List.of(Map.of("name", "own", "provider", "openai_compatible", "model", "own-model", "base_url", "http://127.0.0.1:" + model.getAddress().getPort() + "/v1")))));
            assertEquals(true, call(studio, "GET", "/api/assistant/describe-change", null, null).get("available"));
            Map<String, Object> r = call(studio, "POST", "/api/assistant/describe-change", outline(false), null);
            assertEquals(200, r.get("_status"), String.valueOf(r));
            assertEquals("studio", r.get("via"));
            assertEquals("Added a check of the amount column before the total is logged.", r.get("note"), "quotes taken off");
            assertEquals("own-model", asked.get(0).get("model"));
            assertFalse(sentAll(asked).contains("secret-value-4711"), "values never reach the model");
        } finally { model.stop(0); }
    }

    /** One CommandCenter without the route (an older one): 404, so Studio's own connection answers, as Build from a description does. */
    @Test void anOlderOneCommandCenterFallsBackToStudiosConnection() throws Exception {
        Path ws = Files.createTempDirectory("ooa-ws-describe-old");
        List<Map<String, Object>> asked = new CopyOnWriteArrayList<>();
        HttpServer model = model(asked, "Reads the amount column before logging the total.");
        HttpServer old = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        old.createContext("/api/", ex -> {
            boolean login = ex.getRequestURI().getPath().equals("/api/auth/login");
            byte[] out = JsonLite.write(login ? Map.of("token", "old-session", "user", Map.of("username", "alice", "role", "bot_creator"))
                    : Map.of("error", Map.of("code", "CR.NOT_FOUND", "message", "Not found"))).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(login ? 200 : 404, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        old.start();
        int port = freePort();
        new StudioServer(ws, port, Path.of("/nonexistent")).start();
        String studio = "http://127.0.0.1:" + port;
        try {
            Files.writeString(ws.resolve("model-connections.json"), JsonLite.write(Map.of("default", "own", "connections",
                    List.of(Map.of("name", "own", "provider", "openai_compatible", "model", "own-model", "base_url", "http://127.0.0.1:" + model.getAddress().getPort() + "/v1")))));
            assertEquals(true, call(studio, "POST", "/api/cr/connect", Map.of("url", "http://127.0.0.1:" + old.getAddress().getPort(), "username", "alice", "password", "x"), null).get("connected"));
            Map<String, Object> info = call(studio, "GET", "/api/assistant/describe-change", null, null);
            assertEquals(true, info.get("available"), String.valueOf(info));
            assertEquals("studio", info.get("via"));
            Map<String, Object> r = call(studio, "POST", "/api/assistant/describe-change", outline(true), null);
            assertEquals(200, r.get("_status"), String.valueOf(r));
            assertEquals("studio", r.get("via"));
            assertEquals("First version: Reads the amount column before logging the total.", r.get("note"));
        } finally { old.stop(0); model.stop(0); }
    }
}
