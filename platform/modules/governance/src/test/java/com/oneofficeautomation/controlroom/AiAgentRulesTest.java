package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.modules.governance.CodeAnalysis;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 4.6: code-analysis rules for AI agent steps (limits, sensitive tools, tool descriptions). */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AiAgentRulesTest {
    Db db; ControlRoom cr; ControlRoom.User admin;
    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-airules");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
    }
    @AfterAll void stop() { db.close(); }

    CodeAnalysis ca() { return cr.modules.service(CodeAnalysis.class); }

    @SuppressWarnings("unchecked")
    static Map<String, Object> agent(String steps) {
        return (Map<String, Object>) JsonLite.parse("{\"kind\":\"TaskBot\",\"id\":\"a" + Math.abs(steps.hashCode()) + "\",\"name\":\"a\",\"description\":\"d\",\"steps\":[" + steps + "]}");
    }

    List<Map<String, Object>> found(String rule, Map<String, Object> flow) {
        return ca().check(flow, ca().policy()).stream().filter(v -> rule.equals(v.get("rule"))).toList();
    }

    @SuppressWarnings("unchecked")
    @Test void limitsAreCheckedOnEveryAiAgentStep() {
        Map<String, Object> rule = (Map<String, Object>) ((Map<String, Object>) ca().policy().get("rules")).get("ai_agent_limits");
        assertEquals(true, rule.get("enabled"));
        assertEquals("warning", rule.get("severity"));
        assertEquals(Map.of("max_steps", 25, "max_tokens", 200_000), rule.get("params"));
        // two AI agent steps: one with safe limits, one with none; then turns, tokens and a limit from a variable
        List<Map<String, Object>> f = found("ai_agent_limits", agent("""
            {"id":"safe","action":"ooa.ai_agent/run","args":{"goal":"g","max_steps":20,"max_tokens_total":100000,"max_duration_seconds":300}},
            {"id":"open","action":"ooa.ai_agent/run","args":{"goal":"g"}}"""));
        assertEquals(1, f.size(), String.valueOf(f));
        assertEquals("open", f.get(0).get("step"));
        assertTrue(String.valueOf(f.get(0).get("message")).contains("no time limit"), String.valueOf(f));

        f = found("ai_agent_limits", agent("""
            {"id":"big","action":"ooa.ai_agent/run","args":{"max_steps":40,"max_tokens_total":500000,"max_duration_seconds":600}},
            {"id":"var","action":"ooa.ai_agent/run","args":{"max_steps":"$turns$","max_tokens_total":"1000","max_duration_seconds":"${secs}"}}"""));
        assertEquals(2, f.size(), String.valueOf(f));
        String big = String.valueOf(f.get(0).get("message")), var = String.valueOf(f.get(1).get("message"));
        assertTrue(big.contains("40 model turns") && big.contains("500,000 tokens") && !big.contains("time limit"), big);
        assertTrue(var.contains("time limit from a variable") && var.contains("model turns from a variable") && !var.contains("token"), var);

        // the thresholds are the rule's settings
        Map<String, Object> pol = CodeAnalysis.effective(Map.of("rules", Map.of("ai_agent_limits", Map.of("params", Map.of("max_steps", 50, "max_tokens", 600_000)))));
        assertTrue(ca().check(agent("""
            {"id":"big","action":"ooa.ai_agent/run","args":{"max_steps":40,"max_tokens_total":500000,"max_duration_seconds":600}}"""), pol)
            .stream().noneMatch(v -> "ai_agent_limits".equals(v.get("rule"))));
    }

    List<Map<String, Object>> sensitive(Map<String, Object> rule, Map<String, Object> flow) {
        Map<String, Object> pol = CodeAnalysis.effective(Map.of("rules", Map.of("ai_agent_sensitive_tools", rule)));
        return ca().check(flow, pol).stream().filter(v -> "ai_agent_sensitive_tools".equals(v.get("rule"))).toList();
    }

    @Test void sensitiveToolsNeedApprovalAndApprovers() {
        cr.checkin(admin, "Finance/Payments/Refund.flow.json", RepositoryLifecycleTest.flow("refund"), "v1", true, null);
        cr.checkin(admin, "Finance/Lookup.flow.json", RepositoryLifecycleTest.flow("lookup"), "v1", true, null);
        // nothing is listed: no finding about unmarked tools; approvers are still asked for when a tool needs approval
        String steps = """
            {"id":"one","action":"ooa.ai_agent/run","args":{"tools":["refund","lookup"],"sensitive_tools":[],"approvers":"role:supervisor"}},
            {"id":"two","action":"ooa.ai_agent/run","args":{"tools":["lookup"],"sensitive_tools":["lookup"],"mcp_server_url":"https://mcp.example.com/mcp","mcp_tools":["read","write"],
              "outside_tools":["mcp:crm","billing"]}}""";
        List<Map<String, Object>> f = sensitive(Map.of(), agent(steps));
        assertEquals(1, f.size(), String.valueOf(f));
        assertEquals("two", f.get(0).get("step"));
        assertTrue(String.valueOf(f.get(0).get("message")).contains("no approvers"));

        // a folder, an MCP tool and an outside tool listed: the step leaves them unmarked
        f = sensitive(Map.of("params", Map.of("tools", List.of("Finance/Payments", "mcp:write", "a2a:billing", "mcp:crm"))), agent(steps));
        List<String> msgs = f.stream().map(v -> v.get("step") + ": " + v.get("message")).toList();
        assertEquals(3, f.size(), String.valueOf(msgs));
        assertTrue(msgs.get(0).startsWith("one:") && msgs.get(0).contains("Finance/Payments/Refund") && !msgs.get(0).contains("Lookup"), msgs.get(0));
        assertTrue(msgs.get(1).startsWith("two:") && msgs.get(1).contains("mcp:write") && msgs.get(1).contains("mcp:crm") && msgs.get(1).contains("billing (outside tool)")
                && !msgs.get(1).contains("mcp:read"), msgs.get(1));

        // marked (by id, mcp:*, a2a:NAME and NAME): only the missing approvers are left
        f = sensitive(Map.of("params", Map.of("tools", List.of("Finance/Payments/Refund.flow.json", "mcp:*", "a2a:*"))), agent("""
            {"id":"ok","action":"ooa.ai_agent/run","args":{"tools":["refund"],"sensitive_tools":["refund","mcp:*","a2a:billing","mcp:crm"],
              "mcp_server_url":"https://mcp.example.com/mcp","mcp_tools":["read"],"outside_tools":["billing","mcp:crm"]}}"""));
        assertEquals(1, f.size(), String.valueOf(f));
        assertTrue(String.valueOf(f.get(0).get("message")).contains("no approvers"));

        // an MCP server with every tool offered; switched off by the rule's yes/no settings (saved as text before 4.6d too)
        String open = """
            {"id":"open","action":"ooa.ai_agent/run","args":{"mcp_server_url":"https://mcp.example.com/mcp","sensitive_tools":["mcp:x"]}}""";
        f = sensitive(Map.of(), agent(open));
        assertEquals(2, f.size(), String.valueOf(f));
        assertTrue(String.valueOf(f.get(0).get("message")).contains("every tool the MCP server offers"));
        assertTrue(sensitive(Map.of("params", Map.of("open_mcp_servers", false, "need_approvers", "false")), agent(open)).isEmpty());
        // without the repository (Studio offline) an agent is matched by its id only
        assertTrue(CodeAnalysis.check(agent(steps), CodeAnalysis.effective(Map.of("rules", Map.of("ai_agent_sensitive_tools",
                Map.of("params", Map.of("tools", List.of("Finance/Payments"), "need_approvers", false))))), null)
                .stream().noneMatch(v -> "ai_agent_sensitive_tools".equals(v.get("rule"))));
    }

    @SuppressWarnings("unchecked")
    @Test void yesNoSettingsAreBooleans() {
        // 4.6d: a policy saved by the rules editor before kept "false" as text; it reads, and is saved again, as false
        Map<String, Object> old = Map.of("rules", Map.of("ai_agent_sensitive_tools", Map.of("params", Map.of("open_mcp_servers", "false", "tools", List.of("x")))));
        Map<String, Object> params = (Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) CodeAnalysis.effective(old).get("rules")).get("ai_agent_sensitive_tools")).get("params");
        assertEquals(Boolean.FALSE, params.get("open_mcp_servers"));
        assertEquals(Boolean.TRUE, params.get("need_approvers"));
        Map<String, Object> clean = CodeAnalysis.clean(Map.of("rules", Map.of("ai_agent_sensitive_tools", Map.of("params", Map.of("need_approvers", "true", "open_mcp_servers", false)))));
        assertEquals(Map.of("need_approvers", true, "open_mcp_servers", false),
                ((Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) clean.get("rules")).get("ai_agent_sensitive_tools")).get("params")));
    }

    @SuppressWarnings("unchecked")
    @Test void toolAgentsWithoutADescriptionAreFoundAtCheckIn() {
        Map<String, Object> bare = RepositoryLifecycleTest.flow("bare_tool");
        bare.put("description", "");
        cr.checkin(admin, "Desk/Bare tool.flow.json", bare, "v1", true, null);
        cr.checkin(admin, "Desk/Good tool.flow.json", RepositoryLifecycleTest.flow("good_tool"), "v1", true, null);
        Map<String, Object> rule = (Map<String, Object>) ((Map<String, Object>) ca().policy().get("rules")).get("ai_agent_tool_description");
        assertEquals(List.of(true, "error"), List.of(rule.get("enabled"), rule.get("severity")));
        Map<String, Object> ai = agent("""
            {"id":"s1","action":"ooa.ai_agent/run","args":{"tools":["good_tool","bare_tool","not_checked_in_yet"],"max_duration_seconds":60}},
            {"id":"s2","action":"ooa.ai_agent/run","args":{"tools":["bare_tool"],"max_duration_seconds":60}}""");
        List<Map<String, Object>> f = found("ai_agent_tool_description", ai);
        assertEquals(List.of("s1", "s2"), f.stream().map(v -> v.get("step")).toList(), String.valueOf(f));
        assertTrue(String.valueOf(f.get(0).get("message")).contains("Desk/Bare tool has no description"), String.valueOf(f));
        // the latest version counts: once it has a description, the finding goes
        cr.checkout(admin, "Desk/Bare tool.flow.json", null);
        cr.checkin(admin, "Desk/Bare tool.flow.json", RepositoryLifecycleTest.flow("bare_tool"), "v2", false, null);
        assertTrue(found("ai_agent_tool_description", ai).isEmpty());
        bare.put("description", " ");
        cr.checkout(admin, "Desk/Bare tool.flow.json", null);
        cr.checkin(admin, "Desk/Bare tool.flow.json", bare, "v3", false, null);

        // Studio's offline check cannot look: one note, not an error, and it is not counted as a warning
        Map<String, Object> offline = CodeAnalysis.analyzeWithDefaults(ai);
        List<Map<String, Object>> notes = ((List<Map<String, Object>>) offline.get("violations")).stream().filter(v -> "ai_agent_tool_description".equals(v.get("rule"))).toList();
        assertEquals(1, notes.size());
        assertEquals("info", notes.get(0).get("severity"));
        assertTrue(String.valueOf(notes.get(0).get("message")).startsWith("Not checked here"));
        assertEquals(((List<?>) offline.get("violations")).size() - 1, ((Number) offline.get("warnings")).intValue() + ((Number) offline.get("errors")).intValue());

        // a folder policy that refuses errors refuses the check-in of the AI agent
        cr.modules.service(com.oneofficeautomation.modules.governance.Policies.class).save(admin, null, Map.of("name", "Desk rules", "kind", "code", "folders", List.of("Desk"),
                "rules", Map.of("enforce_at_checkin", true)), null);
        Map<String, Object> caller = agent("""
            {"id":"s1","action":"ooa.ai_agent/run","args":{"tools":["bare_tool"],"max_duration_seconds":60}}""");
        caller.put("id", "desk_ai");
        assertEquals("CR.POLICY_VIOLATION", PoliciesTest.code(() -> cr.checkin(admin, "Desk/AI.flow.json", caller, "v1", true, null)));
    }
}
