package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Monitor review (22 Dec 2026), AI governance: folder access on every figure and list (AG1), the server CSV export with
 * audit.export (AG2), logged prompts behind their own permission with their own retention (AG3), masking counted only
 * when something was masked (AG4), the currency kept with each call (AG5), the paged calls list and an "other" row (AG6),
 * each call's outcome (AG7), approvals AI steps asked for (AG10) and the budget panel (AG9).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MonitorReviewAiGovernanceTest {
    Db db; ControlRoom cr; ControlRoom.User admin, auditor, exporter;
    final Instant now = Instant.now();

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-mr-ai-gov");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        cr.platform.saveRole(admin, "ai_auditor", "Reviews AI use", List.of("audit.view"), null);
        cr.platform.saveRole(admin, "ai_exporter", "Exports AI use", List.of("audit.view", "audit.export"), null);
        auditor = RepositoryLifecycleTest.person(cr, admin, "rita", "ai_auditor");
        exporter = RepositoryLifecycleTest.person(cr, admin, "eric", "ai_exporter");
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    @BeforeEach void clean() { db.update("DELETE FROM ai_calls"); }

    void call(String id, String runId, String bot, String user, Instant ts) {
        db.update("INSERT INTO ai_calls (id, run_id, bot_path, requested_by, ts, purpose, provider, model, input_tokens, output_tokens, outcome) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                id, runId, bot, user, ts, "prompt", "openai", "m1", 10, 5, "success");
    }

    static Map<String, Object> run(String id, String bot) {
        Map<String, Object> r = new HashMap<>();
        r.put("id", id); r.put("bot_path", bot); r.put("requested_by", "admin");
        return r;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> totals(Map<String, Object> o) { return (Map<String, Object>) o.get("totals"); }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> list(Object o) { return (List<Map<String, Object>>) o; }

    // ---------------------------------------------------------------- AG1

    @Test void aFolderLimitedAuditorSeesOnlyTheirFoldersAndNoCallsOutsideRuns() {
        call("ai_f1", "r1", "Fin/Pay.flow.json", "admin", now.minusSeconds(60));
        call("ai_f2", "r2", "Ops/Move.flow.json", "admin", now.minusSeconds(50));
        call("ai_f3", null, "Document Automation", "service:docflow", now.minusSeconds(40));
        cr.folders.setPermissions(admin, "Fin", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
        try {
            Map<String, Object> mine = cr.platform.governance.overview(auditor, Map.of());
            assertEquals(1L, ((Number) totals(mine).get("calls")).longValue(), "only the Ops call: not Fin, not the gateway's");
            assertEquals(List.of("Ops/Move.flow.json"), list(mine.get("by_agent")).stream().map(a -> a.get("bot_path")).toList());
            assertEquals(List.of("ai_f2"), list(mine.get("recent")).stream().map(c -> c.get("id")).toList());
            assertEquals(false, mine.get("all_folders"));
            assertNull(mine.get("budget"), "the organisation's budgets are for people who see every folder");
            assertEquals(1L, ((Number) cr.platform.governance.calls(auditor, Map.of()).get("total")).longValue());
            assertEquals(3L, ((Number) totals(cr.platform.governance.overview(admin, Map.of())).get("calls")).longValue(), "administrators see every call");
        } finally { cr.folders.setPermissions(admin, "Fin", List.of(), null); }
        assertEquals(3L, ((Number) totals(cr.platform.governance.overview(auditor, Map.of())).get("calls")).longValue(), "with no folder limits, everything");
    }

    // ---------------------------------------------------------------- AG2

    @Test void theExportIsMadeOnTheServerForTheWholePeriodWithItsOwnPermission() {
        for (int i = 0; i < 260; i++) call(String.format("ai_e%03d", i), "r" + i, "Ops/Move.flow.json", "admin", now.minusSeconds(600 + i));
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> cr.platform.governance.csv(auditor, Map.of(), null)).code());
        String csv = cr.platform.governance.csv(exporter, Map.of(), null);
        String[] lines = csv.split("\r\n");
        assertTrue(lines[0].startsWith("time,agent,user,purpose,provider,model,connection,outcome"), lines[0]);
        assertEquals(261, lines.length, "every call of the period, not the first page");
        Map<String, Object> rec = list(cr.auditSearch(admin, Map.of("action", "ai.calls_export", "limit", "1")).get("records")).get(0);
        assertEquals("eric", rec.get("actor"));
        assertTrue(String.valueOf(rec.get("details")).contains("\"records\":260"), String.valueOf(rec.get("details")));
    }

    // ---------------------------------------------------------------- AG3

    @Test void loggedPromptsNeedTheirOwnPermissionAndAreRemovedInTime() throws Exception {
        assertEquals(30, cr.platform.intSetting("ai_content_retention_days"), "kept 30 days unless changed");
        assertTrue(Rbac.ADMIN_ONLY.contains("ai_prompts.view"));
        assertFalse(cr.can(auditor, "ai_prompts.view"), "audit.view alone does not give it");
        cr.platform.updateSettings(admin, Map.of("ai_log_content", 1), null);
        try {
            cr.platform.recordAiCalls(run("r_c", "Ops/Move.flow.json"), List.of(Map.of("ts", now.toString(), "purpose", "prompt", "provider", "openai", "model", "m1",
                    "content", Map.of("prompt", "Hi <PERSON_1>", "answer", "Hello"))));
            String id = (String) db.one("SELECT id FROM ai_calls WHERE run_id = 'r_c'").get("id");
            Map<String, Object> o = cr.platform.governance.overview(admin, Map.of());
            @SuppressWarnings("unchecked") Map<String, Object> logging = (Map<String, Object>) o.get("logging");
            assertEquals(true, logging.get("full"));
            assertEquals(30, logging.get("content_days"));
            assertEquals(true, list(cr.platform.governance.calls(admin, Map.of()).get("calls")).get(0).get("has_content"));
            assertFalse(list(cr.platform.governance.calls(auditor, Map.of()).get("calls")).get(0).containsKey("has_content"));
            assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> cr.platform.governance.content(auditor, id, null)).code());
            @SuppressWarnings("unchecked") Map<String, Object> content = (Map<String, Object>) cr.platform.governance.content(admin, id, null).get("content");
            assertEquals("Hello", content.get("answer"));
            assertEquals("ai_call", list(cr.auditSearch(admin, Map.of("action", "ai.content_view", "limit", "1")).get("records")).get(0).get("object_type"));

            // older than the content's own retention: removed, the call's record kept
            Path f = cr.dataDir.resolve("ai-content").resolve(id + ".json");
            Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.from(now.minus(Duration.ofDays(31))));
            assertEquals(1, cr.platform.governance.purgeContent());
            assertFalse(Files.exists(f));
            assertNotNull(db.one("SELECT id FROM ai_calls WHERE id = ?", id));

            // removed with its run
            db.update("INSERT INTO runs (id, bot_path, version, device_id, status, requested_by, source, created, finished, cancel_requested, pause_requested) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    "r_old", "Ops/Move.flow.json", 1, "dev_x", "success", "admin", "manual", now.minus(Duration.ofDays(20)), now.minus(Duration.ofDays(20)), false, false);
            cr.platform.recordAiCalls(run("r_old", "Ops/Move.flow.json"), List.of(Map.of("ts", now.toString(), "content", Map.of("prompt", "p"))));
            String oldId = (String) db.one("SELECT id FROM ai_calls WHERE run_id = 'r_old'").get("id");
            assertTrue(Files.exists(cr.dataDir.resolve("ai-content").resolve(oldId + ".json")));
            cr.platform.purge(10, 0, "admin", null);
            assertFalse(Files.exists(cr.dataDir.resolve("ai-content").resolve(oldId + ".json")), "the prompt goes with its run");
        } finally { cr.platform.updateSettings(admin, Map.of("ai_log_content", 0), null); }
    }

    // ---------------------------------------------------------------- AG4

    @Test void onlyCallsWithSomethingMaskedAreCounted() {
        Map<String, Object> r = run("r_m", "Ops/Move.flow.json");
        Map<String, Object> kinds = new LinkedHashMap<>();
        kinds.put("email", 2); kinds.put("name", 1);
        cr.platform.recordAiCalls(r, List.of(Map.of("ts", now.toString(), "masked", Map.of()), Map.of("ts", now.toString(), "masked", kinds)));
        assertEquals(1L, ((Number) db.one("SELECT COUNT(*) AS n FROM ai_calls WHERE masked IS NULL").get("n")).longValue(), "nothing masked is kept as no value");
        Map<String, Object> o = cr.platform.governance.overview(admin, Map.of());
        assertEquals(1L, ((Number) totals(o).get("masked_calls")).longValue());
        @SuppressWarnings("unchecked") Map<String, Object> g = (Map<String, Object>) o.get("guardrails");
        assertEquals(Map.of("email", 2L, "name", 1L), g.get("masked_by_kind"));
        assertTrue(cr.platform.governance.csv(admin, Map.of(), null).contains("\"Email 2, Name 1\""));
        assertEquals("Email 2, Name 1", AiGovernance.maskedWords(kinds));
        assertEquals("Person", AiGovernance.maskedWords(List.of("PERSON")), "the older form, a list of kinds");
    }

    // ---------------------------------------------------------------- AG5

    @Test void eachCallKeepsItsCurrencyWhenTheConnectionChangesOrGoes() {
        Map<String, Object> eur = new LinkedHashMap<>(Map.of("name", "cur_eur", "provider", "openai", "model", "m1"));
        eur.put("price_in_per_1k", "1"); eur.put("price_out_per_1k", "0"); eur.put("currency", "EUR");
        cr.platform.saveModelConnection(admin, eur, null);
        Map<String, Object> r = run("r_cur", "Ops/Move.flow.json");
        cr.platform.recordAiCalls(r, List.of(Map.of("ts", now.toString(), "connection", "cur_eur", "input_tokens", 1000, "output_tokens", 0)));
        db.update("UPDATE model_connections SET currency = 'USD' WHERE name = 'cur_eur'");
        cr.platform.recordAiCalls(r, List.of(Map.of("ts", now.toString(), "connection", "cur_eur", "input_tokens", 2000, "output_tokens", 0)));
        db.update("DELETE FROM model_connections WHERE name = 'cur_eur'");
        Map<String, Object> o = cr.platform.governance.overview(admin, Map.of());
        assertEquals(Map.of("EUR", 1.0, "USD", 2.0), totals(o).get("cost"), "history is not relabelled and a deleted connection keeps its currency");
        // a call whose currency is not known is kept apart, never added to another currency
        db.update("INSERT INTO ai_calls (id, run_id, bot_path, ts, cost) VALUES (?,?,?,?,?)", "ai_unknown", "r_cur", "Ops/Move.flow.json", now, 3.5);
        assertEquals(Map.of("EUR", 1.0, "USD", 2.0, "", 3.5), totals(cr.platform.governance.overview(admin, Map.of())).get("cost"));
    }

    // ---------------------------------------------------------------- AG6

    @Test void callsArePagedOnTheServerAndAgentsBeyondTwentyAreOneRow() {
        for (int i = 0; i < 250; i++) call(String.format("ai_p%03d", i), "r" + i, "Ag/A" + (i % 25) + ".flow.json", "u" + (i % 3), now.minusSeconds(1000 - i));
        Map<String, Object> page = cr.platform.governance.calls(admin, Map.of("limit", "100", "offset", "200"));
        assertEquals(250L, ((Number) page.get("total")).longValue());
        assertEquals(50, list(page.get("calls")).size(), "the last page, beyond the 200 the page used to stop at");
        assertEquals("ai_p049", list(page.get("calls")).get(0).get("id"), "newest first");
        assertEquals(10L, ((Number) cr.platform.governance.calls(admin, Map.of("agent", "Ag/A3.flow.json")).get("total")).longValue());
        assertEquals(84L, ((Number) cr.platform.governance.calls(admin, Map.of("user", "u0")).get("total")).longValue());
        assertEquals(10L, ((Number) cr.platform.governance.calls(admin, Map.of("q", "a3.flow")).get("total")).longValue());
        assertEquals("ai_p000", list(cr.platform.governance.calls(admin, Map.of("sort", "ts", "limit", "1")).get("calls")).get(0).get("id"));
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> cr.platform.governance.calls(admin, Map.of("sort", "nonsense"))).code());
        List<Map<String, Object>> byAgent = list(cr.platform.governance.overview(admin, Map.of()).get("by_agent"));
        assertEquals(21, byAgent.size());
        Map<String, Object> other = byAgent.get(20);
        assertEquals(true, other.get("other"));
        assertEquals(5, other.get("count"));
        assertEquals(50L, other.get("calls"));
    }

    // ---------------------------------------------------------------- AG7

    @Test void eachCallSaysHowItEnded() {
        Map<String, Object> r = run("r_o", "Ops/Move.flow.json");
        cr.platform.recordAiCalls(r, List.of(
                Map.of("ts", now.toString(), "provider", "openai", "model", "m1", "outcome", "failed", "error_code", "AI.TIMEOUT", "attempt", 1),
                Map.of("ts", now.toString(), "provider", "openai", "model", "m1", "outcome", "success", "attempt", 2),
                Map.of("ts", now.toString(), "provider", "openai", "model", "m1", "outcome", "blocked", "error_code", "AI.BUDGET_REACHED", "attempt", 1),
                Map.of("ts", now.toString(), "provider", "openai", "model", "m1")));
        Map<String, Object> row = db.one("SELECT outcome, error_code, attempt FROM ai_calls WHERE error_code = 'AI.TIMEOUT'");
        assertEquals("failed", row.get("outcome"));
        assertEquals(1, ((Number) row.get("attempt")).intValue());
        Map<String, Object> o = cr.platform.governance.overview(admin, Map.of());
        Map<String, Object> m = list(o.get("by_model")).get(0);
        assertEquals(4L, m.get("calls"));
        assertEquals(2L, m.get("success"), "a call that says nothing ended well (runners before this release)");
        assertEquals(1L, m.get("failed"));
        assertEquals(1L, m.get("blocked"));
        assertEquals(0.25, m.get("error_rate"));
        @SuppressWarnings("unchecked") Map<String, Object> g = (Map<String, Object>) o.get("guardrails");
        assertEquals(1L, g.get("blocked_calls"));
        assertEquals(2L, ((Number) cr.platform.governance.calls(admin, Map.of("outcome", "failed,blocked")).get("total")).longValue());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> cr.platform.governance.calls(admin, Map.of("outcome", "odd"))).code());
    }

    // ---------------------------------------------------------------- AG10

    @Test @SuppressWarnings("unchecked") void approvalsAiStepsAskedAreCountedInThePeriodAndTheFolders() {
        db.update("DELETE FROM human_tasks");
        Map<String, Object> fin = run("r_ap1", "Fin/Pay.flow.json"), ops = run("r_ap2", "Ops/Move.flow.json");
        java.util.function.BiFunction<Map<String, Object>, String, String> ask = (r, tool) -> (String) cr.runWaits.createTask(r, Map.of("kind", "approval",
                "title", "AI agent: allow " + tool + "?", "assignee", "user:admin", "data", Map.of("tool", tool)), "agent:" + r.get("id") + " for admin").get("task_id");
        String a1 = ask.apply(fin, "mcp:pay"), a2 = ask.apply(ops, "mcp:move"), a3 = ask.apply(ops, "mcp:delete");
        ask.apply(ops, "mcp:wait");   // not answered
        cr.tasks.complete(admin, a1, "rejected", null, "No", null);
        cr.tasks.complete(admin, a2, "rejected", null, null, null);
        cr.tasks.complete(admin, a3, "approved", null, null, null);
        // not an AI step's approval: a Create task step's approval, and a form
        cr.runWaits.createTask(ops, Map.of("kind", "approval", "title", "Approve invoice 7", "assignee", "user:admin", "data", Map.of("tool", "x")), "agent:r for admin");
        cr.runWaits.createTask(ops, Map.of("kind", "approval", "title", "AI agent: allow nothing?", "assignee", "user:admin"), "agent:r for admin");
        // asked before the period
        String old = ask.apply(ops, "mcp:old");
        db.update("UPDATE human_tasks SET created = ? WHERE id = ?", now.minus(Duration.ofDays(40)), old);

        Map<String, Object> all = (Map<String, Object>) ((Map<String, Object>) cr.platform.governance.overview(admin, Map.of()).get("guardrails")).get("approvals");
        assertEquals(4L, all.get("asked"));
        assertEquals(1L, all.get("approved"));
        assertEquals(2L, all.get("refused"));
        assertEquals(1L, all.get("unanswered"));
        assertEquals(true, all.get("tasks_link"), "an administrator sees every task in the Task inbox");

        cr.folders.setPermissions(admin, "Fin", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
        try {
            Map<String, Object> mine = (Map<String, Object>) ((Map<String, Object>) cr.platform.governance.overview(auditor, Map.of()).get("guardrails")).get("approvals");
            assertEquals(3L, mine.get("asked"), "not the Fin agent's");
            assertEquals(1L, mine.get("refused"));
            assertEquals(false, mine.get("tasks_link"), "rita sees only her own tasks, so no link");
        } finally { cr.folders.setPermissions(admin, "Fin", List.of(), null); }
    }

    // ---------------------------------------------------------------- AG9

    @Test @SuppressWarnings("unchecked") void theBudgetPanelSaysUseForecastMoneyAndItsZone() {
        Map<String, Object> c = new LinkedHashMap<>(Map.of("name", "budgeted", "provider", "openai", "model", "m1", "monthly_tokens", 10000));
        c.put("price_in_per_1k", "1"); c.put("currency", "EUR");
        cr.platform.saveModelConnection(admin, c, null);
        cr.platform.recordAiCalls(run("r_b", "Ops/Move.flow.json"), List.of(Map.of("ts", now.toString(), "connection", "budgeted", "input_tokens", 1000, "output_tokens", 0)));
        Map<String, Object> b = (Map<String, Object>) cr.platform.governance.overview(admin, Map.of()).get("budget");
        assertEquals("UTC", b.get("zone"));
        Map<String, Object> row = list(b.get("connections")).stream().filter(x -> "budgeted".equals(x.get("connection"))).findFirst().orElseThrow();
        assertEquals(1000L, row.get("used_tokens"));
        assertEquals(10.0, row.get("used_pct"));
        assertTrue(((Number) row.get("forecast_tokens")).longValue() >= 1000L, "the month's pace carried to its end");
        assertEquals(Map.of("EUR", 1.0), row.get("cost"));
        db.update("DELETE FROM model_connections WHERE name = 'budgeted'");
    }
}
