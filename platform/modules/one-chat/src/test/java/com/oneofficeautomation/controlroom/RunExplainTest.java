package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.modules.chat.AssistantSettings;
import com.oneofficeautomation.modules.chat.ChatModel;
import com.oneofficeautomation.modules.chat.RunExplain;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 4.12: "Why did this fail?" Everyone who may see the run gets the catalogue's answer (what the code means, the
 * fix, the step and its action); with AI on and a model allowed, a short AI-written explanation too, made from the
 * error and the last log lines with personal data masked; the call is in AI governance as run_explain. It needs View
 * on the agent's folder, and the kernel's runs route hands it to the module.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RunExplainTest {
    Db db; ControlRoom cr; ControlRoom.User admin, bob; HttpServer model; ControlRoomServer server; RunExplain explain;
    final List<String> requests = new CopyOnWriteArrayList<>();

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-explain");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        bob = RepositoryLifecycleTest.person(cr, admin, "bob", "bot_creator");
        model = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        model.createContext("/v1/chat/completions", ex -> {
            requests.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] out = JsonLite.write(Map.of("choices", List.of(Map.of("message", Map.of("role", "assistant", "content", "The run took longer than its time limit while waiting for the portal."))),
                    "usage", Map.of("prompt_tokens", 300, "completion_tokens", 40))).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        model.start();
        cr.platform.saveModelConnection(admin, Map.of("name", "local", "provider", "openai_compatible", "model", "stub-model",
                "base_url", "http://127.0.0.1:" + model.getAddress().getPort() + "/v1"), null);
        cr.platform.updateSettings(admin, Map.of("chat_connection", "local"), null);
        ModuleContext ctx = cr.modules.contextFor("one-chat");
        explain = new RunExplain(ctx, new ChatModel(ctx, data), new AssistantSettings(ctx));
        server = new ControlRoomServer(cr, "127.0.0.1", 0);
        server.start();
    }

    @AfterAll void stop() { server.stop(); model.stop(0); cr.triggerPollers.stop(); db.close(); }

    /** A failed run of Fin/Pay.flow.json: step s2 (a web wait) ran out of time; its log has an e-mail address. */
    String failedRun() {
        String id = "run_" + UUID.randomUUID().toString().substring(0, 8);
        Map<String, Object> err = Map.of("code", "RUN.TIMEOUT", "message", "Run exceeded its maximum duration", "suggestedFix", "Raise the run time limit.", "stepId", "s2", "retryable", true);
        db.update("INSERT INTO runs (id, bot_path, version, device_id, status, inputs, requested_by, source, created, cancel_requested, pause_requested, error) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                id, "Fin/Pay.flow.json", 1, "dev", "failed", "{}", "admin", "manual", Instant.now(), false, false, JsonLite.write(err));
        List<Map<String, Object>> ev = List.of(
                Map.of("seq", 1, "runId", id, "type", "step.started", "stepId", "s1", "data", Map.of("action", "core/log")),
                Map.of("seq", 2, "runId", id, "type", "log", "stepId", "s1", "data", Map.of("level", "info", "message", "Paying supplier jane.doe@example.com")),
                Map.of("seq", 3, "runId", id, "type", "step.started", "stepId", "s2", "data", Map.of("action", "ooa.browser/wait_for")),
                Map.of("seq", 4, "runId", id, "type", "log", "stepId", "s2", "data", Map.of("level", "warning", "message", "Still waiting for the portal")),
                Map.of("seq", 5, "runId", id, "type", "step.failed", "stepId", "s2", "data", Map.of("action", "ooa.browser/wait_for", "code", "RUN.TIMEOUT")));
        for (Map<String, Object> e : ev) db.update("INSERT INTO run_events (run_id, seq, event) VALUES (?,?,?)", id, e.get("seq"), JsonLite.write(e));
        return id;
    }

    @SuppressWarnings("unchecked")
    @Test void theCatalogueAnswersAlwaysAndTheModelWhenAllowed() {
        String id = failedRun();
        int before = requests.size();
        Map<String, Object> r = explain.explain(admin, id, "de");
        Map<String, Object> plain = (Map<String, Object>) r.get("plain");
        assertEquals("RUN.TIMEOUT", plain.get("code"));
        assertEquals(true, plain.get("in_catalogue"), "the code is in the error catalogue");
        assertEquals("Run exceeded its maximum duration", plain.get("meaning"));
        assertEquals("Raise the run time limit.", plain.get("fix"), "the error's own fix comes first");
        assertEquals(Map.of("id", "s2", "action", "ooa.browser/wait_for"), plain.get("step"));
        Map<String, Object> ai = (Map<String, Object>) r.get("ai");
        assertNotNull(ai, String.valueOf(r));
        assertEquals(true, ai.get("ai_written"));
        assertTrue(String.valueOf(ai.get("text")).startsWith("The run took longer"));
        assertEquals(2, ((Number) r.get("log_lines_sent")).intValue());
        // what reached the model: the error and the log lines, with the e-mail address masked, in the person's language
        assertEquals(before + 1, requests.size());
        String sent = requests.get(before);
        assertFalse(sent.contains("jane.doe@example.com"), "personal data in log lines is masked: " + sent);
        assertTrue(sent.contains("Still waiting for the portal"));
        assertTrue(sent.contains("RUN.TIMEOUT"));
        assertTrue(sent.contains("Answer in German"));
        Map<String, Object> gov = db.one("SELECT purpose, bot_path, requested_by FROM ai_calls WHERE purpose = ? ORDER BY ts DESC LIMIT 1", "run_explain");
        assertEquals("Run explanation", gov.get("bot_path"));
        assertEquals("admin", gov.get("requested_by"));
    }

    @SuppressWarnings("unchecked")
    @Test void withAiSwitchedOffOnlyTheCatalogueAnswers() {
        String id = failedRun();
        int before = requests.size();
        cr.platform.updateSettings(admin, Map.of("ai_enabled", 0), null);
        try {
            Map<String, Object> r = explain.explain(admin, id, null);
            assertNull(r.get("ai"));
            assertTrue(String.valueOf(r.get("ai_note")).contains("switched off"));
            assertEquals("RUN.TIMEOUT", ((Map<String, Object>) r.get("plain")).get("code"));
            assertEquals(before, requests.size(), "no model was asked");
        } finally { cr.platform.updateSettings(admin, Map.of("ai_enabled", 1), null); }
    }

    @Test void itNeedsViewOnTheFolderAndAnError() {
        String id = failedRun();
        cr.folders.setPermissions(admin, "Fin", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
        try { assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> explain.explain(bob, id, null)).code()); }
        finally { cr.folders.setPermissions(admin, "Fin", List.of(), null); }
        db.update("UPDATE runs SET status = ?, error = NULL WHERE id = ?", "success", id);
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> explain.explain(admin, id, null)).code());
        assertEquals("CR.NOT_FOUND", assertThrows(OoaException.class, () -> explain.explain(admin, "run_none", null)).code());
    }

    /** One Chat's "my failed runs" (built-in engine): the host lists the person's own failed runs with their codes. */
    @Test void theHostListsAPersonsFailedRunsWithTheirCodes() throws Exception {
        String id = failedRun();
        com.oneofficeautomation.modules.chat.Chat chat = new com.oneofficeautomation.modules.chat.Chat(cr.modules.contextFor("one-chat"), Files.createTempDirectory("ooa-chat"));
        List<Map<String, Object>> mine = chat.failedRuns(new com.oneofficeautomation.conversation.ChatPlatform.Person("admin", "admin", null), 100);
        assertTrue(mine.stream().anyMatch(r -> id.equals(r.get("run_id")) && "RUN.TIMEOUT".equals(r.get("code")) && "Fin/Pay.flow.json".equals(r.get("agent"))), String.valueOf(mine));
        assertTrue(chat.failedRuns(new com.oneofficeautomation.conversation.ChatPlatform.Person("bob", "bot_creator", null), 5).isEmpty(), "only the person's own runs");
    }

    @SuppressWarnings("unchecked")
    @Test void theRunsRouteHandsItToTheModule() throws Exception {
        String id = failedRun();
        String token = (String) cr.login("admin", "Admin-Passw0rd-2026", null).get("token");
        HttpResponse<String> res = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/api/runs/" + id + "/explain"))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{\"lang\":\"en\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, res.statusCode(), res.body());
        Map<String, Object> body = (Map<String, Object>) JsonLite.parse(res.body());
        assertEquals("RUN.TIMEOUT", ((Map<String, Object>) body.get("plain")).get("code"));
    }
}
