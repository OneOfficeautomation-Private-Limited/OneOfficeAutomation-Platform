package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.modules.search.SearchModule;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** G5: search finds only what the person's own pages would show; each source is a switch; recent items; other words. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SearchTest {
    Path data; Db db; ControlRoom cr;
    ControlRoom.User admin, vera;
    SearchModule s;

    @BeforeAll void start() throws Exception {
        data = Files.createTempDirectory("ooa-search");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        vera = RepositoryLifecycleTest.person(cr, admin, "vera", "viewer");
        s = cr.modules.service(SearchModule.class);
        cr.checkin(admin, "Finance/Pay vendor.flow.json", KernelTestKit.flow("pay"), "v1", true, null);
        cr.createLocker(admin, "FinanceVault", "", List.of(), null);
        cr.setCredential(admin, "FinanceVault", "Vendor_portal", "password", "do-not-show-1", null);
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    @SuppressWarnings("unchecked")
    Map<String, List<Map<String, Object>>> found(ControlRoom.User u, String q) {
        Map<String, List<Map<String, Object>>> out = new LinkedHashMap<>();
        for (Object g : (List<Object>) s.search(u, q).get("groups")) {
            Map<String, Object> m = (Map<String, Object>) g;
            out.put((String) m.get("source"), (List<Map<String, Object>>) m.get("items"));
        }
        return out;
    }

    @Test void findsWhatThePagesWouldShowAndNothingMore() {
        Map<String, List<Map<String, Object>>> a = found(admin, "vendor");
        assertEquals("Pay vendor", a.get("agents").get(0).get("label"));
        assertEquals("#/automation?q=Pay%20vendor", a.get("agents").get(0).get("open"));
        assertEquals("Vendor_portal", a.get("credentials").get(0).get("label"), "credentials by name");
        assertFalse(String.valueOf(a).contains("do-not-show-1"), "never a credential's value");
        assertTrue(found(admin, "vera").containsKey("users"));
        assertFalse(found(vera, "vera").containsKey("users"), "a viewer cannot open Users, so search shows no users");
        assertFalse(found(vera, "vendor").containsKey("credentials"), "nor credentials in a locker they are not in");
        assertTrue(found(admin, "x").isEmpty(), "one letter finds nothing yet");
    }

    @Test void eachSourceIsASwitch() {
        cr.platform.updateSettings(admin, Map.of("search_source_agents", 0), null);
        try {
            assertFalse(found(admin, "vendor").containsKey("agents"));
            @SuppressWarnings("unchecked") Map<String, Map<String, Object>> src = (Map<String, Map<String, Object>>) s.config().get("sources");
            assertEquals(false, src.get("agents").get("on"));
            assertEquals(true, src.get("pages").get("on"));
        } finally { cr.platform.updateSettings(admin, Map.of("search_source_agents", 1), null); }
        assertThrows(OoaException.class, () -> cr.platform.updateSettings(admin, Map.of("search_recent_days", 0), null));
    }

    @Test @SuppressWarnings("unchecked") void recentItemsArePerPersonAndCanBeSwitchedOff() {
        s.remember(admin, Map.of("source", "agents", "ref", "Finance/Pay vendor.flow.json", "label", "Pay vendor", "open", "#/automation?q=Pay%20vendor"));
        s.remember(admin, Map.of("source", "agents", "ref", "Finance/Pay vendor.flow.json", "label", "Pay vendor", "open", "#/automation?q=Pay%20vendor"));
        assertEquals(1, ((List<Object>) s.recent(admin).get("items")).size(), "opened twice: once in the list");
        assertEquals(0, ((List<Object>) s.recent(vera).get("items")).size(), "someone else's are their own");
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> s.remember(admin, Map.of("source", "agents", "ref", "x", "label", "x", "open", "javascript:alert(1)"))).code());
        cr.platform.updateSettings(admin, Map.of("search_recent", 0), null);
        try {
            assertEquals(false, s.recent(admin).get("on"));
            assertEquals(false, s.remember(admin, Map.of("source", "runs", "ref", "r1", "label", "r1", "open", "#/activity?run=r1")).get("ok"));
        } finally { cr.platform.updateSettings(admin, Map.of("search_recent", 1), null); }
        s.forget(admin);
        assertEquals(0, ((List<Object>) s.recent(admin).get("items")).size());
    }

    @Test @SuppressWarnings("unchecked") void otherWordsPerPageAreEditableByAdministrators() {
        s.setWords(admin, Map.of("page", "devices", "words", "robots, , robots, boxes"), null);
        assertEquals("robots, boxes", ((Map<String, Object>) s.config().get("words")).get("devices"));
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> s.setWords(vera, Map.of("page", "devices", "words", "x"), null)).code());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> s.setWords(admin, Map.of("page", "../x", "words", "x"), null)).code());
        s.setWords(admin, Map.of("page", "devices", "words", ""), null);
        assertEquals(SearchModule.DEFAULT_WORDS.get("devices"), ((Map<String, Object>) s.config().get("words")).get("devices"), "empty puts back the default");
    }
}
