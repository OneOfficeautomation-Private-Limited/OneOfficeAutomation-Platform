package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.runs.RunTrace;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.runner.*;
import com.oneofficeautomation.sdk.*;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 4.11: a run's trace is built from its events: a child agent, an AI agent's tool run and parallel branches each
 * nest under the step they belong to; each step's AI calls come with tokens and a cost One CommandCenter worked out from
 * the connection's prices (Q18), which AI governance and the run's AI calls show too. The trace needs View on the
 * agent's folder.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RunTraceTest {
    Db db; ControlRoom cr; ControlRoom.User admin, bob;
    Map<String, Object> dev;

    static final String CHILD = """
        {"kind":"TaskBot","id":"child","name":"child","variables":[],"steps":[{"id":"s1","action":"core/log","args":{"message":"child one"}}]}""";
    static final String TOOL = """
        {"kind":"TaskBot","id":"tool","name":"tool","variables":[],"steps":[{"id":"s1","action":"core/log","args":{"message":"tool one"}}]}""";
    static final String PARENT = """
        {"kind":"TaskBot","id":"parent","name":"parent","description":"t","variables":[],
         "steps":[{"id":"s1","action":"core/log","args":{"message":"parent one"}},
                  {"id":"s2","action":"core/run_bot","args":{"automation":"child"}},
                  {"id":"s3","action":"acme.tools/use","args":{"automation":"tool"}},
                  {"id":"s4","action":"core/parallel","children":[
                     {"id":"b1","action":"core/log","args":{"message":"branch one"}},
                     {"id":"b2","action":"core/step","children":[{"id":"b2a","action":"core/log","args":{"message":"branch two"}}]}]},
                  {"id":"s5","action":"core/log","args":{"message":"parent last"}}]}""";

    /** The events a runner sends for the job (the run, its child agent and its tool run), through one numbering. */
    static List<Object> jobEvents(String runId) {
        PackageRegistry registry = FirstPartyPackages.registry();
        PackageSigning.PublisherKey acme = PackageSigning.PublisherKey.generate("acme");
        registry.trust(acme);
        registry.install(RunEventsTest.Tools.class, PackageSigning.sign(RunEventsTest.Tools.class, acme));
        Map<String, String> flows = Map.of("child", CHILD, "tool", TOOL);
        AutomationRepository repo = (id, v) -> { String f = flows.get(id); if (f == null) throw new OoaException("REPO.NOT_FOUND", id); return RunEventsTest.flow(f); };
        Runner[] holder = new Runner[1];
        AtomicBoolean cancel = new AtomicBoolean();
        BotInvoker invoker = new BotInvoker() {
            public RunResult invoke(String id, Map<String, Object> in) { return holder[0].run(repo.get(id, "production"), in, new Runner.RunOptions().cancel(cancel)); }
            public RunResult invoke(String id, Map<String, Object> in, SubRun sub) {
                return holder[0].run(repo.get(id, "production"), in, new Runner.RunOptions().runId(sub.id()).parent(sub.parentRunId(), sub.parentStep()).cancel(cancel));
            }
        };
        List<Object> sent = new ArrayList<>();
        holder[0] = Runner.builder(registry).sink(EventSink.oneNumbering(e -> sent.add(e.toMap()))).service("repository", repo).service("bot_invoker", invoker).build();
        RunResult r = holder[0].run(RunEventsTest.flow(PARENT), Map.of(), new Runner.RunOptions().runId(runId));
        assertEquals("success", r.status(), String.valueOf(r.error()));
        return sent;
    }

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-run-trace");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        bob = RepositoryLifecycleTest.person(cr, admin, "bob", "bot_creator");
        cr.checkin(admin, "Tr/Parent.flow.json", LicensingAndChecksTest.agent("parent"), "v1", true, null);
        Map<String, Object> r = cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "Tr-PC", "tr-pc", "Windows 11", "0.2.0", null);
        dev = cr.device((String) r.get("device_id"), (String) r.get("secret"));
        Map<String, Object> priced = new LinkedHashMap<>(Map.of("name", "priced", "provider", "openai", "model", "model-a"));
        priced.put("price_in_per_1k", "0.5"); priced.put("price_out_per_1k", "1.5"); priced.put("currency", "eur");
        cr.platform.saveModelConnection(admin, priced, null);
        cr.platform.saveModelConnection(admin, Map.of("name", "free", "provider", "openai", "model", "model-b"), null);
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    String runningRun() {
        String id = (String) cr.startRun("admin", "admin", "Tr/Parent.flow.json", (String) dev.get("id"), Map.of(), "manual", null).get("run_id");
        assertNotNull(cr.claimNext(dev));
        return id;
    }

    static Map<String, Object> call(String runId, String step, String connection, int in, int out) {
        Map<String, Object> c = new LinkedHashMap<>();
        // a second ago: the figures read calls before now, and the clock of Windows can stand still for 16 ms
        c.put("ts", Instant.now().minusSeconds(1).toString()); c.put("run_id", runId); c.put("step_id", step); c.put("purpose", "ai_agent");
        c.put("provider", "openai"); c.put("model", "model-x"); c.put("connection", connection); c.put("input_tokens", in); c.put("output_tokens", out); c.put("latency_ms", 40);
        c.put("cost", 99.0);   // a figure a runner sends is not taken
        return c;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> span(List<Object> spans, String run, String step) {
        return (Map<String, Object>) spans.stream().filter(o -> {
            Map<?, ?> s = (Map<?, ?>) o;
            return run.equals(s.get("run")) && (step == null ? "run".equals(s.get("kind")) : step.equals(s.get("step")));
        }).findFirst().orElseThrow(() -> new AssertionError("no span " + run + " " + step + " in " + spans));
    }

    static double eur(Object cost) { return ((Number) ((Map<?, ?>) cost).get("EUR")).doubleValue(); }

    @SuppressWarnings("unchecked")
    @Test void aRunWithAChildAgentAToolRunAndParallelBranches() {
        String id = runningRun();
        List<Object> sent = jobEvents(id);
        cr.appendEvents(dev, id, sent);
        String tool = sent.stream().map(e -> String.valueOf(((Map<?, ?>) e).get("runId"))).filter(r -> r.startsWith(id + ".s3.tool-")).findFirst().orElseThrow();
        cr.finish(dev, id, Map.of("status", "success", "ai_calls", List.of(call(id, "s3", "priced", 100, 20), call(tool, "s1", "priced", 1000, 0), call(id, "b2a", "free", 5, 5))));

        Map<String, Object> t = new RunTrace(cr).trace(admin, id);
        List<Object> spans = (List<Object>) t.get("spans");
        Map<String, Object> root = span(spans, id, null);
        assertNull(root.get("parent"));
        assertEquals("success", root.get("status"));
        assertEquals("Tr/Parent.flow.json", root.get("name"));
        // the child agent sits under the step that ran it, its step under it
        Map<String, Object> s2 = span(spans, id, "s2"), child = span(spans, id + ".s2", null), childStep = span(spans, id + ".s2", "s1");
        assertEquals(root.get("id"), s2.get("parent"));
        assertEquals(s2.get("id"), child.get("parent"));
        assertEquals(child.get("id"), childStep.get("parent"));
        assertEquals("core/log", childStep.get("name"));
        // the AI agent's tool run sits under its step
        Map<String, Object> s3 = span(spans, id, "s3"), toolRun = span(spans, tool, null), toolStep = span(spans, tool, "s1");
        assertEquals(s3.get("id"), toolRun.get("parent"));
        assertEquals(toolRun.get("id"), toolStep.get("parent"));
        // parallel branches sit in the parallel step, b2a in b2
        Map<String, Object> s4 = span(spans, id, "s4"), b1 = span(spans, id, "b1"), b2 = span(spans, id, "b2"), b2a = span(spans, id, "b2a");
        assertEquals(s4.get("id"), b1.get("parent"));
        assertEquals(s4.get("id"), b2.get("parent"));
        assertEquals(b2.get("id"), b2a.get("parent"));
        assertEquals(3, ((Number) b2a.get("depth")).intValue());
        assertEquals(root.get("id"), span(spans, id, "s5").get("parent"));
        for (Object o : spans) {
            Map<String, Object> s = (Map<String, Object>) o;
            assertEquals("success", s.get("status"), "every span ended well: " + s);
            assertNotNull(s.get("start"));
            assertNotNull(s.get("end"));
        }
        // each step's AI calls, with a cost from the connection's prices (100 x 0.5 + 20 x 1.5 per 1,000 tokens)
        assertEquals(0.08, eur(((Map<String, Object>) s3.get("ai")).get("cost")), 1e-9);
        assertEquals(0.5, eur(((Map<String, Object>) toolStep.get("ai")).get("cost")), 1e-9, "the tool run's call is under the tool run's step");
        Map<String, Object> free = (Map<String, Object>) b2a.get("ai");
        assertEquals(1, ((Number) free.get("calls")).intValue());
        assertEquals(Map.of(), free.get("cost"), "a connection with no prices has no cost");
        Map<String, Object> totals = (Map<String, Object>) t.get("totals");
        assertEquals(3L, ((Number) totals.get("ai_calls")).longValue());
        assertEquals(1105L, ((Number) totals.get("input_tokens")).longValue());
        assertEquals(0.58, eur(totals.get("cost")), 1e-9);
        assertEquals(2, ((Number) totals.get("sub_runs")).intValue());
        assertEquals(Boolean.FALSE, t.get("truncated"));
        assertFalse(JsonLite.write(t).contains("parent one"), "no values in a trace");

        // the stored calls keep their step and sub-run; the run's AI calls and AI governance show the cost
        Map<String, Object> toolRow = db.one("SELECT step_id, sub_run_id, cost FROM ai_calls WHERE run_id = ? AND sub_run_id IS NOT NULL", id);
        assertEquals("s1", toolRow.get("step_id"));
        assertEquals(tool, toolRow.get("sub_run_id"));
        List<Map<String, Object>> calls = cr.platform.aiCallsOfRun(admin, id);
        Map<String, Object> first = calls.stream().filter(c -> "s3".equals(c.get("step_id"))).findFirst().orElseThrow();
        assertEquals(0.08, ((Number) first.get("cost")).doubleValue(), 1e-9);
        assertEquals("EUR", first.get("currency"));
        Map<String, Object> gov = cr.platform.aiGovernance(admin, 30);
        assertEquals(0.58, eur(((Map<String, Object>) gov.get("totals")).get("cost")), 1e-9);
        Map<String, Object> agent = ((List<Map<String, Object>>) gov.get("by_agent")).stream().filter(a -> "Tr/Parent.flow.json".equals(a.get("bot_path"))).findFirst().orElseThrow();
        assertEquals(0.58, eur(agent.get("cost")), 1e-9);
        assertTrue(((List<Map<String, Object>>) gov.get("recent")).stream().anyMatch(c -> "EUR".equals(c.get("currency"))));

        // View on the agent's folder is needed
        cr.folders.setPermissions(admin, "Tr", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
        try {
            assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> new RunTrace(cr).trace(bob, id)).code());
        } finally { cr.folders.setPermissions(admin, "Tr", List.of(), null); }
        assertNotNull(new RunTrace(cr).trace(bob, id));
    }

    /** Events from a release before Phase 4.11 do not name the step they sit in: a step sits in the step still open. */
    @SuppressWarnings("unchecked")
    @Test void olderEventsNestByWhatIsOpen() {
        String id = runningRun();
        List<Object> ev = new ArrayList<>();
        int[] seq = { 0 };
        java.util.function.BiConsumer<String, String> add = (type, step) -> ev.add(new LinkedHashMap<>(Map.of("seq", ++seq[0], "runId", id, "type", type, "ts", 1000.0 + seq[0],
                "stepId", step, "data", Map.of("action", step.equals("a") ? "core/step" : "core/log"))));
        ev.add(Map.of("seq", ++seq[0], "runId", id, "type", "run.started", "ts", 1000.0, "data", Map.of("automation", "parent")));
        add.accept("step.started", "a"); add.accept("step.started", "a1"); add.accept("step.finished", "a1"); add.accept("step.finished", "a");
        add.accept("step.started", "b"); add.accept("step.failed", "b");
        cr.appendEvents(dev, id, ev);
        cr.finish(dev, id, Map.of("status", "failed", "error", Map.of("code", "LOG.BAD", "message", "bad")));
        Map<String, Object> t = new RunTrace(cr).trace(admin, id);
        List<Object> spans = (List<Object>) t.get("spans");
        Map<String, Object> root = span(spans, id, null), a = span(spans, id, "a");
        assertEquals(a.get("id"), span(spans, id, "a1").get("parent"));
        assertEquals(root.get("id"), span(spans, id, "b").get("parent"));
        assertEquals("failed", span(spans, id, "b").get("status"));
        assertEquals("failed", root.get("status"));
        assertEquals("LOG.BAD", root.get("code"));
        assertEquals("LOG.BAD", ((Map<String, Object>) t.get("run")).get("error_code"));
    }
}
