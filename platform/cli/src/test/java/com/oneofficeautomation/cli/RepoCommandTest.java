package com.oneofficeautomation.cli;

import com.oneofficeautomation.controlroom.*;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 4.1: {@code ooa repo} against a real One CommandCenter (H2, HTTP), with a Repository-only API key from the
 * environment: list, versions, get, checkout, checkin (checked out and in again in one go, Q2; refused when someone
 * else has it), undo-checkout, analyze (exit 1 on errors) and promote (Q3); --json on each; the key refused outside the
 * repository; no key, exit 1.
 */
class RepoCommandTest {
    static final HttpClient HTTP = HttpClient.newHttpClient();
    final OoaCli cli = OoaCli.full();
    final UnaryOperator<String> realEnv = RepoCommand.env;

    @AfterEach void restoreEnv() { RepoCommand.env = realEnv; }

    /** Runs ooa with the output captured; returns {exit code, text}. */
    Object[] ooa(String... args) {
        String[] out = new String[1];
        int code = OoaCliTest.capture(() -> cli.execute(args), out);
        return new Object[] { code, out[0] };
    }

    /** The JSON line a --json command printed (a runner another test left running may log into the same console). */
    @SuppressWarnings("unchecked")
    static Map<String, Object> json(Object[] r) {
        String line = String.valueOf(r[1]).lines().filter(l -> l.startsWith("{")).reduce((a, b) -> b).orElseThrow(() -> new AssertionError("no JSON in: " + r[1]));
        return (Map<String, Object>) JsonLite.parse(line);
    }

    static String flowText(String id, String message) {
        return "{\"kind\":\"TaskBot\",\"id\":\"" + id + "\",\"name\":\"Invoice intake\",\"description\":\"Reads invoices\",\"variables\":[],"
            + "\"steps\":[{\"id\":\"s1\",\"action\":\"core/log\",\"args\":{\"message\":\"" + message + "\"}}]}";
    }

