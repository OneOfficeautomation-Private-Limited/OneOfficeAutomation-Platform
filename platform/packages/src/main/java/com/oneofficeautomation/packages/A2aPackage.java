package com.oneofficeautomation.packages;

import com.oneofficeautomation.runner.Values;
import com.oneofficeautomation.sdk.*;

import java.time.Duration;
import java.util.*;

/**
 * Agents of other systems through the Agent2Agent (A2A) protocol, version 1.0 (Phase 4.9e, Q16): read an agent's card,
 * send it a message and read the task it started. The agent is named from One CommandCenter's registry of outside tools
 * (Manage > Outside tools: the address and token are kept there, for agents of the entry's folder), or given by address
 * and token on the step. An AI agent step can also use a registered A2A agent as one of its tools (outside_tools).
 */
@OoaPackage(id = "ooa.a2a", name = "A2A agents", version = "1.0.0", description = "Read the card of an outside agent and send it messages over the Agent2Agent (A2A) protocol, version 1.0.")
public final class A2aPackage {

    /** The client for the step: the registry entry named (an A2A agent), or the address and token given. */
    static A2aClient client(ActionContext ctx, String outside, String url, Object token, int timeout) {
        Duration t = Duration.ofSeconds(Math.max(1, timeout));
        if (outside != null && !outside.isBlank()) {
            if (url != null && !url.isBlank()) throw new ActionException("A2A.BOTH", "Give either the outside tool's name or the agent's address, not both", "Clear one of the two fields.");
            OutsideTool e = OutsideTool.resolve(ctx, outside);
            if (!"a2a".equals(e.kind())) throw new ActionException("A2A.NOT_AGENT", "The outside tool " + e.name() + " is an MCP server, not an A2A agent", "Use the MCP tools for it, or name an A2A agent from Manage > Outside tools.");
            return new A2aClient(e.url(), e.bearer(), t);
        }
        if (url == null || url.isBlank()) throw new ActionException("A2A.NO_AGENT", "Give the outside tool's name or the agent's address", "Name an A2A agent from Manage > Outside tools, or give its address and token.");
        return new A2aClient(url.strip(), McpPackage.secret(token), t);
    }

