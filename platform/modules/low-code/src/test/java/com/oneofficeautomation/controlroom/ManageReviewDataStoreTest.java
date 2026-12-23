package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.modules.lowcode.DataStore;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Manage review 22 Dec 2026: data store folder limits for people (SD1), where used (SD4, SD6), record history (SD5), paging (SD8). */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ManageReviewDataStoreTest {
    Db db; ControlRoom cr; ControlRoom.User admin, cara, hana;
    DataStore data;

    @BeforeAll void start() throws Exception {
        Path dir = Files.createTempDirectory("ooa-data-review");
        db = Db.embedded(dir);
        cr = new ControlRoom(db, dir, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        cr.createUser(admin, "cara", "Cara Creator", "bot_creator", null);
        cr.createUser(admin, "hana", "Hana HR", "bot_creator", null);
        cara = new ControlRoom.User("cara", "cara", "bot_creator", "Cara Creator", false);
        hana = new ControlRoom.User("hana", "hana", "bot_creator", "Hana HR", false);
        data = cr.modules.service(DataStore.class);
    }
    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    static Map<String, Object> field(String name, boolean unique) { return Map.of("name", name, "type", "text", "required", false, "unique", unique); }

    @SuppressWarnings("unchecked")
    static Map<String, Object> usingEntity(String id, String entity) {
        return (Map<String, Object>) JsonLite.parse("{\"kind\":\"TaskBot\",\"id\":\"" + id + "\",\"name\":\"" + id + "\",\"description\":\"t\",\"variables\":[],"
                + "\"steps\":[{\"id\":\"1\",\"action\":\"ooa.data/get_record\",\"args\":{\"entity\":\"" + entity + "\",\"id\":\"x\"}}]}");
    }

    @Test @SuppressWarnings("unchecked")
    void peopleKeepToTheFoldersTheyMayUse() {
        cr.folders.create(admin, "HR", "", null);
        Map<String, Object> pay = data.saveEntity(admin, null, Map.of("name", "Payroll", "folder", "HR", "fields", List.of(field("name", false))), null);
        Map<String, Object> bkt = data.saveBucket(admin, null, Map.of("name", "HR files", "folder", "HR"), null);
        data.saveRecord(admin, "Payroll", null, Map.of("data", Map.of("name", "Secret")), null);
        data.upload(admin, "HR files", "a.txt", "x".getBytes(StandardCharsets.UTF_8), null);
        cr.folders.setPermissions(admin, "HR", List.of(Map.of("principal", "user:hana", "access", "edit")), null);
        try {
            // cara is not named on HR: she does not see its entity or bucket, and cannot read or change them
            assertTrue(data.entities(cara).stream().noneMatch(e -> "Payroll".equals(e.get("name"))));
            assertTrue(data.buckets(cara).stream().noneMatch(b -> "HR files".equals(b.get("name"))));
            assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> data.records(cara, "Payroll", Map.of())).code());
            assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> data.saveRecord(cara, "Payroll", null, Map.of("data", Map.of("name", "X")), null)).code());
            assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> data.download(cara, "HR files", "a.txt")).code());
            assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> data.files(cara, "HR files", "")).code());
            assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> data.upload(cara, "HR files", "b.txt", new byte[1], null)).code());
            // hana has Edit: she reads and changes records, but cannot define or delete the entity (that needs Manage)
            assertEquals(1L, ((Number) data.records(hana, "Payroll", Map.of()).get("total")).longValue());
            Map<String, Object> h = data.entities(hana).stream().filter(e -> "Payroll".equals(e.get("name"))).findFirst().orElseThrow();
            assertEquals(true, h.get("can_edit"));
            data.saveRecord(hana, "Payroll", null, Map.of("data", Map.of("name", "Hana's")), null);
            // deleting needs Edit on the folder too
            assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> data.deleteRecord(cara, "Payroll", "nope", null)).code());
        } finally {
            cr.folders.setPermissions(admin, "HR", List.of(), null);
        }
        data.deleteBucket(admin, (String) bkt.get("id"), null);
        data.deleteEntity(admin, (String) pay.get("id"), null);
    }

    @Test
    void entitiesAndBucketsMoveWithTheirFolder() {
        cr.folders.create(admin, "Legal", "", null);
        cr.folders.create(admin, "Legal/Cases", "", null);
        cr.folders.create(admin, "Legal2", "", null);
        cr.folders.setPermissions(admin, "Legal", List.of(Map.of("principal", "user:hana", "access", "edit")), null);
        data.saveEntity(admin, null, Map.of("name", "Contracts", "folder", "Legal", "fields", List.of(field("name", false))), null);
        data.saveEntity(admin, null, Map.of("name", "Hearings", "folder", "Legal/Cases", "fields", List.of(field("name", false))), null);
        data.saveEntity(admin, null, Map.of("name", "Neighbour", "folder", "Legal2", "fields", List.of(field("name", false))), null);
        data.saveBucket(admin, null, Map.of("name", "Case files", "folder", "Legal/Cases"), null);

        Map<String, Object> r = cr.folders.rename(admin, "Legal", "Law/Office", null);

        assertEquals("Law/Office", data.entity("Contracts").get("folder"));
        assertEquals("Law/Office/Cases", data.entity("Hearings").get("folder"));
        assertEquals("Legal2", data.entity("Neighbour").get("folder"), "a folder whose name only starts the same stays");
        assertEquals("Law/Office/Cases", db.one("SELECT folder FROM buckets WHERE name = ?", "Case files").get("folder"));
        // the folder's limits hold for its data: cara still does not see it, hana still does
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> data.records(cara, "Contracts", Map.of())).code());
        assertTrue(data.entities(cara).stream().noneMatch(e -> List.of("Contracts", "Hearings").contains(e.get("name"))));
        assertTrue(data.entities(hana).stream().anyMatch(e -> "Contracts".equals(e.get("name"))));
        assertEquals(Map.of("entities", 2, "buckets", 1), r.get("moved"));
        assertEquals(Map.of(), cr.folders.rename(admin, "Law/Office/Cases", "Law/Office/Cases", null).get("moved"));
    }

    @Test
    void hiddenAgentsAreCountedNotNamed() {
        Map<String, Object> e = data.saveEntity(admin, null, Map.of("name", "Parts", "fields", List.of(field("name", false))), null);
        cr.checkin(admin, "Stock/Open.flow.json", usingEntity("parts_open", "Parts"), "v1", true, null);
        cr.checkin(admin, "Closed/Hidden.flow.json", usingEntity("parts_hidden", "Parts"), "v1", true, null);
        cr.folders.setPermissions(admin, "Closed", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
        Map<String, Object> u = data.entityUsedBy(cara, "Parts");
        assertEquals(List.of("Stock/Open.flow.json"), u.get("agents"));
        assertEquals(1, u.get("hidden"));
        assertEquals(2, ((List<?>) data.entityUsedBy(admin, "Parts").get("agents")).size());
        data.saveBucket(admin, null, Map.of("name", "Part files"), null);
        assertEquals(0, data.bucketUsedBy(cara, "Part files").get("hidden"));
        assertEquals("CR.IN_USE", assertThrows(OoaException.class, () -> data.deleteEntity(admin, (String) e.get("id"), null)).code());
    }

    @Test
    void aSearchReadsTheValuesNotTheFieldNames() {
        data.saveEntity(admin, null, Map.of("name", "Finds", "fields", List.of(field("code", false), field("note", false))), null);
        data.saveRecord(admin, "Finds", null, Map.of("data", Map.of("code", "A-1", "note", "50% off")), null);
        data.saveRecord(admin, "Finds", null, Map.of("data", Map.of("code", "B-2", "note", "mail me@example.com")), null);
        Map<String, Integer> found = new LinkedHashMap<>();
        for (String q : List.of("%", "@", "@@@", "code", "a-1", "mail example", "off", "")) found.put(q, (Integer) data.records(admin, "Finds", Map.of("q", q)).get("total"));
        assertEquals(Map.of("%", 1, "@", 1, "@@@", 0, "code", 0, "a-1", 1, "mail example", 1, "off", 1, "", 2), found);
        Map<String, Object> sorted = data.records(admin, "Finds", Map.of("q", "-", "sort", "code", "desc", "true", "limit", "1"));
        assertEquals(2, sorted.get("total"));
        assertEquals(1, ((List<?>) sorted.get("records")).size());
    }

    @Test
    void aDryRunFindsRowsThatClashWithEachOther() {
        data.saveEntity(admin, null, Map.of("name", "Codes", "fields", List.of(field("code", true))), null);
        Map<String, Object> r = data.importRecords(admin, "Codes", Map.of("dry_run", true, "rows", List.of(Map.of("code", "X1"), Map.of("code", "x1"), Map.of("code", "X2"))), null);
        List<?> rows = (List<?>) r.get("results");
        assertEquals(List.of(true, false, true), rows.stream().map(x -> ((Map<?, ?>) x).get("ok")).toList());
        assertTrue(String.valueOf(((Map<?, ?>) rows.get(1)).get("error")).contains("Row 1 of the file"));
    }

    @Test
    void thingsAreKeptOnlyInFoldersThatExistAndASizeIsANumber() {
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> data.saveEntity(admin, null, Map.of("name", "Lost", "folder", "No/Such", "fields", List.of(field("name", false))), null)).code());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> data.saveBucket(admin, null, Map.of("name", "Lost", "folder", "No/Such"), null)).code());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> data.saveBucket(admin, null, Map.of("name", "Big", "max_mb", "abc"), null)).code());
        assertTrue(data.entities(admin).stream().noneMatch(x -> "Lost".equals(x.get("name"))));
    }

    @Test
    void anEntityAgentsUseKeepsItsNameAndIsNotDeleted() {
        Map<String, Object> e = data.saveEntity(admin, null, Map.of("name", "Vendors", "fields", List.of(field("name", false))), null);
        cr.checkin(admin, "Finance/Pay.flow.json", usingEntity("pay", "vendors"), "v1", true, null);
        assertEquals(List.of("Finance/Pay.flow.json"), data.entityUsedBy(admin, "Vendors").get("agents"));
        OoaException rename = assertThrows(OoaException.class, () -> data.saveEntity(admin, (String) e.get("id"), Map.of("name", "Suppliers", "fields", List.of(field("name", false))), null));
        assertEquals("CR.IN_USE", rename.code());
        assertTrue(rename.getMessage().contains("Finance/Pay.flow.json"));
        // other changes (description, a case change of the name) are fine
        data.saveEntity(admin, (String) e.get("id"), Map.of("name", "VENDORS", "description", "who we pay", "fields", List.of(field("name", false))), null);
        assertEquals("CR.IN_USE", assertThrows(OoaException.class, () -> data.deleteEntity(admin, (String) e.get("id"), null)).code());
        // once the agent names another entity, the delete goes through
        cr.checkout(admin, "Finance/Pay.flow.json", null);
        cr.checkin(admin, "Finance/Pay.flow.json", usingEntity("pay", "Other"), "v2", true, null);
        data.deleteEntity(admin, (String) e.get("id"), null);
    }

    @Test @SuppressWarnings("unchecked")
    void recordsKeepTheirHistoryAndComeBackAfterADelete() {
        Map<String, Object> e = data.saveEntity(admin, null, Map.of("name", "Cases", "fields", List.of(field("title", true))), null);
        Map<String, Object> r = data.saveRecord(admin, "Cases", null, Map.of("data", Map.of("title", "First")), null);
        String id = (String) r.get("id");
        data.saveRecord(cara, "Cases", id, Map.of("data", Map.of("title", "Second")), null);
        data.deleteRecord(cara, "Cases", id, null);
        List<Map<String, Object>> h = data.recordHistory(admin, "Cases", id);
        assertEquals(List.of("delete", "update", "create"), h.stream().map(v -> v.get("action")).toList());
        assertEquals("cara", h.get(0).get("changed_by"));
        // put the first version back: the record returns with the same id
        String first = (String) h.get(2).get("id");
        Map<String, Object> back = data.restoreRecord(admin, "Cases", id, Map.of("version", first), null);
        assertEquals("First", ((Map<String, Object>) back.get("data")).get("title"));
        assertEquals(id, back.get("id"));
        assertEquals("restore", data.recordHistory(admin, "Cases", id).get(0).get("action"));
        assertEquals("CR.NOT_FOUND", assertThrows(OoaException.class, () -> data.restoreRecord(admin, "Cases", id, Map.of("version", "ver_none"), null)).code());
        // bulk delete keeps a version of each
        Map<String, Object> d = data.deleteRecords(admin, "Cases", Map.of("ids", List.of(id, "rec_missing")), null);
        assertEquals(1, d.get("deleted"));
        assertEquals(List.of("rec_missing"), d.get("missing"));
        assertEquals("delete", data.recordHistory(admin, "Cases", id).get(0).get("action"));
        data.deleteEntity(admin, (String) e.get("id"), null);
        assertEquals(0L, ((Number) db.one("SELECT COUNT(*) AS n FROM item_versions WHERE kind = 'data_record'").get("n")).longValue(), "an entity's record history goes with it");
    }

    @Test @SuppressWarnings("unchecked")
    void recordsArePagedSearchedAndImportedOnTheServer() {
        Map<String, Object> e = data.saveEntity(admin, null, Map.of("name", "Orders", "fields", List.of(field("ref", true), field("city", false))), null);
        List<Object> rows = new ArrayList<>();
        for (int i = 1; i <= 25; i++) rows.add(Map.of("ref", "R" + i, "city", i % 5 == 0 ? "Pune" : "Delhi"));
        rows.add(Map.of("ref", "R3", "city", "Twice"));   // clashes with R3
        Map<String, Object> dry = data.importRecords(admin, "Orders", Map.of("rows", rows, "dry_run", true), null);
        assertEquals(0, dry.get("created"));
        assertEquals(0L, ((Number) data.records(admin, "Orders", Map.of()).get("total")).longValue(), "a dry run adds nothing");
        Map<String, Object> done = data.importRecords(admin, "Orders", Map.of("rows", rows), null);
        assertEquals(25, done.get("created"));
        Map<String, Object> last = ((List<Map<String, Object>>) done.get("results")).get(25);
        assertEquals(false, last.get("ok"));
        assertTrue(String.valueOf(last.get("error")).contains("R3"));

        Map<String, Object> page = data.records(admin, "Orders", Map.of("limit", "10", "offset", "20"));
        assertEquals(25L, ((Number) page.get("total")).longValue());
        assertEquals(5, ((List<?>) page.get("records")).size());
        Map<String, Object> pune = data.records(admin, "Orders", Map.of("q", "pune", "sort", "ref", "desc", "true"));
        assertEquals(5L, ((Number) pune.get("total")).longValue());
        assertEquals("R5", ((Map<String, Object>) ((List<Map<String, Object>>) pune.get("records")).get(0).get("data")).get("ref"), "text sorts R5 after R25 and R20");
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> data.records(admin, "Orders", Map.of("limit", "lots"))).code());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> data.records(admin, "Orders", Map.of("offset", "-1"))).code());
        assertEquals("DATA.NO_FIELD", assertThrows(OoaException.class, () -> data.records(admin, "Orders", Map.of("sort", "colour"))).code());
        String csv = new String(data.recordsCsv(admin, "Orders", Map.of("q", "pune")), StandardCharsets.UTF_8);
        assertTrue(csv.startsWith("id,ref,city,created,updated\r\n"));
        assertEquals(6, csv.split("\r\n").length);
        data.deleteEntity(admin, (String) e.get("id"), null);
    }
}
