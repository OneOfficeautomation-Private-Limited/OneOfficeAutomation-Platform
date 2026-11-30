package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The AI gateway (/api/ai/v1, ADR-002, 4.0): a registered service calls a model through a Model connection or an alias;
 * refused without its token, for another tenant, with AI off or too large a request; the organisation's guardrail
 * prompt is added and personal data masked; a failing or over-budget connection gives way to the alias's fallback; and
 * every call is recorded with the caller, document, process, pages and cost. A small server plays the model provider.
 */
class AiGatewayTest {
    Path data;
    Db db;
    ControlRoom cr;
    ControlRoom.User admin;
    ControlRoomServer server;
    HttpServer provider;
    final List<Map<String, Object>> seen = new CopyOnWriteArrayList<>();
    final HttpClient http = HttpClient.newHttpClient();
    volatile String token = "svc-token-1";

    @BeforeEach
    void start() throws Exception {
        data = Files.createTempDirectory("ooa-ai-gateway");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        cr.aiGateway.register(new AiGateway.Caller("docflow", "document", "Document Automation", () -> token));
        // the model provider: /ok answers (echoing what it was sent), /down fails with 503
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext("/", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            @SuppressWarnings("unchecked") Map<String, Object> req = (Map<String, Object>) JsonLite.parse(body);
            seen.add(Map.of("path", ex.getRequestURI().getPath(), "body", req));
            byte[] out;
            int status;
            if (ex.getRequestURI().getPath().startsWith("/down")) { status = 503; out = "{\"error\":{\"message\":\"overloaded\"}}".getBytes(StandardCharsets.UTF_8); }
            else {
                List<?> msgs = (List<?>) req.get("messages");
                Object last = ((Map<?, ?>) msgs.get(msgs.size() - 1)).get("content");
                String echo = last instanceof String s ? s : "parts";
                status = 200;
                out = JsonLite.write(Map.of("choices", List.of(Map.of("message", Map.of("role", "assistant", "content", "{\"answer\": \"" + echo.replace("\"", "'") + "\"}"))),
                        "usage", Map.of("prompt_tokens", 100, "completion_tokens", 20))).getBytes(StandardCharsets.UTF_8);
            }
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(status, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        provider.start();
        String base = "http://127.0.0.1:" + provider.getAddress().getPort();
        cr.platform.saveModelConnection(admin, conn("ok", base + "/ok/v1"), null);
        cr.platform.saveModelConnection(admin, conn("down", base + "/down/v1"), null);
        server = new ControlRoomServer(cr, "127.0.0.1", 0);
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop();
        provider.stop(0);
        cr.triggerPollers.stop();
        db.close();
    }

    static Map<String, Object> conn(String name, String base) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("name", name); c.put("provider", "openai_compatible"); c.put("model", "local-model"); c.put("base_url", base);
        c.put("price_in_per_1k", "0.5"); c.put("price_out_per_1k", "1.5"); c.put("currency", "usd"); c.put("region", "on premises");
        return c;
    }

    HttpResponse<String> call(String route, String method, Object body, String bearer, String tenant) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/api/" + route));
        if (bearer != null) b.header("Authorization", "Bearer " + bearer);
        if (tenant != null) b.header("X-OOA-Tenant", tenant);
        if (method.equals("POST")) b.POST(HttpRequest.BodyPublishers.ofString(body instanceof String s ? s : JsonLite.write(body))).header("Content-Type", "application/json");
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> json(HttpResponse<String> r) { return (Map<String, Object>) JsonLite.parse(r.body()); }

    static Map<String, Object> ask(String alias, String text) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (alias != null) m.put("alias", alias);
        m.put("purpose", "extract");
        m.put("messages", List.of(Map.of("role", "system", "content", "Read the invoice."), Map.of("role", "user", "content", text)));
        m.put("json", true);
        m.put("documentId", "doc-42");
        m.put("processId", "invoices");
        m.put("pages", 2);
        return m;
    }

