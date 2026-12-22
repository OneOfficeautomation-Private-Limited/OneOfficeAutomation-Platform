package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.modules.lowcode.*;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The apps upgrades of 20 Dec 2026: drafts and versions (A6), sharing with people, teams and roles (A12), new field
 * types and their checks (A8, A9), new actions and row buttons (A10, A11), friendly errors (A20), export, import and
 * copies (A14), embed link limits (A15), the registry's switches (A24) and usage (A13).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AppsUpgradesTest {
    Db db; ControlRoom cr; ControlRoom.User admin, vic, cara, rob;
    Apps apps; DataStore data;

    @BeforeAll void start() throws Exception {
        Path dir = Files.createTempDirectory("ooa-apps-up");
        db = Db.embedded(dir);
        cr = new ControlRoom(db, dir, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        cr.createUser(admin, "vic", "Vic Viewer", "viewer", null);
        cr.createUser(admin, "cara", "Cara Creator", "bot_creator", null);
        cr.createUser(admin, "rob", "Rob Runner", "bot_runner", null);
        vic = new ControlRoom.User("vic", "vic", "viewer", "Vic Viewer", false);
        cara = new ControlRoom.User("cara", "cara", "bot_creator", "Cara Creator", false);
        rob = new ControlRoom.User("rob", "rob", "bot_runner", "Rob Runner", false);
        apps = cr.modules.service(Apps.class);
        data = cr.modules.service(DataStore.class);
        data.saveEntity(admin, null, Map.of("name", "Orders", "fields", List.of(Map.of("name", "customer", "type", "text", "required", true, "unique", true),
            Map.of("name", "amount", "type", "number"), Map.of("name", "status", "type", "text"))), null);
    }
    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    static Map<String, Object> comp(String id, String kind, Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>(Map.of("id", id, "kind", kind));
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    static Map<String, Object> page(Object... comps) { return Map.of("pages", List.of(Map.of("id", "main", "title", "Main", "components", List.of(comps)))); }

    Map<String, Object> orders() {
        return page(
            comp("c", "input", "name", "customer", "label", "Customer name", "required", true),
            comp("q", "input", "name", "qty", "type", "number", "min", 1, "max", 100),
            comp("p", "input", "name", "price", "type", "currency", "currency", "EUR"),
            comp("t", "input", "name", "total", "type", "calculated", "formula", "{qty} * {price}", "decimals", 2),
            comp("m", "input", "name", "mail", "type", "email", "show_when", Map.of("field", "customer", "op", "not_empty")),
            comp("save", "button", "label", "Save", "show_outputs", true, "action", Map.of("kind", "create_record", "entity", "Orders",
                "values", Map.of("customer", "{customer}", "amount", "{total}"), "success", "Saved {customer}.")),
            comp("list", "records", "entity", "Orders", "limit", 2, "sort", "customer", "export", true,
                "filters", List.of(Map.of("field", "customer", "op", "contains", "value", "{customer}")),
                "row_buttons", List.of(
                    Map.of("id", "done", "label", "Mark done", "action", Map.of("kind", "update_record", "entity", "Orders", "record", "{row_id}", "values", Map.of("status", "done"))),
                    Map.of("id", "drop", "label", "Delete", "confirm", "Delete this order?", "action", Map.of("kind", "delete_record", "entity", "Orders", "record", "{row_id}")))),
            comp("go", "button", "label", "Open", "action", Map.of("kind", "open_link", "url", "https://crm.acme.example/c/{customer}")));
    }

    @Test @SuppressWarnings("unchecked")
    void draftsVersionsAndRestore() {
        Map<String, Object> made = apps.save(cara, null, Map.of("name", "Drafts", "draft", true, "definition", page(comp("t", "text", "text", "First"))), null);
        String id = (String) made.get("id");
        assertEquals("draft", made.get("status"));
        assertEquals(0, made.get("version"));
        assertTrue(apps.list(vic).stream().noneMatch(a -> a.get("id").equals(id)), "a never-published app is not shown to its users");
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> apps.get(vic, id)).code());

        apps.publish(cara, id, Map.of("comment", "first"), null);
        apps.save(cara, id, Map.of("name", "Drafts", "draft", true, "definition", page(comp("t", "text", "text", "Second"))), null);
        Map<String, Object> asUser = apps.get(vic, id, true);
        assertEquals("First", text(asUser), "its users always get the published version");
        assertEquals("Second", text(apps.get(cara, id, true)), "its makers preview the draft");
        assertEquals(true, apps.get(cara, id).get("has_draft"));

        apps.publish(cara, id, Map.of("comment", "second"), null);
        AppVersions versions = cr.modules.service(AppVersions.class);
        List<Map<String, Object>> vs = versions.list(cara, id);
        assertEquals(List.of(2, 1), vs.stream().map(v -> ((Number) v.get("version")).intValue()).toList());
        assertEquals("cara", vs.get(0).get("published_by"));
        assertEquals(true, vs.get(0).get("live"));
        assertEquals("First", text(versions.get(cara, id, "1")));
        versions.restore(cara, id, "1", null);
        assertEquals("First", text(apps.get(vic, id)));
        assertEquals(3, ((Number) apps.get(cara, id).get("version")).intValue(), "a restore is published as a new version");
        assertEquals("Restored version 1", versions.list(cara, id).get(0).get("comment"));
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> versions.list(vic, id)).code());
        apps.delete(cara, id, null);
        assertEquals(0, cr.count("SELECT COUNT(*) AS n FROM app_versions WHERE app_id = ?", id));
    }

    @SuppressWarnings("unchecked")
    static String text(Map<String, Object> app) {
        Map<String, Object> def = (Map<String, Object>) app.get("definition");
        return (String) ((Map<String, Object>) ((List<Object>) ((Map<String, Object>) ((List<Object>) def.get("pages")).get(0)).get("components")).get(0)).get("text");
    }

    @Test
    void sharingWithPeopleTeamsAndRolesAndWhoMayChange() {
        String team = (String) cr.teams.save(admin, null, "ops_team", "Operations", null).get("id");
        cr.teams.setMembers(admin, team, List.of(Map.of("username", "rob")), null);
        String id = (String) apps.save(cara, null, Map.of("name", "Shared", "may_use", List.of("team:ops_team"), "editors", List.of("user:cara"),
            "definition", page(comp("t", "text", "text", "Hi"))), null).get("id");
        assertTrue(apps.list(rob, true).stream().anyMatch(a -> a.get("id").equals(id)), "a team member gets it in My apps");
        assertTrue(apps.list(vic, true).stream().noneMatch(a -> a.get("id").equals(id)));
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> apps.get(vic, id)).code());
        assertEquals("CR.NOT_FOUND", assertThrows(OoaException.class, () -> apps.save(cara, id, Map.of("name", "Shared", "may_use", List.of("team:nobody"),
            "definition", page(comp("t", "text", "text", "Hi"))), null)).code());
        // another app maker, not among those who may change it
        cr.createUser(admin, "cleo", "Cleo Creator", "bot_creator", null);
        ControlRoom.User cleo = new ControlRoom.User("cleo", "cleo", "bot_creator", "Cleo Creator", false);
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> apps.save(cleo, id, Map.of("name", "Shared", "definition", page(comp("t", "text", "text", "X"))), null)).code());
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> apps.get(cleo, id)).code(), "run review M1: neither shared with them nor theirs to change");
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> apps.save(cara, id, Map.of("name", "Shared", "editors", List.of("user:cleo"),
            "definition", page(comp("t", "text", "text", "X"))), null)).code(), "the saver keeps themselves among the editors");
        // apps of before: bare role names are read as roles
        assertEquals(List.of("role:bot_runner"), apps.save(cara, id, Map.of("name", "Shared", "audience", List.of("bot_runner"),
            "definition", page(comp("t", "text", "text", "X"))), null).get("may_use"));
        apps.delete(cara, id, null);
    }

    @Test @SuppressWarnings("unchecked")
    void fieldsActionsRowButtonsAndFriendlyErrors() {
        String id = (String) apps.save(cara, null, Map.of("name", "Orders app", "definition", orders()), null).get("id");
        int before = ((Number) apps.recordsPage(vic, id, "list", Map.of()).get("total")).intValue(); // other tests share the Orders entity
        // A9: the server checks the fields again
        assertEquals("APP.FIELD", assertThrows(OoaException.class, () -> apps.act(vic, id, Map.of("component", "save", "fields", Map.of("qty", "2")), null)).code(), "required");
        OoaException tooMany = assertThrows(OoaException.class, () -> apps.act(vic, id, Map.of("component", "save", "fields", Map.of("customer", "ACME", "qty", "500")), null));
        assertEquals("qty", tooMany.details().get("field"));
        assertEquals("APP.FIELD", assertThrows(OoaException.class, () -> apps.act(vic, id, Map.of("component", "save", "fields", Map.of("customer", "ACME", "mail", "nope")), null)).code());
        // the total is worked out on the server, whatever the browser sends
        Map<String, Object> r = apps.act(vic, id, Map.of("component", "save", "fields", Map.of("customer", "ACME", "qty", "3", "price", "2.5", "total", "999")), null);
        assertEquals("Saved ACME.", r.get("message"));
        assertEquals(0, new java.math.BigDecimal("7.5").compareTo(new java.math.BigDecimal(String.valueOf(((Map<String, Object>) r.get("outputs")).get("amount")))), "3 x 2.5, not the 999 the browser sent");
        assertTrue(((List<Object>) r.get("refresh")).contains("Orders"), "Records lists of the entity refresh (A1)");
        // A20: a duplicate names the app's field, never a record id
        OoaException dup = assertThrows(OoaException.class, () -> apps.act(vic, id, Map.of("component", "save", "fields", Map.of("customer", "ACME")), null));
        assertEquals("Customer name: another record already has this value", dup.getMessage());
        assertFalse(String.valueOf(dup.suggestedFix()).contains("rec_"));
        assertEquals("customer", dup.details().get("field"));
        apps.act(vic, id, Map.of("component", "save", "fields", Map.of("customer", "Globex")), null);
        apps.act(vic, id, Map.of("component", "save", "fields", Map.of("customer", "Initech")), null);
        // A11: paging, sorting both ways, a filter from a field
        Map<String, Object> page1 = apps.recordsPage(vic, id, "list", Map.of());
        assertEquals(before + 3, page1.get("total"));
        assertEquals(2, ((List<Object>) page1.get("records")).size());
        Map<String, Object> desc = apps.recordsPage(vic, id, "list", Map.of("desc", "1", "page", "1"));
        assertEquals("Initech", ((Map<String, Object>) ((Map<String, Object>) ((List<Object>) desc.get("records")).get(0)).get("data")).get("customer"));
        assertEquals(1, apps.recordsPage(vic, id, "list", Map.of("v.customer", "glo")).get("total"));
        String csv = new String(apps.recordsCsv(vic, id, "list", Map.of(), null), StandardCharsets.UTF_8);
        assertTrue(csv.startsWith("customer,amount,status") && csv.contains("Globex"), csv);
        // row buttons act on a row the list shows
        String globex = (String) ((Map<String, Object>) ((List<Object>) apps.recordsPage(vic, id, "list", Map.of("v.customer", "Globex")).get("records")).get(0)).get("id");
        apps.act(vic, id, Map.of("component", "list", "row_button", "done", "record", globex, "fields", Map.of()), null);
        assertEquals("done", ((Map<String, Object>) data.record(data.entity("Orders"), globex).get("data")).get("status"));
        assertEquals("APP.NO_RECORD", assertThrows(OoaException.class, () -> apps.act(vic, id, Map.of("component", "list", "row_button", "done", "record", globex,
            "fields", Map.of("customer", "Initech")), null)).code(), "not a row the filtered list shows");
        apps.act(vic, id, Map.of("component", "list", "row_button", "drop", "record", globex, "fields", Map.of()), null);
        assertEquals(before + 2, apps.recordsPage(vic, id, "list", Map.of()).get("total"));
        assertEquals("https://crm.acme.example/c/ACME", apps.act(vic, id, Map.of("component", "go", "fields", Map.of("customer", "ACME")), null).get("link"));
        // A13: presses in the last 30 days
        assertTrue(((Number) apps.list(cara).stream().filter(a -> a.get("id").equals(id)).findFirst().orElseThrow().get("used_30d")).longValue() >= 5);
        Map<String, Object> usage = cr.modules.service(AppUsage.class).usage(cara, id);
        assertTrue(((Number) usage.get("total")).longValue() >= 5);
        assertEquals("vic", ((Map<String, Object>) ((List<Object>) usage.get("people")).get(0)).get("name"));
        apps.delete(cara, id, null);
    }

    @Test
    void savingChecksNewPartsAndTheRegistrySwitches() {
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> apps.save(cara, null, Map.of("name", "Flow", "definition",
            page(comp("b", "button", "label", "Go", "action", Map.of("kind", "start_workflow")))), null)).code(), "an action that is not available is refused");
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> apps.save(cara, null, Map.of("name", "Calc", "definition",
            page(comp("t", "input", "name", "total", "type", "calculated", "formula", "{nobody} * 2"))), null)).code());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> apps.save(cara, null, Map.of("name", "Colour", "definition",
            Map.of("pages", List.of(Map.of("id", "p", "components", List.of())), "settings", Map.of("accent", "blue"))), null)).code());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> apps.save(cara, null, Map.of("name", "Sort", "definition",
            page(comp("l", "records", "entity", "Orders", "sort", "nothing"))), null)).code(), "a list sorted by a field the entity lacks");
        Map<String, Object> described = cr.modules.service(AppRegistry.class).describe();
        assertTrue(String.valueOf(described.get("actions")).contains("start_workflow"));
        cr.platform.updateSettings(admin, Map.of(AppRegistry.SETTING, "action:open_link"), null);
        try {
            assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> apps.save(cara, null, Map.of("name", "Link", "definition",
                page(comp("b", "button", "label", "Go", "action", Map.of("kind", "open_link", "url", "https://acme.example")))), null)).code(), "a switched-off action");
        } finally { cr.platform.updateSettings(admin, Map.of(AppRegistry.SETTING, ""), null); }
        assertNotNull(apps.save(cara, null, Map.of("name", "Link", "definition",
            page(comp("b", "button", "label", "Go", "action", Map.of("kind", "open_link", "url", "https://acme.example")))), null).get("id"));
    }

    @Test @SuppressWarnings("unchecked")
    void exportImportAndCopies() {
        String id = (String) apps.save(cara, null, Map.of("name", "Movable", "folder", "Finance/AP", "may_use", List.of("role:viewer", "user:cara"),
            "definition", page(comp("l", "records", "entity", "Orders"),
                comp("b", "button", "label", "Queue", "action", Map.of("kind", "create_record", "entity", "Orders", "values", Map.of())))), null).get("id");
        AppTransfer transfer = cr.modules.service(AppTransfer.class);
        Map<String, Object> file = transfer.export(cara, id, false, null);
        assertEquals("ooa-app", file.get("format"));
        assertEquals(List.of("Orders"), ((Map<String, Object>) file.get("needs")).get("entities"));
        Map<String, Object> roundTrip = (Map<String, Object>) JsonLite.parse(JsonLite.write(file));
        Map<String, Object> check = transfer.importApp(cara, Map.of("file", roundTrip, "check", true), null);
        assertEquals(true, check.get("name_taken"));
        assertEquals(List.of(), check.get("missing"));
        Map<String, Object> imported = transfer.importApp(cara, Map.of("file", roundTrip, "name", "Movable 2"), null);
        Map<String, Object> app = (Map<String, Object>) imported.get("app");
        assertEquals("draft", app.get("status"), "an imported app arrives as a draft");
        assertEquals("Finance/AP", app.get("folder"));
        // what is missing here is reported, and the import refused
        Map<String, Object> other = new LinkedHashMap<>(roundTrip);
        Map<String, Object> a = new LinkedHashMap<>((Map<String, Object>) roundTrip.get("app"));
        a.put("definition", page(comp("l", "records", "entity", "Suppliers")));
        other.put("app", a);
        Map<String, Object> missing = transfer.importApp(cara, Map.of("file", other, "name", "X", "check", true), null);
        assertEquals(List.of(Map.of("kind", "entity", "name", "Suppliers")), missing.get("missing"));
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> transfer.importApp(cara, Map.of("file", other, "name", "X"), null)).code());
        Map<String, Object> copy = transfer.duplicate(cara, id, Map.of(), null);
        assertEquals("Movable (copy)", copy.get("name"));
        assertEquals("draft", copy.get("status"));
    }

    @Test @SuppressWarnings("unchecked")
    void embedLinksExpireActAsANarrowerRoleAndCountTheirUses() {
        String id = (String) apps.save(cara, null, Map.of("name", "Embedded", "definition", page(
            comp("c", "input", "name", "customer"), comp("s", "input", "name", "status"),
            comp("save", "button", "label", "Save", "action", Map.of("kind", "create_record", "entity", "Orders", "values", Map.of("customer", "{customer}", "status", "{status}"))))), null).get("id");
        AppEmbeds embeds = cr.modules.service(AppEmbeds.class);
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> embeds.make(cara, id, Map.of("name", "Old", "origins", "https://crm.acme.example", "expires", "2020-01-01"), null)).code());
        Map<String, Object> open = embeds.make(cara, id, Map.of("name", "Fields", "origins", "https://crm.acme.example", "expires", "2099-12-31", "allowed_fields", List.of("customer")), null);
        embeds.act((String) open.get("id"), (String) open.get("key"), Map.of("component", "save", "fields", Map.of("customer", "Embed Co", "status", "vip")), null);
        Map<String, Object> listed = embeds.list(cara, id).get(0);
        assertEquals(1, ((Number) listed.get("uses")).intValue());
        assertEquals("cara", listed.get("created_by"));
        assertEquals(List.of("customer"), listed.get("allowed_fields"));
        Map<String, Object> made = data.records(admin, "Orders", Map.of("q", "Embed Co"));
        assertNull(((Map<String, Object>) ((Map<String, Object>) ((List<Object>) made.get("records")).get(0)).get("data")).get("status"), "a field the link may not fill is dropped");
        // acting as viewers: they may not add records, so neither may the link
        Map<String, Object> narrow = embeds.make(cara, id, Map.of("name", "Narrow", "origins", "https://crm.acme.example", "act_as", "viewer"), null);
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> embeds.act((String) narrow.get("id"), (String) narrow.get("key"),
            Map.of("component", "save", "fields", Map.of("customer", "Narrow Co")), null)).code());
        // an expired link stops working
        db.update("UPDATE app_embeds SET expires = ? WHERE id = ?", java.time.Instant.now().minusSeconds(60), open.get("id"));
        assertEquals("CR.UNAUTHENTICATED", assertThrows(OoaException.class, () -> embeds.app((String) open.get("id"), (String) open.get("key"))).code());
    }
}
