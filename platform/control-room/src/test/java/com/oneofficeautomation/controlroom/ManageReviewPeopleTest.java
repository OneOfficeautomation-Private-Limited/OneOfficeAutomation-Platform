package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.auth.Scim;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.function.Executable;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Manage review, People (22 Dec 2026): P1-P12 on the server. The split of users.manage (and that it still gives each
 * part), who may act on whom and give which role, resets with a reason, the last enabled administrator (console, SCIM),
 * rules that name a deleted user, team or role, run-as-anyone, the directory's own fields, role create/edit versions,
 * team member changes from two editors, the Users list on the server, CSV import and bulk changes.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ManageReviewPeopleTest {
    Db db; ControlRoom cr; ControlRoom.User admin; ControlRoomServer server;
    final HttpClient http = HttpClient.newHttpClient();

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-people");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        server = new ControlRoomServer(cr, "127.0.0.1", 0);
        server.start();
        // a people manager: every viewer permission plus "Manage users" (the old, whole permission)
        List<String> mgr = new ArrayList<>(Rbac.permissions("viewer"));
        mgr.add("users.manage");
        cr.platform.createRole(admin, "people_mgr", "Manages people", mgr, null);
        cr.platform.createRole(admin, "helpdesk", "Unlocks and resets", List.of("users.reset", "repo.view"), null);
        cr.platform.createRole(admin, "run_anyone", "Runs as anyone", List.of("runs.run_as_anyone", "runs.start", "repo.view"), null);
    }
    @AfterAll void stop() { server.stop(); cr.triggerPollers.stop(); db.close(); }

    static String code(Executable e) { return assertThrows(OoaException.class, e).code(); }
    String idOf(String username) { return (String) db.one("SELECT id FROM users WHERE username = ?", username).get("id"); }
    ControlRoom.User person(String name, String role) {
        if (db.one("SELECT id FROM users WHERE username = ?", name) == null) cr.createUser(admin, name, name, role, null);
        Map<String, Object> r = db.one("SELECT id, role FROM users WHERE username = ?", name);
        return new ControlRoom.User((String) r.get("id"), name, (String) r.get("role"), name, false);
    }
    long audits(String action) { return ((Number) db.one("SELECT COUNT(*) AS n FROM audit WHERE action = ?", action).get("n")).longValue(); }

    // ---------- P11: the split, and users.manage still gives every part ----------

    @Test void manageUsersStillGivesEachPartAndAHelpdeskRoleCanOnlyReset() {
        ControlRoom.User pm = person("pat_mgr", "people_mgr"), hd = person("hal_desk", "helpdesk");
        for (String p : People.PARTS) assertTrue(cr.can(pm, p), "users.manage gives " + p);
        assertTrue(cr.permissionsOf(pm).contains("users.reset"), "and the console sees it");
        assertFalse(cr.can(pm, People.RUN_AS_ANYONE), "but not running as anyone");
        assertTrue(cr.can(hd, "users.reset"));
        assertFalse(cr.can(hd, "users.create"));
        assertEquals("CR.FORBIDDEN", code(() -> cr.createUser(hd, "nobody1", "N", "viewer", null)));
        ControlRoom.User vic = person("vic_view", "viewer");
        db.update("UPDATE users SET failed = 5, locked_until = ? WHERE id = ?", ControlRoom.now().plusSeconds(600), vic.id());
        assertEquals("CR.FORBIDDEN", code(() -> cr.resetPassword(hd, vic.id(), "Forgot it", null)), "a viewer has permissions the helpdesk role lacks");
        assertEquals(true, cr.userDetail(hd, vic.id()).get("may_unlock"));
        assertEquals(false, cr.userDetail(hd, vic.id()).get("may_act"));
        cr.unlockUser(hd, vic.id(), null);   // unlocking gives no access, so it does not need the viewer's permissions
        assertNull(db.one("SELECT locked_until FROM users WHERE id = ?", vic.id()).get("locked_until"));
        for (String guarded : List.of(pm.id(), idOf("admin"), person("ray_any", "run_anyone").id())) {   // administrators and people who manage the platform or its people
            assertEquals("CR.FORBIDDEN", code(() -> cr.unlockUser(hd, guarded, null)));
            assertEquals(false, cr.userDetail(hd, guarded).get("may_unlock"));
        }
        cr.unlockUser(pm, hd.id(), null);
        assertEquals("CR.FORBIDDEN", code(() -> cr.unlockUser(vic, hd.id(), null)), "it still needs the reset permission");
        ControlRoom.User hd2 = person("hal_desk2", "helpdesk");
        db.update("UPDATE users SET failed = 5, locked_until = ? WHERE id = ?", ControlRoom.now().plusSeconds(600), hd2.id());
        cr.unlockUser(hd, hd2.id(), null);   // someone within its own permissions
        assertNull(db.one("SELECT locked_until FROM users WHERE id = ?", hd2.id()).get("locked_until"));
        assertTrue(Rbac.all().containsAll(List.of("users.create", "users.edit", "users.delete", "users.reset", "roles.manage", "runs.run_as_anyone")));
    }

    // ---------- P1: who may give which role, and to whom ----------

    @Test void onlyAdministratorsGiveAdminChangeTheirOwnRolesOrShapeRolesBeyondTheirOwnPermissions() {
        ControlRoom.User pm = person("pam_mgr", "people_mgr");
        assertEquals("CR.FORBIDDEN", code(() -> cr.createUser(pm, "eve_admin", "Eve", "admin", null)), "no new administrators");
        cr.createUser(pm, "val_view", "Val", "viewer", null);   // a role within their own permissions
        assertEquals("CR.FORBIDDEN", code(() -> cr.createUser(pm, "cy_creator", "Cy", "bot_creator", null)), "bot_creator has permissions pam does not");
        assertEquals("CR.FORBIDDEN", code(() -> cr.updateUser(pm, pm.id(), Map.of("role", "admin"), null)), "not their own role");
        assertEquals("CR.FORBIDDEN", code(() -> cr.updateUser(pm, pm.id(), Map.of("further_roles", List.of("viewer")), null)), "nor their own further roles");
        assertEquals("CR.FORBIDDEN", code(() -> cr.updateUser(pm, idOf("val_view"), Map.of("role", "admin"), null)));
        assertEquals("CR.FORBIDDEN", code(() -> cr.updateUser(pm, idOf("admin"), Map.of("display_name", "x"), null)), "not an administrator at all");
        cr.updateUser(pm, pm.id(), Map.of("display_name", "Pam"), null);   // their own name is fine
        // roles: within their own permissions only, before and after
        assertEquals("CR.FORBIDDEN", code(() -> cr.platform.createRole(pm, "settings_too", "x", List.of("settings.manage"), null)));
        cr.platform.createRole(pm, "repo_reader", "x", List.of("repo.view"), null);
        assertEquals("CR.FORBIDDEN", code(() -> cr.platform.saveRole(pm, "people_mgr", "x", List.of("users.manage", "audit.view"), null, null)), "not adding to their own role");
        assertEquals("CR.FORBIDDEN", code(() -> cr.platform.deleteRole(pm, "run_anyone", null)), "nor deleting a role with more than they have");
        // an administrator may do all of it
        cr.createUser(admin, "ada_admin", "Ada", "admin", null);
        cr.updateUser(admin, idOf("ada_admin"), Map.of("role", "viewer"), null);
    }

    // ---------- P2: resets need rights over the person, a reason, and are audited ----------

    @Test void resetsNeedAReasonAndCannotTouchSomeoneWithMoreRights() {
        ControlRoom.User hd = person("hugo_desk", "helpdesk");
        ControlRoom.User run = person("rita_run", "bot_runner");
        ControlRoom.User weak = person("wes_weak", "helpdesk");
        assertEquals("CR.FORBIDDEN", code(() -> cr.resetPassword(hd, idOf("admin"), "Forgot it", null)), "not an administrator's password");
        assertEquals("CR.FORBIDDEN", code(() -> cr.resetPassword(hd, run.id(), "Forgot it", null)), "nor someone with permissions hugo lacks");
        assertEquals("CR.FORBIDDEN", code(() -> cr.mfa.reset(hd, run.id(), "Lost phone", null)));
        assertEquals("CR.BAD_INPUT", code(() -> cr.resetPassword(hd, weak.id(), " ", null)), "a reason is required");
        Map<String, Object> r = cr.resetPassword(hd, weak.id(), "Ticket 42", null);
        assertNotNull(r.get("temporary_password"));
        assertEquals(Boolean.FALSE, r.get("mailed"), "no mail set up here");
        Map<String, Object> a = db.one("SELECT details FROM audit WHERE action = 'user.reset_password' AND object_id = 'wes_weak'");
        assertTrue(String.valueOf(a.get("details")).contains("Ticket 42"));
        cr.mfa.reset(admin, run.id(), "Lost phone", null);
        assertEquals("CR.BAD_INPUT", code(() -> cr.mfa.reset(admin, run.id(), null, null)));
    }

    // ---------- P3: the last enabled administrator ----------

    @Test void theLastEnabledAdministratorIsKeptInDeleteAndDirectoryPushes() throws Exception {
        // bob is an administrator whose account is off: he is not counted, so admin is the last enabled one
        cr.createUser(admin, "bob_boss", "Bob", "admin", null);
        db.update("UPDATE users SET enabled = FALSE WHERE username = 'bob_boss'");
        ControlRoom.User bob = person("bob_boss", "admin");
        assertEquals("CR.BAD_INPUT", code(() -> cr.deleteUser(bob, idOf("admin"), null)), "never the last enabled administrator");
        assertEquals("CR.BAD_INPUT", code(() -> cr.updateUser(bob, idOf("admin"), Map.of("enabled", false), null)));
        assertNotNull(db.one("SELECT id FROM users WHERE username = 'admin'"));
        // the count is the rows locked, so it matches what a plain count says
        assertEquals(1, (int) db.tx(() -> cr.people.lockEnabledAdmins()));

        // a SCIM push that switches the last administrator off is refused and recorded
        db.update("UPDATE users SET directory = 'scim', directory_active = TRUE WHERE username = 'admin'");
        try {
            String token = (String) cr.scim.makeToken(admin, "Identity provider", null).get("token");
            HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/scim/v2/Users/" + idOf("admin")))
                    .header("Content-Type", "application/scim+json").header("Authorization", "Bearer " + token)
                    .method("PATCH", HttpRequest.BodyPublishers.ofString(JsonLite.write(Map.of("schemas", List.of(Scim.USER),
                            "Operations", List.of(Map.of("op", "replace", "path", "active", "value", false)))))).build();
            assertEquals(200, http.send(req, HttpResponse.BodyHandlers.ofString()).statusCode());
            Map<String, Object> me = db.one("SELECT role, enabled FROM users WHERE username = 'admin'");
            assertEquals("admin", me.get("role"));
            assertEquals(Boolean.TRUE, me.get("enabled"), "the last enabled administrator stays on");
            assertEquals(1L, ((Number) db.one("SELECT COUNT(*) AS n FROM audit WHERE actor = 'scim' AND result = 'refused'").get("n")).longValue());
        } finally {
            db.update("UPDATE users SET directory = NULL, directory_active = NULL, enabled = TRUE WHERE username = 'admin'");
            db.update("DELETE FROM users WHERE username = 'bob_boss'");
        }
    }

    // ---------- P4: rules that name a deleted user, team or role ----------

    @Test void deletingSomeoneTakesTheirRunAsGrantsAndTeamsAndRolesStillNamedAreKept() {
        ControlRoom.User gus = person("gus_gone", "viewer");
        person("joy_judge", "viewer");
        cr.runAsGrants.grant(admin, "joy_judge", "user:gus_gone", null);
        cr.runAsGrants.grant(admin, "gus_gone", "user:joy_judge", null);
        cr.deleteUser(admin, gus.id(), null);
        assertEquals(0, db.query("SELECT run_as FROM run_as_grants WHERE run_as = 'gus_gone' OR principal = 'user:gus_gone'").size());
        person("gus_gone", "viewer");
        assertFalse(cr.runAsGrants.may("gus_gone", "viewer", "joy_judge"), "a new gus gets none of the old one's grants");

        String team = (String) cr.teams.save(admin, null, "night_shift", "x", null).get("id");
        cr.runAsGrants.grant(admin, "joy_judge", "team:night_shift", null);
        assertTrue(cr.teams.list(admin).stream().filter(t -> team.equals(t.get("id"))).findFirst().orElseThrow().get("used_in").toString().contains("running agents as joy_judge"));
        assertEquals("CR.IN_USE", code(() -> cr.teams.delete(admin, team, null)));
        cr.runAsGrants.revoke(admin, "joy_judge", "team:night_shift", null);
        cr.teams.delete(admin, team, null);

        cr.platform.createRole(admin, "night_role", "x", List.of("repo.view"), null);
        db.update("INSERT INTO folder_permissions (folder, principal, access, updated, updated_by) VALUES (?,?,?,?,?)", "Finance", "role:night_role", "view", ControlRoom.now(), "admin");
        assertEquals("CR.IN_USE", code(() -> cr.platform.deleteRole(admin, "night_role", null)), "a rule still names the role");
        db.update("DELETE FROM folder_permissions WHERE principal = 'role:night_role'");
        cr.platform.deleteRole(admin, "night_role", null);
    }

    // ---------- P5: running agents as anyone ----------

    @Test void runningAsAnyoneNeedsItsOwnPermission() {
        ControlRoom.User ra = person("rae_any", "run_anyone"), pm = person("pia_mgr", "people_mgr");
        person("sam_someone", "viewer");
        assertTrue(cr.runAsGrants.may("rae_any", "run_anyone", "sam_someone"));
        assertFalse(cr.runAsGrants.may("pia_mgr", "people_mgr", "sam_someone"), "managing users no longer means running as anyone");
        assertTrue(cr.runAsGrants.may("admin", "admin", "sam_someone"));
        assertEquals("CR.FORBIDDEN", code(() -> cr.runAsGrants.grant(pm, "sam_someone", "user:pia_mgr", null)), "nor handing it to yourself");
        cr.runAsGrants.grant(ra, "sam_someone", "user:pia_mgr", null);
    }

    // ---------- P6: where an account comes from; the directory's own fields ----------

    @Test void theDirectoryOwnsTheRoleAndScimTheEnabledState() {
        person("lia_ldap", "viewer");
        person("sia_scim", "viewer");
        db.update("UPDATE users SET directory = 'ldap' WHERE username = 'lia_ldap'");
        db.update("UPDATE users SET directory = 'scim' WHERE username = 'sia_scim'");
        assertEquals("directory", cr.userDetail(admin, "lia_ldap").get("source"));
        assertEquals("local", cr.userDetail(admin, "admin").get("source"));
        assertEquals("CR.BAD_INPUT", code(() -> cr.updateUser(admin, idOf("lia_ldap"), Map.of("role", "bot_runner"), null)));
        cr.updateUser(admin, idOf("lia_ldap"), Map.of("enabled", false), null);   // LDAP people can be switched off here
        cr.updateUser(admin, idOf("lia_ldap"), Map.of("further_roles", List.of("bot_runner"), "display_name", "Lia"), null);
        assertEquals("CR.BAD_INPUT", code(() -> cr.updateUser(admin, idOf("sia_scim"), Map.of("enabled", false), null)));
        cr.updateUser(admin, idOf("sia_scim"), Map.of("role", "viewer", "enabled", true), null);   // unchanged values are fine
        assertEquals(Set.of("directory"), new HashSet<>(((List<?>) cr.usersPage(admin, Map.of("source", "directory")).get("users")).stream().map(u -> ((Map<?, ?>) u).get("source")).toList()));
    }

    // ---------- P7: roles: create refuses a name in use, an edit carries its version ----------

    @Test void creatingARoleNeverOverwritesAndAStaleEditIsRefused() {
        cr.platform.createRole(admin, "auditors", "Reads", List.of("audit.view"), null);
        assertEquals("CR.CONFLICT", code(() -> cr.platform.createRole(admin, "auditors", "Other", List.of("repo.view"), null)));
        assertEquals("CR.BAD_INPUT", code(() -> cr.platform.createRole(admin, "viewer", "x", List.of("repo.view"), null)));
        String v = (String) cr.platform.roles(admin).stream().filter(r -> "auditors".equals(r.get("name"))).findFirst().orElseThrow().get("version");
        cr.platform.saveRole(admin, "auditors", "Reads the trail", List.of("audit.view", "repo.view"), v, null);   // the first editor
        assertEquals("CR.CONFLICT", code(() -> cr.platform.saveRole(admin, "auditors", "Second", List.of("audit.view"), v, null)), "the second editor started from the old one");
        assertEquals(List.of("audit.view", "repo.view"), cr.permissionsOf("auditors"));
    }

    // ---------- P8: team members from two editors ----------

    @Test void twoPeopleChangingATeamKeepBothChanges() {
        person("ann_a", "viewer"); person("ben_b", "viewer"); person("cat_c", "viewer");
        String team = (String) cr.teams.save(admin, null, "payables", "x", null).get("id");
        Map<String, Object> read = cr.teams.list(admin).stream().filter(t -> team.equals(t.get("id"))).findFirst().orElseThrow();
        String v = (String) read.get("members_version");
        cr.teams.changeMembers(admin, team, List.of(Map.of("username", "ann_a")), List.of(), null);
        cr.teams.changeMembers(admin, team, List.of(Map.of("username", "ben_b", "role", "lead")), List.of(), null);
        cr.teams.changeMembers(admin, team, List.of(), List.of("ann_a"), null);
        cr.teams.changeMembers(admin, team, List.of(Map.of("username", "cat_c")), List.of(), null);
        Set<String> now = new HashSet<>();
        for (Map<String, Object> m : db.query("SELECT username FROM team_members WHERE team_id = ?", team)) now.add((String) m.get("username"));
        assertEquals(Set.of("ben_b", "cat_c"), now);
        assertEquals("CR.CONFLICT", code(() -> cr.teams.setMembers(admin, team, List.of(Map.of("username", "ann_a")), v, null)), "a whole list read before the changes");
        // a lead adds a member but appoints no lead
        ControlRoom.User ben = person("ben_b", "viewer");
        cr.teams.changeMembers(ben, team, List.of(Map.of("username", "ann_a")), List.of(), null);
        assertEquals("CR.FORBIDDEN", code(() -> cr.teams.changeMembers(ben, team, List.of(Map.of("username", "cat_c", "role", "lead")), List.of(), null)));
    }

    // ---------- P9: the Users list on the server ----------

    @Test @SuppressWarnings("unchecked") void theUsersListPagesSortsAndFiltersOnTheServer() {
        for (int i = 0; i < 25; i++) person(String.format("zz_page%02d", i), "viewer");
        Map<String, Object> p = cr.usersPage(admin, Map.of("q", "zz_page", "sort", "-username", "offset", "10", "limit", "10"));
        assertEquals(25, ((Number) p.get("total")).intValue());
        List<Map<String, Object>> rows = (List<Map<String, Object>>) p.get("users");
        assertEquals(10, rows.size());
        assertEquals("zz_page14", rows.get(0).get("username"));
        assertTrue(((Number) p.get("all")).intValue() >= 25);
        db.update("UPDATE users SET locked_until = ? WHERE username = 'zz_page03'", ControlRoom.now().plusSeconds(600));
        List<Map<String, Object>> locked = (List<Map<String, Object>>) cr.usersPage(admin, Map.of("status", "locked")).get("users");
        assertEquals(List.of("zz_page03"), locked.stream().map(u -> u.get("username")).toList());
        assertEquals("CR.FORBIDDEN", code(() -> cr.usersPage(person("nia_none", "viewer"), Map.of())));
        assertEquals(1, ((Number) cr.usersPage(admin, Map.of("q", "zz_page07", "searchIn", "username")).get("total")).intValue());
    }

    // ---------- P10: CSV import and bulk changes ----------

    @Test @SuppressWarnings("unchecked") void importPreviewsEachLineThenCreatesTheGoodOnes() {
        person("old_one", "viewer");
        ControlRoom.User pm = person("pru_mgr", "people_mgr");
        String csv = "User name,Display name,E-mail,Role,Further roles\n"
                + "imp_ok1,Imp One,imp1@example.com,viewer,\n"
                + "imp_ok2,,,,\n"
                + "old_one,Again,,viewer,\n"
                + "x,Short,,viewer,\n"
                + "imp_bad,Bad,not-mail,viewer,\n"
                + "imp_adm,Adm,,admin,\n"
                + "imp_dup,,imp1@example.com,viewer,\n";
        Map<String, Object> preview = cr.people.importUsers(pm, csv, false, false, null);
        assertEquals(2L, ((Number) preview.get("ready")).longValue());
        List<Map<String, Object>> rows = (List<Map<String, Object>>) preview.get("rows");
        assertEquals(7, rows.size());
        assertTrue(rows.get(2).get("errors").toString().contains("exists already"));
        assertTrue(rows.get(5).get("errors").toString().contains("administrator"), "pru may not give admin");
        assertTrue(rows.get(6).get("errors").toString().contains("twice"));
        assertNull(db.one("SELECT id FROM users WHERE username = 'imp_ok1'"), "a preview creates nobody");
        Map<String, Object> done = cr.people.importUsers(pm, csv, true, true, null);
        assertEquals(2, ((Number) done.get("created")).intValue());
        Map<String, Object> first = ((List<Map<String, Object>>) done.get("rows")).get(0);
        assertEquals("created", first.get("status"));
        assertNotNull(first.get("temporary_password"));
        assertEquals("imp1@example.com", db.one("SELECT email FROM users WHERE username = 'imp_ok1'").get("email"));
        assertEquals("CR.FORBIDDEN", code(() -> cr.people.importUsers(person("vi_view2", "viewer"), csv, false, false, null)));
        assertEquals("CR.BAD_INPUT", code(() -> cr.people.importUsers(pm, "Name only\nx\n", false, false, null)), "no user name column");
    }

    @Test @SuppressWarnings("unchecked") void bulkChangesNeedAReasonAndCheckEachPerson() {
        ControlRoom.User b1 = person("bulk_one", "viewer"), b2 = person("bulk_two", "viewer");
        String team = (String) cr.teams.save(admin, null, "bulk_team", "x", null).get("id");
        assertEquals("CR.BAD_INPUT", code(() -> cr.people.bulk(admin, "set_role", List.of(b1.id()), "bot_runner", "", null)));
        Map<String, Object> r = cr.people.bulk(admin, "set_role", List.of(b1.id(), b2.id(), idOf("admin")), "bot_runner", "New team", null);
        assertEquals(2, ((Number) r.get("done")).intValue());
        assertEquals(1, ((Number) r.get("failed")).intValue(), "the administrator cannot take their own admin role away");
        assertEquals("bot_runner", db.one("SELECT role FROM users WHERE username = 'bulk_one'").get("role"));
        cr.people.bulk(admin, "add_role", List.of(b1.id()), "viewer", "Reads too", null);
        assertEquals(List.of("viewer"), cr.userDetail(admin, "bulk_one").get("further_roles"));
        cr.people.bulk(admin, "add_team", List.of(b1.id(), b2.id()), "bulk_team", "Joined", null);
        assertEquals(2, db.query("SELECT username FROM team_members WHERE team_id = ?", team).size());
        assertTrue(audits("user.bulk") >= 3);
        ControlRoom.User pm = person("pol_mgr", "people_mgr");
        assertEquals("CR.FORBIDDEN", code(() -> cr.people.bulk(pm, "set_role", List.of(b1.id()), "admin", "x", null)));
    }
}
