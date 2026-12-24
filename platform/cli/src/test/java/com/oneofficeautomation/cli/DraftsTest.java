package com.oneofficeautomation.cli;

import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.time.*;
import java.util.*;
import java.util.stream.Stream;

import static com.oneofficeautomation.cli.StudioServerRoutesTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Drafts of unsaved changes and the earlier saves of each item (upgrade review, 23 Dec 2026, item 2). */
@SuppressWarnings("unchecked")
class DraftsTest {
    private static final String A = "My Agents/Report.flow.json";

    private static Map<String, Object> flow(String message) {
        return Map.of("kind", "TaskBot", "id", "report", "name", "Report", "steps", List.of(Map.of("id", "s1", "action", "core/log", "args", Map.of("message", message))));
    }
    private static List<Map<String, Object>> list(Map<String, Object> r, String key) { return (List<Map<String, Object>>) r.get(key); }

    @Test void draftsAndEarlierSavesThroughTheServer() throws Exception {
        Path root = Files.createTempDirectory("ooa-kept-work");
        int port = StudioControlRoomTest.freePort();
        new StudioServer(root, port, Path.of("/nonexistent")).start();
        String base = "http://127.0.0.1:" + port, item = "/api/drafts/item?path=" + enc(A), bot = "/api/bot?path=" + enc(A), history = "/api/history?path=" + enc(A);
        Files.createDirectories(root.resolve("My Agents"));
        call(base, "PUT", bot, flow("one"));
        Map<String, Object> none = call(base, "GET", "/api/drafts", null);
        assertEquals(5, ((Number) none.get("seconds")).intValue(), "the default until One CommandCenter says otherwise");
        assertTrue(list(none, "drafts").isEmpty());

        // a draft leaves the saved agent as it is, is listed, and is not a workspace file
        assertEquals(200, call(base, "PUT", item, Map.of("content", flow("draft"))).get("_status"));
        assertTrue(Files.readString(root.resolve(A)).contains("one"));
        Map<String, Object> d = list(call(base, "GET", "/api/drafts", null), "drafts").get(0);
        assertEquals(A, d.get("path"));
        assertEquals(false, d.get("changed"));
        assertTrue(String.valueOf(call(base, "GET", item, null).get("content")).contains("draft"));
        assertFalse(String.valueOf(call(base, "GET", "/api/tree", null)).contains("drafts"));

        // saving does not touch a draft by itself (it may be one that is still offered), but the draft says the file changed
        call(base, "PUT", bot, flow("two"));
        assertEquals(true, list(call(base, "GET", "/api/drafts", null), "drafts").get(0).get("changed"));

        // set aside: the draft becomes an earlier save, before the save that was replaced
        assertEquals(200, call(base, "POST", "/api/drafts/set-aside?path=" + enc(A), Map.of()).get("_status"));
        assertTrue(list(call(base, "GET", "/api/drafts", null), "drafts").isEmpty());
        List<Map<String, Object>> saves = list(call(base, "GET", history, null), "saves");
        assertEquals(2, saves.size());
        assertEquals(true, saves.get(0).get("draft"));
        assertTrue(String.valueOf(call(base, "GET", history + "&id=" + saves.get(0).get("id"), null).get("content")).contains("draft"));
        assertTrue(String.valueOf(call(base, "GET", history + "&id=" + saves.get(1).get("id"), null).get("content")).contains("one"));

        // a draft equal to the saved file is not offered; Discard removes one
        call(base, "PUT", item, Map.of("content", flow("two")));
        assertTrue(list(call(base, "GET", "/api/drafts", null), "drafts").isEmpty());
        call(base, "PUT", item, Map.of("content", flow("three")));
        assertEquals(200, call(base, "DELETE", item, null).get("_status"));
        assertEquals(404, call(base, "GET", item, null).get("_status"));

        // a renamed folder takes drafts and earlier saves along; a deleted item leaves nothing for a new one of its name
        call(base, "PUT", item, Map.of("content", flow("four")));
        call(base, "POST", "/api/files/rename", Map.of("path", "My Agents", "name", "Finance"));
        String moved = "Finance/Report.flow.json";
        assertEquals(moved, list(call(base, "GET", "/api/drafts", null), "drafts").get(0).get("path"));
        assertEquals(2, list(call(base, "GET", "/api/history?path=" + enc(moved), null), "saves").size());
        call(base, "POST", "/api/files/delete", Map.of("path", moved));
        call(base, "PUT", "/api/bot?path=" + enc(moved), flow("new"));
        assertTrue(list(call(base, "GET", "/api/drafts", null), "drafts").isEmpty());
        assertTrue(list(call(base, "GET", "/api/history?path=" + enc(moved), null), "saves").isEmpty());

        // text items too; paths and ids stay inside the workspace
        Files.writeString(root.resolve("clean.py"), "print(1)\n");
        Instant yesterday = Instant.now().minus(Duration.ofDays(1)).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        Files.setLastModifiedTime(root.resolve("clean.py"), FileTime.from(yesterday));
        call(base, "PUT", "/api/item?path=clean.py", Map.of("text", "print(2)\n"));
        Map<String, Object> first = list(call(base, "GET", "/api/history?path=clean.py", null), "saves").get(0);
        assertEquals(yesterday, Instant.parse(String.valueOf(first.get("at"))), "shown with the time it was saved, not the time it was replaced");
        assertEquals("print(1)\n", call(base, "GET", "/api/history?path=clean.py&id=" + first.get("id"), null).get("content"));
        assertEquals("WORKSPACE.OUTSIDE", code(call(base, "PUT", "/api/drafts/item?path=" + enc("../x.py"), Map.of("content", "x"))));
        assertEquals("WORKSPACE.HIDDEN", code(call(base, "GET", "/api/history?path=" + enc(".ooa/drafts.json"), null)));
        assertEquals(404, call(base, "GET", "/api/history?path=clean.py&id=" + enc("../path.txt"), null).get("_status"));
        assertEquals(400, call(base, "PUT", "/api/drafts/item?path=clean.py", Map.of("content", flow("x"))).get("_status"), "a script is text");
    }

