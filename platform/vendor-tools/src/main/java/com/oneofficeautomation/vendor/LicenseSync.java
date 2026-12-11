package com.oneofficeautomation.vendor;

import com.oneofficeautomation.controlroom.License;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.spec.NamedParameterSpec;
import java.time.Duration;
import java.util.*;

/**
 * {@code ooa license sync}: the PC side of the signing bridge (docs/integration/partners-licences-api.md section 3.2,
 * plan section 6.3). The PC signs in to licenses. with its device key, downloads the approved requests, shows each
 * one, signs the agreed terms unchanged with the vendor key (the same {@link License#sign} that {@code license issue}
 * uses) and uploads the file. No password and no vendor key leaves the PC; the only key material ever printed is the
 * device key's public half.
 * <pre>
 * ooa license sync --register [--device FILE]
 * ooa license sync --portal URL [--key FILE] [--device FILE] [--yes] [--dry-run]
 * </pre>
 */
public final class LicenseSync {
    static final Path KEYS = Path.of(System.getProperty("user.home"), "OOA License Keys");
    static final Duration CONNECT = Duration.ofSeconds(15), CALL = Duration.ofSeconds(60);
    /** The terms a queue item may carry, as License.terms() writes them. */
    static final Set<String> TERM_KEYS = Set.of("id", "customer", "edition", "issued", "expires", "grace_days", "seats", "notes", "install_id", "features");

    private final BufferedReader in;
    private final PrintStream out, err;
    private final String expectedPublicKey;
    private final HttpClient http;

    /**
     * @param expectedPublicKey the public key the signed files must verify with (the product's
     *                          {@link License#VENDOR_PUBLIC_KEY}; tests give a test key)
     */
    LicenseSync(InputStream in, PrintStream out, PrintStream err, String expectedPublicKey) {
        this.in = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        this.out = out;
        this.err = err;
        this.expectedPublicKey = expectedPublicKey;
        this.http = HttpClient.newBuilder().connectTimeout(CONNECT).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /** From {@code ooa license sync}: the console, the product's public key. */
    static int run(Map<String, String> o) {
        return new LicenseSync(System.in, System.out, System.err, License.VENDOR_PUBLIC_KEY).sync(o);
    }

    int sync(Map<String, String> o) {
        try {
            if (o.containsKey("register")) return register(device(o));
            return pull(o);
        } catch (OoaException e) {
            err.println(e.getMessage());
            return 1;
        } catch (IOException e) {
            err.println("Cannot read or write a file: " + e.getMessage());
            return 1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            err.println("Stopped.");
            return 1;
        }
    }

    static Path device(Map<String, String> o) {
        return Path.of(o.getOrDefault("device", KEYS.resolve("device.key").toString()));
    }

    // ---------- register ----------

    /** Makes the device key pair once (never replaces a file) and prints its public half and fingerprint. */
    int register(Path file) throws IOException {
        if (Files.exists(file)) {
            out.println(file.toAbsolutePath() + " exists; it is not replaced (a new key would have to be added in licenses. again).");
            PublicKey pub = devicePublic(readPrivate(file));
            printPublic(pub);
            return 0;
        }
        if (file.toAbsolutePath().getParent() != null) Files.createDirectories(file.toAbsolutePath().getParent());
        Map<String, String> kp = License.newKeyPair();
        // CREATE_NEW: if another window made the file a moment ago, fail rather than replace it
        Files.writeString(file, kp.get("private") + System.lineSeparator(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        out.println("Made the device key " + file.toAbsolutePath() + " (keep it on this PC; it is not the vendor key).");
        printPublic(License.publicKey(kp.get("public")));
        return 0;
    }

    private void printPublic(PublicKey pub) {
        String spki = Base64.getEncoder().encodeToString(pub.getEncoded());
        out.println("Public key:  " + spki);
        out.println("Fingerprint: " + fingerprint(pub));
        out.println("Add this public key in licenses. under Signing > Devices; then run: ooa license sync --portal https://licenses.oneofficeautomation.com");
    }

    /** SHA-256 of the SPKI bytes, lower-case hex, first 16 characters (API section 3.2). */
    static String fingerprint(PublicKey pub) {
        return sha256(pub.getEncoded()).substring(0, 16);
    }

    static String sha256(byte[] b) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b)); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    static PrivateKey readPrivate(Path file) throws IOException {
        try { return License.privateKey(Files.readString(file)); }
        catch (OoaException e) { throw new OoaException("LICENSE.BAD_KEY", file.toAbsolutePath() + " is not an Ed25519 private key (PKCS#8, Base64)", "Give the right file with --device or --key."); }
    }

    /**
     * The public half of an Ed25519 private key. The PKCS#8 file holds only the 32-byte seed; the JDK has no public
     * call that derives the public key, so the key pair generator is given the seed as its "random" bytes, and the
     * result is checked to be the same private key.
     */
    static PublicKey devicePublic(PrivateKey key) {
        byte[] enc = key.getEncoded();
        byte[] seed = null;
        for (int i = 0; i + 4 + 32 <= enc.length; i++)   // OCTET STRING (34) { OCTET STRING (32) seed }
            if (enc[i] == 0x04 && enc[i + 1] == 0x22 && enc[i + 2] == 0x04 && enc[i + 3] == 0x20) { seed = Arrays.copyOfRange(enc, i + 4, i + 36); break; }
        if (seed == null) throw new OoaException("LICENSE.BAD_KEY", "Not an Ed25519 private key", "Give the right file with --device or --key.");
        byte[] s = seed;
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("Ed25519");
            g.initialize(NamedParameterSpec.ED25519, new SecureRandom() {
                @Override public void nextBytes(byte[] b) { System.arraycopy(s, 0, b, 0, Math.min(b.length, s.length)); }
            });
            KeyPair kp = g.generateKeyPair();
            if (!Arrays.equals(seedOf(kp.getPrivate().getEncoded()), s)) throw new GeneralSecurityException("seed mismatch");
            return kp.getPublic();
        } catch (GeneralSecurityException e) {
            throw new OoaException("LICENSE.KEY_FAILED", "Cannot read the public half of the key: " + e.getMessage(), "Make a new device key with ooa license sync --register --device NEWFILE.");
        }
    }

