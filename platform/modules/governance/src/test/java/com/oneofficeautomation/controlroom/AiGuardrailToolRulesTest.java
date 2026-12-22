package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.modules.governance.Policies;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 4.7a: an AI guardrails policy also says whether the prompt-injection check is off, logs or blocks, which tools an
 * AI agent may use (tool rules, the first match decides) and who is asked when a rule says to ask a person first.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AiGuardrailToolRulesTest {
    Db db; ControlRoom cr; ControlRoom.User admin;

    static String code(Runnable r) {
        try { r.run(); return "ok"; } catch (OoaException e) { return e.code(); }
    }

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-tool-rules");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        for (String f : List.of("Finance", "Europe")) cr.folders.create(admin, f, null, null);   // a policy names folders that exist (Manage review PO3)
    }

    @AfterAll void stop() { db.close(); }

    Map<String, Object> save(String name, Map<String, Object> rules) {
        return cr.modules.service(Policies.class).save(admin, null, Map.of("name", name, "kind", "ai", "rules", rules), null);
    }

    @Test @SuppressWarnings("unchecked")
    void injectionToolRulesAndApproversAreSavedAndCheckedAndAgentsAreNamedById() {
        cr.checkin(admin, "Finance/Payments/Pay.flow.json", RepositoryLifecycleTest.flow("pay-1"), "v1", true, null);
        cr.checkin(admin, "Finance/Payments/Refund.flow.json", RepositoryLifecycleTest.flow("refund-1"), "v1", true, null);
        cr.checkin(admin, "Finance/Report.flow.json", RepositoryLifecycleTest.flow("report-1"), "v1", true, null);
        cr.checkin(admin, "Finance/Payments_old/Old.flow.json", RepositoryLifecycleTest.flow("old-1"), "v1", true, null);

        // by default the check is off, there are no rules and nobody is named
        Map<String, Object> plain = (Map<String, Object>) save("Plain AI", Map.of()).get("rules");
        assertEquals("off", plain.get("injection"));
        assertEquals(List.of(), plain.get("tool_rules"));
        assertEquals("", plain.get("approvers"));

        // empty editor rows are dropped; approvers are tidied
        List<Map<String, Object>> rules = List.of(
                Map.of("tool", "Finance/Payments/", "action", "ask"),
                Map.of("tool", "Finance/Report.flow.json", "action", "log"),
                Map.of("tool", "mcp:*", "action", "block"),
                Map.of("tool", "", "action", ""),
                Map.of("tool", "knowledge", "action", "allow"));
        Map<String, Object> made = cr.modules.service(Policies.class).save(admin, null, Map.of("name", "Finance AI", "kind", "ai", "folders", List.of("Finance"),
                "rules", Map.of("injection", "block", "tool_rules", rules, "approvers", " role:supervisor ,user:maria ")), null);
        Map<String, Object> saved = (Map<String, Object>) made.get("rules");
        assertEquals("block", saved.get("injection"));
        assertEquals(4, ((List<?>) saved.get("tool_rules")).size());
        assertEquals("role:supervisor, user:maria", saved.get("approvers"));

        // bad values are refused with what to write instead
        assertEquals("CR.BAD_INPUT", code(() -> save("Bad 1", Map.of("injection", "loud"))));
        assertEquals("CR.BAD_INPUT", code(() -> save("Bad 2", Map.of("tool_rules", List.of(Map.of("tool", "x", "action", "maybe"))))));
        assertEquals("CR.BAD_INPUT", code(() -> save("Bad 3", Map.of("tool_rules", List.of(Map.of("tool", "", "action", "block"))))));
        assertEquals("CR.BAD_INPUT", code(() -> save("Bad 4", Map.of("tool_rules", List.of(Map.of("tool", "mcp:", "action", "block"))))));
        assertEquals("CR.BAD_INPUT", code(() -> save("Bad 5", Map.of("approvers", "maria"))));
        assertEquals("CR.BAD_INPUT", code(() -> save("Bad 6", Map.of("approvers", "role:"))));

        // a run gets the rules in order; a folder or path rule also names its agents by id (a runner knows only ids)
        Map<String, Object> g = cr.modules.service(Policies.class).guardrailsFor("Finance/Payments/Pay.flow.json");
        List<Map<String, Object>> sent = (List<Map<String, Object>>) g.get("tool_rules");
        assertEquals("Finance/Payments/", sent.get(0).get("tool"));
        assertEquals(Set.of("pay-1", "refund-1"), new HashSet<>((List<String>) sent.get(0).get("agents")), "the folder, not Payments_old next to it");
        assertEquals(List.of("report-1"), sent.get(1).get("agents"));
        assertNull(sent.get(2).get("agents"), "an outside tool is not an agent");
        assertNull(sent.get(3).get("agents"));
        assertEquals("block", g.get("injection"));
        assertEquals("role:supervisor, user:maria", g.get("approvers"));
    }

    /** 4.8d (Q14): allowed data regions are an open list of names, tidied, and reach the run. */
    @Test @SuppressWarnings("unchecked")
    void allowedDataRegionsAreAnOpenListThatReachesTheRun() {
        assertEquals(List.of(), ((Map<String, Object>) save("No regions", Map.of()).get("rules")).get("data_regions"));
        Map<String, Object> made = cr.modules.service(Policies.class).save(admin, null, Map.of("name", "EU data", "kind", "ai", "folders", List.of("Europe"),
                "rules", Map.of("data_regions", List.of(" European Union ", "european union", "", "Gulf Cooperation Council"))), null);
        assertEquals(List.of("European Union", "Gulf Cooperation Council"), ((Map<String, Object>) made.get("rules")).get("data_regions"));
        assertEquals("CR.BAD_INPUT", code(() -> save("Bad region", Map.of("data_regions", List.of("<script>")))));
        cr.checkin(admin, "Europe/Invoices.flow.json", RepositoryLifecycleTest.flow("inv-eu"), "v1", true, null);
        assertEquals(List.of("European Union", "Gulf Cooperation Council"), cr.modules.service(Policies.class).guardrailsFor("Europe/Invoices.flow.json").get("data_regions"));
    }
}
