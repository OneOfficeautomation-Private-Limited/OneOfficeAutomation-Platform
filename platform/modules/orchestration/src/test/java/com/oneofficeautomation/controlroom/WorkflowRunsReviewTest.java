package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.modules.orchestration.Workflows;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Run review part 2, Workflow runs (W1-W11): folder scope and refusals, masked data, the paged list and its counts,
 * cancel with a reason, a checked reassign target, the clock's errors kept on the run, the guard against the clock,
 * Retry failed step and Restart with same data, and bulk actions with a result per run.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WorkflowRunsReviewTest {
    Db db; ControlRoom cr; ControlRoom.User admin, ops, viewer; Workflows wf;

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-wf-review");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        cr.platform.saveRole(admin, "wf_ops", "Runs workflows", List.of("runs.view", "runs.start", "runs.stop"), null);
        cr.platform.saveRole(admin, "wf_view", "Starts and sees workflows", List.of("runs.view", "runs.start"), null);
        ops = user("ops", "wf_ops");
        viewer = user("viewer", "wf_view");
        wf = cr.modules.service(Workflows.class);
        live("Open/Start.form.json", "{\"name\":\"Start\",\"fields\":[{\"id\":\"amount\",\"type\":\"number\",\"label\":\"Amount\"},"
                + "{\"id\":\"card\",\"type\":\"text\",\"label\":\"Card\",\"sensitive\":true}]}");
        live("Open/Ask.process.json", "{\"name\":\"Ask\",\"start_form\":\"Open/Start.form.json\",\"stages\":["
                + "{\"id\":\"ok\",\"type\":\"approval\",\"name\":\"Approve\",\"assignee\":\"user:admin\"},{\"id\":\"ok2\",\"type\":\"approval\",\"name\":\"Approve again\",\"assignee\":\"user:admin\"}]}");
        live("Secret/Hidden.process.json", "{\"name\":\"Hidden\",\"stages\":[{\"id\":\"h\",\"type\":\"approval\",\"name\":\"Look\",\"assignee\":\"user:admin\"}]}");
        cr.folders.setPermissions(admin, "Secret", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    ControlRoom.User user(String name, String role) {
        String temp = (String) cr.createUser(admin, name, name, role, null).get("temporary_password");
        return cr.session((String) cr.login(name, temp, null).get("token"));
    }

    @SuppressWarnings("unchecked")
    void live(String path, String json) { cr.checkin(admin, path, (Map<String, Object>) JsonLite.parse(json), "v1", true, null); }

    String startAsk(ControlRoom.User by, String ref) {
        return (String) wf.start(by, "Open/Ask.process.json", Map.of("amount", 10, "card", "4111111111111111", "api_token", "abc"), ref, null).get("id");
    }

    long audits(String action, String result) {
        return ((Number) db.one("SELECT COUNT(*) AS n FROM audit WHERE action = ? AND result = ?", action, result).get("n")).longValue();
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> page(ControlRoom.User by, String... kv) {
        Map<String, String> q = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) q.put(kv[i], kv[i + 1]);
        return wf.page(by, q);
    }

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> runsOf(Map<String, Object> page) { return (List<Map<String, Object>>) page.get("runs"); }

    @Test @SuppressWarnings("unchecked")
    void foldersScopeTheListAndRefuseActionsWithAnAuditEntry() {
        String hidden = (String) wf.start(admin, "Secret/Hidden.process.json", Map.of(), "SEC-1", null).get("id");
        String open = startAsk(ops, "OPEN-1");
        assertTrue(runsOf(page(ops, "view", "all", "limit", "500")).stream().noneMatch(r -> hidden.equals(r.get("id"))), "a run of a folder ops may not see is not listed");
        assertTrue(runsOf(page(admin, "view", "all", "limit", "500")).stream().anyMatch(r -> hidden.equals(r.get("id"))));
        assertFalse(((List<String>) page(ops).get("workflows")).contains("Secret/Hidden.process.json"));
        long before = audits("workflow.view", "denied");
        assertThrows(OoaException.class, () -> wf.run(ops, hidden, null));
        assertEquals(before + 1, audits("workflow.view", "denied"));
        assertThrows(OoaException.class, () -> wf.cancel(ops, hidden, "Not mine", null));
        assertThrows(OoaException.class, () -> wf.remind(ops, hidden, null));
        assertThrows(OoaException.class, () -> wf.skip(ops, hidden, "No", null));
        assertThrows(OoaException.class, () -> wf.start(ops, "Secret/Hidden.process.json", Map.of(), null, null));
        assertTrue(audits("workflow.cancel", "denied") >= 1 && audits("workflow.skip", "denied") >= 1 && audits("workflow.start", "denied") >= 1, "refusals are audited");
        // W10: a person without runs.stop cancels only runs they started
        String others = startAsk(ops, "OPEN-2");
        assertThrows(OoaException.class, () -> wf.cancel(viewer, others, "Not mine", null));
        String own = startAsk(viewer, "OPEN-3");
        assertEquals(true, wf.run(viewer, own, null).get("may_cancel"));
        assertEquals(false, wf.run(viewer, own, null).get("may_stop"));
        wf.cancel(viewer, own, "Started by mistake", null);
        assertEquals(true, wf.run(ops, open, null).get("may_stop"));
        wf.cancel(admin, open, "Test over", null);
        wf.cancel(admin, others, "Test over", null);
        wf.cancel(admin, hidden, "Test over", null);
    }

    @Test @SuppressWarnings("unchecked")
    void runDataIsMaskedAndLabelled() {
        String id = startAsk(admin, "MASK-1");
        Map<String, Object> r = wf.run(admin, id, null);
        Map<String, Object> d = (Map<String, Object>) r.get("data");
        assertEquals(10, ((Number) d.get("amount")).intValue());
        assertEquals("••••••", d.get("card"), "marked sensitive on the start form");
        assertEquals("••••••", d.get("api_token"), "named like a token");
        assertTrue(((List<Map<String, Object>>) r.get("fields")).stream().anyMatch(f -> "Amount".equals(f.get("label"))));
        assertFalse(runsOf(page(admin, "q", "MASK-1")).get(0).containsKey("data"), "the list carries no data");
        wf.cancel(admin, id, "Test over", null);
    }

    @Test @SuppressWarnings("unchecked")
    void theListIsPagedSearchedAndCountedOnTheServer() {
        List<String> ids = new ArrayList<>();
        for (int i = 1; i <= 3; i++) ids.add(startAsk(admin, "PAGE-" + i));
        Map<String, Object> p = page(admin, "q", "page-", "limit", "2");
        assertEquals(3L, ((Number) p.get("total")).longValue());
        assertEquals(2, runsOf(p).size());
        assertEquals(1, runsOf(page(admin, "q", "page-", "limit", "2", "offset", "2")).size());
        Map<String, Object> counts = (Map<String, Object>) p.get("counts");
        assertEquals(3L, ((Number) counts.get("progress")).longValue());
        assertEquals(3L, ((Number) counts.get("person")).longValue(), "each waits on a person");
        assertEquals(0L, ((Number) counts.get("late")).longValue());
        assertEquals("user:admin", runsOf(p).get(0).get("waiting_on"));
        assertEquals("PAGE-1", runsOf(page(admin, "q", "page-", "sort", "reference")).get(0).get("reference"));
        assertEquals("PAGE-3", runsOf(page(admin, "q", "page-", "sort", "-reference")).get(0).get("reference"));
        assertEquals(0L, ((Number) page(admin, "q", "page-", "view", "finished").get("total")).longValue());
        wf.cancel(admin, ids.get(0), "Test over", null);
        Map<String, Object> after = page(admin, "q", "page-", "view", "finished");
        assertEquals(1L, ((Number) after.get("total")).longValue());
        assertEquals(1L, ((Number) ((Map<String, Object>) after.get("counts")).get("today")).longValue());
        assertEquals(1L, ((Number) page(admin, "q", "page-", "view", "all", "status", "cancelled").get("total")).longValue());
        assertEquals(0L, ((Number) page(admin, "q", "page-", "from", "2000-01-01", "to", "2000-01-02").get("total")).longValue());
        // a percent sign is searched for, not a wildcard
        assertEquals(0L, ((Number) page(admin, "q", "%").get("total")).longValue());
        for (String id : ids.subList(1, 3)) wf.cancel(admin, id, "Test over", null);
    }

    @Test @SuppressWarnings("unchecked")
    void cancelNeedsAReasonAndReassignAnExistingTarget() {
        String id = startAsk(admin, "CAN-1");
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> wf.cancel(admin, id, " ", null)).code());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> wf.reassign(admin, id, "user:nobody", null)).code());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> wf.reassign(admin, id, "role:no_such_role", null)).code());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> wf.reassign(admin, id, "team:x", null)).code());
        wf.reassign(admin, id, "user:ops", "On holiday", null);
        wf.cancel(admin, id, "Customer withdrew", null);
        Map<String, Object> r = wf.run(admin, id, null);
        assertEquals("cancelled", r.get("status"));
        assertTrue(String.valueOf(((Map<String, Object>) r.get("error")).get("message")).contains("Customer withdrew"));
        assertTrue(((List<Map<String, Object>>) r.get("history")).stream().anyMatch(e -> "cancelled".equals(e.get("event"))
                && "Customer withdrew".equals(((Map<String, Object>) e.get("detail")).get("reason"))));
        assertTrue(String.valueOf(db.one("SELECT details FROM audit WHERE action = 'workflow.cancel' AND object_id = ? AND result = 'ok'", id).get("details")).contains("Customer withdrew"));
        assertEquals("CR.CONFLICT", assertThrows(OoaException.class, () -> wf.cancel(admin, id, "Again", null)).code());
    }

    @Test
    void skipIsRefusedWhenTheRunMovedOn() {
        String id = startAsk(admin, "RACE-1");
        assertEquals("CR.CONFLICT", assertThrows(OoaException.class, () -> wf.skip(admin, id, "Late", "some_other_step", null)).code(), "the page showed another step");
        // the clock moved it meanwhile: the row is no longer at the step that was read
        wf.skip(admin, id, "By phone", "ok", null);
        assertEquals("ok2", wf.run(admin, id, null).get("stage"));
        assertEquals("CR.CONFLICT", assertThrows(OoaException.class, () -> wf.skip(admin, id, "Twice", "ok", null)).code(), "a second skip of the same step is refused");
        wf.cancel(admin, id, "Test over", null);
    }

    @Test @SuppressWarnings("unchecked")
    void clockErrorsAreKeptOnTheRunAuditedOnceAndCleared() {
        String id = startAsk(admin, "STUCK-1");
        Map<String, Object> row = db.one("SELECT data, version FROM workflow_runs WHERE id = ?", id);
        db.update("UPDATE workflow_runs SET status = 'running', version = 999 WHERE id = ?", id);   // its definition cannot be read
        wf.tick();
        Map<String, Object> r = db.one("SELECT clock_error, status FROM workflow_runs WHERE id = ?", id);
        assertNotNull(r.get("clock_error"), "the error is kept on the run");
        assertEquals("running", r.get("status"));
        long n = ((Number) db.one("SELECT COUNT(*) AS n FROM audit WHERE action = 'workflow.stuck' AND object_id = ?", id).get("n")).longValue();
        assertEquals(1, n);
        wf.tick();
        assertEquals(1, ((Number) db.one("SELECT COUNT(*) AS n FROM audit WHERE action = 'workflow.stuck' AND object_id = ?", id).get("n")).longValue(), "told once");
        assertEquals(1L, ((Number) ((Map<String, Object>) page(admin, "q", "STUCK-1").get("counts")).get("stuck")).longValue());
        db.update("UPDATE workflow_runs SET version = ? WHERE id = ?", row.get("version"), id);
        wf.tick();
        assertNull(db.one("SELECT clock_error FROM workflow_runs WHERE id = ?", id).get("clock_error"), "cleared when it goes on");
        wf.cancel(admin, id, "Test over", null);
    }

    @Test @SuppressWarnings("unchecked")
    void aFailedStepIsRetriedAndAnEndedRunRestartedWithItsData() {
        live("Open/Parent.process.json", "{\"name\":\"Parent\",\"stages\":[{\"id\":\"sub\",\"type\":\"subflow\",\"name\":\"Child\",\"workflow\":\"Open/Child.process.json\"}]}");
        String id = (String) wf.start(admin, "Open/Parent.process.json", Map.of("order", "PO-1"), "RETRY-1", null).get("id");
        assertEquals("failed", wf.run(admin, id, null).get("status"), "the sub-workflow is not live yet");
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> wf.retry(admin, id, "", null)).code());
        assertThrows(OoaException.class, () -> wf.retry(viewer, id, "Try", null), "needs permission to stop runs");
        live("Open/Child.process.json", "{\"name\":\"Child\",\"stages\":[{\"id\":\"c\",\"type\":\"approval\",\"name\":\"Child ok\",\"assignee\":\"user:admin\"}]}");
        assertEquals("sub", wf.retry(ops, id, "Child workflow is live now", null).get("stage"));
        Map<String, Object> r = wf.run(admin, id, null);
        assertEquals("waiting", r.get("status"));
        assertTrue(((List<Map<String, Object>>) r.get("history")).stream().anyMatch(e -> "retried".equals(e.get("event"))));
        assertEquals("CR.CONFLICT", assertThrows(OoaException.class, () -> wf.retry(ops, id, "Again", null)).code(), "only a failed run");
        assertEquals("CR.CONFLICT", assertThrows(OoaException.class, () -> wf.restart(ops, id, "Again", null)).code(), "not while it is going");
        wf.cancel(admin, id, "Restart it", null);
        String again = (String) wf.restart(ops, id, "Same order again", null).get("id");
        Map<String, Object> n = wf.run(admin, again, null);
        assertEquals("RETRY-1", n.get("reference"));
        assertEquals("PO-1", ((Map<String, Object>) n.get("data")).get("order"));
        assertEquals("ops", n.get("started_by"));
        assertTrue(((List<Map<String, Object>>) wf.run(admin, id, null).get("history")).stream().anyMatch(e -> "restarted".equals(e.get("event"))));
        assertEquals(1, audits("workflow.restart", "ok"));
        wf.cancel(admin, again, "Test over", null);
    }

    @Test @SuppressWarnings("unchecked")
    void bulkActionsGiveAResultPerRun() {
        String a = startAsk(admin, "BULK-1"), b = startAsk(admin, "BULK-2");
        String hidden = (String) wf.start(admin, "Secret/Hidden.process.json", Map.of(), "BULK-SEC", null).get("id");
        Map<String, Object> r = wf.bulk(ops, List.of(a, b, hidden), "remind", null, null, null);
        assertEquals(2, ((Number) r.get("done")).intValue());
        Map<String, Object> bad = ((List<Map<String, Object>>) r.get("results")).stream().filter(x -> hidden.equals(x.get("id"))).findFirst().orElseThrow();
        assertEquals(false, bad.get("ok"));
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> wf.bulk(ops, List.of(a), "cancel", "", null, null)).code(), "cancel needs a reason");
        assertEquals(2, ((Number) wf.bulk(ops, List.of(a, b), "reassign", null, "role:wf_ops", null).get("done")).intValue());
        assertEquals(2, ((Number) wf.bulk(ops, List.of(a, b), "cancel", "Duplicate requests", null, null).get("done")).intValue());
        assertEquals("cancelled", wf.run(admin, b, null).get("status"));
        wf.cancel(admin, hidden, "Test over", null);
    }
}
