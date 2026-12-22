package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.vault.KeySources;
import com.oneofficeautomation.sdk.OoaException;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Base64;

/**
 * Credential encryption with AES-256-GCM. The master key comes from OOA_MASTER_KEY (Base64, 32 bytes) or a key file
 * created on first start in the data folder. Each value is bound to its locker/credential/attribute name (GCM
 * associated data), so an encrypted value cannot be moved to another credential.
 */
public final class Vault {
    private volatile SecretKeySpec key;
    public final String keySource;
    /** The key file, or null when the key comes from OOA_MASTER_KEY. */
    public final Path keyFile;

    private Vault(SecretKeySpec key, String keySource, Path keyFile) { this.key = key; this.keySource = keySource; this.keyFile = keyFile; }

    /** A vault with a given key: a SaaS tenant's own key, kept encrypted in the region's tenant catalog. */
    public static Vault ofKey(byte[] raw, String source) {
        if (raw.length != 32) throw new OoaException("CR.VAULT_KEY", "The vault master key must be 32 bytes", "Check the vault key source in Manage > Settings > Security; the key must be the same one the vault was made with.");
        return new Vault(new SecretKeySpec(raw.clone(), "AES"), source, null);
    }

    /** A vault with a new random key (for rotating the master key). */
    public static Vault fresh() {
        byte[] k = new byte[32];
        Security.RANDOM.nextBytes(k);
        return new Vault(new SecretKeySpec(k, "AES"), "new key", null);
    }

    public String keyBase64() { return Base64.getEncoder().encodeToString(key.getEncoded()); }

    /** A short fingerprint of the key (SHA-256 of the key, first 12 hex digits), to tell keys apart without showing them. */
    public String fingerprint() { return Security.sha256(keyBase64()).substring(0, 12); }

    /** Switches to another vault's key (after every value was re-encrypted with it). */
    public synchronized void adopt(Vault next) { this.key = next.key; }

    /**
     * Manage review V3: encrypt-and-store takes this lock shared ({@link #sealing}); a key rotation takes it alone
     * ({@link #exclusive}), so no value encrypted with the old key is stored after the rotation re-encrypted the table.
     * Writers that hold the vault's monitor (synchronized (vault)) are kept out too: the rotation holds both.
     */
    private final java.util.concurrent.locks.ReentrantReadWriteLock sealLock = new java.util.concurrent.locks.ReentrantReadWriteLock();

    /** Encrypts and stores (the work) while no key rotation runs. */
    public <T> T sealing(java.util.function.Supplier<T> work) {
        sealLock.readLock().lock();
        try { return work.get(); } finally { sealLock.readLock().unlock(); }
    }

    public void sealing(Runnable work) { sealing(() -> { work.run(); return null; }); }

    /** The shared lock as a try-with-resources block, for an encrypt and a store a few statements apart. */
    public interface Held extends AutoCloseable { @Override void close(); }

    public Held hold() {
        sealLock.readLock().lock();
        return () -> sealLock.readLock().unlock();
    }

    /** Runs the work (a key rotation) with no encrypt-and-store in progress: the lock first, then the vault's monitor. */
    public <T> T exclusive(java.util.function.Supplier<T> work) {
        sealLock.writeLock().lock();
        try { synchronized (this) { return work.get(); } } finally { sealLock.writeLock().unlock(); }
    }

    public Vault(Path dataDir) {
        String env = System.getenv("OOA_MASTER_KEY"), external = KeySources.env.apply("OOA_MASTER_KEY_SOURCE");
        byte[] raw;
        if (env != null && !env.isBlank()) { raw = Base64.getDecoder().decode(env.trim()); keySource = "environment variable OOA_MASTER_KEY"; keyFile = null; }
        else if (external != null && !external.isBlank()) {
            // kept in a key store outside One CommandCenter (Azure Key Vault, AWS, Google) or typed in at start (S7)
            raw = KeySources.fetch(external);
            keySource = KeySources.describe(external);
            keyFile = null;
        }
        else {
            Path f = dataDir.resolve("master.key");
            keyFile = f;
            try {
                if (!Files.exists(f)) {
                    byte[] k = new byte[32];
                    Security.RANDOM.nextBytes(k);
                    Files.writeString(f, Base64.getEncoder().encodeToString(k));
                    try { Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("rw-------")); } catch (UnsupportedOperationException ignored) { }
                }
                raw = Base64.getDecoder().decode(Files.readString(f).trim());
            } catch (IOException e) { throw new OoaException("CR.VAULT_KEY", "Cannot read or create the vault key: " + e.getMessage(), "Check that the service account may read and write the vault key file in the data folder."); }
            keySource = "key file " + f + " (set OOA_MASTER_KEY in production and keep the key outside the data folder)";
        }
        if (raw.length != 32) throw new OoaException("CR.VAULT_KEY", "The vault master key must be 32 bytes (Base64)", "Check the vault key source in Manage > Settings > Security; the key must be the same one the vault was made with.");
        key = new SecretKeySpec(raw, "AES");
    }

    public synchronized String encrypt(String plain, String boundTo) {
        try {
            byte[] iv = new byte[12];
            Security.RANDOM.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            c.updateAAD(boundTo.getBytes(StandardCharsets.UTF_8));
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return "v1:" + Base64.getEncoder().encodeToString(iv) + ":" + Base64.getEncoder().encodeToString(ct);
        } catch (Exception e) { throw new OoaException("CR.VAULT_ERROR", "Encryption failed", "Check the vault key source in Manage > Settings > Security; the key must be the same one the vault was made with."); }
    }

    public synchronized String decrypt(String stored, String boundTo) {
        try {
            String[] p = stored.split(":");
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, Base64.getDecoder().decode(p[1])));
            c.updateAAD(boundTo.getBytes(StandardCharsets.UTF_8));
            return new String(c.doFinal(Base64.getDecoder().decode(p[2])), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new OoaException("CR.VAULT_TAMPERED", "A stored credential could not be decrypted (wrong master key or modified data)", "Check OOA_MASTER_KEY is the key the vault was created with.");
        }
    }

}