    private static byte[] seedOf(byte[] enc) {
        for (int i = 0; i + 36 <= enc.length; i++)
            if (enc[i] == 0x04 && enc[i + 1] == 0x22 && enc[i + 2] == 0x04 && enc[i + 3] == 0x20) return Arrays.copyOfRange(enc, i + 4, i + 36);
        return new byte[0];
    }

    // ---------- sync ----------

    int pull(Map<String, String> o) throws IOException, InterruptedException {
        String portal = o.get("portal");
        if (portal == null || portal.equals("true")) {
            err.println("Give --portal URL. Usage: ooa license sync --portal https://licenses.oneofficeautomation.com [--key FILE] [--device FILE] [--yes] [--dry-run]");
            return 1;
        }
        URI base;
        try { base = URI.create(portal.replaceAll("/+$", "")); } catch (IllegalArgumentException e) { err.println("Not an address: " + portal); return 1; }
        String host = base.getHost() == null ? "" : base.getHost();
        boolean local = host.equals("localhost") || host.equals("127.0.0.1");
        if (!"https".equals(base.getScheme()) && !("http".equals(base.getScheme()) && local)) {
            err.println("The portal address must start with https:// (http:// only for localhost or 127.0.0.1 when testing): " + portal);
            return 1;
        }
        boolean dry = o.containsKey("dry-run"), yes = o.containsKey("yes");

        Path deviceFile = device(o);
        if (!Files.exists(deviceFile)) {
            err.println("No device key at " + deviceFile.toAbsolutePath() + ". Run ooa license sync --register first and add its public key in licenses. under Signing > Devices.");
            return 1;
        }
        PrivateKey device = readPrivate(deviceFile);
        String fp = fingerprint(devicePublic(device));

        PrivateKey vendor = null;
        if (!dry) {
            Path keyFile = Path.of(o.getOrDefault("key", KEYS.resolve("private.key").toString()));
            if (!Files.exists(keyFile)) { err.println("No vendor key at " + keyFile.toAbsolutePath() + ". Give --key FILE."); return 1; }
            vendor = readPrivate(keyFile);
            if (!matches(vendor)) {
                err.println("The vendor key " + keyFile.toAbsolutePath() + " does not match the key built into the product; the portal would refuse every file. Use the key made with ooa license keygen for this product.");
                return 1;
            }
        }

        // 1-2: challenge, signed with the device key, for a token
        Reply ch = call(base, "POST", "/api/signing/challenge", null, Map.of("device", fp));
        if (!ch.ok()) { err.println((ch.status() == 0 ? "Cannot sign in: " : "The portal refused the challenge: ") + ch.error() + hint(ch.status())); return 1; }
        String challenge = String.valueOf(ch.json().get("challenge"));
        Map<String, Object> tokenBody = new LinkedHashMap<>();
        tokenBody.put("device", fp);
        tokenBody.put("challenge", challenge);
        tokenBody.put("signature", sign(device, challenge.getBytes(StandardCharsets.UTF_8)));
        Reply tk = call(base, "POST", "/api/signing/token", null, tokenBody);
        if (!tk.ok() || !(tk.json().get("token") instanceof String token)) { err.println("The portal did not sign this PC in: " + tk.error() + hint(tk.status())); return 1; }

        // 3: the approved requests
        Reply q = call(base, "GET", "/api/signing/queue", token, null);
        if (!q.ok()) { err.println("Cannot read the signing queue: " + q.error()); return 1; }
        List<?> items = q.json().get("items") instanceof List<?> l ? l : List.of();
        out.println("Signed in to " + base + " as device " + fp + ". " + items.size() + (items.size() == 1 ? " request is" : " requests are") + " waiting.");
        if (dry) out.println("Dry run: nothing is signed or uploaded.");

        int signed = 0, skipped = 0, failed = 0, n = 0;
        for (Object it : items) {
            n++;
            if (!(it instanceof Map<?, ?> raw)) { err.println("Item " + n + ": not an object; skipped."); failed++; continue; }
            @SuppressWarnings("unchecked") Map<String, Object> item = (Map<String, Object>) raw;
            Object queueId = item.get("queue_id");
            out.println();
            out.println("[" + n + "/" + items.size() + "] Queue " + queueId + ", request " + item.get("request") + ": " + item.get("summary"));
            if (!(item.get("terms") instanceof Map<?, ?> t)) { err.println("  No terms; skipped."); failed++; continue; }
            @SuppressWarnings("unchecked") Map<String, Object> terms = (Map<String, Object>) t;
            show(terms);
            License lic;
            String problem;
            try { lic = License.fromTerms(terms); problem = differs(terms, lic.terms()); }
            catch (OoaException e) { lic = null; problem = e.getMessage(); }
            if (problem != null) { err.println("  Cannot sign these terms unchanged (" + problem + "); not signed. Correct the request in licenses."); failed++; continue; }
            if (dry) continue;
            if (!yes && !ask("  Sign and upload " + lic.id() + "? [y/N] ")) { out.println("  Not signed."); skipped++; continue; }

            String file = lic.sign(vendor);
            License.verify(file, License.publicKey(expectedPublicKey));   // the file the portal will check
            Map<String, Object> up = new LinkedHashMap<>();
            up.put("queue_id", queueId);
            up.put("file", file);
            Reply r = call(base, "POST", "/api/signing/upload", token, up);
            if (r.ok()) {
                String sha = String.valueOf(r.json().get("sha256"));
                String mine = sha256(file.getBytes(StandardCharsets.UTF_8));
                out.println("  Uploaded " + r.json().get("licence") + ", sha256 " + sha + (sha.equalsIgnoreCase(mine) ? "" : " (this PC computed " + mine + ")"));
                signed++;
            } else {
                err.println("  Upload refused: " + r.error() + (r.status() == 409 ? " (already signed)" : ""));
                failed++;
            }
        }
        out.println();
        out.println(dry ? "Dry run done: " + items.size() + " shown." : "Done: " + signed + " uploaded, " + skipped + " not signed, " + failed + " failed.");
        return failed > 0 ? 2 : 0;
    }

