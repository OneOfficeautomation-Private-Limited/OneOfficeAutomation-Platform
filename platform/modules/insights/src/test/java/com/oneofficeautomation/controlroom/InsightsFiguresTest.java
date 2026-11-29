package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.repository.Lifecycle;
import com.oneofficeautomation.modules.insights.Analytics;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Operational Insights step 1 (1 Nov 2026): the Audit tab's figures (AA's Audit dashboard) and the Runners tab's
 * figures per runner (AA's Devices dashboard).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class InsightsFiguresTest {
    Db db; ControlRoom cr; ControlRoom.User admin;

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-insights");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
    }

    @AfterAll void stop() { db.close(); }

    @Test @SuppressWarnings("unchecked") void auditFigures() {
        cr.audit.record("admin", "auth.login", "user", "admin", null, "failed", null);
        cr.audit.record("admin", "auth.login", "user", "admin", null, "ok", null);
        cr.audit.record("agent:PC-1", "credential.read", "credential", "f/c/a", Map.of("run", "r1"), "denied", null);
        cr.audit.record("agent:PC-1 for admin", "run.start", "run", "r1", null, "ok", null);
        cr.audit.record("system", "run.lost", "run", "r2", null, "failed", null);
        Map<String, Object> a = cr.modules.service(Analytics.class).audit(admin, Map.of("days", "30", "tz", "UTC"));
        assertTrue(((Number) a.get("entries")).longValue() >= 4);
        assertEquals(1, a.get("people"), "the system and runners are not people");
        cr.audit.record("nobody", "auth.login", "user", "nobody", null, "failed", null);
        assertEquals(2, cr.modules.service(Analytics.class).audit(admin, Map.of("days", "30")).get("people"), "a sign-in attempt with an unknown name is a person");
        assertTrue(((Number) a.get("sign_ins")).longValue() >= 2);
        assertTrue(((Number) a.get("failed_sign_ins")).longValue() >= 1);
        List<Map<String, Object>> who = (List<Map<String, Object>>) a.get("by_actor");
        Map<String, Object> pc1 = who.stream().filter(w -> w.get("actor").equals("agent:PC-1")).findFirst().orElseThrow();
        assertEquals("runner", pc1.get("is"));
        assertEquals(2L, ((Number) pc1.get("entries")).longValue(), "a runner once, whoever it acted for");
        assertTrue(who.stream().noneMatch(w -> String.valueOf(w.get("actor")).contains(" for ")));
        assertEquals("system", who.stream().filter(w -> w.get("actor").equals("system")).findFirst().orElseThrow().get("is"));
        assertEquals(2L, ((Number) cr.modules.service(Analytics.class).audit(admin, Map.of("days", "30", "actor", "agent:PC-1")).get("entries")).longValue());
        assertEquals("person", who.stream().filter(w -> w.get("actor").equals("admin")).findFirst().orElseThrow().get("is"));
        assertTrue(((List<Map<String, Object>>) a.get("by_kind")).stream().anyMatch(k -> k.get("kind").equals("auth")));
        List<Map<String, Object>> notDone = (List<Map<String, Object>>) a.get("not_done");
        assertEquals(List.of("failed", "denied", "failed"), notDone.stream().limit(3).map(r -> r.get("result")).toList(), "the latest first");

        // filters: one kind, one person, one result
        Map<String, Object> signIns = cr.modules.service(Analytics.class).audit(admin, Map.of("days", "30", "kind", "auth", "result", "failed"));
        assertEquals(2L, ((Number) signIns.get("entries")).longValue(), "admin's and nobody's failed sign-ins");
        assertEquals(0L, ((Number) cr.modules.service(Analytics.class).audit(admin, Map.of("days", "30", "kind", "a%")).get("entries")).longValue(), "a wildcard is not one");

        // the Audit Trail's permission is needed
        ControlRoom.User viewer = RepositoryLifecycleTest.person(cr, admin, "vic", "viewer");
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> cr.modules.service(Analytics.class).audit(viewer, Map.of())).code());
    }

    @Test @SuppressWarnings("unchecked") void eachRunnersRunsStateAndErrors() {
        String key = (String) cr.createRegistrationKey(admin, 1, null).get("key");
        String device = (String) cr.registerDevice(key, "PC-2", "pc-2", "Windows 11", "0.2.0", null).get("device_id");
        Instant t = Instant.now().minus(Duration.ofHours(2));
        run(device, "success", null, t);
        run(device, "failed", "{\"code\":\"AGENT.LOST\",\"message\":\"x\"}", t.plusSeconds(60));
        run(device, "failed", "{\"code\":\"AGENT.LOST\",\"message\":\"x\"}", t.plusSeconds(120));
        run(device, "stopped", null, t.plusSeconds(180));
        db.update("UPDATE devices SET last_seen = ? WHERE id = ?", Instant.now(), device);
        Map<String, Object> c = cr.modules.service(Analytics.class).capacity(admin, Map.of("days", "1", "tz", "UTC"));
        Map<String, Object> r = ((List<Map<String, Object>>) c.get("runners")).stream().filter(x -> x.get("device_id").equals(device)).findFirst().orElseThrow();
        assertEquals("PC-2", r.get("name"));
        assertEquals("online", r.get("status"));
        assertEquals(List.of(1L, 2L, 1L), List.of(r.get("success"), r.get("failed"), r.get("stopped")));
        assertEquals("AGENT.LOST", r.get("top_error"));
        assertNotNull(r.get("last_run"));
        assertTrue(((Number) c.get("online")).intValue() >= 1);
        assertTrue(((List<?>) c.get("top_errors")).contains(Map.of("code", "AGENT.LOST", "runs", 2L)), String.valueOf(c.get("top_errors")));   // other tests add runs too
        assertEquals(0, ((Number) c.get("schedules")).intValue());
    }

    /** 13 Nov 2026: a run that ended without a finish time is not busy until now, and a runner's time in use is at most 100%. */
    @Test @SuppressWarnings("unchecked") void unfinishedEndedRunsAreNotBusy() {
        String key = (String) cr.createRegistrationKey(admin, 1, null).get("key");
        String device = (String) cr.registerDevice(key, "PC-3", "pc-3", "Windows 11", "0.2.0", null).get("device_id");
        Instant t = Instant.now().minus(Duration.ofHours(20));
        for (int i = 0; i < 2; i++)
            db.update("INSERT INTO runs (id, bot_path, version, device_id, status, requested_by, source, created, started, finished, error, cancel_requested, pause_requested) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    ControlRoom.id("run"), "Ops/Report.flow.json", 1, device, "failed", "admin", "schedule", t, t.plusSeconds(1), null, "{\"code\":\"TEST.UNFINISHED\"}", false, false);
        Map<String, Object> c = cr.modules.service(Analytics.class).capacity(admin, Map.of("days", "1", "tz", "UTC"));
        Map<String, Object> r = ((List<Map<String, Object>>) c.get("runners")).stream().filter(x -> x.get("device_id").equals(device)).findFirst().orElseThrow();
        assertEquals(0L, ((Number) r.get("busy_ms")).longValue(), "failed runs with no finish time are not running");
        assertTrue(((Number) r.get("use")).doubleValue() <= 100.0);
    }

    /** 13 Nov 2026: a run whose runner went quiet ends when the runner last reported, not when the clock noticed. */
    @Test void aLostRunEndsWhenItsRunnerWentQuiet() {
        String key = (String) cr.createRegistrationKey(admin, 1, null).get("key");
        String device = (String) cr.registerDevice(key, "PC-4", "pc-4", "Windows 11", "0.2.0", null).get("device_id");
        Instant started = Instant.now().minus(Duration.ofHours(10)), quiet = started.plus(Duration.ofMinutes(5));
        String id = ControlRoom.id("run");
        db.update("INSERT INTO runs (id, bot_path, version, device_id, status, requested_by, source, created, started, finished, error, cancel_requested, pause_requested) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id, "Ops/Report.flow.json", 1, device, "running", "admin", "schedule", started, started, null, null, false, false);
        db.update("UPDATE devices SET last_seen = ? WHERE id = ?", quiet, device);
        cr.reap();
        Map<String, Object> run = db.one("SELECT status, finished FROM runs WHERE id = ?", id);
        assertEquals("failed", run.get("status"));
        assertEquals(quiet.toEpochMilli() / 1000, Instant.parse(String.valueOf(run.get("finished"))).toEpochMilli() / 1000);
    }

    /** Step 8 (29 Nov 2026): CPU and memory kept every 5 minutes, a busy trend per runner, a pool filter and the CSV export. */
    @Test @SuppressWarnings("unchecked") void runnerUsageHistoryPoolAndExport() {
        String a = (String) cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "PC-5", "pc-5", "Windows 11", "0.2.0", null).get("device_id");
        String b = (String) cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "PC-6", "pc-6", "Windows 11", "0.2.0", null).get("device_id");
        // a heartbeat keeps a sample; another within 5 minutes does not
        Map<String, Object> d = db.one("SELECT * FROM devices WHERE id = ?", a);
        cr.runnerCare.heartbeat(d, Map.of("cpu", 40, "mem", 50), new HashMap<>());
        cr.runnerCare.heartbeat(d, Map.of("cpu", 90, "mem", 70), new HashMap<>());
        assertEquals(1, ((Number) db.one("SELECT COUNT(*) AS n FROM runner_samples WHERE device_id = ?", a).get("n")).intValue());
        db.update("INSERT INTO runner_samples (device_id, ts, cpu_pct, mem_pct) VALUES (?,?,?,?)", a, Instant.now().minus(Duration.ofMinutes(30)), 80, 60);
        db.update("INSERT INTO device_pools (id, name, description, devices, created_by, created) VALUES (?,?,?,?,?,?)", "pool_u1", "Finance", null, a, "admin", Instant.now());
        run(a, "success", null, Instant.now().minus(Duration.ofHours(3)));
        run(b, "success", null, Instant.now().minus(Duration.ofHours(2)));
        Analytics an = cr.modules.service(Analytics.class);
        Map<String, Object> all = an.capacity(admin, Map.of("days", "1", "tz", "UTC"));
        Map<String, Object> r = ((List<Map<String, Object>>) all.get("runners")).stream().filter(x -> x.get("device_id").equals(a)).findFirst().orElseThrow();
        assertEquals(60L, ((Number) r.get("cpu_avg")).longValue(), "(40 + 80) / 2");
        assertEquals(80L, ((Number) r.get("cpu_peak")).longValue());
        assertEquals(60L, ((Number) r.get("mem_peak")).longValue());
        List<Double> trend = (List<Double>) r.get("trend");
        assertEquals(Analytics.TREND_POINTS, trend.size());
        assertTrue(trend.stream().anyMatch(x -> x > 0), "its run shows in the trend: " + trend);
        // the pool: only its runners
        Map<String, Object> pool = an.capacity(admin, Map.of("days", "1", "tz", "UTC", "pool", "pool_u1"));
        List<Map<String, Object>> inPool = (List<Map<String, Object>>) pool.get("runners");
        assertEquals(List.of(a), inPool.stream().map(x -> x.get("device_id")).toList());
        assertEquals(1, ((Number) pool.get("enabled_runners")).intValue());
        assertEquals("CR.NOT_FOUND", assertThrows(OoaException.class, () -> an.capacity(admin, Map.of("days", "1", "pool", "pool_nope"))).code());
        // the export
        String csv = an.csv(admin, "runners", Map.of("days", "1", "tz", "UTC", "pool", "pool_u1"));
        assertTrue(csv.startsWith("runner,status,runs,busy_ms,time_in_use_pct,avg_wait_ms,cpu_avg_pct,cpu_peak_pct,mem_avg_pct,mem_peak_pct"), csv);
        assertTrue(csv.contains("PC-5,") && !csv.contains("PC-6,"), csv);
        // removing a runner removes its history
        cr.deleteDevice(admin, b, null);
        assertEquals(0, ((Number) db.one("SELECT COUNT(*) AS n FROM runner_samples WHERE device_id = ?", b).get("n")).intValue());
    }

    void run(String device, String status, String error, Instant created) {
        db.update("INSERT INTO runs (id, bot_path, version, device_id, status, requested_by, source, created, started, finished, error, cancel_requested, pause_requested) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                ControlRoom.id("run"), "Ops/Report.flow.json", 1, device, status, "admin", "manual", created, created.plusSeconds(1), created.plusSeconds(30), error, false, false);
    }
}
