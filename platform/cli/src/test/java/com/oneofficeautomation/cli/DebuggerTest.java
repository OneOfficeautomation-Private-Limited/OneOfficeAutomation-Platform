package com.oneofficeautomation.cli;

import com.oneofficeautomation.sdk.JsonLite;
import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** OneAgentStudio's debugger (breakpoints, stepping, call stack, variable edits) and Model Connections, through the HTTP API. */
class DebuggerTest {
    @SuppressWarnings("unchecked")
    static Map<String, Object> call(String base, String method, String path, Object body) throws Exception {
        return StudioControlRoomTest.call(base, method, path, body, null);
    }

    @SuppressWarnings("unchecked")
    @Test void breakpointsStepsAndVariableEdits() throws Exception {
        Path ws = Files.createTempDirectory("ooa-dbg");
        int port = StudioControlRoomTest.freePort();
        new StudioServer(ws, port, Path.of("/nonexistent")).start();
        String base = "http://127.0.0.1:" + port;
        Map<String, Object> child = (Map<String, Object>) JsonLite.parse("{\"kind\":\"TaskBot\",\"id\":\"child_agent\",\"name\":\"Child\","
                + "\"variables\":[{\"name\":\"y\",\"type\":\"Number\",\"direction\":\"output\"}],"
                + "\"steps\":[{\"id\":\"c1\",\"action\":\"core/set\",\"args\":{\"variable\":\"y\",\"value\":7}},{\"id\":\"c2\",\"action\":\"core/log\",\"args\":{\"message\":\"child\"}}]}");
        Files.writeString(ws.resolve("Child.flow.json"), JsonLite.write(child));
        Map<String, Object> flow = (Map<String, Object>) JsonLite.parse("{\"kind\":\"TaskBot\",\"id\":\"dbg\",\"name\":\"Debug me\","
                + "\"variables\":[{\"name\":\"x\",\"type\":\"Number\",\"direction\":\"output\"},{\"name\":\"r\",\"type\":\"Dictionary\"}],"
                + "\"steps\":[{\"id\":\"s1\",\"action\":\"core/set\",\"args\":{\"variable\":\"x\",\"value\":1}},"
                + "{\"id\":\"s2\",\"action\":\"core/log\",\"args\":{\"message\":\"x is ${x}\"}},"
                + "{\"id\":\"s3\",\"action\":\"core/run_bot\",\"args\":{\"automation\":\"child_agent\"},\"out\":{\"outputs\":\"r\"}},"
                + "{\"id\":\"s4\",\"action\":\"core/set\",\"args\":{\"variable\":\"x\",\"value\":\"${max($x, 3)}\"}}]}");
        Map<String, Object> started = call(base, "POST", "/api/runs", Map.of("flow", flow, "inputs", Map.of(), "debug", true, "breakpoints", List.of("s2")));
        String id = (String) started.get("run_id");
        assertNotNull(id, String.valueOf(started));
        Map<String, Object> st = waitStopped(base, id);
        Map<String, Object> dbg = (Map<String, Object>) st.get("debug");
        assertEquals("s2", dbg.get("stepId"), "stops at the breakpoint");
        assertEquals("breakpoint", dbg.get("reason"));
        assertEquals(1, ((Number) ((Map<String, Object>) dbg.get("variables")).get("x")).intValue(), "s1 already ran");
        assertEquals(200, call(base, "POST", "/api/runs/" + id + "/variable", Map.of("name", "x", "value", 5)).get("_status"));
        assertEquals(5, ((Number) ((Map<String, Object>) ((Map<String, Object>) waitStopped(base, id).get("debug")).get("variables")).get("x")).intValue(), "variables can be changed while stopped");

        call(base, "POST", "/api/runs/" + id + "/debug", Map.of("command", "stepOver"));
        Map<String, Object> d3 = (Map<String, Object>) waitStoppedAt(base, id, "s3").get("debug");
        assertEquals("step", d3.get("reason"));
        call(base, "POST", "/api/runs/" + id + "/debug", Map.of("command", "stepInto"));
        Map<String, Object> dc = (Map<String, Object>) waitStoppedAt(base, id, "c1").get("debug");
        assertEquals(1, ((Number) dc.get("depth")).intValue(), "step into enters the child agent");
        List<Object> stack = (List<Object>) dc.get("stack");
        assertEquals(2, stack.size());
        assertEquals("dbg", ((Map<String, Object>) stack.get(0)).get("automation"));
        assertEquals("s3", ((Map<String, Object>) stack.get(0)).get("stepId"), "the call stack shows where the child was called");
        call(base, "POST", "/api/runs/" + id + "/debug", Map.of("command", "stepOut"));
        waitStoppedAt(base, id, "s4");
        call(base, "POST", "/api/runs/" + id + "/debug", Map.of("command", "continue"));
        Map<String, Object> done = null;
        for (int i = 0; i < 100 && done == null; i++) { Map<String, Object> r = call(base, "GET", "/api/runs/" + id, null); if (r.get("result") != null) done = (Map<String, Object>) r.get("result"); else Thread.sleep(100); }
        assertNotNull(done);
        assertEquals("success", done.get("status"));
        assertEquals(5, ((Number) ((Map<String, Object>) done.get("outputs")).get("x")).intValue(), "the edited value was used: max(5, 3), not max(1, 3)");
        assertEquals(400, call(base, "POST", "/api/runs/" + id + "/debug", Map.of("command", "jump")).get("_status") instanceof Number n ? n.intValue() : -1,
                "commands are only accepted while stopped");
    }