    private static String hint(int status) {
        return status == 401 || status == 403 || status == 404 ? " (is this PC's public key added and switched on in licenses. under Signing > Devices?)" : "";
    }

    private boolean matches(PrivateKey vendor) {
        try { License.verify(probe().sign(vendor), License.publicKey(expectedPublicKey)); return true; }
        catch (OoaException e) { return false; }
    }

    private static License probe() {
        Map<String, Integer> seats = new LinkedHashMap<>();
        for (String type : License.TYPES) seats.put(type, 0);
        return new License("PROBE", "probe", "Enterprise", java.time.LocalDate.now(), java.time.LocalDate.now(), 0, seats, "");
    }

    private void show(Map<String, Object> terms) {
        for (Map.Entry<String, Object> e : terms.entrySet()) {
            if (e.getValue() instanceof Map<?, ?> m) {
                out.println("  " + e.getKey() + ":");
                for (Map.Entry<?, ?> s : m.entrySet()) out.println("    " + pad(String.valueOf(s.getKey())) + JsonLite.write(s.getValue()));
            } else out.println("  " + pad(e.getKey()) + JsonLite.write(e.getValue()));
        }
    }

    private static String pad(String k) { return String.format("%-22s", k + ":"); }

    private boolean ask(String q) throws IOException {
        out.print(q);
        out.flush();
        String line = in.readLine();
        return line != null && (line.trim().equalsIgnoreCase("y") || line.trim().equalsIgnoreCase("yes"));
    }

