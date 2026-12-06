package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 4.8a-b: a model connection names one fallback and a data region. Saving refuses a loop, a chain longer than
 * three fallbacks and a fallback the connection's roles could not use; deleting a connection others fall back to is
 * refused with their names; runners get the fallback, the data region and the retirement date.
 */
class ModelFallbackTest {

    static Map<String, Object> conn(String name, Object... more) {
        Map<String, Object> c = new LinkedHashMap<>(Map.of("name", name, "provider", "openai", "model", "gpt-4o-mini"));
        for (int i = 0; i < more.length; i += 2) c.put((String) more[i], more[i + 1]);
        return c;
    }

    static String code(Runnable r) {
        try { r.run(); return "ok"; } catch (OoaException e) { return e.code() + ": " + e.getMessage(); }
    }

    @Test @SuppressWarnings("unchecked")
    void fallbacksAreCheckedWhenSavedAndDeletedAndGoToRunners() throws Exception {
        Path data = Files.createTempDirectory("ooa-model-fallback");
        Db db = Db.embedded(data);
        try {
            ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
            ControlRoom.User admin = RepositoryLifecycleTest.boot(cr);
            Platform p = cr.platform;
            p.saveModelConnection(admin, conn("d"), null);
            p.saveModelConnection(admin, conn("c", "fallback", "d"), null);
            p.saveModelConnection(admin, conn("b", "fallback", "c", "data_region", "European Union"), null);
            p.saveModelConnection(admin, conn("a", "fallback", "b", "data_region", "India", "retires_on", "2026-01-31"), null);

            assertTrue(code(() -> p.saveModelConnection(admin, conn("a", "fallback", "a"), null)).contains("its own fallback"));
            assertTrue(code(() -> p.saveModelConnection(admin, conn("a", "fallback", "nope"), null)).contains("no model connection named"));
            assertTrue(code(() -> p.saveModelConnection(admin, conn("d", "fallback", "a"), null)).contains("loop: d > a > b > c > d"), "a loop through others");
            p.saveModelConnection(admin, conn("e"), null);
            assertTrue(code(() -> p.saveModelConnection(admin, conn("d", "fallback", "e"), null)).contains("at most 3"), "a > b > c > d > e is four fallbacks");
            assertTrue(code(() -> p.saveModelConnection(admin, conn("e", "data_region", "<script>"), null)).startsWith("CR.BAD_INPUT"));
            p.saveModelConnection(admin, conn("e", "data_region", "Région Île-de-France"), null);   // any language

            // roles: a fallback must be usable by every role that may use the connection naming it
            p.saveModelConnection(admin, conn("hr-only", "allowed_roles", List.of("bot_creator")), null);
            assertTrue(code(() -> p.saveModelConnection(admin, conn("e", "fallback", "hr-only"), null)).contains("may not be used by every role"), "e is for every role");
            p.saveModelConnection(admin, conn("e", "fallback", "hr-only", "allowed_roles", List.of("bot_creator")), null);
            assertTrue(code(() -> p.saveModelConnection(admin, conn("hr-only", "allowed_roles", List.of("admin")), null)).contains("may not be used by every role"),
                    "narrowing the fallback's roles is checked too");

            // deleting a connection others fall back to is refused with their names
            String refused = code(() -> p.deleteModelConnection(admin, "b", null));
            assertTrue(refused.startsWith("CR.CONFLICT") && refused.contains("fallback of a"), refused);
            Map<String, Object> listedB = p.modelConnections(admin).stream().filter(x -> "b".equals(x.get("name"))).findFirst().orElseThrow();
            assertEquals(List.of("a"), listedB.get("fallback_of"));
            assertEquals("c", listedB.get("fallback"));
            assertEquals("European Union", listedB.get("data_region"));

            // runners get the fallback, data region and retirement date
            List<Map<String, Object>> job = (List<Map<String, Object>>) p.connectionsForJob(List.of("admin")).get("connections");
            Map<String, Object> a = job.stream().filter(x -> "a".equals(x.get("name"))).findFirst().orElseThrow();
            assertEquals("b", a.get("fallback"));
            assertEquals("India", a.get("data_region"));
            assertEquals("2026-01-31", a.get("retires_on"));
            assertFalse(job.stream().filter(x -> "d".equals(x.get("name"))).findFirst().orElseThrow().containsKey("fallback"));
            assertFalse(db.query("SELECT seq FROM audit WHERE action = 'connection.save' AND details LIKE ?", "%\"fallback\":\"b\"%").isEmpty(), "the fallback is in the Audit Trail");
        } finally { db.close(); }
    }
}