    @SuppressWarnings("unchecked")
    @Test void runToHereStopsOnceAtThatStep() throws Exception {
        Path ws = Files.createTempDirectory("ooa-runto");
        int port = StudioControlRoomTest.freePort();
        new StudioServer(ws, port, Path.of("/nonexistent")).start();
        String base = "http://127.0.0.1:" + port;
        // l1 runs three times in the loop: Run to here stops before its first run only, then the run goes on to the end
        Map<String, Object> flow = (Map<String, Object>) JsonLite.parse("{\"kind\":\"TaskBot\",\"id\":\"runto\",\"name\":\"Run to here\","
                + "\"variables\":[{\"name\":\"n\",\"type\":\"Number\",\"direction\":\"output\",\"default\":0}],"
                + "\"steps\":[{\"id\":\"s1\",\"action\":\"core/log\",\"args\":{\"message\":\"start\"}},"
                + "{\"id\":\"lp\",\"action\":\"core/loop\",\"args\":{\"iterator\":\"times\",\"count\":3},\"children\":["
                + "{\"id\":\"l1\",\"action\":\"core/set\",\"args\":{\"variable\":\"n\",\"value\":\"${$n + 1}\"}}]}]}");
        Map<String, Object> started = call(base, "POST", "/api/runs", Map.of("flow", flow, "inputs", Map.of(), "debug", true, "breakpoints", List.of(), "run_to", "l1"));
        String id = (String) started.get("run_id");
        assertNotNull(id, String.valueOf(started));
        Map<String, Object> dbg = (Map<String, Object>) waitStopped(base, id).get("debug");
        assertEquals("l1", dbg.get("stepId"), "does not stop at the start, but at the chosen step");
        assertEquals("run to here", dbg.get("reason"));
        assertEquals(0, ((Number) ((Map<String, Object>) dbg.get("variables")).get("n")).intValue(), "before the step runs");
        call(base, "POST", "/api/runs/" + id + "/debug", Map.of("command", "continue"));
        Map<String, Object> done = null;
        for (int i = 0; i < 100 && done == null; i++) {
            Map<String, Object> r = call(base, "GET", "/api/runs/" + id, null);
            assertNotEquals("debugging", r.get("state"), "the one-time breakpoint is gone after it was hit");
            if (r.get("result") != null) done = (Map<String, Object>) r.get("result"); else Thread.sleep(100);
        }
        assertNotNull(done);
        assertEquals("success", done.get("status"));
        assertEquals(3, ((Number) ((Map<String, Object>) done.get("outputs")).get("n")).intValue());
    }

