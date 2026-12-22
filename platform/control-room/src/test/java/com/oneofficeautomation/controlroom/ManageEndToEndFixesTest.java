package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.function.Executable;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The end-to-end check of the Manage pages (23 Dec 2026): one test per defect it found. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ManageEndToEndFixesTest {
    static final String OPEN = "Ops/Reader.flow.json", HIDDEN = "Secret/Reader.flow.json";
    Db db; ControlRoom cr; ControlRoomServer server; ControlRoom.User admin, mona;

    static OoaException error(Executable e) { return assertThrows(OoaException.class, e); }
    static String code(Executable e) { return error(e).code(); }

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-manage-e2e");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        server = new ControlRoomServer(cr, "127.0.0.1", 0);
        server.start();
        admin = RepositoryLifecycleTest.boot(cr);
        cr.platform.saveRole(admin, "shared_mgr", "Manages shared data", List.of("repo.view", "globals.view", "globals.manage", "connections.view", "connections.manage"), null);
        mona = RepositoryLifecycleTest.person(cr, admin, "mona", "shared_mgr");
        for (String p : List.of(OPEN, HIDDEN)) cr.checkin(admin, p, reader(p.startsWith("Ops") ? "open_reader" : "hidden_reader"), "v1", true, null);
        cr.folders.setPermissions(admin, "Secret", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
        cr.createLocker(admin, "Keys", "Keys", "user:admin", null);
        cr.setCredential(admin, "Keys", "model", "key", "k-1", null);
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); server.stop(); db.close(); }

    /** An agent that reads $global.shared_dir and names the connections crm (saved) and brain (model). */
    @SuppressWarnings("unchecked")
    static Map<String, Object> reader(String id) {
        return (Map<String, Object>) JsonLite.parse("{\"kind\":\"TaskBot\",\"id\":\"" + id + "\",\"name\":\"" + id + "\",\"description\":\"t\",\"variables\":[{\"name\":\"x\",\"type\":\"String\"}],\"steps\":["
                + "{\"id\":\"1\",\"action\":\"core/set\",\"connection\":\"crm\",\"args\":{\"variable\":\"x\",\"value\":\"$global.shared_dir$\"}},"
                + "{\"id\":\"2\",\"action\":\"core/set\",\"connection\":\"brain\",\"args\":{\"variable\":\"x\",\"value\":\"y\"}}]}");
    }

    String lastDetails(String action, String object) {
        return String.valueOf(db.one("SELECT details FROM audit WHERE action = ? AND object_id = ? ORDER BY seq DESC LIMIT 1", action, object).get("details"));
    }

    static Map<String, Object> model(String name, Object... more) {
        Map<String, Object> c = new LinkedHashMap<>(Map.of("name", name, "provider", "openai", "model", "m-1"));
        for (int i = 0; i < more.length; i += 2) c.put((String) more[i], more[i + 1]);
        return c;
    }

    @Test void d01ARefusedCredentialSaveChangesNothing() {
        cr.setCredential(admin, "Keys", "erp", "password", "s3cret", null);
        Map<String, Object> clear = Map.of("password", Map.of("masked", false));
        assertEquals("CR.NOT_FOUND", code(() -> cr.vaultAdmin.saveCredential(admin, "Keys", "erp", Map.of("attributes_info", clear, "description", "New", "owner", "nobody"), null)));
        assertEquals("CR.BAD_INPUT", code(() -> cr.vaultAdmin.saveCredential(admin, "Keys", "erp", Map.of("attributes_info", clear, "expires", "31/31/2026"), null)));
        assertEquals("CR.BAD_INPUT", code(() -> cr.vaultAdmin.saveCredential(admin, "Keys", "erp", Map.of("attributes_info", clear, "values_now", Map.of("password", "typed"), "expires", "nope"), null)));
        assertEquals("s3cret", cr.credentialForUser(admin, "Keys/erp/password", "test"), "the stored value is still there");
        assertNull(db.one("SELECT description FROM credential_meta WHERE locker = ? AND name = ?", "Keys", "erp").get("description"));
        assertNull(db.one("SELECT seq FROM audit WHERE action = 'credential.save' AND object_id = 'Keys/erp'"));
        // and one that is accepted clears the value, says so and is recorded
        assertEquals(List.of("password"), cr.vaultAdmin.saveCredential(admin, "Keys", "erp", Map.of("attributes_info", clear), null));
        assertTrue(lastDetails("credential.save", "Keys/erp").contains("values_cleared"));
        assertEquals(true, cr.audit.verify().get("valid"));
    }

    @Test void d02AKeyGoesToAnotherPortOrOverHttpOnlyWithUseOfItsFolder() {
        String at = "https://models.example.com/v1";
        cr.platform.saveModelConnection(admin, model("safe", "key_ref", "Keys/model/key", "base_url", at), null);
        for (String other : List.of("https://models.example.com:8443/v1", "http://models.example.com/v1", ""))
            assertEquals("VAULT.DENIED", code(() -> cr.platform.saveModelConnection(mona, model("safe", "key_ref", "Keys/model/key", "base_url", other), null)), other);
        assertEquals("VAULT.DENIED", code(() -> cr.platform.saveModelConnection(mona, model("safe", "provider", "anthropic", "key_ref", "Keys/model/key", "base_url", ""), null)));
        OoaException ask = error(() -> cr.platform.saveModelConnection(admin, model("safe", "key_ref", "Keys/model/key", "base_url", "http://models.example.com/v1"), null));
        assertEquals("CR.CONFIRM", ask.code());
        assertTrue(ask.getMessage().contains("http://models.example.com instead of https://models.example.com"), ask.getMessage());
        // the usual port written out is the same place; another path is too, and is recorded
        cr.platform.saveModelConnection(mona, model("safe", "key_ref", "Keys/model/key", "base_url", "https://models.example.com:443/v2"), null);
        assertTrue(lastDetails("connection.save", "safe").contains("base_url_before"));
        cr.platform.saveModelConnection(admin, model("safe", "key_ref", "Keys/model/key", "base_url", "https://models.example.com:8443/v1", "confirm_host_change", true), null);
        assertTrue(lastDetails("connection.save", "safe").contains(":8443"));
    }

    @Test void d03UsedByCountsAgentsOfHiddenFoldersWithoutNamingThem() {
        cr.sharedData.setGlobal(admin, "shared_dir", "x", false, "text", null, false, "create", null);
        cr.sharedData.saveConnection(admin, "crm", Map.of("package", "ooa.rest", "values", Map.of()), null);
        cr.platform.saveModelConnection(admin, model("brain"), null);
        for (Map<String, Object> u : List.of(cr.sharedData.globalUsedBy(mona, "shared_dir"), cr.sharedData.connectionUsedBy(mona, "crm"), cr.connectionRules.usedBy(mona, "brain"))) {
            assertEquals(List.of(OPEN), u.get("agents"));
            assertEquals(1, u.get("hidden"));
        }
        assertEquals(List.of(OPEN, HIDDEN), cr.sharedData.globalUsedBy(admin, "shared_dir").get("agents"));
        for (OoaException e : List.of(error(() -> cr.sharedData.deleteGlobal(mona, "shared_dir", null)), error(() -> cr.sharedData.deleteConnection(mona, "crm", null)),
                error(() -> cr.platform.deleteModelConnection(mona, "brain", null)))) {
            assertEquals("CR.IN_USE", e.code());
            assertFalse(JsonLite.write(e.toMap()).contains("Secret/"), e.getMessage());
            assertTrue(e.getMessage().contains("1 agent in folders you cannot see"), e.getMessage());
        }
    }

    @Test void d04And05ATakenNameIsRefusedInPlainWordsInAnyCase() {
        cr.createUser(admin, "Nora", "Nora", "viewer", null);
        String team = (String) cr.teams.save(admin, null, "Payables", "", null).get("id");
        cr.createLocker(admin, "Shared", "", null, null);
        cr.platform.saveModelConnection(admin, model("Main"), null);
        cr.sharedData.saveConnection(admin, "Desk", Map.of("package", "ooa.rest"), null);
        for (String n : List.of("Nora", "nora")) assertEquals("A user called 'Nora' already exists", error(() -> cr.createUser(admin, n, null, "viewer", null)).getMessage());
        for (String n : List.of("Payables", "PAYABLES")) assertEquals("A team called 'Payables' already exists", error(() -> cr.teams.save(admin, null, n, "", null)).getMessage());
        for (String n : List.of("Shared", "shared")) assertEquals("A vault folder called 'Shared' already exists", error(() -> cr.createLocker(admin, n, "", null, null)).getMessage());
        assertEquals("CR.CONFLICT", code(() -> cr.platform.saveModelConnection(admin, model("main"), null)));
        assertEquals("CR.CONFLICT", code(() -> cr.sharedData.saveConnection(admin, "desk", Map.of("package", "ooa.rest"), null)));
        // the one that is there is still changed by its own name
        cr.platform.saveModelConnection(admin, model("Main", "description", "The main one"), null);
        cr.teams.save(admin, team, "Payables", "Pays", null);
    }

    @Test void d08EnabledIsTrueOrFalse() {
        cr.createUser(admin, "enid", null, "viewer", null);
        String id = (String) db.one("SELECT id FROM users WHERE username = 'enid'").get("id");
        assertEquals("CR.BAD_INPUT", code(() -> cr.updateUser(admin, id, Map.of("enabled", "banana"), null)));
        assertEquals(true, db.one("SELECT enabled FROM users WHERE id = ?", id).get("enabled"));
        cr.updateUser(admin, id, Map.of("enabled", false), null);
        assertEquals(false, db.one("SELECT enabled FROM users WHERE id = ?", id).get("enabled"));
    }

    @Test void d09ARefusedImportLineIsNotReportedAsCreated() {
        Map<String, Object> r = cr.people.importUsers(admin, "username,role\nivy,viewer\nivy,viewer\n", true, false, null);
        List<?> rows = (List<?>) r.get("rows");
        assertEquals(1, ((Number) r.get("created")).intValue());
        assertEquals("created", ((Map<?, ?>) rows.get(0)).get("status"));
        assertEquals("error", ((Map<?, ?>) rows.get(1)).get("status"));
        assertFalse(((Map<?, ?>) rows.get(1)).containsKey("temporary_password"));
        assertEquals(1L, cr.count("SELECT COUNT(*) AS n FROM audit WHERE action = 'user.create' AND object_id = 'ivy'"));
    }

    @Test void d10TurningOwnValuesOffSaysHowManyGo() {
        cr.sharedData.setGlobal(admin, "own_dir", "x", true, "text", null, false, "create", null);
        cr.setMyGlobal(admin, "own_dir", "mine", null);
        OoaException ask = error(() -> cr.sharedData.setGlobal(admin, "own_dir", "x", false, "text", null, false, "update", null));
        assertEquals("CR.CONFIRM", ask.code());
        assertTrue(ask.getMessage().contains("removes 1 personal value"), ask.getMessage());
        assertEquals(1L, cr.count("SELECT COUNT(*) AS n FROM user_global_values WHERE name = 'own_dir'"));
        cr.sharedData.setGlobal(admin, "own_dir", "x", false, "text", null, true, "update", null);
        assertEquals(0L, cr.count("SELECT COUNT(*) AS n FROM user_global_values WHERE name = 'own_dir'"));
        assertTrue(lastDetails("global.set", "own_dir").contains("personal_values_removed"));
    }

    @Test @SuppressWarnings("unchecked")
    void d11TheImportPreviewFlagsWhatTheImportWouldRefuse() {
        cr.sharedData.setGlobal(admin, "man_val", "x", null, "text", null, false, "create", null);
        String csv = "name,value,changeable\nMAN_VAL,1,\nnew_one,1,\nNEW_ONE,2,\nodd,1,maybe\n";
        for (boolean apply : new boolean[]{false, true}) {
            List<Map<String, Object>> rows = (List<Map<String, Object>>) cr.sharedData.importGlobals(admin, csv, apply, null).get("rows");
            assertTrue(String.valueOf(rows.get(0).get("error")).contains("already called 'man_val'"), rows.toString());
            assertNull(rows.get(1).get("error"));
            assertTrue(String.valueOf(rows.get(2).get("error")).contains("in the file twice"), rows.toString());
            assertNotNull(rows.get(3).get("error"));
        }
    }

    @Test void d12TheExportComesBackUnchanged() {
        Map<String, String> values = Map.of("csv_formula", "=1+1", "csv_quoted", "'=1+1", "csv_minus", "-5", "csv_plain", "it's, fine");
        values.forEach((n, v) -> cr.sharedData.setGlobal(admin, n, v, null, "text", "+note", false, "create", null));
        String csv = cr.sharedData.globalsCsv(admin);
        assertFalse(csv.contains("\r\n\r\n"), "no blank lines");
        assertTrue(csv.contains("'=1+1"), "a spreadsheet still reads it as text");
        assertEquals(0, cr.sharedData.importGlobals(admin, csv, true, null).get("errors"));
        values.forEach((n, v) -> {
            Map<String, Object> g = db.one("SELECT json_value, description FROM global_values WHERE name = ?", n);
            assertEquals(v, JsonLite.parse((String) g.get("json_value")));
            assertEquals("+note", g.get("description"));
        });
    }

    @Test void d15And20ValuesOfTheWrongKindAreTheCallersToCorrect() throws Exception {
        String token = (String) cr.login("admin", "Admin-Passw0rd-2026", null).get("token");
        String team = (String) cr.teams.save(admin, null, "Kinds", "", null).get("id");
        String uid = (String) db.one("SELECT id FROM users WHERE username = 'mona'").get("id");
        for (String[] r : new String[][]{{"POST", "users", "{\"username\":\"norole\"}"}, {"PATCH", "users/" + uid, "{\"enabled\":\"banana\"}"}, {"PATCH", "teams/" + team + "/members", "{\"add\":\"x\"}"},
                {"POST", "users/import", "{\"csv\":5}"}, {"POST", "globals/import", "{\"csv\":5}"}, {"POST", "license", "{\"content\":5}"}, {"POST", "vault/credentials/delete", "{\"items\":\"x\",\"reason\":\"test\"}"},
                {"POST", "settings/reset", "{\"name\":5}"}, {"POST", "templates/catalogue", "{\"text\":5}"}, {"PUT", "vault/my-value", "{\"locker\":\"Keys\",\"name\":\"model\",\"attribute\":\"key\",\"value\":5}"},
                {"PUT", "lockers/Keys/model/key", "{\"value\":5}"},
                {"POST", "globals", "{\"name\":\"no_value\"}"}, {"PUT", "globals/no_value", "{\"type\":\"text\"}"}}) {
            HttpRequest q = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/api/" + r[1])).header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                    .method(r[0], HttpRequest.BodyPublishers.ofString(r[2])).build();
            HttpResponse<String> a = HttpClient.newHttpClient().send(q, HttpResponse.BodyHandlers.ofString());
            assertEquals(400, a.statusCode(), r[0] + " " + r[1] + " " + r[2] + ": " + a.statusCode() + " " + a.body());
        }
        assertNull(db.one("SELECT name FROM global_values WHERE name = 'no_value'"));
    }

    @Test void d16AModelAddressIsAWebAddress() {
        for (String bad : List.of("not a url", "ftp://models.example.com", "models.example.com/v1", "https://", "https://me:pw@models.example.com"))
            assertEquals("CR.BAD_INPUT", code(() -> cr.platform.saveModelConnection(admin, model("odd", "base_url", bad), null)), bad);
        cr.platform.saveModelConnection(admin, model("own", "provider", "openai_compatible", "base_url", "http://localhost:11434"), null);
    }

    @Test void d17AnAppConnectionNamesOnlySecretsTheSaverMayUse() {
        Map<String, Object> c = Map.of("package", "ooa.rest", "values", Map.of("base_url", "https://api.example.com"), "credentials", Map.of("token", "Keys/model/key"));
        assertEquals("VAULT.DENIED", code(() -> cr.sharedData.saveConnection(mona, "api", c, null)));
        cr.sharedData.saveConnection(admin, "api", c, null);
        Map<String, Object> described = new HashMap<>(c);
        described.put("description", "Orders");
        cr.sharedData.saveConnection(mona, "api", described, null);   // the same secret at the same address
        Map<String, Object> moved = new HashMap<>(c);
        moved.put("values", Map.of("base_url", "https://elsewhere.example.net"));
        assertEquals("VAULT.DENIED", code(() -> cr.sharedData.saveConnection(mona, "api", moved, null)));
    }

    @Test void d18AVaultThatRefusesTheConnectionSaysSo() {
        assertEquals("the connection was refused", com.oneofficeautomation.controlroom.vault.VaultWords.why(new java.net.ConnectException()));
    }

    @Test void d19AToolkitRangeIsCheckedInPlainWords() {
        String pid = (String) FirstPartyPackages.registry().allManifests().get(0).get("id");
        OoaException e = error(() -> cr.platform.updateToolkitRange(admin, pid, "zz", null, null));
        assertEquals("CR.BAD_INPUT", e.code());
        assertEquals("'zz' is not a version range", e.getMessage());
    }

    /** The vault's own where-used list: the same rule as the other used-by lists. */
    @Test void d03bWhereUsedNamesOnlyWhatThePersonMaySee() {
        cr.createLocker(admin, "Team", "Shared", "user:mona", null);
        cr.setCredential(admin, "Team", "mail", "password", "pw", null);
        for (String p : List.of("Ops/Uses.flow.json", "Secret/Uses.flow.json"))
            cr.checkin(admin, p, reader(p.startsWith("Ops") ? "uses_open" : "uses_hidden").entrySet().stream().collect(java.util.stream.Collectors.toMap(Map.Entry::getKey,
                    e -> e.getKey().equals("steps") ? List.of(Map.of("id", "1", "action", "core/set", "args", Map.of("variable", "x", "value", "Team/mail/password"))) : e.getValue())), "v1", true, null);
        assertEquals(2, cr.vaultAdmin.whereUsed(admin, "Team", "mail").size());
        List<Object> names = cr.vaultAdmin.whereUsed(mona, "Team", "mail").stream().map(u -> u.get("name")).toList();
        assertEquals(List.of("Ops/Uses.flow.json", "1 agent in folders you cannot see"), names);
    }
}