    @Test
    void aServiceWithItsTokenCallsAModelAndTheCallIsRecorded() throws Exception {
        // no alias set: the default connection (the first by name, "down"), which fails, with no fallback
        HttpResponse<String> r = call("ai/v1/chat", "POST", ask(null, "Invoice INV-7"), "svc-token-1", "default");
        assertEquals(502, r.statusCode(), r.body());
        assertTrue(r.body().contains("AI.SERVER_ERROR"), r.body());
        // the working connection by name
        HttpResponse<String> ok = call("ai/v1/chat", "POST", Map.of("connection", "ok", "purpose", "extract", "json", true, "documentId", "doc-42", "processId", "invoices", "pages", 2,
                "messages", List.of(Map.of("role", "user", "content", "Invoice INV-7"))), "svc-token-1", "default");
        assertEquals(200, ok.statusCode(), ok.body());
        Map<String, Object> out = json(ok);
        assertEquals("{\"answer\": \"Invoice INV-7\"}", out.get("text"));
        assertEquals("ok", out.get("connection"));
        assertEquals("local-model", out.get("model"));
        assertEquals(100, ((Number) out.get("input_tokens")).intValue());
        Map<String, Object> sent = lastBody();
        assertEquals(Map.of("type", "json_object"), sent.get("response_format"), "json mode reaches the provider");
        Map<String, Object> row = db.one("SELECT * FROM ai_calls WHERE connection = 'ok' ORDER BY ts DESC LIMIT 1");
        assertEquals("docflow", row.get("caller"));
        assertEquals("document:extract", row.get("purpose"));
        assertEquals("doc-42", row.get("document_id"));
        assertEquals("invoices", row.get("process_id"));
        assertEquals(2, ((Number) row.get("pages")).intValue());
        assertEquals("Document Automation", row.get("bot_path"));
        assertEquals("service:docflow", row.get("requested_by"));
        assertEquals(0.08, ((Number) row.get("cost")).doubleValue(), 1e-9, "100 x 0.5 + 20 x 1.5 per 1,000 tokens");
        assertNotNull(row.get("prompt_sha256"));
    }

    @Test
    void refusedWithoutItsTokenForAnotherTenantAndWhenAiIsOff() throws Exception {
        assertEquals(401, call("ai/v1/chat", "POST", ask("x", "hi"), null, null).statusCode());
        assertEquals(401, call("ai/v1/chat", "POST", ask("x", "hi"), "wrong", null).statusCode());
        assertEquals(403, call("ai/v1/chat", "POST", ask("x", "hi"), "svc-token-1", "acme").statusCode());
        token = "";   // the service is not set up: it cannot call
        assertEquals(401, call("ai/v1/health", "GET", null, "", null).statusCode());
        token = "svc-token-1";
        assertTrue(((Number) db.one("SELECT COUNT(*) AS n FROM audit WHERE action = 'ai.gateway.refused'").get("n")).intValue() >= 4, "refusals are audited");
        cr.platform.updateSettings(admin, Map.of("ai_enabled", 0), null);
        HttpResponse<String> off = call("ai/v1/chat", "POST", ask(null, "hi"), "svc-token-1", "default");
        assertEquals(403, off.statusCode());
        assertTrue(off.body().contains("AI.DISABLED"));
    }

    @Test
    void theGuardrailPromptIsAddedAndPersonalDataMasked() throws Exception {
        cr.platform.updateSettings(admin, Map.of("ai_guardrail_prompt", "Never invent values. Answer in English."), null);
        HttpResponse<String> r = call("ai/v1/chat", "POST", Map.of("connection", "ok", "messages", List.of(Map.of("role", "user", "content", "Write to ann@acme.example"))), "svc-token-1", null);
        assertEquals(200, r.statusCode(), r.body());
        @SuppressWarnings("unchecked") List<Map<String, Object>> msgs = (List<Map<String, Object>>) lastBody().get("messages");
        assertEquals("system", msgs.get(0).get("role"));
        assertTrue(String.valueOf(msgs.get(0).get("content")).startsWith(AiGateway.GUARDRAIL_HEADING + "Never invent values."));
        String userSent = String.valueOf(msgs.get(msgs.size() - 1).get("content"));
        assertFalse(userSent.contains("ann@acme.example"), "the model does not see the e-mail address: " + userSent);
        Map<String, Object> out = json(r);
        assertTrue(String.valueOf(out.get("text")).contains("ann@acme.example"), "the answer is unmasked again: " + out.get("text"));
        assertEquals(1, ((Number) ((Map<?, ?>) out.get("masked")).get("EMAIL")).intValue());
        cr.platform.updateSettings(admin, Map.of("ai_gateway_mask_pii", 0), null);
        call("ai/v1/chat", "POST", Map.of("connection", "ok", "messages", List.of(Map.of("role", "user", "content", "Write to ann@acme.example"))), "svc-token-1", null);
        @SuppressWarnings("unchecked") List<Map<String, Object>> plain = (List<Map<String, Object>>) lastBody().get("messages");
        assertTrue(String.valueOf(plain.get(plain.size() - 1).get("content")).contains("ann@acme.example"));
    }

