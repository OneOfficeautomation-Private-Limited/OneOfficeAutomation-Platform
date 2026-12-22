package com.oneofficeautomation.cli;

import com.oneofficeautomation.controlroom.*;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import org.junit.jupiter.api.Test;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Studio's private workspace working with the Control Room public repository: connect, check in, check out, locks, undo. */
class StudioControlRoomTest {
    static final HttpClient HTTP = HttpClient.newHttpClient();

    @SuppressWarnings("unchecked")
    static Map<String, Object> call(String base, String method, String path, Object body, String bearer) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(JsonLite.write(body)))
                .header("Content-Type", "application/json");
        if (bearer != null) b.header("Authorization", "Bearer " + bearer);
        HttpResponse<String> r = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
        Map<String, Object> m = new LinkedHashMap<>(r.body().isBlank() ? Map.of() : (Map<String, Object>) JsonLite.parse(r.body()));
        m.put("_status", r.statusCode());
        return m;
    }

    static int freePort() throws Exception { try (ServerSocket s = new ServerSocket(0)) { return s.getLocalPort(); } }

    @SuppressWarnings("unchecked")
    @Test void studioChecksInAndOutThroughControlRoom() throws Exception {
        Path data = Files.createTempDirectory("ooa-cr2"), wsA = Files.createTempDirectory("ooa-wsA"), wsB = Files.createTempDirectory("ooa-wsB");
        Db db = Db.embedded(data);
        ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        String pw = cr.bootstrap();
        ControlRoomServer server = new ControlRoomServer(cr, "127.0.0.1", 0);
        server.start();
        String crUrl = "http://127.0.0.1:" + server.port();
        int pa = freePort(), pb = freePort();
        new StudioServer(wsA, pa, Path.of("/nonexistent")).start();
        new StudioServer(wsB, pb, Path.of("/nonexistent")).start();
        String sa = "http://127.0.0.1:" + pa, sb = "http://127.0.0.1:" + pb;
        try {
            String admin = (String) call(crUrl, "POST", "/api/auth/login", Map.of("username", "admin", "password", pw), null).get("token");
            assertEquals("STUDIO.CR_PASSWORD_CHANGE", ((Map<String, Object>) call(sa, "POST", "/api/cr/connect", Map.of("url", crUrl, "username", "admin", "password", pw), null).get("error")).get("code"),
                    "Studio asks for the first-time password change in Control Room");
            call(crUrl, "POST", "/api/auth/password", Map.of("current", pw, "new", "Admin-Passw0rd-2026"), admin);
            for (String u : List.of("alice", "bob")) {
                String tmp = (String) call(crUrl, "POST", "/api/users", Map.of("username", u, "role", "bot_creator"), admin).get("temporary_password");
                String t = (String) call(crUrl, "POST", "/api/auth/login", Map.of("username", u, "password", tmp), null).get("token");
                call(crUrl, "POST", "/api/auth/password", Map.of("current", tmp, "new", u + "-Passw0rd-99"), t);
            }
            assertEquals(true, call(sa, "POST", "/api/cr/connect", Map.of("url", crUrl, "username", "alice", "password", "alice-Passw0rd-99"), null).get("connected"));
            assertEquals(true, call(sb, "POST", "/api/cr/connect", Map.of("url", crUrl, "username", "bob", "password", "bob-Passw0rd-99"), null).get("connected"));

            // Phase 2.8: signed in, the Problems tab's code analysis uses the policy of the folder the agent checks in at (a folder that exists)
            call(crUrl, "POST", "/api/repo/folders", Map.of("path", "Strict"), admin);
            call(crUrl, "POST", "/api/policies", Map.of("name", "Strict bots", "kind", "code", "folders", List.of("Strict"), "rules", Map.of("rules",
                    Map.of("forbidden_actions", Map.of("enabled", true, "severity", "error", "params", Map.of("actions", List.of("core/log")))))), admin);
            Map<String, Object> logFlow = Map.of("kind", "TaskBot", "id", "chk", "name", "Check", "steps", List.of(Map.of("id", "s1", "action", "core/log", "args", Map.of("message", "hi"))));
            Map<String, Object> strict = call(sa, "POST", "/api/cr/analyze", Map.of("flow", logFlow, "path", "Strict/Check.flow.json"), null);
            assertEquals("Strict bots", strict.get("policy"), String.valueOf(strict));
            assertEquals(true, strict.get("signed_in"));
            assertTrue(String.valueOf(strict.get("violations")).contains("forbidden_actions"));
            assertEquals("Default code analysis", call(sa, "POST", "/api/cr/analyze", Map.of("flow", logFlow, "path", "Other/Check.flow.json"), null).get("policy"));

            Files.createDirectories(wsA.resolve("My Bots"));
            String bot = "{\"kind\":\"TaskBot\",\"id\":\"invoice_bot\",\"name\":\"Invoice bot\",\"description\":\"Processes invoices\",\"variables\":[],\"steps\":[{\"id\":\"s1\",\"action\":\"core/log\",\"args\":{\"message\":\"v1\"}}]}";
            Files.writeString(wsA.resolve("My Bots/Invoice bot.flow.json"), bot);
            Map<String, Object> in1 = call(sa, "POST", "/api/cr/checkin", Map.of("local", "My Bots/Invoice bot.flow.json", "comment", "first version"), null);
            assertEquals(1, ((Number) in1.get("version")).intValue(), String.valueOf(in1));
            List<Object> bots = (List<Object>) call(sb, "GET", "/api/cr/repo", null, null).get("bots");
            assertEquals("My Bots/Invoice bot.flow.json", ((Map<String, Object>) bots.get(0)).get("path"));
            // the repository's facts for the list's columns: where it can run, its size, and the code analysis of its latest version
            assertEquals("Any", ((Map<String, Object>) bots.get(0)).get("platform"));
            assertTrue(((Number) ((Map<String, Object>) bots.get(0)).get("size")).intValue() > 0);
            assertEquals("alice", ((Map<String, Object>) bots.get(0)).get("updated_by"));

            Map<String, Object> co = call(sb, "POST", "/api/cr/checkout", Map.of("path", "My Bots/Invoice bot.flow.json"), null);
            assertEquals("My Bots/Invoice bot.flow.json", co.get("local"), "checked out to the same folder path");
            assertTrue(Files.exists(wsB.resolve("My Bots/Invoice bot.flow.json")), "checked-out copy lands in Bob's private workspace");
            Map<String, Object> blocked = call(sa, "POST", "/api/cr/checkout", Map.of("path", "My Bots/Invoice bot.flow.json"), null);
            assertEquals(409, blocked.get("_status"));
            assertTrue(String.valueOf(blocked.get("error")).contains("bob"), "Alice is told who has it");
            assertEquals("CR.NOT_CHECKED_OUT", ((Map<String, Object>) call(sa, "POST", "/api/cr/checkin", Map.of("local", "My Bots/Invoice bot.flow.json", "comment", "x"), null).get("error")).get("code"));

            Path bobCopy = wsB.resolve("My Bots/Invoice bot.flow.json");
            assertEquals("checked_out", stateOf(sb, "My Bots/Invoice bot.flow.json"), "status: checked out to Bob, unchanged");
            Files.writeString(bobCopy, Files.readString(bobCopy).replace("\"v1\"", "\"draft\""));
            assertEquals("checked_out_edited", stateOf(sb, "My Bots/Invoice bot.flow.json"));
            // Revert edits: the copy goes back to the checked-out version
            assertEquals(200, call(sb, "POST", "/api/cr/revert", Map.of("local", "My Bots/Invoice bot.flow.json"), null).get("_status"));
            assertFalse(Files.readString(bobCopy).contains("draft"));
            assertEquals("checked_out", stateOf(sb, "My Bots/Invoice bot.flow.json"));
            Files.writeString(bobCopy, Files.readString(bobCopy).replace("\"v1\"", "\"v2 by bob\""));
            Map<String, Object> in2 = call(sb, "POST", "/api/cr/checkin", Map.of("local", "My Bots/Invoice bot.flow.json", "comment", "bob's change", "production", false), null);
            assertEquals(2, ((Number) in2.get("version")).intValue(), "the private copy goes back to the same repository path");
            assertEquals("My Bots/Invoice bot.flow.json", in2.get("path"));
            assertEquals(Boolean.FALSE, in2.get("production"));
            assertEquals("checked_in", stateOf(sb, "My Bots/Invoice bot.flow.json"), "after check-in the copy is unchanged and no longer checked out");
            Map<String, Object> listed = (Map<String, Object>) ((List<Object>) call(sb, "GET", "/api/cr/repo", null, null).get("bots")).get(0);
            assertEquals(1, ((Number) listed.get("production_version")).intValue(), "checked in without 'live': version 1 stays the live one");
            // a new agent's first version becomes live even without the tick, or nothing could run it
            Files.writeString(wsA.resolve("My Bots/Fresh.flow.json"), bot.replace("invoice_bot", "fresh_bot").replace("Invoice bot", "Fresh"));
            Map<String, Object> first = call(sa, "POST", "/api/cr/checkin", Map.of("local", "My Bots/Fresh.flow.json", "comment", "new", "production", false), null);
            assertEquals(Boolean.TRUE, first.get("production"), String.valueOf(first));

            Map<String, Object> co2 = call(sa, "POST", "/api/cr/checkout", Map.of("path", "My Bots/Invoice bot.flow.json"), null);
            assertEquals(200, co2.get("_status"), "check-in released Bob's lock");
            assertEquals(Boolean.FALSE, co2.get("kept"));
            assertTrue(Files.readString(wsA.resolve("My Bots/Invoice bot.flow.json")).contains("v2 by bob"), "Alice's unchanged copy becomes Bob's latest version");
            assertEquals(200, call(sa, "POST", "/api/cr/undo-checkout", Map.of("path", "My Bots/Invoice bot.flow.json"), null).get("_status"));
            assertEquals(2, ((List<Object>) call(sa, "GET", "/api/cr/versions?path=My%20Bots/Invoice%20bot.flow.json", null, null).get("versions")).size());
            // Phase 2.9: one version's file, read only, to compare versions step by step
            Map<String, Object> one = call(sa, "GET", "/api/cr/version?path=My%20Bots/Invoice%20bot.flow.json&version=1", null, null);
            assertEquals(1, ((Number) one.get("version")).intValue(), String.valueOf(one));
            assertTrue(JsonLite.write(one.get("flow")).contains("\"v1\""), "version 1's own steps");
            assertTrue(JsonLite.write(call(sa, "GET", "/api/cr/version?path=My%20Bots/Invoice%20bot.flow.json", null, null).get("flow")).contains("v2 by bob"), "the latest when no version is given");
            assertEquals("STUDIO.BAD_REQUEST", ((Map<String, Object>) call(sa, "GET", "/api/cr/version?path=My%20Bots/Invoice%20bot.flow.json&version=1%26x", null, null).get("error")).get("code"));
            // Alice changes her copy without checking it in; checking out again keeps her changes instead of overwriting them
            Path aliceCopy = wsA.resolve("My Bots/Invoice bot.flow.json");
            Files.writeString(aliceCopy, Files.readString(aliceCopy).replace("v2 by bob", "alice's draft"));
            Map<String, Object> co3 = call(sa, "POST", "/api/cr/checkout", Map.of("path", "My Bots/Invoice bot.flow.json"), null);
            assertEquals(Boolean.TRUE, co3.get("kept"), String.valueOf(co3));
            assertTrue(Files.readString(aliceCopy).contains("alice's draft"), "a changed private copy is never overwritten");
            assertEquals(200, call(sa, "POST", "/api/cr/undo-checkout", Map.of("path", "My Bots/Invoice bot.flow.json"), null).get("_status"));
            // Bob's own, different item at the same path is never overwritten, and nothing is locked
            Files.writeString(wsB.resolve("My Bots/Fresh.flow.json"), bot.replace("invoice_bot", "bobs_own").replace("Invoice bot", "Bob's own"));
            Map<String, Object> clash = call(sb, "POST", "/api/cr/checkout", Map.of("path", "My Bots/Fresh.flow.json"), null);
            assertEquals("STUDIO.NAME_TAKEN", ((Map<String, Object>) clash.get("error")).get("code"));
            assertTrue(Files.readString(wsB.resolve("My Bots/Fresh.flow.json")).contains("Bob's own"));
            assertEquals(200, call(sa, "POST", "/api/cr/checkout", Map.of("path", "My Bots/Fresh.flow.json"), null).get("_status"), "Bob's refused check-out locked nothing");
            assertEquals(200, call(sa, "POST", "/api/cr/undo-checkout", Map.of("path", "My Bots/Fresh.flow.json"), null).get("_status"));

            // check out a chosen version: Alice's copy becomes version 1 again (to bring it back, she would check it in)
            Map<String, Object> v1 = call(sa, "POST", "/api/cr/checkout", Map.of("path", "My Bots/Invoice bot.flow.json", "version", 1), null);
            assertEquals(1, ((Number) v1.get("version")).intValue(), String.valueOf(v1));
            assertFalse(Files.readString(wsA.resolve("My Bots/Invoice bot.flow.json")).contains("v2 by bob"), "the private copy is version 1");
            assertEquals(200, call(sa, "POST", "/api/cr/undo-checkout", Map.of("path", "My Bots/Invoice bot.flow.json"), null).get("_status"));

            // a check-in into a new folder makes it in the repository, recorded as made by Alice
            Files.createDirectories(wsA.resolve("Shared"));
            Files.writeString(wsA.resolve("Shared/Child.flow.json"), bot.replace("invoice_bot", "child_bot").replace("Invoice bot", "Child"));
            Files.writeString(wsA.resolve("Shared/Main.flow.json"), "{\"kind\":\"TaskBot\",\"id\":\"main_bot\",\"name\":\"Main\",\"variables\":[],"
                    + "\"steps\":[{\"id\":\"s1\",\"action\":\"core/run_bot\",\"args\":{\"automation\":\"child_bot\"}}]}");
            for (String f : List.of("Shared/Child.flow.json", "Shared/Main.flow.json"))
                assertEquals(200, call(sa, "POST", "/api/cr/checkin", Map.of("local", f, "comment", "shared"), null).get("_status"), f);
            String aliceToken = (String) call(crUrl, "POST", "/api/auth/login", Map.of("username", "alice", "password", "alice-Passw0rd-99"), null).get("token");
            Map<String, Object> shared = ((List<Map<String, Object>>) call(crUrl, "GET", "/api/repo/folders", null, aliceToken).get("folders")).stream()
                    .filter(f -> "Shared".equals(f.get("path"))).findFirst().orElseThrow();
            assertEquals("alice", shared.get("created_by"), "the folder made by the check-in is recorded");
            // checking out an agent copies the agents it runs that the workspace does not have yet, without checking them out
            Map<String, Object> main = call(sb, "POST", "/api/cr/checkout", Map.of("path", "Shared/Main.flow.json"), null);
            assertEquals(List.of("Shared/Child.flow.json"), main.get("cloned"), String.valueOf(main));
            assertTrue(Files.exists(wsB.resolve("Shared/Child.flow.json")));
            assertEquals("checked_out", stateOf(sb, "Shared/Main.flow.json"));
            assertEquals("checked_in", stateOf(sb, "Shared/Child.flow.json"), "the copied agent is not checked out");

            // Clone: a read-only private copy that does not lock the agent and follows the repository
            Files.createDirectories(wsA.resolve("Team"));
            Files.writeString(wsA.resolve("Team/Report.flow.json"), bot.replace("invoice_bot", "report_bot").replace("Invoice bot", "Report"));
            assertEquals(200, call(sa, "POST", "/api/cr/checkin", Map.of("local", "Team/Report.flow.json", "comment", "report"), null).get("_status"));
            Map<String, Object> cl = call(sb, "POST", "/api/cr/clone", Map.of("path", "Team/Report.flow.json"), null);
            assertEquals("Team/Report.flow.json", cl.get("local"), String.valueOf(cl));
            assertEquals("cloned", stateOf(sb, "Team/Report.flow.json"));
            Map<String, Object> ro = call(sb, "PUT", "/api/bot?path=Team/Report.flow.json", JsonLite.parse(Files.readString(wsB.resolve("Team/Report.flow.json"))), null);
            assertEquals("STUDIO.CLONE_READ_ONLY", ((Map<String, Object>) ro.get("error")).get("code"), "a clone cannot be saved");
            assertEquals(200, call(sa, "POST", "/api/cr/checkout", Map.of("path", "Team/Report.flow.json"), null).get("_status"), "a clone locks nothing");
            Path aliceReport = wsA.resolve("Team/Report.flow.json");
            Files.writeString(aliceReport, Files.readString(aliceReport).replace("\"v1\"", "\"report v2\""));
            assertEquals(200, call(sa, "POST", "/api/cr/checkin", Map.of("local", "Team/Report.flow.json", "comment", "v2"), null).get("_status"));
            assertEquals("cloned", stateOf(sb, "Team/Report.flow.json"));
            assertTrue(Files.readString(wsB.resolve("Team/Report.flow.json")).contains("report v2"), "the clone follows the repository's latest version");
            // Copy to Private: a new agent of Bob's own, with its own id; names stay unique across Public and Private
            assertEquals("STUDIO.NAME_TAKEN", ((Map<String, Object>) call(sb, "POST", "/api/cr/copy", Map.of("path", "Team/Report.flow.json", "to", "Team/Report"), null).get("error")).get("code"));
            assertEquals("STUDIO.BAD_NAME", ((Map<String, Object>) call(sb, "POST", "/api/cr/copy", Map.of("path", "Team/Report.flow.json", "to", "Mine/CON"), null).get("error")).get("code"));
            Map<String, Object> cp = call(sb, "POST", "/api/cr/copy", Map.of("path", "Team/Report.flow.json", "to", "Mine/Report copy"), null);
            assertEquals("Mine/Report copy.flow.json", cp.get("local"), String.valueOf(cp));
            Map<String, Object> copied = (Map<String, Object>) JsonLite.parse(Files.readString(wsB.resolve("Mine/Report copy.flow.json")));
            assertEquals("report_bot_copy", copied.get("id"));
            assertEquals("Report copy", copied.get("name"));
            assertEquals("new", stateOf(sb, "Mine/Report copy.flow.json"), "the copy is not linked to the repository");
            // checking the agent out replaces the clone with an editable copy
            assertEquals(200, call(sb, "POST", "/api/cr/checkout", Map.of("path", "Team/Report.flow.json"), null).get("_status"));
            assertEquals("checked_out", stateOf(sb, "Team/Report.flow.json"));

            // F1: the files kept in One CommandCenter, as Studio's file fields list them (Control Room files)
            assertEquals(200, call(crUrl, "PUT", "/api/repo/files?path=Templates/rates.csv", "a,b", aliceToken).get("_status"));
            List<Object> repoFiles = (List<Object>) call(sb, "GET", "/api/cr/files", null, null).get("files");
            assertTrue(repoFiles.stream().anyMatch(f -> "Templates/rates.csv".equals(((Map<String, Object>) f).get("path"))), String.valueOf(repoFiles));

            Files.writeString(wsA.resolve("My Bots/Broken.flow.json"), "{\"kind\":\"TaskBot\",\"id\":\"broken_bot\",\"name\":\"b\",\"variables\":[],\"steps\":[{\"id\":\"s1\",\"action\":\"core/log\",\"args\":{\"message\":\"$nope\"}}]}");
            Map<String, Object> bad = call(sa, "POST", "/api/cr/checkin", Map.of("local", "My Bots/Broken.flow.json"), null);
            assertEquals("CR.INVALID_BOT", ((Map<String, Object>) bad.get("error")).get("code"));
            assertTrue(String.valueOf(bad.get("error")).contains("not declared"), "the problem list explains why");
        } finally { server.stop(); db.close(); }
    }

    /**
     * S2 (20 Nov 2026): while Studio is signed in, Build from a description is answered by One CommandCenter with the
     * Studio assistant's settings (its model connection, not Studio's), recorded in AI governance as the person's call.
     */
    @SuppressWarnings("unchecked")
    @Test void studiosAssistantUsesOneCommandCentersSettingsWhileSignedIn() throws Exception {
        Path data = Files.createTempDirectory("ooa-cr-assist"), ws = Files.createTempDirectory("ooa-ws-assist");
        Db db = Db.embedded(data);
        ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        String pw = cr.bootstrap();
        com.sun.net.httpserver.HttpServer model = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        List<Map<String, Object>> asked = new java.util.concurrent.CopyOnWriteArrayList<>();
        model.createContext("/v1/chat/completions", ex -> {
            asked.add((Map<String, Object>) JsonLite.parse(new String(ex.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)));
            byte[] out = JsonLite.write(Map.of("choices", List.of(Map.of("message", Map.of("role", "assistant", "content",
                    "{\"steps\":[{\"id\":\"a1\",\"action\":\"core/log\",\"args\":{\"message\":\"hello\"}}],\"notes\":\"from the company model\"}"))),
                    "usage", Map.of("prompt_tokens", 10, "completion_tokens", 5))).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        model.start();
        ControlRoomServer server = new ControlRoomServer(cr, "127.0.0.1", 0);
        server.start();
        String crUrl = "http://127.0.0.1:" + server.port();
        int port = freePort();
        new StudioServer(ws, port, Path.of("/nonexistent")).start();
        String studio = "http://127.0.0.1:" + port;
        try {
            String t0 = (String) call(crUrl, "POST", "/api/auth/login", Map.of("username", "admin", "password", pw), null).get("token");
            call(crUrl, "POST", "/api/auth/password", Map.of("current", pw, "new", "Admin-Passw0rd-2026"), t0);
            String admin = (String) call(crUrl, "POST", "/api/auth/login", Map.of("username", "admin", "password", "Admin-Passw0rd-2026"), null).get("token");
            ControlRoom.User adminUser = cr.session(admin);
            cr.platform.saveModelConnection(adminUser, Map.of("name", "company", "provider", "openai_compatible", "model", "company-model",
                    "base_url", "http://127.0.0.1:" + model.getAddress().getPort() + "/v1"), null);
            cr.platform.updateSettings(adminUser, Map.of("studio_connection", "company", "studio_instructions", "Name agents as Verb Noun."), null);
            String tmp = (String) call(crUrl, "POST", "/api/users", Map.of("username", "alice", "role", "bot_creator"), admin).get("temporary_password");
            String t = (String) call(crUrl, "POST", "/api/auth/login", Map.of("username", "alice", "password", tmp), null).get("token");
            call(crUrl, "POST", "/api/auth/password", Map.of("current", tmp, "new", "alice-Passw0rd-99"), t);
            assertEquals(true, call(studio, "POST", "/api/cr/connect", Map.of("url", crUrl, "username", "alice", "password", "alice-Passw0rd-99"), null).get("connected"));

            Map<String, Object> flow = Map.of("kind", "TaskBot", "id", "greet", "name", "Greet", "variables", List.of(), "steps", List.of());
            Map<String, Object> built = call(studio, "POST", "/api/assistant/build", Map.of("prompt", "log hello", "connection", "studio-own", "flow", flow), null);
            assertEquals(200, built.get("_status"), String.valueOf(built));
            assertEquals("from the company model", built.get("notes"));
            assertEquals("core/log", ((Map<String, Object>) ((List<Object>) built.get("steps")).get(0)).get("action"));
            assertEquals("company-model", asked.get(0).get("model"), "the company's connection answered, not Studio's own");
            String system = String.valueOf(((List<Map<String, Object>>) asked.get(0).get("messages")).get(0).get("content"));
            assertTrue(system.contains("Use only actions from this catalog") && system.contains("Name agents as Verb Noun."), "Studio's step format plus the company's instructions");
            assertEquals("Studio assistant", db.one("SELECT bot_path FROM ai_calls WHERE requested_by = ?", "alice").get("bot_path"));
        } finally { server.stop(); model.stop(0); }
    }

    /** The AI agent step's Outside tools picker reads the registry through Studio: names, kinds and folders, no addresses. */
    @SuppressWarnings("unchecked")
    @Test void studioListsTheOutsideToolsThePersonMaySee() throws Exception {
        Path data = Files.createTempDirectory("ooa-cr-outside"), ws = Files.createTempDirectory("ooa-ws-outside");
        ControlRoom cr = new ControlRoom(Db.embedded(data), data, FirstPartyPackages.registry(), null);
        String pw = cr.bootstrap();
        ControlRoomServer server = new ControlRoomServer(cr, "127.0.0.1", 0);
        server.start();
        String crUrl = "http://127.0.0.1:" + server.port();
        int port = freePort();
        new StudioServer(ws, port, Path.of("/nonexistent")).start();
        String studio = "http://127.0.0.1:" + port;
        try {
            String t0 = (String) call(crUrl, "POST", "/api/auth/login", Map.of("username", "admin", "password", pw), null).get("token");
            call(crUrl, "POST", "/api/auth/password", Map.of("current", pw, "new", "Admin-Passw0rd-2026"), t0);
            String admin = (String) call(crUrl, "POST", "/api/auth/login", Map.of("username", "admin", "password", "Admin-Passw0rd-2026"), null).get("token");
            assertEquals(200, call(crUrl, "POST", "/api/repo/folders", Map.of("path", "Service"), admin).get("_status"));
            Map<String, Object> saved = call(crUrl, "POST", "/api/outside-tools", Map.of("name", "tickets", "kind", "mcp", "url", "https://tickets.example.com/mcp",
                    "folder", "Service", "tools", List.of("find_ticket"), "description", "The service desk"), admin);
            assertEquals(200, saved.get("_status"), String.valueOf(saved));
            assertEquals(true, call(studio, "POST", "/api/cr/connect", Map.of("url", crUrl, "username", "admin", "password", "Admin-Passw0rd-2026"), null).get("connected"));
            List<Map<String, Object>> tools = (List<Map<String, Object>>) call(studio, "GET", "/api/cr/outside-tools", null, null).get("tools");
            assertEquals(1, tools.size(), String.valueOf(tools));
            assertEquals("tickets", tools.get(0).get("name"));
            assertEquals("mcp", tools.get(0).get("kind"));
            assertEquals("Service", tools.get(0).get("folder"));
            assertFalse(tools.get(0).containsKey("url"), "the picker gets no address");
        } finally { server.stop(); }
    }

    /**
     * RU-061: an edited copy of an agent checked out by nobody checks in without a manual check-out, while the copy is
     * based on the latest version; a newer version from someone else is never overwritten, and a refused check-in
     * leaves the agent unlocked.
     */
    @SuppressWarnings("unchecked")
    @Test void editedCopyChecksInWithoutAManualCheckOut() throws Exception {
        Path data = Files.createTempDirectory("ooa-cr-ru061"), wsA = Files.createTempDirectory("ooa-ru061A"), wsB = Files.createTempDirectory("ooa-ru061B");
        Db db = Db.embedded(data);
        ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        String pw = cr.bootstrap();
        ControlRoomServer server = new ControlRoomServer(cr, "127.0.0.1", 0);
        server.start();
        String crUrl = "http://127.0.0.1:" + server.port();
        int pa = freePort(), pb = freePort();
        new StudioServer(wsA, pa, Path.of("/nonexistent")).start();
        new StudioServer(wsB, pb, Path.of("/nonexistent")).start();
        String sa = "http://127.0.0.1:" + pa, sb = "http://127.0.0.1:" + pb;
        try {
            String t0 = (String) call(crUrl, "POST", "/api/auth/login", Map.of("username", "admin", "password", pw), null).get("token");
            call(crUrl, "POST", "/api/auth/password", Map.of("current", pw, "new", "Admin-Passw0rd-2026"), t0);
            String admin = (String) call(crUrl, "POST", "/api/auth/login", Map.of("username", "admin", "password", "Admin-Passw0rd-2026"), null).get("token");
            String tmp = (String) call(crUrl, "POST", "/api/users", Map.of("username", "bob", "role", "bot_creator"), admin).get("temporary_password");
            String tb = (String) call(crUrl, "POST", "/api/auth/login", Map.of("username", "bob", "password", tmp), null).get("token");
            call(crUrl, "POST", "/api/auth/password", Map.of("current", tmp, "new", "bob-Passw0rd-99"), tb);
            assertEquals(true, call(sa, "POST", "/api/cr/connect", Map.of("url", crUrl, "username", "admin", "password", "Admin-Passw0rd-2026"), null).get("connected"));
            assertEquals(true, call(sb, "POST", "/api/cr/connect", Map.of("url", crUrl, "username", "bob", "password", "bob-Passw0rd-99"), null).get("connected"));
            Files.createDirectories(wsA.resolve("Desk"));
            Path copy = wsA.resolve("Desk/Order.flow.json");
            Files.writeString(copy, "{\"kind\":\"TaskBot\",\"id\":\"order_bot\",\"name\":\"Order\",\"variables\":[],\"steps\":[{\"id\":\"s1\",\"action\":\"core/log\",\"args\":{\"message\":\"v1\"}}]}");
            assertEquals(200, call(sa, "POST", "/api/cr/checkin", Map.of("local", "Desk/Order.flow.json", "comment", "first"), null).get("_status"));
            // changed afterwards, never checked out: before RU-061 this was CR.NOT_CHECKED_OUT
            Files.writeString(copy, Files.readString(copy).replace("\"v1\"", "\"v2\""));
            assertEquals("edited", stateOf(sa, "Desk/Order.flow.json"));
            Map<String, Object> in2 = call(sa, "POST", "/api/cr/checkin", Map.of("local", "Desk/Order.flow.json", "comment", "second"), null);
            assertEquals(2, ((Number) in2.get("version")).intValue(), String.valueOf(in2));
            assertEquals("checked_in", stateOf(sa, "Desk/Order.flow.json"), "checked in and not left checked out");
            // a refused check-in gives the check-out made on the way back
            Files.writeString(copy, Files.readString(copy).replace("\"v2\"", "\"$nope\""));
            assertEquals("CR.INVALID_BOT", ((Map<String, Object>) call(sa, "POST", "/api/cr/checkin", Map.of("local", "Desk/Order.flow.json"), null).get("error")).get("code"));
            assertNull(((Map<String, Object>) ((List<Object>) call(sa, "GET", "/api/cr/repo", null, null).get("bots")).get(0)).get("locked_by"));
            // Bob checks in v3; the admin's copy is still based on v2, so it is not checked in over Bob's version
            assertEquals(200, call(sb, "POST", "/api/cr/checkout", Map.of("path", "Desk/Order.flow.json"), null).get("_status"));
            Path bobs = wsB.resolve("Desk/Order.flow.json");
            Files.writeString(bobs, Files.readString(bobs).replace("\"v2\"", "\"v3 by bob\""));
            assertEquals(200, call(sb, "POST", "/api/cr/checkin", Map.of("local", "Desk/Order.flow.json", "comment", "bob"), null).get("_status"));
            Files.writeString(copy, Files.readString(copy).replace("\"$nope\"", "\"mine\""));
            Map<String, Object> stale = call(sa, "POST", "/api/cr/checkin", Map.of("local", "Desk/Order.flow.json"), null);
            assertEquals("STUDIO.CR_NEWER_VERSION", ((Map<String, Object>) stale.get("error")).get("code"), String.valueOf(stale));
            assertEquals(3, ((List<Object>) call(sa, "GET", "/api/cr/versions?path=Desk/Order.flow.json", null, null).get("versions")).size());
            assertNull(((Map<String, Object>) ((List<Object>) call(sa, "GET", "/api/cr/repo", null, null).get("bots")).get(0)).get("locked_by"));

            // the race: Bob checks in a newer version between Studio reading the latest one and checking it out for the
            // admin; the check-in carries the version the copy was made from, so Bob's version is refused, not overwritten
            Path race = wsA.resolve("Desk/Race.flow.json");
            Files.writeString(race, "{\"kind\":\"TaskBot\",\"id\":\"race_bot\",\"name\":\"Race\",\"variables\":[],\"steps\":[{\"id\":\"s1\",\"action\":\"core/log\",\"args\":{\"message\":\"v1\"}}]}");
            assertEquals(200, call(sa, "POST", "/api/cr/checkin", Map.of("local", "Desk/Race.flow.json", "comment", "first"), null).get("_status"));
            Files.writeString(race, Files.readString(race).replace("\"v1\"", "\"admin's v2\""));
            ControlRoomLink.beforeCheckOut = () -> {
                try {
                    assertEquals(200, call(sb, "POST", "/api/cr/checkout", Map.of("path", "Desk/Race.flow.json"), null).get("_status"));
                    Path theirs = wsB.resolve("Desk/Race.flow.json");
                    Files.writeString(theirs, Files.readString(theirs).replace("\"v1\"", "\"bob's v2\""));
                    assertEquals(200, call(sb, "POST", "/api/cr/checkin", Map.of("local", "Desk/Race.flow.json", "comment", "bob"), null).get("_status"));
                } catch (Exception e) { throw new IllegalStateException(e); }
            };
            try {
                Map<String, Object> raced = call(sa, "POST", "/api/cr/checkin", Map.of("local", "Desk/Race.flow.json", "comment", "admin"), null);
                assertEquals("CR.CONFLICT", ((Map<String, Object>) raced.get("error")).get("code"), String.valueOf(raced));
            } finally { ControlRoomLink.beforeCheckOut = () -> { }; }
            assertEquals(2, ((List<Object>) call(sa, "GET", "/api/cr/versions?path=Desk/Race.flow.json", null, null).get("versions")).size());
            assertTrue(JsonLite.write(call(sa, "GET", "/api/cr/version?path=Desk/Race.flow.json", null, null).get("flow")).contains("bob's v2"), "Bob's version stays the latest");
            Map<String, Object> raceRow = ((List<Map<String, Object>>) call(sa, "GET", "/api/cr/repo", null, null).get("bots")).stream()
                    .filter(x -> "Desk/Race.flow.json".equals(x.get("path"))).findFirst().orElseThrow();
            assertNull(raceRow.get("locked_by"), "the check-out made on the way is given back");
        } finally { server.stop(); db.close(); }
    }

    @SuppressWarnings("unchecked")
    static String stateOf(String studio, String local) throws Exception {
        Map<String, Object> st = (Map<String, Object>) ((Map<String, Object>) call(studio, "GET", "/api/cr/states", null, null).get("states")).get(local);
        return st == null ? "new" : String.valueOf(st.get("status"));
    }
}
