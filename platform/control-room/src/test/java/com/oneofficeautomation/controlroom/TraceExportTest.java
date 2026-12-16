package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 4.11e: trace export to an OpenTelemetry collector (a stub here). Its settings are checked (address rules, header
 * values as vault references the person may use) and kept out of the general Settings; a test send reaches the
 * collector with the header from the vault; a finished run's trace is sent once export is on, retried after a 503, with
 * the GenAI attribute names and the cost, and without values; with export off nothing is sent.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TraceExportTest {
    Db db; ControlRoom cr; ControlRoom.User admin;
    Map<String, Object> dev;
    HttpServer collector;
    String base;
    record Got(String path, Map<String, String> headers, String body) { }
    final List<Got> got = new CopyOnWriteArrayList<>();
    final Map<String, List<Integer>> answers = new ConcurrentHashMap<>();
    final Map<String, AtomicInteger> calls = new ConcurrentHashMap<>();

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-trace-export");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        cr.checkin(admin, "Tr/Parent.flow.json", LicensingAndChecksTest.agent("parent"), "v1", true, null);
        Map<String, Object> r = cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "Ex-PC", "ex-pc", "Windows 11", "0.2.0", null);
        dev = cr.device((String) r.get("device_id"), (String) r.get("secret"));
        Map<String, Object> priced = new LinkedHashMap<>(Map.of("name", "priced", "provider", "openai", "model", "model-a"));
        priced.put("price_in_per_1k", "0.5"); priced.put("price_out_per_1k", "1.5"); priced.put("currency", "eur");
        cr.platform.saveModelConnection(admin, priced, null);
        cr.createLocker(admin, "otel", "Collector", "user:admin", null);
        cr.setCredential(admin, "otel", "collector", "key", "k-123", null);
        collector = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        collector.createContext("/", ex -> {
            String path = ex.getRequestURI().getPath();
            Map<String, String> h = new HashMap<>();
            ex.getRequestHeaders().forEach((k, v) -> h.put(k.toLowerCase(Locale.ROOT), v.get(0)));
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            int n = calls.computeIfAbsent(path, k -> new AtomicInteger()).getAndIncrement();
            List<Integer> a = answers.getOrDefault(path, List.of(200));
            int code = a.get(Math.min(n, a.size() - 1));
            if (code / 100 == 2) got.add(new Got(path, h, body));
            ex.sendResponseHeaders(code, -1);
            ex.close();
        });
        collector.start();
        base = "http://127.0.0.1:" + collector.getAddress().getPort();
        cr.platform.updateSettings(admin, Map.of("events_allow_http", 1, "events_allow_private", 1), null);
        cr.events.traces.firstDelayMs = 50;
        cr.events.traces.backoffMs = new long[] { 100, 100, 100, 100 };
    }

    @AfterAll void stop() { collector.stop(0); cr.triggerPollers.stop(); db.close(); }

    @BeforeEach void clean() { got.clear(); answers.clear(); calls.clear(); }

    static String code(Runnable r) { return assertThrows(OoaException.class, r::run).code(); }

    String finishedRun() {
        String id = (String) cr.startRun("admin", "admin", "Tr/Parent.flow.json", (String) dev.get("id"), Map.of(), "manual", null).get("run_id");
        assertNotNull(cr.claimNext(dev));
        List<Object> sent = RunTraceTest.jobEvents(id);
        cr.appendEvents(dev, id, sent);
        Map<String, Object> call = new LinkedHashMap<>();
        call.put("ts", Instant.now().toString()); call.put("run_id", id); call.put("step_id", "s3"); call.put("purpose", "ai_agent");
        call.put("provider", "openai"); call.put("model", "model-a"); call.put("connection", "priced"); call.put("input_tokens", 100); call.put("output_tokens", 20); call.put("latency_ms", 30);
        cr.finish(dev, id, Map.of("status", "success", "ai_calls", List.of(call)));
        return id;
    }

    void waitFor(java.util.function.BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 200 && !done.getAsBoolean(); i++) Thread.sleep(50);
        assertTrue(done.getAsBoolean(), "in time");
    }

    @SuppressWarnings("unchecked")
    @Test @org.junit.jupiter.api.Order(1) void settingsAreCheckedAndATestTraceIsSent() {
        assertEquals("CR.BAD_INPUT", code(() -> cr.events.traces.save(admin, Map.of("enabled", true, "url", ""), null)), "no address, no export");
        assertEquals("CR.BAD_INPUT", code(() -> cr.events.traces.save(admin, Map.of("url", base, "headers", List.of(Map.of("name", "x-api-key", "ref", "k-123"))), null)), "a value is a vault reference");
        assertEquals("CR.BAD_INPUT", code(() -> cr.events.traces.save(admin, Map.of("url", base, "headers", List.of(Map.of("name", "Host", "ref", "otel/collector/key"))), null)));
        assertEquals("CR.NOT_FOUND", code(() -> cr.events.traces.save(admin, Map.of("url", base, "headers", List.of(Map.of("name", "x-api-key", "ref", "nope/collector/key"))), null)));
        assertEquals("CR.BAD_INPUT", code(() -> cr.platform.updateSettings(admin, Map.of("otlp_url", "https://elsewhere.example"), null)), "not through the general Settings");
        cr.platform.updateSettings(admin, Map.of("events_allow_http", 0), null);
        try { assertEquals("CR.BAD_INPUT", code(() -> cr.events.traces.save(admin, Map.of("url", base), null)), "the event subscriptions' address rules"); }
        finally { cr.platform.updateSettings(admin, Map.of("events_allow_http", 1), null); }

        Map<String, Object> v = cr.events.traces.save(admin, Map.of("enabled", false, "url", base, "headers", List.of(Map.of("name", "x-api-key", "ref", "otel/collector/key"))), null);
        assertEquals(false, v.get("enabled"));
        assertEquals(List.of(Map.of("name", "x-api-key", "ref", "otel/collector/key")), v.get("headers"));
        assertFalse(JsonLite.write(v).contains("k-123"), "never the header's value");
        Map<String, Object> t = cr.events.traces.test(admin, null);
        assertEquals(true, t.get("ok"), String.valueOf(t));
        assertEquals(1, got.size());
        Got g = got.get(0);
        assertEquals("/v1/traces", g.path(), "added to an address with no path");
        assertEquals("k-123", g.headers().get("x-api-key"), "the header's value from the vault");
        assertTrue(g.headers().get("content-type").startsWith("application/json"));
        Map<String, Object> body = (Map<String, Object>) JsonLite.parse(g.body());
        assertTrue(body.containsKey("resourceSpans"));
        assertTrue(cr.count("SELECT COUNT(*) AS n FROM audit WHERE action = 'events.otlp_test'") >= 1);
        assertTrue(cr.count("SELECT COUNT(*) AS n FROM audit WHERE action = 'settings.update' AND details LIKE '%otlp_url%'") >= 1, "saving is audited");
    }

    @SuppressWarnings("unchecked")
    @Test @org.junit.jupiter.api.Order(2) void aFinishedRunsTraceIsSentAndRetried() throws Exception {
        cr.events.traces.save(admin, Map.of("enabled", true, "url", base + "/c/v1/traces", "headers", List.of(Map.of("name", "x-api-key", "ref", "otel/collector/key"))), null);
        answers.put("/c/v1/traces", List.of(503, 200));
        long before = cr.events.traces.sent.get();
        String id = finishedRun();
        waitFor(() -> got.stream().anyMatch(x -> x.path().equals("/c/v1/traces")));
        assertEquals(2, calls.get("/c/v1/traces").get(), "tried again after the 503");
        waitFor(() -> cr.events.traces.sent.get() == before + 1);
        Got g = got.stream().filter(x -> x.path().equals("/c/v1/traces")).findFirst().orElseThrow();
        assertFalse(g.body().contains("parent one") || g.body().contains("child one"), "no values in an exported trace");
        Map<String, Object> rs = (Map<String, Object>) ((List<Object>) ((Map<String, Object>) JsonLite.parse(g.body())).get("resourceSpans")).get(0);
        List<Object> spans = (List<Object>) ((Map<String, Object>) ((List<Object>) rs.get("scopeSpans")).get(0)).get("spans");
        String traceId = String.valueOf(((Map<String, Object>) spans.get(0)).get("traceId"));
        assertTrue(traceId.matches("[0-9a-f]{32}"), traceId);
        Map<String, Object> root = null, ai = null;
        Set<String> ids = new HashSet<>();
        for (Object o : spans) {
            Map<String, Object> s = (Map<String, Object>) o;
            assertEquals(traceId, s.get("traceId"), "one trace per run");
            assertTrue(String.valueOf(s.get("spanId")).matches("[0-9a-f]{16}"));
            ids.add(String.valueOf(s.get("spanId")));
            if (s.get("parentSpanId") == null) root = s;
            if (String.valueOf(s.get("name")).startsWith("chat ")) ai = s;
        }
        for (Object o : spans) { Object p = ((Map<?, ?>) o).get("parentSpanId"); if (p != null) assertTrue(ids.contains(String.valueOf(p)), "every parent is in the trace"); }
        assertNotNull(root);
        assertEquals("Tr/Parent.flow.json", root.get("name"));
        assertEquals(1, ((Number) ((Map<String, Object>) root.get("status")).get("code")).intValue(), "OK");
        assertNotNull(ai, "the AI call is a span");
        Map<String, Object> attrs = new HashMap<>();
        for (Object a : (List<Object>) ai.get("attributes")) { Map<String, Object> m = (Map<String, Object>) a; attrs.put(String.valueOf(m.get("key")), ((Map<String, Object>) m.get("value")).values().iterator().next()); }
        assertEquals("chat", attrs.get("gen_ai.operation.name"));
        assertEquals("openai", attrs.get("gen_ai.provider.name"));
        assertEquals("model-a", attrs.get("gen_ai.request.model"));
        assertEquals("100", String.valueOf(attrs.get("gen_ai.usage.input_tokens")));
        assertEquals("20", String.valueOf(attrs.get("gen_ai.usage.output_tokens")));
        assertEquals(0.08, ((Number) attrs.get("ooa.ai.cost")).doubleValue(), 1e-9);
        assertEquals("EUR", attrs.get("ooa.ai.currency"));
        Map<String, Object> view = cr.events.traces.view(admin);
        assertEquals(before + 1, ((Number) ((Map<String, Object>) view.get("this_node")).get("sent")).longValue());
        assertNotNull(id);
    }

    @Test @org.junit.jupiter.api.Order(3) void withExportOffNothingIsSent() throws Exception {
        cr.events.traces.save(admin, Map.of("enabled", false), null);
        finishedRun();
        Thread.sleep(400);
        assertEquals(List.of(), got);
    }
}
