package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.modules.governance.ProductionApproval;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Upgrade review 23 Dec 2026, A6-A9: things in folders a person may not see are counted, not named (dependencies and
 * refusals); who has access to a folder is told to those who manage it; a go-live request is decided only by someone
 * who may see the agent, and not by the author of the version.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WhoSeesAndDecidesTest {
    Db db; ControlRoom cr; ControlRoom.User admin, ravi, hana, appr, appr2;
    ProductionApproval approvals;

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-sees");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        cr.platform.saveRole(admin, "approver", "Approves versions", List.of("repo.view", "repo.checkin", "repo.approve"), null);
        cr.platform.saveRole(admin, "mover", "Moves agents", List.of("repo.view", "repo.checkin", "repo.delete", "repo.production"), null);
        ravi = RepositoryLifecycleTest.person(cr, admin, "ravi", "mover");
        hana = RepositoryLifecycleTest.person(cr, admin, "hana", "bot_creator");
        appr = RepositoryLifecycleTest.person(cr, admin, "appr", "approver");
        appr2 = RepositoryLifecycleTest.person(cr, admin, "appr2", "approver");
        approvals = cr.modules.service(ProductionApproval.class);
        cr.folders.create(admin, "HR", "", null);
        cr.folders.setPermissions(admin, "HR", List.of(Map.of("principal", "user:hana", "access", "manage"), Map.of("principal", "user:appr2", "access", "view")), null);
    }
    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    static OoaException refused(Runnable r) { return assertThrows(OoaException.class, r::run); }

    @SuppressWarnings("unchecked")
    static Map<String, Object> calls(String id, String child) {
        return (Map<String, Object>) JsonLite.parse("{\"kind\":\"TaskBot\",\"id\":\"" + id + "\",\"name\":\"" + id + "\",\"description\":\"t\",\"variables\":[],"
                + "\"steps\":[{\"id\":\"1\",\"action\":\"core/run_bot\",\"args\":{\"automation\":\"" + child + "\"}}]}");
    }

    @Test @SuppressWarnings("unchecked")
    void agentsOfHiddenFoldersAreCountedNotNamed() {
        cr.checkin(admin, "Finance/Read.flow.json", LicensingAndChecksTest.agent("read_invoice"), "v1", true, null);
        cr.checkin(admin, "HR/Salary cuts.flow.json", calls("salary_cuts", "read_invoice"), "v1", true, null);
        cr.checkin(admin, "Finance/Month end.flow.json", calls("month_end", "read_invoice"), "v1", true, null);
        cr.checkin(admin, "HR/Payroll.flow.json", LicensingAndChecksTest.agent("payroll"), "v1", true, null);
        cr.checkin(admin, "Finance/Uses payroll.flow.json", calls("uses_payroll", "payroll"), "v1", true, null);

        Map<String, Object> d = cr.dependencies(ravi, "Finance/Read.flow.json", "latest");
        assertEquals(List.of("Finance/Month end.flow.json"), d.get("called_by"));
        assertEquals(1, d.get("called_by_hidden"));
        assertFalse(JsonLite.write(d).contains("Salary"));
        Map<String, Object> child = ((List<Map<String, Object>>) cr.dependencies(ravi, "Finance/Uses payroll.flow.json", "latest").get("agents")).get(0);
        assertNull(child.get("path"));
        assertEquals(true, child.get("found"));
        assertEquals(true, child.get("hidden"));
        // who may see the folder reads every name, as before
        assertEquals(2, ((List<?>) cr.dependencies(hana, "Finance/Read.flow.json", "latest").get("called_by")).size());
        assertEquals(0, cr.dependencies(admin, "Finance/Read.flow.json", "latest").get("called_by_hidden"));

        // delete stays refused, and names only what the person may see
        OoaException e = refused(() -> cr.deleteBot(ravi, "Finance/Read.flow.json", null));
        assertEquals("CR.IN_USE", e.code());
        assertTrue(e.getMessage().contains("agent Finance/Month end.flow.json, 1 agent in folders you cannot see"), e.getMessage());
        assertFalse((e.getMessage() + JsonLite.write(e.toMap())).contains("Salary"), JsonLite.write(e.toMap()));
        assertTrue(refused(() -> cr.deleteBot(admin, "Finance/Read.flow.json", null)).getMessage().contains("agent HR/Salary cuts.flow.json"));

        // an id that is taken by a hidden agent
        OoaException dup = refused(() -> cr.checkin(ravi, "Finance/Own payroll.flow.json", LicensingAndChecksTest.agent("payroll"), "v1", false, null));
        assertEquals("CR.DUPLICATE_ID", dup.code());
        assertFalse(dup.getMessage().contains("HR/"), dup.getMessage());
    }

    @Test
    void anAgentApiOnlyItsManagersSeeIsCounted() {
        cr.checkin(admin, "Finance/Worker.flow.json", LicensingAndChecksTest.agent("worker"), "v1", true, null);
        db.update("INSERT INTO api_tasks (id, name, bot_path, token_hash, timeout_seconds, enabled, created_by, created, calls) VALUES (?,?,?,?,?,?,?,?,?)", "t1", "Secret API", "Finance/Worker.flow.json", "x", 30, true, "admin", java.time.Instant.now(), 0);
        OoaException e = refused(() -> cr.deleteBot(ravi, "Finance/Worker.flow.json", null));
        assertTrue(e.getMessage().contains("1 API task you cannot see"), e.getMessage());
        assertFalse(e.getMessage().contains("Secret API"));
        assertTrue(refused(() -> cr.deleteBot(admin, "Finance/Worker.flow.json", null)).getMessage().contains("API task Secret API"));
        db.update("DELETE FROM api_tasks WHERE id = ?", "t1");
    }

    @Test
    void whoHasAccessIsToldToThoseWhoManageTheFolder() {
        assertEquals("CR.FORBIDDEN", refused(() -> cr.folders.permissions(ravi, "HR")).code(), "a hidden folder");
        assertEquals("CR.FORBIDDEN", refused(() -> cr.folders.permissions(appr2, "HR")).code(), "View is not enough");
        assertEquals(2, cr.folders.permissions(hana, "HR").size());
        assertEquals(2, cr.folders.permissions(admin, "HR").size());
    }

    @Test
    void aRequestIsDecidedByWhoSeesTheAgentAndDidNotWriteIt() {
        cr.checkin(hana, "HR/Leave.flow.json", LicensingAndChecksTest.agent("leave"), "v1", true, null);
        cr.checkin(appr, "Ops/Clean.flow.json", LicensingAndChecksTest.agent("clean"), "v1", true, null);
        cr.platform.updateSettings(admin, Map.of("production_approval", 1), null);
        try {
            cr.checkout(hana, "HR/Leave.flow.json", null);
            cr.checkin(hana, "HR/Leave.flow.json", LicensingAndChecksTest.agent("leave"), "v2", false, null);
            String id = (String) approvals.request(hana, "HR/Leave.flow.json", 2, null, null).get("id");
            OoaException e = refused(() -> approvals.decide(appr, id, true, null, null));
            assertEquals("CR.NOT_FOUND", e.code(), "appr may not see HR");
            assertFalse(e.getMessage().contains("HR/"));
            assertEquals("CR.NOT_FOUND", refused(() -> approvals.withdraw(appr, id, null)).code());
            // the request follows a renamed folder, with its limits, and still makes the version live
            cr.folders.rename(admin, "HR", "People_1", null);
            try {
                assertEquals("People_1/Leave.flow.json", approvals.get(id).get("path"));
                assertTrue(approvals.list(appr, "pending").isEmpty());
                assertEquals("approved", approvals.decide(appr2, id, true, null, null).get("status"));
                assertEquals(2, ((Number) db.one("SELECT production_version FROM bots WHERE path = ?", "People_1/Leave.flow.json").get("production_version")).intValue());
            } finally { cr.folders.rename(admin, "People_1", "HR", null); }

            // the author of the version does not decide, also when a colleague asked
            cr.checkout(appr, "Ops/Clean.flow.json", null);
            cr.checkin(appr, "Ops/Clean.flow.json", LicensingAndChecksTest.agent("clean"), "v2", false, null);
            String own = (String) approvals.request(hana, "Ops/Clean.flow.json", 2, null, null).get("id");
            assertEquals("CR.FORBIDDEN", refused(() -> approvals.decide(appr, own, true, null, null)).code());
            Map<String, Object> row = approvals.list(appr, "pending").get(0);
            assertEquals(false, row.get("can_decide"));
            assertEquals(true, row.get("own_version"));
            assertEquals(true, approvals.list(appr2, "pending").get(0).get("can_decide"));
            // small teams may allow it; a person's own request stays with someone else
            cr.platform.updateSettings(admin, Map.of("production_approval_author", 1), null);
            assertEquals(true, approvals.list(appr, "pending").get(0).get("can_decide"));
            assertEquals("approved", approvals.decide(appr, own, true, null, null).get("status"));
            cr.platform.updateSettings(admin, Map.of("production_approval_author", 0), null);

            // an agent deleted meanwhile: nothing says that it is live, and the request still waits
            cr.checkout(hana, "Ops/Clean.flow.json", null);
            cr.checkin(hana, "Ops/Clean.flow.json", LicensingAndChecksTest.agent("clean"), "v3", false, null);
            String gone = (String) approvals.request(hana, "Ops/Clean.flow.json", 3, null, null).get("id");
            cr.deleteBot(admin, "Ops/Clean.flow.json", null);
            assertEquals("CR.NOT_FOUND", refused(() -> approvals.decide(appr2, gone, true, null, null)).code());
            assertEquals("pending", approvals.get(gone).get("status"));
        } finally {
            cr.platform.updateSettings(admin, Map.of("production_approval", 0), null);
        }
    }
}
