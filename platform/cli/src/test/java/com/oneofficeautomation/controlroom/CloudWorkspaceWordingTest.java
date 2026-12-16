package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/**
 * A cloud workspace speaks to a customer who installs nothing: the edition is the subscription, and phase 1 of
 * Install and set up says what the service already did, all done. On premises the wording stays as it was.
 */
class CloudWorkspaceWordingTest {

    @Test @SuppressWarnings("unchecked")
    void aCloudWorkspaceShowsItsSubscriptionAndAFinishedPhaseOne() throws Exception {
        Path data = Files.createTempDirectory("ooa-cloud-wording");
        Db base = Db.embedded(data);
        assumeFalse(base.sqlServer, "tenants need PostgreSQL or H2");
        try (Tenants region = new Tenants(base, data, Vault.ofKey(new byte[32], "test"), "in", "in.ooa.test", FirstPartyPackages::registry, null)) {
            Map<String, Object> t = region.create("acme", "Acme", null, Map.of("developer", 2, "unattended_runner", 2), "op");
            ControlRoom cr = region.serve("acme").cr;
            ControlRoom.User admin = TenantsTest.signIn(cr, (String) t.get("admin_password"));

            Map<String, Object> lic = cr.platform.license(admin);
            assertEquals("Cloud subscription", lic.get("edition"));
            assertEquals("seats per license type; see Manage > Licenses", lic.get("limits"));

            Map<String, Object> guide = cr.setup.steps(admin, true);
            Map<String, Object> first = ((List<Map<String, Object>>) guide.get("phases")).get(0);
            assertEquals("server", first.get("id"));
            assertEquals("Your workspace", first.get("name"));
            List<Map<String, Object>> steps = (List<Map<String, Object>>) first.get("steps");
            assertEquals(List.of("Your workspace is ready", "Data stored and backed up", "Secure address", "Seats from your subscription"),
                    steps.stream().map(s -> s.get("title")).toList());
            for (Map<String, Object> s : steps) {
                assertEquals("done", s.get("status"), String.valueOf(s));
                assertNull(s.get("command"), "no server command for a cloud customer: " + s);
            }
            String seats = String.valueOf(steps.get(3).get("detail"));
            assertTrue(seats.contains("Developer 0 of 2 in use"), seats);
            assertTrue(seats.contains("Unattended Runner 0 of 2 in use"), seats);
            assertFalse(seats.contains("Citizen Developer"), "types with no seats are left out: " + seats);
            assertFalse(String.valueOf(steps.get(0).get("detail")).contains("Unlicensed"));
        }
    }

    @Test @SuppressWarnings("unchecked")
    void onPremisesKeepsTheServerPhase() throws Exception {
        Path data = Files.createTempDirectory("ooa-onprem-wording");
        ControlRoom cr = new ControlRoom(Db.embedded(data), data, FirstPartyPackages.registry(), null);
        ControlRoom.User admin = RepositoryLifecycleTest.boot(cr);
        Map<String, Object> first = ((List<Map<String, Object>>) cr.setup.steps(admin, false).get("phases")).get(0);
        assertEquals("Server", first.get("name"));
        assertEquals("Install One CommandCenter", ((List<Map<String, Object>>) first.get("steps")).get(0).get("title"));
        assertNotEquals("Cloud subscription", cr.platform.license(admin).get("edition"));
    }
}
