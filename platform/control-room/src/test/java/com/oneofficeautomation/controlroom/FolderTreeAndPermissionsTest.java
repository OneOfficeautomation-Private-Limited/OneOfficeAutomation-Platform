package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.repository.Folders;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.util.*;

import static com.oneofficeautomation.controlroom.RepositoryLifecycleTest.flow;
import static org.junit.jupiter.api.Assertions.*;

/** The way to a folder under one a person may not open, and folder permissions two people change at once. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FolderTreeAndPermissionsTest {
    ControlRoom cr;
    Db db;
    ControlRoom.User admin, bob;

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-folder-tree");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        bob = RepositoryLifecycleTest.person(cr, admin, "bob", "bot_creator");
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    static Map<String, Object> to(String principal, String access) { return Map.of("principal", principal, "access", access); }
    static List<Object> paths(List<Map<String, Object>> folders) { return folders.stream().map(f -> f.get("path")).toList(); }

    @Test void aFolderUnderAClosedOneIsShownWithTheWayToIt() {
        cr.checkin(admin, "Closed/Deep/Open/Pay.flow.json", flow("pay"), "", true, null);
        cr.checkin(admin, "Closed/Secret/Bonus.flow.json", flow("bonus"), "", true, null);
        cr.folders.setPermissions(admin, "Closed", List.of(to("role:admin", "manage")), null);
        cr.folders.setPermissions(admin, "Closed/Deep/Open", List.of(to("user:bob", "run")), null);
        List<Map<String, Object>> bobs = cr.folders.list(bob);
        assertTrue(paths(bobs).contains("Closed/Deep/Open"));
        assertFalse(paths(bobs).contains("Closed"));
        assertEquals(List.of("Closed", "Closed/Deep"), Folders.above(bobs), "names only, and not the other closed folder");
        assertEquals(List.of(), Folders.above(cr.folders.list(admin)));
        cr.folders.setPermissions(admin, "Closed", List.of(), null);
        cr.folders.setPermissions(admin, "Closed/Deep/Open", List.of(), null);
    }

    @Test void permissionsSomeoneElseChangedMeanwhileAreNotOverwritten() {
        cr.folders.create(admin, "Team", "", null);
        cr.folders.setPermissions(admin, "Team", List.of(to("role:admin", "manage")), null);
        String read = Folders.permissionsVersion(cr.folders.permissions(admin, "Team"));
        cr.folders.setPermissions(admin, "Team", List.of(to("role:admin", "manage"), to("user:bob", "view")), read, null);
        OoaException e = assertThrows(OoaException.class, () -> cr.folders.setPermissions(admin, "Team", List.of(to("role:admin", "manage"), to("role:bot_runner", "run")), read, null));
        assertEquals("CR.CONFLICT", e.code());
        List<Map<String, Object>> now = cr.folders.permissions(admin, "Team");
        assertEquals(List.of("role:admin", "user:bob"), now.stream().map(p -> p.get("principal")).toList());
        // the audit trail says what the list was and what it is
        String kept = String.valueOf(db.query("SELECT details FROM audit WHERE action = 'repo.folder_permissions' AND object_id = 'Team' ORDER BY seq").get(1).get("details"));
        assertTrue(kept.contains("\"was\"") && kept.indexOf("user:bob") > kept.indexOf("\"permissions\""), kept);
        // with the list as it is now, or without a version (older callers), it is saved
        cr.folders.setPermissions(admin, "Team", List.of(), Folders.permissionsVersion(now), null);
        cr.folders.setPermissions(admin, "Team", List.of(to("role:admin", "manage")), null);
        assertEquals(1, cr.folders.permissions(admin, "Team").size());
    }
}
