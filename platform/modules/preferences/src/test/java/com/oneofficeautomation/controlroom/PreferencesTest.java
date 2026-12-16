package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.modules.preferences.PreferencesModule;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** G4: each person's own text size, density, language of dates, time zone and clock; checked, and only their own. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PreferencesTest {
    Path data; Db db; ControlRoom cr;
    ControlRoom.User admin, carl;
    PreferencesModule p;

    @BeforeAll void start() throws Exception {
        data = Files.createTempDirectory("ooa-preferences");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        carl = RepositoryLifecycleTest.person(cr, admin, "carl", "viewer");
        p = cr.modules.service(PreferencesModule.class);
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    @SuppressWarnings("unchecked")
    Map<String, Object> of(ControlRoom.User u) { return (Map<String, Object>) p.mine(u).get("preferences"); }

    @Test void choicesAreKeptPerPersonAndChecked() {
        assertEquals("", of(carl).get("text_size"), "nothing chosen: as the browser does");
        p.save(carl, Map.of("text_size", "large", "density", "compact", "locale", "en-GB", "time_zone", "Asia/Kolkata", "hour_cycle", "h23"));
        Map<String, Object> mine = of(carl);
        assertEquals("large", mine.get("text_size"));
        assertEquals("compact", mine.get("density"));
        assertEquals("en-GB", mine.get("locale"));
        assertEquals("Asia/Kolkata", mine.get("time_zone"));
        assertEquals("h23", mine.get("hour_cycle"));
        assertEquals("", of(admin).get("text_size"), "someone else's are their own");
        p.save(carl, Map.of("density", ""));
        assertEquals("", of(carl).get("density"), "empty goes back to the browser's");
        assertEquals("large", of(carl).get("text_size"), "what was not sent stays");
        for (Map<String, Object> bad : List.of(Map.<String, Object>of("text_size", "huge"), Map.<String, Object>of("time_zone", "Mars/Base"),
                Map.<String, Object>of("locale", "<b>"), Map.<String, Object>of("hour_cycle", "h25"), Map.<String, Object>of("theme", "dark")))
            assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> p.save(carl, bad), String.valueOf(bad)).code());
    }
}
