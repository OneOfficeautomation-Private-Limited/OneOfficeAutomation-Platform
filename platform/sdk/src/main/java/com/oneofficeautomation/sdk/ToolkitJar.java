package com.oneofficeautomation.sdk;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.*;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * A custom toolkit packed as a jar (K6). The jar holds the toolkit's classes and META-INF/ooa-toolkit.json, which names the
 * toolkit class and carries the publisher's Ed25519 signature. The jar is loaded in a class loader of its own, so versions
 * of the same toolkit sit side by side.
 * <p>
 * Signature format 2 (Manage review K1/K2, 22 Dec 2026): the signed digest covers the toolkit class name and every entry of
 * the jar (each entry's name and SHA-256, in name order), so no helper class, resource or service file can be swapped after
 * signing. It is checked over the raw jar before any class is loaded, and the toolkit class is then loaded without running
 * its static code; its code first runs when the registry makes the toolkit, after the registry's own checks. A jar whose
 * toolkit class is missing, or with two entries of one name, is refused. Format 1 (the manifest and the toolkit class only)
 * is read only when the caller allows it: One CommandCenter allows it for versions installed before format 2 (it checks
 * their stored jar hash) and marks them "re-sign recommended"; new uploads need format 2.
 */
public final class ToolkitJar {
    private ToolkitJar() {}

    public static final String ENTRY = "META-INF/ooa-toolkit.json";
    /** The signature format sign writes. */
    public static final int FORMAT = 2;

    /**
     * A toolkit class read from its jar, with the signature the jar carries; install it with PackageRegistry.installJar.
     * format is the signature format (1 or 2); jarChecked says the format 2 digest was checked over the raw jar.
     */
    public record Loaded(Class<?> cls, PackageSigning.Signature signature, String sha256, int format, boolean jarChecked) {
        /** Closes the jar's class loader: for a toolkit that is not kept (refused, or that version already installed). */
        public void discard() { close(cls.getClassLoader()); }
    }

    static void close(ClassLoader l) {
        if (l instanceof URLClassLoader u) try { u.close(); } catch (IOException ignored) { /* nothing more to free */ }
    }

    public static String sha256(byte[] b) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b)); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    /** The descriptor in the jar (class, publisher, digest, signature), or an error saying the jar is not a signed toolkit. */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> descriptor(byte[] jar) {
        try (ZipInputStream in = new ZipInputStream(new java.io.ByteArrayInputStream(jar))) {
            for (ZipEntry e; (e = in.getNextEntry()) != null; )
                if (e.getName().equals(ENTRY)) return (Map<String, Object>) JsonLite.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            throw new OoaException("PKG.BAD_JAR", "The file is not a toolkit jar: " + e.getMessage(), "Build the toolkit with the OOA SDK and sign it with ooa toolkit sign.");
        }
        throw new OoaException("PKG.UNSIGNED", "The jar has no " + ENTRY, "Sign it first: ooa toolkit sign --jar <file> --class <toolkit class> --key <private key file>.");
    }

    /** The signature format a descriptor names (1 when it names none, 0 when it cannot be read). */
    public static int format(Map<String, Object> d) {
        Object f = d.get("format");
        if (f == null) return 1;
        if (f instanceof Number n) return n.intValue();
        try { return (int) Double.parseDouble(String.valueOf(f).trim()); } catch (NumberFormatException e) { return 0; }
    }

    /** The entries of a jar (name to bytes) as a class loader reads them (the central directory); two entries of one name are refused. */
    static Map<String, byte[]> entries(Path jarFile) {
        Map<String, byte[]> out = new TreeMap<>();
        try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(jarFile.toFile())) {
            for (Enumeration<? extends ZipEntry> en = z.entries(); en.hasMoreElements(); ) {
                ZipEntry e = en.nextElement();
                byte[] b;
                try (java.io.InputStream in = z.getInputStream(e)) { b = in.readAllBytes(); }
                if (out.put(e.getName(), b) != null)
                    throw new OoaException("PKG.BAD_JAR", "The jar has two entries named " + e.getName(), "Build the jar again; a toolkit jar has one entry per name.");
            }
        } catch (IOException e) {
            throw new OoaException("PKG.BAD_JAR", "The file is not a toolkit jar: " + e, "Build the toolkit with the OOA SDK and sign it with ooa toolkit sign.");
        }
        return out;
    }

    /** The format 2 digest: the toolkit class name and every entry but the descriptor (name and SHA-256), in name order. */
    static String jarDigest(Map<String, byte[]> entries, String className) {
        String main = className.replace('.', '/') + ".class";
        if (!entries.containsKey(main))
            throw new OoaException("PKG.BAD_JAR", "The class " + className + " is not in the jar", "Pack the toolkit classes into the jar and name the toolkit class exactly.");
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(("ooa-toolkit-jar/2\nclass:" + className + "\n").getBytes(StandardCharsets.UTF_8));
            for (Map.Entry<String, byte[]> e : new TreeMap<>(entries).entrySet()) {
                if (e.getKey().equals(ENTRY)) continue;
                md.update((e.getKey() + "\u0000" + sha256(e.getValue()) + "\n").getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    /** Loads the toolkit class with no key check (the format 2 digest is still checked; format 1 allowed): for inspecting a jar. */
    public static Loaded load(Path jarFile, ClassLoader parent) { return load(jarFile, parent, null, true); }

    /**
     * Checks the jar and loads its toolkit class in a class loader of its own (the SDK comes from the parent), running none of
     * its code. With a key the signature is checked too; for format 2 over the raw jar before any class is loaded. Format 1
     * jars are refused unless allowLegacy. On any failure the class loader is closed.
     */
    @SuppressWarnings("unchecked")
    public static Loaded load(Path jarFile, ClassLoader parent, PublicKey key, boolean allowLegacy) {
        byte[] bytes;
        try { bytes = Files.readAllBytes(jarFile); } catch (IOException e) { throw new OoaException("PKG.BAD_JAR", "Cannot read " + jarFile + ": " + e.getMessage(), "Check that the file is the toolkit's jar as its publisher made it."); }
        Map<String, byte[]> entries = entries(jarFile);
        byte[] desc = entries.get(ENTRY);
        if (desc == null) throw new OoaException("PKG.UNSIGNED", "The jar has no " + ENTRY, "Sign it first: ooa toolkit sign --jar <file> --class <toolkit class> --key <private key file>.");
        Map<String, Object> d;
        try { d = (Map<String, Object>) JsonLite.parse(new String(desc, StandardCharsets.UTF_8)); }
        catch (RuntimeException e) { throw new OoaException("PKG.BAD_JAR", "The jar's " + ENTRY + " cannot be read: " + e.getMessage(), "Sign the jar again with ooa toolkit sign."); }
        String cls = String.valueOf(d.get("class"));
        PackageSigning.Signature sig = d.get("signature") == null ? null
            : new PackageSigning.Signature(String.valueOf(d.get("publisher")), String.valueOf(d.get("digest")), String.valueOf(d.get("signature")));
        int format = format(d);
        if (format != 1 && format != FORMAT)
            throw new OoaException("PKG.BAD_JAR", "The jar's signature format " + d.get("format") + " is not known here", "Sign the jar with the SDK of this release (ooa toolkit sign), or upgrade One CommandCenter.");
        boolean jarChecked = false;
        if (format == FORMAT) {
            if (sig == null) throw new OoaException("PKG.UNSIGNED", "The jar is not signed", "Sign it first: ooa toolkit sign --jar <file> --class <toolkit class> --key <private key file>.");
            if (!jarDigest(entries, cls).equals(sig.digest()))
                throw new OoaException("PKG.TAMPERED", "The jar was changed after it was signed", "Get the toolkit again from its publisher; a jar may not be changed after signing.");
            if (key != null && !PackageSigning.verify(sig.digest(), sig.signature(), key))
                throw new OoaException("PKG.BAD_SIGNATURE", "The jar's signature does not match the publisher's key", "Get the toolkit again from its publisher, or check that the trusted key is the publisher's.");
            jarChecked = true;
        } else if (!allowLegacy && sig != null) {
            throw new OoaException("PKG.OLD_SIGNATURE", "The jar is signed in the old format, which covers only the toolkit class",
                "Sign it again with this release's SDK (ooa toolkit sign); the new format covers every file in the jar.");
        }
        URLClassLoader loader = null;
        try {
            loader = new URLClassLoader("ooa-toolkit-" + sha256(bytes).substring(0, 12), new URL[]{jarFile.toUri().toURL()}, parent);
            Class<?> c = Class.forName(cls, false, loader);
            if (c.getClassLoader() != loader) throw new OoaException("PKG.BAD_JAR", "The class " + cls + " is not in the jar", "Pack the toolkit classes into the jar.");
            if (format == 1 && sig != null && key != null) {
                if (!PackageSigning.digest(c).equals(sig.digest()))
                    throw new OoaException("PKG.TAMPERED", "The toolkit class was changed after it was signed", "Get the toolkit again from its publisher.");
                if (!PackageSigning.verify(sig.digest(), sig.signature(), key))
                    throw new OoaException("PKG.BAD_SIGNATURE", "The jar's signature does not match the publisher's key", "Get the toolkit again from its publisher, or check that the trusted key is the publisher's.");
            }
            return new Loaded(c, sig, sha256(bytes), format, jarChecked);
        } catch (OoaException e) {
            close(loader);
            throw e;
        } catch (ClassNotFoundException | LinkageError | IOException | RuntimeException e) {
            close(loader);
            throw new OoaException("PKG.BAD_JAR", "Cannot load " + cls + " from the jar: " + e, "Check the class name and that the jar has everything the toolkit needs.");
        }
    }

    /**
     * Signs the jar with the publisher's key (format 2: every entry) and writes the signed jar to out (the jar itself when out
     * is null). The toolkit class must be in the jar; it is read without running its code.
     */
    public static PackageSigning.Signature sign(Path jarFile, String className, PackageSigning.PublisherKey key, Path out) throws IOException {
        if (className == null || className.isBlank())
            throw new OoaException("PKG.BAD_JAR", "Give the toolkit class", "Add --class with the toolkit class name, e.g. com.acme.billing.BillingToolkit.");
        Map<String, byte[]> entries = entries(jarFile);
        entries.remove(ENTRY);
        String digest = jarDigest(entries, className);
        try (URLClassLoader loader = new URLClassLoader(new URL[]{jarFile.toUri().toURL()}, ToolkitJar.class.getClassLoader())) {
            PackageIntrospector.inspect(Class.forName(className, false, loader));   // a toolkit class with a valid id and version
        } catch (ClassNotFoundException | LinkageError e) {
            throw new OoaException("PKG.BAD_JAR", "The class " + className + " cannot be read from the jar: " + e, "Check the class name and that the jar has everything the toolkit needs.");
        }
        String signature;
        try {
            java.security.Signature s = java.security.Signature.getInstance("Ed25519");
            s.initSign(key.privateKey());
            s.update(digest.getBytes(StandardCharsets.UTF_8));
            signature = Base64.getEncoder().encodeToString(s.sign());
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
        PackageSigning.Signature sig = new PackageSigning.Signature(key.publisher(), digest, signature);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("class", className);
        d.put("format", FORMAT);
        d.putAll(sig.toMap());
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        try (ZipOutputStream zo = new ZipOutputStream(buf)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                zo.putNextEntry(new ZipEntry(e.getKey()));
                zo.write(e.getValue());
                zo.closeEntry();
            }
            zo.putNextEntry(new ZipEntry(ENTRY));
            zo.write(JsonLite.write(d).getBytes(StandardCharsets.UTF_8));
            zo.closeEntry();
        }
        Files.write(out == null ? jarFile : out, buf.toByteArray());
        return sig;
    }

    /** The SHA-256 fingerprint of a publisher key (Base64 X.509), in groups of four hex digits, as admins compare it. */
    public static String fingerprint(String b64) {
        String h = sha256(Base64.getDecoder().decode(b64.trim()));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 32; i += 4) { if (i > 0) sb.append(':'); sb.append(h, i, i + 4); }
        return sb.toString().toUpperCase(Locale.ROOT);
    }

    /** A publisher's public key as Base64 (X.509), the form One CommandCenter's trusted publishers take. */
    public static String encode(PublicKey key) { return Base64.getEncoder().encodeToString(key.getEncoded()); }

    public static PublicKey publicKey(String b64) {
        try { return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(b64.trim()))); }
        catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new OoaException("PKG.BAD_KEY", "Not an Ed25519 public key", "Paste the public key file ooa toolkit keygen wrote (one Base64 line).");
        }
    }

    /** Writes a new publisher key pair: name.key (private, keep it safe) and name.pub (give it to One CommandCenter admins). */
    public static PackageSigning.PublisherKey keygen(String publisher, Path dir) throws IOException {
        PackageSigning.PublisherKey k = PackageSigning.PublisherKey.generate(publisher);
        Files.createDirectories(dir);
        Path priv = dir.resolve(publisher + ".key");
        if (Files.exists(priv)) throw new OoaException("PKG.KEY_EXISTS", priv + " already exists", "Keep the key you have; a new key means admins must trust it again.");
        Files.writeString(priv, publisher + "\n" + Base64.getEncoder().encodeToString(k.privateKey().getEncoded()) + "\n" + encode(k.publicKey()) + "\n");
        Files.writeString(dir.resolve(publisher + ".pub"), encode(k.publicKey()) + "\n");
        return k;
    }

    /** Reads a key file keygen wrote. */
    public static PackageSigning.PublisherKey readKey(Path file) throws IOException {
        List<String> l = Files.readAllLines(file).stream().map(String::trim).filter(s -> !s.isEmpty()).toList();
        if (l.size() < 3) throw new OoaException("PKG.BAD_KEY", file + " is not a publisher key file", "Use the publisher's key file as ooa toolkit key made it.");
        try {
            PrivateKey pk = KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(l.get(1))));
            return new PackageSigning.PublisherKey(l.get(0), pk, publicKey(l.get(2)));
        } catch (GeneralSecurityException | IllegalArgumentException e) { throw new OoaException("PKG.BAD_KEY", file + " is not a publisher key file", "Use the publisher's key file as ooa toolkit key made it."); }
    }
}
