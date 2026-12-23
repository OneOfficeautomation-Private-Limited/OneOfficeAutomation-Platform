package com.oneofficeautomation.cli;

import com.oneofficeautomation.agent.Agent;
import com.oneofficeautomation.controlroom.*;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Control Room + Bot Agent end to end: real HTTP server, real database (H2), real agent with worker processes.
 * Covers accounts and roles, repository check-in/check-out/versions, devices, runs with vault credentials, stop,
 * schedules, webhook and file triggers, and the tamper-evident audit log.
 */
class ControlRoomE2ETest {
    static final HttpClient HTTP = HttpClient.newHttpClient();
    String base;

    record R(int status, Map<String, Object> body) {
        @SuppressWarnings("unchecked") Map<String, Object> err() { return (Map<String, Object>) body.getOrDefault("error", Map.of()); }
    }

    @SuppressWarnings("unchecked")
    R call(String method, String path, String token, Object body, Map<String, String> headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(JsonLite.write(body)))
                .header("Content-Type", "application/json");
        if (token != null) b.header("Authorization", "Bearer " + token);
        if (headers != null) headers.forEach(b::header);
        HttpResponse<String> r = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
        Object parsed = r.body().isBlank() ? Map.of() : JsonLite.parse(r.body());
        return new R(r.statusCode(), parsed instanceof Map ? (Map<String, Object>) parsed : Map.of("list", parsed));
    }
    R call(String m, String p, String t, Object b) throws Exception { return call(m, p, t, b, null); }

    String login(String user, String pw) throws Exception {
        R r = call("POST", "/api/auth/login", null, Map.of("username", user, "password", pw));
        assertEquals(200, r.status(), String.valueOf(r.body()));
        return (String) r.body().get("token");
    }

    static Map<String, Object> bot(String id, String extraSteps, String extraVars) {
        @SuppressWarnings("unchecked") Map<String, Object> f = (Map<String, Object>) JsonLite.parse("{\"kind\":\"TaskBot\",\"id\":\"" + id + "\",\"name\":\"" + id + "\",\"description\":\"Test bot " + id + "\","
                + "\"variables\":[{\"name\":\"note\",\"type\":\"String\",\"direction\":\"output\"}" + extraVars + "],\"steps\":[" + extraSteps + "]}");
        return f;
    }

    static boolean until(java.util.concurrent.Callable<Boolean> c, long ms) throws Exception {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) { if (Boolean.TRUE.equals(c.call())) return true; Thread.sleep(200); }
        return false;
    }

    @SuppressWarnings("unchecked")
    @Test void controlRoomAndAgentEndToEnd() throws Exception {
        Path data = Files.createTempDirectory("ooa-cr"), agentHome = Files.createTempDirectory("ooa-agent");
        Db db = Db.embedded(data);
        ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        String adminPw = cr.bootstrap();
        assertNotNull(adminPw);
        assertNull(cr.bootstrap(), "bootstrap runs only on an empty database");
        ControlRoomServer server = new ControlRoomServer(cr, "127.0.0.1", 0);
        server.start();
        base = "http://127.0.0.1:" + server.port();
        Thread agentThread = null;
        try {
            // ---------- accounts, password policy, must-change, CSRF, lockout ----------
            String admin = login("admin", adminPw);
            assertEquals("CR.PASSWORD_CHANGE_REQUIRED", call("GET", "/api/dashboard", admin, null).err().get("code"));
            assertEquals("CR.WEAK_PASSWORD", call("POST", "/api/auth/password", admin, Map.of("current", adminPw, "new", "short")).err().get("code"));
            assertEquals(200, call("POST", "/api/auth/password", admin, Map.of("current", adminPw, "new", "Admin-Passw0rd-2026")).status());
            assertEquals(200, call("GET", "/api/dashboard", admin, null).status());
            R cookie = call("POST", "/api/users", null, Map.of("username", "x", "role", "viewer"), Map.of("Cookie", "ooa_cr=" + admin));
            assertEquals("CR.CSRF", cookie.err().get("code"), "cookie sessions must send X-OOA-Request on changes");
            Map<String, Object> dev1 = call("POST", "/api/users", admin, Map.of("username", "dev.one", "display_name", "Dev One", "role", "bot_creator")).body();
            Map<String, Object> dev2 = call("POST", "/api/users", admin, Map.of("username", "dev.two", "role", "bot_creator")).body();
            Map<String, Object> view = call("POST", "/api/users", admin, Map.of("username", "viewer.one", "role", "viewer")).body();
            String d1 = login("dev.one", (String) dev1.get("temporary_password"));
            call("POST", "/api/auth/password", d1, Map.of("current", dev1.get("temporary_password"), "new", "DevOne-Passw0rd-1"));
            String d2 = login("dev.two", (String) dev2.get("temporary_password"));
            call("POST", "/api/auth/password", d2, Map.of("current", dev2.get("temporary_password"), "new", "DevTwo-Passw0rd-2"));
            String v1 = login("viewer.one", (String) view.get("temporary_password"));
            call("POST", "/api/auth/password", v1, Map.of("current", view.get("temporary_password"), "new", "Viewer-Passw0rd-3"));
            for (int i = 0; i < 5; i++) call("POST", "/api/auth/login", null, Map.of("username", "viewer.one", "password", "wrong"));
            assertEquals("CR.LOCKED_OUT", call("POST", "/api/auth/login", null, Map.of("username", "viewer.one", "password", "Viewer-Passw0rd-3")).err().get("code"));

            // ---------- repository ----------
            Map<String, Object> invalid = bot("broken", "{\"id\":\"1\",\"action\":\"core/log\",\"args\":{\"message\":\"$undeclared\"}}", "");
            R bad = call("POST", "/api/repo/checkin", d1, Map.of("path", "Finance/Broken.flow.json", "flow", invalid, "comment", "x"));
            assertEquals("CR.INVALID_BOT", bad.err().get("code"), "invalid bots never reach the repository");
            assertEquals("CR.FORBIDDEN", call("POST", "/api/repo/checkin", v1, Map.of("path", "A.flow.json", "flow", bot("a", "", ""))).err().get("code"));
            Map<String, Object> pay = bot("pay_vendor", "{\"id\":\"1\",\"action\":\"ooa.crypto/encrypt_text\",\"args\":{\"text\":\"invoice\",\"passphrase\":\"$api_key\"},\"out\":{\"result\":\"enc\"}},"
                    + "{\"id\":\"2\",\"action\":\"core/set\",\"args\":{\"variable\":\"note\",\"value\":\"paid ${vendor} signed ${len($enc) > 20} on ${sys.machine} limit ${global.limit}\"}}",
                    ",{\"name\":\"vendor\",\"type\":\"String\",\"direction\":\"input\",\"required\":true},{\"name\":\"api_key\",\"type\":\"Credential\",\"direction\":\"input\",\"required\":true},{\"name\":\"enc\",\"type\":\"String\"}");
            assertEquals(200, call("POST", "/api/repo/checkin", d1, Map.of("production", true, "path", "Finance/Pay vendor.flow.json", "flow", pay, "comment", "first")).status());
            assertEquals("CR.NOT_CHECKED_OUT", call("POST", "/api/repo/checkin", d1, Map.of("path", "Finance/Pay vendor.flow.json", "flow", pay)).err().get("code"));
            assertEquals(200, call("POST", "/api/repo/checkout", d1, Map.of("path", "Finance/Pay vendor.flow.json")).status());
            R locked = call("POST", "/api/repo/checkout", d2, Map.of("path", "Finance/Pay vendor.flow.json"));
            assertEquals(409, locked.status());
            assertTrue(String.valueOf(locked.err().get("message")).contains("dev.one"), "the lock names who has the bot");
            assertEquals("CR.DUPLICATE_ID", call("POST", "/api/repo/checkin", d2, Map.of("path", "Other/Pay.flow.json", "flow", pay)).err().get("code"));
            pay.put("description", "Pays a vendor (v2)");
            assertEquals(2, ((Number) call("POST", "/api/repo/checkin", d1, Map.of("path", "Finance/Pay vendor.flow.json", "flow", pay, "comment", "second")).body().get("version")).intValue());
            List<Object> versions = (List<Object>) call("GET", "/api/repo/versions?path=Finance/Pay%20vendor.flow.json", d2, null).body().get("versions");
            assertEquals(2, versions.size());
            assertEquals("CR.FORBIDDEN", call("POST", "/api/repo/production", d1, Map.of("path", "Finance/Pay vendor.flow.json", "version", 1)).err().get("code"), "only admins pick production versions");
            assertEquals(200, call("POST", "/api/repo/production", admin, Map.of("path", "Finance/Pay vendor.flow.json", "version", 2)).status());

            // ---------- vault and global values ----------
            assertEquals(200, call("POST", "/api/lockers", d1, Map.of("name", "finance", "description", "Finance APIs", "consumers", "user:dev.one")).status());
            assertEquals(200, call("PUT", "/api/lockers/finance/vendor_api/key", d1, Map.of("value", "sk-12345")).status());
            assertEquals("CR.FORBIDDEN", call("PUT", "/api/lockers/finance/vendor_api/key", d2, Map.of("value", "stolen")).err().get("code"), "only owners change credentials");
            assertFalse(JsonLite.write(call("GET", "/api/lockers", d1, null).body()).contains("sk-12345"), "values are never shown back");
            assertEquals(200, call("PUT", "/api/globals/limit", admin, Map.of("value", 5000)).status());

            // ---------- device registration and agent ----------
            assertEquals("CR.FORBIDDEN", call("POST", "/api/devices/registration-key", d1, Map.of("hours", 1)).err().get("code"));
            String key = (String) call("POST", "/api/devices/registration-key", admin, Map.of("hours", 1)).body().get("key");
            Path cfg = agentHome.resolve("agent.json");
            Map<String, Object> reg = Agent.register(base, key, "TEST-PC", cfg);
            String deviceId = (String) reg.get("device_id");
            assertThrows(com.oneofficeautomation.sdk.OoaException.class, () -> Agent.register(base, key, "AGAIN", agentHome.resolve("other.json")), "registration keys work once");
            Agent agent = new Agent(cfg, agentHome.resolve("work")).intervals(500, 300);
            agentThread = new Thread(agent::run, "test-agent");
            agentThread.setDaemon(true);
            agentThread.start();
            assertTrue(until(() -> JsonLite.write(call("GET", "/api/devices", admin, null).body()).contains("\"status\":\"online\""), 10000), "device comes online");

            // ---------- run with a vault credential ----------
            R raw = call("POST", "/api/runs", d1, Map.of("bot_path", "Finance/Pay vendor.flow.json", "device_id", deviceId, "inputs", Map.of("vendor", "Acme", "api_key", "sk-plain")));
            assertEquals("CR.BAD_INPUT", raw.err().get("code"), "plain secrets are refused as run inputs");
            String runId = (String) call("POST", "/api/runs", d1, Map.of("bot_path", "Finance/Pay vendor.flow.json", "device_id", deviceId,
                    "inputs", Map.of("vendor", "Acme", "api_key", Map.of("$credential", "finance/vendor_api/key")))).body().get("run_id");
            // a run starts its own Java process, which takes a while on a busy build machine
            assertTrue(until(() -> "success".equals(call("GET", "/api/runs/" + runId, d1, null).body().get("status")), 60000),
                    "run succeeds: " + call("GET", "/api/runs/" + runId, d1, null).body());
            Map<String, Object> run = call("GET", "/api/runs/" + runId, d1, null).body();
            assertTrue(String.valueOf(run.get("outputs")).contains("paid Acme signed true") && String.valueOf(run.get("outputs")).contains("limit 5000"), String.valueOf(run.get("outputs")));
            assertFalse(JsonLite.write(run).contains("sk-12345"), "the secret never appears in run data");
            assertTrue(((List<Object>) run.get("events")).size() >= 3, "live events were stored");

            // a requester who is not a consumer of the locker is refused at run time
            String deniedRun = (String) call("POST", "/api/runs", d2, Map.of("bot_path", "Finance/Pay vendor.flow.json", "device_id", deviceId,
                    "inputs", Map.of("vendor", "Acme", "api_key", Map.of("$credential", "finance/vendor_api/key")))).body().get("run_id");
            assertTrue(until(() -> "failed".equals(call("GET", "/api/runs/" + deniedRun, d2, null).body().get("status")), 30000));
            assertTrue(String.valueOf(call("GET", "/api/runs/" + deniedRun, d2, null).body().get("error")).contains("VAULT.DENIED"));

            // ---------- stop a long run ----------
            Map<String, Object> slow = bot("slow_bot", "{\"id\":\"1\",\"action\":\"core/delay\",\"args\":{\"seconds\":30}}", "");
            call("POST", "/api/repo/checkin", d1, Map.of("production", true, "path", "Ops/Slow.flow.json", "flow", slow));
            String slowRun = (String) call("POST", "/api/runs", d1, Map.of("bot_path", "Ops/Slow.flow.json", "device_id", deviceId)).body().get("run_id");
            assertTrue(until(() -> "running".equals(call("GET", "/api/runs/" + slowRun, d1, null).body().get("status")), 15000));
            assertEquals(200, call("POST", "/api/runs/" + slowRun + "/stop", d1, null).status());
            assertTrue(until(() -> "stopped".equals(call("GET", "/api/runs/" + slowRun, d1, null).body().get("status")), 20000), "stop reaches the worker");

            // ---------- an agent sees and stops another run and raises an alert (Jobs and alerts, G32), through the runner ----------
            // the runner runs one agent at a time: the watcher goes first and finds the slow run queued behind it
            Map<String, Object> watch = bot("watch_bot",
                    "{\"id\":\"0\",\"action\":\"core/delay\",\"args\":{\"seconds\":2}},"
                    + "{\"id\":\"1\",\"action\":\"ooa.jobs/list_jobs\",\"args\":{\"status\":\"active\",\"agent\":\"Ops/Slow.flow.json\"},\"out\":{\"jobs\":\"jobs\"}},"
                    + "{\"id\":\"2\",\"action\":\"core/set\",\"args\":{\"variable\":\"job\",\"value\":\"$jobs[0].id\"}},"
                    + "{\"id\":\"3\",\"action\":\"ooa.jobs/get_job\",\"args\":{\"job_id\":\"$job\"},\"out\":{\"status\":\"seen\"}},"
                    + "{\"id\":\"4\",\"action\":\"ooa.jobs/raise_alert\",\"args\":{\"message\":\"Slow run ${job} is ${seen}; stopping it\",\"severity\":\"critical\"},\"out\":{\"alerts\":\"raised\"}},"
                    + "{\"id\":\"5\",\"action\":\"ooa.jobs/stop_job\",\"args\":{\"job_id\":\"$job\"},\"out\":{\"stopped\":\"stopped\"}}",
                    ",{\"name\":\"jobs\",\"type\":\"List\"},{\"name\":\"job\",\"type\":\"String\",\"direction\":\"output\"},{\"name\":\"seen\",\"type\":\"String\",\"direction\":\"output\"},"
                    + "{\"name\":\"raised\",\"type\":\"Number\",\"direction\":\"output\"},{\"name\":\"stopped\",\"type\":\"Boolean\",\"direction\":\"output\"}");
            call("POST", "/api/repo/checkin", d1, Map.of("production", true, "path", "Ops/Watch.flow.json", "flow", watch));
            String watchRun = (String) call("POST", "/api/runs", d1, Map.of("bot_path", "Ops/Watch.flow.json", "device_id", deviceId)).body().get("run_id");
            String slow2 = (String) call("POST", "/api/runs", d1, Map.of("bot_path", "Ops/Slow.flow.json", "device_id", deviceId)).body().get("run_id");
            assertTrue(until(() -> Set.of("success", "failed").contains(String.valueOf(call("GET", "/api/runs/" + watchRun, d1, null).body().get("status"))), 90000));
            Map<String, Object> watched = call("GET", "/api/runs/" + watchRun, d1, null).body();
            assertEquals("success", watched.get("status"), String.valueOf(watched.get("error")));
            String outs = watched.get("outputs") instanceof String s ? s : JsonLite.write(watched.get("outputs"));
            assertTrue(outs.contains(slow2) && outs.contains("\"seen\":\"queued\"") && outs.contains("\"stopped\":true"), outs);
            assertTrue(until(() -> "stopped".equals(call("GET", "/api/runs/" + slow2, d1, null).body().get("status")), 30000), "the agent's Stop job stopped the other run");
            assertNotNull(db.one("SELECT id FROM alerts WHERE kind = 'agent_raised' AND bot_path = 'Ops/Watch.flow.json' AND severity = 'critical'"), "the agent's alert is listed");

            // ---------- schedule, webhook and file triggers ----------
            Map<String, Object> echo = bot("echo_bot", "{\"id\":\"1\",\"action\":\"core/set\",\"args\":{\"variable\":\"note\",\"value\":\"got ${trigger_file}${payload}\"}}",
                    ",{\"name\":\"trigger_file\",\"type\":\"String\",\"direction\":\"input\"},{\"name\":\"payload\",\"type\":\"Any\",\"direction\":\"input\"}");
            call("POST", "/api/repo/checkin", d1, Map.of("production", true, "path", "Ops/Echo.flow.json", "flow", echo));
            String sid = (String) call("POST", "/api/schedules", d1, Map.of("name", "Every minute", "bot_path", "Ops/Echo.flow.json", "device_id", deviceId, "kind", "every", "every_minutes", 1)).body().get("id");
            assertEquals("CR.BAD_SCHEDULE", call("POST", "/api/schedules", d1, Map.of("name", "x", "bot_path", "Ops/Echo.flow.json", "device_id", deviceId, "kind", "daily", "at_time", "25:00")).err().get("code"));
            // G35: monthly and cron schedules, and the preview of a draft's next times
            Map<String, Object> preview = call("POST", "/api/schedules/preview", d1, Map.of("kind", "cron", "rule", "0 0 9 ? * MON#1", "time_zone", "Europe/London")).body();
            assertEquals(5, ((List<?>) preview.get("next_runs")).size(), String.valueOf(preview));
            assertEquals("0 0 9 ? * MON#1", preview.get("rule"));
            Map<String, Object> badCron = call("POST", "/api/schedules/preview", d1, Map.of("kind", "cron", "rule", "61 * * * *")).err();
            assertEquals("CR.BAD_SCHEDULE", badCron.get("code"));
            String monthly = (String) call("POST", "/api/schedules", d1, Map.of("name", "Month end", "bot_path", "Ops/Echo.flow.json", "device_id", deviceId, "kind", "monthly",
                    "rule", "days=last", "at_time", "18:00", "time_zone", "UTC")).body().get("id");
            assertEquals("days=last", call("GET", "/api/schedules/" + monthly, d1, null).body().get("rule"));
            call("DELETE", "/api/schedules/" + monthly, d1, null);
            db.update("UPDATE schedules SET next_run = ? WHERE id = ?", java.time.Instant.now().minusSeconds(5), sid);
            assertEquals(1, cr.tickSchedules());
            assertTrue(until(() -> JsonLite.write(call("GET", "/api/runs?filter=history", d1, null).body()).contains("schedule:" + sid), 30000));
            Map<String, Object> hook = call("POST", "/api/triggers", d1, Map.of("name", "Hook", "bot_path", "Ops/Echo.flow.json", "device_id", deviceId, "kind", "webhook")).body();
            assertEquals(403, call("POST", "/api/hooks/" + hook.get("id"), null, Map.of("x", 1), Map.of("X-OOA-Secret", "wrong")).status());
            assertEquals(202, call("POST", "/api/hooks/" + hook.get("id"), null, Map.of("invoice", "INV-9"), Map.of("X-OOA-Secret", (String) hook.get("secret"))).status());
            Path inbox = Files.createDirectories(agentHome.resolve("inbox"));
            call("POST", "/api/triggers", d1, Map.of("name", "Files", "bot_path", "Ops/Echo.flow.json", "device_id", deviceId, "kind", "file", "folder", inbox.toString(), "pattern", "*.csv"));
            Thread.sleep(1500);
            Files.writeString(inbox.resolve("batch-7.csv"), "a,b");
            assertTrue(until(() -> JsonLite.write(call("GET", "/api/runs?filter=history&limit=50", d1, null).body()).contains("file:"), 30000), "file trigger fires on the agent's device");
            assertTrue(until(() -> {
                for (Object o : (List<Object>) call("GET", "/api/runs?filter=history&limit=50", d1, null).body().get("runs")) {
                    Map<String, Object> rr = (Map<String, Object>) o;
                    if (String.valueOf(rr.get("source")).startsWith("file:") && "success".equals(rr.get("status")))
                        return String.valueOf(call("GET", "/api/runs/" + rr.get("id"), d1, null).body().get("outputs")).contains("batch-7.csv");
                }
                return false;
            }, 30000));

            // ---------- audit ----------
            Map<String, Object> verify = call("GET", "/api/audit/verify?full=1", admin, null).body();
            assertEquals(true, verify.get("valid"), String.valueOf(verify));
            assertTrue(((Number) verify.get("records")).intValue() > 30);
            assertTrue(JsonLite.write(call("GET", "/api/audit?q=credential.read", admin, null).body()).contains("credential.read"), "every credential use is audited");
            assertEquals("CR.FORBIDDEN", call("GET", "/api/audit", d1, null).err().get("code"));
            db.update("UPDATE audit SET actor = 'mallory' WHERE seq = 3");
            // the whole history (full=1, manage review AU4): the quick check starts at the last checkpoint
            assertEquals(false, call("GET", "/api/audit/verify?full=1", admin, null).body().get("valid"), "editing history breaks the chain");
            assertEquals("nosniff", HTTP.send(HttpRequest.newBuilder(URI.create(base + "/api/health")).build(), HttpResponse.BodyHandlers.ofString()).headers().firstValue("X-Content-Type-Options").orElse(""));
            agent.stop();
        } finally {
            server.stop();
            db.close();
        }
    }

    /**
     * Phase 3.7 over HTTP: a runner's step.healed events counted once on the run even when a batch is sent again, the
     * Healed filter, and the runner kind (Serverless from the runner's type, otherwise the run's mode) with its filter.
     */
    @SuppressWarnings("unchecked")
    @Test void runsCountHealedStepsOnceAndFilterByRunnerKind() throws Exception {
        Path data = Files.createTempDirectory("ooa-cr-heal");
        Db db = Db.embedded(data);
        ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        String pw = cr.bootstrap();
        ControlRoomServer server = new ControlRoomServer(cr, "127.0.0.1", 0);
        server.start();
        base = "http://127.0.0.1:" + server.port();
        try {
            String admin = login("admin", pw);
            call("POST", "/api/auth/password", admin, Map.of("current", pw, "new", "Admin-Passw0rd-2026"));
            assertEquals(200, call("POST", "/api/repo/checkin", admin, Map.of("production", true, "path", "Ops/Find.flow.json", "flow", bot("find_bot", "{\"id\":\"1\",\"action\":\"core/log\",\"args\":{\"message\":\"x\"}}", ""))).status());
            Map<String, Object> reg = cr.registerDevice((String) call("POST", "/api/devices/registration-key", admin, Map.of("hours", 1)).body().get("key"), "HEAL-PC", "heal-pc", "Windows 11", "0.2.0", null);
            Map<String, String> device = Map.of("X-OOA-Device", (String) reg.get("device_id"), "X-OOA-Device-Secret", (String) reg.get("secret"));
            String healed = (String) call("POST", "/api/runs", admin, Map.of("bot_path", "Ops/Find.flow.json", "device_id", reg.get("device_id"))).body().get("run_id");
            String plain = (String) call("POST", "/api/runs", admin, Map.of("bot_path", "Ops/Find.flow.json", "device_id", reg.get("device_id"))).body().get("run_id");
            assertEquals(healed, ((Map<String, Object>) call("POST", "/api/agent/jobs/next", null, Map.of(), device).body().get("job")).get("run_id"));
            List<Object> batch = List.of(Map.of("seq", 1, "type", "step.started", "stepId", "1", "data", Map.of("action", "core/log")),
                Map.of("seq", 2, "type", "step.healed", "stepId", "1", "data", Map.of("by", "name")),
                Map.of("seq", 3, "type", "step.finished", "stepId", "1", "data", Map.of("action", "core/log")));
            assertEquals(200, call("POST", "/api/agent/runs/" + healed + "/events", null, Map.of("events", batch), device).status());
            assertEquals(200, call("POST", "/api/agent/runs/" + healed + "/events", null, Map.of("events", batch), device).status(), "the runner sends the batch again");
            assertEquals(1, ((Number) db.one("SELECT healed_steps FROM runs WHERE id = ?", healed).get("healed_steps")).intValue(), "counted once");
            call("POST", "/api/agent/runs/" + healed + "/events", null, Map.of("events", List.of(Map.of("seq", 4, "type", "step.healed", "stepId", "2", "data", Map.of("by", "anchor")))), device);
            call("POST", "/api/agent/runs/" + healed + "/finish", null, Map.of("result", Map.of("status", "success", "outputs", Map.of())), device);
            assertEquals(plain, ((Map<String, Object>) call("POST", "/api/agent/jobs/next", null, Map.of(), device).body().get("job")).get("run_id"));
            call("POST", "/api/agent/runs/" + plain + "/finish", null, Map.of("result", Map.of("status", "success", "outputs", Map.of())), device);

            java.util.function.Function<String, Map<String, Map<String, Object>>> runs = q -> {
                try {
                    Map<String, Map<String, Object>> out = new LinkedHashMap<>();
                    for (Object o : (List<Object>) call("GET", "/api/runs?filter=history&" + q, admin, null).body().get("runs")) out.put((String) ((Map<String, Object>) o).get("id"), (Map<String, Object>) o);
                    return out;
                } catch (Exception e) { throw new RuntimeException(e); }
            };
            Map<String, Map<String, Object>> all = runs.apply("limit=50");
            assertEquals(2, ((Number) all.get(healed).get("healed_steps")).intValue());
            assertNull(all.get(plain).get("healed_steps"), "a run with no heal shows nothing");
            assertEquals(Set.of(healed), runs.apply("healed=1").keySet(), "the Healed filter");
            assertTrue(all.get(healed).containsKey("device_type"), "the runner's type comes with each run");

            // runner kind: no mode is Unattended; Headless from the run's mode; Serverless from the runner's type
            assertEquals(Set.of(healed, plain), runs.apply("kind=unattended").keySet());
            db.update("UPDATE runs SET run_mode = 'headless' WHERE id = ?", plain);
            assertEquals(Set.of(plain), runs.apply("kind=headless").keySet());
            assertEquals(Set.of(healed), runs.apply("kind=unattended").keySet());
            assertEquals(Set.of(), runs.apply("kind=serverless").keySet());
            db.update("UPDATE devices SET device_type = 'serverless' WHERE id = ?", reg.get("device_id"));
            assertEquals(Set.of(healed, plain), runs.apply("kind=serverless").keySet(), "the runner's type wins over the mode");
            assertEquals(2, ((Number) call("GET", "/api/runs?filter=history&kind=serverless,attended&limit=1", admin, null).body().get("total")).intValue(), "the count joins the runner too");
        } finally {
            server.stop();
            db.close();
        }
    }
}
