package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/** A cloud workspace's edition is its subscription, not "Unlicensed"; on premises the wording stays as it was. */
class CloudWorkspaceWordingTest {

    @Test
    void aCloudWorkspaceShowsItsSubscription() throws Exception {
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
        }
    }

    @Test
    void onPremisesIsNotACloudSubscription() throws Exception {
        Path data = Files.createTempDirectory("ooa-onprem-wording");
        ControlRoom cr = new ControlRoom(Db.embedded(data), data, FirstPartyPackages.registry(), null);
        ControlRoom.User admin = RepositoryLifecycleTest.boot(cr);
        assertNotEquals("Cloud subscription", cr.platform.license(admin).get("edition"));
    }
}
