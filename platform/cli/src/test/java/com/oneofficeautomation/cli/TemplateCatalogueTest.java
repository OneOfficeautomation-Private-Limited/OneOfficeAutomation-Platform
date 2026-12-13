package com.oneofficeautomation.cli;

import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.License;
import com.oneofficeautomation.packages.FirstPartyPackages;
import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * K7: the template catalogue published with each release, made from the repository's templates folder by
 * "ooa release templates". Every template must import into a fresh One CommandCenter (checksums and validation pass).
 */
class TemplateCatalogueTest {

    @Test @SuppressWarnings("unchecked")
    void everyPublishedTemplateInstalls() throws Exception {
        Path templates = Path.of(System.getProperty("ooa.examples")).getParent().resolve("templates");
        Path work = Files.createTempDirectory("ooa-catalogue");
        Map<String, String> kp = License.newKeyPair();
        Files.writeString(work.resolve("private.key"), kp.get("private"));
        Path out = work.resolve("templates.json");
        assertEquals(0, ReleaseCommand.templates(Map.of("dir", templates.toString(), "key", work.resolve("private.key").toString(), "out", out.toString())));

        Path data = Files.createTempDirectory("ooa-catalogue-cr");
        Db db = Db.embedded(data);
        try {
            ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), Ooa.schemaValidator());
            String pw = cr.bootstrap();
            String t0 = (String) cr.login("admin", pw, null).get("token");
            cr.changePassword(cr.session(t0), pw, "Admin-Passw0rd-2026", t0, null);
            ControlRoom.User admin = cr.session((String) cr.login("admin", "Admin-Passw0rd-2026", null).get("token"));
            var t = com.oneofficeautomation.controlroom.repository.Templates.withKey(cr, License.publicKey(kp.get("public")));
            assertEquals(6, ((Number) t.upload(admin, Files.readString(out), null).get("templates")).intValue());
            for (Map<String, Object> tpl : (List<Map<String, Object>>) t.list(admin).get("templates")) {
                Map<String, Object> r = t.install(admin, "vendor", (String) tpl.get("id"), "Templates", null);
                assertEquals(true, r.get("ok"), tpl.get("id") + ": " + r);
            }
            assertEquals(6, db.query("SELECT path FROM bots WHERE path LIKE 'Templates/%'").size());
        } finally { db.close(); }
    }

    /** The store's folder (Get from Store) adds publisher, page and min_product; they reach the signed catalogue. */
    @Test @SuppressWarnings("unchecked")
    void theStoresFieldsReachTheSignedCatalogue() throws Exception {
        Path dir = Files.createTempDirectory("ooa-store-folder");
        Path t = Files.createDirectories(dir.resolve("invoice-reader").resolve("agents"));
        Files.writeString(t.resolve("001.json"), com.oneofficeautomation.sdk.JsonLite.write(Map.of("kind", "TaskBot", "id", "invoice_reader", "name", "Invoice reader",
            "steps", List.of(Map.of("id", "1", "action", "core/set", "args", Map.of("variable", "note", "value", "ok"))))));
        Files.writeString(dir.resolve("invoice-reader").resolve("template.json"), "{\"name\":\"Invoice reader\",\"description\":\"Reads invoices\",\"category\":\"Finance\","
            + "\"version\":\"1.1.0\",\"publisher\":\"Sample Partner Ltd\",\"page\":\"https://store.example.test/items/invoice-reader\",\"min_product\":\"0.2.0\","
            + "\"agents\":{\"/Agents/Store/Invoice reader\":\"agents/001.json\"}}");
        Map<String, String> kp = License.newKeyPair();
        Files.writeString(dir.resolve("k.key"), kp.get("private"));
        Path out = dir.resolve("templates.json");
        assertEquals(0, ReleaseCommand.templates(Map.of("dir", dir.toString(), "key", dir.resolve("k.key").toString(), "out", out.toString())));
        Map<String, Object> got = com.oneofficeautomation.controlroom.repository.Templates.readFeed(Files.readString(out), License.publicKey(kp.get("public"))).get(0);
        assertEquals("Sample Partner Ltd", got.get("publisher"));
        assertEquals("https://store.example.test/items/invoice-reader", got.get("page"));
        assertEquals("0.2.0", got.get("min_product"));
        assertEquals("1.1.0", got.get("version"));
    }
}