    @Test
    void anAliasFallsBackWhenItsConnectionFailsOrItsBudgetIsUsedUp() throws Exception {
        cr.aiGateway.saveAlias(admin, "document-extract", Map.of("connection", "down", "fallbacks", List.of("ok"), "description", "Fields from documents"), null);
        HttpResponse<String> r = call("ai/v1/chat", "POST", ask("document-extract", "INV-7"), "svc-token-1", null);
        assertEquals(200, r.statusCode(), r.body());
        Map<String, Object> out = json(r);
        assertEquals("ok", out.get("connection"));
        assertEquals("document-extract", out.get("alias"));
        assertEquals(List.of(Map.of("connection", "down", "code", "AI.SERVER_ERROR")), out.get("fallbackFrom"));

        // the working connection's budget used up, and no fallback left: stopped
        Map<String, Object> small = conn("ok", "http://127.0.0.1:" + provider.getAddress().getPort() + "/ok/v1");
        small.put("monthly_tokens", 50);
        cr.platform.saveModelConnection(admin, small, null);
        cr.aiGateway.saveAlias(admin, "document-classify", Map.of("connection", "ok"), null);
        HttpResponse<String> over = call("ai/v1/chat", "POST", ask("document-classify", "INV-7"), "svc-token-1", null);
        assertEquals(429, over.statusCode(), over.body());
        assertTrue(over.body().contains("AI.BUDGET_REACHED"));
        // a connection over budget gives way to the next in the alias
        cr.aiGateway.saveAlias(admin, "document-verify", Map.of("connection", "ok", "fallbacks", List.of("down")), null);
        HttpResponse<String> both = call("ai/v1/chat", "POST", ask("document-verify", "INV-7"), "svc-token-1", null);
        assertEquals(502, both.statusCode(), "the fallback fails too: its error is the answer");
    }

    @Test
    void aliasesAndTheModelCatalogue() throws Exception {
        assertThrows(OoaException.class, () -> cr.aiGateway.saveAlias(admin, "Document Extract", Map.of("connection", "ok"), null), "alias names");
        assertThrows(OoaException.class, () -> cr.aiGateway.saveAlias(admin, "document-extract", Map.of("connection", "nope"), null), "unknown connection");
        Map<String, Object> retiring = conn("old", "http://localhost:11434/v1");
        retiring.put("retires_on", LocalDate.now(ZoneOffset.UTC).plusDays(30).toString());
        cr.platform.saveModelConnection(admin, retiring, null);
        cr.aiGateway.saveAlias(admin, "document-extract", Map.of("connection", "old", "fallbacks", List.of("ok", "ok", "old")), null);
        Map<String, Object> a = cr.aiGateway.aliases().get(0);
        assertEquals(List.of("ok"), a.get("fallbacks"), "no repeats, not itself");
        assertEquals(true, a.get("retiring"));
        assertEquals(true, a.get("local"));
        Map<String, Object> listed = cr.platform.modelConnections(admin).stream().filter(c -> "ok".equals(c.get("name"))).findFirst().orElseThrow();
        assertEquals("USD", listed.get("currency"));
        assertEquals("on premises", listed.get("region"));
        assertEquals(false, listed.get("retiring"));
        assertEquals(true, listed.get("local"), "127.0.0.1");
        for (Map<String, String> bad : List.of(Map.of("price_in_per_1k", "-1"), Map.of("currency", "dollars"), Map.of("retires_on", "next year"))) {
            Map<String, Object> c = new LinkedHashMap<>(conn("x", "http://127.0.0.1/v1"));
            c.putAll(bad);
            assertThrows(OoaException.class, () -> cr.platform.saveModelConnection(admin, c, null), bad.toString());
        }
        HttpResponse<String> health = call("ai/v1/health", "GET", null, "svc-token-1", "default");
        assertEquals(200, health.statusCode(), health.body());
        Map<String, Object> h = json(health);
        assertEquals(true, h.get("enabled"));
        assertEquals("docflow", h.get("caller"));
        assertEquals("down", h.get("defaultConnection"));
        assertEquals(true, h.get("defaultLocal"), "an OpenAI-compatible model at 127.0.0.1");
        assertEquals(1, ((List<?>) h.get("aliases")).size());
        cr.aiGateway.deleteAlias(admin, "document-extract", null);
        assertTrue(cr.aiGateway.aliases().isEmpty());
    }

