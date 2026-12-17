package com.oneofficeautomation.packages;

import com.oneofficeautomation.sdk.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 4.8c (Q12): once an AI agent step moves to the fallback connection, it stays on it for the rest of the step. */
class AiAgentFallbackTest {
    @TempDir Path w;

    @Test void anAiAgentStepStaysOnTheFallback() throws Exception {
        List<String> seen = new ArrayList<>();
        try (ConnectorsTest.Fake bad = new ConnectorsTest.Fake();
             ConnectorsTest.Fake good = AiAgentGuardTest.model("lookup_customer", "lookup_customer");
             ConnectorsTest.Fake s = AiAgentGuardTest.mcp(seen, "Customer C-7 is active.", "Look up a customer.")) {
            bad.on("POST /v1/chat/completions", c -> new Object[]{502, "{\"error\":{\"message\":\"bad gateway\"}}"});
            List<Object> conns = List.of(
                    Map.of("name", "a", "provider", "openai_compatible", "model", "m-a", "base_url", bad.url() + "/v1", "fallback", "b"),
                    Map.of("name", "b", "provider", "openai_compatible", "model", "m-b", "base_url", good.url() + "/v1"));
            Map<String, Object> services = new HashMap<>();
            services.put("model_connections", (Supplier<Object>) () -> Map.of("connections", conns));
            services.put("repository", (com.oneofficeautomation.runner.AutomationRepository) (id, v) -> { throw new OoaException("REPO.NOT_FOUND", id); });
            services.put("bot_invoker", (com.oneofficeautomation.runner.BotInvoker) (id, in) -> null);
            List<String> logs = new ArrayList<>();
            ActionContext ctx = new ActionContext("run_agent_fallback", "s1", "default", w, new HashMap<>(), services, new AtomicBoolean(), List::of, (l, m) -> logs.add(m));

            Map<String, Object> r = new AiAgentPackage().run(ctx, "Check customer C-7 twice", "Be accurate.", null, null, "openai", "a", null, null, null,
                    6, 60000, false, null, null, null, null, null, false, 0, 0, null, 600, "off", "medium", null, null, 60, null, s.url() + "/mcp", null, null);
            assertEquals("completed", r.get("status"), String.valueOf(r));
            assertEquals(1, bad.calls.size(), "the failing connection is tried once, not on every turn");
            assertEquals(3, good.calls.size(), "two tool turns and the answer, all on the fallback");
            assertEquals(1, logs.stream().filter(l -> l.equals("Model connection 'a' failed (AI.SERVER_ERROR): using its fallback 'b'")).count(), logs.toString());
            assertEquals(2, seen.stream().filter(x -> x.equals("tools/call lookup_customer")).count(), seen.toString());
        }
    }
}
