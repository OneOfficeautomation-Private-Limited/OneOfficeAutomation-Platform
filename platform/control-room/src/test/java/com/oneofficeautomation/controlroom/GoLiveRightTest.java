package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.function.Executable;

import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;

import static com.oneofficeautomation.controlroom.RepositoryLifecycleTest.flow;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Replacing a live version needs the go-live right (repo.production) at check-in and import too, as it does under
 * Versions. An agent without a live version goes live at check-in, or nothing could run it.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GoLiveRightTest {
    Db db; ControlRoom cr; ControlRoom.User admin, bob;

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-go-live");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        bob = RepositoryLifecycleTest.person(cr, admin, "bob", "bot_creator");
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    static OoaException refused(String code, Executable e) { OoaException x = assertThrows(OoaException.class, e); assertEquals(code, x.code()); return x; }
    Object live(String path) { return db.one("SELECT production_version FROM bots WHERE path = ?", path).get("production_version"); }

    @Test void aBuilderPutsTheFirstVersionLiveButDoesNotReplaceIt() {
        String p = "Pay/Invoices.flow.json";
        cr.checkin(bob, p, flow("invoices"), "", true, null);
        assertEquals(1, live(p));
        cr.checkout(bob, p, null);
        OoaException e = refused("CR.FORBIDDEN", () -> cr.checkin(bob, p, flow("invoices"), "", true, null));
        assertTrue(e.getMessage().contains("live version"), e.getMessage());
        assertEquals(1, ((Number) db.one("SELECT latest_version FROM bots WHERE path = ?", p).get("latest_version")).intValue(), "nothing is stored");
        cr.checkin(bob, p, flow("invoices"), "", false, null);
        assertEquals(1, live(p));
        cr.setProduction(admin, p, 2, null);
        cr.checkout(admin, p, null);
        cr.checkin(admin, p, flow("invoices"), "", true, null);
        assertEquals(3, live(p));
    }

    @Test void anAgentThatWasNeverLiveMayGoLiveAtALaterCheckIn() {
        String p = "Pay/Later.flow.json";
        cr.checkin(bob, p, flow("later"), "", false, null);
        cr.checkout(bob, p, null);
        cr.checkin(bob, p, flow("later"), "", true, null);
        assertEquals(2, live(p));
    }

    @SuppressWarnings("unchecked")
    @Test void importAsksForTheRightPerAgent() {
        String p = "Imp/Report.flow.json";
        cr.checkin(admin, p, flow("report"), "", true, null);
        Map<String, Object> bundle = cr.lifecycle.export(admin, List.<Object>of(p), "production", false, null);
        cr.platform.createRole(admin, "importer", "", List.of("repo.view", "repo.checkin", "lifecycle.import"), null);
        ControlRoom.User ivy = RepositoryLifecycleTest.person(cr, admin, "ivy", "importer");
        Map<String, Object> r = cr.lifecycle.importBundle(ivy, bundle, "overwrite", true, null, null);
        assertEquals(false, r.get("ok"));
        assertEquals("CR.FORBIDDEN", ((Map<String, Object>) ((Map<String, Object>) ((List<Object>) r.get("results")).get(0)).get("error")).get("code"));
        assertEquals(1, live(p));
        assertEquals(true, cr.lifecycle.importBundle(ivy, bundle, "overwrite", false, null, null).get("ok"));
        assertEquals(1, live(p));
        assertEquals(true, cr.lifecycle.importBundle(admin, bundle, "overwrite", true, null, null).get("ok"));
        assertEquals(3, live(p));
    }

    @Test void theApiGoesLiveOnlyWhenAskedAndSaysWhoMay() throws Exception {
        assertEquals(false, cr.me(bob).get("may_replace_live"));
        assertEquals(true, cr.me(admin).get("may_replace_live"));
        ControlRoomServer server = new ControlRoomServer(cr, "127.0.0.1", 0);
        server.start();
        try {
            String token = (String) cr.login("admin", "Admin-Passw0rd-2026", null).get("token");
            HttpResponse<String> r = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/api/repo/checkin"))
                    .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(JsonLite.write(Map.of("path", "Api/Silent.flow.json", "flow", flow("silent"))))).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, r.statusCode(), r.body());
            assertNull(live("Api/Silent.flow.json"));
        } finally { server.stop(); }
    }
}
