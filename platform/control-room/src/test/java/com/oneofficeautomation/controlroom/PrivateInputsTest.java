package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 2.12: a private input is kept encrypted in run history and shown as ****; the runner gets the real value. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PrivateInputsTest {
    Db db; ControlRoom cr; ControlRoom.User admin; Path data;
    Map<String, Object> dev;

    @SuppressWarnings("unchecked")
    @BeforeAll void start() throws Exception {
        data = Files.createTempDirectory("ooa-private");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        Map<String, Object> flow = (Map<String, Object>) JsonLite.parse("{\"kind\":\"TaskBot\",\"id\":\"pin\",\"name\":\"Pin\","
                + "\"variables\":[{\"name\":\"pin\",\"type\":\"String\",\"direction\":\"input\",\"private\":true},"
                + "{\"name\":\"who\",\"type\":\"String\",\"direction\":\"input\"}],"
                + "\"steps\":[{\"id\":\"s1\",\"action\":\"core/log\",\"args\":{\"message\":\"hi\"}}]}");
        cr.checkin(admin, "Sec/Pin.flow.json", flow, "v1", true, null);
        Map<String, Object> r = cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "PIN-PC", "pin-pc", "Windows 11", "0.2.0", null);
        dev = cr.device((String) r.get("device_id"), (String) r.get("secret"));
    }
    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    @Test @SuppressWarnings("unchecked")
    void privateInputIsMaskedInHistoryButReachesTheRunner() {
        String runId = (String) cr.startRun("admin", "admin", "Sec/Pin.flow.json", (String) dev.get("id"), Map.of("pin", "4471-secret", "who", "Ann"), "manual", null).get("run_id");
        String stored = (String) db.one("SELECT inputs FROM runs WHERE id = ?", runId).get("inputs");
        assertFalse(stored.contains("4471-secret"), "kept encrypted: " + stored);
        assertTrue(stored.contains("Ann"));
        Map<String, Object> shown = (Map<String, Object>) JsonLite.parse((String) cr.run(admin, runId, 0).get("inputs"));
        assertEquals("****", shown.get("pin"));
        assertEquals("Ann", shown.get("who"));
        Map<String, Object> job = cr.claimNext(dev);
        assertNotNull(job);
        assertEquals("4471-secret", ((Map<String, Object>) job.get("inputs")).get("pin"), "the runner gets the real value");
    }

    @Test @SuppressWarnings("unchecked")
    void runAgainKeepsThePrivateInput() {
        String first = (String) cr.startRun("admin", "admin", "Sec/Pin.flow.json", (String) dev.get("id"), Map.of("pin", "9910-again"), "manual", null).get("run_id");
        cr.claimNext(dev);
        String again = (String) cr.rerun(admin, first, null).get("run_id");
        assertFalse(((String) db.one("SELECT inputs FROM runs WHERE id = ?", again).get("inputs")).contains("9910-again"));
        Map<String, Object> job = cr.claimNext(dev);
        assertEquals(again, job.get("run_id"));
        assertEquals("9910-again", ((Map<String, Object>) job.get("inputs")).get("pin"));
    }
}
