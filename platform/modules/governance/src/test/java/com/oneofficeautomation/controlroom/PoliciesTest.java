package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.repository.Lifecycle;
import com.oneofficeautomation.modules.governance.CodeAnalysis;
import com.oneofficeautomation.modules.governance.Policies;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Manage > Policies (item 5, 1 Nov 2026): named policies given to folders. A folder uses its own code analysis
 * policy, or the nearest folder's above it, else the default; one policy of each kind per folder.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PoliciesTest {
    Db db; ControlRoom cr; ControlRoom.User admin, jane;

    static String code(Runnable r) {
        try { r.run(); return "ok"; } catch (OoaException e) { return e.code(); }
    }

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-policies");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        jane = RepositoryLifecycleTest.person(cr, admin, "jane", "bot_creator");
        // a policy names folders that exist (Manage review PO3)
        for (String f : List.of("Finance", "Audit", "HR", "People")) cr.folders.create(admin, f, null, null);
    }

    @AfterAll void stop() { db.close(); }

    @Test @SuppressWarnings("unchecked")
    void folderPoliciesDecideCodeAnalysis() {
        List<Map<String, Object>> list = cr.modules.service(Policies.class).list(jane);
        assertEquals("Default code analysis", list.get(0).get("name"), "the default policy is always there, first");
        assertEquals(Boolean.TRUE, list.get(0).get("built_in"));

        // Finance forbids core/set and refuses check-ins with errors; everywhere else keeps the default (which does not refuse)
        Map<String, Object> strict = cr.modules.service(Policies.class).save(admin, null, Map.of("name", "Finance: strict", "kind", "code", "folders", List.of("Finance"),
                "rules", Map.of("enforce_at_checkin", true, "rules", Map.of("forbidden_actions", Map.of("enabled", true, "severity", "error", "params", Map.of("actions", List.of("core/set")))))), null);
        assertEquals(List.of("Finance"), strict.get("folders"));
        assertEquals("CR.POLICY_VIOLATION", code(() -> cr.checkin(admin, "Finance/Invoices/Pay.flow.json", RepositoryLifecycleTest.flow("pay"), "v1", true, null)),
                "a sub-folder uses the nearest folder's policy");
        assertEquals("ok", code(() -> cr.checkin(admin, "Sales/Report.flow.json", RepositoryLifecycleTest.flow("report"), "v1", true, null)));
        assertEquals("Finance: strict", cr.modules.service(CodeAnalysis.class).policyFor("Finance/Invoices/Pay.flow.json").get("name"));
        assertEquals("Default code analysis", cr.modules.service(CodeAnalysis.class).policyFor("Sales/Report.flow.json").get("name"));

        // one policy of a kind per folder; names are unique; only settings.manage changes policies; the default stays
        assertEquals("CR.CONFLICT", code(() -> cr.modules.service(Policies.class).save(admin, null, Map.of("name", "Another", "kind", "code", "folders", List.of("Finance")), null)));
        assertEquals("CR.CONFLICT", code(() -> cr.modules.service(Policies.class).save(admin, null, Map.of("name", "finance: STRICT", "kind", "code"), null)));
        assertEquals("CR.FORBIDDEN", code(() -> cr.modules.service(Policies.class).save(jane, null, Map.of("name", "Mine", "kind", "code"), null)));
        assertEquals("CR.BAD_INPUT", code(() -> cr.modules.service(Policies.class).delete(admin, Policies.DEFAULT_ID, null)));
        // an AI guardrails policy may cover the same folder as a code analysis one
        assertEquals("ok", code(() -> cr.modules.service(Policies.class).save(admin, null, Map.of("name", "Finance AI", "kind", "ai", "folders", List.of("Finance")), null)));
        // AI guardrails: personal data masked unless switched off, only known model connections, the content check off, log or block;
        // runs of agents in Finance (and below) get them, others get none
        Map<String, Object> g = cr.modules.service(Policies.class).guardrailsFor("Finance/Invoices/Pay.flow.json");
        assertEquals("Finance AI", g.get("name"));
        assertEquals(Boolean.TRUE, g.get("mask"));
        assertEquals("off", g.get("content"));
        assertNull(cr.modules.service(Policies.class).guardrailsFor("Sales/Report.flow.json"));
        assertEquals("CR.BAD_INPUT", code(() -> cr.modules.service(Policies.class).save(admin, null, Map.of("name", "Bad models", "kind", "ai", "rules", Map.of("models", List.of("nope"))), null)));
        assertEquals("CR.BAD_INPUT", code(() -> cr.modules.service(Policies.class).save(admin, null, Map.of("name", "Bad check", "kind", "ai", "rules", Map.of("content", "loud")), null)));
        // the toxicity check (gap round 2): off by default; log or block from a level, with the team's own blocked terms
        assertEquals(Map.of("action", "off", "level", "medium", "terms", List.of()), g.get("toxicity"));
        assertEquals("CR.BAD_INPUT", code(() -> cr.modules.service(Policies.class).save(admin, null, Map.of("name", "Bad level", "kind", "ai", "rules", Map.of("toxicity", Map.of("action", "block", "level", "extreme"))), null)));
        assertEquals("CR.BAD_INPUT", code(() -> cr.modules.service(Policies.class).save(admin, null, Map.of("name", "Bad action", "kind", "ai", "rules", Map.of("toxicity", Map.of("action", "shout"))), null)));

        // taking the folder out lets the check-in through; deleting the policy is recorded
        cr.modules.service(Policies.class).save(admin, (String) strict.get("id"), Map.of("name", "Finance: strict", "folders", List.of(), "rules", strict.get("rules")), null);
        assertEquals("ok", code(() -> cr.checkin(admin, "Finance/Invoices/Pay.flow.json", RepositoryLifecycleTest.flow("pay"), "v1", true, null)));
        cr.modules.service(Policies.class).delete(admin, (String) strict.get("id"), null);
        assertEquals(2, cr.modules.service(Policies.class).list(admin).size());
        assertFalse(db.query("SELECT seq FROM audit WHERE action = 'policy.delete'").isEmpty(), "recorded in the Audit trail");
    }

    /** Phase 2.8: Studio's analysis of an unsaved flow uses the policy of the folder it checks in at, as the gate does. */
    @Test @SuppressWarnings("unchecked")
    void analysingAFlowUsesItsFolderPolicy() {
        Map<String, Object> p = cr.modules.service(Policies.class).save(admin, null, Map.of("name", "Audit: no set", "kind", "code", "folders", List.of("Audit"),
                "rules", Map.of("rules", Map.of("forbidden_actions", Map.of("enabled", true, "severity", "error", "params", Map.of("actions", List.of("core/set")))))), null);
        try {
            Map<String, Object> flow = RepositoryLifecycleTest.flow("audit");
            CodeAnalysis ca = cr.modules.service(CodeAnalysis.class);
            java.util.function.Function<Map<String, Object>, List<Object>> rules = r -> ((List<Map<String, Object>>) r.get("violations")).stream().map(v -> v.get("rule")).map(Object.class::cast).toList();
            Map<String, Object> inFolder = ca.analyzeFlow(jane, flow, "Audit/Checks/Pay.flow.json");
            assertEquals("Audit: no set", inFolder.get("policy"));
            assertTrue(rules.apply(inFolder).contains("forbidden_actions"), inFolder.toString());
            assertEquals("Audit/Checks/Pay.flow.json", inFolder.get("path"));
            Map<String, Object> elsewhere = ca.analyzeFlow(jane, flow, "Sales/Pay.flow.json");
            assertEquals("Default code analysis", elsewhere.get("policy"));
            assertFalse(rules.apply(elsewhere).contains("forbidden_actions"));
            assertFalse(rules.apply(ca.analyzeFlow(jane, flow)).contains("forbidden_actions"), "no path: the default policy");
            // the built-in rules as they come (Studio, not signed in)
            Map<String, Object> builtIn = CodeAnalysis.analyzeWithDefaults(flow);
            assertEquals(Boolean.TRUE, builtIn.get("defaults"));
            assertEquals(rules.apply(elsewhere), rules.apply(builtIn));
        } finally {
            cr.modules.service(Policies.class).delete(admin, (String) p.get("id"), null);
        }
    }

    /** Phase 0.1: policy changes keep what each field was and is now; a delete keeps what was deleted. */
    @Test @SuppressWarnings("unchecked")
    void auditKeepsOldAndNewValues() {
        Policies policies = cr.modules.service(Policies.class);
        Map<String, Object> p = policies.save(admin, null, Map.of("name", "HR AI", "kind", "ai", "folders", List.of("HR"), "description", "First"), null);
        String id = (String) p.get("id");
        Map<String, Object> created = details("policy.create", id);
        assertNull(((Map<String, Object>) created.get("name")).get("was"), "a new policy was nothing");
        assertEquals("HR AI", ((Map<String, Object>) created.get("name")).get("now"));

        policies.save(admin, id, Map.of("name", "HR guardrails", "folders", List.of("HR", "People"), "description", "Second", "rules", p.get("rules")), null);
        Map<String, Object> updated = details("policy.update", id);
        assertEquals(Map.of("was", "HR AI", "now", "HR guardrails"), updated.get("name"));
        assertEquals(Map.of("was", List.of("HR"), "now", List.of("HR", "People")), updated.get("folders"));
        assertEquals(Map.of("was", "First", "now", "Second"), updated.get("description"));
        assertEquals(Map.of("was", "ai", "now", "ai"), updated.get("kind"));
        assertTrue(updated.containsKey("rules"));

        policies.delete(admin, id, null);
        Map<String, Object> deleted = details("policy.delete", id);
        assertEquals("HR guardrails", deleted.get("name"));
        assertEquals(List.of("HR", "People"), deleted.get("folders"));
        assertEquals("Second", deleted.get("description"));
        assertNotNull(deleted.get("rules"));

        // the default code analysis policy: its rules as they were and are now
        cr.modules.service(CodeAnalysis.class).savePolicy(admin, Map.of("enforce_at_checkin", true, "rules", Map.of("forbidden_actions", Map.of("enabled", true))), null);
        Map<String, Object> rules = details("analysis.policy", null);
        assertEquals(Map.of("was", false, "now", true), rules.get("enforce_at_checkin"));
        assertEquals(Map.of("forbidden_actions", Map.of("enabled", true)), ((Map<String, Object>) rules.get("rules")).get("now"));
        cr.modules.service(CodeAnalysis.class).savePolicy(admin, Map.of(), null);   // back to the defaults for the other test
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> details(String action, String id) {
        Map<String, Object> r = id == null ? db.one("SELECT details FROM audit WHERE action = ? ORDER BY seq DESC LIMIT 1", action)
                : db.one("SELECT details FROM audit WHERE action = ? AND object_id = ? ORDER BY seq DESC LIMIT 1", action, id);
        return (Map<String, Object>) com.oneofficeautomation.sdk.JsonLite.parse((String) r.get("details"));
    }
}
