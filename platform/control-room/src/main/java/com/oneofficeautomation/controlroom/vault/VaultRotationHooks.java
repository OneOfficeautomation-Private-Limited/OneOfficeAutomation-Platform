package com.oneofficeautomation.controlroom.vault;

import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.Vault;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Manage review V3: what else a master-key rotation must encrypt again, registered by the modules that keep secrets of
 * their own (the kernel never names a module). A hook may re-encrypt database rows inside the rotation's transaction and
 * may name configuration files whose {@code enc:} values are bound to a prefix plus the key name (as DbConfig binds
 * them); those files are prepared beside the originals before the database commits and swapped in afterwards.
 * Registration is by name, so a module started twice (tests, tenants) is registered once.
 */
public final class VaultRotationHooks {
    private VaultRotationHooks() { }

    /** A properties file with enc: values, each bound to prefix + key name. */
    public record ConfigFile(Path file, String prefix) { }

    public interface Hook {
        /** Re-encrypts the module's own rows with next (called inside the rotation's transaction); returns how many. */
        default int inTransaction(Db db, Vault current, Vault next) { return 0; }

        /** The module's configuration files under the data folder that hold enc: values. */
        default List<ConfigFile> configFiles(Path dataDir) { return List.of(); }
    }

    private static final Map<String, Hook> HOOKS = new LinkedHashMap<>();

    public static synchronized void register(String name, Hook hook) { HOOKS.put(name, hook); }

    public static synchronized void unregister(String name) { HOOKS.remove(name); }

    public static synchronized List<Hook> all() { return new ArrayList<>(HOOKS.values()); }
}
