package com.oneofficeautomation.controlroom.vault;

import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.DbConfig;
import com.oneofficeautomation.controlroom.TlsConfig;
import com.oneofficeautomation.controlroom.Vault;
import com.oneofficeautomation.controlroom.repository.AgentWrites;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;

import static com.oneofficeautomation.controlroom.ControlRoom.*;
import com.oneofficeautomation.controlroom.ControlRoom.User;

/**
 * Credential vault administration beyond single attribute values: whole credentials (details, owner, delete), vault
 * folder members (owners, managers, participants, consumers) and deleting a folder, user-provided attributes (each
 * person keeps their own value; a run reads the value of the person it runs as), and the master key (status and
 * rotation, which re-encrypts every stored value with a new key).
 */
public final class VaultAdmin {
    private final ControlRoom cr;
    private final Db db;

    /** Manage review V6: deleted credentials, kept restorable for vault_trash_days. */
    public final CredentialTrash trash;
    /** Manage review V8: expiry reminders, turned-off credentials, owner notices. */
    public final VaultCare care;
    /** Manage review V7: the Credentials list as a server page. */
    public final VaultList list;

    public VaultAdmin(ControlRoom cr) {
        this.cr = cr; this.db = cr.db;
        this.trash = new CredentialTrash(cr); this.care = new VaultCare(cr); this.list = new VaultList(cr);
    }

    /** The name a person's own value is encrypted against (so it cannot be swapped with another person's). */
    public static String userBound(String ref, String username) { return ref + "#user:" + username; }

    Map<String, Object> locker(String name) {
        Map<String, Object> l = db.one("SELECT * FROM lockers WHERE name = ?", name);
        if (l == null) throw notFound("Vault folder " + name);
        return l;
    }

    public boolean userProvided(String locker, String name, String attribute) {
        Map<String, Object> m = db.one("SELECT user_attributes FROM credential_meta WHERE locker = ? AND name = ?", locker, name);
        return m != null && csv(m.get("user_attributes")).contains(attribute);
    }

    /**
     * Per attribute: description, masked (the value is never shown, the default) and password_only (agents may type it
     * into password fields only).
     */
    @SuppressWarnings("unchecked")
    Map<String, Map<String, Object>> attributesInfo(String locker, String name) {
        Map<String, Object> m = db.one("SELECT attributes_info FROM credential_meta WHERE locker = ? AND name = ?", locker, name);
        if (m == null || m.get("attributes_info") == null) return new LinkedHashMap<>();
        Object v = JsonLite.parse((String) m.get("attributes_info"));
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        if (v instanceof Map<?, ?> all) all.forEach((k, x) -> { if (x instanceof Map<?, ?> xm) out.put(String.valueOf(k), new LinkedHashMap<>((Map<String, Object>) xm)); });
        return out;
    }

    public boolean passwordOnly(String ref) {
        String[] p = ref == null ? new String[0] : ref.split("/");
        if (p.length != 3) return false;
        Map<String, Object> a = attributesInfo(p[0], p[1]).get(p[2]);
        return a != null && Boolean.TRUE.equals(a.get("password_only"));
    }