    @Action(id = "get_agent_card", name = "Get agent card", category = "A2A", idempotent = true, timeoutSeconds = 120, capabilities = "network",
            description = "Read an outside agent's card: its name, what it does, its skills and how to reach it.", panel = "outside_tool, agent_url, token | timeout_seconds")
    @Output(name = "card", type = OoaType.DICTIONARY, description = "The agent card as the agent publishes it.")
    @Output(name = "name", type = OoaType.STRING, description = "The agent's name.")
    @Output(name = "description", type = OoaType.STRING, description = "What the agent does.")
    @Output(name = "skills", type = OoaType.LIST, description = "Each skill: id, name, description and tags.")
    public Map<String, Object> getAgentCard(ActionContext ctx,
            @Input(name = "outside_tool", type = OoaType.STRING, required = false, example = "quotes", description = "An A2A agent's name in Manage > Outside tools (One CommandCenter keeps its address and token).") String outside,
            @Input(name = "agent_url", type = OoaType.STRING, required = false, example = "https://agents.example.com/a2a", description = "Or the agent's address (its JSON-RPC address or its agent card's address).") String url,
            @Input(name = "token", type = OoaType.CREDENTIAL, required = false, description = "A bearer token for the address, when the agent needs one.") Object token,
            @Input(name = "timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "60", min = 1, max = 600, description = "How long to wait for the answer.") int timeout) {
        Map<String, Object> card = client(ctx, outside, url, token, timeout).card();
        List<Object> skills = new ArrayList<>();
        if (card.get("skills") instanceof List<?> l) for (Object o : l) if (o instanceof Map<?, ?> s) {
            Map<String, Object> k = new LinkedHashMap<>();
            k.put("id", s.get("id")); k.put("name", s.get("name")); k.put("description", s.get("description"));
            k.put("tags", s.get("tags") instanceof List<?> tags ? tags : List.of());
            skills.add(k);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("card", card);
        out.put("name", card.get("name") == null ? "" : String.valueOf(card.get("name")));
        out.put("description", card.get("description") == null ? "" : String.valueOf(card.get("description")));
        out.put("skills", skills);
        return out;
    }

    @Action(id = "send_message", name = "Send message to agent", category = "A2A", timeoutSeconds = 3600, capabilities = "network",
            description = "Send a text message to an outside agent and wait for its answer, or for the task it starts to finish or to need more input.",
            panel = "outside_tool, agent_url, token, text | context_id, task_id, wait_seconds, fail_on_failed, timeout_seconds")
    @Output(name = "status", type = OoaType.STRING, description = "The task's state: completed, working, submitted, input_required, auth_required, failed, canceled or rejected; answered when the agent answered at once without a task.")
    @Output(name = "text", type = OoaType.STRING, description = "The agent's answer as text (its message, then its results).")
    @Output(name = "task_id", type = OoaType.STRING, description = "The task's id, to read it later with Get agent task or to answer it.")
    @Output(name = "context_id", type = OoaType.STRING, description = "The conversation's id, to send the next message in the same conversation.")
    @Output(name = "data", type = OoaType.LIST, description = "Structured results the agent gave (data parts).")
    @Output(name = "result", type = OoaType.DICTIONARY, description = "The task or message as the agent gave it.")
    public Map<String, Object> sendMessage(ActionContext ctx,
            @Input(name = "outside_tool", type = OoaType.STRING, required = false, example = "quotes", description = "An A2A agent's name in Manage > Outside tools (One CommandCenter keeps its address and token).") String outside,
            @Input(name = "agent_url", type = OoaType.STRING, required = false, example = "https://agents.example.com/a2a", description = "Or the agent's address (its JSON-RPC address or its agent card's address).") String url,
            @Input(name = "token", type = OoaType.CREDENTIAL, required = false, description = "A bearer token for the address, when the agent needs one.") Object token,
            @Input(name = "text", type = OoaType.STRING, example = "Quote 20 chairs, model C-200, delivered to the main office.", description = "The message.") String text,
            @Input(name = "context_id", type = OoaType.STRING, required = false, description = "The conversation's id from an earlier message, to go on in the same conversation.") String contextId,
            @Input(name = "task_id", type = OoaType.STRING, required = false, description = "A task's id, when the message answers a task that needs more input.") String taskId,
            @Input(name = "wait_seconds", type = OoaType.NUMBER, required = false, defaultValue = "120", min = 0, max = 3600, description = "How long to wait for the task to finish (0: do not wait; read it later with Get agent task).") int wait,
            @Input(name = "fail_on_failed", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Fail the step when the agent's task failed or was rejected.") boolean fail,
            @Input(name = "timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "60", min = 1, max = 600, description = "How long to wait for each answer.") int timeout) {
        if (text == null || text.isBlank()) throw new ActionException("A2A.NO_TEXT", "Give the message to send", "Fill in the message.");
        Map<String, Object> r = client(ctx, outside, url, token, timeout).ask(text, contextId, taskId, wait);
        return finish(r, fail);
    }

    @Action(id = "get_task", name = "Get agent task", category = "A2A", idempotent = true, timeoutSeconds = 120, capabilities = "network",
            description = "Read a task an outside agent is working on: its state and its answer so far.", panel = "outside_tool, agent_url, token, task_id | fail_on_failed, timeout_seconds")
    @Output(name = "status", type = OoaType.STRING, description = "The task's state: completed, working, submitted, input_required, auth_required, failed, canceled or rejected.")
    @Output(name = "text", type = OoaType.STRING, description = "The agent's answer as text (its message, then its results).")
    @Output(name = "task_id", type = OoaType.STRING, description = "The task's id.")
    @Output(name = "context_id", type = OoaType.STRING, description = "The conversation's id.")
    @Output(name = "data", type = OoaType.LIST, description = "Structured results the agent gave (data parts).")
    @Output(name = "result", type = OoaType.DICTIONARY, description = "The task as the agent gave it.")
    public Map<String, Object> getTask(ActionContext ctx,
            @Input(name = "outside_tool", type = OoaType.STRING, required = false, example = "quotes", description = "An A2A agent's name in Manage > Outside tools (One CommandCenter keeps its address and token).") String outside,
            @Input(name = "agent_url", type = OoaType.STRING, required = false, example = "https://agents.example.com/a2a", description = "Or the agent's address (its JSON-RPC address or its agent card's address).") String url,
            @Input(name = "token", type = OoaType.CREDENTIAL, required = false, description = "A bearer token for the address, when the agent needs one.") Object token,
            @Input(name = "task_id", type = OoaType.STRING, description = "The task's id (Send message to agent gives it).") String taskId,
            @Input(name = "fail_on_failed", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Fail the step when the agent's task failed or was rejected.") boolean fail,
            @Input(name = "timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "60", min = 1, max = 600, description = "How long to wait for the answer.") int timeout) {
        return finish(A2aClient.summary(client(ctx, outside, url, token, timeout).getTask(taskId)), fail);
    }

    private static Map<String, Object> finish(Map<String, Object> r, boolean fail) {
        String status = String.valueOf(r.get("status"));
        if (fail && Set.of("failed", "rejected").contains(status))
            throw new ActionException("A2A.TASK_FAILED", "The agent's task " + status + ": " + Values.text(r.get("text")), "Read the agent's answer in the message; change the request, or turn off Fail on failed to handle it in the agent.");
        Map<String, Object> out = new LinkedHashMap<>();
        for (String k : List.of("status", "text", "task_id", "context_id", "data", "result")) out.put(k, r.get(k) == null ? (k.equals("data") ? List.of() : k.equals("result") ? Map.of() : "") : r.get(k));
        return out;
    }
}
