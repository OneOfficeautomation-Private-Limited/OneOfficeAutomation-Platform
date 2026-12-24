package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Manage review PL6: the Licenses Allocation list is paged, searched, filtered and sorted on the server, shows disabled
 * holders and seats under names no longer here, and gives or takes back seats for many people within the seat limit.
 */
class LicenseAllocationTest {

    @Test @SuppressWarnings("unchecked")
    void peopleArePagedFilteredAndChangedInBulk() throws Exception {
        Path data = Files.createTempDirectory("ooa-lic-alloc");
        Db db = Db.embedded(data);
        try {
            ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
            ControlRoom.User admin = RepositoryLifecycleTest.boot(cr);
            for (int i = 1; i <= 12; i++) RepositoryLifecycleTest.person(cr, admin, "user" + (i < 10 ? "0" : "") + i, "bot_creator");
            ControlRoom.User dev = new ControlRoom.User("user01", "user01", "bot_creator", "user01", false);
            Map<String, String> kp = License.newKeyPair();
            cr.licensing.useKeyForTests(License.publicKey(kp.get("public")));
            cr.licensing.clock = Clock.fixed(LocalDate.of(2026, 11, 1).atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC);
            Map<String, Integer> seats = new LinkedHashMap<>(Map.of("developer", 3, "citizen_developer", 0, "attended_runner", 5, "unattended_runner", 1));
            cr.licensing.install(admin, new License("LIC-ALLOC", "Test", "Enterprise", LocalDate.of(2026, 1, 1), LocalDate.of(2027, 12, 31), 14, seats, "")
                .sign(License.privateKey(kp.get("private"))), null);
            LicenseAllocation a = new LicenseAllocation(cr);

            // only people who manage users (or administrators) see the list
            assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> a.page(dev, Map.of())).code());

            // bulk give stops at the seats left, and says so per person
            Map<String, Object> r = a.bulk(admin, "developer", List.of("user01", "user02", "user03", "user04", "nobody"), true, null);
            assertEquals(3, r.get("changed"));
            assertEquals(2, r.get("failed"));
            List<Map<String, Object>> res = (List<Map<String, Object>>) r.get("results");
            assertEquals("given", res.get(0).get("status"));
            assertEquals("failed", res.get(3).get("status"));
            assertTrue(String.valueOf(res.get(3).get("error")).contains("seats are in use"), String.valueOf(res.get(3)));
            assertEquals(3L, cr.licensing.used("developer"));
            assertEquals("unchanged", ((List<Map<String, Object>>) a.bulk(admin, "developer", List.of("user01"), true, null).get("results")).get(0).get("status"));
            assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> a.bulk(admin, "unattended_runner", List.of("user01"), true, null)).code(), "runner seats go one by one");
            assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> a.bulk(admin, "developer", List.of(), true, null)).code());

            // a disabled holder stays in the list; a seat under a name no longer here shows too
            db.update("UPDATE users SET enabled = FALSE WHERE username = ?", "user02");
            db.update("INSERT INTO license_assignments (principal_type, principal, license_type, assigned, assigned_by) VALUES (?,?,?,?,?)", "user", "ghost", "attended_runner", Instant.now(), "test");
            Map<String, Object> p = a.page(admin, Map.of("limit", "5"));
            assertEquals(14, p.get("total"), "13 people and one name no longer here");
            assertEquals(5, ((List<?>) p.get("people")).size());
            assertEquals(1L, p.get("disabled_holders"));
            assertEquals(1L, p.get("missing_holders"));
            List<Map<String, Object>> held = (List<Map<String, Object>>) a.page(admin, Map.of("seat", "developer")).get("people");
            assertEquals(List.of("user01", "user02", "user03"), held.stream().map(x -> x.get("username")).toList());
            assertEquals("disabled", held.get(1).get("state"));
            assertEquals("missing", ((List<Map<String, Object>>) a.page(admin, Map.of("state", "missing")).get("people")).get(0).get("state"));
            assertEquals(10, a.page(admin, Map.of("seat", "none")).get("total"), "14 less three developers and the name no longer here");
            assertEquals(3, a.page(admin, Map.of("q", "USER1", "seat", "none")).get("total"), "user10, user11 and user12 match, none holds a seat");
            List<Map<String, Object>> page2 = (List<Map<String, Object>>) a.page(admin, Map.of("sort", "-seats", "offset", "0", "limit", "4")).get("people");
            assertEquals(1, ((List<?>) page2.get(0).get("seats")).size());
            assertEquals(List.of("admin", "ghost"), ((List<Map<String, Object>>) a.page(admin, Map.of("sort", "username", "limit", "2")).get("people")).stream().map(x -> x.get("username")).toList());
            assertEquals("user12", ((List<Map<String, Object>>) a.page(admin, Map.of("sort", "-username", "limit", "1")).get("people")).get(0).get("username"));

            // bulk take back, the missing name too
            Map<String, Object> back = a.bulk(admin, "attended_runner", List.of("ghost"), false, null);
            assertEquals(1, back.get("changed"));
            assertEquals(0L, cr.licensing.used("attended_runner"));
            assertEquals(2, a.bulk(admin, "developer", List.of("user02", "user03"), false, null).get("changed"));
            assertEquals(1L, cr.licensing.used("developer"));
            assertNotNull(db.one("SELECT seq FROM audit WHERE action = 'license.unassign' AND object_id = 'ghost'"));
        } finally { db.close(); }
    }
}
