package com.oneofficeautomation.packages;

import com.oneofficeautomation.sdk.ActionContext;
import com.oneofficeautomation.sdk.ActionException;
import com.oneofficeautomation.sdk.JsonLite;
import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.util.*;
import java.util.function.Supplier;

import static com.oneofficeautomation.packages.ConnectorsTest.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 4.8c (Q12-Q14): the runner's model calls move to the connection's fallback on errors worth retrying elsewhere,
 * after the retirement date and outside the folder's data regions; never round in a loop and at most three fallbacks;
 * the step stays on the fallback; the governance record names the connection that answered.
 */
class ModelFallbackRoutingTest {

    static final String ANSWER = "{\"choices\":[{\"message\":{\"content\":\"from %s\"}}],\"usage\":{\"prompt_tokens\":3,\"completion_tokens\":2}}";

    static String conn(String name, Fake f, String... more) {
        StringBuilder b = new StringBuilder("{\"name\":\"" + name + "\",\"provider\":\"openai_compatible\",\"model\":\"m-" + name + "\",\"base_url\":\"" + f.url() + "/v1\"");
        for (int i = 0; i < more.length; i += 2) b.append(",\"").append(more[i]).append("\":\"").append(more[i + 1]).append('"');
        return b.append('}').toString();
    }

    static Path workspace(String... connections) throws Exception {
        Path w = Files.createTempDirectory("ooa-fallback");
        Files.writeString(w.resolve("model-connections.json"), "{\"connections\":[" + String.join(",", connections) + "]}");
        return w;
    }

    static ActionContext ctx(Path w, Map<String, Object> guardrails, List<String> logs) {
        Map<String, Object> services = new HashMap<>();
        services.put("ai_guardrails", (Supplier<Object>) () -> guardrails);
        return new ActionContext("run_fallback", "s1", "default", w, new HashMap<>(), services, new java.util.concurrent.atomic.AtomicBoolean(), List::of, (l, m) -> logs.add(m));
    }

    static String ask(ActionContext ctx, LlmClient.Config cfg) {
        return LlmClient.chat(ctx, cfg, List.of(Map.of("role", "user", "content", "Hello")), List.of(), false, "test").text();
    }

    static Fake answering(String who) throws Exception {
        Fake f = new Fake();
        f.on("POST /v1/chat/completions", c -> ok(String.format(ANSWER, who)));
        return f;
    }

    static Fake failing() throws Exception {
        Fake f = new Fake();
        f.on("POST /v1/chat/completions", c -> new Object[]{503, "{\"error\":{\"message\":\"overloaded\"}}"});
        return f;
    }

    static long calls(Fake f) { return f.calls.size(); }

    @SuppressWarnings("unchecked")
    static String lastConnection(Path w) throws Exception {
        List<String> lines = Files.readAllLines(w.resolve("ai-governance.jsonl"));
        return (String) ((Map<String, Object>) JsonLite.parse(lines.get(lines.size() - 1))).get("connection");
    }

    @Test void aServerErrorMovesToTheFallbackAndTheStepStaysOnIt() throws Exception {
        try (Fake bad = failing(); Fake good = answering("b")) {
            Path w = workspace(conn("a", bad, "fallback", "b"), conn("b", good));
            List<String> logs = new ArrayList<>();
            ActionContext step = ctx(w, Map.of(), logs);
            LlmClient.Config cfg = ModelConnections.config(step, "a", null, null, null, null, 0, 100, false);
            assertEquals("from b", ask(step, cfg));
            assertEquals(1, calls(bad));
            assertTrue(logs.contains("Model connection 'a' failed (AI.SERVER_ERROR): using its fallback 'b'"), logs.toString());
            assertEquals("b", lastConnection(w), "the AI call records the connection that answered");

            // the rest of the step stays on the fallback
            assertEquals("from b", ask(step, cfg));
            assertEquals(1, calls(bad), "the step does not go back to the failing connection");
            assertEquals(1, logs.stream().filter(l -> l.contains("using its fallback")).count());

            // the next step starts on the connection again
            ActionContext next = ctx(w, Map.of(), logs);
            assertEquals("from b", ask(next, ModelConnections.config(next, "a", null, null, null, null, 0, 100, false)));
            assertEquals(2, calls(bad));
        }
    }

