package com.oneofficeautomation.runner;

import com.oneofficeautomation.sdk.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Sessions for the SaaS toolkits (21 Nov 2026): a Connect step names a saved connection, and the toolkit's
 * later steps, loops and conditions that choose no connection of their own use it; a step's own connection or value wins.
 */
class ConnectSessionTest {
    @TempDir Path ws;

    @OoaPackage(id = "acme.saas", name = "SaaS", version = "1.0.0", description = "Test commands.", publisher = "acme")
    public static final class Saas {
        @Action(id = "connect", name = "Connect", description = "Uses a saved connection for later steps.")
        public Map<String, Object> connect(ActionContext ctx, @Input(name = "connection", type = OoaType.STRING, description = "Connection.") String connection) {
            ctx.sessions().put("saas", new ConnectionSession("acme.saas", connection));
            return Map.of();
        }

        @Action(id = "ping", name = "Ping", description = "Needs a token unless a connection gives it.")
        public Map<String, Object> ping(ActionContext ctx, @Input(name = "token", type = OoaType.STRING, description = "Token.") String token) { return Map.of(); }

        @Action(id = "wait", name = "Wait", description = "A toolkit input called condition is a plain value.")
        public Map<String, Object> waitFor(ActionContext ctx, @Input(name = "condition", type = OoaType.STRING, required = false, defaultValue = "\"ready\"",
                enumValues = {"ready", "cursor_at"}, description = "What to wait for.") String condition) { return Map.of(); }

        @Action(id = "disconnect", name = "Disconnect", description = "Forgets it.")
        public Map<String, Object> disconnect(ActionContext ctx) { ctx.sessions().remove("saas"); return Map.of(); }

        @Action(id = "where", name = "Where", description = "Gives back its endpoint.")
        @Output(name = "text", type = OoaType.STRING, description = "Endpoint.")
        public Map<String, Object> where(ActionContext ctx,
                @Input(name = "endpoint", type = OoaType.STRING, required = false, defaultValue = "\"none\"", description = "Endpoint.") String endpoint) {
            return Map.of("text", endpoint);
        }

        @LoopIterator(id = "items", name = "Items", description = "One item: the endpoint.")
        public Iterable<Object> items(ActionContext ctx,
                @Input(name = "endpoint", type = OoaType.STRING, required = false, defaultValue = "\"none\"", description = "Endpoint.") String endpoint) {
            return List.of(endpoint);
        }
    }

    static PackageRegistry registry() {
        PackageSigning.PublisherKey first = PackageSigning.PublisherKey.generate("oneofficeautomation"), acme = PackageSigning.PublisherKey.generate("acme");
        PackageRegistry r = new PackageRegistry();
        r.trust(first); r.trust(acme);
        r.install(CorePackage.class, PackageSigning.sign(CorePackage.class, first));
        r.install(Saas.class, PackageSigning.sign(Saas.class, acme));
        return r;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> flow(String vars, String steps) {
        return (Map<String, Object>) JsonLite.parse("{\"kind\": \"TaskBot\", \"id\": \"t\", \"name\": \"t\", \"variables\": [" + vars + "], \"steps\": [" + steps + "]}");
    }

    @Test void theFlowCheckKnowsAConnectStepAndToolkitConditions() {
        FlowValidator v = new FlowValidator(registry(), null);
        // A2: without a Connect step the token is missing; after one that names a saved connection it is not
        List<Map<String, Object>> alone = v.validate(flow("", "{\"id\": \"p\", \"action\": \"acme.saas/ping\", \"args\": {}}"));
        assertTrue(alone.stream().anyMatch(x -> String.valueOf(x.get("message")).contains("Missing required input 'token'")), alone.toString());
        List<Map<String, Object>> after = v.validate(flow("", "{\"id\": \"c\", \"action\": \"acme.saas/connect\", \"args\": {\"connection\": \"prod\"}},"
                + "{\"id\": \"p\", \"action\": \"acme.saas/ping\", \"args\": {}}"));
        assertEquals(List.of(), after);
        // A3: a toolkit's condition input is a value, not an expression naming a variable
        assertEquals(List.of(), v.validate(flow("", "{\"id\": \"w\", \"action\": \"acme.saas/wait\", \"args\": {\"condition\": \"cursor_at\"}}")));
        // the built-in If still reads its condition as an expression
        List<Map<String, Object>> ifs = v.validate(flow("", "{\"id\": \"i\", \"action\": \"core/if\", \"args\": {\"condition\": \"undeclared_x > 1\"}, \"children\": []}"));
        assertTrue(ifs.stream().anyMatch(x -> String.valueOf(x.get("message")).contains("undeclared_x")), ifs.toString());
    }

    @Test void laterStepsLoopsAndOwnValuesAfterConnect() throws Exception {
        Files.writeString(ws.resolve("connections.json"), "{\"prod\": {\"package\": \"acme.saas\", \"values\": {\"endpoint\": \"https://prod\"}},"
                + " \"test\": {\"package\": \"acme.saas\", \"values\": {\"endpoint\": \"https://test\"}}}");
        String out = "{\"name\": \"%s\", \"type\": \"String\", \"direction\": \"output\"}";
        Map<String, Object> f = flow(String.join(", ", out.formatted("before"), out.formatted("after"), out.formatted("own"), out.formatted("step"),
                        out.formatted("looped"), out.formatted("gone"), "{\"name\": \"x\", \"type\": \"String\"}"),
                "{\"id\": \"a\", \"action\": \"acme.saas/where\", \"out\": {\"text\": \"before\"}},"
                        + " {\"id\": \"c\", \"action\": \"acme.saas/connect\", \"args\": {\"connection\": \"prod\"}},"
                        + " {\"id\": \"b\", \"action\": \"acme.saas/where\", \"out\": {\"text\": \"after\"}},"
                        + " {\"id\": \"o\", \"action\": \"acme.saas/where\", \"args\": {\"endpoint\": \"https://mine\"}, \"out\": {\"text\": \"own\"}},"
                        + " {\"id\": \"s\", \"action\": \"acme.saas/where\", \"connection\": \"test\", \"out\": {\"text\": \"step\"}},"
                        + " {\"id\": \"l\", \"action\": \"core/loop\", \"args\": {\"iterator\": \"acme.saas/items\", \"as\": \"x\"},"
                        + "  \"children\": [{\"id\": \"v\", \"action\": \"core/set\", \"args\": {\"variable\": \"looped\", \"value\": \"$x\"}}]},"
                        + " {\"id\": \"d\", \"action\": \"acme.saas/disconnect\"},"
                        + " {\"id\": \"g\", \"action\": \"acme.saas/where\", \"out\": {\"text\": \"gone\"}}");
        RunResult r = Runner.builder(registry()).workDir(ws).build().run(f, Map.of());
        assertTrue(r.ok(), String.valueOf(r.error()));
        assertEquals("none", r.outputs().get("before"));
        assertEquals("https://prod", r.outputs().get("after"), "a later step without a connection uses the Connect step's");
        assertEquals("https://mine", r.outputs().get("own"), "what the step sets itself wins");
        assertEquals("https://test", r.outputs().get("step"), "the step's own connection wins");
        assertEquals("https://prod", r.outputs().get("looped"), "the toolkit's loops use it too");
        assertEquals("none", r.outputs().get("gone"), "Disconnect forgets it");
    }
}
