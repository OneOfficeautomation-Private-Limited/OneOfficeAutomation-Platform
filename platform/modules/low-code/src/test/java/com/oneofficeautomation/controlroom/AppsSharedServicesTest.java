package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.module.SharedServices;
import com.oneofficeautomation.modules.lowcode.*;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

import static com.oneofficeautomation.controlroom.AppsUpgradesTest.comp;
import static com.oneofficeautomation.controlroom.AppsUpgradesTest.page;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Apps A10b: buttons that start a workflow, send a document to a Document Automation process and answer a Task inbox
 * task, through the services the kernel publishes (SharedServices). Orchestration and Document Automation are not on
 * this module's test class path, so they are stood in for; the Task inbox is the kernel's own.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AppsSharedServicesTest {
    Db db; ControlRoom cr; ControlRoom.User admin, cara, rob;
    Apps apps; DataStore data;
    final List<Map<String, Object>> started = new ArrayList<>(), sent = new ArrayList<>();

    @BeforeAll void start() throws Exception {
        Path dir = Files.createTempDirectory("ooa-apps-svc");
        db = Db.embedded(dir);
        cr = new ControlRoom(db, dir, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        cr.createUser(admin, "cara", "Cara Creator", "bot_creator", null);
        cr.createUser(admin, "rob", "Rob Runner", "bot_runner", null);
        cara = new ControlRoom.User("cara", "cara", "bot_creator", "Cara Creator", false);
        rob = new ControlRoom.User("rob", "rob", "bot_runner", "Rob Runner", false);
        apps = cr.modules.service(Apps.class);
        data = cr.modules.service(DataStore.class);
        data.saveBucket(admin, null, Map.of("name", "Scans", "folder", "", "max_mb", 5), null);
    }
    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    @Test @SuppressWarnings("unchecked")
    void workflowsAndDocumentsGoThroughTheOwnersServiceAndAreUnavailableWithoutIt() {
        Map<String, Object> wfDef = page(comp("r", "input", "name", "ref", "label", "Reference"),
            comp("go", "button", "label", "Start", "action", Map.of("kind", "start_workflow", "workflow", "Finance/Approve.process.json", "data", Map.of("ref", "{ref}"), "reference", "{ref}")));
        // no workflow service: the action is listed with its reason and refused at save
        Map<String, Object> wf = ((List<Map<String, Object>>) apps.registry().describe().get("actions")).stream().filter(a -> a.get("key").equals("start_workflow")).findFirst().orElseThrow();
        assertNotNull(wf.get("unavailable"));
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> apps.save(admin, null, Map.of("name", "Flow", "definition", wfDef), null)).code());
        cr.modules.kernelService(SharedServices.WorkflowStarter.class, (by, path, d, ref, ip) -> { started.add(Map.of("by", by.username(), "path", path, "data", d, "ref", ref)); return Map.of("id", "wf_1", "reference", ref); });
        cr.modules.kernelService(SharedServices.DocumentIntake.class, new SharedServices.DocumentIntake() {
            public List<Map<String, Object>> processes(ControlRoom.User by) { return List.of(Map.of("id", "p1", "name", "Invoices")); }
            public Map<String, Object> submit(ControlRoom.User by, String process, String name, byte[] content, String source, String ip) {
                sent.add(Map.of("by", by.username(), "process", process, "name", name, "text", new String(content, StandardCharsets.UTF_8), "source", source));
                return Map.of("document_id", "doc_1", "process", "Invoices", "process_id", "p1", "status", "received");
            }
        });
        try {
            assertNull(((List<Map<String, Object>>) apps.registry().describe().get("actions")).stream().filter(a -> a.get("key").equals("start_workflow")).findFirst().orElseThrow().get("unavailable"));
            String id = (String) apps.save(admin, null, Map.of("name", "Flow", "definition", wfDef), null).get("id");
            Map<String, Object> r = apps.act(rob, id, Map.of("component", "go", "fields", Map.of("ref", "PO-7")), null);
            assertEquals("wf_1", r.get("workflow_run_id"));
            assertEquals(Map.of("by", "admin", "path", "Finance/Approve.process.json", "data", Map.of("ref", "PO-7"), "ref", "PO-7"), started.get(0), "started as the publisher with the fields filled in");

            Map<String, Object> docDef = page(comp("f", "input", "name", "scan", "label", "Scan", "type", "file", "bucket", "Scans"),
                comp("send", "button", "label", "Send", "action", Map.of("kind", "send_document", "process", "Invoices", "bucket", "Scans", "file", "{scan}")));
            String did = (String) apps.save(admin, null, Map.of("name", "Scans app", "definition", docDef), null).get("id");
            String path = (String) apps.upload(rob, did, "f", "inv-1.pdf", "%PDF-1.4 test".getBytes(StandardCharsets.UTF_8), Map.of(), null).get("path");
            Map<String, Object> s = apps.act(rob, did, Map.of("component", "send", "fields", Map.of("scan", path)), null);
            assertEquals("doc_1", s.get("document_id"));
            assertEquals("inv-1.pdf", sent.get(0).get("name"));
            assertEquals("%PDF-1.4 test", sent.get(0).get("text"));
            assertEquals("app:Scans app", sent.get(0).get("source"));
            // only the app's own uploads are sent, never another path of the bucket
            data.upload(admin, "Scans", "private/salaries.pdf", "secret".getBytes(StandardCharsets.UTF_8), null);
            assertThrows(OoaException.class, () -> apps.act(rob, did, Map.of("component", "send", "fields", Map.of("scan", "private/salaries.pdf")), null));
            assertEquals(1, sent.size());
        } finally {
            cr.modules.kernelService(SharedServices.WorkflowStarter.class, null);
            cr.modules.kernelService(SharedServices.DocumentIntake.class, null);
        }
    }

    @Test
    void aTaskIsAnsweredAsThePersonWhoPressedNeverAsThePublisher() {
        Map<String, Object> def = page(comp("t", "input", "name", "task", "label", "Task"),
            comp("ok", "button", "label", "Approve", "action", Map.of("kind", "answer_task", "task", "{task}", "outcome", "approved", "comment", "From the app")));
        String id = (String) apps.save(admin, null, Map.of("name", "Approvals", "definition", def), null).get("id");
        db.update("INSERT INTO human_tasks (id, kind, title, assignee, status, created) VALUES (?,?,?,?,?,?)", "task_rob", "approval", "Pay PO-7", "user:rob", "open", java.time.Instant.now());
        db.update("INSERT INTO human_tasks (id, kind, title, assignee, status, created) VALUES (?,?,?,?,?,?)", "task_vic", "approval", "Pay PO-8", "user:vic", "open", java.time.Instant.now());
        // rob may not answer vic's task, although the app's publisher (an administrator) could
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> apps.act(rob, id, Map.of("component", "ok", "fields", Map.of("task", "task_vic")), null)).code());
        apps.act(rob, id, Map.of("component", "ok", "fields", Map.of("task", "task_rob")), null);
        Map<String, Object> t = db.one("SELECT status, outcome, completed_by FROM human_tasks WHERE id = ?", "task_rob");
        assertEquals("completed", t.get("status"));
        assertEquals("approved", t.get("outcome"));
        assertEquals("rob", t.get("completed_by"));
        assertEquals("open", db.one("SELECT status FROM human_tasks WHERE id = ?", "task_vic").get("status"));
        // an embed link has nobody signed in: it cannot answer tasks
        AppEmbeds embeds = cr.modules.service(AppEmbeds.class);
        Map<String, Object> link = embeds.make(admin, id, Map.of("name", "CRM", "origins", List.of("https://crm.acme.example")), null);
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> embeds.act((String) link.get("id"), (String) link.get("key"), Map.of("component", "ok", "fields", Map.of("task", "task_rob")), null)).code());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> apps.save(admin, null, Map.of("name", "Bad answer", "definition", page(
            comp("x", "button", "label", "Maybe", "action", Map.of("kind", "answer_task", "task", "t1", "outcome", "maybe")))), null)).code());
    }
}