    @Test void aTimeoutMovesToTheFallback() throws Exception {
        try (Fake slow = new Fake(); Fake good = answering("b")) {
            slow.on("POST /v1/chat/completions", c -> { try { Thread.sleep(2500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } return ok(String.format(ANSWER, "a")); });
            Path w = workspace(conn("a", slow, "fallback", "b"), conn("b", good));
            List<String> logs = new ArrayList<>();
            ActionContext step = ctx(w, Map.of(), logs);
            LlmClient.Config cfg = ModelConnections.config(step, "a", null, null, null, null, 0, 100, false)
                    .with(LlmClient.Options.of(null, null, null, null, null, null, null, null, 1));
            assertEquals("from b", ask(step, cfg));
            assertTrue(logs.contains("Model connection 'a' failed (AI.TIMEOUT): using its fallback 'b'"), logs.toString());
        }
    }

    @Test void neverRoundInALoopAndAtMostThreeFallbacks() throws Exception {
        try (Fake a = failing(); Fake b = failing(); Fake c = failing(); Fake d = failing(); Fake e = answering("e")) {
            // a file written by hand can name a loop; the runner stops when the chain comes back
            Path loop = workspace(conn("a", a, "fallback", "b"), conn("b", b, "fallback", "a"));
            List<String> logs = new ArrayList<>();
            ActionContext step = ctx(loop, Map.of(), logs);
            ActionException failed = assertThrows(ActionException.class, () -> ask(step, ModelConnections.config(step, "a", null, null, null, null, 0, 100, false)));
            assertEquals("AI.SERVER_ERROR", failed.code());
            assertEquals(1, calls(a));
            assertEquals(1, calls(b));
            assertTrue(logs.stream().anyMatch(l -> l.contains("come back to 'a'")), logs.toString());

            // a > b > c > d > e: three fallbacks are tried, the fourth is not
            Path chain = workspace(conn("a", a, "fallback", "b"), conn("b", b, "fallback", "c"), conn("c", c, "fallback", "d"), conn("d", d, "fallback", "e"), conn("e", e));
            ActionContext step2 = ctx(chain, Map.of(), logs);
            assertEquals("AI.SERVER_ERROR", assertThrows(ActionException.class, () -> ask(step2, ModelConnections.config(step2, "a", null, null, null, null, 0, 100, false))).code());
            assertEquals(1, calls(d));
            assertEquals(0, calls(e), "a fourth fallback is not tried");

            // the request itself is wrong (400): no fallback
            Fake rejecting = new Fake();
            try (rejecting) {
                rejecting.on("POST /v1/chat/completions", x -> new Object[]{400, "{\"error\":{\"message\":\"bad request\"}}"});
                Path w = workspace(conn("a", rejecting, "fallback", "e"), conn("e", e));
                ActionContext step3 = ctx(w, Map.of(), logs);
                assertThrows(ActionException.class, () -> ask(step3, ModelConnections.config(step3, "a", null, null, null, null, 0, 100, false)));
                assertEquals(0, calls(e));
            }
        }
    }

    @Test void afterTheRetirementDateTheFallbackAnswersAndWithoutOneTheConnectionKeepsWorking() throws Exception {
        try (Fake old = answering("a"); Fake good = answering("b")) {
            Path w = workspace(conn("a", old, "fallback", "b", "retires_on", "2000-01-31"), conn("b", good, "retires_on", "2999-12-31"),
                    conn("c", old, "retires_on", "2000-01-31"));
            List<String> logs = new ArrayList<>();
            ActionContext step = ctx(w, Map.of(), logs);
            assertEquals("from b", ask(step, ModelConnections.config(step, "a", null, null, null, null, 0, 100, false)));
            assertEquals(0, calls(old), "a retired connection with a fallback is not called");
            assertTrue(logs.contains("Model connection 'a' retired on 2000-01-31: using its fallback 'b'"), logs.toString());
            // Q13: retired with no fallback: it keeps working
            assertEquals("from a", ask(step, ModelConnections.config(step, "c", null, null, null, null, 0, 100, false)));
        }
    }

    @Test void outsideTheAllowedDataRegionsTheCallGoesToAFallbackInsideThemOrStops() throws Exception {
        try (Fake india = answering("a"); Fake eu = answering("b"); Fake us = answering("e")) {
            Path w = workspace(conn("a", india, "data_region", "India", "fallback", "b"), conn("b", eu, "data_region", "European Union"),
                    conn("c", india, "data_region", "India"), conn("d", india, "data_region", "India", "fallback", "e"), conn("e", us, "data_region", "United States"),
                    conn("none", india));
            Map<String, Object> policy = Map.of("name", "EU only", "data_regions", List.of("European Union"));
            List<String> logs = new ArrayList<>();
            ActionContext step = ctx(w, policy, logs);
            LlmClient.Config a = ModelConnections.config(step, "a", null, null, null, null, 0, 100, false);
            assertEquals("from b", ask(step, a));
            assertEquals(0, calls(india), "nothing is sent to the region the folder does not allow");
            assertTrue(logs.stream().anyMatch(l -> l.startsWith("Model connection 'a' keeps data in India") && l.endsWith("using its fallback 'b'")), logs.toString());
            assertEquals("b", lastConnection(w));

            // embeddings do not move to another model: they stop with the reason
            assertEquals("AI.REGION_NOT_ALLOWED", assertThrows(ActionException.class, () -> LlmClient.embed(step, a, List.of("text"))).code());

            // without a fallback, with a fallback outside the regions, with no data region, or with settings typed on the action: the step stops
            for (String name : List.of("c", "d", "none")) {
                ActionException e = assertThrows(ActionException.class, () -> ModelConnections.config(step, name, null, null, null, null, 0, 100, false), name);
                assertEquals("AI.REGION_NOT_ALLOWED", e.code(), name);
                assertTrue(e.getMessage().contains("EU only") && e.getMessage().contains("European Union"), e.getMessage());
            }
            assertEquals("AI.REGION_NOT_ALLOWED", assertThrows(ActionException.class,
                    () -> ModelConnections.config(step, null, "openai_compatible", "m", null, india.url() + "/v1", 0, 100, false)).code());
            assertEquals(0, calls(india));
            assertEquals(0, calls(us));

            // region names are matched without regard to case; with no list every region is allowed
            ActionContext free = ctx(w, Map.of("data_regions", List.of("india")), logs);
            assertEquals("from a", ask(free, ModelConnections.config(free, "c", null, null, null, null, 0, 100, false)));
        }
    }

    @Test void aFallbackTheFolderDoesNotAllowIsSkipped() throws Exception {
        try (Fake bad = failing(); Fake b = answering("b"); Fake c = answering("c")) {
            Path w = workspace(conn("a", bad, "fallback", "b"), conn("b", b, "fallback", "c"), conn("c", c));
            List<String> logs = new ArrayList<>();
            ActionContext step = ctx(w, Map.of("name", "Finance AI", "models", List.of("a", "c")), logs);
            assertEquals("from c", ask(step, ModelConnections.config(step, "a", null, null, null, null, 0, 100, false)));
            assertEquals(0, calls(b));
            assertTrue(logs.stream().anyMatch(l -> l.startsWith("The fallback 'b' is not among the model connections the AI guardrails 'Finance AI' allow")), logs.toString());
            // a fallback the run's roles may not use is not in the run's list: skipped
            Path w2 = workspace(conn("a", bad, "fallback", "hr-only"));
            ActionContext step2 = ctx(w2, Map.of(), logs);
            assertEquals("AI.SERVER_ERROR", assertThrows(ActionException.class, () -> ask(step2, ModelConnections.config(step2, "a", null, null, null, null, 0, 100, false))).code());
            assertTrue(logs.stream().anyMatch(l -> l.contains("'hr-only'") && l.contains("not available to this run")), logs.toString());
        }
    }
}
