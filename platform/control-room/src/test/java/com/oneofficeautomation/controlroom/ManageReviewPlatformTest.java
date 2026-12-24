package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Manage review PL1-PL5 (22 Dec 2026): settings read permission, guarded settings, history and export, seats. */
class ManageReviewPlatformTest {

    /** A person who has set their own password, signed in: their session token. */
    static String signedIn(ControlRoom cr, ControlRoom.User admin, String name, String role) {
        String temp = (String) cr.createUser(admin, name, name, role, null).get("temporary_password");
        String t0 = (String) cr.login(name, temp, null).get("token");
        cr.changePassword(cr.session(t0), temp, "Person-Passw0rd-2026", t0, null);
        return (String) cr.login(name, "Person-Passw0rd-2026", null).get("token");
    }

    @Test @SuppressWarnings("unchecked")
    void settingsAreReadByAdministratorsAndWeakeningNeedsConfirming() throws Exception {
        Path data = Files.createTempDirectory("ooa-pl1");
        Db db = Db.embedded(data);
        ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        ControlRoom.User admin = RepositoryLifecycleTest.boot(cr);
        String adminToken = (String) cr.login("admin", "Admin-Passw0rd-2026", null).get("token");
        String viewer = signedIn(cr, admin, "vic", "viewer");
        signedIn(cr, admin, "ada", "admin");   // another administrator, who is told
        ControlRoomServer server = new ControlRoomServer(cr, "127.0.0.1", 0);
        server.start();
        String base = "http://127.0.0.1:" + server.port() + "/api/";
        try {
            // PL1: only those who manage settings read them
            assertEquals(403, ApiKeyScopeTest.call(base, "GET", "settings", viewer, null).status());
            assertEquals(200, ApiKeyScopeTest.call(base, "GET", "settings", adminToken, null).status());

            // PL2: switching the lockout off is refused without a confirmation, then with a wrong password
            ApiKeyScopeTest.R ask = ApiKeyScopeTest.call(base, "PUT", "settings", adminToken, Map.of("lockout_attempts", 0));
            assertEquals("CR.CONFIRM", ask.code());
            Map<String, Object> details = (Map<String, Object>) ((Map<String, Object>) ask.body().get("error")).get("details");
            assertEquals(true, details.get("guarded"));
            assertTrue(String.valueOf(details.get("exposures")).contains("never locked"));
            assertEquals("CR.REAUTH_FAILED", ApiKeyScopeTest.call(base, "PUT", "settings", adminToken,
                Map.of("lockout_attempts", 0, "_confirm", Map.of("password", "wrong"))).code());
            assertEquals(5, cr.platform.intSetting("lockout_attempts"));
            ApiKeyScopeTest.R ok = ApiKeyScopeTest.call(base, "PUT", "settings", adminToken, Map.of("lockout_attempts", 0, "_confirm", Map.of("password", "Admin-Passw0rd-2026")));
            assertEquals(200, ok.status(), String.valueOf(ok.body()));
            assertEquals(0, cr.platform.intSetting("lockout_attempts"));
            assertNotNull(db.one("SELECT seq FROM audit WHERE action = 'settings.guarded_change' AND result = 'ok'"));
            // strengthening needs no confirmation; nor does a change that weakens nothing
            assertEquals(200, ApiKeyScopeTest.call(base, "PUT", "settings", adminToken, Map.of("lockout_attempts", 5)).status());
            assertEquals(200, ApiKeyScopeTest.call(base, "PUT", "settings", adminToken, Map.of("session_hours", 9)).status());
            // the other guarded settings are recognised
            Map<String, Object> cur = new HashMap<>(Map.of("mfa_required", 3, "mfa_required_roles", "admin,viewer", "ip_allow_list", "10.0.0.0/8", "syslog_target", "s:514",
                "siem_https_url", "https://x", "events_allow_private", 0, "events_allow_http", 0, "lockout_attempts", 5));
            assertEquals(6, SettingsAdmin.exposures(cur, Map.of("mfa_required_roles", "admin", "ip_allow_list", "", "syslog_target", "", "siem_https_url", "",
                "events_allow_private", 1, "events_allow_http", 1)).size());
            assertEquals(1, SettingsAdmin.exposures(cur, Map.of("mfa_required", 0)).size());

            // PL3: each setting's history from the audit trail, reset to the default, export and import
            cr.platform.updateSettings(admin, Map.of("session_hours", 10), null);
            Map<String, Object> h = cr.platform.settingsAdmin.history(admin, "session_hours");
            List<Map<String, Object>> rows = (List<Map<String, Object>>) h.get("history");
            assertEquals(10L, ((Number) rows.get(0).get("now")).longValue());
            assertEquals(9L, ((Number) rows.get(0).get("was")).longValue());
            assertEquals(2, rows.size());
            assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> cr.platform.settingsAdmin.history(cr.session(viewer), "session_hours")).code());
            cr.platform.settingsAdmin.reset(admin, Map.of("name", "session_hours", "default", true), null);
            assertEquals(8, cr.platform.intSetting("session_hours"));
            cr.platform.updateSettings(admin, Map.of("announcement", "Hello", "public_url", "https://cc.example.com"), null);
            Map<String, Object> exp = cr.platform.settingsAdmin.export(admin);
            Map<String, Object> s = (Map<String, Object>) exp.get("settings");
            assertEquals("Hello", s.get("announcement"));
            assertFalse(s.containsKey("public_url"), "this install's own address is not exported");
            cr.platform.updateSettings(admin, Map.of("announcement", "Other"), null);
            Map<String, Object> in = new LinkedHashMap<>(exp);
            in.put("dry_run", true);
            Map<String, Object> dry = cr.platform.settingsAdmin.importSettings(admin, in, null);
            assertEquals(false, dry.get("saved"));
            assertEquals(1, ((List<?>) dry.get("changes")).size());
            assertEquals("Other", cr.platform.setting("announcement"));
            in.remove("dry_run");
            assertEquals(true, cr.platform.settingsAdmin.importSettings(admin, in, null).get("saved"));
            assertEquals("Hello", cr.platform.setting("announcement"));
            assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> cr.platform.settingsAdmin.importSettings(admin, Map.of("x", 1), null)).code());
        } finally { server.stop(); cr.triggerPollers.stop(); db.close(); }
    }

    @Test
    void seatsGoWithThePersonAndLimitsHoldUnderParallelRequests() throws Exception {
        Path data = Files.createTempDirectory("ooa-pl4");
        Db db = Db.embedded(data);
        ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        try {
            ControlRoom.User admin = RepositoryLifecycleTest.boot(cr);
            for (int i = 0; i < 8; i++) RepositoryLifecycleTest.person(cr, admin, "dev" + i, "bot_creator");
            // PL4: a rename moves the seats; a delete frees them; de-provisioning frees them
            cr.licensing.assign(admin, "developer", "dev0", true, null);
            cr.licensing.renamed("dev0", "dev0-new");
            assertTrue(cr.licensing.has("user", "dev0-new", "developer"));
            assertFalse(cr.licensing.has("user", "dev0", "developer"));
            cr.licensing.renamed("dev0-new", "dev0");
            cr.deleteUser(admin, "dev0", null);
            assertFalse(cr.licensing.has("user", "dev0", "developer"), "a new person of the same name starts with no seat");
            cr.licensing.assign(admin, "developer", "dev1", true, null);
            cr.licensing.freeSeats("dev1", "de-provisioned");
            assertFalse(cr.licensing.has("user", "dev1", "developer"));

            // PL5: one developer seat, eight requests at once: exactly one gets it
            Map<String, String> kp = License.newKeyPair();
            cr.licensing.useKeyForTests(License.publicKey(kp.get("public")));
            cr.licensing.clock = Clock.fixed(LocalDate.of(2026, 11, 1).atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC);
            Map<String, Integer> seats = new LinkedHashMap<>(Map.of("developer", 1, "citizen_developer", 0, "attended_runner", 1, "unattended_runner", 1));
            cr.licensing.install(admin, new License("LIC-PL5", "Test Customer", "Enterprise", LocalDate.of(2026, 1, 1), LocalDate.of(2027, 6, 30), 14, seats, "")
                .sign(License.privateKey(kp.get("private"))), null);
            ExecutorService pool = Executors.newFixedThreadPool(8);
            CountDownLatch go = new CountDownLatch(1);
            AtomicInteger given = new AtomicInteger(), refused = new AtomicInteger();
            List<Future<?>> all = new ArrayList<>();
            for (int i = 1; i < 8; i++) {
                String who = "dev" + i;
                all.add(pool.submit(() -> {
                    go.await();
                    try { cr.licensing.assign(admin, "developer", who, true, null); given.incrementAndGet(); }
                    catch (OoaException e) { if ("CR.LICENSE_LIMIT".equals(e.code())) refused.incrementAndGet(); else throw e; }
                    return null;
                }));
            }
            go.countDown();
            for (Future<?> f : all) f.get(30, TimeUnit.SECONDS);
            pool.shutdown();
            assertEquals(1, given.get());
            assertEquals(6, refused.get());
            assertEquals(1, cr.licensing.used("developer"));
        } finally { cr.triggerPollers.stop(); db.close(); }
    }
}
