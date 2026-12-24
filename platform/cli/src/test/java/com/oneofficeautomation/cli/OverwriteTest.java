package com.oneofficeautomation.cli;

import com.oneofficeautomation.controlroom.*;
import com.oneofficeautomation.packages.FirstPartyPackages;
import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.util.*;

import static com.oneofficeautomation.cli.StudioServerRoutesTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Nobody's work is replaced unseen: saves of a file that changed, and check-ins over a newer version (item 3, 23 Dec 2026). */
@SuppressWarnings("unchecked")
class OverwriteTest {
    private static Map<String, Object> flow(String message) {
        return Map.of("kind", "TaskBot", "id", "order_bot", "name", "Order", "variables", List.of(), "steps", List.of(Map.of("id", "s1", "action", "core/log", "args", Map.of("message", message))));
    }

    @Test void aSaveNeverReplacesAFileThatChangedSinceItWasOpened() throws Exception {
        Path root = Files.createTempDirectory("ooa-overwrite");
        int port = StudioControlRoomTest.freePort();
        new StudioServer(root, port, Path.of("/nonexistent")).start();
        String base = "http://127.0.0.1:" + port, bot = "/api/bot?path=a.flow.json";
        call(base, "PUT", bot, flow("one"));
        String opened = (String) call(base, "GET", bot, null).get("hash");

        // two windows opened the same version; the first saves, then saves again with what the save gave back
        String first = (String) call(base, "PUT", bot + "&base=" + opened, flow("window 1")).get("hash");
        first = (String) call(base, "PUT", bot + "&base=" + first, flow("window 1 again")).get("hash");
        Map<String, Object> refused = call(base, "PUT", bot + "&base=" + opened, flow("window 2"));
        assertEquals("STUDIO.CHANGED_ELSEWHERE", code(refused));
        assertTrue(Files.readString(root.resolve("a.flow.json")).contains("window 1 again"));
        // the same content is no conflict; Keep mine saves over the version the person saw, which stays an earlier save
        assertEquals(200, call(base, "PUT", bot + "&base=" + opened, flow("window 1 again")).get("_status"));
        assertEquals(200, call(base, "PUT", bot + "&base=" + first, flow("window 2")).get("_status"));
        assertEquals(3, ((List<?>) call(base, "GET", "/api/history?path=a.flow.json", null).get("saves")).size());
        // without a base (an older page) a save is taken as before
        assertEquals(200, call(base, "PUT", bot, flow("old page")).get("_status"));

        // text items the same way
        Files.writeString(root.resolve("x.py"), "print(1)\n");
        String py = (String) call(base, "GET", "/api/item?path=x.py", null).get("hash");
        Files.writeString(root.resolve("x.py"), "print(2)\n");   // a coding assistant
        assertEquals("STUDIO.CHANGED_ELSEWHERE", code(call(base, "PUT", "/api/item?path=x.py&base=" + py, Map.of("text", "print(3)\n"))));

        // the page asks which open files changed; one that is gone or outside is left out
        Map<String, Object> h = (Map<String, Object>) call(base, "POST", "/api/files/hashes", Map.of("paths", List.of("a.flow.json", "x.py", "gone.py", "../out.py"))).get("hashes");
        assertEquals(Set.of("a.flow.json", "x.py"), h.keySet());
        assertNotEquals(py, h.get("x.py"));
        // a file deleted meanwhile is written again: it keeps the person's work
        Files.delete(root.resolve("x.py"));
        assertEquals(200, call(base, "PUT", "/api/item?path=x.py&base=" + py, Map.of("text", "print(3)\n")).get("_status"));
    }

