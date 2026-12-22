package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.runs.TriggerKinds;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The Document Automation module as One CommandCenter sees it: its console page (GET /api/plugins), the module running
 * with its version (GET /api/modules), and what it registered through the module contract.
 */
class DocumentAutomationModuleTest {
    @Test void installedModulesAreListedForTheConsole() {
        // Document Automation (its pages at /documents/, the DocFlow service behind them) fills Build > Document Automation
        List<Map<String, Object>> all = ConsolePlugin.installed();
        assertEquals(1, all.size(), String.valueOf(all));
        assertEquals("document-automation", all.get(0).get("id"));
        assertEquals("Document Automation", all.get(0).get("name"));
        assertEquals("/documents/", all.get(0).get("path"));
        assertFalse(String.valueOf(all.get(0).get("description")).isBlank());
    }

    @Test void theModuleRunsAndRegistersWhatItAdds() throws Exception {
        java.nio.file.Path data = java.nio.file.Files.createTempDirectory("ooa-docauto-module");
        try (Db db = Db.embedded(data)) {
            ControlRoom cr = new ControlRoom(db, data, com.oneofficeautomation.packages.FirstPartyPackages.registry(), null);
            assertTrue(cr.modules.list().contains(Map.of("id", "document-automation", "name", "Document Automation",
                    "version", com.oneofficeautomation.modules.docauto.DocumentAutomationModule.VERSION, "schema", 1)), String.valueOf(cr.modules.list()));
            assertTrue(cr.modules.userRoutes.containsKey("docflow"));
            assertTrue(cr.modules.agentRoutes.keySet().containsAll(List.of("docflow/documents", "docflow/results")));
            assertTrue(cr.modules.callbacks.keySet().containsAll(List.of("docflow-callback/start-bot", "docflow-callback/events")));
            assertEquals(2, cr.modules.jobs.stream().filter(j -> "document-automation".equals(j.module())).count(), "review tasks and email inboxes (its own jobs; other modules on the test path add theirs)");
            assertNotNull(cr.modules.taskKind("document_review"));
            assertNotNull(cr.modules.taskKind("document_review").completeElsewhere(), "a review closes on the review screen, not in the Task inbox");
            for (String kind : com.oneofficeautomation.modules.docauto.DocFlowProxy.DOCUMENT_EVENTS.values()) assertTrue(TriggerKinds.pushed(kind), kind);
            assertEquals("", cr.platform.setting("docflow_url"));
            assertEquals("", cr.platform.setting("microsoft_app_id"), "Sign in with Microsoft uses OOA's own app unless one is set");
            assertEquals(1, ((Number) cr.platform.setting("mcp_documents")).intValue());
            assertEquals(1, cr.modules.mcpTools.size(), "its documents_ tools");
            assertEquals(1, cr.modules.templateParts.size());
            // ooa db migrate also brings each module's own tables up to date (version 1, docflow_collected; made when
            // the module started); "Sign in with Microsoft" keeps its sign-ins in the kernel's ms_signins (version 47)
            assertTrue(Modules.migrateAll(db).contains(Map.of("module", "document-automation", "from", 1, "to", 1)));
            assertEquals(0, db.query("SELECT id FROM ms_signins").size(), "the Microsoft sign-ins table is the kernel's");
            assertEquals(0, db.query("SELECT document_id FROM docflow_collected").size(), "its table is there");
        }
    }
}
