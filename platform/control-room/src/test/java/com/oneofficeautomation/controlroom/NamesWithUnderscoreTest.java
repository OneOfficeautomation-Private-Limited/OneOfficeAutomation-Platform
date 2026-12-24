package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.function.Executable;

import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.stream.Stream;

import static com.oneofficeautomation.controlroom.RepositoryLifecycleTest.flow;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Names with _ (a wildcard in LIKE) are taken as written on every database. SQL Server has no escape character of its
 * own, so a pattern needs its ESCAPE; here H2 without the backslash as one, or the server of -Pooa.test.db.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NamesWithUnderscoreTest {
    Db db; ControlRoom cr; ControlRoom.User admin, bob;

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-underscore");
        db = System.getProperty("ooa.test.db", "").isBlank()
                ? new Db("jdbc:h2:mem:underscore-" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DEFAULT_ESCAPE=~;DB_CLOSE_DELAY=-1", "ooa", "") : Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        bob = RepositoryLifecycleTest.person(cr, admin, "bob", "bot_creator");
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    static void refused(String code, Executable e) { assertEquals(code, assertThrows(OoaException.class, e).code()); }

    @Test void aFolderMovesWithItsAgentsAndItsLimits() {
        cr.checkin(admin, "HR_Pay/Pay slips.flow.json", flow("pay-slips"), "", true, null);
        cr.checkin(admin, "HRxPay/Other.flow.json", flow("other"), "", true, null);
        cr.folders.setPermissions(admin, "HR_Pay", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
        refused("CR.CONFLICT", () -> cr.folders.delete(admin, "HR_Pay", null));

        assertEquals(1, cr.folders.rename(admin, "HR_Pay", "HR_Payroll", null).get("agents"));
        assertNotNull(cr.getBot(admin, "HR_Payroll/Pay slips.flow.json", "latest"));
        refused("CR.FORBIDDEN", () -> cr.getBot(bob, "HR_Payroll/Pay slips.flow.json", "latest"));
        assertTrue(cr.repoList(bob, null).stream().noneMatch(b -> String.valueOf(b.get("path")).contains("Pay slips")));
        assertNotNull(cr.getBot(bob, "HRxPay/Other.flow.json", "latest"), "a folder with a similar name stays as it was");
    }

    @Test void anAgentInUseIsFoundByItsId() {
        cr.checkin(admin, "Lib/Shared_copy.flow.json", flow("shared_copy"), "", true, null);
        cr.checkin(admin, "Lib/Caller.flow.json", flow("caller", "shared_copy"), "", true, null);
        assertEquals(List.of("Lib/Caller.flow.json"), cr.parentsOf("shared_copy"));
        refused("CR.IN_USE", () -> cr.deleteBot(admin, "Lib/Shared_copy.flow.json", null));
    }

    @Test void forgettingAnItemsVersionsLeavesThoseOfASimilarName() {
        for (String key : List.of("a_b/1", "axb/1"))
            new ItemVersions(db).keep("t", key, null, Map.of("n", 1), "create", "admin");
        new ItemVersions(db).forget("t", "a_b");
        assertEquals(List.of("axb/1"), db.query("SELECT item_key FROM item_versions WHERE kind = 't'").stream().map(r -> r.get("item_key")).toList());
    }

    /** A backslash before % or _ works only on databases that take it as the escape character: use Db.likeText with ESCAPE '!'. */
    @Test void noPatternIsEscapedWithABackslash() throws Exception {
        Path platform = Path.of("").toAbsolutePath().getParent();
        assertTrue(Files.isDirectory(platform.resolve("modules")), platform.toString());
        Pattern bad = Pattern.compile("\"\\\\\\\\[%_]\"");
        List<String> found = new ArrayList<>();
        for (String dir : List.of("control-room/src/main", "modules"))
            try (Stream<Path> files = Files.walk(platform.resolve(dir))) {
                for (Path f : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".java") && !p.toString().contains("src" + java.io.File.separator + "test"))::iterator) {
                    String s = Files.readString(f);
                    if (bad.matcher(s).find()) found.add(platform.relativize(f).toString());
                }
            }
        assertEquals(List.of(), found);
    }
}
