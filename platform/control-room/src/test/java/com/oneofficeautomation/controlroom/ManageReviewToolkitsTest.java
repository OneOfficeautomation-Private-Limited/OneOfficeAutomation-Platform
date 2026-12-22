package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.*;
import org.junit.jupiter.api.Test;

import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** Manage review K1-K8 (22 Dec 2026): toolkit signatures over the whole jar, no code before the check, versions, keys, usage. */
class ManageReviewToolkitsTest {

    static final String CLS = "com.acme.k.Tk";

    /** Compiles a toolkit (with a helper class and a static block that leaves a mark) into a jar; extra adds files. */
    static Path build(Path dir, String version, String helperText, Map<String, String> extra) throws IOException {
        Path root = dir.resolve("b-" + version + "-" + Math.abs((helperText + extra).hashCode()) + "-" + System.nanoTime());
        Path src = root.resolve("src/com/acme/k");
        Files.createDirectories(src);
        Files.writeString(src.resolve("Tk.java"), """
            package com.acme.k;
            import com.oneofficeautomation.sdk.*;
            import java.util.Map;
            @OoaPackage(id = "com.acme.k", name = "Acme K", version = "%s", description = "Test toolkit.")
            public final class Tk {
                static { System.setProperty("ooa.k1.ran." + "%s", "yes"); }
                @Action(id = "greet", name = "Greet", category = "Acme", idempotent = true, description = "Says hello.")
                @Output(name = "text", type = OoaType.STRING, description = "The greeting.")
                public Map<String, Object> greet(ActionContext ctx) { return Map.of("text", Helper.text()); }
            }
            """.formatted(version, version));
        Files.writeString(src.resolve("Helper.java"), "package com.acme.k; final class Helper { static String text() { return \"" + helperText + "\"; } }");
        Path classes = root.resolve("classes");
        Files.createDirectories(classes);
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-cp", System.getProperty("java.class.path"), "-d", classes.toString(),
            src.resolve("Tk.java").toString(), src.resolve("Helper.java").toString()));
        Path jar = root.resolve("tk.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar)); Stream<Path> files = Files.walk(classes)) {
            for (Path p : files.filter(Files::isRegularFile).toList()) {
                out.putNextEntry(new JarEntry(classes.relativize(p).toString().replace('\\', '/')));
                out.write(Files.readAllBytes(p));
                out.closeEntry();
            }
            for (var e : extra.entrySet()) { out.putNextEntry(new JarEntry(e.getKey())); out.write(e.getValue().getBytes(StandardCharsets.UTF_8)); out.closeEntry(); }
        }
        return jar;
    }

    /** The jar with one entry's bytes replaced by another jar's entry (a helper class swapped after signing). */
    static Path swap(Path signed, Path from, String entry) throws IOException {
        Map<String, byte[]> a = read(signed), b = read(from);
        a.put(entry, b.get(entry));
        Path out = signed.resolveSibling("swapped-" + System.nanoTime() + ".jar");
        write(out, a);
        return out;
    }

    static Map<String, byte[]> read(Path jar) throws IOException {
        Map<String, byte[]> m = new LinkedHashMap<>();
        try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(jar.toFile())) {
            for (var en = z.entries(); en.hasMoreElements(); ) { var e = en.nextElement(); m.put(e.getName(), z.getInputStream(e).readAllBytes()); }
        }
        return m;
    }

    static void write(Path out, Map<String, byte[]> entries) throws IOException {
        try (JarOutputStream o = new JarOutputStream(Files.newOutputStream(out))) {
            for (var e : entries.entrySet()) { o.putNextEntry(new JarEntry(e.getKey())); o.write(e.getValue()); o.closeEntry(); }
        }
    }

    @Test
    void theSignatureCoversEveryFileAndNoCodeRunsBeforeTheCheck() throws Exception {
        Path dir = Files.createTempDirectory("ooa-k1");
        PackageSigning.PublisherKey acme = PackageSigning.PublisherKey.generate("acme");
        // a helper class swapped after signing: refused over the raw jar, and the static block never ran
        Path good = build(dir, "7.0.0", "hello", Map.of("META-INF/services/x.Y", "a"));
        ToolkitJar.sign(good, CLS, acme, null);
        Path evil = build(dir, "7.0.0", "evil", Map.of());
        Path swapped = swap(good, evil, "com/acme/k/Helper.class");
        assertEquals("PKG.TAMPERED", assertThrows(OoaException.class, () -> ToolkitJar.load(swapped, getClass().getClassLoader(), acme.publicKey(), false)).code());
        // a resource or service file changed after signing is refused too
        Map<String, byte[]> svc = read(good);
        svc.put("META-INF/services/x.Y", "b".getBytes(StandardCharsets.UTF_8));
        Path svcJar = dir.resolve("svc.jar");
        write(svcJar, svc);
        assertEquals("PKG.TAMPERED", assertThrows(OoaException.class, () -> ToolkitJar.load(svcJar, getClass().getClassLoader(), acme.publicKey(), false)).code());
        // another key under the same name: refused before loading
        assertEquals("PKG.BAD_SIGNATURE", assertThrows(OoaException.class,
            () -> ToolkitJar.load(good, getClass().getClassLoader(), PackageSigning.PublisherKey.generate("acme").publicKey(), false)).code());
        assertNull(System.getProperty("ooa.k1.ran.7.0.0"), "no toolkit code ran while it was checked");
        // a good jar loads without running its code; the registry runs it only after its own checks
        ToolkitJar.Loaded l = ToolkitJar.load(good, getClass().getClassLoader(), acme.publicKey(), false);
        assertTrue(l.jarChecked());
        assertEquals(ToolkitJar.FORMAT, l.format());
        assertNull(System.getProperty("ooa.k1.ran.7.0.0"));
        PackageRegistry reg = new PackageRegistry();
        reg.trust(acme);
        reg.installJar(l);
        assertEquals("yes", System.getProperty("ooa.k1.ran.7.0.0"));
        // signing needs the toolkit class in the jar; a descriptor naming a missing class is refused
        Path noMain = build(dir, "7.0.1", "x", Map.of());
        assertEquals("PKG.BAD_JAR", assertThrows(OoaException.class, () -> ToolkitJar.sign(noMain, "com.acme.k.Missing", acme, null)).code());
        Map<String, byte[]> fake = read(good);
        fake.put(ToolkitJar.ENTRY, new String(fake.get(ToolkitJar.ENTRY), StandardCharsets.UTF_8).replace(CLS, "com.acme.k.Missing").getBytes(StandardCharsets.UTF_8));
        Path fakeJar = dir.resolve("fake.jar");
        write(fakeJar, fake);
        assertEquals("PKG.BAD_JAR", assertThrows(OoaException.class, () -> ToolkitJar.load(fakeJar, getClass().getClassLoader(), acme.publicKey(), false)).code());
    }

    /** A jar signed the old way (the manifest and the toolkit class only), as releases before 22 Dec 2026 made them. */
    static void signOldFormat(Path jar, PackageSigning.PublisherKey key) throws Exception {
        PackageSigning.Signature sig;
        try (URLClassLoader l = new URLClassLoader(new URL[]{jar.toUri().toURL()}, ManageReviewToolkitsTest.class.getClassLoader())) {
            sig = PackageSigning.sign(Class.forName(CLS, false, l), key);
        }
        Map<String, Object> d = new LinkedHashMap<>(Map.of("class", CLS));
        d.putAll(sig.toMap());
        Map<String, byte[]> e = read(jar);
        e.put(ToolkitJar.ENTRY, JsonLite.write(d).getBytes(StandardCharsets.UTF_8));
        write(jar, e);
    }

    @Test @SuppressWarnings("unchecked")
    void uploadsVersionsDefaultsKeysAndUsage() throws Exception {
        Path data = Files.createTempDirectory("ooa-k2");
        Db db = Db.embedded(data);
        try {
            ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
            ControlRoom.User admin = RepositoryLifecycleTest.boot(cr);
            PackageSigning.PublisherKey acme = PackageSigning.PublisherKey.generate("acme");
            cr.customToolkits.addPublisher(admin, "acme", ToolkitJar.encode(acme.publicKey()), null);

            // K2: old-format jars are not accepted as new uploads
            Path old = build(data, "0.9.0", "old", Map.of());
            signOldFormat(old, acme);
            assertEquals("PKG.OLD_SIGNATURE", assertThrows(OoaException.class, () -> cr.customToolkits.upload(admin, Files.readAllBytes(old), null)).code());

            Path v1 = build(data, "1.0.0", "one", Map.of()), v11 = build(data, "1.1.0", "one-one", Map.of()), v2 = build(data, "2.0.0", "two", Map.of());
            for (Path p : List.of(v1, v11, v2)) ToolkitJar.sign(p, CLS, acme, null);
            Map<String, Object> u1 = cr.customToolkits.upload(admin, Files.readAllBytes(v1), null);
            assertEquals(false, u1.get("default_kept"));
            Map<String, Object> u11 = cr.customToolkits.upload(admin, Files.readAllBytes(v11), null);
            // K5: a newer upload does not become the default; a major jump is flagged
            assertEquals("1.0.0", u11.get("default"));
            assertEquals(false, u11.get("major_jump"));
            Map<String, Object> u2 = cr.customToolkits.upload(admin, Files.readAllBytes(v2), null);
            assertEquals("1.0.0", u2.get("default"));
            assertEquals(true, u2.get("major_jump"));

            // agents: one with no range (gets the default), one pinned to 1.1.0, one asking ^2.0.0
            String any = "{\"kind\":\"TaskBot\",\"id\":\"%s\",\"name\":\"%s\",\"description\":\"t\",%s\"variables\":[],\"steps\":[{\"id\":\"s1\",\"action\":\"com.acme.k/greet\"}]}";
            cr.checkin(admin, "Fin/Any.flow.json", (Map<String, Object>) JsonLite.parse(any.formatted("any", "Any", "")), "v1", true, null);
            cr.checkin(admin, "Fin/Pinned.flow.json", (Map<String, Object>) JsonLite.parse(any.formatted("pin", "Pinned", "\"requires\":{\"packages\":{\"com.acme.k\":\"1.1.0\"}},")), "v1", true, null);
            cr.checkin(admin, "Hr/Two.flow.json", (Map<String, Object>) JsonLite.parse(any.formatted("two", "Two", "\"requires\":{\"packages\":{\"com.acme.k\":\"^2.0.0\"}},")), "v1", true, null);

            // K7: ^2.0.0 is met by an installed version even though the default (1.0.0) does not meet it
            Map<String, Object> vs = cr.platform.toolkitVersions(admin, "com.acme.k");
            Map<String, Object> two = ((List<Map<String, Object>>) vs.get("agents")).stream().filter(a -> "Hr/Two.flow.json".equals(a.get("path"))).findFirst().orElseThrow();
            assertEquals(true, two.get("satisfied"));
            assertEquals("2.0.0", two.get("resolves_to"));
            assertEquals(false, two.get("default_fits"));

            // K8: per-version use, and unused versions cleaned up (never the default or the newest)
            Map<String, Map<String, Object>> byVersion = new HashMap<>();
            for (Map<String, Object> r : cr.customToolkits.list(admin)) byVersion.put((String) r.get("version"), r);
            assertEquals(1, byVersion.get("1.0.0").get("used_by"));
            assertEquals(1, byVersion.get("1.1.0").get("used_by"));
            assertEquals(true, byVersion.get("1.0.0").get("is_default"));
            assertEquals(true, byVersion.get("2.0.0").get("newest"));
            assertEquals(false, byVersion.get("2.0.0").get("resign"));
            assertEquals(3, cr.platform.toolkits(admin).stream().filter(t -> "com.acme.k".equals(t.get("id"))).findFirst().orElseThrow().get("used_by"));

            // K3: a person who may see only Fin does not learn about Hr's agents
            cr.folders.setPermissions(admin, "Hr", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
            ControlRoom.User viewer = RepositoryLifecycleTest.person(cr, admin, "vera", "bot_creator");
            ControlRoom.User vera = new ControlRoom.User(String.valueOf(db.one("SELECT id FROM users WHERE username = 'vera'").get("id")), "vera", "bot_creator", "vera", false, false, false);
            assertNotNull(viewer);
            assertEquals(List.of("Fin/Any.flow.json", "Fin/Pinned.flow.json"), cr.platform.toolkitUsers(vera, "com.acme.k"));
            assertEquals(1, cr.platform.toolkitVersions(vera, "com.acme.k").get("hidden"));

            // K4: deleting 1.1.0 would leave the pinned agent with nothing: refused; 1.0.0 serves "Any", which would move: confirm first
            String id11 = (String) byVersion.get("1.1.0").get("id"), id1 = (String) byVersion.get("1.0.0").get("id"), id2 = (String) byVersion.get("2.0.0").get("id");
            OoaException blocked = assertThrows(OoaException.class, () -> cr.customToolkits.delete(admin, id11, true, null));
            assertEquals("CR.CONFLICT", blocked.code());
            assertTrue(blocked.getMessage().contains("Fin/Pinned.flow.json"));
            OoaException ask = assertThrows(OoaException.class, () -> cr.customToolkits.delete(vera, id1, false, null));
            assertEquals("CR.FORBIDDEN", ask.code(), "deleting needs toolkits.manage");
            assertEquals("CR.CONFIRM", assertThrows(OoaException.class, () -> cr.customToolkits.delete(admin, id1, false, null)).code());
            List<Map<String, Object>> bulk = cr.customToolkits.deleteUnused(admin, List.of(id1, id2), null);
            assertEquals("kept", bulk.get(0).get("status"), "the default is never cleaned up");
            assertEquals("kept", bulk.get(1).get("status"), "the newest is never cleaned up");

            // K5: an administrator promotes 2.0.0; it stays the default after a restart
            cr.customToolkits.setDefault(admin, id2, null);
            PackageRegistry fresh = FirstPartyPackages.registry();
            new ControlRoom(db, data, fresh, null);
            assertEquals("2.0.0", fresh.defaultVersion("com.acme.k"));

            // K6: replacing the publisher's key needs confirming with both fingerprints; installed versions keep loading
            PackageSigning.PublisherKey newKey = PackageSigning.PublisherKey.generate("acme");
            OoaException confirm = assertThrows(OoaException.class, () -> cr.customToolkits.addPublisher(admin, "acme", ToolkitJar.encode(newKey.publicKey()), false, null));
            assertEquals("CR.CONFIRM", confirm.code());
            assertTrue(confirm.getMessage().contains(ToolkitJar.fingerprint(ToolkitJar.encode(newKey.publicKey()))));
            cr.customToolkits.addPublisher(admin, "acme", ToolkitJar.encode(newKey.publicKey()), true, null);
            PackageRegistry after = FirstPartyPackages.registry();
            new ControlRoom(db, data, after, null);
            assertEquals(List.of("1.0.0", "1.1.0", "2.0.0"), after.versions("com.acme.k"));
            assertTrue(cr.customToolkits.publishers(admin).get(0).get("fingerprint").toString().length() > 10);

            // a version that no longer loads on restart is in the audit trail (and raised as an alert)
            String sha2 = (String) db.one("SELECT sha256 FROM custom_toolkits WHERE version = '2.0.0'").get("sha256");
            Files.write(cr.repoFiles.store().resolve("toolkits").resolve(sha2 + ".jar"), new byte[]{1, 2, 3});
            PackageRegistry broken = FirstPartyPackages.registry();
            new ControlRoom(db, data, broken, null);
            assertEquals(List.of("1.0.0", "1.1.0"), broken.versions("com.acme.k"));
            assertNotNull(db.one("SELECT seq FROM audit WHERE action = 'toolkit.load' AND result = 'failed'"));
        } finally { db.close(); }
    }

    @Test
    void versionsInstalledBeforeTheNewFormatKeepLoadingMarkedForResigning() throws Exception {
        Path data = Files.createTempDirectory("ooa-k2b");
        Db db = Db.embedded(data);
        try {
            ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
            ControlRoom.User admin = RepositoryLifecycleTest.boot(cr);
            PackageSigning.PublisherKey acme = PackageSigning.PublisherKey.generate("acme");
            cr.customToolkits.addPublisher(admin, "acme", ToolkitJar.encode(acme.publicKey()), null);
            Path old = build(data, "0.9.0", "old", Map.of());
            signOldFormat(old, acme);
            byte[] bytes = Files.readAllBytes(old);
            String sha = ToolkitJar.sha256(bytes);
            Path stored = cr.repoFiles.store().resolve("toolkits").resolve(sha + ".jar");
            Files.createDirectories(stored.getParent());
            Files.write(stored, bytes);
            // as an earlier release left it (the upgrade marks existing rows as format 1)
            db.update("INSERT INTO custom_toolkits (id, toolkit_id, version, name, publisher, sha256, size_bytes, uploaded_by, uploaded, public_key, sig_format) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                "tk-old", "com.acme.k", "0.9.0", "Acme K", "acme", sha, bytes.length, "admin", ControlRoom.now(), ToolkitJar.encode(acme.publicKey()), 1);
            PackageRegistry reg = FirstPartyPackages.registry();
            ControlRoom again = new ControlRoom(db, data, reg, null);
            assertEquals(List.of("0.9.0"), reg.versions("com.acme.k"));
            assertEquals(true, again.customToolkits.list(admin).get(0).get("resign"));
            // the runner is told to accept the old format for this version only
            Map<String, Object> flow = Map.of("kind", "TaskBot", "id", "o", "name", "O", "steps", List.of(Map.of("id", "s1", "action", "com.acme.k/greet")));
            assertEquals(true, again.customToolkits.forJob(flow, Map.of()).get(0).get("legacy_signature"));
        } finally { db.close(); }
    }
}
