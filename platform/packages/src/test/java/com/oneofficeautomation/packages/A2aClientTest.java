package com.oneofficeautomation.packages;

import com.oneofficeautomation.runner.CredentialVault;
import com.oneofficeautomation.sdk.ActionContext;
import com.oneofficeautomation.sdk.ActionException;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 4.9e (Q16): the A2A client and toolkit against a stand-in agent speaking A2A 1.0 (and one answering as 0.3 does). */
class A2aClientTest {

    /** A stand-in A2A agent: its card, SendMessage that starts a task, GetTask that finishes it on the second read. */
    static final class Agent implements AutoCloseable {
        final HttpServer http;
        final List<Map<String, Object>> calls = new CopyOnWriteArrayList<>();
        final List<String> auth = new CopyOnWriteArrayList<>();
        final List<String> versions = new CopyOnWriteArrayList<>();
        final boolean old;
        int reads;

        Agent(boolean old) throws IOException {
            this.old = old;
            http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            String base = "http://127.0.0.1:" + http.getAddress().getPort();
            http.createContext("/.well-known/agent-card.json", ex -> {
                auth.add(String.valueOf(ex.getRequestHeaders().getFirst("Authorization")));
                reply(ex, 200, Map.of("name", "Quotes", "description", "Prices furniture orders.", "version", "2.1",
                        "supportedInterfaces", List.of(Map.of("url", base + "/rpc", "protocolBinding", "JSONRPC", "protocolVersion", "1.0")),
                        "skills", List.of(Map.of("id", "quote", "name", "Quote", "description", "Prices an order.", "tags", List.of("sales")))));
            });
            http.createContext("/rpc", ex -> {
                auth.add(String.valueOf(ex.getRequestHeaders().getFirst("Authorization")));
                versions.add(String.valueOf(ex.getRequestHeaders().getFirst("A2A-Version")));
                @SuppressWarnings("unchecked") Map<String, Object> req = (Map<String, Object>) JsonLite.parse(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                calls.add(req);
                Object id = req.get("id");
                String method = String.valueOf(req.get("method"));
                if (old && (method.equals("SendMessage") || method.equals("GetTask"))) {   // an agent of the 0.3 form knows only the older names
                    reply(ex, 200, Map.of("jsonrpc", "2.0", "id", id, "error", Map.of("code", -32601, "message", "Method not found")));
                    return;
                }
                if (old) method = method.equals("message/send") ? "SendMessage" : method.equals("tasks/get") ? "GetTask" : method;
                if (method.equals("GetTask") && "nope".equals(((Map<?, ?>) req.get("params")).get("id"))) {
                    reply(ex, 200, Map.of("jsonrpc", "2.0", "id", id, "error", Map.of("code", -32001, "message", "Task not found")));
                    return;
                }
                if (method.equals("SendMessage")) {
                    @SuppressWarnings("unchecked") Map<String, Object> msg = (Map<String, Object>) ((Map<String, Object>) req.get("params")).get("message");
                    String text = String.valueOf(((Map<?, ?>) ((List<?>) msg.get("parts")).get(0)).get("text"));
                    if (text.equals("hello")) {   // answered at once with a message
                        reply(ex, 200, Map.of("jsonrpc", "2.0", "id", id, "result", Map.of("message", Map.of("messageId", "m9", "role", "ROLE_AGENT", "contextId", "c1",
                                "parts", List.of(Map.of("text", "Hello, how can I help?"))))));
                        return;
                    }
                    if (text.equals("bad")) {
                        reply(ex, 200, Map.of("jsonrpc", "2.0", "id", id, "result", Map.of("task", task("t2", "TASK_STATE_REJECTED", "I only price furniture."))));
                        return;
                    }
                    Map<String, Object> t = old ? Map.of("kind", "task", "id", "t1", "contextId", "c1", "status", Map.of("state", "working"))
                            : task("t1", "TASK_STATE_WORKING", null);
                    reply(ex, 200, Map.of("jsonrpc", "2.0", "id", id, "result", old ? t : Map.of("task", t)));
                } else if (method.equals("GetTask")) {
                    reads++;
                    if (old) {
                        reply(ex, 200, Map.of("jsonrpc", "2.0", "id", id, "result", Map.of("kind", "task", "id", "t1", "contextId", "c1",
                                "status", Map.of("state", reads < 2 ? "working" : "completed"),
                                "artifacts", List.of(Map.of("artifactId", "a1", "parts", List.of(Map.of("kind", "text", "text", "20 chairs: 2400.00")))))));
                        return;
                    }
                    if (reads < 2) { reply(ex, 200, Map.of("jsonrpc", "2.0", "id", id, "result", task("t1", "TASK_STATE_WORKING", null))); return; }
                    Map<String, Object> done = new LinkedHashMap<>(task("t1", "TASK_STATE_COMPLETED", "Here is the quote."));
                    done.put("artifacts", List.of(Map.of("artifactId", "a1", "parts", List.of(Map.of("text", "20 chairs: 2400.00"), Map.of("data", Map.of("total", 2400))))));
                    reply(ex, 200, Map.of("jsonrpc", "2.0", "id", id, "result", done));
                } else reply(ex, 200, Map.of("jsonrpc", "2.0", "id", id, "error", Map.of("code", -32601, "message", "Method not found")));
            });
            http.createContext("/locked", ex -> reply(ex, 401, Map.of("error", "no")));
            http.start();
        }

        static Map<String, Object> task(String id, String state, String text) {
            Map<String, Object> status = new LinkedHashMap<>();
            status.put("state", state);
            if (text != null) status.put("message", Map.of("messageId", "s1", "role", "ROLE_AGENT", "parts", List.of(Map.of("text", text))));
            return Map.of("id", id, "contextId", "c1", "status", status);
        }

        String base() { return "http://127.0.0.1:" + http.getAddress().getPort(); }

        static void reply(com.sun.net.httpserver.HttpExchange ex, int code, Object body) throws IOException {
            byte[] b = JsonLite.write(body).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(code, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        }

        @Override public void close() { http.stop(0); }
    }

    static String code(Runnable r) {
        try { r.run(); return "ok"; } catch (OoaException e) { return e.code(); }
    }

    static ActionContext ctx(Map<String, Object> services) {
        return new ActionContext("run_a2a", "s1", "default", Path.of("."), new HashMap<>(), services, new java.util.concurrent.atomic.AtomicBoolean(), List::of, (l, m) -> {});
    }

    @Test void readsTheCardSendsAMessageAndWaitsForTheTask() throws Exception {
        A2aClient.pollMillis = 20;
        try (Agent a = new Agent(false)) {
            A2aClient c = new A2aClient(a.base() + "/.well-known/agent-card.json", "tok-1", Duration.ofSeconds(5));
            assertEquals("Quotes", c.card().get("name"));
            Map<String, Object> r = c.ask("Quote 20 chairs", null, null, 10);
            assertEquals("completed", r.get("status"));
            assertEquals("Here is the quote.\n20 chairs: 2400.00", r.get("text"));
            assertEquals("t1", r.get("task_id"));
            assertEquals("c1", r.get("context_id"));
            assertEquals("2400", String.valueOf(((Map<?, ?>) ((List<?>) r.get("data")).get(0)).get("total")));
            // the request as A2A 1.0 writes it: SendMessage, a user message with one text part, the version header and the token
            Map<?, ?> send = a.calls.get(0);
            assertEquals("SendMessage", send.get("method"));
            Map<?, ?> msg = (Map<?, ?>) ((Map<?, ?>) send.get("params")).get("message");
            assertEquals("ROLE_USER", msg.get("role"));
            assertEquals(List.of(Map.of("text", "Quote 20 chairs")), msg.get("parts"));
            assertNotNull(msg.get("messageId"));
            assertEquals("GetTask", a.calls.get(1).get("method"));
            assertTrue(a.versions.stream().allMatch("1.0"::equals), a.versions.toString());
            assertTrue(a.auth.stream().allMatch("Bearer tok-1"::equals), a.auth.toString());

            // an answer at once, without a task; and not waiting
            A2aClient rpc = new A2aClient(a.base() + "/rpc", null, Duration.ofSeconds(5));
            Map<String, Object> hi = rpc.ask("hello", "c1", null, 10);
            assertEquals("answered", hi.get("status"));
            assertEquals("Hello, how can I help?", hi.get("text"));
            assertEquals("c1", ((Map<?, ?>) ((Map<?, ?>) a.calls.get(a.calls.size() - 1).get("params")).get("message")).get("contextId"));
            a.reads = 0;
            assertEquals("working", rpc.ask("Quote 5 desks", null, null, 0).get("status"));
            // refusals become step errors with codes
            assertEquals("A2A.ERROR", code(() -> rpc.getTask("nope")));
            assertEquals("A2A.NO_TASK", code(() -> rpc.getTask(" ")));
            assertEquals("A2A.DENIED", code(() -> new A2aClient(a.base() + "/locked", null, Duration.ofSeconds(5)).ask("x", null, null, 0)));
            assertEquals("OUTSIDE.NOT_HTTPS", code(() -> new A2aClient("http://8.8.8.8/a2a", null, Duration.ofSeconds(1))));
        } finally { A2aClient.pollMillis = 1000; }
    }

    @Test void readsAnAgentAnsweringInTheEarlierForm() throws Exception {
        A2aClient.pollMillis = 20;
        try (Agent a = new Agent(true)) {
            Map<String, Object> r = new A2aClient(a.base() + "/rpc", null, Duration.ofSeconds(5)).ask("Quote 20 chairs", null, null, 10);
            assertEquals("completed", r.get("status"));
            assertEquals("20 chairs: 2400.00", r.get("text"));
            assertEquals("t1", r.get("task_id"));
            // it was asked with the 1.0 names first, then as 0.3 names them, with role "user" and parts that carry "kind"
            assertEquals(List.of("SendMessage", "message/send", "tasks/get", "tasks/get"), a.calls.stream().map(c -> String.valueOf(c.get("method"))).toList());
            Map<?, ?> msg = (Map<?, ?>) ((Map<?, ?>) a.calls.get(1).get("params")).get("message");
            assertEquals("user", msg.get("role"));
            assertEquals(List.of(Map.of("kind", "text", "text", "Quote 20 chairs")), msg.get("parts"));
        } finally { A2aClient.pollMillis = 1000; }
        assertEquals("input_required", A2aClient.state(Map.of("status", Map.of("state", "input-required"))));
        assertEquals("canceled", A2aClient.state(Map.of("status", Map.of("state", "TASK_STATE_CANCELLED"))));
    }

    @Test void theToolkitUsesARegistryEntryOfTheAgentsFolder() throws Exception {
        A2aClient.pollMillis = 20;
        try (Agent a = new Agent(false)) {
            List<Map<String, Object>> asked = new ArrayList<>();
            Function<Map<String, Object>, Map<String, Object>> cc = req -> {
                asked.add(req);
                String name = String.valueOf(((Map<?, ?>) req.get("args")).get("name"));
                if (name.equals("quotes")) return Map.of("name", "quotes", "kind", "a2a", "url", a.base() + "/rpc", "token", Map.of("$credential", "Sales/quotes/token"),
                        "tools", List.of(), "approval_tools", List.of(), "description", "");
                if (name.equals("crm")) return Map.of("name", "crm", "kind", "mcp", "url", "https://crm.example.com/mcp", "tools", List.of(), "approval_tools", List.of());
                throw new OoaException("OUTSIDE.NOT_FOR_FOLDER", "The outside tool " + name + " is only for agents in Finance", "Run it from there.");
            };
            Map<String, Object> services = new HashMap<>();
            services.put("command_center", cc);
            services.put("vault", new CredentialVault.InMemory().put("Sales", "quotes", "token", "sales-token"));
            ActionContext ctx = ctx(services);
            A2aPackage p = new A2aPackage();
            Map<String, Object> card = p.getAgentCard(ctx, "quotes", null, null, 10);
            assertEquals("Quotes", card.get("name"));
            assertEquals("quote", ((Map<?, ?>) ((List<?>) card.get("skills")).get(0)).get("id"));
            assertEquals(Map.of("call", "outside_tool", "args", Map.of("name", "quotes")), asked.get(0));
            assertEquals("Bearer sales-token", a.auth.get(0));
            Map<String, Object> r = p.sendMessage(ctx, "quotes", null, null, "Quote 20 chairs", null, null, 10, true, 10);
            assertEquals("completed", r.get("status"));
            assertEquals("completed", p.getTask(ctx, "quotes", null, null, "t1", false, 10).get("status"));
            ActionException rejected = assertThrows(ActionException.class, () -> p.sendMessage(ctx, "quotes", null, null, "bad", null, null, 10, true, 10));
            assertEquals("A2A.TASK_FAILED", rejected.code());
            assertEquals("rejected", p.sendMessage(ctx, "quotes", null, null, "bad", null, null, 10, false, 10).get("status"));
            assertEquals("A2A.NOT_AGENT", code(() -> p.getAgentCard(ctx, "crm", null, null, 10)));
            assertEquals("OUTSIDE.NOT_FOR_FOLDER", code(() -> p.getAgentCard(ctx, "finance-agent", null, null, 10)));
            assertEquals("A2A.BOTH", code(() -> p.getAgentCard(ctx, "quotes", a.base() + "/rpc", null, 10)));
            assertEquals("A2A.NO_AGENT", code(() -> p.getAgentCard(ctx, null, " ", null, 10)));
            // outside One CommandCenter there is no registry; an address still works
            ActionContext studio = ctx(new HashMap<>());
            assertEquals("OUTSIDE.NOT_AVAILABLE", code(() -> p.getAgentCard(studio, "quotes", null, null, 10)));
            assertEquals("Quotes", p.getAgentCard(studio, null, a.base(), null, 10).get("name"));
        } finally { A2aClient.pollMillis = 1000; }
    }
}
