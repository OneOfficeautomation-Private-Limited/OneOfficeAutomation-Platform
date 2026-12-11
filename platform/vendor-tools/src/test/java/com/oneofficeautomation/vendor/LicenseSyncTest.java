package com.oneofficeautomation.vendor;

import com.oneofficeautomation.controlroom.License;
import com.oneofficeautomation.sdk.JsonLite;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;

import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@code ooa license sync} against a small stand-in for licenses.' signing bridge (API section 3.2), with test key
 * pairs only: the real vendor key is never read.
 */
class LicenseSyncTest {
    Path dir;
    Map<String, String> vendor;            // a test vendor key pair, standing in for the product's
    Path vendorKey, deviceKey;
    FakePortal portal;
    ByteArrayOutputStream out, err;

    @BeforeEach void setUp() throws Exception {
        dir = Files.createTempDirectory("ooa-license-sync");
        vendor = License.newKeyPair();
        vendorKey = dir.resolve("private.key");
        Files.writeString(vendorKey, vendor.get("private"));
        deviceKey = dir.resolve("keys").resolve("device.key");
        assertEquals(0, tool("").sync(Map.of("register", "true", "device", deviceKey.toString())));
        portal = new FakePortal(LicenseSync.devicePublic(License.privateKey(Files.readString(deviceKey))), License.publicKey(vendor.get("public")));
    }

    @AfterEach void tearDown() { portal.stop(); }

