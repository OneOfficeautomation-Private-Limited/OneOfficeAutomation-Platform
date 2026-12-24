package com.oneofficeautomation.controlroom.vault;

import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.sdk.OoaException;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;

import static com.oneofficeautomation.controlroom.ControlRoom.*;
import com.oneofficeautomation.controlroom.ControlRoom.User;

/**
 * Manage review V8: a credential's expiry date and its Disabled flag do something. Once a day, the owner of a credential
 * that expires within vault_expiry_notice_days (Settings, default 14; 0 turns reminders off) is told by e-mail, and
 * again once it has expired, with the folder's owners; each reminder is sent once per expiry date. A disabled credential
 * is never given to a run; with vault_refuse_expired on, neither is an expired one. When someone else changes or deletes
 * a credential, its owner is told. The same daily pass removes deleted credentials whose days are up (V6).
 */
public final class VaultCare {
    private final ControlRoom cr;
    private final Db db;
    private volatile Instant lastPass = Instant.EPOCH;

    public VaultCare(ControlRoom cr) { this.cr = cr; this.db = cr.db; }

    /** Refuses a disabled credential, and an expired one when Settings says so; the refusal is audited for the run. */
    public void checkUsable(String folder, String name, String actor, String ref, Map<String, Object> auditDetails) {
        Map<String, Object> m = db.one("SELECT disabled, expires FROM credential_meta WHERE locker = ? AND name = ?", folder, name);
        if (m == null) return;
        if (Boolean.TRUE.equals(m.get("disabled"))) {
            cr.audit.record(actor, "credential.read", "credential", ref, withReason(auditDetails, "disabled"), "denied", null);
            throw new OoaException("VAULT.DISABLED", "Credential " + folder + "/" + name + " is turned off", "Ask its owner to turn it on again in Credential vault (Details), or use another credential.");
        }
        if (cr.platform.intSetting("vault_refuse_expired") == 1 && m.get("expires") instanceof String e && !e.isBlank() && e.compareTo(today().toString()) < 0) {
            cr.audit.record(actor, "credential.read", "credential", ref, withReason(auditDetails, "expired " + e), "denied", null);
            throw new OoaException("VAULT.EXPIRED", "Credential " + folder + "/" + name + " expired on " + e, "Store the new value and a new expiry date in Credential vault; Settings refuses expired credentials to runs.");
        }
    }

    private static Map<String, Object> withReason(Map<String, Object> d, String why) {
        Map<String, Object> m = new LinkedHashMap<>(d == null ? Map.of() : d);
        m.put("refused", why);
        return m;
    }

    static LocalDate today() { return LocalDate.now(ZoneOffset.UTC); }

    /** Tells a credential's owner that someone else changed it (by e-mail, when e-mail is set up). */
    public static void tellOwner(ControlRoom cr, String owner, User by, String ref, String what) {
        if (owner == null || owner.isBlank() || owner.equals(by.username())) return;
        try { cr.mailPeople(List.of(owner), "Your credential " + ref + " was " + what.replaceAll(" .*", ""), "The credential " + ref + " that you own was " + what + " by " + by.username() + ".\n\n"
                + "If you did not expect this, look at the Audit trail and talk to the vault folder's owners.", "credential", ref); }
        catch (RuntimeException ignored) { /* a notice never fails the change */ }
    }

    /** A shared value was stored by someone: its owner is told when that was someone else. */
    public void valueChanged(User by, String folder, String name, String attribute) {
        Map<String, Object> m = db.one("SELECT owner FROM credential_meta WHERE locker = ? AND name = ?", folder, name);
        if (m != null) tellOwner(cr, (String) m.get("owner"), by, folder + "/" + name, "changed (a new value for " + attribute + ")");
    }

    /** Called by the server clock: at most once an hour, the daily work (reminders once per expiry date, the deleted list). */
    public void tickIfDue() {
        if (Duration.between(lastPass, now()).toMinutes() < 60) return;
        lastPass = now();
        remind();
        cr.vaultAdmin.trash.purgeExpired();
    }

    /** Sends the reminders that are due; returns how many credentials were reminded about. */
    public int remind() {
        int days = cr.platform.intSetting("vault_expiry_notice_days");
        if (days <= 0) return 0;
        LocalDate today = today();
        String soonUntil = today.plusDays(days).toString();
        int n = 0;
        for (Map<String, Object> m : db.query("SELECT locker, name, owner, expires, expiry_notified FROM credential_meta WHERE expires IS NOT NULL AND expires <> '' AND expires <= ?", soonUntil)) {
            String e = String.valueOf(m.get("expires"));
            boolean expired = e.compareTo(today.toString()) < 0;
            String mark = (expired ? "expired:" : "soon:") + e;
            if (mark.equals(m.get("expiry_notified"))) continue;
            String ref = m.get("locker") + "/" + m.get("name");
            Set<String> to = new LinkedHashSet<>();
            if (m.get("owner") instanceof String o && !o.isBlank()) to.add(o);
            Map<String, Object> l = db.one("SELECT owners FROM lockers WHERE name = ?", m.get("locker"));
            if (l != null) to.addAll(csv(l.get("owners")));
            String subject = expired ? "Credential expired: " + ref : "Credential expires soon: " + ref;
            String body = "The credential " + ref + (expired ? " expired on " : " expires on ") + e + ".\n\n"
                    + "Store its new value and the next expiry date in Credential vault." + (expired && cr.platform.intSetting("vault_refuse_expired") == 1 ? " Until then runs that use it are refused." : "");
            if (!to.isEmpty()) cr.mailPeople(to, subject, body, "credential", ref);
            db.update("UPDATE credential_meta SET expiry_notified = ? WHERE locker = ? AND name = ?", mark, m.get("locker"), m.get("name"));
            cr.audit.record("system", expired ? "credential.expired_notice" : "credential.expiry_notice", "credential", ref, Map.of("expires", e, "to", new ArrayList<>(to)), "ok", null);
            n++;
        }
        return n;
    }
}
