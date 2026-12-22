package com.oneofficeautomation.controlroom.vault;

import com.oneofficeautomation.controlroom.module.Times;
import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.Vault;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

import static com.oneofficeautomation.controlroom.ControlRoom.*;
import com.oneofficeautomation.controlroom.ControlRoom.User;

/**
 * Manage review V6: deleting a credential asks where it is used and why, and keeps it restorable. The credential's
 * details and every value (encrypted as they were, bound to the same name, so nothing is decrypted on the way) move to
 * credential_trash and credential_trash_values; Restore puts them back while the name is free. Deleted credentials are
 * removed for good after vault_trash_days (Settings, default 30). A key rotation and a tenant move carry the kept values.
 */
public final class CredentialTrash {
    private final ControlRoom cr;
    private final Db db;

    public CredentialTrash(ControlRoom cr) { this.cr = cr; this.db = cr.db; }

    private Map<String, Object> locker(String name) {
        Map<String, Object> l = db.one("SELECT * FROM lockers WHERE name = ?", name);
        if (l == null) throw notFound("Vault folder " + name);
        return l;
    }

    static String reason(Object r) {
        String s = r == null ? "" : String.valueOf(r).strip();
        if (s.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Say why the credential is deleted", "Type a short reason; it is kept in the audit trail and with the deleted credential.");
        if (s.length() > 1000) throw new OoaException("CR.BAD_INPUT", "A reason is at most 1,000 characters", "Shorten the reason.");
        return s;
    }

    /**
     * Moves a whole credential to the deleted list. In use (an agent, trigger, mail account, model connection, outside
     * tool names it), it is refused unless inUseOk. Returns {id, used_in}.
     */
    public Map<String, Object> delete(User by, String folder, String name, Object why, boolean inUseOk, String ip) {
        Map<String, Object> l = locker(folder);
        if (!cr.canChangeCredential(by, l, name)) throw denied("delete this credential");
        String reason = reason(why);
        Map<String, Object> meta = db.one("SELECT * FROM credential_meta WHERE locker = ? AND name = ?", folder, name);
        if (meta == null && db.one("SELECT name FROM credentials WHERE locker = ? AND name = ? LIMIT 1", folder, name) == null) throw notFound("Credential " + folder + "/" + name);
        List<Map<String, Object>> used = VaultUsage.whereUsed(db, folder, name);
        if (!used.isEmpty() && !inUseOk) throw new OoaException("CR.IN_USE", folder + "/" + name + " is used by " + used.size() + " item" + (used.size() == 1 ? "" : "s"),
                "Open Where used to see them; change them first, or delete anyway (they fail until the credential is restored or made again).");
        String tid = id("ctr");
        cr.vault.sealing(() -> db.tx(() -> {
            Map<String, Object> m = new LinkedHashMap<>();
            if (meta != null) for (String k : List.of("owner", "description", "user_attributes", "attributes_info", "expires", "disabled", "created"))
                m.put(k, meta.get(k) instanceof Instant i ? i.toString() : meta.get(k) == null ? null : String.valueOf(meta.get(k)));
            db.update("INSERT INTO credential_trash (id, locker, name, deleted, deleted_by, reason, meta) VALUES (?,?,?,?,?,?,?)", tid, folder, name, now(), by.username(), reason, JsonLite.write(m));
            for (Map<String, Object> c : db.query("SELECT attribute, ciphertext, updated, updated_by FROM credentials WHERE locker = ? AND name = ?", folder, name))
                db.update("INSERT INTO credential_trash_values (id, trash_id, locker, name, attribute, username, ciphertext, updated, updated_by) VALUES (?,?,?,?,?,?,?,?,?)",
                        id("ctv"), tid, folder, name, c.get("attribute"), null, c.get("ciphertext"), Times.of(c.get("updated")), c.get("updated_by"));
            for (Map<String, Object> c : db.query("SELECT attribute, username, ciphertext, updated FROM credential_user_values WHERE locker = ? AND name = ?", folder, name))
                db.update("INSERT INTO credential_trash_values (id, trash_id, locker, name, attribute, username, ciphertext, updated, updated_by) VALUES (?,?,?,?,?,?,?,?,?)",
                        id("ctv"), tid, folder, name, c.get("attribute"), c.get("username"), c.get("ciphertext"), Times.of(c.get("updated")), c.get("username"));
            db.update("DELETE FROM credentials WHERE locker = ? AND name = ?", folder, name);
            db.update("DELETE FROM credential_user_values WHERE locker = ? AND name = ?", folder, name);
            db.update("DELETE FROM credential_meta WHERE locker = ? AND name = ?", folder, name);
            return null;
        }));
        Map<String, Object> det = new LinkedHashMap<>();
        det.put("reason", reason); det.put("restorable_days", days());
        if (!used.isEmpty()) det.put("used_in", used.stream().map(u -> u.get("kind") + ":" + u.get("name")).toList());
        cr.audit.record(by.username(), "credential.delete_all", "credential", folder + "/" + name, det, "ok", ip);
        VaultCare.tellOwner(cr, meta == null ? null : (String) meta.get("owner"), by, folder + "/" + name, "deleted (" + reason + "); it can be restored for " + days() + " days");
        return Map.of("id", tid, "used_in", VaultUsage.seen(cr, by, used));
    }

    /** Several credentials in one call: each is deleted or gives its error. items are {locker, name}. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> deleteMany(User by, List<Object> items, Object why, boolean inUseOk, String ip) {
        reason(why);
        if (items == null || items.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Choose the credentials to delete", "Tick one or more credentials first.");
        if (items.size() > 500) throw new OoaException("CR.BAD_INPUT", "At most 500 credentials at once", "Delete them in smaller groups.");
        List<Map<String, Object>> done = new ArrayList<>(), failed = new ArrayList<>();
        for (Object o : items) {
            Map<String, Object> it = o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
            String folder = String.valueOf(it.get("locker")), name = String.valueOf(it.get("name"));
            try { delete(by, folder, name, why, inUseOk, ip); done.add(Map.of("locker", folder, "name", name)); }
            catch (OoaException e) { failed.add(Map.of("locker", folder, "name", name, "code", e.code(), "message", String.valueOf(e.getMessage()))); }
        }
        return Map.of("deleted", done, "failed", failed);
    }

    public int days() { return Math.max(1, cr.platform.intSetting("vault_trash_days")); }

    private boolean maySee(User by, Map<String, Object> t) {
        Map<String, Object> l = db.one("SELECT * FROM lockers WHERE name = ?", t.get("locker"));
        if (l == null) return false;
        String role = cr.lockerRole(by, l);
        return "owner".equals(role) || "manager".equals(role) || ("participant".equals(role) && by.username().equals(t.get("deleted_by")));
    }

    /** The deleted credentials the caller may restore, newest first, with when each goes for good. */
    public List<Map<String, Object>> list(User by) {
        List<Map<String, Object>> out = new ArrayList<>();
        int days = days();
        for (Map<String, Object> t : db.query("SELECT id, locker, name, deleted, deleted_by, reason FROM credential_trash ORDER BY deleted DESC")) {
            if (!maySee(by, t)) continue;
            Map<String, Object> m = new LinkedHashMap<>(t);
            m.put("purge_after", Instant.parse(String.valueOf(t.get("deleted"))).plus(Duration.ofDays(days)).toString());
            m.put("values", cr.count("SELECT COUNT(*) AS n FROM credential_trash_values WHERE trash_id = ?", t.get("id")));
            m.put("name_taken", db.one("SELECT name FROM credential_meta WHERE locker = ? AND name = ?", t.get("locker"), t.get("name")) != null
                    || db.one("SELECT name FROM credentials WHERE locker = ? AND name = ? LIMIT 1", t.get("locker"), t.get("name")) != null);
            out.add(m);
        }
        return out;
    }

    private Map<String, Object> entry(User by, String id) {
        Map<String, Object> t = db.one("SELECT * FROM credential_trash WHERE id = ?", id);
        if (t == null || !maySee(by, t)) throw notFound("Deleted credential");
        return t;
    }

    /** Puts a deleted credential back, with its values and details, while its name is free. */
    @SuppressWarnings("unchecked")
    public void restore(User by, String id, String ip) {
        Map<String, Object> t = entry(by, id);
        String folder = (String) t.get("locker"), name = (String) t.get("name");
        if (db.one("SELECT name FROM credential_meta WHERE locker = ? AND name = ?", folder, name) != null
                || db.one("SELECT name FROM credentials WHERE locker = ? AND name = ? LIMIT 1", folder, name) != null)
            throw new OoaException("CR.CONFLICT", "A credential named " + folder + "/" + name + " exists again", "Delete or rename the new one first, then restore this one.");
        Map<String, Object> m = t.get("meta") == null ? Map.of() : (Map<String, Object>) JsonLite.parse((String) t.get("meta"));
        int n = cr.vault.sealing(() -> db.tx(() -> {
            db.update("INSERT INTO credential_meta (locker, name, owner, description, user_attributes, attributes_info, expires, disabled, created) VALUES (?,?,?,?,?,?,?,?,?)",
                    folder, name, m.getOrDefault("owner", by.username()), m.get("description"), m.get("user_attributes"), m.get("attributes_info"), m.get("expires"),
                    "true".equals(String.valueOf(m.get("disabled"))), instant(m.get("created")));
            int k = 0;
            for (Map<String, Object> v : db.query("SELECT * FROM credential_trash_values WHERE trash_id = ?", id)) {
                if (v.get("username") == null)
                    db.update("INSERT INTO credentials (locker, name, attribute, ciphertext, updated, updated_by) VALUES (?,?,?,?,?,?)", folder, name, v.get("attribute"), v.get("ciphertext"),
                            instant(v.get("updated")), v.get("updated_by"));
                else db.update("INSERT INTO credential_user_values (locker, name, attribute, username, ciphertext, updated) VALUES (?,?,?,?,?,?)", folder, name, v.get("attribute"), v.get("username"),
                            v.get("ciphertext"), instant(v.get("updated")));
                k++;
            }
            db.update("DELETE FROM credential_trash_values WHERE trash_id = ?", id);
            db.update("DELETE FROM credential_trash WHERE id = ?", id);
            return k;
        }));
        cr.audit.record(by.username(), "credential.restore", "credential", folder + "/" + name, Map.of("values", n, "deleted_by", String.valueOf(t.get("deleted_by"))), "ok", ip);
    }

    private static Instant instant(Object v) {
        try { return v == null ? now() : Instant.parse(String.valueOf(v)); } catch (RuntimeException e) { return now(); }
    }

    /** Removes a deleted credential for good now (before its days are up). */
    public void purge(User by, String id, String ip) {
        Map<String, Object> t = entry(by, id);
        db.tx(() -> { db.update("DELETE FROM credential_trash_values WHERE trash_id = ?", id); db.update("DELETE FROM credential_trash WHERE id = ?", id); return null; });
        cr.audit.record(by.username(), "credential.purge", "credential", t.get("locker") + "/" + t.get("name"), null, "ok", ip);
    }

    /** Removes every deleted credential of a folder (the folder itself is being deleted). */
    public int purgeFolder(String folder) {
        int n = 0;
        for (Map<String, Object> t : db.query("SELECT id FROM credential_trash WHERE locker = ?", folder)) {
            db.update("DELETE FROM credential_trash_values WHERE trash_id = ?", t.get("id"));
            n += db.update("DELETE FROM credential_trash WHERE id = ?", t.get("id"));
        }
        return n;
    }

    /** Daily: deleted credentials older than vault_trash_days go for good. Returns how many. */
    public int purgeExpired() {
        Instant cut = now().minus(Duration.ofDays(days()));
        int n = 0;
        for (Map<String, Object> t : db.query("SELECT id, locker, name FROM credential_trash WHERE deleted < ?", cut)) {
            db.update("DELETE FROM credential_trash_values WHERE trash_id = ?", t.get("id"));
            n += db.update("DELETE FROM credential_trash WHERE id = ?", t.get("id"));
        }
        if (n > 0) cr.audit.record("system", "credential.purged", "vault", null, Map.of("removed", n, "days", days()), "ok", null);
        return n;
    }

    /** Re-encrypts the kept values with next (inside the key rotation's transaction). */
    public static int reencrypt(Db db, Vault current, Vault next) {
        int k = 0;
        for (Map<String, Object> v : db.query("SELECT id, locker, name, attribute, username, ciphertext FROM credential_trash_values")) {
            String ref = v.get("locker") + "/" + v.get("name") + "/" + v.get("attribute");
            String bound = v.get("username") == null ? ref : VaultAdmin.userBound(ref, (String) v.get("username"));
            db.update("UPDATE credential_trash_values SET ciphertext = ? WHERE id = ?", next.encrypt(current.decrypt((String) v.get("ciphertext"), bound), bound), v.get("id"));
            k++;
        }
        return k;
    }
}