    LicenseSync tool(String input) {
        out = new ByteArrayOutputStream();
        err = new ByteArrayOutputStream();
        return new LicenseSync(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)), new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8), vendor.get("public"));
    }

    Map<String, String> opts(String... extra) {
        Map<String, String> o = new HashMap<>(Map.of("portal", portal.url(), "key", vendorKey.toString(), "device", deviceKey.toString()));
        for (String e : extra) o.put(e, "true");
        return o;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> terms(String id, String installId) {
        return (Map<String, Object>) JsonLite.parse("{\"id\":\"" + id + "\",\"customer\":\"Globex GmbH\",\"edition\":\"Enterprise\",\"issued\":\"2026-12-11\",\"expires\":\"2027-12-10\","
            + "\"grace_days\":14,\"seats\":{\"developer\":5,\"citizen_developer\":0,\"attended_runner\":2,\"unattended_runner\":3,\"nonproduction_runner\":1},"
            + "\"install_id\":\"" + installId + "\",\"notes\":\"\",\"features\":[]}");
    }

    @Test void registerMakesADeviceKeyAndNeverReplacesIt() throws Exception {
        String first = Files.readString(deviceKey);
        PublicKey pub = LicenseSync.devicePublic(License.privateKey(first));
        String spki = Base64.getEncoder().encodeToString(pub.getEncoded());
        // the public half printed by register is the one that verifies the device's signatures
        byte[] msg = "hello".getBytes(StandardCharsets.UTF_8);
        Signature v = Signature.getInstance("Ed25519");
        v.initVerify(License.publicKey(spki));
        v.update(msg);
        assertTrue(v.verify(Base64.getDecoder().decode(LicenseSync.sign(License.privateKey(first), msg))));
        assertEquals(16, LicenseSync.fingerprint(pub).length());
        assertTrue(LicenseSync.fingerprint(pub).matches("[0-9a-f]{16}"));

        assertEquals(0, tool("").sync(Map.of("register", "true", "device", deviceKey.toString())));
        assertEquals(first, Files.readString(deviceKey), "an existing device key is never replaced");
        String printed = out.toString(StandardCharsets.UTF_8);
        assertTrue(printed.contains("not replaced"), printed);
        assertTrue(printed.contains(spki) && printed.contains(LicenseSync.fingerprint(pub)) && printed.contains("Signing > Devices"), printed);
        assertFalse(printed.contains(first.trim()), "the private half is never printed");
    }

    @Test void syncSignsEveryApprovedRequestAndUploadsIt() throws Exception {
        portal.queue.add(item(31, terms("LIC-2026-0107", "")));
        portal.queue.add(item(32, terms("LIC-2026-0108", "OOA-ABCD-EFGH-JKLM-NPQR")));
        assertEquals(0, tool("y\ny\n").sync(opts()), err.toString(StandardCharsets.UTF_8));
        assertEquals(2, portal.uploads.size());
        for (int i = 0; i < 2; i++) {
            Map<String, Object> up = portal.uploads.get(i);
            License l = License.verify((String) up.get("file"), License.publicKey(vendor.get("public")));
            Map<String, Object> want = new LinkedHashMap<>(portal.queue.get(i).terms);
            assertNull(LicenseSync.differs(want, l.terms()), "the file carries exactly the queue's terms");
            assertEquals(want.get("id"), l.id());
        }
        assertEquals("OOA-ABCD-EFGH-JKLM-NPQR", License.verify((String) portal.uploads.get(1).get("file"), License.publicKey(vendor.get("public"))).installId());
        String printed = out.toString(StandardCharsets.UTF_8);
        assertTrue(printed.contains("Uploaded LIC-2026-0107, sha256 "), printed);
        assertTrue(printed.contains("unattended_runner") && printed.contains("Globex GmbH"), "every term is shown: " + printed);
        assertFalse(printed.contains(vendor.get("private")) || printed.contains(Files.readString(deviceKey).trim()), "no private key is printed");
    }

    @Test void noAnswerMeansNotSigned() {
        portal.queue.add(item(31, terms("LIC-2026-0107", "")));
        portal.queue.add(item(32, terms("LIC-2026-0108", "")));
        assertEquals(0, tool("n\n").sync(opts()));
        assertEquals(0, portal.uploads.size());
        assertTrue(out.toString(StandardCharsets.UTF_8).contains("0 uploaded, 2 not signed"));
    }

    @Test void yesSignsAllWithoutAsking() {
        portal.queue.add(item(31, terms("LIC-2026-0107", "")));
        portal.queue.add(item(32, terms("LIC-2026-0108", "")));
        assertEquals(0, tool("").sync(opts("yes")));
        assertEquals(2, portal.uploads.size());
    }

    @Test void dryRunUploadsNothing() {
        portal.queue.add(item(31, terms("LIC-2026-0107", "")));
        Map<String, String> o = opts("dry-run");
        o.remove("key");
        o.put("key", dir.resolve("missing.key").toString());   // the vendor key is not even read
        assertEquals(0, tool("y\n").sync(o), err.toString(StandardCharsets.UTF_8));
        assertEquals(0, portal.uploads.size());
        assertTrue(out.toString(StandardCharsets.UTF_8).contains("LIC-2026-0107"));
    }

    @Test void aRefusedUploadGivesANonZeroExit() {
        portal.queue.add(item(31, terms("LIC-2026-0107", "")));
        portal.uploadStatus = 422;
        assertNotEquals(0, tool("").sync(opts("yes")));
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("HTTP 422 terms_differ"), err.toString(StandardCharsets.UTF_8));
    }

    @Test void termsThatWouldChangeAreNotSigned() {
        Map<String, Object> t = terms("LIC-2026-0107", "");
        t.put("grace_days", 400);                       // the product caps grace days at 90
        portal.queue.add(item(31, t));
        Map<String, Object> u = terms("LIC-2026-0108", "");
        u.put("colour", "blue");                        // a term the product does not know
        portal.queue.add(item(32, u));
        assertEquals(2, tool("").sync(opts("yes")));
        assertEquals(0, portal.uploads.size());
        String e = err.toString(StandardCharsets.UTF_8);
        assertTrue(e.contains("grace_days") && e.contains("colour"), e);
    }

    @Test void aKeyThatIsNotTheProductsIsRefusedBeforeSigningIn() throws Exception {
        Files.writeString(vendorKey, License.newKeyPair().get("private"));
        portal.queue.add(item(31, terms("LIC-2026-0107", "")));
        assertEquals(1, tool("").sync(opts("yes")));
        assertEquals(0, portal.challenges);
    }

    @Test void anUnknownDeviceIsTold() throws Exception {
        Path other = dir.resolve("other.key");
        assertEquals(0, tool("").sync(Map.of("register", "true", "device", other.toString())));
        Map<String, String> o = opts("yes");
        o.put("device", other.toString());
        assertEquals(1, tool("").sync(o));
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("Signing > Devices"));
    }

    @Test void onlyHttpsExceptOnThisComputer() {
        Map<String, String> o = opts();
        o.put("portal", "http://licenses.example.com");
        assertEquals(1, tool("").sync(o));
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("https://"));
    }

    static QueueItem item(int id, Map<String, Object> terms) { return new QueueItem(id, terms); }

    record QueueItem(int id, Map<String, Object> terms) { }

    /** licenses.' signing bridge as API section 3.2 describes it. */
    static final class FakePortal {
        final HttpServer server;
        final PublicKey device, product;
        final String fingerprint;
        final Set<String> challengesOpen = new HashSet<>();
        final String token = UUID.randomUUID().toString();
        final List<QueueItem> queue = new CopyOnWriteArrayList<>();
        final List<Map<String, Object>> uploads = new CopyOnWriteArrayList<>();
        volatile int uploadStatus = 200, challenges = 0;

        FakePortal(PublicKey device, PublicKey product) throws IOException {
            this.device = device;
            this.product = product;
            this.fingerprint = LicenseSync.fingerprint(device);
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/signing/", this::handle);
            server.start();
        }

        String url() { return "http://127.0.0.1:" + server.getAddress().getPort() + "/"; }

        void stop() { server.stop(0); }

        @SuppressWarnings("unchecked")
        void handle(HttpExchange x) throws IOException {
            String path = x.getRequestURI().getPath();
            Map<String, Object> body = x.getRequestMethod().equals("POST")
                ? (Map<String, Object>) JsonLite.parse(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)) : Map.of();
            String auth = x.getRequestHeaders().getFirst("Authorization");
            boolean signedIn = ("Bearer " + token).equals(auth);
            try {
                switch (path) {
                    case "/api/signing/challenge" -> {
                        challenges++;
                        if (!fingerprint.equals(body.get("device"))) { send(x, 401, Map.of("error", "device", "detail", "unknown device")); return; }
                        byte[] r = new byte[32];
                        new SecureRandom().nextBytes(r);
                        String c = Base64.getEncoder().encodeToString(r);
                        challengesOpen.add(c);
                        send(x, 200, Map.of("challenge", c, "expires_in", 300));
                    }
                    case "/api/signing/token" -> {
                        String c = String.valueOf(body.get("challenge"));
                        Signature v = Signature.getInstance("Ed25519");
                        v.initVerify(device);
                        v.update(c.getBytes(StandardCharsets.UTF_8));
                        boolean ok = fingerprint.equals(body.get("device")) && challengesOpen.remove(c) && v.verify(Base64.getDecoder().decode(String.valueOf(body.get("signature"))));
                        if (!ok) { send(x, 401, Map.of("error", "signature", "detail", "bad challenge signature")); return; }
                        send(x, 200, Map.of("token", token, "expires_in", 1800));
                    }
                    case "/api/signing/queue" -> {
                        if (!signedIn) { send(x, 401, Map.of("error", "token")); return; }
                        List<Object> items = new ArrayList<>();
                        for (QueueItem q : queue) {
                            Map<String, Object> m = new LinkedHashMap<>();
                            m.put("queue_id", q.id()); m.put("request", "REQ-" + q.id()); m.put("terms", q.terms()); m.put("summary", q.terms().get("customer") + ", test");
                            items.add(m);
                        }
                        send(x, 200, Map.of("items", items));
                    }
                    case "/api/signing/upload" -> {
                        if (!signedIn) { send(x, 401, Map.of("error", "token")); return; }
                        if (uploadStatus != 200) { send(x, uploadStatus, Map.of("error", "terms_differ", "detail", "seats differ")); return; }
                        String file = String.valueOf(body.get("file"));
                        License l = License.verify(file, product);
                        uploads.add(body);
                        send(x, 200, Map.of("licence", l.id(), "sha256", LicenseSync.sha256(file.getBytes(StandardCharsets.UTF_8))));
                    }
                    default -> send(x, 404, Map.of("error", "not_found"));
                }
            } catch (Exception e) {
                send(x, 422, Map.of("error", "format", "detail", String.valueOf(e.getMessage())));
            }
        }

        static void send(HttpExchange x, int status, Map<String, Object> json) throws IOException {
            byte[] b = JsonLite.write(json).getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("Content-Type", "application/json");
            x.sendResponseHeaders(status, b.length);
            try (OutputStream o = x.getResponseBody()) { o.write(b); }
        }
    }
}
