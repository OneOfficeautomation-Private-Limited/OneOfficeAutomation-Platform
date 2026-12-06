package com.oneofficeautomation.packages;

import com.oneofficeautomation.runner.Values;
import com.oneofficeautomation.sdk.*;

import java.time.Duration;
import java.util.*;

/**
 * Phase 4.9d: the outside tools of an AI agent step (outside_tools): MCP servers and A2A agents named from One
 * CommandCenter's registry (Manage > Outside tools), which hands an entry over only to agents of its folder or below.
 * An MCP server's tools become tools of the agent (only those the entry offers); an A2A agent becomes one tool that
 * sends it a message. Tool rules and sensitive_tools name them mcp:NAME (the tool, or every tool of the server NAME)
 * and a2a:NAME. Kept apart from AiAgentPackage so the step's own tools are not mixed with these.
 */
final class AiAgentOutside {
    /** How long the agent waits for an A2A agent's task before telling the model it is still working. */
    static final int A2A_WAIT_SECONDS = Integer.getInteger("ooa.a2a.agentWaitSeconds", 300);
    static final String DENIED = "A person did not approve this action. Do not retry; explain the outcome.";

    /** One tool the model may call: a tool of an outside MCP server, or an outside A2A agent as a whole. */
    record Call(OutsideTool entry, McpClient mcp, A2aClient a2a, String tool, boolean approval) {
        AiAgentGuard.ToolRef ref() { return a2a != null ? AiAgentGuard.ToolRef.a2a(entry.name()) : AiAgentGuard.ToolRef.mcp(tool, entry.name()); }
    }

    private final Map<String, Call> calls = new LinkedHashMap<>();
    private final List<Map<String, Object>> specs = new ArrayList<>();

    static final AiAgentOutside NONE = new AiAgentOutside();

    /**
     * Resolves the entries named and builds their tools. taken: the names the step's other tools already use. Each
     * description an outside system gives goes through the prompt-injection check before the model sees it.
     */
    static AiAgentOutside of(ActionContext ctx, List<Object> names, Set<String> sensitive, Set<String> taken, AiAgentGuard guard, List<Object> trace) {
        if (names == null || names.isEmpty()) return NONE;
        AiAgentOutside out = new AiAgentOutside();
        Set<String> seen = new HashSet<>();
        for (Object o : names) {
            String name = Values.text(o).strip();
            if (name.startsWith("mcp:") || name.startsWith("a2a:")) name = name.substring(4);
            if (name.isEmpty() || !seen.add(name.toLowerCase(Locale.ROOT))) continue;
            OutsideTool e = OutsideTool.resolve(ctx, name);
            if ("a2a".equals(e.kind())) out.addAgent(ctx, e, sensitive, taken, guard, trace);
            else out.addServer(ctx, e, sensitive, taken, guard, trace);
        }
        return out;
    }

    private void addServer(ActionContext ctx, OutsideTool e, Set<String> sensitive, Set<String> taken, AiAgentGuard guard, List<Object> trace) {
        McpClient mcp = new McpClient(e.url(), e.bearer(), Duration.ofSeconds(120));
        mcp.initialize();
        int offered = 0;
        for (Map<String, Object> mt : mcp.tools()) {
            String n = String.valueOf(mt.get("name"));
            if (!e.offers(n)) continue;
            offered++;
            String local = local("mcp_" + e.name() + "_" + n, taken);
            Call c = new Call(e, mcp, null, n, e.needsApproval(n) || sensitive.contains("mcp:" + n) || sensitive.contains("mcp:" + e.name()) || sensitive.contains("mcp:*"));
            String description = String.valueOf(mt.getOrDefault("description", ""));
            guard.checkDescription(ctx, c.ref(), description + "\n" + JsonLite.write(mt.getOrDefault("inputSchema", Map.of())), trace);
            calls.put(local, c);
            specs.add(Map.of("name", local, "description", "(" + e.name() + ") " + description + (c.approval() ? " (Needs human approval; may be denied.)" : ""),
                    "input_schema", mt.get("inputSchema") instanceof Map<?, ?> sch ? sch : Map.of("type", "object")));
        }
        if (!e.tools().isEmpty() && offered < e.tools().size()) ctx.warn("The MCP server " + e.name() + " does not offer every tool its entry in Manage > Outside tools names");
    }

