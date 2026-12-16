package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Help links (13 Nov 2026 round 3, item 6): where the Docs and Video links point is set in Settings (a company's own
 * copy for servers with no internet), and links changed after a release come from <data>/config/help-links.json, read
 * on each call so no rebuild or restart is needed; a broken file is reported and ignored.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class HelpLinksTest {
    Path data; Db db; ControlRoom cr; ControlRoom.User admin; ControlRoomServer server;

    static String code(Runnable r) { try { r.run(); return "ok"; } catch (OoaException e) { return e.code(); } }

    @BeforeAll void start() throws Exception {
        data = Files.createTempDirectory("ooa-help-links");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        server = new ControlRoomServer(cr, "127.0.0.1", 0);
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    @Test @SuppressWarnings("unchecked")
    void addressesComeFromSettingsAndLinksFromTheFileReadEachTime() throws Exception {
        assertEquals("CR.BAD_INPUT", code(() -> cr.platform.updateSettings(admin, Map.of("help_docs_base", "docs.example.com"), null)));
        assertEquals("CR.BAD_INPUT", code(() -> cr.platform.updateSettings(admin, Map.of("help_video_base", "javascript:alert(1)"), null)));
        cr.platform.updateSettings(admin, Map.of("help_docs_base", "https://intranet.example.com/ooa-docs/"), null);

        Map<String, Object> first = server.helpLinks();
        assertEquals(ControlRoom.VERSION, first.get("version"));
        assertEquals("https://intranet.example.com/ooa-docs/", first.get("docs_base"));
        assertEquals("", first.get("video_base"));
        assertEquals(Map.of(), first.get("links"));

        Path file = data.resolve("config").resolve("help-links.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"links\": {\"page:schedules\": {\"video\": \"https://youtu.be/abc\"}}}", StandardCharsets.UTF_8);
        Map<String, Object> links = (Map<String, Object>) server.helpLinks().get("links");
        assertEquals("https://youtu.be/abc", ((Map<String, Object>) links.get("page:schedules")).get("video"));   // no restart

        Files.writeString(file, "{ not json", StandardCharsets.UTF_8);
        Map<String, Object> broken = server.helpLinks();
        assertEquals(Map.of(), broken.get("links"));
        assertTrue(String.valueOf(broken.get("problem")).startsWith("help-links.json could not be read"));
        Files.delete(file);
    }

    /** G1 (16 Dec 2026): links go through the docs site's link service and videos open in a new tab, unless set otherwise. */
    @Test void linkModeAndVideoOpenWithDefaultsAndOnlyKnownValues() {
        Map<String, Object> first = server.helpLinks(admin);
        assertEquals("service", first.get("link_mode"));
        assertEquals("tab", first.get("video_open"));
        assertEquals("CR.BAD_INPUT", code(() -> cr.platform.updateSettings(admin, Map.of("help_link_mode", "proxy"), null)));
        assertEquals("CR.BAD_INPUT", code(() -> cr.platform.updateSettings(admin, Map.of("help_video_open", "window"), null)));
        cr.platform.updateSettings(admin, Map.of("help_link_mode", "direct", "help_video_open", "panel"), null);
        Map<String, Object> own = server.helpLinks(admin);
        assertEquals("direct", own.get("link_mode"));
        assertEquals("panel", own.get("video_open"));
        cr.platform.updateSettings(admin, Map.of("help_link_mode", "service", "help_video_open", "tab"), null);
    }

    /** Phase 3.10: the Help menu's release notes, support and feedback addresses: ours while empty, a company's own, or off. */
    @Test void helpMenuAddressesWithDefaultsAndOff() {
        cr.platform.updateSettings(admin, Map.of("help_docs_base", "", "help_link_mode", "service"), null);   // whatever another test left
        Map<String, Object> first = server.helpLinks(admin);
        // G3: empty, through the link service's menu keys (the docs site's /go table says where they go)
        String v = java.net.URLEncoder.encode(ControlRoom.VERSION, java.nio.charset.StandardCharsets.UTF_8);
        assertEquals("https://docs.oneofficeautomation.com/go?k=menu%3Arelease-notes&v=" + v + "&kind=doc", first.get("release_notes_url"));
        assertEquals("https://docs.oneofficeautomation.com/go?k=menu%3Asupport&v=" + v + "&kind=doc", first.get("support_url"));
        assertEquals("https://docs.oneofficeautomation.com/go?k=menu%3Afeedback&v=" + v + "&kind=doc", first.get("feedback_url"));
        // direct links: the built-in addresses, release notes at this version's entry
        cr.platform.updateSettings(admin, Map.of("help_link_mode", "direct"), null);
        Map<String, Object> direct = server.helpLinks(admin);
        assertEquals("https://downloads.oneofficeautomation.com/releases/index.html#v" + ControlRoom.VERSION, direct.get("release_notes_url"), "this version's entry");
        assertEquals("https://support.oneofficeautomation.com/", direct.get("support_url"));
        assertEquals("https://support.oneofficeautomation.com/tickets/new", direct.get("feedback_url"));
        // an own docs address: its /go
        cr.platform.updateSettings(admin, Map.of("help_link_mode", "service", "help_docs_base", "https://intranet.example.com/ooa-docs"), null);
        assertEquals("https://intranet.example.com/ooa-docs/go?k=menu%3Asupport&v=" + v + "&kind=doc", server.helpLinks(admin).get("support_url"));
        cr.platform.updateSettings(admin, Map.of("help_docs_base", ""), null);

        assertEquals("CR.BAD_INPUT", code(() -> cr.platform.updateSettings(admin, Map.of("help_support_url", "support.example.com"), null)));
        assertEquals("CR.BAD_INPUT", code(() -> cr.platform.updateSettings(admin, Map.of("help_feedback_url", "javascript:alert(1)"), null)));
        cr.platform.updateSettings(admin, Map.of("help_support_url", "https://help.example.com/it", "help_feedback_url", "OFF", "help_release_notes_url", "off"), null);
        Map<String, Object> own = server.helpLinks(admin);
        assertEquals("https://help.example.com/it", own.get("support_url"));
        assertEquals("off", own.get("feedback_url"), "off hides the item, whatever its case");
        assertEquals("off", own.get("release_notes_url"));
        assertEquals("off", cr.platform.setting("help_feedback_url"));
        cr.platform.updateSettings(admin, Map.of("help_support_url", "", "help_feedback_url", "", "help_release_notes_url", ""), null);
        assertEquals("https://docs.oneofficeautomation.com/go?k=menu%3Asupport&v=" + v + "&kind=doc", server.helpLinks(admin).get("support_url"), "empty again: ours again");
    }

    /** Phase 3.10 (P9): what Copy support details needs; the installation id only for administrators and people who manage users. */
    @Test void supportDetailsAndTheInstallationIdForAdministratorsOnly() {
        Map<String, Object> mine = server.helpLinks(admin);
        assertEquals(cr.db.schemaVersion(), mine.get("schema"));
        assertTrue(((Number) mine.get("schema")).intValue() > 0);
        assertEquals(cr.licensing.installId(), mine.get("install_id"));
        assertTrue(String.valueOf(mine.get("install_id")).startsWith("OOA-"));
        Map<String, Object> vic = cr.createUser(admin, "vic", "Vic", "viewer", null);
        ControlRoom.User viewer = new ControlRoom.User(String.valueOf(vic.getOrDefault("id", "vic")), "vic", "viewer", "Vic", false);
        Map<String, Object> theirs = server.helpLinks(viewer);
        assertFalse(theirs.containsKey("install_id"), "not for a viewer");
        assertEquals(mine.get("schema"), theirs.get("schema"));
        assertFalse(server.helpLinks().containsKey("install_id"));
    }

    /** Phase 3.10: the console's What's new list is bundled, in Studio's format, and every entry's page exists. */
    @Test @SuppressWarnings("unchecked")
    void theConsolesWhatsNewList() {
        List<Object> entries = ControlRoomServer.whatsNew();
        assertFalse(entries.isEmpty());
        Path docs = Path.of("../../docs");
        for (Object o : entries) {
            Map<String, Object> e = (Map<String, Object>) o;
            assertTrue(String.valueOf(e.get("date")).matches("\\d{4}-\\d{2}-\\d{2}"), String.valueOf(e));
            assertFalse(String.valueOf(e.get("title")).isBlank());
            assertFalse(String.valueOf(e.get("text")).isBlank());
            assertFalse(String.valueOf(e).matches("(?is).*(uipath|automation anywhere|blue prism|power automate|\\baa\\b).*"), "no other products' names: " + e);
            if (e.get("doc") != null && Files.isDirectory(docs)) assertTrue(Files.isRegularFile(docs.resolve(e.get("doc") + ".md")), "the docs page exists: " + e.get("doc"));
        }
    }
}
