package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.repository.Templates;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Manage review PL9 and PL10: a template counts as installed only where the install record put its agents (exact paths,
 * still there), never because an agent of the same file name sits elsewhere; an uploaded catalogue shows its source and
 * date, can be removed, and an older signed catalogue does not replace a newer one unless confirmed.
 */
class ManageReviewTemplatesTest {

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> shown(Templates t, ControlRoom.User by) { return (List<Map<String, Object>>) t.list(by).get("templates"); }

    static Map<String, Object> one(Templates t, ControlRoom.User by, String id) {
        return shown(t, by).stream().filter(x -> id.equals(x.get("id"))).findFirst().orElseThrow();
    }

    @Test @SuppressWarnings("unchecked")
    void installsComeFromTheRecordAndOlderCataloguesAskFirst() throws Exception {
        Map<String, String> vendor = License.newKeyPair();
        List<Map<String, Object>> list = List.of(
            new LinkedHashMap<>(Map.of("id", "invoices", "name", "Invoices", "category", "Finance", "version", "1.0",
                "bundle", Templates.bundleOf(Map.of("Finance/Inv.flow.json", TemplatesTest.flow("tpl_invoices")), "test"))),
            new LinkedHashMap<>(Map.of("id", "other", "name", "Other", "category", "IT", "version", "1.0",
                "bundle", Templates.bundleOf(Map.of("X/Inv.flow.json", TemplatesTest.flow("tpl_other")), "test"))));
        Instant t0 = Instant.parse("2026-10-01T00:00:00Z"), t1 = Instant.parse("2026-11-01T00:00:00Z"), t2 = Instant.parse("2026-12-01T00:00:00Z");
        String newer = Templates.makeFeed("Test", list, License.privateKey(vendor.get("private")), t2);
        String older = Templates.makeFeed("Test", list, License.privateKey(vendor.get("private")), t1);
        String oldest = Templates.makeFeed("Test", list, License.privateKey(vendor.get("private")), t0);

        Path data = Files.createTempDirectory("ooa-tpl-pl9");
        Db db = Db.embedded(data);
        try {
            ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
            ControlRoom.User admin = RepositoryLifecycleTest.boot(cr);
            cr.platform.updateSettings(admin, Map.of("template_catalog_url", "off"), null);
            // an earlier release's install record (installed.json) moves into the table, its paths worked out from the folder
            Path legacy = data.resolve("templates").resolve("installed.json");
            Files.createDirectories(legacy.getParent());
            Files.writeString(legacy, "{\"vendor:other\":{\"version\":\"0.9\",\"folder\":\"Old\",\"installed\":\"2026-09-01T00:00:00Z\",\"by\":\"admin\"}}");
            Templates t = new Templates(cr, () -> License.publicKey(vendor.get("public")));

            assertEquals(Map.of("source", "off"), t.catalogue());
            assertEquals(2, t.upload(admin, newer, null).get("templates"));

            // an agent with the same file name elsewhere does not make a template installed
            cr.checkin(admin, "Elsewhere/Inv.flow.json", LicensingAndChecksTest.agent("someone_elses"), "v1", true, null);
            assertEquals(false, one(t, admin, "invoices").get("installed"));
            assertEquals(List.of(), one(t, admin, "invoices").get("installed_in"));

            Map<String, Object> r = t.install(admin, "vendor", "invoices", "Ready", null);
            assertEquals(true, r.get("ok"), String.valueOf(r));
            Map<String, Object> inv = one(t, admin, "invoices");
            assertEquals(true, inv.get("installed"));
            List<Map<String, Object>> where = (List<Map<String, Object>>) inv.get("installed_in");
            assertEquals(1, where.size());
            assertEquals("Ready", where.get(0).get("folder"));
            assertEquals(List.of("Ready/Finance/Inv.flow.json"), where.get(0).get("paths"));
            assertEquals("1.0", inv.get("installed_version"));
            assertNotNull(db.one("SELECT id FROM template_installs WHERE template_key = 'vendor:invoices' AND folder = 'Ready'"));

            // the legacy record: moved into the table; installed once its agent is at the folder's path
            assertFalse(Files.exists(legacy));
            assertNotNull(db.one("SELECT id FROM template_installs WHERE template_key = 'vendor:other' AND folder = 'Old'"));
            assertEquals(false, one(t, admin, "other").get("installed"), "nothing at Old/X/Inv.flow.json yet");
            cr.checkin(admin, "Old/X/Inv.flow.json", LicensingAndChecksTest.agent("tpl_other"), "v1", true, null);
            Map<String, Object> other = one(t, admin, "other");
            assertEquals(true, other.get("installed"));
            assertEquals(true, other.get("update_available"), "0.9 installed, 1.0 in the catalogue");

            // its agents deleted: no longer installed
            db.update("UPDATE bots SET deleted_at = ?, deleted_by = ? WHERE path = ?", Instant.now(), "admin", "Ready/Finance/Inv.flow.json");
            assertEquals(false, one(t, admin, "invoices").get("installed"));

            // PL10: the catalogue's source and date; an older one is refused unless confirmed
            Map<String, Object> c = t.catalogue();
            assertEquals("uploaded", c.get("source"));
            assertEquals(t2.toString(), c.get("created"));
            assertEquals("admin", c.get("uploaded_by"));
            assertEquals(c, t.list(admin).get("catalogue"));
            assertEquals("TEMPLATES.OLDER", assertThrows(OoaException.class, () -> t.upload(admin, older, null)).code());
            assertEquals(t1.toString(), t.upload(admin, older, true, null).get("created"));
            assertEquals(t1.toString(), t.catalogue().get("created"));

            // removing the file goes back to the catalogue address (off here); an older file than any seen is still refused
            assertEquals("off", t.removeUpload(admin, null).get("source"));
            assertEquals("CR.NOT_FOUND", assertThrows(OoaException.class, () -> t.removeUpload(admin, null)).code());
            assertEquals("TEMPLATES.OLDER", assertThrows(OoaException.class, () -> t.upload(admin, oldest, null)).code(), "no rolling back to before the newest seen");
            assertEquals(2, t.upload(admin, newer, null).get("templates"));
            assertNotNull(db.one("SELECT seq FROM audit WHERE action = 'template.catalogue_remove'"));

            ControlRoom.User dev = RepositoryLifecycleTest.person(cr, admin, "dina", "bot_creator");
            assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> t.removeUpload(dev, null)).code());
        } finally { db.close(); }
    }
}