    private void addAgent(ActionContext ctx, OutsideTool e, Set<String> sensitive, Set<String> taken, AiAgentGuard guard, List<Object> trace) {
        A2aClient a2a = new A2aClient(e.url(), e.bearer(), Duration.ofSeconds(60));
        String about = e.description();
        try {   // the card says what the agent does; without one the entry's own description is used
            Map<String, Object> card = a2a.card();
            StringBuilder b = new StringBuilder(card.get("description") == null ? "" : String.valueOf(card.get("description")));
            if (card.get("skills") instanceof List<?> l) for (Object s : l)
                if (s instanceof Map<?, ?> m) b.append("\nSkill ").append(m.get("name")).append(": ").append(m.get("description") == null ? "" : m.get("description"));
            if (about.isBlank()) about = b.toString().strip();
            else if (!b.isEmpty()) about = about + "\n" + b.toString().strip();
        } catch (ActionException x) {
            ctx.warn("The A2A agent " + e.name() + " has no agent card to read (" + x.code() + "); its description in Manage > Outside tools is used");
        }
        String local = local("a2a_" + e.name(), taken);
        Call c = new Call(e, null, a2a, null, !e.approvalTools().isEmpty() || sensitive.contains("a2a:" + e.name()) || sensitive.contains("a2a:*"));
        guard.checkDescription(ctx, c.ref(), about, trace);
        calls.put(local, c);
        specs.add(Map.of("name", local, "description", "Ask the outside agent " + e.name() + ". " + about + (c.approval() ? " (Needs human approval; may be denied.)" : ""),
                "input_schema", Map.of("type", "object", "properties", Map.of(
                        "message", Map.of("type", "string", "description", "What to ask or tell the agent."),
                        "context_id", Map.of("type", "string", "description", "The conversation's id from an earlier answer, to go on in the same conversation."),
                        "task_id", Map.of("type", "string", "description", "The task's id, when answering a task that needs more input.")),
                        "required", List.of("message"))));
    }

    /** A tool name the model can use (letters, digits, _ and -; at most 64), not already taken by another tool. */
    private String local(String wanted, Set<String> taken) {
        String n = wanted.replaceAll("[^A-Za-z0-9_-]", "_");
        if (n.length() > 64) n = n.substring(0, 64);
        if (taken.contains(n) || calls.containsKey(n))
            throw new ActionException("AGENT.BAD_OPTION", "Two tools are both named " + n, "Give one of the two tools another name; the agent tells them apart by name.");
        return n;
    }

    boolean isEmpty() { return calls.isEmpty(); }
    boolean has(String name) { return calls.containsKey(name); }
    AiAgentGuard.ToolRef ref(String name) { return calls.get(name).ref(); }
    List<Map<String, Object>> specs() { return specs; }

    /**
     * Calls the tool and returns what goes back to the model. asked: a tool rule already asked a person (and they said
     * yes); otherwise a tool that needs approval asks now. An outside system's error goes back to the model as text.
     */
    String call(ActionContext ctx, String name, Map<String, Object> args, boolean asked, AiAgentPackage.Extras extras, long deadline, List<Object> trace) {
        Call c = calls.get(name);
        String label = c.ref().label();
        if (!asked && c.approval()) {
            boolean ok = AiAgentPackage.approve(ctx, label, args, extras, trace);
            trace.add(Map.of("type", "approval", "tool", label, "status", ok ? "approved" : "denied"));
            if (!ok) return JsonLite.write(Map.of("status", "denied", "error", DENIED));
        }
        if (c.mcp() != null) {
            Map<String, Object> res;
            try { res = c.mcp().call(c.tool(), args); }
            catch (ActionException e) { res = Map.of("is_error", true, "text", e.getMessage()); }
            String status = Boolean.TRUE.equals(res.get("is_error")) ? "error" : "success";
            trace.add(Out.of("type", "tool", "tool", label, "outside_tool", c.entry().name(), "arguments", args, "status", status));
            return JsonLite.write(Out.of("status", status, "text", res.get("text"), "result", res.get("structured")));
        }
        Object message = args.get("message");
        if (message == null || Values.text(message).isBlank()) return JsonLite.write(Map.of("status", "rejected", "error", "Missing required argument 'message'."));
        long left = deadline == Long.MAX_VALUE ? A2A_WAIT_SECONDS : Math.max(0, (deadline - System.nanoTime()) / 1_000_000_000L);
        Map<String, Object> reply = new LinkedHashMap<>();
        try {
            Map<String, Object> r = c.a2a().ask(Values.text(message), text(args.get("context_id")), text(args.get("task_id")), (int) Math.min(A2A_WAIT_SECONDS, left));
            String status = String.valueOf(r.get("status"));
            reply.put("status", status);
            reply.put("text", r.get("text"));
            if (r.get("context_id") != null) reply.put("context_id", r.get("context_id"));
            if (r.get("task_id") != null) reply.put("task_id", r.get("task_id"));
            if (r.get("data") instanceof List<?> d && !d.isEmpty()) reply.put("data", d);
            if (Set.of("working", "submitted").contains(status)) reply.put("note", "The agent is still working; its answer is not available yet.");
            if (A2aClient.INTERRUPTED.contains(status)) reply.put("note", "The agent needs more from you: answer with task_id and context_id.");
            trace.add(Out.of("type", "tool", "tool", label, "outside_tool", c.entry().name(), "arguments", args, "status", status, "task_id", r.get("task_id")));
        } catch (ActionException e) {
            reply.put("status", "error");
            reply.put("text", e.getMessage());
            trace.add(Out.of("type", "tool", "tool", label, "outside_tool", c.entry().name(), "arguments", args, "status", "error", "error", e.code()));
        }
        return JsonLite.write(reply);
    }

    private static String text(Object v) { return v == null ? null : Values.text(v); }
}
