package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.repository.StoreToolkits;
import com.oneofficeautomation.controlroom.repository.Templates;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.security.KeyPairGenerator;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Get from Store (3 Dec 2026): the store's signed catalogue names each template's publisher, page and the product
 * version it needs; an installed template is remembered with its version and updated to a newer one without going
 * live; the store's toolkit list shows whether each publisher is trusted here, with the key's fingerprint.
 */
class GetFromStoreTest {

    static Map<String, Object> template(String id, String version, String content, Map<String, Object> extra) {
        Map<String, Object> t = new LinkedHashMap<>(Map.of("id", id, "name", "Invoice reader", "category", "Finance", "description", "Reads invoices", "version", version,
            "bundle", Templates.bundleOf(Map.of("Finance/Invoice reader.flow.json", content), "store")));
        t.putAll(extra);
        return t;
    }

    @Test @SuppressWarnings("unchecked")
    void storeTemplatesShowTheirPublisherInstallAndUpdate() throws Exception {
        Map<String, String> vendor = License.newKeyPair();
        String v1 = JsonLite.write(LicensingAndChecksTest.agent("invoice_reader"));
        Map<String, Object> a = LicensingAndChecksTest.agent("invoice_reader");
        a.put("description", "version two");
        String v2 = JsonLite.write(a);
        Map<String, Object> partner = Map.of("publisher", "Sample Partner Ltd", "page", "https://store.example.test/items/invoice-reader", "min_product", "0.1.0");
        String feed1 = Templates.makeFeed("Store", List.of(template("invoice-reader", "1.0.0", v1, partner),
            template("future-thing", "1.0.0", v1, Map.of("min_product", "99.0.0", "page", "javascript:alert(1)"))), License.privateKey(vendor.get("private")));
        String feed2 = Templates.makeFeed("Store", List.of(template("invoice-reader", "1.1.0", v2, partner)), License.privateKey(vendor.get("private")));

        Path data = Files.createTempDirectory("ooa-store-templates");
        Db db = Db.embedded(data);
        try {
            ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
            ControlRoom.User admin = RepositoryLifecycleTest.boot(cr);
            Templates t = new Templates(cr, () -> License.publicKey(vendor.get("public")));
            t.upload(admin, feed1, null);
            List<Map<String, Object>> shown = (List<Map<String, Object>>) t.list(admin).get("templates");
            Map<String, Object> reader = shown.stream().filter(x -> x.get("id").equals("invoice-reader")).findFirst().orElseThrow();
            Map<String, Object> future = shown.stream().filter(x -> x.get("id").equals("future-thing")).findFirst().orElseThrow();
            assertEquals("Sample Partner Ltd", reader.get("publisher"), "the catalogue names the publisher");
            assertEquals("https://store.example.test/items/invoice-reader", reader.get("page"));
            assertEquals(true, reader.get("compatible"));
            assertEquals("ONEOFFICEAUTOMATION", future.get("publisher"), "without a publisher: ONEOFFICEAUTOMATION, as before");
            assertNull(future.get("page"), "only https links");
            assertEquals(false, future.get("compatible"));
            assertEquals("TEMPLATES.NEEDS_NEWER", assertThrows(OoaException.class, () -> t.install(admin, "vendor", "future-thing", "Store", null)).code());
            assertNull(reader.get("installed_version"));

            assertEquals(true, t.install(admin, "vendor", "invoice-reader", "From store", null).get("ok"));
            String path = "From store/Finance/Invoice reader.flow.json";
            assertEquals(1, ((Number) db.one("SELECT latest_version FROM bots WHERE path = ?", path).get("latest_version")).intValue());
            reader = ((List<Map<String, Object>>) t.list(admin).get("templates")).stream().filter(x -> x.get("id").equals("invoice-reader")).findFirst().orElseThrow();
            assertEquals("1.0.0", reader.get("installed_version"));
            assertEquals("From store", reader.get("installed_folder"));
            assertEquals(false, reader.get("update_available"));
            assertEquals("TEMPLATES.NOT_INSTALLED", assertThrows(OoaException.class, () -> t.update(admin, "vendor", "future-thing", null)).code());

            // a newer version in the catalogue: Update adds a new version of each agent in the same folder, not live
            cr.setProduction(admin, path, 1, null);
            Number live = (Number) db.one("SELECT production_version FROM bots WHERE path = ?", path).get("production_version");
            t.upload(admin, feed2, null);
            reader = ((List<Map<String, Object>>) t.list(admin).get("templates")).get(0);
            assertEquals(true, reader.get("update_available"));
            Map<String, Object> r = t.update(admin, "vendor", "invoice-reader", null);
            assertEquals(true, r.get("ok"), String.valueOf(r));
            assertEquals("1.1.0", r.get("version"));
            Map<String, Object> bot = db.one("SELECT latest_version, production_version FROM bots WHERE path = ?", path);
            assertTrue(((Number) bot.get("latest_version")).intValue() > live.intValue(), "a new version");
            assertEquals(live.intValue(), ((Number) bot.get("production_version")).intValue(), "the live version stays");
            reader = ((List<Map<String, Object>>) t.list(admin).get("templates")).get(0);
            assertEquals("1.1.0", reader.get("installed_version"));
            assertEquals(false, reader.get("update_available"));
            assertNotNull(db.one("SELECT seq FROM audit WHERE action = 'template.update'"));
        } finally { db.close(); }
    }

