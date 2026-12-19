package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** RU-061: a check-in that names the version its copy was made from is refused when a newer one was checked in meanwhile. */
class CheckinBaseVersionTest {

    @Test void aStaleBaseVersionIsRefusedAndNoBaseIsAsBefore() throws Exception {
        Path data = Files.createTempDirectory("ooa-base-version");
        Db db = Db.embedded(data);
        try {
            ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
            ControlRoom.User admin = RepositoryLifecycleTest.boot(cr);
            String path = "Desk/Order.flow.json";
            cr.checkin(admin, path, RepositoryLifecycleTest.flow("order"), "v1", true, null);
            cr.checkout(admin, path, null, null);
            assertEquals(2, ((Number) cr.checkin(admin, path, RepositoryLifecycleTest.flow("order"), "v2", false, 1, null).get("version")).intValue());
            cr.checkout(admin, path, null, null);
            OoaException e = assertThrows(OoaException.class, () -> cr.checkin(admin, path, RepositoryLifecycleTest.flow("order"), "stale", false, 1, null));
            assertEquals("CR.CONFLICT", e.code());
            assertTrue(e.getMessage().contains("v2"), e.getMessage());
            // older clients send no base version: today's behaviour
            assertEquals(3, ((Number) cr.checkin(admin, path, RepositoryLifecycleTest.flow("order"), "v3", false, null).get("version")).intValue());
        } finally { db.close(); }
    }
}
