package com.oneofficeautomation.packages;

import com.oneofficeautomation.runner.CredentialVault;
import com.oneofficeautomation.sdk.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.*;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 4.9d: an AI agent step uses outside tools by their names in Manage > Outside tools. One CommandCenter hands an
 * entry over only to agents of its folder; an MCP server offers only the tools its entry lists; an A2A agent is one
 * tool; tool rules and approvals name them mcp:NAME and a2a:NAME.
 */
class AiAgentOutsideTest {
    @TempDir Path w;

    @AfterEach void clear() { System.clearProperty("ooa.runMode"); A2aClient.pollMillis = 1000; }

    /** A model that calls the given tools (by the names it was offered) one per turn with the given arguments, then answers; it keeps what it was offered. */
    static ConnectorsTest.Fake model(List<String> offered, List<Map.Entry<String, Map<String, Object>>> calls) throws Exception {
        ConnectorsTest.Fake llm = new ConnectorsTest.Fake();
        int[] turn = {0};
        llm.on("POST /v1/chat/completions", c -> {
            if (turn[0] == 0 && JsonLite.parse(c.text()) instanceof Map<?, ?> req && req.get("tools") instanceof List<?> ts)
                for (Object t : ts) offered.add(String.valueOf(((Map<?, ?>) ((Map<?, ?>) t).get("function")).get("name")));
            int i = turn[0]++;
            if (i < calls.size()) return ConnectorsTest.ok("{\"choices\":[{\"message\":{\"content\":null,\"tool_calls\":[{\"id\":\"c" + i + "\",\"type\":\"function\",\"function\":{\"name\":\""
                    + calls.get(i).getKey() + "\",\"arguments\":" + JsonLite.write(JsonLite.write(calls.get(i).getValue())) + "}}]}}]}");
            return ConnectorsTest.ok("{\"choices\":[{\"message\":{\"content\":\"Done.\"}}]}");
        });
        return llm;
    }

    /** One CommandCenter's answer to "outside_tool": crm (MCP, Finance), quotes (A2A, every folder); hr-tools is for another folder. */
    static Function<Map<String, Object>, Map<String, Object>> registry(String mcpUrl, String a2aUrl, List<Object> quotesApproval, List<Map<String, Object>> asked) {
        return req -> {
            asked.add(req);
            if (!"outside_tool".equals(req.get("call"))) return Map.of("task_id", "t1");
            String name = String.valueOf(((Map<?, ?>) req.get("args")).get("name"));
            return switch (name) {
                case "crm" -> Map.of("name", "crm", "kind", "mcp", "url", mcpUrl, "token", Map.of("$credential", "Finance/crm/token"),
                        "tools", List.of("lookup_customer"), "approval_tools", List.of(), "description", "The customer system.");
                case "quotes" -> Map.of("name", "quotes", "kind", "a2a", "url", a2aUrl, "tools", List.of(), "approval_tools", quotesApproval, "description", "");
                default -> throw new OoaException("OUTSIDE.NOT_FOR_FOLDER", "The outside tool " + name + " is only for agents in HR", "Run the agent from that folder.");
            };
        };
    }

    final List<Map<String, Object>> events = new ArrayList<>();

    ActionContext ctx(Map<String, Object> guardrails, Function<Map<String, Object>, Map<String, Object>> cc) {
        Map<String, Object> s = new HashMap<>();
        s.put("repository", (com.oneofficeautomation.runner.AutomationRepository) (id, v) -> { throw new OoaException("REPO.NOT_FOUND", id); });
        s.put("bot_invoker", (com.oneofficeautomation.runner.BotInvoker) (id, in) -> null);
        s.put("ai_guardrails", (Supplier<Object>) () -> guardrails);
        s.put("command_center", cc);
        s.put("vault", new CredentialVault.InMemory().put("Finance", "crm", "token", "crm-token"));
        s.put(ActionContext.RUN_EVENTS_SERVICE, (ActionContext.RunEvents) (type, step, data) -> events.add(new LinkedHashMap<>(data)));
        return PackagesTestSupport.ctx(w, s);
    }

    static Map<String, Object> agent(ActionContext ctx, String llm, List<Object> sensitive, List<Object> outside) {
        return new AiAgentPackage().run(ctx, "Quote customer C-7 for 20 chairs", "Be accurate.", null, sensitive, "openai", null, "m", new SecureString("sk", "k"), llm + "/v1",
                6, 60000, false, null, null, null, null, null, false, 0, 0, null, 600, "off", "medium", null, null, 60, null, null, null, null, null, null, null, outside);
    }