    @Test void aCheckInNeverReplacesANewerVersionUnseen() throws Exception {
        Path data = Files.createTempDirectory("ooa-cr-overwrite"), wsA = Files.createTempDirectory("ooa-ws-ann"), wsB = Files.createTempDirectory("ooa-ws-bob");
        Db db = Db.embedded(data);
        ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        String pw = cr.bootstrap();
        ControlRoomServer server = new ControlRoomServer(cr, "127.0.0.1", 0);
        server.start();
        String crUrl = "http://127.0.0.1:" + server.port();
        try {
            String t0 = (String) StudioControlRoomTest.call(crUrl, "POST", "/api/auth/login", Map.of("username", "admin", "password", pw), null).get("token");
            StudioControlRoomTest.call(crUrl, "POST", "/api/auth/password", Map.of("current", pw, "new", "Admin-Passw0rd-2026"), t0);
            String admin = (String) StudioControlRoomTest.call(crUrl, "POST", "/api/auth/login", Map.of("username", "admin", "password", "Admin-Passw0rd-2026"), null).get("token");
            String tmp = (String) StudioControlRoomTest.call(crUrl, "POST", "/api/users", Map.of("username", "bob", "role", "bot_creator"), admin).get("temporary_password");
            String tb = (String) StudioControlRoomTest.call(crUrl, "POST", "/api/auth/login", Map.of("username", "bob", "password", tmp), null).get("token");
            StudioControlRoomTest.call(crUrl, "POST", "/api/auth/password", Map.of("current", tmp, "new", "bob-Passw0rd-99"), tb);
            String a = studio(wsA, crUrl, "admin", "Admin-Passw0rd-2026"), b = studio(wsB, crUrl, "bob", "bob-Passw0rd-99");
            String path = "Desk/Order.flow.json", bot = "/api/bot?path=" + enc(path);
            Files.createDirectories(wsA.resolve("Desk"));

            call(a, "PUT", bot, flow("v1"));
            assertEquals(1, version(checkIn(a, path, null)));
            // Ann changes her copy without checking it out; Bob checks in v2
            call(a, "PUT", bot, flow("ann"));
            call(b, "POST", "/api/cr/checkout", Map.of("path", path));
            call(b, "PUT", bot, flow("bob's v2"));
            assertEquals(2, version(checkIn(b, path, null)));
            assertEquals("STUDIO.CR_NEWER_VERSION", code(checkIn(a, path, null)));

            // checking it out, as the old message said, keeps her copy, says it is behind, and does not open the way
            Map<String, Object> out = call(a, "POST", "/api/cr/checkout", Map.of("path", path));
            assertEquals(true, out.get("kept"));
            assertEquals(2, ((Number) out.get("behind")).intValue());
            assertEquals(1, ((Number) out.get("made_from")).intValue());
            Map<String, Object> refused = checkIn(a, path, null);
            assertEquals("STUDIO.CR_NEWER_VERSION", code(refused), String.valueOf(refused));
            assertTrue(String.valueOf(refused).contains("than v1"), String.valueOf(refused));

            // Revert edits goes back to the version the copy was made from, v1, not to the latest
            assertEquals(1, version(call(a, "POST", "/api/cr/revert", Map.of("local", path))));
            assertTrue(Files.readString(wsA.resolve(path)).contains("v1"));
            call(a, "PUT", bot, flow("ann"));

            // her answer names the version she saw: one that is newer still is refused, the right one goes in
            assertEquals("CR.CONFLICT", code(checkIn(a, path, 1)));
            assertEquals(3, version(checkIn(a, path, 2)));
            // up to date again: the next check-ins ask nothing
            call(a, "PUT", bot, flow("ann v4"));
            assertEquals(4, version(checkIn(a, path, null)));

            // an older version checked out on purpose, to go back to it, is no conflict; Revert goes back to that version
            assertEquals(1, version(call(a, "POST", "/api/cr/checkout", Map.of("path", path, "version", 1))));
            call(a, "PUT", bot, flow("v1 mended"));
            assertEquals(1, version(call(a, "POST", "/api/cr/revert", Map.of("local", path))));
            call(a, "PUT", bot, flow("v1 mended"));
            assertEquals(5, version(checkIn(a, path, null)));

            // a copy from before the base version was kept: worked out from its content
            Files.delete(wsB.resolve(".ooa/bases.json"));
            call(b, "PUT", bot, flow("bob again"));
            Map<String, Object> old = checkIn(b, path, null);
            assertEquals("STUDIO.CR_NEWER_VERSION", code(old));
            assertTrue(String.valueOf(old).contains("than v2"), String.valueOf(old));

            // checked out by someone else: the repository says by whom, not that there is a newer version
            call(a, "POST", "/api/cr/checkout", Map.of("path", path));
            assertTrue(String.valueOf(checkIn(b, path, null)).contains("Checked out by admin"));
        } finally { server.stop(); db.close(); }
    }

    private static String studio(Path ws, String crUrl, String user, String password) throws Exception {
        int port = StudioControlRoomTest.freePort();
        new StudioServer(ws, port, Path.of("/nonexistent")).start();
        String base = "http://127.0.0.1:" + port;
        assertEquals(true, call(base, "POST", "/api/cr/connect", Map.of("url", crUrl, "username", user, "password", password)).get("connected"));
        return base;
    }
    private static Map<String, Object> checkIn(String studio, String path, Integer replaces) throws Exception {
        Map<String, Object> b = new HashMap<>(Map.of("local", path, "comment", "c", "production", false));
        if (replaces != null) b.put("replaces", replaces);
        return call(studio, "POST", "/api/cr/checkin", b);
    }
    private static int version(Map<String, Object> r) { assertNotNull(r.get("version"), String.valueOf(r)); return ((Number) r.get("version")).intValue(); }
}