    @SuppressWarnings("unchecked")
    @Test void aPipelineChecksInAnalysesAndPromotesWithARepositoryOnlyKey() throws Exception {
        Path data = Files.createTempDirectory("ooa-repo-cli"), work = Files.createTempDirectory("ooa-repo-work");
        Db db = Db.embedded(data);
        ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        String pw = cr.bootstrap();
        String t0 = (String) cr.login("admin", pw, null).get("token");
        cr.changePassword(cr.session(t0), pw, "Admin-Passw0rd-2026", t0, null);
        ControlRoom.User admin = cr.session((String) cr.login("admin", "Admin-Passw0rd-2026", null).get("token"));
        String bobTemp = (String) cr.createUser(admin, "bob", "Bob", "bot_creator", null).get("temporary_password");
        String bobToken = (String) cr.login("bob", bobTemp, null).get("token");
        cr.changePassword(cr.session(bobToken), bobTemp, "Bob-Passw0rd-2026", bobToken, null);
        ControlRoom.User bob = cr.session((String) cr.login("bob", "Bob-Passw0rd-2026", null).get("token"));
        ControlRoomServer server = new ControlRoomServer(cr, "127.0.0.1", 0);
        server.start();
        String base = "http://127.0.0.1:" + server.port();
        try {
            String repoKey = (String) cr.platform.createApiKey(admin, "pipeline", 30, "repo", null).get("key");
            String allKey = (String) cr.platform.createApiKey(admin, "admin tools", 30, null).get("key");
            Map<String, String> vars = new HashMap<>(Map.of("OOA_URL", base, "PIPELINE_KEY", repoKey));
            RepoCommand.env = vars::get;

            // no key in the environment: wrong use, exit 1, said plainly
            Object[] none = ooa("repo", "list", "--json");
            assertEquals(1, none[0], String.valueOf(none[1]));
            assertEquals("CLI.NO_KEY", ((Map<String, Object>) json(none).get("error")).get("code"));
            vars.put("OOA_API_KEY", repoKey);

            // a new agent: checked in, and its first version is live (as in Studio)
            Path file = work.resolve("Invoice intake.flow.json");
            Files.writeString(file, flowText("invoice_intake", "v1"));
            Object[] in1 = ooa("repo", "checkin", file.toString(), "--path", "Finance/Invoice intake.flow.json", "--comment", "First version", "--json");
            assertEquals(0, in1[0], String.valueOf(in1[1]));
            Map<String, Object> j1 = json(in1);
            assertEquals(1, ((Number) j1.get("version")).intValue());
            assertEquals(true, j1.get("live"));
            assertEquals(true, j1.get("created"));

            // list, as JSON and as text; --key-env names another variable
            Object[] list = ooa("repo", "list", "--folder", "Finance", "--json", "--key-env", "PIPELINE_KEY");
            assertEquals(0, list[0], String.valueOf(list[1]));
            assertEquals("Finance/Invoice intake.flow.json", ((Map<String, Object>) ((List<Object>) json(list).get("agents")).get(0)).get("path"));
            Object[] text = ooa("repo", "list");
            assertTrue(String.valueOf(text[1]).contains("Finance/Invoice intake.flow.json") && String.valueOf(text[1]).contains("1 agent(s)"), String.valueOf(text[1]));

            // check out (locked, file written), change it, check in: a new version, the live one unchanged
            Path copy = work.resolve("copy.flow.json");
            Object[] out = ooa("repo", "checkout", "Finance/Invoice intake.flow.json", "--out", copy.toString(), "--json");
            assertEquals(0, out[0], String.valueOf(out[1]));
            assertEquals("admin", db.one("SELECT locked_by FROM bots WHERE path = ?", "Finance/Invoice intake.flow.json").get("locked_by"));
            assertTrue(Files.readString(copy).contains("\"v1\""));
            Files.writeString(copy, Files.readString(copy).replace("\"v1\"", "\"v2\""));
            Map<String, Object> j2 = json(ooa("repo", "checkin", copy.toString(), "--path", "Finance/Invoice intake.flow.json", "--comment", "Logs v2", "--json"));
            assertEquals(2, ((Number) j2.get("version")).intValue());
            assertEquals(false, j2.get("live"), "the live version stays v1 without --live");
            assertNull(db.one("SELECT locked_by FROM bots WHERE path = ?", "Finance/Invoice intake.flow.json").get("locked_by"));

            // Q2: not checked out by anyone: checked out and in again in one go
            Files.writeString(file, flowText("invoice_intake", "v3"));
            Object[] in3 = ooa("repo", "checkin", file.toString(), "--path", "Finance/Invoice intake.flow.json", "--comment", "Logs v3");
            assertEquals(0, in3[0], String.valueOf(in3[1]));
            assertTrue(String.valueOf(in3[1]).contains("as version 3; the live version is unchanged."), String.valueOf(in3[1]));

            // someone else has it checked out: refused (exit 2), and their lock stays
            cr.checkout(bob, "Finance/Invoice intake.flow.json", null);
            Object[] locked = ooa("repo", "checkin", file.toString(), "--path", "Finance/Invoice intake.flow.json", "--comment", "Again", "--json");
            assertEquals(2, locked[0], String.valueOf(locked[1]));
            assertEquals("CR.LOCKED", ((Map<String, Object>) json(locked).get("error")).get("code"));
            assertEquals("bob", db.one("SELECT locked_by FROM bots WHERE path = ?", "Finance/Invoice intake.flow.json").get("locked_by"));
            cr.undoCheckout(bob, "Finance/Invoice intake.flow.json", null);

            // a file that does not validate: problems found, exit 1, and no lock is left behind
            Path bad = work.resolve("bad.flow.json");
            Files.writeString(bad, "{\"kind\":\"TaskBot\",\"id\":\"invoice_intake\",\"name\":\"Invoice intake\",\"steps\":[{\"id\":\"s1\",\"action\":\"core/no_such_command\"}]}");
            Object[] invalid = ooa("repo", "checkin", bad.toString(), "--path", "Finance/Invoice intake.flow.json", "--comment", "Broken");
            assertEquals(1, invalid[0], String.valueOf(invalid[1]));
            assertTrue(String.valueOf(invalid[1]).contains("CR.INVALID_BOT"), String.valueOf(invalid[1]));
            assertNull(db.one("SELECT locked_by FROM bots WHERE path = ?", "Finance/Invoice intake.flow.json").get("locked_by"), "the check-out it made is given back");

            // undo a check-out
            assertEquals(0, ooa("repo", "checkout", "Finance/Invoice intake.flow.json", "--out", copy.toString())[0]);
            Object[] undo = ooa("repo", "undo-checkout", "Finance/Invoice intake.flow.json", "--json");
            assertEquals(0, undo[0], String.valueOf(undo[1]));
            assertNull(db.one("SELECT locked_by FROM bots WHERE path = ?", "Finance/Invoice intake.flow.json").get("locked_by"));

            // versions and get (read only)
            List<Object> versions = (List<Object>) json(ooa("repo", "versions", "Finance/Invoice intake.flow.json", "--json")).get("versions");
            assertEquals(3, versions.size());
            assertEquals("Logs v3", ((Map<String, Object>) versions.get(0)).get("comment"));
            Map<String, Object> got = json(ooa("repo", "get", "Finance/Invoice intake.flow.json", "--version", "2", "--json"));
            assertTrue(JsonLite.write(got.get("flow")).contains("v2"));

            // analyze: a folder's rules that forbid core/log as an error give exit 1; the default rules pass (a policy names folders that exist)
            HTTP.send(HttpRequest.newBuilder(URI.create(base + "/api/repo/folders")).header("Authorization", "Bearer " + allKey).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JsonLite.write(Map.of("path", "Strict")))).build(), HttpResponse.BodyHandlers.ofString());
            HttpResponse<String> policy = HTTP.send(HttpRequest.newBuilder(URI.create(base + "/api/policies")).header("Authorization", "Bearer " + allKey).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JsonLite.write(Map.of("name", "No logging", "kind", "code", "folders", List.of("Strict"), "rules", Map.of("rules",
                    Map.of("forbidden_actions", Map.of("enabled", true, "severity", "error", "params", Map.of("actions", List.of("core/log"))))))))).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, policy.statusCode(), policy.body());
            Object[] strict = ooa("repo", "analyze", file.toString(), "--path", "Strict/Invoice intake.flow.json", "--json");
            assertEquals(1, strict[0], String.valueOf(strict[1]));
            Map<String, Object> rep = json(strict);
            assertTrue(((Number) rep.get("errors")).intValue() >= 1 && rep.get("ok").equals(false), String.valueOf(rep));
            assertTrue(JsonLite.write(rep.get("violations")).contains("forbidden_actions"));
            Object[] stored = ooa("repo", "analyze", "Finance/Invoice intake.flow.json", "--version", "3", "--json");
            assertEquals(0, stored[0], String.valueOf(stored[1]));
            assertEquals(3, ((Number) json(stored).get("version")).intValue());

            // promote (Q3): version 3 becomes the live one
            Object[] live = ooa("repo", "promote", "Finance/Invoice intake.flow.json", "--version", "3", "--comment", "Release 3", "--json");
            assertEquals(0, live[0], String.valueOf(live[1]));
            assertEquals(true, json(live).get("live"));
            assertEquals(3, ((Number) db.one("SELECT production_version FROM bots WHERE path = ?", "Finance/Invoice intake.flow.json").get("production_version")).intValue());

            // the Repository-only key is refused outside the repository
            HttpResponse<String> runs = HTTP.send(HttpRequest.newBuilder(URI.create(base + "/api/runs")).header("Authorization", "Bearer " + repoKey).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(403, runs.statusCode());
            assertTrue(runs.body().contains("CR.FORBIDDEN") && runs.body().contains("This API key may only use the repository"), runs.body());

            // wrong use: a missing --comment is refused before anything runs
            assertEquals(1, ooa("repo", "checkin", file.toString(), "--path", "Finance/Invoice intake.flow.json")[0]);
            // a server that is not there: failed, exit 2
            vars.put("OOA_URL", "http://127.0.0.1:1");
            Object[] gone = ooa("repo", "list", "--json");
            assertEquals(2, gone[0], String.valueOf(gone[1]));
            assertEquals("CLI.UNREACHABLE", ((Map<String, Object>) json(gone).get("error")).get("code"));
        } finally { server.stop(); db.close(); }
    }
}