    /** Phase 2.12: a private variable shows as **** in Debug values, and in the events of the run. */
    @SuppressWarnings("unchecked")
    @Test void privateVariablesAreMaskedWhileDebugging() throws Exception {
        Path ws = Files.createTempDirectory("ooa-dbg-private");
        int port = StudioControlRoomTest.freePort();
        new StudioServer(ws, port, Path.of("/nonexistent")).start();
        String base = "http://127.0.0.1:" + port;
        Map<String, Object> flow = (Map<String, Object>) JsonLite.parse("{\"kind\":\"TaskBot\",\"id\":\"priv\",\"name\":\"Private\","
                + "\"variables\":[{\"name\":\"pin\",\"type\":\"String\",\"private\":true},{\"name\":\"n\",\"type\":\"Number\",\"default\":40}],"
                + "\"steps\":[{\"id\":\"s1\",\"action\":\"core/set\",\"args\":{\"variable\":\"pin\",\"value\":\"5522-hush\"}},"
                + "{\"id\":\"s2\",\"action\":\"core/set\",\"args\":{\"variable\":\"n\",\"value\":1}}]}");
        String id = (String) call(base, "POST", "/api/runs", Map.of("flow", flow, "inputs", Map.of(), "debug", true, "breakpoints", List.of("s2"))).get("run_id");
        Map<String, Object> st = waitStoppedAt(base, id, "s2");
        assertEquals("****", ((Map<String, Object>) ((Map<String, Object>) st.get("debug")).get("variables")).get("pin"));
        assertFalse(JsonLite.write(st).contains("5522-hush"), "nothing the run shows holds the value");
        // Phase 2.6: Evaluate and Watch at the pause, masked as Debug values are
        Map<String, Object> ev = call(base, "POST", "/api/runs/" + id + "/evaluate", Map.of("expressions", List.of("$n + 1", "$pin", "'x' + $pin", "$nope")));
        List<Map<String, Object>> rs = (List<Map<String, Object>>) ev.get("results");
        assertEquals(4, rs.size(), String.valueOf(ev));
        assertEquals(41, ((Number) rs.get(0).get("value")).intValue(), "the default 40, plus 1");
        assertEquals("****", rs.get(1).get("value"));
        assertEquals("****", rs.get(2).get("value"));
        assertEquals("VAR.UNDECLARED", ((Map<String, Object>) rs.get(3).get("error")).get("code"));
        assertFalse(JsonLite.write(ev).contains("5522-hush"));
        call(base, "POST", "/api/runs/" + id + "/debug", Map.of("command", "continue"));
        for (int i = 0; i < 50 && call(base, "GET", "/api/runs/" + id, null).get("result") == null; i++) Thread.sleep(100);
        Map<String, Object> late = call(base, "POST", "/api/runs/" + id + "/evaluate", Map.of("expression", "$n"));
        assertEquals("DEBUG.NOT_STOPPED", ((Map<String, Object>) late.get("error")).get("code"), "only at a pause");
    }

    /** Phase 2.5: breakpoint options: a condition, a hit count, a logpoint, switched off, and a condition that fails. */
    @SuppressWarnings("unchecked")
    @Test void breakpointOptions() throws Exception {
        Path ws = Files.createTempDirectory("ooa-dbg-bp");
        int port = StudioControlRoomTest.freePort();
        new StudioServer(ws, port, Path.of("/nonexistent")).start();
        String base = "http://127.0.0.1:" + port;
        // n goes 1..5 in the loop: l1 sets it, l2 logs, l3 does nothing
        Map<String, Object> flow = (Map<String, Object>) JsonLite.parse("{\"kind\":\"TaskBot\",\"id\":\"bps\",\"name\":\"Breakpoints\","
                + "\"variables\":[{\"name\":\"n\",\"type\":\"Number\",\"default\":0},{\"name\":\"pin\",\"type\":\"String\",\"private\":true,\"default\":\"9876-hidden\"}],"
                + "\"steps\":[{\"id\":\"lp\",\"action\":\"core/loop\",\"args\":{\"iterator\":\"times\",\"count\":5},\"children\":["
                + "{\"id\":\"l1\",\"action\":\"core/set\",\"args\":{\"variable\":\"n\",\"value\":\"${$n + 1}\"}},"
                + "{\"id\":\"l2\",\"action\":\"core/comment\",\"args\":{}},"
                + "{\"id\":\"l3\",\"action\":\"core/comment\",\"args\":{}}]},"
                + "{\"id\":\"end\",\"action\":\"core/comment\",\"args\":{}}]}");
        List<Object> bps = List.of(
                Map.of("step", "l2", "log", "n is $n$, pin $pin$"),                // a logpoint: never stops
                Map.of("step", "l3", "condition", "$n > 2", "hitCount", 2),        // stops when n is 4 (the 2nd time n > 2)
                Map.of("step", "l1", "enabled", false),                            // switched off
                Map.of("step", "end", "condition", "$nope > 1"));                   // its condition fails: stops and says why
        String id = (String) call(base, "POST", "/api/runs", Map.of("flow", flow, "inputs", Map.of(), "debug", true, "breakpoints", bps)).get("run_id");
        Map<String, Object> dbg = (Map<String, Object>) waitStopped(base, id).get("debug");
        assertEquals("l3", dbg.get("stepId"), "the switched-off l1 and the logpoint l2 did not stop: " + dbg);
        assertEquals("breakpoint", dbg.get("reason"));
        assertEquals(4, ((Number) ((Map<String, Object>) dbg.get("variables")).get("n")).intValue(), "condition and hit count");
        call(base, "POST", "/api/runs/" + id + "/debug", Map.of("command", "continue"));
        Map<String, Object> at = (Map<String, Object>) waitStoppedAt(base, id, "end").get("debug");
        assertTrue(String.valueOf(at.get("reason")).startsWith("breakpoint condition failed"), String.valueOf(at.get("reason")));
        call(base, "POST", "/api/runs/" + id + "/debug", Map.of("command", "continue"));
        Map<String, Object> r = null;
        for (int i = 0; i < 100 && (r == null || r.get("result") == null); i++) { r = call(base, "GET", "/api/runs/" + id, null); if (r.get("result") == null) Thread.sleep(100); }
        String log = JsonLite.write(r.get("events"));
        assertTrue(log.contains("n is 1, pin ****"), "the logpoint wrote with the value filled in and the private one masked: " + log);
        assertTrue(log.contains("n is 5, pin ****"));
        assertFalse(log.contains("9876-hidden"));
    }