    @Test @SuppressWarnings("unchecked")
    void anAgentUsesAnOutsideMcpServerAndAnA2aAgentByName() throws Exception {
        A2aClient.pollMillis = 20;
        List<String> seen = new ArrayList<>(), offered = new ArrayList<>();
        List<Map<String, Object>> asked = new ArrayList<>();
        try (ConnectorsTest.Fake mcp = AiAgentGuardTest.mcp(seen, "Customer C-7 is ACME Ltd", "Find a customer by number.");
             A2aClientTest.Agent quotes = new A2aClientTest.Agent(false);
             ConnectorsTest.Fake llm = model(offered, List.of(Map.entry("mcp_crm_lookup_customer", Map.of("number", "C-7")), Map.entry("a2a_quotes", Map.of("message", "Quote 20 chairs"))))) {
            Map<String, Object> r = agent(ctx(Map.of(), registry(mcp.url() + "/mcp", quotes.base() + "/rpc", List.of(), asked)), llm.url(), null, List.of("crm", "a2a:quotes"));
            assertEquals("completed", r.get("status"), String.valueOf(r));
            assertEquals(List.of("mcp_crm_lookup_customer", "a2a_quotes"), offered, "only the tools the entry lists; the A2A agent as one tool");
            assertTrue(seen.contains("tools/call lookup_customer"));
            assertEquals("Bearer crm-token", mcp.last("POST", "/mcp").auth(), "the token from the vault reference");
            assertEquals("SendMessage", quotes.calls.get(0).get("method"));
            List<Map<String, Object>> tools = ((List<Object>) r.get("trace")).stream().map(o -> (Map<String, Object>) o).filter(m -> "tool".equals(m.get("type"))).toList();
            assertEquals(List.of("mcp:lookup_customer", "a2a:quotes"), tools.stream().map(m -> m.get("tool")).toList());
            assertEquals(List.of("crm", "quotes"), tools.stream().map(m -> m.get("outside_tool")).toList());
            assertEquals("completed", tools.get(1).get("status"));
            assertEquals(List.of("crm", "quotes"), asked.stream().map(q -> ((Map<?, ?>) q.get("args")).get("name")).toList(), "asked One CommandCenter by name");
        }
    }

    @Test void toolRulesAndApprovalsNameOutsideTools() throws Exception {
        A2aClient.pollMillis = 20;
        System.setProperty("ooa.runMode", "unattended");
        List<Map<String, Object>> asked = new ArrayList<>();
        // a tool rule a2a:quotes block stops the step before the agent is asked
        try (ConnectorsTest.Fake mcp = AiAgentGuardTest.mcp(new ArrayList<>(), "x", "Find a customer by number.");
             A2aClientTest.Agent quotes = new A2aClientTest.Agent(false);
             ConnectorsTest.Fake llm = model(new ArrayList<>(), List.of(Map.entry("a2a_quotes", Map.of("message", "Quote 20 chairs"))))) {
            ActionException e = assertThrows(ActionException.class, () -> agent(ctx(Map.of("tool_rules", List.of(AiAgentGuardTest.rule("a2a:quotes", "block"))),
                    registry(mcp.url() + "/mcp", quotes.base() + "/rpc", List.of(), asked)), llm.url(), null, List.of("quotes")));
            assertEquals("AI.TOOL_BLOCKED", e.code());
            assertTrue(quotes.calls.isEmpty());
        }
        // the entry says each message needs approval: unattended with no approvers, it is refused and the agent is not asked
        try (ConnectorsTest.Fake mcp = AiAgentGuardTest.mcp(new ArrayList<>(), "x", "Find a customer by number.");
             A2aClientTest.Agent quotes = new A2aClientTest.Agent(false);
             ConnectorsTest.Fake llm = model(new ArrayList<>(), List.of(Map.entry("a2a_quotes", Map.of("message", "Quote 20 chairs"))))) {
            Map<String, Object> r = agent(ctx(Map.of(), registry(mcp.url() + "/mcp", quotes.base() + "/rpc", List.of("*"), asked)), llm.url(), null, List.of("quotes"));
            assertTrue(quotes.calls.isEmpty(), "not approved: not sent");
            assertTrue(((List<?>) r.get("trace")).stream().anyMatch(o -> o instanceof Map<?, ?> m && "approval".equals(m.get("type")) && "a2a:quotes".equals(m.get("tool")) && "denied".equals(m.get("status"))),
                    String.valueOf(r.get("trace")));
        }
        // sensitive_tools mcp:crm (the server's name) needs approval for each of its tools
        List<String> seen = new ArrayList<>();
        try (ConnectorsTest.Fake mcp = AiAgentGuardTest.mcp(seen, "x", "Find a customer by number.");
             ConnectorsTest.Fake llm = model(new ArrayList<>(), List.of(Map.entry("mcp_crm_lookup_customer", Map.of("number", "C-7"))))) {
            agent(ctx(Map.of(), registry(mcp.url() + "/mcp", "https://agents.example.com/a2a", List.of(), asked)), llm.url(), List.of("mcp:crm"), List.of("crm"));
            assertFalse(seen.contains("tools/call lookup_customer"));
        }
    }

    @Test void anEntryOfAnotherFolderOrOutsideOneCommandCenterStopsTheStep() throws Exception {
        try (ConnectorsTest.Fake llm = model(new ArrayList<>(), List.of())) {
            OoaException e = assertThrows(OoaException.class, () -> agent(ctx(Map.of(), registry("https://x.example.com/mcp", "https://x.example.com/a2a", List.of(), new ArrayList<>())),
                    llm.url(), null, List.of("hr-tools")));
            assertEquals("OUTSIDE.NOT_FOR_FOLDER", e.code());
            Map<String, Object> s = new HashMap<>();
            s.put("repository", (com.oneofficeautomation.runner.AutomationRepository) (id, v) -> { throw new OoaException("REPO.NOT_FOUND", id); });
            s.put("bot_invoker", (com.oneofficeautomation.runner.BotInvoker) (id, in) -> null);
            ActionContext studio = PackagesTestSupport.ctx(w, s);
            assertEquals("OUTSIDE.NOT_AVAILABLE", assertThrows(OoaException.class, () -> agent(studio, llm.url(), null, List.of("crm"))).code());
        }
    }
}
