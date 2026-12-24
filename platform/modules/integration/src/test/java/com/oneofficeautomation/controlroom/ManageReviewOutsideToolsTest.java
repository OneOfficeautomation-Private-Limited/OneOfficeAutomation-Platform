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
 * Manage review (22 Dec 2026) for outside tools: CN3 (a token reference needs use of its vault folder on save; a new
 * address for an entry with a token is confirmed, audited with the old one, and runs wait for a new good test), CN8
 * (rename and delete refused while agents or tool rules name the entry), CN10 (test before save, last test, last use)
 * and CN9 (the list paged on the server).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ManageReviewOutsideToolsTest {
    Db db; ControlRoom cr; ControlRoom.User admin, keeper; OutsideTools tools; HttpServer mcp; String local;

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-outside-review");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        tools = cr.modules.service(OutsideTools.class);
        cr.platform.saveRole(admin, "tool_keeper", "Keeps outside tools", List.of("repo.view", "outside_tools.manage"), null);
        cr.createUser(admin, "kim", "Kim", "tool_keeper", null);
        cr.folders.setPermissions(admin, "", List.of(Map.of("principal", "user:kim", "access", "manage")), null);
        cr.createLocker(admin, "Tools", "Tool tokens", "user:admin,user:kim", null);
        cr.createLocker(admin, "Secret", "Not for keepers", "user:admin", null);
        cr.setCredential(admin, "Tools", "crm", "token", "t-123", null);
        keeper = ControlRoom.user(db.one("SELECT * FROM users WHERE username = ?", "kim"));
        mcp = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mcp.createContext("/mcp", ex -> {
            Map<?, ?> req = (Map<?, ?>) JsonLite.parse(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            Object id = req.get("id");
            if (id == null) { ex.sendResponseHeaders(202, -1); ex.close(); return; }
            Object result = "initialize".equals(req.get("method"))
                    ? Map.of("protocolVersion", "2025-06-18", "serverInfo", Map.of("name", "crm", "version", "2"), "capabilities", Map.of("tools", Map.of()))
                    : Map.of("tools", List.of(Map.of("name", "lookup_customer", "inputSchema", Map.of("type", "object"))));
            byte[] b = JsonLite.write(Map.of("jsonrpc", "2.0", "id", id, "result", result)).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        mcp.start();
        local = "http://127.0.0.1:" + mcp.getAddress().getPort() + "/mcp";
    }

    @AfterAll void stop() { mcp.stop(0); db.close(); }

    static String code(Runnable r) { try { r.run(); return "ok"; } catch (OoaException e) { return e.code(); } }

    @Test
    void anOutsideToolMovesWithItsFolder() {
        cr.folders.create(admin, "Support", "", null);
        cr.folders.create(admin, "Support/Mail", "", null);
        tools.save(admin, null, entry("desk", local, "folder", "Support"), null);
        tools.save(admin, null, entry("post", local, "folder", "Support/Mail"), null);
        Map<String, Object> r = cr.folders.rename(admin, "Support", "Service", null);
        assertEquals("Service", db.one("SELECT folder FROM outside_tools WHERE name = ?", "desk").get("folder"));
        assertEquals("Service/Mail", db.one("SELECT folder FROM outside_tools WHERE name = ?", "post").get("folder"));
        // an agent that moved along still gets its tool
        assertEquals("ok", code(() -> tools.forRun(Map.of("bot_path", "Service/Reply.flow.json", "id", "run_x"), "desk")));
        assertEquals("OUTSIDE.NOT_FOR_FOLDER", code(() -> tools.forRun(Map.of("bot_path", "Support/Reply.flow.json", "id", "run_x"), "desk")));
        assertEquals(Map.of("outside_tools", 2), r.get("moved"));
    }

    static Map<String, Object> entry(String name, String url, Object... more) {
        Map<String, Object> b = new LinkedHashMap<>(Map.of("name", name, "kind", "mcp", "url", url, "folder", ""));
        for (int i = 0; i < more.length; i += 2) b.put((String) more[i], more[i + 1]);
        return b;
    }

    @Test void anEntryIsKeptOnlyInAFolderThatExists() {
        OoaException e = assertThrows(OoaException.class, () -> tools.save(admin, null, entry("lost", local, "folder", "No/Such"), null));
        assertEquals("There is no folder 'No/Such' in the repository", e.getMessage());
    }

    @Test void cn3TokenNeedsVaultUseAndANewAddressIsConfirmedAndTested() {
        // naming a token from a vault folder the saver does not use is refused, on create and on a change of token
        assertEquals("CR.FORBIDDEN", code(() -> tools.save(keeper, null, entry("leak", local, "token_ref", "Secret/db/password"), null)));
        Map<String, Object> crm = tools.save(keeper, null, entry("crm", local, "token_ref", "Tools/crm/token"), null);
        String id = (String) crm.get("id");
        assertEquals("CR.FORBIDDEN", code(() -> tools.save(keeper, id, entry("crm", local, "token_ref", "Secret/db/password"), null)));
        // a new address for an entry with a token needs a confirmation
        assertEquals("OUTSIDE.CONFIRM_ADDRESS", code(() -> tools.save(keeper, id, entry("crm", "https://elsewhere.example.com/mcp", "token_ref", "Tools/crm/token"), null)));
        tools.save(keeper, id, entry("crm", "https://elsewhere.example.com/mcp", "token_ref", "Tools/crm/token", "confirm_address_change", true), null);
        Map<String, Object> audit = db.one("SELECT details FROM audit WHERE action = 'outside_tool.update' AND object_id = ? ORDER BY seq DESC LIMIT 1", id);
        assertTrue(String.valueOf(audit.get("details")).contains(local), "the old address is in the audit: " + audit);
        // runs wait for a good test at the new address
        assertEquals("OUTSIDE.NOT_TESTED", code(() -> tools.forRun(Map.of("bot_path", "Any/A.flow.json"), "crm")));
        assertEquals(false, tools.test(admin, id, null).get("ok"), "elsewhere.example.com does not answer");
        assertEquals("OUTSIDE.NOT_TESTED", code(() -> tools.forRun(Map.of("bot_path", "Any/A.flow.json"), "crm")));
        tools.save(keeper, id, entry("crm", local, "token_ref", "Tools/crm/token", "confirm_address_change", true), null);
        assertEquals(true, tools.test(keeper, id, null).get("ok"));
        assertNotNull(tools.forRun(Map.of("bot_path", "Any/A.flow.json"), "crm").get("token"));
        Map<String, Object> row = db.one("SELECT last_used, last_test, last_test_ok, needs_test FROM outside_tools WHERE id = ?", id);
        assertNotNull(row.get("last_used"));
        assertNotNull(row.get("last_test"));
        assertEquals(true, row.get("last_test_ok"));
        assertEquals(false, row.get("needs_test"));
        // an entry without a token changes its address without a confirmation
        Map<String, Object> open = tools.save(keeper, null, entry("open-one", local), null);
        tools.save(keeper, (String) open.get("id"), entry("open-one", "https://other.example.com/mcp"), null);
    }

    @Test void cn10TestBeforeSaveUsesTheSameChecks() {
        Map<String, Object> ok = tools.testDraft(keeper, Map.of("kind", "mcp", "url", local, "token_ref", "Tools/crm/token", "folder", ""), null);
        assertEquals(true, ok.get("ok"), String.valueOf(ok));
        assertEquals(List.of("lookup_customer"), ok.get("tools"));
        assertEquals("CR.FORBIDDEN", code(() -> tools.testDraft(keeper, Map.of("kind", "mcp", "url", local, "token_ref", "Secret/db/password", "folder", ""), null)));
        Map<String, Object> bad = tools.testDraft(keeper, Map.of("kind", "mcp", "url", "http://8.8.8.8/mcp", "folder", ""), null);
        assertEquals(false, bad.get("ok"));
        assertEquals("OUTSIDE.NOT_HTTPS", bad.get("code"));
        assertFalse(db.query("SELECT seq FROM audit WHERE action = 'outside_tool.test_draft'").isEmpty());
    }

    @Test void cn8RenameAndDeleteAreRefusedWhileUsed() {
        Map<String, Object> quotes = tools.save(admin, null, entry("quotes", local), null);
        Map<String, Object> rules = tools.save(admin, null, entry("ruled", local), null);
        String id = (String) quotes.get("id");
        Map<String, Object> flow = RepositoryLifecycleTest.flow("uses-quotes");
        flow.put("description", "uses an outside tool");
        @SuppressWarnings("unchecked") Map<String, Object> step = (Map<String, Object>) ((List<Object>) flow.get("steps")).get(0);
        ((Map<String, Object>) step.get("args")).put("value", "a2a:QUOTES");   // as a sensitive_tools entry names it
        cr.checkin(admin, "Sales/Quote.flow.json", flow, "v1", true, null);
        db.update("INSERT INTO policies (id, name, kind, rules, folders, created, updated) VALUES (?,?,?,?,?,?,?)", "pol1", "AI rules", "ai",
                JsonLite.write(Map.of("tool_rules", List.of(Map.of("tool", "mcp:ruled", "action", "ask")))), "", ControlRoom.now(), ControlRoom.now());
        assertEquals(List.of("agent Sales/Quote.flow.json"), tools.usedBy(admin, id));
        assertEquals(List.of("policy AI rules"), tools.usedBy(admin, (String) rules.get("id")));
        OoaException e = assertThrows(OoaException.class, () -> tools.delete(admin, id, null));
        assertEquals("CR.IN_USE", e.code());
        assertEquals("CR.IN_USE", code(() -> tools.save(admin, id, entry("quotes-2", local), null)));
        assertEquals("CR.IN_USE", code(() -> tools.delete(admin, (String) rules.get("id"), null)));
        tools.save(admin, id, entry("QUOTES", local, "description", "same name, other case"), null);   // not a rename
        Map<String, Object> free = tools.save(admin, null, entry("unused", local), null);
        tools.save(admin, (String) free.get("id"), entry("unused-2", local), null);
        tools.delete(admin, (String) free.get("id"), null);
    }

    @Test @SuppressWarnings("unchecked") void cn9TheListPagesOnTheServer() {
        for (int i = 0; i < 5; i++) tools.save(admin, null, entry("page-" + i, local, "enabled", i % 2 == 0), null);
        Map<String, Object> p = tools.page(admin, Map.of("q", "page-", "offset", "0", "limit", "2", "sort", "-name"));
        assertEquals(5, p.get("total"));
        assertEquals(List.of("page-4", "page-3"), ((List<Map<String, Object>>) p.get("tools")).stream().map(m -> m.get("name")).toList());
        Map<String, Object> off = tools.page(admin, Map.of("q", "page-", "enabled", "off", "offset", "0"));
        assertEquals(2, off.get("total"));
        Map<String, Object> second = tools.page(admin, Map.of("q", "page-", "offset", "4", "limit", "2", "sort", "name"));
        assertEquals(List.of("page-4"), ((List<Map<String, Object>>) second.get("tools")).stream().map(m -> m.get("name")).toList());
    }
}