    @Test @SuppressWarnings("unchecked")
    void storeToolkitsShowTrustAndInstalledVersions() throws Exception {
        String key = Base64.getEncoder().encodeToString(KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic().getEncoded());
        String other = Base64.getEncoder().encodeToString(KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic().getEncoded());
        Path data = Files.createTempDirectory("ooa-store-toolkits");
        Db db = Db.embedded(data);
        try {
            ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
            ControlRoom.User admin = RepositoryLifecycleTest.boot(cr);
            String store = "https://store.example.test";
            assertEquals(StoreToolkits.DEFAULT_STORE, cr.storeToolkits.store(), "empty setting: the ONEOFFICEAUTOMATION store");
            assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> cr.platform.updateSettings(admin, Map.of("store_url", "http://plain.example"), null)).code());
            assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> cr.platform.updateSettings(admin, Map.of("store_url", "https://store.example.test/path?x"), null)).code());
            cr.platform.updateSettings(admin, Map.of("store_url", store + "/"), null);
            assertEquals(store, cr.storeToolkits.store());
            List<Map<String, Object>> raw = List.of(
                new LinkedHashMap<>(Map.of("id", "acme.excel", "name", "Excel", "publisher", "acme", "publisher_key", key, "version", "1.2.0", "min_product", "0.1.0",
                    "page", store + "/items/excel", "sha256", "a".repeat(64))),
                new LinkedHashMap<>(Map.of("id", "beta.pdf", "name", "PDF", "publisher", "beta", "publisher_key", key, "version", "2.0.0", "min_product", "99.0",
                    "page", "https://elsewhere.example/items/pdf")),
                new LinkedHashMap<>(Map.of("id", "Bad Id", "publisher", "acme", "version", "1.0.0")));
            cr.customToolkits.addPublisher(admin, "beta", other, null);
            db.update("INSERT INTO custom_toolkits (id, toolkit_id, version, name, publisher, sha256, size_bytes, uploaded_by, uploaded) VALUES (?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP)",
                "x1", "acme.excel", "1.0.0", "Excel", "acme", "b".repeat(64), 10, "admin");
            List<Map<String, Object>> shown = cr.storeToolkits.shape(store, raw);
            assertEquals(2, shown.size(), "an entry with a bad id is left out");
            Map<String, Object> excel = shown.get(0), pdf = shown.get(1);
            assertEquals("no", excel.get("trusted"));
            assertEquals(StoreToolkits.fingerprint(key), excel.get("fingerprint"));
            assertTrue(((String) excel.get("fingerprint")).matches("[0-9a-f]{4}( [0-9a-f]{4}){3}"));
            assertEquals(List.of("1.0.0"), excel.get("installed"));
            assertEquals(store + "/items/excel", excel.get("page"));
            assertEquals(true, excel.get("compatible"));
            assertEquals("other_key", pdf.get("trusted"), "trusted here with another key: shown, never replaced silently");
            assertEquals(false, pdf.get("compatible"));
            assertNull(pdf.get("page"), "links only into the store");
            cr.customToolkits.addPublisher(admin, "acme", key, null);
            assertEquals("yes", cr.storeToolkits.shape(store, raw).get(0).get("trusted"));
            cr.platform.updateSettings(admin, Map.of("store_url", "off"), null);
            assertEquals(List.of(), cr.storeToolkits.list(admin).get("toolkits"));
        } finally { db.close(); }
    }
}
