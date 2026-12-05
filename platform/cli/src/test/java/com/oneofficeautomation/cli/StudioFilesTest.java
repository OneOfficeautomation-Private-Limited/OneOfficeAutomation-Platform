package com.oneofficeautomation.cli;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Explorer file operations (copy, duplicate, upload, download) and Run from here / Run this step only. */
class StudioFilesTest {
    @Test void workspaceCopyDuplicateAndUploadStayInside() throws Exception {
        Path root = Files.createTempDirectory("ooa-files");
        Workspace ws = new Workspace(root);
        ws.createFolder("", "A");
        ws.createFolder("A", "Inner");
        Files.writeString(root.resolve("A/Inner/data.csv"), "x,y");
        Files.writeString(root.resolve("A/.hidden"), "secret");
        ws.createFolder("", "B");

        assertEquals("B/A", ws.copy("A", "B"));
        assertTrue(Files.isRegularFile(root.resolve("B/A/Inner/data.csv")));
        assertFalse(Files.exists(root.resolve("B/A/.hidden")), "hidden entries are not copied");
        assertEquals("B/A - Copy", ws.copy("A", "B"), "a taken name gets ' - Copy'");
        assertEquals("B/A - Copy (2)", ws.copy("A", "B"));
        assertEquals("WORKSPACE.INTO_ITSELF", assertThrows(com.oneofficeautomation.sdk.OoaException.class, () -> ws.copy("A", "A/Inner")).code());
        assertEquals("WORKSPACE.OUTSIDE", assertThrows(com.oneofficeautomation.sdk.OoaException.class, () -> ws.copy("../x", "B")).code());
        assertEquals("WORKSPACE.OUTSIDE", assertThrows(com.oneofficeautomation.sdk.OoaException.class, () -> ws.copy("A", "../..")).code());
        assertEquals("WORKSPACE.HIDDEN", assertThrows(com.oneofficeautomation.sdk.OoaException.class, () -> ws.copy("A/.hidden", "B")).code());

        ws.createBot("A", "Invoice", "TaskBot", v -> "{\"kind\":\"TaskBot\",\"id\":\"Invoice\",\"name\":\"Invoice\",\"steps\":[]}");
        assertEquals("A/Invoice - Copy.flow.json", ws.duplicate("A/Invoice.flow.json"), "the agent suffix is kept");

        assertEquals("B/report_1_.txt", ws.upload("B", "..\\..\\report[1].txt", "hello".getBytes()), "upload names lose folders and unsafe characters");
        assertEquals("B/report_1_ (2).txt", ws.upload("B", "report[1].txt", "again".getBytes()));
        assertEquals("hello", Files.readString(root.resolve("B/report_1_.txt")));
        assertEquals("WORKSPACE.OUTSIDE", assertThrows(com.oneofficeautomation.sdk.OoaException.class, () -> ws.upload("../..", "x.txt", new byte[0])).code());
    }

    @SuppressWarnings("unchecked")
    /** Phase 1.8: AGENTS.md and CLAUDE.md for coding assistants, written where missing and never over a person's own file. */
    @Test void agentsMdIsWrittenOnlyWhereMissing() throws Exception {
        Path root = Files.createTempDirectory("ooa-agents-md");
        new StudioServer(root, 0, Path.of("/nonexistent"));
        assertFalse(Files.exists(root.resolve("AGENTS.md")), "nothing without a start command that allows it (tests, embedding)");

        Files.writeString(root.resolve("CLAUDE.md"), "my own notes");
        new StudioServer(root, 0, Path.of("/nonexistent")).agentsMd(true, null);
        String agents = Files.readString(root.resolve("AGENTS.md"));
        for (String must : List.of(".flow.json", "contracts/flow-schema/flow.v1.json", "ooa catalog", "ooa validate", "ooa run -i", "Credential", "Vault", "ooa coding-skills install"))
            assertTrue(agents.contains(must), must);
        assertEquals("my own notes", Files.readString(root.resolve("CLAUDE.md")), "a person's own file is never overwritten");
        Files.writeString(root.resolve("AGENTS.md"), "edited");
        new StudioServer(root, 0, Path.of("/nonexistent")).agentsMd(true, null);
        assertEquals("edited", Files.readString(root.resolve("AGENTS.md")));
        assertTrue(String.valueOf(new Workspace(root).tree()).contains("AGENTS.md"), "shown in the workspace like any file");

        // --no-agents-md, and One CommandCenter's setting off (known at start with ooa server): nothing written, nothing removed
        Path other = Files.createTempDirectory("ooa-agents-md-off");
        new StudioServer(other, 0, Path.of("/nonexistent")).agentsMd(false, null);
        assertFalse(Files.exists(other.resolve("AGENTS.md")));
        new StudioServer(other, 0, Path.of("/nonexistent")).agentsMd(true, false);
        assertFalse(Files.exists(other.resolve("AGENTS.md")) || Files.exists(other.resolve("CLAUDE.md")));
        // Studio on its own starts before it signs in: the last answer counts
        new StudioServer(other, 0, Path.of("/nonexistent")).agentsMd(true, null);
        assertFalse(Files.exists(other.resolve("AGENTS.md")), "switched off at the last sign-in");
        new StudioServer(other, 0, Path.of("/nonexistent")).agentsMd(true, true);
        assertTrue(Files.exists(other.resolve("AGENTS.md")) && Files.readString(other.resolve("CLAUDE.md")).contains("AGENTS.md"));
        new StudioServer(root, 0, Path.of("/nonexistent")).agentsMd(true, false);
        assertTrue(Files.exists(root.resolve("AGENTS.md")), "switching it off removes nothing");
    }