    @SuppressWarnings("unchecked")
    @Test void debugSettingsBreakOnFailureAndSlowStep() throws Exception {
        Path ws = Files.createTempDirectory("ooa-dbg-settings");
        int port = StudioControlRoomTest.freePort();
        new StudioServer(ws, port, Path.of("/nonexistent")).start();
        String base = "http://127.0.0.1:" + port;
        // boom fails inside a Try; its Catch then handles the error, so the run still succeeds
        Map<String, Object> flow = (Map<String, Object>) JsonLite.parse("{\"kind\":\"TaskBot\",\"id\":\"bof\",\"name\":\"Break on failure\","
                + "\"variables\":[{\"name\":\"pin\",\"type\":\"String\",\"private\":true,\"default\":\"5555-hidden\"},{\"name\":\"err\",\"type\":\"Dictionary\"}],"
                + "\"steps\":[{\"id\":\"try\",\"action\":\"core/try\",\"children\":[{\"id\":\"boom\",\"action\":\"core/throw\",\"args\":{\"code\":\"X.BAD\",\"message\":\"pin $pin$ refused\"}}],"
                + "\"catch\":[{\"as\":\"err\",\"children\":[{\"id\":\"handled\",\"action\":\"core/comment\",\"args\":{}}]}]},"
                + "{\"id\":\"end\",\"action\":\"core/comment\",\"args\":{}}]}");
        String id = (String) call(base, "POST", "/api/runs", Map.of("flow", flow, "inputs", Map.of(), "debug", true, "break_on_failure", true)).get("run_id");
        Map<String, Object> dbg = (Map<String, Object>) waitStoppedAt(base, id, "boom").get("debug");
        assertTrue(String.valueOf(dbg.get("reason")).startsWith("step failed: X.BAD"), String.valueOf(dbg.get("reason")));
        Map<String, Object> err = (Map<String, Object>) dbg.get("error");
        assertEquals("X.BAD", err.get("code"));
        assertFalse(JsonLite.write(dbg).contains("5555-hidden"), "the error is masked: " + dbg);
        call(base, "POST", "/api/runs/" + id + "/debug", Map.of("command", "continue"));
        Map<String, Object> r = finished(base, id);
        assertEquals("success", ((Map<String, Object>) r.get("result")).get("status"), "Continue let the Catch handle it: " + r);
        assertTrue(JsonLite.write(r.get("events")).contains("\"handled\""));

        // slow step: waits before each step of a debug run, and only there
        Map<String, Object> two = (Map<String, Object>) JsonLite.parse("{\"kind\":\"TaskBot\",\"id\":\"slow\",\"name\":\"Slow\",\"steps\":["
                + "{\"id\":\"a\",\"action\":\"core/comment\",\"args\":{}},{\"id\":\"b\",\"action\":\"core/comment\",\"args\":{}}]}");
        String slow = (String) call(base, "POST", "/api/runs", Map.of("flow", two, "inputs", Map.of(), "debug", true, "step_delay_ms", 500)).get("run_id");
        long ms = ((Number) ((Map<String, Object>) finished(base, slow).get("result")).get("durationMs")).longValue();
        assertTrue(ms >= 900, "two steps, half a second before each: " + ms);
        String plain = (String) call(base, "POST", "/api/runs", Map.of("flow", two, "inputs", Map.of(), "step_delay_ms", 500)).get("run_id");
        long fast = ((Number) ((Map<String, Object>) finished(base, plain).get("result")).get("durationMs")).longValue();
        assertTrue(fast < 900, "an ordinary run ignores it: " + fast);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> finished(String base, String id) throws Exception {
        Map<String, Object> r = null;
        for (int i = 0; i < 100 && (r == null || r.get("result") == null); i++) { r = call(base, "GET", "/api/runs/" + id, null); if (r.get("result") == null) Thread.sleep(100); }
        return r;
    }

    @SuppressWarnings("unchecked")
    @Test void modelConnectionsKeepKeysOutOfFiles() throws Exception {
        Path ws = Files.createTempDirectory("ooa-conn");
        int port = StudioControlRoomTest.freePort();
        new StudioServer(ws, port, Path.of("/nonexistent")).start();
        String base = "http://127.0.0.1:" + port;
        Map<String, Object> bad = call(base, "PUT", "/api/model-connections", Map.of("connections", List.of(Map.of("name", "gpt", "provider", "openai", "model", "x", "api_key", "sk-123"))));
        assertEquals("AI.KEY_IN_FILE", ((Map<String, Object>) bad.get("error")).get("code"), "plain keys are refused");
        assertFalse(Files.exists(ws.resolve("model-connections.json")));
        Map<String, Object> ok = call(base, "PUT", "/api/model-connections", Map.of("default", "local", "connections", List.of(
                Map.of("name", "gpt", "provider", "openai", "model", "gpt-4o-mini", "api_key_env", "OOA_TEST_NO_SUCH_KEY"),
                Map.of("name", "local", "provider", "openai_compatible", "model", "llama", "base_url", "http://127.0.0.1:1/v1"))));
        assertEquals("local", ok.get("default"));
        assertEquals(2, ((List<Object>) call(base, "GET", "/api/model-connections", null).get("connections")).size());
        assertEquals("AI.BAD_PROVIDER", ((Map<String, Object>) call(base, "PUT", "/api/model-connections", Map.of("connections", List.of(Map.of("name", "z", "provider", "nope")))).get("error")).get("code"));
        // saved connector connections are their own list (connections.json), not the model connections
        assertEquals(List.of(), call(base, "GET", "/api/connections", null).get("connections"));
        assertEquals(Boolean.TRUE, call(base, "PUT", "/api/connections/ServiceNow%20prod", Map.of("package", "ooa.servicenow",
                "values", Map.of("instance_url", "https://acme.service-now.com"), "credentials", Map.of("password", "itsm/servicenow/password"))).get("ok"));
        List<Map<String, Object>> saved = (List<Map<String, Object>>) call(base, "GET", "/api/connections", null).get("connections");
        assertEquals(1, saved.size());
        assertEquals("ServiceNow prod", saved.get(0).get("name"));
        assertEquals("ooa.servicenow", saved.get(0).get("package"));
        assertEquals(2, ((List<Object>) call(base, "GET", "/api/model-connections", null).get("connections")).size(), "model connections unchanged");
        // An action using a connection whose key variable is missing explains what to do.
        Map<String, Object> flow = (Map<String, Object>) JsonLite.parse("{\"kind\":\"TaskBot\",\"id\":\"ai\",\"name\":\"AI\",\"variables\":[{\"name\":\"t\",\"type\":\"String\",\"direction\":\"output\"}],"
                + "\"steps\":[{\"id\":\"p\",\"action\":\"ooa.genai/prompt\",\"args\":{\"prompt\":\"hi\",\"connection\":\"gpt\"},\"out\":{\"text\":\"t\"}}]}");
        Map<String, Object> run = call(base, "POST", "/api/run", Map.of("flow", flow, "inputs", Map.of()));
        Map<String, Object> err = (Map<String, Object>) ((Map<String, Object>) run.get("result")).get("error");
        assertEquals("AI.NO_KEY", err.get("code"), String.valueOf(err));
        Map<String, Object> asst = call(base, "POST", "/api/assistant/build", Map.of("prompt", "read a file", "connection", "nope"));
        assertEquals("AI.NO_CONNECTION", ((Map<String, Object>) asst.get("error")).get("code"), String.valueOf(asst));
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> waitStopped(String base, String id) throws Exception {
        for (int i = 0; i < 100; i++) {
            Map<String, Object> r = call(base, "GET", "/api/runs/" + id, null);
            if ("debugging".equals(r.get("state"))) return r;
            Thread.sleep(100);
        }
        throw new AssertionError("run did not stop");
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> waitStoppedAt(String base, String id, String step) throws Exception {
        for (int i = 0; i < 100; i++) {
            Map<String, Object> r = call(base, "GET", "/api/runs/" + id, null);
            if ("debugging".equals(r.get("state")) && step.equals(((Map<String, Object>) r.get("debug")).get("stepId"))) return r;
            Thread.sleep(100);
        }
        throw new AssertionError("run did not stop at " + step);
    }
}
