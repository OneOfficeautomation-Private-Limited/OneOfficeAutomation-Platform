package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.modules.ai.KnowledgeBases;
import com.oneofficeautomation.modules.ai.PromptSkills;
import com.oneofficeautomation.modules.ai.TryBoxes;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;

import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * RU-079 (decision D2): a Prompt Skill tried and a knowledge base asked from their pages, against a stand-in model
 * server: the values reach the prompt, the answer comes back, the person's permissions and connections are checked, and
 * every try is in the Audit Trail and its model call in AI governance.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TryBoxesTest {
    Db db; ControlRoom cr; ControlRoom.User admin, jane, bob; HttpServer model, elsewhere; Path data;
    final List<Map<String, Object>> requests = new CopyOnWriteArrayList<>();
    final List<String> elsewhereCalls = new CopyOnWriteArrayList<>();

    ControlRoom.User real(String name) { return ControlRoom.user(db.one("SELECT * FROM users WHERE username = ?", name)); }

    @BeforeAll void start() throws Exception {
        data = Files.createTempDirectory("ooa-try-boxes");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        RepositoryLifecycleTest.person(cr, admin, "jane", "bot_creator");
        RepositoryLifecycleTest.person(cr, admin, "bob", "viewer");
        jane = real("jane"); bob = real("bob");
        model = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        model.createContext("/v1/chat/completions", ex -> {
            @SuppressWarnings("unchecked") Map<String, Object> body = (Map<String, Object>) JsonLite.parse(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            requests.add(body);
            byte[] out = JsonLite.write(Map.of("choices", List.of(Map.of("message", Map.of("role", "assistant", "content", "Category: orders"))),
                "usage", Map.of("prompt_tokens", 40, "completion_tokens", 4))).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        model.start();
        // an address no connection of One CommandCenter has: an index file may name it, but nothing may call it
        elsewhere = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        elsewhere.createContext("/", ex -> { elsewhereCalls.add(ex.getRequestURI().toString()); ex.sendResponseHeaders(500, -1); ex.close(); });
        elsewhere.start();
        cr.platform.saveModelConnection(admin, Map.of("name", "local", "provider", "openai_compatible", "model", "stub-model",
            "base_url", "http://127.0.0.1:" + model.getAddress().getPort() + "/v1"), null);
    }

    @AfterAll void stop() { model.stop(0); elsewhere.stop(0); cr.triggerPollers.stop(); db.close(); }

    TryBoxes tries() { return cr.modules.service(TryBoxes.class); }

    @SuppressWarnings("unchecked")
    static String lastUser(Map<String, Object> request) {
        List<Map<String, Object>> msgs = (List<Map<String, Object>>) request.get("messages");
        return String.valueOf(msgs.get(msgs.size() - 1).get("content"));
    }

    @Test void aSkillIsTriedWithItsInputsAndTheChosenConnection() {
        assertEquals(List.of("local"), tries().connections(jane).get("connections"));
        cr.modules.service(PromptSkills.class).save(jane, "route_mail", Map.of("description", "", "definition",
            Map.of("prompt", "Sort this message: $message$", "output", "text", "temperature", 0)), null);
        int before = requests.size();
        Map<String, Object> r = tries().trySkill(jane, "route_mail", new HashMap<>(Map.of("values", Map.of("message", "Where is my order 4411?"), "connection", "local")), "127.0.0.1");
        assertEquals("Category: orders", r.get("text"));
        assertEquals(1, ((Number) r.get("version")).intValue());
        assertTrue(lastUser(requests.get(before)).contains("Sort this message: Where is my order 4411?"), lastUser(requests.get(before)));
        Map<String, Object> audit = db.one("SELECT details FROM audit WHERE action = 'skill.try' AND object_id = ?", "route_mail");
        assertNotNull(audit, "the try is in the Audit Trail");
        assertFalse(String.valueOf(audit.get("details")).contains("4411"), "the values typed are not kept");
        assertNotNull(db.one("SELECT model FROM ai_calls WHERE bot_path = ? AND requested_by = ?", "Prompt Skill try", "jane"), "the model call is in AI governance");

        assertEquals("AI.NO_CONNECTION", assertThrows(OoaException.class, () -> tries().trySkill(jane, "route_mail",
            new HashMap<>(Map.of("values", Map.of("message", "secret order 7733"), "connection", "elsewhere")), null)).code());
        // review of F14: a try that failed is in the Audit Trail too, without the values typed
        Map<String, Object> failed = db.one("SELECT details FROM audit WHERE action = 'skill.try' AND object_id = ? AND result = 'failed'", "route_mail");
        assertNotNull(failed, "the failed try is in the Audit Trail");
        assertTrue(String.valueOf(failed.get("details")).contains("AI.NO_CONNECTION"), String.valueOf(failed.get("details")));
        assertFalse(String.valueOf(failed.get("details")).contains("7733"), "the values typed are not kept");
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> tries().trySkill(bob, "route_mail", new HashMap<>(), null)).code(), "viewers do not try skills");
    }

    @Test @SuppressWarnings("unchecked")
    void aKnowledgeBaseGivesPassagesWithScoresAndAnAnswerWithAConnection() throws Exception {
        Map<String, Object> kb = cr.modules.service(KnowledgeBases.class).save(admin, null, Map.of("name", "Order policies", "description", "Returns and leave"), null);
        String index = JsonLite.write(Map.of("format", "ooa-knowledge", "version", 1, "chunks", List.of(
            Map.of("source", "returns.md", "seq", 1, "text", "Goods may be returned within 30 days of delivery with the receipt."),
            Map.of("source", "shipping.md", "seq", 1, "text", "Orders ship on the next working day."))));
        ByteArrayOutputStream gz = new ByteArrayOutputStream();
        try (GZIPOutputStream z = new GZIPOutputStream(gz)) { z.write(index.getBytes(StandardCharsets.UTF_8)); }
        Files.write(data.resolve("knowledge").resolve((String) kb.get("id")).resolve("index.json.gz"), gz.toByteArray());

        Map<String, Object> found = tries().ask(admin, (String) kb.get("id"), new HashMap<>(Map.of("question", "How many days to return goods?", "top_k", 3)), null);
        List<Map<String, Object>> results = (List<Map<String, Object>>) found.get("results");
        assertEquals("returns.md", results.get(0).get("source"));
        assertTrue(((Number) results.get(0).get("score")).doubleValue() > 0);
        assertNull(found.get("answer"), "no connection: passages only");

        int before = requests.size();
        Map<String, Object> asked = tries().ask(admin, "Order policies", new HashMap<>(Map.of("question", "How many days to return goods?", "connection", "local")), null);
        assertEquals("Category: orders", asked.get("answer"));
        assertTrue(lastUser(requests.get(before)).contains("within 30 days"), "the passages go to the model");
        assertEquals(2L, ((Number) db.one("SELECT COUNT(*) AS n FROM audit WHERE action = 'knowledge.ask' AND object_id = ?", kb.get("id")).get("n")).longValue());

        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> tries().ask(bob, (String) kb.get("id"), new HashMap<>(Map.of("question", "x")), null)).code());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> tries().ask(admin, (String) kb.get("id"), new HashMap<>(Map.of("question", " ")), null)).code());
    }

    /** A base whose index has embeddings of a model reached by the given connection name, or, with none, by its own address. */
    String embeddedBase(String name, String connection) throws Exception {
        Map<String, Object> kb = cr.modules.service(KnowledgeBases.class).save(admin, null, Map.of("name", name, "description", "Embeddings"), null);
        ByteBuffer v = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putFloat(1f).putFloat(0f);
        String vector = Base64.getEncoder().encodeToString(v.array());
        Map<String, Object> model = new HashMap<>(Map.of("provider", "openai_compatible", "model", "embed-small",
            "base_url", "http://127.0.0.1:" + elsewhere.getAddress().getPort() + "/v1"));
        if (connection != null) model.put("connection", connection);
        String index = JsonLite.write(Map.of("format", "ooa-knowledge", "version", 1, "embedding_model", model, "chunks", List.of(
            Map.of("source", "leave.md", "seq", 1, "text", "Staff get 24 days of paid leave a year.", "vector", vector))));
        ByteArrayOutputStream gz = new ByteArrayOutputStream();
        try (GZIPOutputStream z = new GZIPOutputStream(gz)) { z.write(index.getBytes(StandardCharsets.UTF_8)); }
        Files.write(data.resolve("knowledge").resolve((String) kb.get("id")).resolve("index.json.gz"), gz.toByteArray());
        return (String) kb.get("id");
    }

    @Test void anIndexsEmbeddingsAreReachedOnlyThroughThePersonsOwnConnectionsAndNeverWithAiOff() throws Exception {
        String byAddress = embeddedBase("Leave by address", null), byName = embeddedBase("Leave by name", "not-yours");
        Map<String, Object> q = Map.of("question", "How many days of leave do I get?");
        // review of F14: the index's own address is never called, nor a connection the person may not use
        OoaException e = assertThrows(OoaException.class, () -> tries().ask(admin, byAddress, new HashMap<>(q), null));
        assertEquals("AI.NO_CONNECTION", e.code(), e.getMessage());
        assertEquals("AI.NO_CONNECTION", assertThrows(OoaException.class, () -> tries().ask(admin, byName, new HashMap<>(q), null)).code());
        assertEquals("AI.NO_CONNECTION", assertThrows(OoaException.class, () -> tries().ask(admin, byAddress, new HashMap<>(Map.of("question", "leave", "connection", "local")), null)).code());
        assertEquals(List.of(), elsewhereCalls, "no call to an address an index names");
        Map<String, Object> failed = db.one("SELECT details FROM audit WHERE action = 'knowledge.ask' AND object_id = ? AND result = 'failed'", byAddress);
        assertNotNull(failed, "the failed ask is in the Audit Trail");
        assertFalse(String.valueOf(failed.get("details")).contains("days of leave"), "the question is not kept");

        cr.platform.updateSettings(admin, Map.of("ai_enabled", 0), null);
        try {
            int before = requests.size();
            assertEquals("AI.DISABLED", assertThrows(OoaException.class, () -> tries().ask(admin, embeddedBase("Leave of local", "local"), new HashMap<>(q), null)).code());
            assertEquals(before, requests.size(), "no model call while AI is switched off");
        } finally {
            cr.platform.updateSettings(admin, Map.of("ai_enabled", 1), null);
        }
        assertEquals(List.of(), elsewhereCalls);
    }
}
