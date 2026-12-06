package com.oneofficeautomation.packages;

import com.oneofficeautomation.sdk.ActionContext;
import com.oneofficeautomation.sdk.ActionException;

import java.util.*;

/**
 * Phase 4.7 (Q10, Q11): what the folder's AI guardrails policy adds to one AI agent step. The prompt-injection check
 * looks at the goal and instructions once, at the descriptions of outside tools when the tool list is built, and at
 * every tool result before it goes back to the model. The tool rules are checked before every tool call: the first
 * rule that matches the tool decides (allow, log, ask a person first, or block); no match allows it.
 * What happened is a guardrail event in the run, with no text from the content.
 */
final class AiAgentGuard {
    /**
     * A tool as the rules see it. kind: agent, mcp, a2a, knowledge or form; name: the agent id, the MCP tool's name or
     * the outside tool's name; server: the outside MCP server's registry name, when it comes from the registry.
     */
    record ToolRef(String kind, String name, String server) {
        static ToolRef agent(String botId) { return new ToolRef("agent", botId, null); }
        static ToolRef mcp(String tool, String server) { return new ToolRef("mcp", tool, server); }
        static ToolRef a2a(String name) { return new ToolRef("a2a", name, null); }
        static final ToolRef KNOWLEDGE = new ToolRef("knowledge", "knowledge", null), FORM = new ToolRef("form", "form", null);

        /** How the tool is named in rules, approvals and events: an agent id, mcp:NAME, a2a:NAME, knowledge or form. */
        String label() {
            return switch (kind) { case "mcp" -> "mcp:" + name; case "a2a" -> "a2a:" + name; default -> name; };
        }
    }

    /** What the first matching rule says (allow, log, ask, block), its number from 1 (0: no rule matched) and the tool it names. */
    record Decision(String action, int rule, String tool) {
        static final Decision ALLOW = new Decision("allow", 0, null);
    }

    private final String injection, approvers, policy;
    private final List<Map<String, Object>> rules = new ArrayList<>();

    @SuppressWarnings("unchecked")
    private AiAgentGuard(Map<String, Object> g) {
        injection = "log".equals(g.get("injection")) || "block".equals(g.get("injection")) ? (String) g.get("injection") : "off";
        approvers = g.get("approvers") instanceof String a ? a.strip() : "";
        policy = g.get("name") == null ? "" : String.valueOf(g.get("name"));
        if (g.get("tool_rules") instanceof List<?> l) for (Object o : l) if (o instanceof Map<?, ?> m) rules.add((Map<String, Object>) m);
    }

    /** The guard of the run's AI guardrails policy; one that does nothing when the folder has none. */
    static AiAgentGuard of(ActionContext ctx) { return new AiAgentGuard(ModelConnections.guardrails(ctx)); }

    /** The policy's approvers (user:NAME, role:NAME), asked when the step names none; empty when it names none either. */
    String approvers() { return approvers; }

    /** The first rule that matches the tool, or allow when none does. */
    Decision decide(ToolRef t) {
        for (int i = 0; i < rules.size(); i++) {
            Map<String, Object> r = rules.get(i);
            if (matches(r, t)) return new Decision(String.valueOf(r.get("action")), i + 1, String.valueOf(r.get("tool")));
        }
        return Decision.ALLOW;
    }

    /**
     * Whether a rule names the tool: *, an agent by id (or by path or folder, which One CommandCenter turned into the
     * ids in agents), mcp:NAME (the tool, or every tool of the outside server NAME), mcp:*, a2a:NAME, a2a:*, knowledge, form.
     */
    static boolean matches(Map<String, Object> rule, ToolRef t) {
        String tool = String.valueOf(rule.get("tool")).strip();
        if (tool.equals("*")) return true;
        return switch (t.kind()) {
            case "agent" -> tool.equals(t.name()) || (rule.get("agents") instanceof List<?> l && l.contains(t.name()));
            case "mcp" -> tool.equals("mcp:*") || tool.equals("mcp:" + t.name()) || (t.server() != null && tool.equals("mcp:" + t.server()));
            case "a2a" -> tool.equals("a2a:*") || tool.equals("a2a:" + t.name());
            default -> tool.equals(t.kind());
        };
    }