    @Test
    @SuppressWarnings("unchecked")
    void theDefaultConnectionAndEachModelNamesUseThisMonth() throws Exception {
        // the default: the first by name until one is chosen; an unknown one is refused; empty goes back to the first
        assertEquals("down", cr.aiGateway.defaults().get("defaultConnection"));
        assertEquals("ok", cr.aiGateway.saveDefault(admin, Map.of("connection", "ok"), null).get("defaultConnection"));
        assertEquals(List.of("ok"), cr.aiGateway.route(null, null), "a call naming nothing uses the chosen default");
        assertThrows(OoaException.class, () -> cr.aiGateway.saveDefault(admin, Map.of("connection", "nope"), null));
        assertEquals("down", cr.aiGateway.saveDefault(admin, Map.of("connection", ""), null).get("defaultConnection"));
        assertTrue(((Number) db.one("SELECT COUNT(*) AS n FROM audit WHERE action = 'settings.update'").get("n")).intValue() >= 2, "each choice is audited");

        // calls through an alias are recorded with it, and counted per alias, connection and service
        cr.aiGateway.saveAlias(admin, "document-extract", Map.of("connection", "down", "fallbacks", List.of("ok")), null);
        for (int i = 0; i < 2; i++) assertEquals(200, call("ai/v1/chat", "POST", ask("document-extract", "INV-" + i), "svc-token-1", null).statusCode());
        assertEquals("document-extract", db.one("SELECT alias FROM ai_calls WHERE connection = 'ok' ORDER BY ts DESC LIMIT 1").get("alias"));
        Map<String, Object> a = cr.aiGateway.aliasesWithUsage().get(0);
        Map<String, Object> month = (Map<String, Object>) a.get("thisMonth");
        assertTrue(((Number) month.get("calls")).longValue() >= 2, month.toString());
        assertEquals(2L, ((Number) ((Map<String, Object>) month.get("byConnection")).get("ok")).longValue(), month.toString());
        assertEquals(List.of("Document Automation"), month.get("askedBy"));
        assertTrue(((Number) ((Map<String, Object>) month.get("cost")).get("USD")).doubleValue() > 0, month.toString());
        // the route Model names reads: aliases with use, and the default
        HttpResponse<String> listed = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/api/ai/v1/aliases"))
                .header("Authorization", "Bearer " + cr.login("admin", "Admin-Passw0rd-2026", null).get("token")).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, listed.statusCode(), listed.body());
        assertTrue(listed.body().contains("\"thisMonth\"") && listed.body().contains("\"defaultConnection\":\"down\""), listed.body());
    }

    @Test
    void requestsAreChecked() throws Exception {
        assertEquals(400, call("ai/v1/chat", "POST", Map.of("connection", "ok", "messages", List.of()), "svc-token-1", null).statusCode());
        assertEquals(400, call("ai/v1/chat", "POST", Map.of("connection", "ok", "messages", List.of(Map.of("role", "tool", "content", "x"))), "svc-token-1", null).statusCode());
        assertEquals(400, call("ai/v1/chat", "POST", Map.of("connection", "ok", "messages", List.of(Map.of("role", "user", "content",
                List.of(Map.of("type", "image", "url", "http://example.com/a.png"))))), "svc-token-1", null).statusCode(), "images carry their data");
        assertEquals(400, call("ai/v1/chat", "POST", "{not json", "svc-token-1", null).statusCode());
        cr.platform.updateSettings(admin, Map.of("ai_gateway_max_mb", 1), null);
        String big = "x".repeat(1_500_000);
        HttpResponse<String> large = call("ai/v1/chat", "POST", Map.of("connection", "ok", "messages", List.of(Map.of("role", "user", "content", big))), "svc-token-1", null);
        assertEquals(413, large.statusCode(), large.body().length() > 200 ? large.body().substring(0, 200) : large.body());
        // an image part goes through as the model client's neutral format
        HttpResponse<String> img = call("ai/v1/chat", "POST", Map.of("connection", "ok", "messages", List.of(Map.of("role", "user", "content",
                List.of(Map.of("type", "text", "text", "Read this page"), Map.of("type", "image", "media_type", "image/png", "data", "iVBORw0KGgo="))))), "svc-token-1", null);
        assertEquals(200, img.statusCode(), img.body());
        assertTrue(JsonLite.write(lastBody()).contains("data:image/png;base64,iVBORw0KGgo="), "sent as an OpenAI image");
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> lastBody() { return (Map<String, Object>) seen.get(seen.size() - 1).get("body"); }
}
