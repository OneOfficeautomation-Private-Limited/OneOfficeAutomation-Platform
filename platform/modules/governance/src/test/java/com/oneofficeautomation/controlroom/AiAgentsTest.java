package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.modules.governance.AiAgents;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Monitor > AI agents (Phase 4.13): the AI agent step index is kept at check-in and filled for live versions that have
 * none, so the page never reads agent files; the page's figures (runs, success rate, AI calls, tokens, cost per currency,
 * feedback, last run, findings) and each step's come from the runs, AI calls and feedback of the period.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AiAgentsTest {
    static final String REPLY = "Fin/Reply.flow.json", PLAIN = "Fin/Plain.flow.json", OTHER = "Hr/Screen.flow.json";
    Db db; ControlRoom cr; ControlRoom.User admin, bob; AiAgents ai;

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-ai-agents");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        bob = RepositoryLifecycleTest.person(cr, admin, "bob", "bot_creator");
        ai = cr.modules.service(AiAgents.class);
        cr.platform.saveModelConnection(admin, Map.of("name", "priced", "provider", "openai_compatible", "model", "m1", "base_url", "http://127.0.0.1:9/v1",
                "currency", "EUR", "price_in_per_1k", 0.01, "price_out_per_1k", 0.02), null);
        cr.checkin(admin, REPLY, flow("reply", "Reply to customers",
                "[{\"id\":\"s1\",\"action\":\"core/log\",\"args\":{\"message\":\"start\"}},"
                + "{\"id\":\"s2\",\"action\":\"ooa.ai_agent/run\",\"args\":{\"goal\":\"Answer the e-mail\",\"connection\":\"priced\",\"tools\":[\"lookup_order\",\"refund\"],\"outside_tools\":[\"crm\"],"
                + "\"sensitive_tools\":[\"refund\"],\"max_steps\":12,\"max_tokens_total\":40000}},"
                + "{\"id\":\"b1\",\"action\":\"core/if\",\"args\":{\"condition\":\"true\"},\"children\":[{\"id\":\"s3\",\"action\":\"ooa.ai_agent/run\",\"args\":{\"goal\":\"Summarise\"}}]}]"), "v1", true, null);
        cr.checkin(admin, PLAIN, flow("plain", "No AI", "[{\"id\":\"s1\",\"action\":\"core/log\",\"args\":{\"message\":\"hi\"}}]"), "v1", true, null);
        cr.checkin(admin, OTHER, flow("screen", "Screen CVs", "[{\"id\":\"a1\",\"action\":\"ooa.ai_agent/run\",\"args\":{\"goal\":\"Screen\",\"connection\":\"priced\"}}]"), "v1", true, null);
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    @SuppressWarnings("unchecked")
    static Map<String, Object> flow(String id, String name, String steps) {
        return (Map<String, Object>) JsonLite.parse("{\"kind\":\"TaskBot\",\"id\":\"" + id + "\",\"name\":\"" + name + "\",\"steps\":" + steps + "}");
    }

    @Test @Order(1) void theIndexIsKeptAtCheckInAndFilledForLiveVersionsWithNone() {
        List<Map<String, Object>> steps = db.query("SELECT step_id, connection, tools, sensitive_tools, max_steps, max_tokens_total FROM ai_agent_steps WHERE path = ? ORDER BY step_id", REPLY);
        assertEquals(List.of("s2", "s3"), steps.stream().map(s -> s.get("step_id")).toList(), "the AI agent steps, also inside a block");
        assertEquals("priced", steps.get(0).get("connection"));
        assertEquals(3, ((Number) steps.get(0).get("tools")).intValue(), "two toolkit tools and one outside tool");
        assertEquals(1, ((Number) steps.get(0).get("sensitive_tools")).intValue());
        assertEquals(12, ((Number) steps.get(0).get("max_steps")).intValue());
        assertEquals(0, ((Number) db.one("SELECT ai_steps FROM ai_agent_versions WHERE path = ?", PLAIN).get("ai_steps")).intValue(), "looked at, with no AI agent step");
        // a live version with nothing kept (checked in before this release): filled at start, once
        db.update("DELETE FROM ai_agent_steps WHERE path = ?", REPLY);
        db.update("DELETE FROM ai_agent_versions WHERE path = ?", REPLY);
        assertEquals(1, ai.fillLive());
        assertEquals(2L, ((Number) db.one("SELECT COUNT(*) AS n FROM ai_agent_steps WHERE path = ?", REPLY).get("n")).longValue());
        assertEquals(0, ai.fillLive(), "nothing left to look at");
        // end-to-end test: a moved agent keeps what was read of it, so it stays on the page
        cr.folders.renameHooks.agentMoved(REPLY, "Moved/There.flow.json");
        assertEquals(2L, ((Number) db.one("SELECT COUNT(*) AS n FROM ai_agent_steps WHERE path = ?", "Moved/There.flow.json").get("n")).longValue());
        cr.folders.renameHooks.agentMoved("Moved/There.flow.json", REPLY);
        assertEquals(2L, ((Number) db.one("SELECT COUNT(*) AS n FROM ai_agent_steps WHERE path = ?", REPLY).get("n")).longValue());
        assertEquals(0, ai.fillLive());
    }

    @Test @Order(2) @SuppressWarnings("unchecked") void thePageShowsEachLiveAiAgentWithItsFiguresAndEachStepsWithTheLatestComments() {
        Instant t = Instant.now().minus(Duration.ofDays(2));
        run("r1", "success", null, t); run("r2", "success", null, t.plusSeconds(10)); run("r3", "success", null, t.plusSeconds(20));
        run("r4", "failed", "{\"code\":\"AI.CALL_LIMIT\",\"message\":\"too many\",\"stepId\":\"s2\"}", t.plusSeconds(30));
        run("r_old", "failed", "{\"code\":\"X\",\"stepId\":\"s2\"}", Instant.now().minus(Duration.ofDays(40)));   // before the period
        call("c1", "r1", "s2", null, 100, 20, 0.5, t); call("c2", "r2", "s2", null, 50, 10, 0.25, t); call("c3", "r4", "s2", null, 10, 0, 0.1, t.plusSeconds(30));
        call("c4", "r1", "t1", "r1.s2.tool-1", 5, 5, 0.05, t);   // a tool run's call: the agent's, not the step's
        feedback("f1", "agent_step", 1, null, "r1", "s2", t); feedback("f2", "agent_step", 1, null, "r2", "s2", t);
        feedback("f3", "agent_step", -1, "Promised a refund it may not give", "r4", "s2", t.plusSeconds(40));

        Map<String, Object> o = ai.overview(admin, Map.of());
        assertEquals(30, o.get("days"));
        List<Map<String, Object>> agents = (List<Map<String, Object>>) o.get("agents");
        assertEquals(List.of(REPLY, OTHER), agents.stream().map(a -> a.get("path")).toList(), "live agents with AI agent steps only");
        Map<String, Object> a = agents.get(0);
        assertEquals("Fin", a.get("folder"));
        assertEquals(List.of("s2", "s3"), a.get("steps"));
        assertEquals(List.of("priced", ""), a.get("connections"), "the second step uses the default model");
        assertEquals(4L, a.get("runs"));
        assertEquals(0.75, a.get("success_rate"));
        assertEquals(4L, a.get("ai_calls"));
        assertEquals(165L, a.get("input_tokens"));
        assertEquals(35L, a.get("output_tokens"));
        assertEquals(Map.of("EUR", 0.9), a.get("cost"));
        assertEquals(Map.of("up", 2L, "down", 1L), a.get("feedback"));
        assertEquals("r4", ((Map<String, Object>) a.get("last_run")).get("id"));
        assertNotNull(a.get("findings"), "the live version's code analysis");

        Map<String, Object> d = ai.agent(admin, REPLY, Map.of());
        Map<String, Object> s2 = ((List<Map<String, Object>>) d.get("step_details")).get(0);
        assertEquals("s2", s2.get("step_id"));
        assertEquals(3L, s2.get("ai_calls"), "its own calls, not the tool run's");
        assertEquals(3L, s2.get("runs"));
        assertEquals(1L, s2.get("failed"));
        assertEquals(0.667, s2.get("success_rate"));
        assertEquals(Map.of("EUR", 0.85), s2.get("cost"));
        assertEquals(Map.of("up", 2L, "down", 1L), s2.get("feedback"));
        assertEquals(3, ((Number) s2.get("tools")).intValue());
        List<Map<String, Object>> comments = (List<Map<String, Object>>) d.get("comments");
        assertEquals(1, comments.size());
        assertEquals("Promised a refund it may not give", comments.get(0).get("comment"));
        assertEquals(-1, comments.get(0).get("rating"));

        // a period with nothing in it shows zeros
        assertEquals(0L, ((List<Map<String, Object>>) ai.overview(admin, Map.of("days", "1")).get("agents")).get(0).get("runs"));
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> ai.overview(admin, Map.of("days", "0"))).code());
    }

    @Test @Order(3) void itNeedsTheAuditPermissionAndShowsOnlyAgentsThePersonMaySee() {
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> ai.overview(bob, Map.of())).code(), "builders do not see it");
        cr.folders.setPermissions(admin, "Hr", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
        try {
            cr.platform.saveRole(admin, "ai_auditor", "Reviews AI use", List.of("audit.view", "repo.view", "runs.view"), null);
            ControlRoom.User auditor = RepositoryLifecycleTest.person(cr, admin, "aud", "ai_auditor");
            @SuppressWarnings("unchecked") List<Map<String, Object>> seen = (List<Map<String, Object>>) ai.overview(auditor, Map.of()).get("agents");
            assertFalse(seen.stream().anyMatch(a -> OTHER.equals(a.get("path"))), "not an agent in a folder they may not see");
            assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> ai.agent(auditor, OTHER, Map.of())).code());
        } finally { cr.folders.setPermissions(admin, "Hr", List.of(), null); }
        assertEquals("CR.NOT_FOUND", assertThrows(OoaException.class, () -> ai.agent(admin, PLAIN, Map.of())).code(), "not an AI agent");
    }

    /**
     * Monitor review AG8/AG11: search, sort, a page with the total and CSV; a step's figures count the live version's
     * runs that ended, and the comments are those of the period.
     */
    @Test @Order(4) @SuppressWarnings("unchecked") void theListSearchesSortsAndExportsAndStepsCountTheLiveVersionsEndedRuns() {
        Instant t = Instant.now().minus(Duration.ofDays(1));
        run("r5", "running", null, t);   // not ended: not one of the step's runs
        call("c5", "r5", "s2", null, 10, 0, 0.1, t);
        db.update("INSERT INTO runs (id, bot_path, version, device_id, status, requested_by, source, created, finished, error, cancel_requested, pause_requested) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                "r6", REPLY, 0, "dev_x", "failed", "admin", "manual", t, t.plusSeconds(5), "{\"code\":\"X\",\"stepId\":\"s2\"}", false, false);   // an older version
        call("c6", "r6", "s2", null, 10, 0, 0.1, t);
        feedback("f_old", "agent_step", -1, "An old comment", "r_old", "s2", Instant.now().minus(Duration.ofDays(40)));
        Map<String, Object> d = ai.agent(admin, REPLY, Map.of());
        Map<String, Object> s2 = ((List<Map<String, Object>>) d.get("step_details")).get(0);
        assertEquals(3L, s2.get("runs"), "the running run and the older version's run are not counted");
        assertEquals(1L, s2.get("failed"), "the older version's failure is not counted");
        assertEquals(4L, s2.get("ai_calls"), "the running run's call is the live version's");
        assertEquals(1, d.get("steps_version"));
        assertFalse(((List<Map<String, Object>>) d.get("comments")).stream().anyMatch(c -> "An old comment".equals(c.get("comment"))), "comments of the period only");

        Map<String, Object> o = ai.overview(admin, Map.of("q", "screen"));
        assertEquals(1, o.get("total"));
        assertEquals(OTHER, ((List<Map<String, Object>>) o.get("agents")).get(0).get("path"));
        o = ai.overview(admin, Map.of("sort", "-ai_calls", "limit", "1"));
        assertEquals(2, o.get("total"));
        assertEquals(REPLY, ((List<Map<String, Object>>) o.get("agents")).get(0).get("path"));
        assertEquals(2L, ((Map<String, Object>) o.get("sums")).get("agents"), "the sums cover every agent that matches, not the page");
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> ai.overview(admin, Map.of("sort", "odd"))).code());
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> ai.csv(bob, Map.of(), null)).code());
        String csv = ai.csv(admin, Map.of(), null);
        assertTrue(csv.startsWith("agent,path,folder") && csv.contains("Reply to customers"), csv);
    }

    void run(String id, String status, String error, Instant created) {
        db.update("INSERT INTO runs (id, bot_path, version, device_id, status, requested_by, source, created, finished, error, cancel_requested, pause_requested) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                id, REPLY, 1, "dev_x", status, "admin", "manual", created, created.plusSeconds(5), error, false, false);
    }

    void call(String id, String runId, String step, String subRun, int in, int out, double cost, Instant ts) {
        db.update("INSERT INTO ai_calls (id, run_id, bot_path, ts, purpose, connection, input_tokens, output_tokens, cost, currency, step_id, sub_run_id) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                id, runId, REPLY, ts, "ai_agent", "priced", in, out, cost, "EUR", step, subRun);
    }

    void feedback(String id, String kind, int rating, String comment, String runId, String step, Instant ts) {
        db.update("INSERT INTO ai_feedback (id, ts, username, kind, rating, comment_text, ref, run_id, bot_path, step_id) VALUES (?,?,?,?,?,?,?,?,?,?)",
                id, ts, "admin", kind, rating, comment, kind + ":" + runId + ":" + step, runId, REPLY, step);
    }
}
