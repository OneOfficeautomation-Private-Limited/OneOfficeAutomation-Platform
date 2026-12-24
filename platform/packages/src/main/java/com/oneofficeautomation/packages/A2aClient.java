package com.oneofficeautomation.packages;

import com.oneofficeautomation.sdk.ActionException;
import com.oneofficeautomation.sdk.JsonLite;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/**
 * A client for an outside agent over the Agent2Agent (A2A) protocol, JSON-RPC binding, protocol version 1.0 (Phase
 * 4.9e, Q16; checked against the published specification, a2a-protocol.org, version 1.0.0, before coding): the agent
 * card from /.well-known/agent-card.json, SendMessage and GetTask, with the A2A-Version header. Answers in the earlier
 * 0.3 form (message/send, lower-case task states, parts with "kind") are read too. The address is the agent's JSON-RPC
 * endpoint, or its agent card's address (then the card's JSON-RPC interface is used). Addresses follow the
 * outside-tools rule (https://, or http:// only on this computer or a private network). Public so One CommandCenter's
 * registry of outside tools can read an agent's card.
 */
public final class A2aClient {
    public static final String VERSION = "1.0";
    static final String CARD = "/.well-known/agent-card.json";
    /** Task states (lower case, without TASK_STATE_) after which a task does not change any more. */
    static final Set<String> FINAL = Set.of("completed", "failed", "canceled", "rejected");
    /** States in which the agent waits for the caller (more input, or a sign-in). */
    static final Set<String> INTERRUPTED = Set.of("input_required", "auth_required");

    private final URI address;
    private final Map<String, String> headers;
    private final Duration timeout;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();
    private URI endpoint;
    private int nextId = 1;
    /** How long to wait between GetTask calls while a task runs (tests make it short). */
    static long pollMillis = Long.getLong("ooa.a2a.pollMillis", 1000);

    public A2aClient(String url, String bearer, Duration timeout) {
        this.address = OutsideAddress.check(url, "The A2A agent");
        this.headers = bearer == null || bearer.isBlank() ? Map.of() : Map.of("Authorization", "Bearer " + bearer);
        this.timeout = timeout;
    }

    /** The agent card: name, description, version, skills, supported interfaces (as the agent publishes it). */
    @SuppressWarnings("unchecked")
    public Map<String, Object> card() {
        URI where = address.getPath() != null && address.getPath().endsWith(CARD) ? address : address.resolve(CARD);
        HttpRequest.Builder b = HttpRequest.newBuilder(where).timeout(timeout).GET().header("Accept", "application/json").header("A2A-Version", VERSION);
        headers.forEach(b::header);
        Object card = parse(send(b.build()), "agent card");
        if (!(card instanceof Map<?, ?> m)) throw new ActionException("A2A.BAD_ANSWER", "The agent card at " + where.getHost() + " is not a JSON object", "Check that the address is an A2A agent.");
        return (Map<String, Object>) m;
    }

    /** Where JSON-RPC calls go: the address, or the JSON-RPC interface its agent card names. */
    @SuppressWarnings("unchecked")
    URI endpoint() {
        if (endpoint != null) return endpoint;
        if (address.getPath() == null || !address.getPath().endsWith(CARD)) return endpoint = address;
        Map<String, Object> card = card();
        String url = null;
        if (card.get("supportedInterfaces") instanceof List<?> l) for (Object o : l)
            if (o instanceof Map<?, ?> i && "JSONRPC".equalsIgnoreCase(String.valueOf(i.get("protocolBinding"))) && i.get("url") instanceof String u) { url = u; break; }
        if (url == null && card.get("url") instanceof String u) url = u;   // 0.3: the card's own url
        if (url == null) throw new ActionException("A2A.NO_JSONRPC", "The agent card names no JSON-RPC address", "Give the agent's JSON-RPC address instead of its card's.");
        return endpoint = OutsideAddress.check(url, "The A2A agent");
    }