    /**
     * Null when the license the PC would sign carries exactly the queue's terms; otherwise what differs. Empty
     * notes, install id and features are the same as absent (License.terms() leaves them out).
     */
    static String differs(Map<String, Object> queue, Map<String, Object> signed) {
        for (String k : queue.keySet()) if (!TERM_KEYS.contains(k)) return "unknown term " + k;
        Map<String, Object> seats = queue.get("seats") instanceof Map<?, ?> m ? cast(m) : Map.of();
        for (String type : License.TYPES) if (!seats.containsKey(type)) return "seat type " + type + " missing";
        String a = JsonLite.canonical(trimmed(queue)), b = JsonLite.canonical(trimmed(signed));
        if (a.equals(b)) return null;
        Map<String, Object> ta = trimmed(queue), tb = trimmed(signed);
        Set<String> keys = new TreeSet<>(ta.keySet());
        keys.addAll(tb.keySet());
        for (String k : keys) if (!JsonLite.canonical(ta.get(k)).equals(JsonLite.canonical(tb.get(k)))) return "term " + k + " would change";
        return "the terms would change";
    }

    private static Map<String, Object> trimmed(Map<String, Object> t) {
        Map<String, Object> r = new LinkedHashMap<>(t);
        for (String k : List.of("notes", "install_id")) if ("".equals(r.get(k))) r.remove(k);
        if (r.get("features") instanceof List<?> l && l.isEmpty()) r.remove("features");
        return r;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Map<?, ?> m) { return (Map<String, Object>) m; }

    static String sign(PrivateKey key, byte[] data) {
        try {
            Signature s = Signature.getInstance("Ed25519");
            s.initSign(key);
            s.update(data);
            return Base64.getEncoder().encodeToString(s.sign());
        } catch (GeneralSecurityException e) {
            throw new OoaException("LICENSE.SIGN_FAILED", "Signing failed: " + e.getMessage(), "Check the device key file; it must be an Ed25519 private key.");
        }
    }

    // ---------- HTTP ----------

    record Reply(int status, Map<String, Object> json) {
        boolean ok() { return status == 200; }
        String error() {
            if (status == 0) return String.valueOf(json.get("detail"));
            Object code = json.get("error"), detail = json.get("detail");
            return "HTTP " + status + (code == null ? "" : " " + code) + (detail == null ? "" : ": " + detail);
        }
    }

    private Reply call(URI base, String method, String path, String token, Map<String, Object> body) throws InterruptedException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(CALL).header("Accept", "application/json");
        if (token != null) b.header("Authorization", "Bearer " + token);
        if (body != null) b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(JsonLite.write(body), StandardCharsets.UTF_8));
        else b.method(method, HttpRequest.BodyPublishers.noBody());
        HttpResponse<String> r;
        try { r = http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)); }
        catch (IOException e) { return new Reply(0, Map.of("detail", "cannot reach " + base + " (" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()) + ")")); }
        Map<String, Object> json;
        try { json = JsonLite.parse(r.body()) instanceof Map<?, ?> m ? cast(m) : Map.of(); }
        catch (RuntimeException e) { json = Map.of("detail", "the answer is not JSON"); }
        return new Reply(r.statusCode(), json);
    }
}
