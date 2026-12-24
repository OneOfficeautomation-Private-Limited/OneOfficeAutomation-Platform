package com.oneofficeautomation.controlroom.repository;

import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.sdk.OoaException;
import com.oneofficeautomation.sdk.PackageRegistry;
import com.oneofficeautomation.sdk.PackageSigning;
import com.oneofficeautomation.sdk.ToolkitJar;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static com.oneofficeautomation.controlroom.ControlRoom.*;

/**
 * Custom toolkits (K6): jars a customer's developers build with the SDK and sign with their publisher key. Admins trust
 * publishers by their public key; an upload is checked (signature, digest, id and version) and loaded in a class loader of
 * its own, so several versions of a toolkit are installed side by side and agents pick one by their version range. The jar
 * is kept with the repository files (the shared folder in a cluster) and sent with each run that uses it; the runner checks
 * the hash and the signature again before loading it.
 * <p>
 * Manage review (22 Dec 2026):
 * K1/K2 the signature covers every file in the jar and is checked over the raw jar before any of its code is loaded (upload,
 * restart and runner); jars signed in the old format are refused on upload, and versions installed before keep loading
 * (their stored jar hash is checked) marked "re-sign recommended".
 * K4 a version is not deleted while agents (latest or live version) resolve to it and no other version would serve them;
 * agents that would move to another version are listed and the delete needs confirming.
 * K5 a new upload does not become the default; an administrator sets the default, and is warned on a major version jump.
 * K6 each version keeps the publisher key it was checked with, so replacing a publisher's key (confirmed with both
 * fingerprints) never breaks installed versions; a version that fails to load on restart raises an alert.
 * K8 each version says how many agents resolve to it; unused versions (never the default or the newest) are deleted in bulk.
 */
public final class CustomToolkits {
    public static final int MAX_BYTES = 10 * 1024 * 1024;
    private final ControlRoom cr;
    private final Db db;
    private final PackageRegistry registry;
    /** Toolkit ids that come with the product; a custom toolkit may not take one. */
    private final Set<String> firstParty = new HashSet<>();

    public CustomToolkits(ControlRoom cr, PackageRegistry registry) {
        this.cr = cr; this.db = cr.db; this.registry = registry;
        for (Map<String, Object> m : registry.allManifests()) firstParty.add(String.valueOf(m.get("id")));
    }

    private Path file(String sha) { return cr.repoFiles.store().resolve("toolkits").resolve(sha + ".jar"); }

    // ---------- trusted publishers ----------