    /** SendMessage with one text part (and the conversation's context id, or the task's id to go on with); {task} or {message}. */
    public Map<String, Object> send(String text, String contextId, String taskId) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("messageId", UUID.randomUUID().toString());
        message.put("role", "ROLE_USER");
        message.put("parts", List.of(Map.of("text", text == null ? "" : text)));
        if (contextId != null && !contextId.isBlank()) message.put("contextId", contextId.strip());
        if (taskId != null && !taskId.isBlank()) message.put("taskId", taskId.strip());
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("message", message);
        params.put("configuration", Map.of("acceptedOutputModes", List.of("text/plain", "application/json")));
        return result(call("SendMessage", params));
    }

    /** GetTask: the task as it is now. */
    public Map<String, Object> getTask(String id) {
        if (id == null || id.isBlank()) throw new ActionException("A2A.NO_TASK", "Give the task's id", "Take it from Send message's task_id.");
        Map<String, Object> r = result(call("GetTask", Map.of("id", id.strip())));
        return r.containsKey("task") ? r : Map.of("task", r.getOrDefault("message", Map.of()));
    }

    /**
     * Sends the text and waits up to waitSeconds for the task to end or to need the caller (0: does not wait). Returns
     * {status, text, task_id, context_id, data, result}: status is the task's state (completed, working, input_required,
     * failed...), or "answered" when the agent answered with a message and no task.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> ask(String text, String contextId, String taskId, int waitSeconds) {
        Map<String, Object> r = send(text, contextId, taskId);
        long until = System.nanoTime() + Math.max(0, waitSeconds) * 1_000_000_000L;
        while (r.get("task") instanceof Map<?, ?> t && !FINAL.contains(state(t)) && !INTERRUPTED.contains(state(t)) && System.nanoTime() < until) {
            try { Thread.sleep(pollMillis); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new ActionException("RUN.CANCELLED", "Interrupted", "The run was stopped before this step finished. Run the agent again when it should go on."); }
            r = getTask(String.valueOf(t.get("id")));
        }
        return summary(r);
    }

    /** {status, text, task_id, context_id, data, result} of a SendMessage or GetTask answer. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> summary(Map<String, Object> r) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (r.get("task") instanceof Map<?, ?> t) {
            out.put("status", state(t));
            out.put("text", text(t));
            out.put("task_id", t.get("id"));
            out.put("context_id", t.get("contextId"));
            out.put("data", data(t));
            out.put("result", t);
        } else {
            Map<String, Object> m = r.get("message") instanceof Map<?, ?> mm ? (Map<String, Object>) mm : Map.of();
            out.put("status", "answered");
            out.put("text", partsText(m.get("parts")));
            out.put("task_id", m.get("taskId"));
            out.put("context_id", m.get("contextId"));
            out.put("data", partsData(m.get("parts")));
            out.put("result", m);
        }
        return out;
    }

    /** A task's state, lower case without TASK_STATE_ (1.0 writes TASK_STATE_COMPLETED, 0.3 completed or input-required). */
    static String state(Map<?, ?> task) {
        Object s = task.get("status") instanceof Map<?, ?> st ? st.get("state") : null;
        String v = s == null ? "unknown" : String.valueOf(s).toLowerCase(Locale.ROOT).replace("task_state_", "").replace('-', '_');
        return v.equals("cancelled") ? "canceled" : v;
    }

    /** The text of a task: its status message, then its artifacts. */
    static String text(Map<?, ?> task) {
        List<String> out = new ArrayList<>();
        if (task.get("status") instanceof Map<?, ?> st && st.get("message") instanceof Map<?, ?> m) { String t = partsText(m.get("parts")); if (!t.isEmpty()) out.add(t); }
        if (task.get("artifacts") instanceof List<?> l) for (Object a : l) if (a instanceof Map<?, ?> am) { String t = partsText(am.get("parts")); if (!t.isEmpty()) out.add(t); }
        return String.join("\n", out);
    }

    private static List<Object> data(Map<?, ?> task) {
        List<Object> out = new ArrayList<>();
        if (task.get("artifacts") instanceof List<?> l) for (Object a : l) if (a instanceof Map<?, ?> am) out.addAll(partsData(am.get("parts")));
        return out;
    }

    /** Text parts: {"text": ...} (1.0) or {"kind": "text", "text": ...} (0.3). */
    static String partsText(Object parts) {
        StringBuilder b = new StringBuilder();
        if (parts instanceof List<?> l) for (Object p : l)
            if (p instanceof Map<?, ?> m && m.get("text") instanceof String t) { if (b.length() > 0) b.append('\n'); b.append(t); }
        return b.toString();
    }

    private static List<Object> partsData(Object parts) {
        List<Object> out = new ArrayList<>();
        if (parts instanceof List<?> l) for (Object p : l) if (p instanceof Map<?, ?> m && m.get("data") != null) out.add(m.get("data"));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> result(Object answer) {
        if (!(answer instanceof Map<?, ?> m)) throw new ActionException("A2A.BAD_ANSWER", "The A2A agent gave no answer", "Check that the address is an A2A agent's JSON-RPC address.");
        Map<String, Object> r = (Map<String, Object>) m;
        if (r.containsKey("task") || r.containsKey("message")) return r;
        // 0.3 answers with the task or the message itself, told apart by "kind"
        if ("message".equals(r.get("kind")) || r.containsKey("messageId")) return Map.of("message", r);
        return Map.of("task", r);
    }

    /**
     * One JSON-RPC call. An agent of the earlier 0.3 form does not know the 1.0 method names: when it answers "method
     * not found", the call is made again as 0.3 names it (message/send, tasks/get, with role "user" and parts that carry
     * "kind"), and later calls go that way at once.
     */
    private Object call(String method, Map<String, Object> params) {
        if (earlier) return rpc(OLD_NAMES.get(method), earlierForm(params));
        try { return rpc(method, params); }
        catch (ActionException e) {
            if (!"A2A.ERROR".equals(e.code()) || !OLD_NAMES.containsKey(method) || e.details() == null || !"-32601".equals(String.valueOf(e.details().get("code")))) throw e;
            earlier = true;
            return rpc(OLD_NAMES.get(method), earlierForm(params));
        }
    }

    /** 1.0 method names and the names an agent of the 0.3 form knows them by. */
    static final Map<String, String> OLD_NAMES = Map.of("SendMessage", "message/send", "GetTask", "tasks/get");
    private boolean earlier;

    /** A request's message as 0.3 writes it: role "user" or "agent", each part with its "kind", the message's "kind". */
    @SuppressWarnings("unchecked")
    static Map<String, Object> earlierForm(Map<String, Object> params) {
        if (!(params.get("message") instanceof Map<?, ?> m)) return params;
        Map<String, Object> msg = new LinkedHashMap<>((Map<String, Object>) m);
        msg.put("role", "ROLE_AGENT".equals(msg.get("role")) ? "agent" : "user");
        msg.put("kind", "message");
        List<Object> parts = new ArrayList<>();
        if (msg.get("parts") instanceof List<?> l) for (Object o : l) {
            Map<String, Object> part = new LinkedHashMap<>((Map<String, Object>) o);
            part.putIfAbsent("kind", part.containsKey("text") ? "text" : part.containsKey("data") ? "data" : "file");
            parts.add(part);
        }
        msg.put("parts", parts);
        Map<String, Object> out = new LinkedHashMap<>(params);
        out.put("message", msg);
        return out;
    }

    private Object rpc(String method, Map<String, Object> params) {
        int id = nextId++;
        String body = JsonLite.write(Map.of("jsonrpc", "2.0", "id", id, "method", method, "params", params));
        HttpRequest.Builder b = HttpRequest.newBuilder(endpoint()).timeout(timeout).POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .header("Content-Type", "application/json").header("Accept", "application/json").header("A2A-Version", VERSION);
        headers.forEach(b::header);
        Object answer = parse(send(b.build()), method);
        if (!(answer instanceof Map<?, ?> m)) throw new ActionException("A2A.BAD_ANSWER", "The A2A agent's answer to " + method + " is not a JSON-RPC answer", "Check that the address is an A2A agent's JSON-RPC address.");
        if (m.get("error") instanceof Map<?, ?> e)
            throw new ActionException("A2A.ERROR", "The A2A agent refused " + method + ": " + e.get("message"), "Check the message and the task id; the message has the agent's answer.",
                    false, Map.of("code", String.valueOf(e.get("code"))));
        return m.get("result");
    }

    private String send(HttpRequest req) {
        HttpResponse<String> r;
        try { r = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)); }
        catch (java.net.http.HttpTimeoutException e) { throw new ActionException("A2A.TIMEOUT", "No answer from the A2A agent " + req.uri().getHost() + " in time", "Try again later, or give it more time.", true, null); }
        catch (java.io.IOException e) { throw new ActionException("A2A.UNREACHABLE", "Cannot reach the A2A agent " + req.uri().getHost() + ": " + com.oneofficeautomation.sdk.NetErrors.reason(e, null), "Check the address and that the agent is running.", true, null); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new ActionException("RUN.CANCELLED", "Interrupted", "The run was stopped before this step finished. Run the agent again when it should go on."); }
        if (r.statusCode() == 401 || r.statusCode() == 403) throw new ActionException("A2A.DENIED", "The A2A agent refused the sign-in (HTTP " + r.statusCode() + ")", "Check the token.");
        if (r.statusCode() / 100 != 2) throw new ActionException("A2A.HTTP", "The A2A agent answered HTTP " + r.statusCode(), "Check the agent's address and its token; the agent may also be down.", r.statusCode() >= 500, null);
        return r.body();
    }

    private static Object parse(String body, String what) {
        try { return JsonLite.parse(body); }
        catch (IllegalArgumentException e) { throw new ActionException("A2A.BAD_ANSWER", "The A2A agent's " + what + " answer is not JSON", "Check that the address is an A2A agent (not a web page) and that it is running."); }
    }
}
