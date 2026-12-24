package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Manage review 22 Dec 2026, Connections and Shared data: model connection keys need the saver's vault use and a
 * confirmed host change (CN1); seeing connections is its own permission and viewers see no keys (CN2); app connection
 * headers as names and values, vault headers, hidden values (CN4, CN5); where a model connection is used (CN6); a model
 * name kept unavailable (CN7); app connection tests and last use (CN10); shared values created apart from changes
 * (SD2), type changes confirmed (SD3), deletes refused while used and when missing (SD4), versions with restore
 * (SD5), the size limit (SD7), description, paging and CSV (SD9).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ManageReviewConnectionsTest {
    Db db;
    ControlRoom cr;
    ControlRoom.User admin, bob, carl, dave, vera;

    interface Executable { void run() throws Exception; }
    static String code(Executable e) { return assertThrows(OoaException.class, e::run).code(); }
    static OoaException error(Executable e) { return assertThrows(OoaException.class, e::run); }

    @SuppressWarnings("unchecked")
    static Map<String, Object> json(String s) { return (Map<String, Object>) JsonLite.parse(s); }

    /** An agent whose step names a connection and reads a shared value. */
    static Map<String, Object> agent(String id, String connection, String global) {
        return json("{\"kind\":\"TaskBot\",\"id\":\"" + id + "\",\"name\":\"" + id + "\",\"description\":\"t\",\"variables\":[{\"name\":\"x\",\"type\":\"String\"}],"
                + "\"steps\":[{\"id\":\"1\",\"action\":\"core/set\",\"connection\":\"" + connection + "\",\"args\":{\"variable\":\"x\",\"value\":\"$global." + global + "$\"}}]}");
    }

    ControlRoom.User real(String name) { return ControlRoom.user(db.one("SELECT * FROM users WHERE username = ?", name)); }

    static Map<String, Object> conn(String name, Object... more) {
        Map<String, Object> c = new LinkedHashMap<>(Map.of("name", name, "provider", "openai", "model", "gpt-4o-mini"));
        for (int i = 0; i < more.length; i += 2) c.put((String) more[i], more[i + 1]);
        return c;
    }

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-manage-conn");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        cr.platform.createRole(admin, "model_mgr", "Manages model connections", List.of("connections.manage"), null);
        cr.platform.createRole(admin, "model_viewer", "Sees model connections", List.of("connections.view"), null);
        RepositoryLifecycleTest.person(cr, admin, "bob", "viewer");
        RepositoryLifecycleTest.person(cr, admin, "carl", "model_mgr");
        RepositoryLifecycleTest.person(cr, admin, "dave", "model_mgr");
        RepositoryLifecycleTest.person(cr, admin, "vera", "model_viewer");
        bob = real("bob"); carl = real("carl"); dave = real("dave"); vera = real("vera");
        cr.createLocker(admin, "keys", "Model keys", "user:dave,user:admin", null);
        cr.setCredential(admin, "keys", "openai", "key", "sk-test", null);
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    @Test @Order(1)
    void cn1KeysNeedTheSaversVaultUseAndAHostChangeIsConfirmed() {
        // carl manages connections but does not use the vault folder: he may not point a connection at its key
        assertEquals("VAULT.DENIED", code(() -> cr.platform.saveModelConnection(carl, conn("gpt", "key_ref", "keys/openai/key"), null)));
        assertNull(db.one("SELECT name FROM model_connections WHERE name = 'gpt'"));
        cr.platform.saveModelConnection(dave, conn("gpt", "key_ref", "keys/openai/key", "base_url", "https://api.openai.com/v1"), null);
        // the same key at the same host saves without the check; carl can change the description
        cr.platform.saveModelConnection(carl, conn("gpt", "key_ref", "keys/openai/key", "base_url", "https://api.openai.com/v1", "description", "Main"), null);
        // ... but not send the key elsewhere
        assertEquals("VAULT.DENIED", code(() -> cr.platform.saveModelConnection(carl, conn("gpt", "key_ref", "keys/openai/key", "base_url", "https://evil.example.net/v1"), null)));
        OoaException confirm = error(() -> cr.platform.saveModelConnection(dave, conn("gpt", "key_ref", "keys/openai/key", "base_url", "https://proxy.example.org/v1"), null));
        assertEquals("CR.CONFIRM", confirm.code());
        assertTrue(confirm.getMessage().contains("proxy.example.org") && confirm.getMessage().contains("api.openai.com"), confirm.getMessage());
        cr.platform.saveModelConnection(dave, conn("gpt", "key_ref", "keys/openai/key", "base_url", "https://proxy.example.org/v1", "confirm_host_change", true), null);
        Map<String, Object> audit = db.one("SELECT details FROM audit WHERE action = 'connection.save' AND object_id = 'gpt' ORDER BY seq DESC LIMIT 1");
        assertTrue(String.valueOf(audit.get("details")).contains("base_url_before"), String.valueOf(audit.get("details")));
        // the optional list of model hosts holds on premises too
        cr.platform.updateSettings(admin, Map.of("ai_model_hosts", "api.openai.com, *.openai.azure.com"), null);
        assertEquals("CR.FORBIDDEN", code(() -> cr.platform.saveModelConnection(admin, conn("other", "base_url", "https://models.example.com/v1"), null)));
        cr.platform.saveModelConnection(admin, conn("azure", "provider", "azure_openai", "base_url", "https://acme.openai.azure.com"), null);
        cr.platform.updateSettings(admin, Map.of("ai_model_hosts", ""), null);
    }

    @Test @Order(2)
    void cn2SeeingConnectionsIsItsOwnPermissionAndViewersSeeNoKeys() {
        assertEquals("CR.FORBIDDEN", code(() -> cr.platform.modelConnections(bob)), "the read-only viewer role does not see model connections");
        Map<String, Object> seen = cr.platform.modelConnections(vera).stream().filter(c -> "gpt".equals(c.get("name"))).findFirst().orElseThrow();
        assertNull(seen.get("key_ref"));
        assertNull(seen.get("base_url"));
        assertEquals(true, seen.get("hidden"));
        Map<String, Object> managed = cr.platform.modelConnections(carl).stream().filter(c -> "gpt".equals(c.get("name"))).findFirst().orElseThrow();
        assertEquals("keys/openai/key", managed.get("key_ref"), "managers see the key reference");
        assertTrue(cr.can(carl, "connections.manage"));
        assertEquals("CR.FORBIDDEN", code(() -> cr.connectionRules.requireView(bob)));
        assertTrue(Rbac.all().contains("connections.view"));
        assertFalse(Rbac.allowed("viewer", "connections.view") || Rbac.allowed("bot_runner", "connections.view") || Rbac.allowed("bot_creator", "connections.view"));
        // the paged list
        Map<String, Object> page = ControlRoom.page("connections", ConnectionRules.filtered(cr.platform.modelConnections(admin), Map.of("q", "azure")), Map.of("offset", "0", "limit", "10"));
        assertEquals(1, page.get("total"));
    }

    @Test @Order(3)
    void cn6DeletingAModelConnectionListsWhatUsesIt() {
        cr.aiGateway.saveAlias(admin, "document-extract", Map.of("connection", "azure"), null);
        OoaException used = error(() -> cr.platform.deleteModelConnection(admin, "azure", null));
        assertEquals("CR.IN_USE", used.code());
        assertTrue(used.getMessage().contains("model name document-extract"), used.getMessage());
        cr.checkin(admin, "Ops/Ask.flow.json", agent("ask", "gpt", "none"), "v1", true, null);
        Map<String, Object> u = cr.connectionRules.usedBy(admin, "gpt");
        assertEquals(List.of("Ops/Ask.flow.json"), u.get("agents"));
        assertEquals("CR.IN_USE", code(() -> cr.platform.deleteModelConnection(admin, "gpt", null)));
        cr.platform.saveModelConnection(admin, conn("spare"), null);
        cr.platform.deleteModelConnection(admin, "spare", null);
    }

    @Test @Order(4)
    void cn7AModelNameMayBeKeptUnavailable() {
        Map<String, Object> after = cr.connectionRules.afterDelete(admin, "document-extract");
        assertNotNull(after.get("defaultConnection"));
        assertTrue(after.containsKey("local"));
        cr.connectionRules.setUnavailable(admin, "document-extract", true, null);
        assertEquals("AI.UNAVAILABLE", code(() -> cr.aiGateway.route("document-extract", null)));
        assertEquals(true, cr.aiGateway.aliases().get(0).get("unavailable"));
        assertEquals("CR.FORBIDDEN", code(() -> cr.connectionRules.setUnavailable(vera, "document-extract", false, null)));
        cr.connectionRules.setUnavailable(admin, "document-extract", false, null);
        assertEquals(List.of("azure"), cr.aiGateway.route("document-extract", null));
    }

    @Test @Order(5)
    @SuppressWarnings("unchecked")
    void cn4cn5HeadersAreNamesAndValuesAndHiddenFromViewers() {
        cr.saveConnection(admin, "Orders API", json("{\"package\":\"ooa.rest\",\"values\":{\"base_url\":\"https://api.acme.test/v2\",\"headers\":{\"X-Team\":\"ap\"}},"
                + "\"credentials\":{\"headers.X-Api-Key\":\"keys/openai/key\"}}"), null);
        Map<String, Object> asAdmin = cr.connections(admin).get(0);
        assertEquals(Map.of("X-Team", "ap"), ((Map<String, Object>) asAdmin.get("values")).get("headers"));
        assertEquals("keys/openai/key", ((Map<String, Object>) asAdmin.get("credentials")).get("headers.X-Api-Key"));
        Map<String, Object> asViewer = cr.connections(bob).get(0);
        assertEquals(Map.of("X-Team", SharedData.HIDDEN), ((Map<String, Object>) asViewer.get("values")).get("headers"), "header values are hidden from the viewer role");
        assertEquals(true, asViewer.get("headers_hidden"));
        // a hidden value sent back keeps the stored one; [object Object] is refused
        cr.saveConnection(admin, "Orders API", json("{\"package\":\"ooa.rest\",\"values\":{\"headers\":{\"X-Team\":\"" + SharedData.HIDDEN + "\",\"X-Other\":\"1\"}}}"), null);
        assertEquals(Map.of("X-Team", "ap", "X-Other", "1"), ((Map<String, Object>) cr.connections(admin).get(0).get("values")).get("headers"));
        assertEquals("CR.BAD_INPUT", code(() -> cr.saveConnection(admin, "Orders API", json("{\"package\":\"ooa.rest\",\"values\":{\"headers\":{\"X-Team\":\"[object Object]\"}}}"), null)));
        assertEquals("CR.BAD_INPUT", code(() -> cr.saveConnection(admin, "Orders API", json("{\"package\":\"ooa.rest\",\"values\":{\"headers\":{\"Bad Name\":\"x\"}}}"), null)));
        assertEquals("CR.CONFLICT", code(() -> cr.sharedData.saveConnection(admin, "orders api", json("{\"package\":\"ooa.rest\",\"create\":true}"), null)), "names are unique in any case");
    }

    @Test @Order(6)
    @SuppressWarnings("unchecked")
    void cn10TestsAndLastUse() {
        // the tester must use the vault folder; an unreachable address fails the address check
        Map<String, Object> asCarlLike = cr.sharedData.testConnection(admin, null, json("{\"package\":\"ooa.rest\",\"values\":{\"base_url\":\"http://127.0.0.1:1/x\"},"
                + "\"credentials\":{\"bearer_token\":\"keys/openai/key\",\"basic_password\":\"nowhere/x/y\"}}"), null);
        assertEquals(false, asCarlLike.get("ok"));
        List<Map<String, Object>> checks = (List<Map<String, Object>>) asCarlLike.get("checks");
        assertEquals(true, checks.get(0).get("ok"), String.valueOf(checks));
        assertEquals(false, checks.get(1).get("ok"));
        assertEquals(false, checks.get(2).get("ok"));
        // a saved connection keeps its last test
        cr.saveConnection(admin, "Vault only", json("{\"package\":\"ooa.rest\",\"credentials\":{\"bearer_token\":\"keys/openai/key\"}}"), null);
        assertEquals(true, cr.sharedData.testConnection(admin, "Vault only", null, null).get("ok"));
        Map<String, Object> row = db.one("SELECT last_test, last_test_ok FROM connections WHERE name = 'Vault only'");
        assertNotNull(row.get("last_test"));
        assertEquals(true, row.get("last_test_ok"));
        // a job naming a connection marks it used
        cr.sharedData.markUsed(agent("a", "Vault only", "x"));
        assertNotNull(db.one("SELECT last_used FROM connections WHERE name = 'Vault only'").get("last_used"));
        assertEquals("CR.FORBIDDEN", code(() -> cr.sharedData.testConnection(bob, "Vault only", null, null)));
    }

    @Test @Order(7)
    void sd4sd5ConnectionsUsedByAgentsStayAndDeletedOnesCanBeRestored() {
        cr.checkin(admin, "Ops/Orders.flow.json", agent("orders", "Orders API", "none"), "v1", true, null);
        OoaException used = error(() -> cr.deleteConnection(admin, "Orders API", null));
        assertEquals("CR.IN_USE", used.code());
        assertTrue(used.getMessage().contains("Ops/Orders.flow.json"));
        assertEquals("CR.NOT_FOUND", code(() -> cr.deleteConnection(admin, "No such", null)));
        cr.deleteConnection(admin, "Vault only", null);
        List<Map<String, Object>> versions = cr.sharedData.history(admin, "connection", "Vault only");
        assertEquals("delete", versions.get(0).get("action"));
        cr.sharedData.restore(admin, "connection", "Vault only", (String) versions.get(0).get("id"), false, null);
        assertNotNull(db.one("SELECT name FROM connections WHERE name = 'Vault only'"));
        assertEquals("CR.FORBIDDEN", code(() -> cr.sharedData.history(bob, "connection", "Vault only")));
    }

    @Test @Order(8)
    void sd2sd7sd9CreateAndUpdateAreApartAndValuesHaveALimit() {
        cr.sharedData.setGlobal(admin, "Region", "EU", null, "text", "Where data stays", false, "create", null);
        assertEquals("CR.CONFLICT", code(() -> cr.sharedData.setGlobal(admin, "Region", "US", null, "text", null, false, "create", null)), "create never overwrites");
        assertEquals("CR.CONFLICT", code(() -> cr.sharedData.setGlobal(admin, "region", "US", null, null, null, false, "upsert", null)), "names are unique in any case");
        assertEquals("CR.NOT_FOUND", code(() -> cr.sharedData.setGlobal(admin, "Nope", 1, null, "number", null, false, "update", null)));
        assertEquals("EU", JsonLite.parse((String) db.one("SELECT json_value FROM global_values WHERE name = 'Region'").get("json_value")));
        assertEquals("Where data stays", db.one("SELECT description FROM global_values WHERE name = 'Region'").get("description"));
        String big = "x".repeat(100_001);
        assertEquals("CR.TOO_LARGE", code(() -> cr.setGlobal(admin, "Big", big, null, "text", null)), "a clear message, not a database error");
        // the paged list and the CSV
        Map<String, Object> page = cr.sharedData.globalsPage(admin, Map.of("q", "data stays", "offset", "0", "limit", "5"));
        assertEquals(1, page.get("total"));
        assertTrue(cr.sharedData.globalsCsv(admin).contains("Region,text,EU,false,Where data stays"));
        Map<String, Object> preview = cr.sharedData.importGlobals(admin, "name,type,value\nRegion,text,US\nfresh,number,12\nbad name,text,x\n", false, null);
        assertEquals(1, preview.get("errors"));
        assertEquals("EU", JsonLite.parse((String) db.one("SELECT json_value FROM global_values WHERE name = 'Region'").get("json_value")), "a preview saves nothing");
        Map<String, Object> done = cr.sharedData.importGlobals(admin, "name,type,value\nRegion,text,US\nfresh,number,12\n", true, null);
        assertEquals(2, done.get("saved"));
        assertEquals("US", JsonLite.parse((String) db.one("SELECT json_value FROM global_values WHERE name = 'Region'").get("json_value")));
    }

    @Test @Order(9)
    void sd3ATypeChangeThatDropsValuesIsConfirmed() {
        cr.setGlobal(admin, "folder", "D:/Reports", true, "text", null);
        cr.setMyGlobal(bob, "folder", "D:/Bob", null);
        String team = (String) cr.teams.save(admin, null, "sales", "Sales", null).get("id");
        cr.setTeamGlobal(admin, "folder", team, "D:/Sales", null);
        OoaException ask = error(() -> cr.sharedData.setGlobal(admin, "folder", 7, null, "number", null, false, "update", null));
        assertEquals("CR.CONFIRM", ask.code());
        assertTrue(ask.getMessage().contains("1 team value") && ask.getMessage().contains("1 personal value"), ask.getMessage());
        assertEquals(1, cr.count("SELECT COUNT(*) AS n FROM team_global_values WHERE name = 'folder'"), "nothing is removed before the confirmation");
        cr.sharedData.setGlobal(admin, "folder", 7, null, "number", null, true, "update", null);
        assertEquals(0, cr.count("SELECT COUNT(*) AS n FROM team_global_values WHERE name = 'folder'"));
        assertEquals(0, cr.count("SELECT COUNT(*) AS n FROM user_global_values WHERE name = 'folder'"));
    }

    @Test @Order(10)
    void sd4sd5SharedValuesReadByAgentsStayAndKeepTheirHistory() {
        cr.setGlobal(admin, "limit", 10, null, "number", null);
        cr.setGlobal(admin, "limit", 20, null, null, null);
        cr.checkin(admin, "Ops/Limit.flow.json", agent("limit_reader", "none", "limit"), "v1", true, null);
        assertEquals("CR.IN_USE", code(() -> cr.deleteGlobal(admin, "limit", null)));
        assertEquals(List.of("Ops/Limit.flow.json"), cr.sharedData.globalUsedBy(admin, "limit").get("agents"));
        assertEquals("CR.NOT_FOUND", code(() -> cr.deleteGlobal(admin, "never_was", null)), "deleting a missing value says so");
        List<Map<String, Object>> versions = cr.sharedData.history(admin, "global", "limit");
        assertEquals(2, versions.size());
        cr.sharedData.restore(admin, "global", "limit", (String) versions.get(1).get("id"), false, null);
        assertEquals(new java.math.BigDecimal("10"), new java.math.BigDecimal(String.valueOf(JsonLite.parse((String) db.one("SELECT json_value FROM global_values WHERE name = 'limit'").get("json_value")))));
        assertEquals(3, cr.sharedData.history(admin, "global", "limit").size());
        // a value no agent reads is deleted and can be brought back
        cr.setGlobal(admin, "spare", "x", null, "text", null);
        cr.deleteGlobal(admin, "spare", null);
        String deleted = (String) cr.sharedData.history(admin, "global", "spare").get(0).get("id");
        cr.sharedData.restore(admin, "global", "spare", deleted, false, null);
        assertNotNull(db.one("SELECT name FROM global_values WHERE name = 'spare'"));
    }
}
