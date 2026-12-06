package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.modules.integration.McpServer;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 4.9f, security fixes found while mapping outside tools: One CommandCenter's own MCP endpoint lists only the
 * agents the person may run (tools/list and tools/call), and a run does not take in tool agents of an AI agent step
 * from folders the run's user may not run.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FolderAccessFixesTest {
    Db db; ControlRoom cr; ControlRoom.User admin; McpServer mcp;

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-folder-fixes");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        mcp = cr.modules.service(McpServer.class);
        for (String p : List.of("Finance/Pay.flow.json", "HR/Salaries.flow.json"))
            cr.checkin(admin, p, RepositoryLifecycleTest.flow(p.replaceAll("\\W", "-")), "v1", true, null);
        cr.platform.updateSettings(admin, Map.of("mcp_agents", "*"), null);
        cr.createUser(admin, "fran", "Fran", "bot_runner", null);
        cr.folders.setPermissions(admin, "Finance", List.of(Map.of("principal", "user:fran", "access", "run")), null);
        cr.folders.setPermissions(admin, "HR", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
    }

    @AfterAll void stop() { db.close(); }

    ControlRoom.User user(String name) { return ControlRoom.user(db.one("SELECT * FROM users WHERE username = ?", name)); }

    @SuppressWarnings("unchecked")
    List<String> listed(ControlRoom.User u) {
        Map<String, Object> r = mcp.handle(u, Map.of("jsonrpc", "2.0", "id", 1, "method", "tools/list"), null);
        return ((List<Map<String, Object>>) ((Map<String, Object>) r.get("result")).get("tools")).stream().map(t -> String.valueOf(t.get("name"))).toList();
    }

    @Test @SuppressWarnings("unchecked")
    void theMcpEndpointListsOnlyAgentsThePersonMayRun() {
        assertTrue(listed(admin).containsAll(List.of("Finance_Pay", "HR_Salaries")), String.valueOf(listed(admin)));
        ControlRoom.User fran = user("fran");
        assertTrue(listed(fran).contains("Finance_Pay"));
        assertFalse(listed(fran).contains("HR_Salaries"), "HR is not hers: not listed");
        Map<String, Object> call = mcp.handle(fran, Map.of("jsonrpc", "2.0", "id", 2, "method", "tools/call", "params", Map.of("name", "HR_Salaries", "arguments", Map.of())), null);
        assertTrue(String.valueOf(((Map<String, Object>) call.get("error")).get("message")).startsWith("No exposed agent is called HR_Salaries"), String.valueOf(call));
    }

    @Test @SuppressWarnings("unchecked")
    void aRunDoesNotTakeInToolAgentsFromFoldersItsUserMayNotRun() {
        String hrId = String.valueOf(db.one("SELECT bot_id FROM bots WHERE path = ?", "HR/Salaries.flow.json").get("bot_id"));
        String payId = String.valueOf(db.one("SELECT bot_id FROM bots WHERE path = ?", "Finance/Pay.flow.json").get("bot_id"));
        Map<String, Object> flow = Map.of("steps", List.of(Map.of("id", "s1", "action", "ooa.ai_agent/run", "args", Map.of("tools", List.of(hrId, payId)))));
        // without a user (as every run was bundled before 4.9f) both come along, whoever runs it
        Map<String, Object> unchecked = new LinkedHashMap<>();
        cr.collect(flow, unchecked, 0);
        assertEquals(Set.of(hrId, payId), unchecked.keySet());
        // as the administrator, both come along
        Map<String, Object> all = new LinkedHashMap<>();
        cr.collect(flow, all, 0, admin.username(), admin.role());
        assertEquals(Set.of(hrId, payId), all.keySet());
        // as Fran, the HR agent is refused with the reason
        Map<String, Object> hers = new LinkedHashMap<>();
        OoaException e = assertThrows(OoaException.class, () -> cr.collect(flow, hers, 0, "fran", "bot_runner"));
        assertEquals("CR.FORBIDDEN", e.code());
        assertTrue(e.getMessage().contains("HR/Salaries"), e.getMessage());

        // a run of hers that has the HR agent as a tool fails when a runner claims it, with the reason, and the runner gets no work
        Map<String, Object> assistant = new LinkedHashMap<>(RepositoryLifecycleTest.flow("Finance-Assistant"));
        assistant.put("steps", List.of(Map.of("id", "1", "action", "ooa.ai_agent/run", "args", Map.of("goal", "Pay the salaries", "tools", List.of(hrId)))));
        cr.checkin(admin, "Finance/Assistant.flow.json", assistant, "v1", true, null);
        String device = (String) cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "PC-9", "pc-9", "Windows 11", "0.2.0", null).get("device_id");
        String runId = (String) cr.startRun("fran", "bot_runner", "Finance/Assistant.flow.json", device, Map.of(), "manual", null).get("run_id");
        assertNull(cr.claimNext(db.one("SELECT * FROM devices WHERE id = ?", device)));
        Map<String, Object> run = db.one("SELECT status, error FROM runs WHERE id = ?", runId);
        assertEquals("failed", run.get("status"));
        assertTrue(String.valueOf(run.get("error")).contains("CR.FORBIDDEN") && String.valueOf(run.get("error")).contains("a tool agent of an AI agent step"), String.valueOf(run.get("error")));
    }
}