    /**
     * Before a tool call: block stops the step (AI.TOOL_BLOCKED); log and ask are a guardrail event and a trace line.
     * Returns true when a person must approve the call first (ask).
     */
    boolean beforeCall(ActionContext ctx, ToolRef t, List<Object> trace) {
        Decision d = decide(t);
        if (d.rule() == 0 || d.action().equals("allow")) return false;
        String rule = d.rule() + ": " + d.tool();
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("kind", "tool_rule");
        e.put("action", d.action());
        e.put("tool", t.label());
        e.put("rule", rule);
        if (!policy.isEmpty()) e.put("policy", policy);
        ctx.event("guardrail", e);
        trace.add(Out.of("type", "guardrail", "message", "tool rule " + rule + " says " + d.action() + " for " + t.label()));
        if (d.action().equals("block"))
            throw new ActionException("AI.TOOL_BLOCKED", "The AI agent was stopped: tool rule " + d.rule() + " of the AI guardrails policy" + (policy.isEmpty() ? "" : " '" + policy + "'")
                    + " blocks " + t.label(), "Take the tool out of the AI agent step, or ask an administrator to change the policy's tool rules (Manage > Policies).");
        if (d.action().equals("log")) ctx.info("Tool rule " + rule + ": " + t.label() + " is used (logged)");
        return d.action().equals("ask");
    }

    /** The goal and the instructions (with the role and the action plan), once, when the step starts. */
    void checkStart(ActionContext ctx, String goal, String instructions, List<Object> trace) {
        check(ctx, goal, "goal", null, trace);
        check(ctx, instructions, "instructions", null, trace);
    }

    /** An outside tool's description (and its input description), when the tool list is built. */
    void checkDescription(ActionContext ctx, ToolRef t, String description, List<Object> trace) { check(ctx, description, "tool_description", t.label(), trace); }

    /** A tool's result, before it goes back to the model. */
    void checkResult(ActionContext ctx, ToolRef t, String content, List<Object> trace) {
        if (!injection.equals("off")) check(ctx, plainText(content), "tool_result", t.label(), trace);
    }

    /**
     * The text of a tool result as written (its JSON strings, one per line), so markup and line starts are seen as
     * they are; a result cut short is unescaped as far as it goes.
     */
    static String plainText(String content) {
        if (content == null) return "";
        try {
            StringBuilder b = new StringBuilder();
            strings(com.oneofficeautomation.sdk.JsonLite.parse(content), b);
            return b.toString();
        } catch (RuntimeException notJson) {
            return content.replace("\\n", "\n").replace("\\r", "\r").replace("\\t", "\t").replace("\\\"", "\"").replace("\\\\", "\\");
        }
    }

    /**
     * 4.7f: text shown to the people who approve a tool call (the Task inbox, the dialog at the runner), with personal
     * data masked when the AI guardrails policy masks it, the kinds it masks, as a model would get it.
     */
    static String forPeople(ActionContext ctx, String text) {
        if (text == null || !Boolean.TRUE.equals(ModelConnections.guardrails(ctx).get("mask"))) return text;
        return LlmClient.mask(text, new HashMap<>(), new HashMap<>(), ModelConnections.maskKinds(ctx));
    }

    private static void strings(Object v, StringBuilder b) {
        if (v instanceof String s) b.append(s).append('\n');
        else if (v instanceof Map<?, ?> m) for (Object o : m.values()) strings(o, b);
        else if (v instanceof List<?> l) for (Object o : l) strings(o, b);
    }

    private void check(ActionContext ctx, String text, String where, String tool, List<Object> trace) {
        if (injection.equals("off") || text == null || text.isBlank()) return;
        PromptInjection.Rating r;
        try { r = PromptInjection.check(ctx, injection, text, where, tool); }
        catch (ActionException stop) {
            trace.add(Out.of("type", "guardrail", "message", "prompt injection in the " + where.replace('_', ' ') + (tool == null ? "" : " of " + tool) + ": the step stops"));
            throw stop;
        }
        if (r != null && r.any())
            trace.add(Out.of("type", "guardrail", "message", "prompt injection in the " + where.replace('_', ' ') + (tool == null ? "" : " of " + tool), "categories", r.found()));
    }
}