    @Test void keepsTheLastTwentySavesAndCleansUp() throws Exception {
        Path root = Files.createTempDirectory("ooa-drafts-keep");
        Workspace ws = new Workspace(root);
        Drafts d = new Drafts(ws, Ooa.codec());
        Path f = root.resolve("a.txt");
        Files.writeString(f, "0");
        for (int i = 1; i <= 25; i++) { d.beforeSave("a.txt", "" + i); Files.writeString(f, "" + i); }
        d.beforeSave("a.txt", "25");   // saved again without a change: nothing new
        List<Map<String, Object>> saves = d.history("a.txt");
        assertEquals(Drafts.KEEP, saves.size());
        assertEquals("24", d.saved("a.txt", String.valueOf(saves.get(0).get("id"))).get("content"));
        assertEquals("5", d.saved("a.txt", String.valueOf(saves.get(19).get("id"))).get("content"));

        // off: no draft is written, whatever the page asks
        d.remember(0);
        assertEquals("STUDIO.DRAFTS_OFF", assertThrows(com.oneofficeautomation.sdk.OoaException.class, () -> d.put("a.txt", "x", null)).code());
        d.remember(9);
        assertEquals(9, new Drafts(ws, Ooa.codec()).seconds(), "remembered for the next start");

        // what is kept for a file that is gone goes after a while, not at once
        d.put("a.txt", "unsaved", null);
        Files.delete(f);
        assertTrue(d.list().isEmpty());
        assertEquals(1, count(root.resolve(".ooa/drafts")));
        FileTime old = FileTime.from(Instant.now().minus(Duration.ofDays(31)));
        for (String s : List.of("drafts", "history")) try (Stream<Path> all = Files.list(root.resolve(".ooa/" + s))) { for (Path p : all.toList()) Files.setLastModifiedTime(p, old); }
        d.list();
        assertEquals(0, count(root.resolve(".ooa/drafts")));
        assertEquals(0, count(root.resolve(".ooa/history")));
    }

    @Test void theAdministratorsSettingReachesStudio() throws Exception {
        Path data = Files.createTempDirectory("ooa-cr-drafts"), root = Files.createTempDirectory("ooa-ws-drafts");
        var db = com.oneofficeautomation.controlroom.Db.embedded(data);
        var cr = new com.oneofficeautomation.controlroom.ControlRoom(db, data, com.oneofficeautomation.packages.FirstPartyPackages.registry(), null);
        String pw = cr.bootstrap();
        var server = new com.oneofficeautomation.controlroom.ControlRoomServer(cr, "127.0.0.1", 0);
        server.start();
        String crUrl = "http://127.0.0.1:" + server.port();
        try {
            String admin = (String) StudioControlRoomTest.call(crUrl, "POST", "/api/auth/login", Map.of("username", "admin", "password", pw), null).get("token");
            StudioControlRoomTest.call(crUrl, "POST", "/api/auth/password", Map.of("current", pw, "new", "Admin-Passw0rd-2026"), admin);
            int port = StudioControlRoomTest.freePort();
            new StudioServer(root, port, Path.of("/nonexistent")).start();
            String studio = "http://127.0.0.1:" + port;
            call(studio, "POST", "/api/cr/connect", Map.of("url", crUrl, "username", "admin", "password", "Admin-Passw0rd-2026"));
            assertEquals(5, ((Number) call(studio, "GET", "/api/drafts", null).get("seconds")).intValue());
            assertEquals(200, StudioControlRoomTest.call(crUrl, "PUT", "/api/settings", Map.of("studio_draft_seconds", 0), admin).get("_status"));
            assertEquals(0, ((Number) call(studio, "GET", "/api/drafts", null).get("seconds")).intValue(), "read again each time Studio opens");
            assertEquals(400, StudioControlRoomTest.call(crUrl, "PUT", "/api/settings", Map.of("studio_draft_seconds", 601), admin).get("_status"));
        } finally { server.stop(); db.close(); }
    }

    private static long count(Path dir) throws Exception { try (Stream<Path> s = Files.list(dir)) { return s.count(); } }
}
