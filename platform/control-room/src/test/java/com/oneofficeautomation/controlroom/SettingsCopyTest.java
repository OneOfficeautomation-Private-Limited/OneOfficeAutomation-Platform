package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The settings copy (kept 5 seconds) never holds values from before a change: other threads read settings all the
 * time (the SIEM sender, schedules, runners), and a read that overlaps a save must not keep the old values.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SettingsCopyTest {
    Db db; ControlRoom cr; ControlRoom.User admin;

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-settings-copy");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
    }

    @AfterAll void stop() { db.close(); }

    @Test void aReadThatAChangeOverlapsIsNotKept() {
        cr.platform.updateSettings(admin, Map.of("siem_https_auth", "splunk"), null);
        // another thread begins reading (it sees splunk) ...
        long before = cr.platform.settingsChanges();
        Map<String, Object> read = cr.platform.readSettings();
        assertEquals("splunk", read.get("siem_https_auth"));
        // ... a change is saved meanwhile ...
        cr.platform.updateSettings(admin, Map.of("siem_https_auth", "bearer"), null);
        // ... and the late read tries to become the copy: it is not kept
        cr.platform.keepSettings(read, before);
        assertEquals("bearer", cr.platform.setting("siem_https_auth"), "the copy does not hold the values from before the change");
    }

    @Test void aSavedChangeIsSeenAtOnceWhileOthersRead() throws Exception {
        AtomicBoolean on = new AtomicBoolean(true);
        List<Thread> readers = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Thread t = new Thread(() -> { while (on.get()) cr.platform.setting("siem_https_auth"); }, "settings-reader-" + i);
            t.setDaemon(true); t.start(); readers.add(t);
        }
        try {
            for (int i = 0; i < 150; i++) {
                String want = i % 2 == 0 ? "bearer" : "splunk";
                cr.platform.updateSettings(admin, Map.of("siem_https_auth", want), null);
                assertEquals(want, cr.platform.setting("siem_https_auth"), "change " + i + " is seen straight after it is saved");
            }
        } finally {
            on.set(false);
            for (Thread t : readers) t.join(5000);
        }
    }
}
