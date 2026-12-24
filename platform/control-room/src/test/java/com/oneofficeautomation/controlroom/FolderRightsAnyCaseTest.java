package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.function.Executable;

import java.nio.file.*;
import java.util.*;

import static com.oneofficeautomation.controlroom.RepositoryLifecycleTest.flow;
import static org.junit.jupiter.api.Assertions.*;

/**
 * A folder's permissions hold however its name is typed: a database that takes "finance" and "Finance" for the same name
 * (SQL Server; here H2 with such a collation, or the server of -Pooa.test.db) finds the agent, so the rights are those of the
 * folder it is stored in. And no second folder or agent is made whose name differs only in capitals, on any database.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FolderRightsAnyCaseTest {
    static final String X = "Finance/X.flow.json";
    Db db; ControlRoom cr; ControlRoom.User admin, bob; boolean anyCase;

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-any-case");
        String test = System.getProperty("ooa.test.db", "");
        db = test.isBlank() ? new Db("jdbc:h2:mem:any-case-" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1", "ooa", "") : Db.embedded(data);
        if (test.isBlank()) db.update("SET COLLATION ENGLISH STRENGTH SECONDARY");   // compares without capitals, as SQL Server does
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        bob = RepositoryLifecycleTest.person(cr, admin, "bob", "bot_creator");
        cr.checkin(admin, X, flow("fin-x"), "", true, null);
        cr.folders.setPermissions(admin, "Finance", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
        anyCase = db.one("SELECT path FROM bots WHERE path = ?", "finance/x.flow.json") != null;
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    static void refused(String code, Executable e) { assertEquals(code, assertThrows(OoaException.class, e).code()); }

    @Test void theFoldersRightsHoldHoweverItsNameIsTyped() {
        Assumptions.assumeTrue(anyCase, "this database tells capitals apart");
        for (String p : List.of(X, "finance/X.flow.json", "FINANCE/x.FLOW.json")) {
            refused("CR.FORBIDDEN", () -> cr.getBot(bob, p, "latest"));
            refused("CR.FORBIDDEN", () -> cr.versions(bob, p));
            refused("CR.FORBIDDEN", () -> cr.checkout(bob, p, null));
            assertFalse(cr.folders.mayView(bob, p), p);
        }
        refused("CR.FORBIDDEN", () -> cr.startRun("bob", bob.role(), "finance/X.flow.json", null, null, Map.of(), "manual", null, 5, null, null, null, null));
        assertNotNull(cr.getBot(admin, "finance/X.flow.json", "latest"));
    }

    @Test void aNameThatDiffersOnlyInCapitalsIsRefused() {
        refused("CR.CONFLICT", () -> cr.folders.create(admin, "finance", "", null));
        refused("CR.CONFLICT", () -> cr.folders.create(admin, "finance/Sub", "", null));
        refused("CR.CONFLICT", () -> cr.checkin(admin, "finance/Y.flow.json", flow("fin-y"), "", false, null));
        refused("CR.CONFLICT", () -> cr.checkin(admin, "Finance/x.flow.json", flow("fin-x2"), "", false, null));
        cr.folders.create(admin, "Sales", "", null);
        refused("CR.CONFLICT", () -> cr.folders.rename(admin, "Sales", "finance/Sales", null));
        cr.checkin(admin, "Sales/S.flow.json", flow("sales-s"), "", false, null);
        refused("CR.CONFLICT", () -> cr.moveBot(admin, "Sales/S.flow.json", "finance", null));
        assertEquals("Sales/New", cr.folders.create(admin, "Sales/New", "", null).get("path"));
        assertTrue(cr.folders.list(admin).stream().noneMatch(f -> String.valueOf(f.get("path")).startsWith("finance")));
    }

    /** Agents stored under another spelling before this rule: the limits of the folder hold for them too, in lists as well. */
    @Test void agentsAlreadyStoredUnderAnotherSpellingFollowTheFolder() {
        Assumptions.assumeTrue(anyCase, "this database tells capitals apart");
        db.update("INSERT INTO bots (path, bot_id, name, description, latest_version, created, updated, updated_by) SELECT ?, ?, name, description, latest_version, created, updated, updated_by FROM bots WHERE path = ?",
                "finance/Old.flow.json", "fin-old", X);
        assertFalse(cr.folders.mayView(bob, "finance/Old.flow.json"));
        assertTrue(cr.repoList(bob, null).stream().noneMatch(b -> String.valueOf(b.get("path")).toLowerCase(Locale.ROOT).startsWith("finance/")));
        db.update("DELETE FROM bots WHERE path = ?", "finance/Old.flow.json");
    }
}