    public List<Map<String, Object>> publishers(User by) {
        cr.require(by, "toolkits.manage", "manage toolkits");
        Map<String, Integer> versions = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT publisher, COUNT(*) AS n FROM custom_toolkits GROUP BY publisher"))
            versions.put((String) r.get("publisher"), ((Number) r.get("n")).intValue());
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT publisher, public_key, added_by, added FROM toolkit_publishers ORDER BY publisher")) {
            Map<String, Object> m = new LinkedHashMap<>(r);
            m.put("fingerprint", fingerprint((String) r.get("public_key")));
            m.put("versions", versions.getOrDefault((String) r.get("publisher"), 0));
            out.add(m);
        }
        return out;
    }

    static String fingerprint(String key) {
        try { return ToolkitJar.fingerprint(key); } catch (RuntimeException e) { return ""; }
    }

    public void addPublisher(User by, String publisher, String publicKey, String ip) { addPublisher(by, publisher, publicKey, false, ip); }

    /**
     * Trusts a publisher's key. A different key already trusted under that name is replaced only when replace is set (the
     * console asks first, showing both fingerprints); installed versions keep the key they were checked with (K6).
     */
    public void addPublisher(User by, String publisher, String publicKey, boolean replace, String ip) {
        cr.require(by, "toolkits.manage", "manage toolkits");
        String p = publisher == null ? "" : publisher.trim();
        if (!p.matches("^[A-Za-z0-9][A-Za-z0-9 ._-]{0,79}$")) throw new OoaException("CR.BAD_INPUT", "Give the publisher's name (letters, digits, space . _ -)");
        if (p.equalsIgnoreCase("oneofficeautomation")) throw new OoaException("CR.BAD_INPUT", "That publisher name is reserved for the product's own toolkits");
        String key = ToolkitJar.encode(ToolkitJar.publicKey(publicKey == null ? "" : publicKey));
        Map<String, Object> was = db.one("SELECT public_key FROM toolkit_publishers WHERE publisher = ?", p);
        if (was != null && key.equals(was.get("public_key"))) return;
        if (was != null && !replace)
            throw new OoaException("CR.CONFIRM", p + " is trusted here with another key (fingerprint " + fingerprint((String) was.get("public_key"))
                + "); the new key's fingerprint is " + fingerprint(key),
                "Compare the new fingerprint with the publisher's, then confirm replacing the key. Installed versions keep the key they were checked with.");
        if (was != null) db.update("UPDATE toolkit_publishers SET public_key = ?, added_by = ?, added = ? WHERE publisher = ?", key, by.username(), now(), p);
        else db.update("INSERT INTO toolkit_publishers (publisher, public_key, added_by, added) VALUES (?,?,?,?)", p, key, by.username(), now());
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("fingerprint", fingerprint(key));
        if (was != null) details.put("replaced_fingerprint", fingerprint((String) was.get("public_key")));
        cr.audit.record(by.username(), was != null ? "toolkit.publisher.replace_key" : "toolkit.publisher.trust", "publisher", p, details, "ok", ip);
    }

    public void removePublisher(User by, String publisher, String ip) {
        cr.require(by, "toolkits.manage", "manage toolkits");
        Number n = (Number) db.one("SELECT COUNT(*) AS n FROM custom_toolkits WHERE publisher = ?", publisher).get("n");
        if (n.intValue() > 0) throw new OoaException("CR.CONFLICT", publisher + " has " + n + " toolkit version(s) here", "Delete them first; toolkits stay trusted while they are installed.");
        if (db.update("DELETE FROM toolkit_publishers WHERE publisher = ?", publisher) == 0) throw notFound("Publisher");
        cr.audit.record(by.username(), "toolkit.publisher.remove", "publisher", publisher, null, "ok", ip);
    }

    private PackageSigning.PublisherKey keyOf(String publisher) {
        Map<String, Object> r = db.one("SELECT public_key FROM toolkit_publishers WHERE publisher = ?", publisher);
        if (r == null) throw new OoaException("PKG.UNTRUSTED", "The publisher '" + publisher + "' is not trusted here", "Add the publisher's public key in Toolkits > Publishers first.");
        return new PackageSigning.PublisherKey(publisher, null, ToolkitJar.publicKey((String) r.get("public_key")));
    }

    // ---------- toolkit versions ----------

    /**
     * Every custom toolkit version with whether it is the default, the newest, how many agents resolve to it (K8) and whether
     * it is signed in the old format (re-sign recommended).
     */
    public List<Map<String, Object>> list(User by) {
        cr.require(by, "repo.view", "view toolkits");
        List<ToolkitUsage.Use> uses = new ToolkitUsage(cr).all();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT id, toolkit_id, version, name, publisher, sha256, size_bytes, uploaded_by, uploaded, sig_format FROM custom_toolkits ORDER BY toolkit_id, uploaded")) {
            String pid = (String) r.get("toolkit_id"), ver = (String) r.get("version");
            List<String> installed = registry.versions(pid);
            String def = registry.defaultVersion(pid);
            Set<String> agents = new HashSet<>();
            for (ToolkitUsage.Use u : uses) {
                if (!u.toolkit().equals(pid)) continue;
                try { if (ver.equals(PackageRegistry.resolveAmong(installed, def, u.range()))) agents.add(u.path()); } catch (OoaException ignored) { /* a range we cannot read */ }
            }
            Map<String, Object> m = new LinkedHashMap<>(r);
            m.remove("sig_format");
            m.put("is_default", ver.equals(def));
            m.put("newest", !installed.isEmpty() && ver.equals(installed.get(installed.size() - 1)));
            m.put("loaded", installed.contains(ver));
            m.put("used_by", agents.size());
            m.put("resign", r.get("sig_format") == null || ((Number) r.get("sig_format")).intValue() < ToolkitJar.FORMAT);
            out.add(m);
        }
        return out;
    }

    /** Whether a toolkit id is a custom one (some version uploaded here). */
    public boolean isCustom(String pid) { return db.one("SELECT id FROM custom_toolkits WHERE toolkit_id = ?", pid) != null; }

    public Map<String, Object> upload(User by, byte[] jar, String ip) {
        cr.require(by, "toolkits.manage", "manage toolkits");
        // loading a toolkit runs its code in the server, which SaaS tenants share
        if (cr.tenant != null) throw ControlRoom.notInSaas("Uploading custom toolkits");
        if (jar == null || jar.length == 0) throw new OoaException("CR.BAD_INPUT", "Send the toolkit's jar file");
        if (jar.length > MAX_BYTES) throw new OoaException("CR.TOO_LARGE", "Toolkit jars are at most 10 MB", "Keep a toolkit jar under 10 MB; leave libraries out that One CommandCenter already has.");
        String sha = ToolkitJar.sha256(jar);
        Map<String, Object> d = ToolkitJar.descriptor(jar);
        PackageSigning.PublisherKey key = keyOf(String.valueOf(d.get("publisher")));
        Path f = file(sha);
        try {
            Files.createDirectories(f.getParent());
            if (!Files.exists(f)) Files.write(f, jar);
        } catch (IOException e) { throw new OoaException("CR.STORAGE", "Cannot keep the jar: " + e.getMessage(), "Check that the server's data folder has space and that the service account may write there."); }
        PackageRegistry.LoadedPackage lp;
        String kept;
        try {
            ToolkitJar.Loaded l = check(f, key, false);
            var meta = com.oneofficeautomation.sdk.PackageIntrospector.inspect(l.cls()).meta();
            Map<String, Object> same = db.one("SELECT id, sha256 FROM custom_toolkits WHERE toolkit_id = ? AND version = ?", meta.id(), meta.version());
            if (same != null) {
                l.discard();
                if (same.get("sha256").equals(sha)) return Map.of("id", same.get("id"), "toolkit_id", meta.id(), "version", meta.version(), "unchanged", true);
                throw new OoaException("CR.CONFLICT", meta.id() + " " + meta.version() + " is already installed with different contents",
                    "Give the new build a new version number; agents that pin " + meta.version() + " keep the one they were tested with.");
            }
            synchronized (registry) {
                kept = registry.defaultVersion(meta.id());
                registry.trust(key);
                lp = registry.installJar(l);
                if (kept != null) registry.setDefault(meta.id(), kept);   // K5: the default stays until an administrator promotes another
            }
        } catch (OoaException e) { deleteIfUnused(sha); throw e; }
        String pid = lp.id(), ver = lp.version();
        String id = id("tk");
        db.update("INSERT INTO custom_toolkits (id, toolkit_id, version, name, publisher, sha256, size_bytes, uploaded_by, uploaded, public_key, sig_format, is_default) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
            id, pid, ver, lp.manifest().get("name"), key.publisher(), sha, jar.length, by.username(), now(), ToolkitJar.encode(key.publicKey()), ToolkitJar.FORMAT, kept == null);
        cr.audit.record(by.username(), "toolkit.upload", "toolkit", pid + "@" + ver, Map.of("sha256", sha, "publisher", key.publisher()), "ok", ip);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id); out.put("toolkit_id", pid); out.put("version", ver); out.put("name", lp.manifest().get("name"));
        out.put("versions", registry.versions(pid));
        out.put("default", registry.defaultVersion(pid));
        out.put("default_kept", kept != null);
        out.put("major_jump", kept != null && major(ver) > major(kept));
        return out;
    }

    static int major(String v) {
        try { return Integer.parseInt(v.trim().split("\\.")[0]); } catch (RuntimeException e) { return 0; }
    }

    /**
     * Checks a stored jar against the publisher's key (over the raw jar, before any code is loaded) and its toolkit id, and
     * loads the toolkit class without running it; the registry runs its code after its own checks.
     */
    private ToolkitJar.Loaded check(Path jar, PackageSigning.PublisherKey key, boolean allowLegacy) {
        ToolkitJar.Loaded l = ToolkitJar.load(jar, CustomToolkits.class.getClassLoader(), key.publicKey(), allowLegacy);
        try {
            if (l.signature() == null || !key.publisher().equals(l.signature().publisher()))
                throw new OoaException("PKG.UNTRUSTED", "The jar is not signed by a trusted publisher", "Sign the jar with a publisher certificate that is trusted in Manage > Settings > Toolkits.");
            String pid = com.oneofficeautomation.sdk.PackageIntrospector.inspect(l.cls()).meta().id();
            if (firstParty.contains(pid)) throw new OoaException("CR.CONFLICT", "The toolkit id " + pid + " belongs to a toolkit that comes with the product", "Give your toolkit its own id, e.g. com.yourcompany.billing.");
            Map<String, Object> other = db.one("SELECT publisher FROM custom_toolkits WHERE toolkit_id = ? AND publisher <> ?", pid, key.publisher());
            if (other != null) throw new OoaException("CR.CONFLICT", "The toolkit id " + pid + " is published here by " + other.get("publisher"), "One toolkit id has one publisher.");
            return l;
        } catch (RuntimeException | LinkageError e) { l.discard(); throw e; }
    }

    /**
     * Loads every stored toolkit when One CommandCenter starts, each with the key it was checked with; one that no longer
     * checks out is left out, written to the audit trail and raised as an alert (K6).
     */
    public void loadAll() {
        if (cr.tenant != null) return;
        List<String> failed = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT toolkit_id, version, publisher, sha256, public_key, sig_format FROM custom_toolkits")) {
            try {
                Path f = file((String) r.get("sha256"));
                if (!ToolkitJar.sha256(Files.readAllBytes(f)).equals(r.get("sha256"))) throw new OoaException("PKG.TAMPERED", "The stored jar was changed", "Upload the toolkit jar again.");
                PackageSigning.PublisherKey key = r.get("public_key") == null ? keyOf((String) r.get("publisher"))
                    : new PackageSigning.PublisherKey((String) r.get("publisher"), null, ToolkitJar.publicKey((String) r.get("public_key")));
                boolean legacy = r.get("sig_format") == null || ((Number) r.get("sig_format")).intValue() < ToolkitJar.FORMAT;
                ToolkitJar.Loaded l = check(f, key, legacy);
                synchronized (registry) {
                    registry.trust(key);
                    registry.installJar(l);
                }
            } catch (IOException | RuntimeException | LinkageError e) {
                failed.add(r.get("toolkit_id") + " " + r.get("version"));
                cr.audit.record("system", "toolkit.load", "toolkit", r.get("toolkit_id") + "@" + r.get("version"), String.valueOf(e.getMessage()), "failed", null);
            }
        }
        // K5: the default each toolkit had stays (the newest loaded is the registry's own choice only when none was kept)
        Set<String> withDefault = new HashSet<>();
        for (Map<String, Object> r : db.query("SELECT toolkit_id, version FROM custom_toolkits WHERE is_default = TRUE")) {
            String pid = (String) r.get("toolkit_id");
            if (registry.versions(pid).contains((String) r.get("version"))) { registry.setDefault(pid, (String) r.get("version")); withDefault.add(pid); }
        }
        for (Map<String, Object> r : db.query("SELECT DISTINCT toolkit_id FROM custom_toolkits")) {
            String pid = (String) r.get("toolkit_id"), def = registry.defaultVersion(pid);
            if (!withDefault.contains(pid) && def != null) markDefault(pid, def);
        }
        if (!failed.isEmpty()) {
            Map<String, Object> alert = new LinkedHashMap<>();
            alert.put("rule", "Toolkit not loaded"); alert.put("kind", "toolkit_load"); alert.put("severity", "critical");
            alert.put("subject", String.join(", ", failed));
            alert.put("message", "One CommandCenter could not load " + String.join(", ", failed) + " when it started; agents that need "
                + (failed.size() == 1 ? "it" : "them") + " cannot run. The audit trail (toolkit.load) says why; upload the toolkit again in Manage > Agent ToolKits.");
            alert.put("link", "#/toolkits");
            try { cr.events.emit("alert.raised", alert); } catch (RuntimeException ignored) { /* the audit trail has it */ }
        }
    }

    private void markDefault(String pid, String version) {
        db.update("UPDATE custom_toolkits SET is_default = FALSE WHERE toolkit_id = ?", pid);
        db.update("UPDATE custom_toolkits SET is_default = TRUE WHERE toolkit_id = ? AND version = ?", pid, version);
    }

    /** Makes a version the default: agents with no version range get it, and it is tried first for ranges it meets (K5). */
    public Map<String, Object> setDefault(User by, String id, String ip) {
        cr.require(by, "toolkits.manage", "manage toolkits");
        Map<String, Object> r = db.one("SELECT toolkit_id, version FROM custom_toolkits WHERE id = ?", id);
        if (r == null) throw notFound("Toolkit version");
        String pid = (String) r.get("toolkit_id"), ver = (String) r.get("version");
        String was = registry.defaultVersion(pid);
        registry.setDefault(pid, ver);
        markDefault(pid, ver);
        cr.audit.record(by.username(), "toolkit.set_default", "toolkit", pid + "@" + ver, was == null ? null : Map.of("was", was), "ok", ip);
        return Map.of("toolkit_id", pid, "default", ver, "was", was == null ? "" : was);
    }

    public void delete(User by, String id, String ip) { delete(by, id, false, ip); }

    /**
     * Deletes a version (K4). Refused while an agent's latest or live version resolves to it and no other installed version
     * would serve it; when the agents it serves would move to another version, refused unless confirm, naming them.
     */
    public Map<String, Object> delete(User by, String id, boolean confirm, String ip) {
        cr.require(by, "toolkits.manage", "manage toolkits");
        Map<String, Object> r = db.one("SELECT * FROM custom_toolkits WHERE id = ?", id);
        if (r == null) throw notFound("Toolkit version");
        String pid = (String) r.get("toolkit_id"), ver = (String) r.get("version");
        ToolkitUsage usage = new ToolkitUsage(cr);
        Map<String, List<ToolkitUsage.Use>> s = usage.servedBy(pid, ver, registry.versions(pid), registry.defaultVersion(pid));
        if (!s.get("broken").isEmpty())
            throw new OoaException("CR.CONFLICT", "Agents need " + pid + " " + ver + " and no other version installed meets their range: " + named(by, usage, s.get("broken")),
                "Change those agents' version range first (open the toolkit, Agents that use it), or upload a version that meets it.");
        if (!s.get("served").isEmpty() && !confirm)
            throw new OoaException("CR.CONFIRM", "Agents use " + pid + " " + ver + " now and would move to another installed version: " + named(by, usage, s.get("served")),
                "Confirm the delete if those agents may use the other version.");
        registry.uninstall(pid, ver);
        db.update("DELETE FROM custom_toolkits WHERE id = ?", id);
        String def = registry.defaultVersion(pid);
        if (def != null) markDefault(pid, def);
        deleteIfUnused((String) r.get("sha256"));
        cr.audit.record(by.username(), "toolkit.delete", "toolkit", pid + "@" + ver, s.get("served").isEmpty() ? null : Map.of("agents_moved", s.get("served").size()), "ok", ip);
        return Map.of("ok", true, "toolkit_id", pid, "version", ver, "moved", s.get("served").size());
    }

    /** The agents a person may see, by path, and how many more are in folders they cannot see (K3). */
    private static String named(User by, ToolkitUsage usage, List<ToolkitUsage.Use> uses) {
        Set<String> paths = new TreeSet<>();
        for (ToolkitUsage.Use u : uses) paths.add(u.path());
        Set<String> seen = usage.visible(by, paths);
        List<String> shown = new ArrayList<>(seen);
        String text = String.join(", ", shown.size() > 10 ? shown.subList(0, 10) : shown) + (shown.size() > 10 ? " and " + (shown.size() - 10) + " more" : "");
        int hidden = paths.size() - seen.size();
        return (text.isEmpty() ? "" : text) + (hidden > 0 ? (text.isEmpty() ? "" : ", and ") + hidden + " in folders you cannot see" : "");
    }

    /**
     * Deletes the given versions that no agent resolves to (K8), never a toolkit's default or newest version; each id gets
     * its own result.
     */
    public List<Map<String, Object>> deleteUnused(User by, List<String> ids, String ip) {
        cr.require(by, "toolkits.manage", "manage toolkits");
        List<Map<String, Object>> out = new ArrayList<>();
        for (String id : ids) {
            Map<String, Object> res = new LinkedHashMap<>(Map.of("id", id));
            try {
                Map<String, Object> r = db.one("SELECT toolkit_id, version FROM custom_toolkits WHERE id = ?", id);
                if (r == null) throw notFound("Toolkit version");
                String pid = (String) r.get("toolkit_id"), ver = (String) r.get("version");
                List<String> installed = registry.versions(pid);
                res.put("toolkit_id", pid); res.put("version", ver);
                if (ver.equals(registry.defaultVersion(pid))) throw new OoaException("CR.CONFLICT", ver + " is the default version", "Set another version as the default first.");
                if (!installed.isEmpty() && ver.equals(installed.get(installed.size() - 1))) throw new OoaException("CR.CONFLICT", ver + " is the newest version", "The newest version is kept; delete it on its own if you mean to.");
                delete(by, id, false, ip);
                res.put("status", "deleted");
            } catch (OoaException e) { res.put("status", "kept"); res.put("error", e.toMap()); }
            out.add(res);
        }
        return out;
    }

    private void deleteIfUnused(String sha) {
        if (db.one("SELECT id FROM custom_toolkits WHERE sha256 = ?", sha) != null) return;
        try { Files.deleteIfExists(file(sha)); } catch (IOException ignored) { /* left for the next upload */ }
    }

    /** The custom toolkit versions the agent and the agents it calls resolve to, with their jars, for the runner. */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> forJob(Map<String, Object> main, Map<String, Object> bundle) {
        List<Map<String, Object>> flows = new ArrayList<>(List.of(main));
        for (Object b : bundle.values()) if (b instanceof Map<?, ?> m) flows.add((Map<String, Object>) m);
        Set<String> wanted = new LinkedHashSet<>();
        for (Map<String, Object> f : flows) {
            Map<String, Object> req = f.get("requires") instanceof Map<?, ?> r && r.get("packages") instanceof Map<?, ?> pk ? (Map<String, Object>) pk : Map.of();
            for (Map<String, Object> s : com.oneofficeautomation.runner.Steps.walkFlow(f)) {
                String a = String.valueOf(s.get("action"));
                if (!a.contains("/")) continue;
                String pid = a.substring(0, a.indexOf('/'));
                if (firstParty.contains(pid)) continue;
                try { wanted.add(pid + "@" + registry.resolve(pid, (String) req.get(pid)).version()); } catch (OoaException e) { /* the run reports it */ }
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (String w : wanted) {
            String pid = w.substring(0, w.indexOf('@')), ver = w.substring(w.indexOf('@') + 1);
            Map<String, Object> r = db.one("SELECT t.publisher, t.sha256, t.sig_format, COALESCE(t.public_key, p.public_key) AS public_key FROM custom_toolkits t "
                + "LEFT JOIN toolkit_publishers p ON p.publisher = t.publisher WHERE t.toolkit_id = ? AND t.version = ?", pid, ver);
            if (r == null || r.get("public_key") == null) continue;
            try {
                Map<String, Object> t = new LinkedHashMap<>();
                t.put("id", pid); t.put("version", ver); t.put("publisher", r.get("publisher")); t.put("public_key", r.get("public_key")); t.put("sha256", r.get("sha256"));
                t.put("jar", Base64.getEncoder().encodeToString(Files.readAllBytes(file((String) r.get("sha256")))));
                // K2: the runner accepts the old signature format only for a version installed here before the new one
                if (r.get("sig_format") == null || ((Number) r.get("sig_format")).intValue() < ToolkitJar.FORMAT) t.put("legacy_signature", true);
                // K5: the runner keeps the same default when several versions go with one run
                if (ver.equals(registry.defaultVersion(pid))) t.put("default", true);
                out.add(t);
            } catch (IOException e) { throw new OoaException("RUN.TOOLKIT_MISSING", "The jar of " + w + " cannot be read on One CommandCenter: " + e.getMessage(), "Upload the toolkit again in Manage > Toolkits."); }
        }
        return out;
    }
}
