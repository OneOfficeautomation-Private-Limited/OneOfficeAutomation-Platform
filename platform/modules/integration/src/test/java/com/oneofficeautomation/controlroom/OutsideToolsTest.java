package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.modules.integration.OutsideTools;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 4.9a-b: the registry of outside tools. Seeing an entry needs View on its folder; managing needs
 * outside_tools.manage and Manage on the folder; addresses follow the outside-tools rule; a run gets an entry only from
 * its folder or below, switched on, with the token as a vault reference; Test connection lists an MCP server's tools or
 * reads an A2A agent's card (4.9e).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OutsideToolsTest {
    Db db; ControlRoom cr; ControlRoom.User admin; OutsideTools tools; HttpServer mcp;

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-outside-tools");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        tools = cr.modules.service(OutsideTools.class);
        cr.createLocker(admin, "Finance", "Finance", "user:admin", null);   // manage review CN3: saving a token needs use of its vault folder
        for (String p : List.of("Finance/Pay.flow.json", "HR/Onboard.flow.json", "Sales/Quote.flow.json", "Finance_old/Old.flow.json"))
            cr.checkin(admin, p, RepositoryLifecycleTest.flow(p.replaceAll("\\W", "-")), "v1", true, null);
        mcp = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mcp.createContext("/mcp", ex -> {
            Map<?, ?> req = (Map<?, ?>) JsonLite.parse(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            Object id = req.get("id");
            if (id == null) { ex.sendResponseHeaders(202, -1); ex.close(); return; }
            Object result = "initialize".equals(req.get("method"))
                    ? Map.of("protocolVersion", "2025-06-18", "serverInfo", Map.of("name", "crm", "version", "2"), "capabilities", Map.of("tools", Map.of()))
                    : Map.of("tools", List.of(Map.of("name", "lookup_customer", "description", "Look up a customer.", "inputSchema", Map.of("type", "object"))));
            byte[] b = JsonLite.write(Map.of("jsonrpc", "2.0", "id", id, "result", result)).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        mcp.createContext("/.well-known/agent-card.json", ex -> {   // 4.9e: an A2A agent's card
            byte[] b = JsonLite.write(Map.of("name", "Quotes", "version", "2.1", "description", "Prices furniture orders.",
                    "skills", List.of(Map.of("id", "quote", "name", "Quote")))).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        mcp.start();
    }

    @AfterAll void stop() { mcp.stop(0); db.close(); }

    static String code(Runnable r) {
        try { r.run(); return "ok"; } catch (OoaException e) { return e.code(); }
    }

    Map<String, Object> entry(String name, String kind, String url, String folder, Object... more) {
        Map<String, Object> b = new LinkedHashMap<>(Map.of("name", name, "kind", kind, "url", url, "folder", folder));
        for (int i = 0; i < more.length; i += 2) b.put((String) more[i], more[i + 1]);
        return b;
    }

    ControlRoom.User user(String name) { return ControlRoom.user(db.one("SELECT * FROM users WHERE username = ?", name)); }

    @Test @SuppressWarnings("unchecked")
    void theRegistryIsScopedByFolderAndChecked() {
        String local = "http://127.0.0.1:" + mcp.getAddress().getPort() + "/mcp";
        Map<String, Object> crm = tools.save(admin, null, entry("crm", "mcp", local, "Finance", "tools", List.of("lookup_customer", " ", "lookup_customer"),
                "approval_tools", List.of("delete_customer"), "token_ref", "Finance/crm/token", "description", "The customer system."), null);
        assertEquals(List.of("lookup_customer"), crm.get("tools"), "blank and repeated names are dropped");
        assertEquals(true, crm.get("enabled"));
        tools.save(admin, null, entry("quotes", "a2a", "https://agents.example.com/quotes", "Sales"), null);

        // bad values are refused with what to write instead
        assertEquals("CR.BAD_INPUT", code(() -> tools.save(admin, null, entry("my crm", "mcp", local, "Finance"), null)));
        assertEquals("CR.BAD_INPUT", code(() -> tools.save(admin, null, entry("crm2", "rest", local, "Finance"), null)));
        assertEquals("OUTSIDE.NOT_HTTPS", code(() -> tools.save(admin, null, entry("crm2", "mcp", "http://8.8.8.8/mcp", "Finance"), null)));
        assertEquals("OUTSIDE.BAD_ADDRESS", code(() -> tools.save(admin, null, entry("crm2", "mcp", "https://me:pw@crm.example.com/mcp", "Finance"), null)));
        assertEquals("CR.BAD_INPUT", code(() -> tools.save(admin, null, entry("crm2", "mcp", local, "Finance", "token_ref", "just-a-token"), null)));
        assertEquals("CR.BAD_INPUT", code(() -> tools.save(admin, null, entry("crm2", "mcp", local, "Finance", "tools", List.of("drop table;")), null)));
        assertEquals("CR.CONFLICT", code(() -> tools.save(admin, null, entry("CRM", "mcp", local, "HR"), null)), "names are unique without regard to case");

        // seeing needs View on the folder; managing needs the permission and Manage on the folder
        cr.platform.saveRole(admin, "tool_keeper", "Keeps outside tools", List.of("repo.view", "outside_tools.manage"), null);
        cr.createUser(admin, "tina", "Tina", "tool_keeper", null);
        cr.createUser(admin, "vic", "Vic", "viewer", null);
        cr.folders.setPermissions(admin, "Finance", List.of(Map.of("principal", "user:tina", "access", "view")), null);
        cr.folders.setPermissions(admin, "HR", List.of(Map.of("principal", "user:tina", "access", "manage")), null);
        ControlRoom.User tina = user("tina"), vic = user("vic");
        List<Map<String, Object>> seenByTina = (List<Map<String, Object>>) tools.list(tina).get("tools");
        assertEquals(List.of("crm", "quotes"), seenByTina.stream().map(m -> m.get("name")).toList());
        assertEquals(false, seenByTina.get(0).get("can_manage"), "View on Finance only");
        assertEquals("CR.FORBIDDEN", code(() -> tools.save(tina, (String) crm.get("id"), entry("crm", "mcp", local, "Finance"), null)));
        assertEquals("CR.FORBIDDEN", code(() -> tools.save(tina, null, entry("hr-tools", "mcp", local, "Finance"), null)));
        Map<String, Object> hr = tools.save(tina, null, entry("hr-tools", "mcp", local, "HR"), null);
        assertEquals("CR.FORBIDDEN", code(() -> tools.save(tina, (String) hr.get("id"), entry("hr-tools", "mcp", local, "Finance"), null)), "moving it needs Manage on the new folder too");
        List<Map<String, Object>> seenByVic = (List<Map<String, Object>>) tools.list(vic).get("tools");
        assertEquals(List.of("quotes"), seenByVic.stream().map(m -> m.get("name")).toList(), "Finance and HR are not his");
        assertEquals(false, tools.list(vic).get("can_manage"));
        assertEquals("CR.FORBIDDEN", code(() -> tools.setEnabled(vic, (String) seenByVic.get(0).get("id"), false, null)));

        // a run gets an entry from its folder or below, switched on, with the token as a vault reference
        Map<String, Object> got = tools.forRun(Map.of("bot_path", "Finance/Payments/Pay.flow.json"), "CRM");
        assertEquals(Map.of("$credential", "Finance/crm/token"), got.get("token"));
        assertEquals("mcp", got.get("kind"));
        assertEquals(List.of("delete_customer"), got.get("approval_tools"));
        assertEquals("OUTSIDE.NOT_FOR_FOLDER", code(() -> tools.forRun(Map.of("bot_path", "HR/Onboard.flow.json"), "crm")));
        assertEquals("OUTSIDE.NOT_FOR_FOLDER", code(() -> tools.forRun(Map.of("bot_path", "Finance_old/Old.flow.json"), "crm")), "a folder beside it with a longer name");
        assertEquals("OUTSIDE.NOT_FOUND", code(() -> tools.forRun(Map.of("bot_path", "Finance/Pay.flow.json"), "nope")));
        tools.setEnabled(admin, (String) crm.get("id"), false, null);
        assertEquals("OUTSIDE.SWITCHED_OFF", code(() -> tools.forRun(Map.of("bot_path", "Finance/Pay.flow.json"), "crm")));
        tools.setEnabled(admin, (String) crm.get("id"), true, null);

        // Test connection lists the MCP server's tools; a failure is an answer, not an error
        Map<String, Object> plain = tools.save(admin, null, entry("crm-open", "mcp", local, "Finance"), null);
        Map<String, Object> tested = tools.test(admin, (String) plain.get("id"), null);
        assertEquals(true, tested.get("ok"), String.valueOf(tested));
        assertEquals(List.of("lookup_customer"), tested.get("tools"));
        Map<String, Object> agent = tools.save(admin, null, entry("quoter", "a2a", "http://127.0.0.1:" + mcp.getAddress().getPort() + "/a2a", "Sales"), null);
        Map<String, Object> card = tools.test(admin, (String) agent.get("id"), null);
        assertEquals(true, card.get("ok"), String.valueOf(card));
        assertEquals(Map.of("name", "Quotes", "version", "2.1", "description", "Prices furniture orders."), card.get("agent"));
        assertEquals(List.of("Quote"), card.get("skills"));
        Map<String, Object> down = tools.save(admin, null, entry("down", "mcp", "http://127.0.0.1:9/mcp", "Finance"), null);
        Map<String, Object> failed = tools.test(admin, (String) down.get("id"), null);
        assertEquals(false, failed.get("ok"));
        assertEquals("MCP.UNREACHABLE", failed.get("code"));

        // every change is in the Audit trail; deleting needs Manage too
        assertEquals("CR.FORBIDDEN", code(() -> tools.delete(tina, (String) crm.get("id"), null)));
        tools.delete(admin, (String) down.get("id"), null);
        for (String action : List.of("outside_tool.create", "outside_tool.disable", "outside_tool.enable", "outside_tool.test", "outside_tool.delete"))
            assertFalse(db.query("SELECT seq FROM audit WHERE action = ?", action).isEmpty(), action);
    }

    @Test void outsideToolsAreNotTakenForToolAgents() {   // 4.9d: mcp:NAME and a2a:NAME in sensitive_tools are not agents to bundle
        Map<String, Object> flow = Map.of("steps", List.of(Map.of("id", "s1", "action", "ooa.ai_agent/run",
                "args", Map.of("tools", List.of("refund_order"), "sensitive_tools", List.of("refund_order", "mcp:crm", "a2a:quotes"), "outside_tools", List.of("crm", "quotes")))));
        assertEquals(List.of("refund_order"), ControlRoom.childBotIds(flow));
    }
}
