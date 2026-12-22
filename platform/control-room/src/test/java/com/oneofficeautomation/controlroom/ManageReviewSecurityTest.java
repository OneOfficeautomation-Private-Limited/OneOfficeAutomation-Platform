package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.vault.VaultRotationHooks;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Manage review 22 Dec 2026, credential vault (V1-V9): Masked is one-way and Show asks for the password again, a key
 * rotation that fails changes nothing (or, after the commit, keeps the new key in use), modules' secrets and writes
 * during a rotation survive it, a company-vault link never sends its secret to a new place and reads only allowed
 * names, deleting asks why and where used and can be undone, the list pages on the server, and expiry and turned-off
 * credentials are enforced and reminded about.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ManageReviewSecurityTest {
    static final String PW = "Admin-Passw0rd-2026";
    Path data; Db db; ControlRoom cr; ControlRoom.User admin, bob, jane;
    Map<String, Object> dev;

    interface Executable { void run() throws Exception; }
    static String code(Executable e) { return assertThrows(OoaException.class, e::run).code(); }
    ControlRoom.User real(String name) { return ControlRoom.user(db.one("SELECT * FROM users WHERE username = ?", name)); }

    @BeforeAll void start() throws Exception {
        data = Files.createTempDirectory("ooa-manage-security");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        RepositoryLifecycleTest.person(cr, admin, "bob", "bot_runner");
        RepositoryLifecycleTest.person(cr, admin, "jane", "bot_creator");
        bob = real("bob"); jane = real("jane");
        cr.checkin(admin, "Ops/Reset.flow.json", KernelTestKit.flow("reset"), "v1", true, null);
        Map<String, Object> d = cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "PC-1", "pc-1", "Windows 11", "0.2.0", null);
        dev = cr.device((String) d.get("device_id"), (String) d.get("secret"));
        cr.setDefaultDevice(admin, "bob", (String) d.get("device_id"), null);
        cr.createLocker(admin, "fin", "Finance", "user:bob", null);
        cr.setCredential(admin, "fin", "erp", "user", "svc-erp", null);
        cr.setCredential(admin, "fin", "erp", "password", "erp-s3cret", null);
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); VaultRotationHooks.unregister("test-module"); db.close(); }

    String runAsBob() {
        db.update("UPDATE runs SET status = 'success' WHERE status IN ('queued', 'running')");
        String id = (String) cr.startRun("admin", "admin", "Ops/Reset.flow.json", null, null, Map.of(), "manual", null, 0, null, "bob", null).get("run_id");
        cr.claimNext(dev);
        return id;
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> lastAudit(String action) {
        Map<String, Object> r = db.one("SELECT details, result FROM audit WHERE action = ? ORDER BY seq DESC LIMIT 1", action);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("result", r.get("result"));
        m.put("details", r.get("details") == null || String.valueOf(r.get("details")).isEmpty() ? Map.of() : JsonLite.parse((String) r.get("details")));
        return m;
    }

    // ---------------------------------------------------------------- V1

    @Test @Order(1) @SuppressWarnings("unchecked")
    void unmaskingRemovesTheValueAndShowAsksForThePassword() {
        // clearing Masked on the stored password removes it: it can never be read by unmasking
        List<String> cleared = cr.vaultAdmin.saveCredential(admin, "fin", "erp", Map.of("attributes_info", Map.of("password", Map.of("masked", false))), null);
        assertEquals(List.of("password"), cleared);
        assertNull(db.one("SELECT attribute FROM credentials WHERE locker = 'fin' AND name = 'erp' AND attribute = 'password'"));
        Map<String, Object> det = (Map<String, Object>) lastAudit("credential.save").get("details");
        Map<String, Object> attrs = (Map<String, Object>) det.get("attributes");
        assertEquals(true, ((Map<String, Object>) ((Map<String, Object>) attrs.get("was")).get("password")).get("masked"), "the audit says what it was");
        assertEquals(false, ((Map<String, Object>) ((Map<String, Object>) attrs.get("now")).get("password")).get("masked"));
        assertEquals(List.of("password"), det.get("values_cleared"));
        // typed again in the same save (values_now), the user name keeps a value
        assertEquals(List.of(), cr.vaultAdmin.saveCredential(admin, "fin", "erp", Map.of("attributes_info", Map.of("user", Map.of("masked", false), "password", Map.of("masked", true)),
                "values_now", Map.of("user", "svc-erp")), null));
        // Show asks for the person's own password; a wrong one counts as a failed sign-in
        assertEquals("CR.REAUTH_FAILED", code(() -> cr.vaultAdmin.unmaskedValue(admin, "fin", "erp", "user", "wrong", null)));
        assertEquals(1, ((Number) db.one("SELECT failed FROM users WHERE username = 'admin'").get("failed")).intValue());
        assertEquals("CR.REAUTH_FAILED", code(() -> cr.vaultAdmin.unmaskedValue(admin, "fin", "erp", "user", null, null)));
        assertEquals("svc-erp", cr.vaultAdmin.unmaskedValue(admin, "fin", "erp", "user", PW, null).get("value"));
        assertEquals(0, ((Number) db.one("SELECT failed FROM users WHERE username = 'admin'").get("failed")).intValue());
        // a masked value is still never shown
        cr.setCredential(admin, "fin", "erp", "password", "erp-s3cret", null);
        assertEquals("CR.FORBIDDEN", code(() -> cr.vaultAdmin.unmaskedValue(admin, "fin", "erp", "password", PW, null)));
    }

    // ---------------------------------------------------------------- V2, V3

    @Test @Order(2)
    void aRotationThatFailsBeforeTheCommitChangesNothing() throws Exception {
        String before = cr.vault.fingerprint(), key = Files.readString(data.resolve("master.key"));
        // a value that cannot be decrypted spoils the transaction half-way
        db.update("INSERT INTO credentials (locker, name, attribute, ciphertext, updated) VALUES ('fin', 'broken', 'x', 'v1:not-a-value', CURRENT_TIMESTAMP)");
        Path cfg = data.resolve("config").resolve("ooa-db.properties");
        Files.createDirectories(cfg.getParent());
        Files.writeString(cfg, "password=enc:" + cr.vault.encrypt("db-pw", "ooa-db:password") + "\n");
        assertEquals("CR.VAULT_KEY", code(() -> cr.vaultAdmin.rotate(admin, null)));
        assertEquals(before, cr.vault.fingerprint(), "the old key stays in use");
        assertEquals(key, Files.readString(data.resolve("master.key")), "the key file is unchanged");
        assertFalse(Files.exists(data.resolve("master.key.next")), "the new key is removed again");
        assertFalse(Files.exists(cfg.resolveSibling("ooa-db.properties.rotate-next")), "nothing prepared is left");
        assertEquals("erp-s3cret", cr.vault.decrypt((String) db.one("SELECT ciphertext FROM credentials WHERE locker = 'fin' AND name = 'erp' AND attribute = 'password'").get("ciphertext"), "fin/erp/password"));
        assertTrue(DbConfig.class != null && Files.readString(cfg).contains("enc:"));
        assertEquals("db-pw", cr.vault.decrypt(Files.readString(cfg).trim().substring("password=enc:".length()), "ooa-db:password"), "the database file still reads with the old key");
        db.update("DELETE FROM credentials WHERE name = 'broken'");
    }

    @Test @Order(3)
    void modulesSecretsAndAFileThatCannotBeSwappedAfterTheCommit() throws Exception {
        // a module's own file and rows, registered as a rotation hook
        Path mod = data.resolve("config").resolve("test-module.properties");
        Files.writeString(mod, "token=enc:" + cr.vault.encrypt("mod-token", "test-module:token") + "\n");
        AtomicInteger rows = new AtomicInteger();
        VaultRotationHooks.register("test-module", new VaultRotationHooks.Hook() {
            @Override public int inTransaction(Db d, Vault current, Vault next) { rows.incrementAndGet(); return 0; }
            @Override public List<VaultRotationHooks.ConfigFile> configFiles(Path dir) { return List.of(new VaultRotationHooks.ConfigFile(dir.resolve("config").resolve("test-module.properties"), "test-module:")); }
        });
        Map<String, Object> r = cr.vaultAdmin.rotate(admin, null);
        assertEquals(1, rows.get(), "the module re-encrypted its rows inside the transaction");
        String token = Files.readString(mod).trim().substring("token=enc:".length());
        assertEquals("mod-token", cr.vault.decrypt(token, "test-module:token"), "the module's file moved to the new key");
        assertEquals(r.get("key_fingerprint"), new Vault(data).fingerprint());

        // after the commit a file cannot be replaced: the new key stays in use and the answer names the file
        Path cfg = data.resolve("config").resolve("ooa-db.properties");
        Path blocker = cfg.resolveSibling("ooa-db.properties.before-rotate");
        Files.deleteIfExists(blocker);
        Files.createDirectories(blocker);
        Files.writeString(blocker.resolve("keep"), "x");   // a non-empty folder where the copy of the old file goes
        String before = cr.vault.fingerprint();
        OoaException e = assertThrows(OoaException.class, () -> cr.vaultAdmin.rotate(admin, null));
        assertEquals("CR.VAULT_KEY", e.code());
        assertTrue(e.getMessage().contains("ooa-db.properties"), e.getMessage());
        assertTrue(e.getMessage().contains("new key is in use"), e.getMessage());
        assertNotEquals(before, cr.vault.fingerprint(), "the new key is adopted: the database holds values for it");
        assertEquals("erp-s3cret", cr.vault.decrypt((String) db.one("SELECT ciphertext FROM credentials WHERE locker = 'fin' AND name = 'erp' AND attribute = 'password'").get("ciphertext"), "fin/erp/password"));
        Path staged = cfg.resolveSibling("ooa-db.properties.rotate-next");
        assertTrue(Files.exists(staged), "the prepared file waits to be copied");
        assertEquals("db-pw", cr.vault.decrypt(Files.readString(staged).trim().substring("password=enc:".length()), "ooa-db:password"));
        assertEquals("failed", lastAudit("vault.rotate").get("result"));
        // tidy up for the next tests: put the prepared file in place
        Files.move(staged, cfg, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Files.delete(blocker.resolve("keep")); Files.delete(blocker);
        VaultRotationHooks.unregister("test-module");
    }

    @Test @Order(4)
    void valuesWrittenDuringARotationSurviveIt() throws Exception {
        AtomicBoolean stop = new AtomicBoolean();
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
        Map<String, Object> trigger = Map.of("id", "trg-test");
        Thread writer = new Thread(() -> {
            int i = 0;
            while (!stop.get()) {
                try { cr.triggerPollers.keep(trigger, Map.of("n", i++), "test", "busy"); }
                catch (Throwable t) { errors.add(t); return; }
            }
        });
        writer.start();
        try { for (int i = 0; i < 3; i++) cr.vaultAdmin.rotate(admin, null); }
        finally { stop.set(true); writer.join(); }
        assertEquals(List.of(), errors);
        int n = 0;
        for (Map<String, Object> p : db.query("SELECT id, event FROM trigger_pending")) {
            assertNotNull(cr.vault.decrypt((String) p.get("event"), "trigger_pending:" + p.get("id")), "every kept event reads with the key in use");
            n++;
        }
        assertTrue(n > 0);
        db.update("DELETE FROM trigger_pending");
    }

    // ---------------------------------------------------------------- V4, V5

    @Test @Order(5)
    @SuppressWarnings("unchecked")
    void companyVaultLinkKeepsItsSecretOnlyInPlaceAndReadsAllowedNames() {
        cr.createLocker(admin, "ext", "Company vault", "user:bob", null);
        cr.linkExternalVault(admin, "ext", Map.of("provider", "hashicorp", "url", "https://vault.example.com:8200"), "tok-1", null);
        // the same place keeps the stored secret
        cr.linkExternalVault(admin, "ext", Map.of("provider", "hashicorp", "url", "https://vault.example.com:8200", "mount", "kv"), null, null);
        assertNotNull(db.one("SELECT external_secret FROM lockers WHERE name = 'ext'").get("external_secret"));
        // a new address without the secret is refused: it would be sent to the new server
        assertEquals("CR.BAD_INPUT", code(() -> cr.linkExternalVault(admin, "ext", Map.of("provider", "hashicorp", "url", "https://evil.example.net"), null, null)));
        cr.linkExternalVault(admin, "ext", Map.of("provider", "hashicorp", "url", "https://vault2.example.com", "allowed", List.of("finance/*", "erp")), "tok-2", null);
        Map<String, Object> det = (Map<String, Object>) lastAudit("locker.link_external").get("details");
        assertEquals("https://vault.example.com:8200", ((Map<String, Object>) det.get("was")).get("url"), "the audit says the old and the new address");
        assertEquals("https://vault2.example.com", ((Map<String, Object>) det.get("now")).get("url"));
        assertEquals("new", det.get("secret"));
        // only allowed names are read (refused before any call to the company vault)
        Map<String, Object> t = cr.testExternalVault(admin, "ext", "hr/payroll", "password", null);
        assertEquals(false, t.get("ok"));
        assertEquals("VAULT.DENIED", t.get("code"));
        assertEquals("CR.BAD_INPUT", code(() -> cr.linkExternalVault(admin, "ext", Map.of("provider", "hashicorp", "url", "https://vault2.example.com", "allowed", List.of("fin*ance")), null, null)));
        assertEquals("CR.BAD_INPUT", code(() -> cr.linkExternalVault(admin, "ext", Map.of("provider", "hashicorp", "url", "https://vault2.example.com", "allowed", List.of("*")), null, null)));
        String run = runAsBob();
        assertEquals("VAULT.DENIED", code(() -> cr.credentialForRun(dev, run, "ext/hr-payroll/password")));
        cr.linkExternalVault(admin, "ext", null, null, null);
    }

    // ---------------------------------------------------------------- V6

    @Test @Order(6)
    @SuppressWarnings("unchecked")
    void deletingAsksWhyAndWhereUsedAndCanBeUndone() {
        cr.setCredential(admin, "fin", "api", "token", "tok-api", null);
        cr.vaultAdmin.saveCredential(admin, "fin", "api", Map.of("user_attributes", List.of("pin")), null);
        cr.vaultAdmin.setMyValue(bob, "fin", "api", "pin", "1234", null);
        // used by an agent and a model connection
        Map<String, Object> flow = (Map<String, Object>) JsonLite.parse("{\"kind\":\"TaskBot\",\"id\":\"uses\",\"name\":\"uses\",\"description\":\"t\",\"variables\":[],"
                + "\"steps\":[{\"id\":\"1\",\"action\":\"core/comment\",\"args\":{\"text\":\"fin/api/token\"}}]}");
        cr.checkin(admin, "Ops/Uses.flow.json", flow, "v1", true, null);
        db.update("INSERT INTO model_connections (name, provider, key_ref, updated) VALUES ('gpt', 'openai', 'fin/api/token', CURRENT_TIMESTAMP)");
        List<Map<String, Object>> used = cr.vaultAdmin.whereUsed(admin, "fin", "api");
        assertEquals(Set.of("agent", "model_connection"), new HashSet<>(used.stream().map(u -> (String) u.get("kind")).toList()));
        assertEquals("CR.FORBIDDEN", code(() -> cr.vaultAdmin.whereUsed(jane, "fin", "api")));

        assertEquals("CR.BAD_INPUT", code(() -> cr.vaultAdmin.deleteCredential(admin, "fin", "api", " ", false, null)), "a reason is required");
        assertEquals("CR.IN_USE", code(() -> cr.vaultAdmin.deleteCredential(admin, "fin", "api", "rotated out", false, null)));
        Map<String, Object> d = cr.vaultAdmin.deleteCredential(admin, "fin", "api", "rotated out", true, null);
        assertNull(db.one("SELECT name FROM credential_meta WHERE locker = 'fin' AND name = 'api'"));
        assertEquals(0L, cr.count("SELECT COUNT(*) AS n FROM credential_user_values WHERE name = 'api'"));
        Map<String, Object> det = (Map<String, Object>) lastAudit("credential.delete_all").get("details");
        assertEquals("rotated out", det.get("reason"));
        List<Map<String, Object>> trash = cr.vaultAdmin.trash.list(admin);
        assertEquals(1, trash.size());
        assertEquals(2L, ((Number) trash.get(0).get("values")).longValue());
        assertTrue(cr.vaultAdmin.trash.list(bob).isEmpty(), "a consumer does not see the deleted list");
        // a key rotation carries the kept values
        cr.vaultAdmin.rotate(admin, null);
        cr.vaultAdmin.trash.restore(admin, (String) d.get("id"), null);
        assertEquals("tok-api", cr.vault.decrypt((String) db.one("SELECT ciphertext FROM credentials WHERE locker = 'fin' AND name = 'api' AND attribute = 'token'").get("ciphertext"), "fin/api/token"));
        String run = runAsBob();
        assertEquals("1234", cr.credentialForRun(dev, run, "fin/api/pin"), "the person's own value came back too");
        assertTrue(cr.vaultAdmin.trash.list(admin).isEmpty());
        // a name taken again blocks the restore
        Map<String, Object> d2 = cr.vaultAdmin.deleteCredential(admin, "fin", "api", "again", true, null);
        cr.setCredential(admin, "fin", "api", "token", "new", null);
        assertEquals("CR.CONFLICT", code(() -> cr.vaultAdmin.trash.restore(admin, (String) d2.get("id"), null)));
        // deleted ones go for good after the days Settings keeps them
        db.update("UPDATE credential_trash SET deleted = ?", java.time.Instant.now().minus(java.time.Duration.ofDays(31)));
        assertEquals(1, cr.vaultAdmin.trash.purgeExpired());
        assertEquals(0L, cr.count("SELECT COUNT(*) AS n FROM credential_trash_values"));
        // bulk: one call, each deleted or with its error
        cr.setCredential(admin, "fin", "b1", "x", "1", null);
        cr.setCredential(admin, "fin", "b2", "x", "2", null);
        Map<String, Object> bulk = cr.vaultAdmin.trash.deleteMany(admin, List.of(Map.of("locker", "fin", "name", "b1"), Map.of("locker", "fin", "name", "b2"), Map.of("locker", "fin", "name", "nope")), "clean up", false, null);
        assertEquals(2, ((List<?>) bulk.get("deleted")).size());
        assertEquals(1, ((List<?>) bulk.get("failed")).size());
        db.update("DELETE FROM model_connections WHERE name = 'gpt'");
    }

    // ---------------------------------------------------------------- V7

    @Test @Order(7)
    @SuppressWarnings("unchecked")
    void theListPagesOnTheServer() {
        cr.createLocker(admin, "hr", "HR", "", null);
        for (int i = 0; i < 7; i++) cr.setCredential(admin, "hr", "acct" + i, "password", "p" + i, null);
        cr.vaultAdmin.saveCredential(admin, "hr", "acct3", Map.of("expires", "2020-01-01", "description", "old payroll"), null);
        Map<String, Object> p = cr.vaultAdmin.list.page(admin, Map.of("folder", "hr", "limit", "5", "sort", "-name"));
        assertEquals(7, p.get("total"));
        List<Map<String, Object>> rows = (List<Map<String, Object>>) p.get("credentials");
        assertEquals(5, rows.size());
        assertEquals("acct6", rows.get(0).get("name"));
        assertEquals(List.of("password"), rows.get(0).get("attributes"));
        assertEquals(2, ((List<?>) cr.vaultAdmin.list.page(admin, Map.of("folder", "hr", "limit", "5", "offset", "5")).get("credentials")).size());
        Map<String, Object> exp = cr.vaultAdmin.list.page(admin, Map.of("expiry", "1"));
        assertEquals(1, exp.get("total"));
        assertEquals(1, cr.vaultAdmin.list.page(admin, Map.of("q", "payroll")).get("total"), "search reads descriptions too");
        assertTrue(((Number) ((Map<String, Object>) exp.get("counts")).get("expired")).intValue() >= 1);
        // bob only sees the folders he has a place in, and what needs his own value
        Map<String, Object> bp = cr.vaultAdmin.list.page(bob, Map.of());
        assertTrue(((List<Map<String, Object>>) bp.get("credentials")).stream().noneMatch(r -> "hr".equals(r.get("locker"))));
        assertEquals(List.of("ext", "fin"), ((Map<String, Object>) bp.get("facets")).get("folders"));
        assertEquals(0, cr.vaultAdmin.list.page(jane, Map.of()).get("total"));
    }

    // ---------------------------------------------------------------- V8

    @Test @Order(8)
    void turnedOffAndExpiredCredentialsAndReminders() {
        String run = runAsBob();
        cr.vaultAdmin.saveCredential(admin, "fin", "erp", Map.of("disabled", true), null);
        assertEquals("VAULT.DISABLED", code(() -> cr.credentialForRun(dev, run, "fin/erp/password")));
        assertEquals("denied", lastAudit("credential.read").get("result"));
        cr.vaultAdmin.saveCredential(admin, "fin", "erp", Map.of("disabled", false, "expires", "2020-01-01"), null);
        assertEquals("erp-s3cret", cr.credentialForRun(dev, run, "fin/erp/password"), "expired is still given while Settings allows");
        cr.platform.updateSettings(admin, Map.of("vault_refuse_expired", 1), null);
        assertEquals("VAULT.EXPIRED", code(() -> cr.credentialForRun(dev, run, "fin/erp/password")));
        cr.platform.updateSettings(admin, Map.of("vault_refuse_expired", 0), null);
        // reminders: once per expiry date (expired now; one soon)
        cr.vaultAdmin.saveCredential(admin, "fin", "erp", Map.of("expires", java.time.LocalDate.now(java.time.ZoneOffset.UTC).plusDays(3).toString()), null);
        int first = cr.vaultAdmin.care.remind();
        assertTrue(first >= 1, "erp expires in 3 days, hr/acct3 has expired");
        assertEquals(0, cr.vaultAdmin.care.remind(), "each reminder is sent once");
        assertTrue(cr.count("SELECT COUNT(*) AS n FROM audit WHERE action = 'credential.expiry_notice' AND object_id = 'fin/erp'") == 1);
        cr.platform.updateSettings(admin, Map.of("vault_expiry_notice_days", 0), null);
        cr.vaultAdmin.saveCredential(admin, "fin", "erp", Map.of("expires", java.time.LocalDate.now(java.time.ZoneOffset.UTC).plusDays(2).toString()), null);
        assertEquals(0, cr.vaultAdmin.care.remind(), "0 turns reminders off");
        cr.platform.updateSettings(admin, Map.of("vault_expiry_notice_days", 14), null);
        cr.vaultAdmin.saveCredential(admin, "fin", "erp", Map.of("expires", ""), null);
    }

    // ---------------------------------------------------------------- V9: members and folder delete rules

    @Test @Order(9)
    void membersAndFolderDeleteRules() {
        cr.vaultAdmin.setMembers(admin, "fin", Map.of("participants", List.of("user:jane")), null);
        ControlRoom.User j = real("jane");
        assertEquals("CR.FORBIDDEN", code(() -> cr.vaultAdmin.setMembers(j, "fin", Map.of("consumers", List.of("user:jane")), null)), "a participant does not change members");
        assertEquals("CR.FORBIDDEN", code(() -> cr.vaultAdmin.deleteLocker(j, "fin", null)));
        assertEquals("CR.FORBIDDEN", code(() -> cr.vaultAdmin.deleteCredential(j, "fin", "erp", "mine now", true, null)), "a participant changes only their own");
        cr.setCredential(j, "fin", "janes", "x", "1", null);
        cr.vaultAdmin.deleteCredential(j, "fin", "janes", "test", false, null);
        assertEquals(1, cr.vaultAdmin.trash.list(j).size(), "a participant sees what they deleted");
        assertEquals("CR.BAD_INPUT", code(() -> cr.vaultAdmin.setMembers(admin, "fin", Map.of("owners", List.of()), null)), "a folder keeps an owner");
        assertEquals("CR.CONFLICT", code(() -> cr.vaultAdmin.deleteLocker(admin, "fin", null)), "a folder with credentials stays");
        // an empty folder goes with its deleted credentials
        for (Map<String, Object> c : db.query("SELECT name FROM credential_meta WHERE locker = 'hr'")) cr.vaultAdmin.deleteCredential(admin, "hr", (String) c.get("name"), "folder closed", true, null);
        assertTrue(cr.count("SELECT COUNT(*) AS n FROM credential_trash WHERE locker = 'hr'") > 0);
        cr.vaultAdmin.deleteLocker(admin, "hr", null);
        assertEquals(0L, cr.count("SELECT COUNT(*) AS n FROM credential_trash WHERE locker = 'hr'"));
    }
}