    /**
     * Credential requests: user-provided attributes of vault folders the caller may use that they have not filled in
     * yet. Agents that run as them need these values.
     */
    public List<Map<String, Object>> requests(User by) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> l : db.query("SELECT * FROM lockers ORDER BY name")) {
            if (l.get("external") != null || cr.lockerRole(by, l) == null) continue;
            String locker = (String) l.get("name");
            for (Map<String, Object> m : db.query("SELECT name, description, user_attributes, owner FROM credential_meta WHERE locker = ? ORDER BY name", locker)) {
                List<String> ua = csv(m.get("user_attributes"));
                if (ua.isEmpty()) continue;
                Set<String> mine = new HashSet<>();
                for (Map<String, Object> v : db.query("SELECT attribute FROM credential_user_values WHERE locker = ? AND name = ? AND username = ?", locker, m.get("name"), by.username()))
                    mine.add((String) v.get("attribute"));
                Map<String, Map<String, Object>> info = attributesInfo(locker, (String) m.get("name"));
                for (String a : ua) {
                    if (mine.contains(a)) continue;
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("locker", locker); r.put("name", m.get("name")); r.put("attribute", a);
                    r.put("credential_description", m.get("description"));
                    r.put("description", info.getOrDefault(a, Map.of()).get("description"));
                    r.put("password_only", Boolean.TRUE.equals(info.getOrDefault(a, Map.of()).get("password_only")));
                    r.put("owner", m.get("owner"));
                    out.add(r);
                }
            }
        }
        return out;
    }

    /**
     * A shared value whose attribute is not masked, for the people who may change the credential. Manage review V1: the
     * person types their password again first (a wrong one counts as a failed sign-in).
     */
    public Map<String, Object> unmaskedValue(User by, String locker, String name, String attribute, String password, String ip) {
        Map<String, Object> l = locker(locker);
        if (!cr.canChangeCredential(by, l, name)) throw denied("see this credential's values");
        confirmPassword(by, password, locker + "/" + name + "/" + attribute, ip);
        Map<String, Object> a = attributesInfo(locker, name).get(attribute);
        if (a == null || !Boolean.FALSE.equals(a.get("masked"))) throw new OoaException("CR.FORBIDDEN", "This value is masked: it is never shown", "Clear Masked on the attribute if it is not a secret (for example a user name).");
        if (l.get("external") != null) throw new OoaException("CR.BAD_INPUT", "Values of an external vault are not shown here");
        Map<String, Object> c = db.one("SELECT ciphertext FROM credentials WHERE locker = ? AND name = ? AND attribute = ?", locker, name, attribute);
        if (c == null) throw notFound("Value of " + attribute);
        cr.audit.record(by.username(), "credential.view", "credential", locker + "/" + name + "/" + attribute, Map.of("password_confirmed", true), "ok", ip);
        return Map.of("value", cr.vault.decrypt((String) c.get("ciphertext"), locker + "/" + name + "/" + attribute));
    }

    /**
     * Manage review V1: the signed-in person's own password, typed again before a value is shown. People who sign in
     * through single sign-on or the directory have no password here, so Show is not offered to them.
     */
    void confirmPassword(User by, String password, String what, String ip) {
        Map<String, Object> r = db.one("SELECT * FROM users WHERE username = ?", by.username());
        if (r == null) throw denied("see this value");
        if (by.sso() || r.get("sso_subject") != null || r.get("directory") != null)
            throw new OoaException("CR.REAUTH_UNAVAILABLE", "Showing a value needs your password, and you sign in through single sign-on or the directory",
                    "Ask a folder owner or manager who signs in with a password here to look it up, or store the value again.");
        Object lu = r.get("locked_until");
        if (lu != null && java.time.Instant.parse(lu.toString()).isAfter(now()))
            throw new OoaException("CR.LOCKED_OUT", "Too many wrong passwords; try again after " + lu, "Wait until then, or ask an administrator to unlock your account.");
        if (password == null || password.isEmpty() || !com.oneofficeautomation.controlroom.Security.verifyPassword(password.toCharArray(), (String) r.get("password_hash"))) {
            cr.countFailedSignIn(r, ip);
            cr.audit.record(by.username(), "credential.view", "credential", what, Map.of("password_confirmed", false), "denied", ip);
            throw new OoaException("CR.REAUTH_FAILED", "Wrong password", "Type the password you sign in with; after several wrong tries your account is locked for a while.");
        }
        db.update("UPDATE users SET failed = 0 WHERE id = ?", r.get("id"));
    }

    /** Credentials of a folder with owner, description, user-provided attributes and which of them the caller has a value for. */
    public List<Map<String, Object>> credentialInfo(User by, String locker) {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (Map<String, Object> c : db.query("SELECT DISTINCT name FROM credentials WHERE locker = ? ORDER BY name", locker)) out.put((String) c.get("name"), new LinkedHashMap<>(Map.of("name", c.get("name"))));
        for (Map<String, Object> m : db.query("SELECT * FROM credential_meta WHERE locker = ? ORDER BY name", locker)) {
            Map<String, Object> r = out.computeIfAbsent((String) m.get("name"), k -> new LinkedHashMap<>(Map.of("name", k)));
            r.put("owner", m.get("owner"));
            r.put("description", m.get("description"));
            r.put("user_attributes", csv(m.get("user_attributes")));
            r.putAll(expiry(m.get("expires")));
        }
        for (Map<String, Object> r : out.values()) {
            r.putIfAbsent("user_attributes", List.of());
            List<String> mine = new ArrayList<>();
            for (Map<String, Object> v : db.query("SELECT attribute FROM credential_user_values WHERE locker = ? AND name = ? AND username = ?", locker, r.get("name"), by.username()))
                mine.add((String) v.get("attribute"));
            r.put("my_values", mine);
        }
        return new ArrayList<>(out.values());
    }

    /** One credential: its attributes (never their values), owner, description and user-provided attributes. */
    public Map<String, Object> credential(User by, String locker, String name) {
        Map<String, Object> l = locker(locker);
        if (cr.lockerRole(by, l) == null) throw denied("see this vault folder");
        List<Map<String, Object>> attrs = db.query("SELECT attribute, updated, updated_by FROM credentials WHERE locker = ? AND name = ? ORDER BY attribute", locker, name);
        Map<String, Object> meta = db.one("SELECT * FROM credential_meta WHERE locker = ? AND name = ?", locker, name);
        if (attrs.isEmpty() && meta == null) throw notFound("Credential " + locker + "/" + name);
        List<String> userAttrs = meta == null ? List.of() : csv(meta.get("user_attributes"));
        List<Object> list = new ArrayList<>();
        for (Map<String, Object> a : attrs) { Map<String, Object> m = new LinkedHashMap<>(a); m.put("user_provided", userAttrs.contains(a.get("attribute"))); list.add(m); }
        for (String ua : userAttrs) if (attrs.stream().noneMatch(a -> ua.equals(a.get("attribute")))) list.add(new LinkedHashMap<>(Map.of("attribute", ua, "user_provided", true)));
        Map<String, Map<String, Object>> info = attributesInfo(locker, name);
        for (Object o : list) {
            @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) o;
            Map<String, Object> i = info.getOrDefault((String) m.get("attribute"), Map.of());
            m.put("description", i.get("description"));
            m.put("masked", !Boolean.FALSE.equals(i.get("masked")));
            m.put("password_only", Boolean.TRUE.equals(i.get("password_only")));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("locker", locker); out.put("name", name);
        out.put("owner", meta == null ? null : meta.get("owner"));
        out.put("description", meta == null ? null : meta.get("description"));
        out.put("attributes", list);
        out.put("can_change", cr.canChangeCredential(by, l, name));
        out.put("disabled", meta != null && Boolean.TRUE.equals(meta.get("disabled")));
        out.putAll(expiry(meta == null ? null : meta.get("expires")));
        List<String> mine = new ArrayList<>();
        for (Map<String, Object> v : db.query("SELECT attribute FROM credential_user_values WHERE locker = ? AND name = ? AND username = ?", locker, name, by.username())) mine.add((String) v.get("attribute"));
        out.put("my_values", mine);
        return out;
    }

    /**
     * Sets a credential's description, its user-provided attributes (each person stores their own value for those) and
     * its owner (a person; only folder owners and managers can hand it over). Everything is saved or, when any part is
     * refused, nothing: a stored value is never lost to a change that was not made.
     */
    public List<String> saveCredential(User by, String locker, String name, Map<String, Object> b, String ip) {
        Saved s;
        synchronized (cr.vault) {   // the vault's lock before the database's, as a key rotation takes them
            s = db.saveAll(() -> saveNow(by, locker, name, b, ip));
        }
        if (!s.changed().isEmpty()) VaultCare.tellOwner(cr, s.owner(), by, locker + "/" + name, "changed (" + String.join(", ", s.changed()) + ")");
        return s.cleared();
    }

    /** What a credential save did: the attributes whose stored value went, who owned it, and what changed. */
    private record Saved(List<String> cleared, String owner, Set<String> changed) {}

    private Saved saveNow(User by, String locker, String name, Map<String, Object> b, String ip) {
        Map<String, Object> l = locker(locker);
        if (!cr.canChangeCredential(by, l, name)) throw denied("change this credential");
        if (!NAME.matcher(name == null ? "" : name).matches()) throw new OoaException("CR.BAD_INPUT", "Credential names use letters, digits, . _ -");
        Map<String, Object> meta = db.one("SELECT * FROM credential_meta WHERE locker = ? AND name = ?", locker, name);
        if (meta == null) {
            db.update("INSERT INTO credential_meta (locker, name, owner, created) VALUES (?,?,?,?)", locker, name, by.username(), now());
            meta = db.one("SELECT * FROM credential_meta WHERE locker = ? AND name = ?", locker, name);
        }
        if (b.containsKey("description")) db.update("UPDATE credential_meta SET description = ? WHERE locker = ? AND name = ?", b.get("description") == null ? null : String.valueOf(b.get("description")), locker, name);
        if (b.containsKey("user_attributes")) {
            List<String> ua = csv(b.get("user_attributes"));
            for (String a : ua) if (!NAME.matcher(a).matches()) throw new OoaException("CR.BAD_INPUT", "Attribute names use letters, digits, . _ -");
            for (String a : ua) if (db.one("SELECT attribute FROM credentials WHERE locker = ? AND name = ? AND attribute = ?", locker, name, a) != null)
                throw new OoaException("CR.CONFLICT", "'" + a + "' already has a shared value", "Delete that value first, so nobody's own value is mixed up with it.");
            db.update("UPDATE credential_meta SET user_attributes = ? WHERE locker = ? AND name = ?", String.join(",", ua), locker, name);
            // values of attributes that are no longer user-provided are removed
            for (Map<String, Object> v : db.query("SELECT DISTINCT attribute FROM credential_user_values WHERE locker = ? AND name = ?", locker, name))
                if (!ua.contains((String) v.get("attribute"))) db.update("DELETE FROM credential_user_values WHERE locker = ? AND name = ? AND attribute = ?", locker, name, v.get("attribute"));
        }
        // manage review V1: what each attribute was and is now, for the audit trail
        Map<String, Object> was = new LinkedHashMap<>(), nowAttrs = new LinkedHashMap<>();
        List<String> cleared = new ArrayList<>();
        Map<String, Object> changes = new LinkedHashMap<>();
        if (b.containsKey("description") && !Objects.equals(meta.get("description"), b.get("description"))) changes.put("description", wasNow(meta.get("description"), b.get("description")));
        if (b.get("attributes_info") instanceof Map<?, ?> ai) {
            Map<String, Map<String, Object>> before = attributesInfo(locker, name);
            Map<String, Object> clean = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : ai.entrySet()) {
                String a = String.valueOf(e.getKey());
                if (!NAME.matcher(a).matches()) throw new OoaException("CR.BAD_INPUT", "Attribute names use letters, digits, . _ -");
                if (!(e.getValue() instanceof Map<?, ?> v)) continue;
                Map<String, Object> x = new LinkedHashMap<>();
                if (v.get("description") instanceof String d && !d.isBlank()) {
                    if (d.length() > 300) throw new OoaException("CR.BAD_INPUT", "An attribute description is at most 300 characters");
                    x.put("description", d.strip());
                }
                x.put("masked", !Boolean.FALSE.equals(v.get("masked")));
                x.put("password_only", Boolean.TRUE.equals(v.get("password_only")));
                // manage review V1: Masked is one-way once a value is stored. Clearing it removes the stored value, so a
                // secret can never be read by unmasking it; the value is typed again (value_now) to keep one.
                Map<String, Object> old = before.getOrDefault(a, Map.of());
                boolean wasMasked = !Boolean.FALSE.equals(old.get("masked"));
                if (wasMasked && Boolean.FALSE.equals(x.get("masked")) && db.one("SELECT attribute FROM credentials WHERE locker = ? AND name = ? AND attribute = ?", locker, name, a) != null) {
                    db.update("DELETE FROM credentials WHERE locker = ? AND name = ? AND attribute = ?", locker, name, a);
                    cleared.add(a);
                }
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("masked", wasMasked); o.put("password_only", Boolean.TRUE.equals(old.get("password_only"))); if (old.get("description") != null) o.put("description", old.get("description"));
                if (!o.equals(x)) { was.put(a, o); nowAttrs.put(a, x); }
                clean.put(a, x);
            }
            db.update("UPDATE credential_meta SET attributes_info = ? WHERE locker = ? AND name = ?", JsonLite.write(clean), locker, name);
            // values typed again with Masked cleared (value_now: {attribute: value}) are stored after the old ones went
            if (b.get("values_now") instanceof Map<?, ?> vn)
                for (var e : vn.entrySet()) if (e.getValue() instanceof String nv && !nv.isEmpty() && clean.containsKey(String.valueOf(e.getKey()))) {
                    cr.setCredential(by, locker, name, String.valueOf(e.getKey()), nv, ip);
                    cleared.remove(String.valueOf(e.getKey()));
                }
        }
        if (!was.isEmpty()) changes.put("attributes", Map.of("was", was, "now", nowAttrs));
        if (!cleared.isEmpty()) changes.put("values_cleared", cleared);
        // manage review V8: a turned-off credential is never given to a run
        if (b.containsKey("disabled")) {
            boolean off = Boolean.TRUE.equals(b.get("disabled"));
            if (off != Boolean.TRUE.equals(meta.get("disabled"))) changes.put("disabled", wasNow(Boolean.TRUE.equals(meta.get("disabled")), off));
            db.update("UPDATE credential_meta SET disabled = ? WHERE locker = ? AND name = ?", off, locker, name);
        }
        // the expiry date (yyyy-MM-dd); empty clears it
        if (b.containsKey("expires")) {
            String ex = AgentWrites.expiryDate(b.get("expires"), "CR.BAD_INPUT");
            if (!Objects.equals(ex, meta.get("expires"))) changes.put("expires", wasNow(meta.get("expires"), ex));
            // a new date is reminded about again
            db.update("UPDATE credential_meta SET expires = ?, expiry_notified = NULL WHERE locker = ? AND name = ?", ex, locker, name);
        }
        if (b.get("owner") instanceof String o && !o.equals(meta.get("owner"))) {
            String role = cr.lockerRole(by, l);
            if (!"owner".equals(role) && !"manager".equals(role)) throw denied("hand this credential to someone else");
            if (db.one("SELECT id FROM users WHERE username = ?", o) == null) throw notFound("User " + o);
            db.update("UPDATE credential_meta SET owner = ? WHERE locker = ? AND name = ?", o, locker, name);
            changes.put("owner", wasNow(meta.get("owner"), o));
        }
        if (b.containsKey("user_attributes") && !Objects.equals(csv(meta.get("user_attributes")), csv(b.get("user_attributes")))) changes.put("user_attributes", wasNow(csv(meta.get("user_attributes")), csv(b.get("user_attributes"))));
        Map<String, Object> det = new LinkedHashMap<>();
        det.put("changed", new ArrayList<>(b.keySet()).stream().filter(k -> !"values_now".equals(k)).toList());
        det.putAll(changes);
        cr.audit.record(by.username(), "credential.save", "credential", locker + "/" + name, det, "ok", ip);
        return new Saved(cleared, (String) meta.get("owner"), changes.keySet());
    }

    private static Map<String, Object> wasNow(Object was, Object now) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("was", was); m.put("now", now);
        return m;
    }

    /** A credential's expiry date with days left and whether it has expired or expires soon (gap G30). */
    static Map<String, Object> expiry(Object expires) {
        return AgentWrites.expiryFacts(expires == null || String.valueOf(expires).isBlank() ? null : String.valueOf(expires));
    }

    /**
     * Deletes a whole credential: every attribute, everyone's own values and its details. Manage review V6: a reason is
     * required, a credential in use is refused unless inUseOk, and it stays restorable for vault_trash_days.
     */
    public Map<String, Object> deleteCredential(User by, String locker, String name, Object reason, boolean inUseOk, String ip) {
        return trash.delete(by, locker, name, reason, inUseOk, ip);
    }

    /** Manage review V6: where a credential is used (agents, triggers, mail accounts, model connections, modules' own). */
    public List<Map<String, Object>> whereUsed(User by, String locker, String name) {
        Map<String, Object> l = locker(locker);
        if (cr.lockerRole(by, l) == null) throw denied("see this vault folder");
        return VaultUsage.seen(cr, by, VaultUsage.whereUsed(db, locker, name));
    }

    /** Deletes an empty vault folder (delete its credentials first). Owners or vault administrators. */
    public void deleteLocker(User by, String locker, String ip) {
        Map<String, Object> l = locker(locker);
        if (!cr.ownsLocker(by, l)) throw denied("delete this vault folder");
        if (cr.count("SELECT COUNT(*) AS n FROM credentials WHERE locker = ?", locker) + cr.count("SELECT COUNT(*) AS n FROM credential_meta WHERE locker = ?", locker) > 0)
            throw new OoaException("CR.CONFLICT", "The vault folder still has credentials", "Delete them first, so no secret is removed by accident.");
        int[] gone = new int[1];
        db.tx(() -> { db.update("DELETE FROM credential_user_values WHERE locker = ?", locker); gone[0] = trash.purgeFolder(locker); db.update("DELETE FROM lockers WHERE name = ?", locker); return null; });
        cr.audit.record(by.username(), "locker.delete", "locker", locker, gone[0] == 0 ? null : Map.of("deleted_credentials_removed", gone[0]), "ok", ip);
    }

    /**
     * Sets a folder's members: owners (people), managers, participants and consumers (people, roles or teams). Only
     * owners; at least one owner stays.
     */
    public void setMembers(User by, String locker, Map<String, Object> b, String ip) {
        Map<String, Object> l = locker(locker);
        if (!cr.ownsLocker(by, l)) throw denied("change this vault folder's members");
        Map<String, Object> changes = new LinkedHashMap<>();
        if (b.containsKey("owners")) {
            List<String> o = csv(b.get("owners"));
            if (o.isEmpty()) throw new OoaException("CR.BAD_INPUT", "A vault folder needs at least one owner");
            for (String u : o) if (db.one("SELECT id FROM users WHERE username = ?", u) == null) throw notFound("User " + u);
            db.update("UPDATE lockers SET owners = ? WHERE name = ?", String.join(",", o), locker);
            changes.put("owners", o);
        }
        for (String k : List.of("managers", "participants", "consumers")) {
            if (!b.containsKey(k)) continue;
            List<String> v = csv(b.get(k));
            for (String p : v) cr.teams.checkPrincipal(p);
            String joined = String.join(",", v);
            switch (k) {
                case "managers" -> db.update("UPDATE lockers SET managers = ? WHERE name = ?", joined, locker);
                case "participants" -> db.update("UPDATE lockers SET participants = ? WHERE name = ?", joined, locker);
                default -> db.update("UPDATE lockers SET consumers = ? WHERE name = ?", joined, locker);
            }
            changes.put(k, v);
        }
        cr.audit.record(by.username(), "locker.members", "locker", locker, changes, "ok", ip);
    }

    /** Stores the caller's own value of a user-provided attribute (they must be able to use the folder). */
    public void setMyValue(User by, String locker, String name, String attribute, String value, String ip) {
        Map<String, Object> l = locker(locker);
        if (cr.lockerRole(by, l) == null) throw denied("use this vault folder");
        if (!userProvided(locker, name, attribute)) throw new OoaException("CR.BAD_INPUT", "'" + attribute + "' is not a user-provided attribute of " + locker + "/" + name);
        if (value == null || value.isEmpty()) throw new OoaException("CR.BAD_INPUT", "The value is empty");
        synchronized (cr.vault) {
            String ct = cr.vault.encrypt(value, userBound(locker + "/" + name + "/" + attribute, by.username()));
            db.tx(() -> {
                if (db.update("UPDATE credential_user_values SET ciphertext = ?, updated = ? WHERE locker = ? AND name = ? AND attribute = ? AND username = ?", ct, now(), locker, name, attribute, by.username()) == 0)
                    db.update("INSERT INTO credential_user_values (locker, name, attribute, username, ciphertext, updated) VALUES (?,?,?,?,?,?)", locker, name, attribute, by.username(), ct, now());
                return null;
            });
        }
        cr.audit.record(by.username(), "credential.my_value", "credential", locker + "/" + name + "/" + attribute, null, "ok", ip);
    }

    public void deleteMyValue(User by, String locker, String name, String attribute, String ip) {
        if (db.update("DELETE FROM credential_user_values WHERE locker = ? AND name = ? AND attribute = ? AND username = ?", locker, name, attribute, by.username()) == 0) throw notFound("Your value");
        cr.audit.record(by.username(), "credential.my_value_delete", "credential", locker + "/" + name + "/" + attribute, null, "ok", ip);
    }

    /** Where the master key comes from, its fingerprint, and how much the vault holds. Vault administrators. */
    public Map<String, Object> status(User by) {
        cr.require(by, "lockers.manage", "administer the vault");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key_source", cr.vault.keyFile != null ? "file" : cr.vault.keySource.startsWith("environment") ? "environment" : "external");
        m.put("key_source_detail", cr.vault.keySource);
        m.put("key_fingerprint", cr.vault.fingerprint());
        m.put("can_rotate", cr.vault.keyFile != null);
        m.put("vault_folders", cr.count("SELECT COUNT(*) AS n FROM lockers"));
        m.put("values", cr.count("SELECT COUNT(*) AS n FROM credentials"));
        m.put("personal_values", cr.count("SELECT COUNT(*) AS n FROM credential_user_values"));
        m.put("external_links", cr.count("SELECT COUNT(*) AS n FROM lockers WHERE external IS NOT NULL"));
        return m;
    }

    /**
     * Manage review V2: a configuration file's enc: values re-encrypted with the next key into a copy beside it
     * (NAME.rotate-next), before the database is touched; after the database commits, the copy replaces the file (the
     * old one kept as NAME.before-rotate). A failure while preparing changes nothing.
     */
    record Staged(Path file, Path next, int values) { }

    private Staged stageConfig(Path file, String prefix, Vault next) {
        if (!Files.exists(file)) return null;
        Path staged = file.resolveSibling(file.getFileName() + ".rotate-next");
        try {
            Files.copy(file, staged, StandardCopyOption.REPLACE_EXISTING);
            Properties p = new Properties();
            try (var r = Files.newBufferedReader(file, java.nio.charset.StandardCharsets.UTF_8)) { p.load(r); }
            int k = 0;
            for (String name : p.stringPropertyNames()) {
                String v = p.getProperty(name).trim();
                if (!v.startsWith("enc:")) continue;
                String bound = prefix + name;
                DbConfig.setValue(staged, name, "enc:" + next.encrypt(cr.vault.decrypt(v.substring(4), bound), bound));
                k++;
            }
            return new Staged(file, staged, k);
        } catch (IOException | RuntimeException e) {
            try { Files.deleteIfExists(staged); } catch (IOException ignored) { }
            throw new OoaException("CR.VAULT_KEY", "Cannot prepare " + file + " for the new key: " + e.getMessage(),
                    "Check that the service account may read and write the files in the config folder; nothing was changed, so the old key still works.");
        }
    }

    /** Every configuration file with enc: values: the kernel's (database, HTTPS) and the ones modules register. */
    private List<VaultRotationHooks.ConfigFile> configFiles() {
        List<VaultRotationHooks.ConfigFile> out = new ArrayList<>(List.of(
                new VaultRotationHooks.ConfigFile(DbConfig.defaultFile(cr.dataDir), "ooa-db:"),
                new VaultRotationHooks.ConfigFile(TlsConfig.defaultFile(cr.dataDir), "ooa-tls:")));
        for (VaultRotationHooks.Hook h : VaultRotationHooks.all()) out.addAll(h.configFiles(cr.dataDir));
        return out;
    }

    private static void dropStaged(List<Staged> staged, Path nextKey) {
        for (Staged st : staged) try { Files.deleteIfExists(st.next()); } catch (IOException ignored) { }
        if (nextKey != null) try { Files.deleteIfExists(nextKey); } catch (IOException ignored) { }
    }

    /** Puts the prepared files in place (after the commit); returns the ones that could not be swapped, with why. */
    private static List<String> swapStaged(List<Staged> staged) {
        List<String> failed = new ArrayList<>();
        for (Staged st : staged) {
            try {
                Files.copy(st.file(), st.file().resolveSibling(st.file().getFileName() + ".before-rotate"), StandardCopyOption.REPLACE_EXISTING);
                withRetry(() -> Files.move(st.next(), st.file(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE));
            } catch (IOException e) { failed.add(st.file() + " (copy " + st.next() + " over it): " + e.getMessage()); }
        }
        return failed;
    }

    /**
     * Keeps the current key as master.key.old-&lt;time&gt; (moved away for rotate, copied for rekey). An old key is never
     * overwritten: the clock on Windows can give two key changes the same millisecond, so a taken name gets -2, -3, ...
     */
    private static Path keepOldKey(Path file, boolean move) throws IOException {
        return keepOldKey(file, move, now().toString().replace(":", ""));
    }

    public static Path keepOldKey(Path file, boolean move, String stamp) throws IOException {
        String base = "master.key.old-" + stamp;
        for (int i = 1; ; i++) {
            Path old = file.resolveSibling(i == 1 ? base : base + "-" + i);
            if (Files.exists(old)) continue;
            try {
                if (move) withRetry(() -> Files.move(file, old, StandardCopyOption.ATOMIC_MOVE));
                else withRetry(() -> Files.copy(file, old));
                return old;
            } catch (java.nio.file.FileAlreadyExistsException e) {
                if (i >= 100) throw e;   // taken in between: try the next name
            }
        }
    }

    private interface FileOp { void run() throws IOException; }

    /** Retries a file operation briefly when Windows refuses it because another program (virus scan, indexer) has the file open. */
    private static void withRetry(FileOp op) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try { op.run(); return; }
            catch (java.nio.file.AccessDeniedException e) {
                if (attempt >= 5) throw e;
                try { Thread.sleep(50L * attempt); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); throw e; }
            }
        }
    }

    /**
     * Rotates the master key: every stored value (shared values, people's own values, external vault sign-in secrets,
     * the values modules register) is decrypted with the current key and encrypted with a new one in one transaction.
     * Manage review V2: the order is (1) the new key written as master.key.next, (2) the configuration files prepared
     * beside the originals, (3) the database re-encrypted and committed, (4) the new key put in use at once, (5) the files
     * and the key file swapped in. A failure in 1-3 changes nothing (the old key still works); a failure in 5 leaves the
     * new key in use and says exactly which file to copy before the next restart. With OOA_MASTER_KEY the key cannot be
     * changed here.
     */
    public Map<String, Object> rotate(User by, String ip) {
        cr.require(by, "lockers.manage", "administer the vault");
        Path file = cr.vault.keyFile;
        if (file == null) throw new OoaException("CR.VAULT_KEY", "The master key comes from " + cr.vault.keySource + ", so it cannot be changed here",
                "Stop One CommandCenter, run: ooa vault rekey --new-key-env VAR (re-encrypts every value with the new key), put the new key where it is kept, and start again.");
        Vault next = Vault.fresh();
        Path nextFile = file.resolveSibling("master.key.next");
        try { Files.writeString(nextFile, next.keyBase64()); } catch (IOException e) { throw new OoaException("CR.VAULT_KEY", "Cannot write the new key: " + e.getMessage(), "Check that the service account may write the key file; the old key still works."); }
        return cr.vault.exclusive(() -> {
            String old = cr.vault.fingerprint();
            int n = switchKey(next, nextFile, by.username(), ip);
            List<String> failed = new ArrayList<>(pendingSwaps);
            try {
                keepOldKey(file, true);
                withRetry(() -> Files.move(nextFile, file, StandardCopyOption.ATOMIC_MOVE));
            } catch (IOException e) { failed.add(file + " (copy " + nextFile + " over it): " + e.getMessage()); }
            if (!failed.isEmpty()) {
                cr.audit.record(by.username(), "vault.rotate", "vault", null, Map.of("values", n, "old_key", old, "new_key", cr.vault.fingerprint(), "not_replaced", failed), "failed", ip);
                throw new OoaException("CR.VAULT_KEY", "Every value was re-encrypted and the new key is in use, but these files could not be replaced: " + String.join("; ", failed),
                        "Before the next restart copy each file named here over the one beside it (the new key is in " + nextFile + "); until then One CommandCenter keeps working with the new key.");
            }
            cr.audit.record(by.username(), "vault.rotate", "vault", null, Map.of("values", n, "old_key", old, "new_key", cr.vault.fingerprint()), "ok", ip);
            return Map.<String, Object>of("re_encrypted", n, "key_fingerprint", cr.vault.fingerprint());
        });
    }

    /** The configuration files that could not be swapped by the last switchKey (read under the exclusive lock). */
    private List<String> pendingSwaps = List.of();

    /**
     * Steps 2-5 of a key change, under the exclusive vault lock: prepares the files, re-encrypts the database, adopts the
     * new key, swaps the files in (what failed is left in pendingSwaps). Before the commit a failure removes what was
     * prepared and the new key file, and says the old key still works.
     */
    private int switchKey(Vault next, Path nextKeyFile, String actor, String ip) {
        List<Staged> staged = new ArrayList<>();
        int n;
        try {
            for (VaultRotationHooks.ConfigFile cf : configFiles()) { Staged st = stageConfig(cf.file(), cf.prefix(), next); if (st != null) staged.add(st); }
            n = reencryptAll(next);
        } catch (RuntimeException e) {
            dropStaged(staged, nextKeyFile);
            cr.audit.record(actor, "vault.rotate", "vault", null, Map.of("error", String.valueOf(e.getMessage()), "changed", false), "failed", ip);
            if (e instanceof OoaException oe && "CR.VAULT_KEY".equals(oe.code())) throw e;
            throw new OoaException("CR.VAULT_KEY", "The key was not changed: " + e.getMessage(), "Nothing was changed, so the old key still works; fix the cause (see the message) and rotate again.");
        }
        cr.vault.adopt(next);   // the database now holds values for the new key: use it at once
        for (Staged st : staged) n += st.values();
        pendingSwaps = swapStaged(staged);
        return n;
    }

    /**
     * Re-encrypts everything with a key the administrator brings (Base64, 32 bytes), for a master key kept outside the
     * data folder (OOA_MASTER_KEY or a key store), where the console cannot change it. Run with One CommandCenter
     * stopped (ooa vault rekey); afterwards the new key must replace the old one where it is kept before the next start.
     * With a key file, the new key is written to it and the old one kept as master.key.old-&lt;time&gt;.
     */
    public Map<String, Object> rekey(byte[] newKey) {
        Vault next = Vault.ofKey(newKey, "new key");
        String old = cr.vault.fingerprint();
        if (old.equals(next.fingerprint())) throw new OoaException("CR.VAULT_KEY", "The new key is the key in use", "Make a new random key, e.g. 32 random bytes in Base64.");
        return cr.vault.exclusive(() -> {
            Path file = cr.vault.keyFile;
            int n = switchKey(next, null, "ooa vault rekey", null);
            List<String> failed = new ArrayList<>(pendingSwaps);
            if (file != null) {
                try {
                    keepOldKey(file, false);
                    // write the new key beside the old one, then swap it in, so a failure never leaves a half-written key file
                    Path nextFile = file.resolveSibling("master.key.next");
                    Files.writeString(nextFile, next.keyBase64());
                    withRetry(() -> Files.move(nextFile, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE));
                } catch (IOException e) { failed.add(file + ": " + e.getMessage()); }
            }
            if (!failed.isEmpty())
                throw new OoaException("CR.VAULT_KEY", "The values were re-encrypted with the new key, but these files could not be written: " + String.join("; ", failed),
                        "Put the new key " + (file == null ? "where it is kept" : "into " + file) + " and copy the prepared files (.rotate-next) over the originals before the next start.");
            cr.audit.record("ooa vault rekey", "vault.rekey", "vault", null, Map.of("values", n, "old_key", old, "new_key", cr.vault.fingerprint()), "ok", null);
            return Map.<String, Object>of("re_encrypted", n, "key_fingerprint", cr.vault.fingerprint(), "key_file", cr.vault.keyFile != null);
        });
    }

    /** Decrypts every value stored in the database with the current key and encrypts it with next, in one transaction. */
    private int reencryptAll(Vault next) {
        // asked before the transaction: a read of a missing table would spoil it (PostgreSQL)
        int n = db.tx(() -> {
            int k = 0;
            for (Map<String, Object> c : db.query("SELECT locker, name, attribute, ciphertext FROM credentials")) {
                String ref = c.get("locker") + "/" + c.get("name") + "/" + c.get("attribute");
                db.update("UPDATE credentials SET ciphertext = ? WHERE locker = ? AND name = ? AND attribute = ?",
                        next.encrypt(cr.vault.decrypt((String) c.get("ciphertext"), ref), ref), c.get("locker"), c.get("name"), c.get("attribute"));
                k++;
            }
            for (Map<String, Object> c : db.query("SELECT locker, name, attribute, username, ciphertext FROM credential_user_values")) {
                String bound = userBound(c.get("locker") + "/" + c.get("name") + "/" + c.get("attribute"), (String) c.get("username"));
                db.update("UPDATE credential_user_values SET ciphertext = ? WHERE locker = ? AND name = ? AND attribute = ? AND username = ?",
                        next.encrypt(cr.vault.decrypt((String) c.get("ciphertext"), bound), bound), c.get("locker"), c.get("name"), c.get("attribute"), c.get("username"));
                k++;
            }
            for (Map<String, Object> l : db.query("SELECT name, external_secret FROM lockers WHERE external_secret IS NOT NULL")) {
                String bound = "external:" + l.get("name");
                db.update("UPDATE lockers SET external_secret = ? WHERE name = ?", next.encrypt(cr.vault.decrypt((String) l.get("external_secret"), bound), bound), l.get("name"));
                k++;
            }
            // work items of queues that keep their data encrypted (G31)
            k += cr.platform.queueTools.reencrypt(next);
            // values One CommandCenter keeps for itself: evaluation start, install id, audit chain key
            for (String[] s : new String[][] { {"evaluation_started", "evaluation"}, {"install_id", "install-id"}, {"audit_chain_key", "audit-chain"} }) {
                Map<String, Object> r = db.one("SELECT json_value FROM settings WHERE name = ?", s[0]);
                if (r == null) continue;
                String plain = cr.vault.decrypt(String.valueOf(com.oneofficeautomation.sdk.JsonLite.parse((String) r.get("json_value"))), s[1]);
                db.update("UPDATE settings SET json_value = ? WHERE name = ?", com.oneofficeautomation.sdk.JsonLite.write(next.encrypt(plain, s[1])), s[0]);
                k++;
            }
            // people's phone notification topics (G43)
            for (Map<String, Object> r : db.query("SELECT name, json_value FROM settings WHERE name LIKE 'push_topic:%'")) {
                String bound = String.valueOf(r.get("name"));
                String plain = cr.vault.decrypt(String.valueOf(com.oneofficeautomation.sdk.JsonLite.parse((String) r.get("json_value"))), bound);
                db.update("UPDATE settings SET json_value = ? WHERE name = ?", com.oneofficeautomation.sdk.JsonLite.write(next.encrypt(plain, bound)), bound);
                k++;
            }
            // two-step sign-in secrets
            for (Map<String, Object> u : db.query("SELECT id, mfa_secret FROM users WHERE mfa_secret IS NOT NULL")) {
                String bound = "mfa:" + u.get("id");
                db.update("UPDATE users SET mfa_secret = ? WHERE id = ?", next.encrypt(cr.vault.decrypt((String) u.get("mfa_secret"), bound), bound), u.get("id"));
                k++;
            }
            // event subscriptions' signing secrets (missed until round 4: their webhooks stopped being signed after a rotation)
            for (Map<String, Object> s : db.query("SELECT id, secret FROM event_subscriptions WHERE secret IS NOT NULL")) {
                if (!(s.get("secret") instanceof String v) || v.isEmpty()) continue;
                String bound = "event-subscription:" + s.get("id");
                db.update("UPDATE event_subscriptions SET secret = ? WHERE id = ?", next.encrypt(cr.vault.decrypt(v, bound), bound), s.get("id"));
                k++;
            }
            // "Sign in with Microsoft" for Microsoft 365 mailboxes (device codes, lasting sign-ins)
            for (Map<String, Object> s : db.query("SELECT id, secret FROM ms_signins WHERE secret IS NOT NULL")) {
                    if (!(s.get("secret") instanceof String v) || v.isEmpty()) continue;
                    String bound = "ms-signin:" + s.get("id");
                    db.update("UPDATE ms_signins SET secret = ? WHERE id = ?", next.encrypt(cr.vault.decrypt(v, bound), bound), s.get("id"));
                    k++;
                }
            // trigger events waiting to start a run (run review S20: kept encrypted until they start or are set aside)
            for (Map<String, Object> s : db.query("SELECT id, event FROM trigger_pending WHERE event IS NOT NULL")) {
                if (!(s.get("event") instanceof String v) || v.isEmpty()) continue;
                String bound = "trigger_pending:" + s.get("id");
                db.update("UPDATE trigger_pending SET event = ? WHERE id = ?", next.encrypt(cr.vault.decrypt(v, bound), bound), s.get("id"));
                k++;
            }
            // manage review V6: deleted credentials kept restorable
            k += CredentialTrash.reencrypt(db, cr.vault, next);
            // manage review V3: the rows modules keep encrypted (registered hooks)
            for (VaultRotationHooks.Hook h : VaultRotationHooks.all()) k += h.inTransaction(db, cr.vault, next);
            return k;
        });
        // the configuration files (database, HTTPS certificate, modules' own) are prepared and swapped by switchKey
        return n;
    }
}
