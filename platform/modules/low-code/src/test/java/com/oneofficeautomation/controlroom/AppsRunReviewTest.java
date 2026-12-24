package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.modules.lowcode.AppSubmissions;
import com.oneofficeautomation.modules.lowcode.Apps;
import com.oneofficeautomation.modules.lowcode.DataStore;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Run review part 2, My apps (M1-M11, 21 Dec 2026): who may use an app, the folder right checked at each press, the
 * presser's submissions, request ids, a named owner, refused presses audited, the My apps query and retention.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AppsRunReviewTest {
    Db db; ControlRoom cr; ControlRoom.User admin, vic, cara, cleo;
    Apps apps; AppSubmissions subs;
    String devId;

    @BeforeAll void start() throws Exception {
        Path dir = Files.createTempDirectory("ooa-apps-rr");
        db = Db.embedded(dir);
        cr = new ControlRoom(db, dir, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        cr.createUser(admin, "vic", "Vic Viewer", "viewer", null);
        cr.createUser(admin, "cara", "Cara Creator", "bot_creator", null);
        cr.createUser(admin, "cleo", "Cleo Creator", "bot_creator", null);
        vic = new ControlRoom.User("vic", "vic", "viewer", "Vic Viewer", false);
        cara = new ControlRoom.User("cara", "cara", "bot_creator", "Cara Creator", false);
        cleo = new ControlRoom.User("cleo", "cleo", "bot_creator", "Cleo Creator", false);
        Map<String, Object> agent = new LinkedHashMap<>(LicensingAndChecksTest.agent("refund"));
        agent.put("variables", List.of(Map.of("name", "customer", "type", "String", "direction", "input")));
        cr.checkin(admin, "Pay/Refund.flow.json", agent, "v1", true, null);
        Map<String, Object> r = cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "Rr-PC", "rr-pc", "Windows 11", "0.2.0", null);
        devId = (String) r.get("device_id");
        apps = cr.modules.service(Apps.class);
        subs = cr.modules.service(AppSubmissions.class);
        cr.modules.service(DataStore.class).saveEntity(admin, null, Map.of("name", "Claims", "fields", List.of(Map.of("name", "customer", "type", "text", "required", true))), null);
    }
    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    static Map<String, Object> comp(String id, String kind, Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>(Map.of("id", id, "kind", kind));
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    Map<String, Object> def() {
        return Map.of("pages", List.of(Map.of("id", "main", "title", "Claims", "components", List.of(
            comp("c", "input", "name", "customer", "type", "text", "required", true),
            comp("save", "button", "label", "Save claim", "action", Map.of("kind", "create_record", "entity", "Claims", "values", Map.of("customer", "{customer}"))),
            comp("run", "button", "label", "Refund now", "action", Map.of("kind", "run_agent", "agent", "Pay/Refund.flow.json", "runner", devId,
                "inputs", Map.of("customer", "{customer}")))))));
    }

    String make(String name, Object... kv) {
        Map<String, Object> b = new LinkedHashMap<>(Map.of("name", name, "definition", def()));
        for (int i = 0; i < kv.length; i += 2) b.put((String) kv[i], kv[i + 1]);
        return (String) apps.save(cara, null, b, null).get("id");
    }

    long audited(String id, String result) {
        return cr.count("SELECT COUNT(*) AS n FROM audit WHERE action = 'app.act' AND object_id = ? AND result = ?", id, result);
    }

    @Test void m1UseIsSharedWithOrMayChange() {
        String id = make("Shared only", "may_use", List.of("user:vic"), "editors", List.of("user:cara"));
        assertNotNull(apps.get(vic, id));
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> apps.get(cleo, id)).code(), "making apps alone no longer opens another's app");
        assertTrue(apps.list(cleo).stream().noneMatch(a -> a.get("id").equals(id)));
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> apps.act(cleo, id, Map.of("component", "save", "fields", Map.of("customer", "X")), null)).code());
        assertEquals(1, audited(id, "refused"), "M8: the refused press is audited");
        String open = make("Open to makers", "may_use", List.of("user:vic"));
        assertNotNull(apps.get(cleo, open), "nobody named for change: every app maker may change it, so may use it");
        apps.delete(cara, id, null); apps.delete(cara, open, null);
    }

    @Test void m2FolderRightCheckedAtEveryPress() {
        String id = make("Folder check");
        try {
            cr.folders.setPermissions(admin, "Pay", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
            OoaException e = assertThrows(OoaException.class, () -> apps.act(vic, id, Map.of("component", "run", "fields", Map.of("customer", "A")), null));
            assertEquals("CR.FORBIDDEN", e.code());
            Map<String, Object> a = db.one("SELECT details, actor FROM audit WHERE action = 'app.act' AND object_id = ? AND result = 'refused' ORDER BY seq DESC LIMIT 1", id);
            assertNotNull(a, "M8: refused with the reason");
            assertTrue(String.valueOf(a.get("details")).contains("Refund now"));
            assertTrue(String.valueOf(a.get("details")).contains("reason"));
        } finally { cr.folders.setPermissions(admin, "Pay", List.of(), null); }
        assertNotNull(apps.act(vic, id, Map.of("component", "run", "fields", Map.of("customer", "A")), null).get("run_id"));
        apps.delete(cara, id, null);
    }

    @Test @SuppressWarnings("unchecked")
    void m3SubmissionsAndTheRunEnd() {
        String id = make("Submissions");
        String runId = (String) apps.act(vic, id, Map.of("component", "run", "fields", Map.of("customer", "ACME")), null).get("run_id");
        Map<String, Object> run = db.one("SELECT requested_by, on_behalf_of FROM runs WHERE id = ?", runId);
        assertEquals("cara", run.get("requested_by"), "run-as is unchanged: the app's rights");
        assertEquals("vic", run.get("on_behalf_of"), "the run says whom it was started for");
        Map<String, Object> mine = subs.list(vic, id, Map.of());
        assertEquals(1L, mine.get("total"));
        Map<String, Object> item = ((List<Map<String, Object>>) mine.get("items")).get(0);
        assertEquals("Refund now", item.get("button"));
        assertEquals("queued", item.get("status"));
        assertEquals(true, item.get("can_open"), "a viewer who may see the agent's runs may open it");
        assertEquals(0L, subs.list(cara, id, Map.of()).get("total"), "only the presser's own");
        assertEquals(1L, subs.list(vic, id, Map.of("status", "open")).get("total"));
        subs.ended(Map.of("id", runId), "failed");
        assertEquals("failed", db.one("SELECT status FROM app_runs WHERE run_id = ?", runId).get("status"));
        db.update("UPDATE runs SET status = 'failed' WHERE id = ?", runId);
        assertEquals(1L, subs.list(vic, null, Map.of("status", "failed")).get("total"), "across apps, by status");
        assertEquals(0L, subs.list(vic, id, Map.of("status", "open")).get("total"));
        // paging
        apps.act(vic, id, Map.of("component", "run", "fields", Map.of("customer", "B")), null);
        Map<String, Object> page2 = subs.list(vic, id, Map.of("offset", "1", "limit", "1"));
        assertEquals(2L, page2.get("total"));
        assertEquals(1, ((List<?>) page2.get("items")).size());
        apps.delete(cara, id, null);
    }

    @Test void m6RepeatedRequestIdRefused() {
        String id = make("Requests");
        long before = cr.count("SELECT COUNT(*) AS n FROM entity_records");
        // a refused press frees its id: the corrected press with the same id goes through
        assertThrows(OoaException.class, () -> apps.act(vic, id, Map.of("component", "save", "request_id", "req-0001-abcd", "fields", Map.of()), null));
        apps.act(vic, id, Map.of("component", "save", "request_id", "req-0001-abcd", "fields", Map.of("customer", "Once")), null);
        OoaException again = assertThrows(OoaException.class, () -> apps.act(vic, id, Map.of("component", "save", "request_id", "req-0001-abcd", "fields", Map.of("customer", "Once")), null));
        assertEquals("APP.REPEATED", again.code());
        assertEquals(before + 1, cr.count("SELECT COUNT(*) AS n FROM entity_records"), "one press, one record");
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> apps.act(vic, id, Map.of("component", "save", "request_id", "bad id!", "fields", Map.of("customer", "Y")), null)).code());
        apps.delete(cara, id, null);
    }

    @Test @SuppressWarnings("unchecked")
    void m7NamedOwnerKeepsTheAppWorking() {
        String id = make("Owned");
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> apps.setOwner(cara, id, Map.of("owner", "admin"), null)).code(), "a maker names only themselves");
        db.update("UPDATE users SET enabled = FALSE WHERE username = 'cara'");
        try {
            assertEquals("APP.PUBLISHER_GONE", assertThrows(OoaException.class, () -> apps.act(vic, id, Map.of("component", "save", "fields", Map.of("customer", "C")), null)).code());
            assertTrue(audited(id, "refused") >= 1);
            Map<String, Object> row = apps.list(admin).stream().filter(a -> a.get("id").equals(id)).findFirst().orElseThrow();
            assertEquals(false, row.get("acts_as_active"), "makers are warned in the list");
            Map<String, Object> after = apps.setOwner(admin, id, Map.of("owner", "admin", "reason", "Cara left"), null);
            assertEquals("admin", after.get("owner"));
            assertEquals("admin", after.get("acts_as"));
            assertNotNull(apps.act(vic, id, Map.of("component", "save", "fields", Map.of("customer", "C")), null).get("record_id"), "the owner's rights are used");
            assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> apps.setOwner(admin, id, Map.of("owner", "cara"), null)).code(), "the owner must be active");
            assertTrue(cr.count("SELECT COUNT(*) AS n FROM audit WHERE action = 'app.owner' AND object_id = ?", id) >= 1);
        } finally { db.update("UPDATE users SET enabled = TRUE WHERE username = 'cara'"); }
        apps.setOwner(admin, id, Map.of("owner", ""), null);
        assertEquals("cara", apps.get(admin, id).get("acts_as"), "empty goes back to the publisher");
        apps.delete(cara, id, null);
    }

    @Test @SuppressWarnings("unchecked")
    void m9MyAppsQueryFavouritesAndRecent() {
        String a = make("Alpha claims", "may_use", List.of("user:vic"), "folder", "Finance");
        String b = make("Beta orders", "may_use", List.of("user:vic"), "folder", "Sales");
        String c = make("Gamma hidden", "may_use", List.of("user:cleo"));
        Map<String, Object> all = subs.myApps(vic, Map.of());
        List<Map<String, Object>> items = (List<Map<String, Object>>) all.get("apps");
        assertTrue(items.stream().noneMatch(x -> x.get("id").equals(c)), "only those shared with them");
        assertTrue(items.stream().noneMatch(x -> x.containsKey("used_30d")), "no use counts");
        assertEquals(List.of(a), ((List<Map<String, Object>>) subs.myApps(vic, Map.of("q", "alpha")).get("apps")).stream().map(x -> x.get("id")).toList());
        assertEquals(List.of(b), ((List<Map<String, Object>>) subs.myApps(vic, Map.of("folder", "Sales")).get("apps")).stream().map(x -> x.get("id")).toList());
        assertEquals(1, ((List<?>) subs.myApps(vic, Map.of("limit", "1")).get("apps")).size());
        subs.favourite(vic, b, true);
        assertEquals(List.of(b), ((List<Map<String, Object>>) subs.myApps(vic, Map.of("view", "favourites")).get("apps")).stream().map(x -> x.get("id")).toList());
        apps.get(vic, a);
        assertEquals(List.of(a), ((List<Map<String, Object>>) subs.myApps(vic, Map.of("view", "recent")).get("apps")).stream().map(x -> x.get("id")).toList());
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> subs.favourite(vic, c, true)).code());
        apps.delete(cara, a, null); apps.delete(cara, b, null); apps.delete(cara, c, null);
    }

    @Test void m10RetentionFollowsRunRetention() {
        db.update("INSERT INTO app_runs (run_id, app_id, username, created) VALUES (?,?,?,?)", "run_old_rr", "app_x", "vic", Instant.now().minus(Duration.ofDays(40)));
        db.update("INSERT INTO app_requests (app_id, username, request_id, created) VALUES (?,?,?,?)", "app_x", "vic", "old-request-1", Instant.now().minus(Duration.ofDays(2)));
        subs.purge();
        assertNotNull(db.one("SELECT run_id FROM app_runs WHERE run_id = 'run_old_rr'"), "0 days keeps them");
        assertNull(db.one("SELECT request_id FROM app_requests WHERE request_id = 'old-request-1'"), "request ids are kept a day");
        cr.platform.updateSettings(admin, Map.of("run_retention_days", 30), null);
        try { assertTrue(subs.purge() >= 1); }
        finally { cr.platform.updateSettings(admin, Map.of("run_retention_days", 0), null); }
        assertNull(db.one("SELECT run_id FROM app_runs WHERE run_id = 'run_old_rr'"));
    }
}