    /** Phase 1.8: signing in reads One CommandCenter's studio_agents_md (GET auth/me) and keeps it for the next start. */
    @SuppressWarnings("unchecked")
    @Test void agentsMdFollowsTheCommandCenterSettingAtSignIn() throws Exception {
        Path data = Files.createTempDirectory("ooa-cr-agents-md"), ws = Files.createTempDirectory("ooa-ws-agents-md");
        var db = com.oneofficeautomation.controlroom.Db.embedded(data);
        var cr = new com.oneofficeautomation.controlroom.ControlRoom(db, data, com.oneofficeautomation.packages.FirstPartyPackages.registry(), null);
        String pw = cr.bootstrap();
        var server = new com.oneofficeautomation.controlroom.ControlRoomServer(cr, "127.0.0.1", 0);
        server.start();
        String crUrl = "http://127.0.0.1:" + server.port();
        try {
            String admin = (String) StudioControlRoomTest.call(crUrl, "POST", "/api/auth/login", Map.of("username", "admin", "password", pw), null).get("token");
            StudioControlRoomTest.call(crUrl, "POST", "/api/auth/password", Map.of("current", pw, "new", "Admin-Passw0rd-2026"), admin);
            assertEquals(true, StudioControlRoomTest.call(crUrl, "GET", "/api/auth/me", null, admin).get("studio_agents_md"), "on by default");
            assertEquals(200, StudioControlRoomTest.call(crUrl, "PUT", "/api/settings", Map.of("studio_agents_md", 0), admin).get("_status"));
            assertEquals(false, StudioControlRoomTest.call(crUrl, "GET", "/api/auth/me", null, admin).get("studio_agents_md"));

            int port = StudioControlRoomTest.freePort();
            new StudioServer(ws, port, Path.of("/nonexistent")).agentsMd(true, null).start();
            Files.delete(ws.resolve("AGENTS.md"));   // written at start: nothing was known yet
            Files.delete(ws.resolve("CLAUDE.md"));
            String studio = "http://127.0.0.1:" + port;
            Map<String, Object> login = Map.of("url", crUrl, "username", "admin", "password", "Admin-Passw0rd-2026");
            assertEquals(true, call(studio, "POST", "/api/cr/connect", login).get("connected"));
            assertFalse(Files.exists(ws.resolve("AGENTS.md")), "switched off in One CommandCenter");
            assertTrue(Files.readString(ws.resolve(".ooa/agents-md.json")).contains("false"));
            new StudioServer(ws, 0, Path.of("/nonexistent")).agentsMd(true, null);
            assertFalse(Files.exists(ws.resolve("AGENTS.md")), "the next start remembers it");

            StudioControlRoomTest.call(crUrl, "PUT", "/api/settings", Map.of("studio_agents_md", 1), admin);
            assertEquals(true, call(studio, "POST", "/api/cr/connect", login).get("connected"));
            assertTrue(Files.exists(ws.resolve("AGENTS.md")) && Files.exists(ws.resolve("CLAUDE.md")), "switched on again: written at sign-in");
            assertEquals(400, StudioControlRoomTest.call(crUrl, "PUT", "/api/settings", Map.of("studio_agents_md", 2), admin).get("_status"), "0 or 1 only");
        } finally { server.stop(); db.close(); }
    }

    @Test void fileEndpointsAndRunFromHere() throws Exception {
        Path root = Files.createTempDirectory("ooa-files-api");
        int port = StudioControlRoomTest.freePort();
        new StudioServer(root, port, Path.of("/nonexistent")).start();
        String base = "http://127.0.0.1:" + port;
        Files.createDirectories(root.resolve("Agents"));
        Files.writeString(root.resolve("Agents/one.flow.json"), "{\"kind\":\"TaskBot\",\"id\":\"one\",\"name\":\"one\",\"variables\":[],\"steps\":[]}");

        Map<String, Object> dup = call(base, "POST", "/api/files/duplicate", Map.of("path", "Agents/one.flow.json"));
        assertEquals("Agents/one - Copy.flow.json", dup.get("path"), String.valueOf(dup));
        assertEquals("one_-_Copy", ((Map<String, Object>) Ooa.codec().parse(Files.readString(root.resolve("Agents/one - Copy.flow.json")))).get("id"),
                "a duplicated agent gets its own id");
        assertEquals("one.flow.json", call(base, "POST", "/api/files/copy", Map.of("path", "Agents/one.flow.json", "to", "")).get("path"));
        assertEquals("one_copy", ((Map<String, Object>) Ooa.codec().parse(Files.readString(root.resolve("one.flow.json")))).get("id"),
                "a copy with the same name in another folder gets its own id too, so both can be checked in");
        assertEquals(400, ((Number) call(base, "POST", "/api/files/copy", Map.of("path", "Agents/one.flow.json", "to", "../outside")).get("_status")).intValue());

        HttpClient http = HttpClient.newHttpClient();
        HttpResponse<String> up = http.send(HttpRequest.newBuilder(URI.create(base + "/api/files/upload?parent=Agents&name=notes.txt"))
                .POST(HttpRequest.BodyPublishers.ofString("uploaded text")).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, up.statusCode(), up.body());
        assertEquals("uploaded text", Files.readString(root.resolve("Agents/notes.txt")));
        HttpResponse<byte[]> file = http.send(HttpRequest.newBuilder(URI.create(base + "/api/files/download?path=Agents/notes.txt")).build(), HttpResponse.BodyHandlers.ofByteArray());
        assertEquals("uploaded text", new String(file.body()));
        assertTrue(file.headers().firstValue("Content-Disposition").orElse("").contains("notes.txt"));
        HttpResponse<byte[]> zip = http.send(HttpRequest.newBuilder(URI.create(base + "/api/files/download?path=Agents")).build(), HttpResponse.BodyHandlers.ofByteArray());
        assertEquals('P', (char) zip.body()[0], "a folder downloads as a zip");
        HttpResponse<String> evil = http.send(HttpRequest.newBuilder(URI.create(base + "/api/files/download?path=..%2F..%2Fwindows")).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(400, evil.statusCode());
        assertTrue(evil.body().contains("WORKSPACE.OUTSIDE"));

        Map<String, Object> flow = Map.of("kind", "TaskBot", "id", "f", "name", "f",
                "variables", List.of(Map.of("name", "a", "type", "String", "direction", "output", "default", "-"), Map.of("name", "b", "type", "String", "direction", "output", "default", "-")),
                "steps", List.of(Map.of("id", "s1", "action", "core/set", "args", Map.of("variable", "a", "value", "one")),
                        Map.of("id", "s2", "action", "core/set", "args", Map.of("variable", "b", "value", "two"))));
        assertEquals(Map.of("a", "-", "b", "two"), runOutputs(base, Map.of("flow", flow, "start_at", "s2")));
        assertEquals(Map.of("a", "one", "b", "-"), runOutputs(base, Map.of("flow", flow, "only_step", "s1")));

        // after a full run, Run from here starts with the values that run had at the step
        assertEquals(Map.of("a", "one", "b", "two"), runOutputs(base, Map.of("flow", flow)));
        Map<String, Object> from = new java.util.HashMap<>(Map.of("flow", flow, "start_at", "s2"));
        assertEquals("step", call(base, "POST", "/api/runs", from).get("carried_over"));
        assertEquals(Map.of("a", "one", "b", "two"), runOutputs(base, from), "a comes from the last run although s1 is skipped");
        from.put("carry_over", false);
        assertEquals(Map.of("a", "-", "b", "two"), runOutputs(base, from), "with default values");

        // the agents list says which agents each one runs (Run agent steps, also inside blocks), for Studio's "Run by" note
        Files.writeString(root.resolve("Agents/parent.flow.json"), "{\"kind\":\"TaskBot\",\"id\":\"parent\",\"name\":\"parent\",\"variables\":[],\"steps\":["
                + "{\"id\":\"p1\",\"action\":\"core/run_bot\",\"args\":{\"automation\":\"one\"}},"
                + "{\"id\":\"p2\",\"action\":\"core/if\",\"args\":{\"condition\":true},\"children\":[{\"id\":\"p3\",\"action\":\"core/run_bot\",\"args\":{\"automation\":\"two\"}},"
                + "{\"id\":\"p4\",\"action\":\"core/run_bot\",\"args\":{\"automation\":\"one\"}}]}]}");
        List<Map<String, Object>> agents = (List<Map<String, Object>>) call(base, "GET", "/api/agents", null).get("agents");
        Map<String, Object> parent = agents.stream().filter(a -> "parent".equals(a.get("id"))).findFirst().orElseThrow();
        assertEquals(List.of("one", "two"), parent.get("runs"));
        assertEquals(List.of(), agents.stream().filter(a -> "one".equals(a.get("id"))).findFirst().orElseThrow().get("runs"));
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> runOutputs(String base, Map<String, Object> req) throws Exception {
        String id = String.valueOf(call(base, "POST", "/api/runs", req).get("run_id"));
        for (int i = 0; i < 100; i++) {
            Map<String, Object> r = call(base, "GET", "/api/runs/" + id, null);
            if (r.get("result") instanceof Map<?, ?> res) {
                assertEquals("success", res.get("status"), String.valueOf(res));
                return (Map<String, Object>) res.get("outputs");
            }
            Thread.sleep(50);
        }
        throw new AssertionError("run did not finish");
    }

    static Map<String, Object> call(String base, String method, String path, Object body) throws Exception {
        return StudioControlRoomTest.call(base, method, path, body, null);
    }
}
