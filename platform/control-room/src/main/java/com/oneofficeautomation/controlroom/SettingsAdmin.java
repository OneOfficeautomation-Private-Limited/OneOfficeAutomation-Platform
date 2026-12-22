package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Settings administration beyond saving (Manage review PL2, PL3, 22 Dec 2026).
 * <p>
 * PL2 guarded settings: a change that weakens protection (two-step sign-in off or for fewer roles, account lockout off,
 * the address allow-list cleared, log forwarding cleared, webhooks to private or plain-http addresses allowed) is saved
 * only with a confirmation that names what it exposes and the administrator's password typed again (people who sign in
 * through single sign-on or the directory: a sign-in in the last 15 minutes). The other administrators are told (bell and,
 * when mail is set up, e-mail) and the audit trail records it.
 * <p>
 * PL3 each setting's earlier values come from the audit trail (settings.update keeps was and now); a setting can be put
 * back to an earlier value or its default (through the normal save, so checks and guards apply), and the settings can be
 * exported to a file and imported in another environment (install-own settings left out; a dry run lists the changes).
 */
public final class SettingsAdmin {
    public static final String EXPORT_FORMAT = "ooa-settings-1";
    /** How recent a single sign-on or directory sign-in must be to stand in for the password. */
    static final Duration FRESH = Duration.ofMinutes(15);

    private final ControlRoom cr;
    private final Platform platform;
    private final Db db;

    SettingsAdmin(ControlRoom cr, Platform platform) { this.cr = cr; this.platform = platform; this.db = cr.db; }

    // ---------------------------------------------------------------- PL2 guarded settings

    /** What the changes expose, one sentence each (empty: nothing guarded). */
    static List<String> exposures(Map<String, Object> current, Map<String, Object> changes) {
        List<String> out = new ArrayList<>();
        if (num(changes, "mfa_required") == 0 && changes.containsKey("mfa_required") && num(current, "mfa_required") != 0)
            out.add("Two-step sign-in is no longer required: a stolen password alone signs in.");
        if (changes.containsKey("mfa_required_roles") && num(changes.containsKey("mfa_required") ? changes : current, "mfa_required") == 3) {
            Set<String> was = words(current.get("mfa_required_roles")), now = words(changes.get("mfa_required_roles"));
            was.removeAll(now);
            if (!was.isEmpty()) out.add("Two-step sign-in is no longer required for " + String.join(", ", was) + ".");
        }
        if (changes.containsKey("lockout_attempts") && num(changes, "lockout_attempts") == 0 && num(current, "lockout_attempts") != 0)
            out.add("Accounts are never locked after wrong passwords: passwords can be guessed without limit.");
        if (cleared(current, changes, "ip_allow_list")) out.add("The address allow-list is cleared: One CommandCenter can be reached from any address.");
        if (cleared(current, changes, "syslog_target")) out.add("Audit entries are no longer forwarded to syslog.");
        if (cleared(current, changes, "siem_https_url")) out.add("Audit entries are no longer forwarded to the SIEM collector.");
        if (changes.containsKey("events_allow_private") && num(changes, "events_allow_private") != 0 && num(current, "events_allow_private") == 0)
            out.add("Event subscriptions may send events to any private or internal address on your network.");
        if (changes.containsKey("events_allow_http") && num(changes, "events_allow_http") != 0 && num(current, "events_allow_http") == 0)
            out.add("Event subscriptions may send events over plain http, unencrypted.");
        return out;
    }

    private static boolean cleared(Map<String, Object> current, Map<String, Object> changes, String k) {
        return changes.containsKey(k) && String.valueOf(changes.get(k) == null ? "" : changes.get(k)).isBlank()
            && !String.valueOf(current.get(k) == null ? "" : current.get(k)).isBlank();
    }

    private static long num(Map<String, Object> m, String k) {
        Object v = m.get(k);
        if (v instanceof Number n) return n.longValue();
        try { return v == null ? 0 : Long.parseLong(String.valueOf(v).trim()); } catch (NumberFormatException e) { return 0; }
    }

    private static Set<String> words(Object v) {
        Set<String> out = new TreeSet<>();
        for (String w : String.valueOf(v == null ? "" : v).split("[,;\\s]+")) if (!w.isBlank()) out.add(w.trim());
        return out;
    }

    /**
     * Called by Platform.updateSettings with the checked changes before they are saved: refuses a guarded change that is not
     * confirmed ({"password": ...} in _confirm), and returns what it exposes, to tell the others after the save.
     */
    @SuppressWarnings("unchecked")
    List<String> guard(User by, Map<String, Object> clean, Object confirm, String ip) {
        List<String> exp = exposures(platform.settings(), clean);
        if (exp.isEmpty()) return exp;
        if (!(confirm instanceof Map<?, ?> c))
            throw new OoaException("CR.CONFIRM", "This change weakens protection: " + String.join(" ", exp),
                "Confirm it with your password; the other administrators are told.", false, Map.of("exposures", exp, "guarded", true));
        reauth(by, (String) ((Map<String, Object>) c).get("password"), ip);
        return exp;
    }

    /** The administrator's password typed again, or a recent single sign-on / directory sign-in. */
    void reauth(User by, String password, String ip) {
        Map<String, Object> r = db.one("SELECT * FROM users WHERE id = ?", by.id());
        if (r == null) throw new OoaException("CR.FORBIDDEN", "You may not change this setting", "Sign in again.");
        if (by.sso() || r.get("sso_subject") != null || r.get("directory") != null) {
            Object last = r.get("last_login");
            if (last != null && Instant.parse(last.toString()).isAfter(platformNow().minus(FRESH))) return;
            throw new OoaException("CR.REAUTH_NEEDED", "This change needs a recent sign-in, and you sign in through single sign-on or the directory",
                "Sign out and sign in again, then save within 15 minutes.");
        }
        Object lu = r.get("locked_until");
        if (lu != null && Instant.parse(lu.toString()).isAfter(platformNow()))
            throw new OoaException("CR.LOCKED_OUT", "Too many wrong passwords; try again after " + lu, "Wait until then, or ask another administrator to unlock your account.");
        if (password == null || password.isEmpty() || !Security.verifyPassword(password.toCharArray(), (String) r.get("password_hash"))) {
            cr.countFailedSignIn(r, ip);
            cr.audit.record(by.username(), "settings.guarded_change", "settings", null, Map.of("password_confirmed", false), "denied", ip);
            throw new OoaException("CR.REAUTH_FAILED", "Wrong password", "Type the password you sign in with; after several wrong tries your account is locked for a while.");
        }
        db.update("UPDATE users SET failed = 0 WHERE id = ?", by.id());
    }

    private Instant platformNow() { return ControlRoom.now(); }

    /** After a guarded change is saved: the audit trail, and a notice to every other administrator. */
    void told(User by, Map<String, Object> clean, List<String> exp, String ip) {
        if (exp.isEmpty()) return;
        cr.audit.record(by.username(), "settings.guarded_change", "settings", String.join(",", clean.keySet()), Map.of("exposures", exp, "password_confirmed", true), "ok", ip);
        List<String> others = new ArrayList<>(), mail = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT * FROM users WHERE enabled = TRUE")) {
            User u = ControlRoom.user(r);
            if (u.username().equals(by.username()) || !cr.can(u, "settings.manage")) continue;
            others.add(u.username());
            if (r.get("email") != null && !String.valueOf(r.get("email")).isBlank()) mail.add(String.valueOf(r.get("email")).trim());
        }
        if (others.isEmpty()) return;
        String text = by.username() + " changed protected settings (" + String.join(", ", clean.keySet()) + "): " + String.join(" ", exp);
        Map<String, Object> alert = new LinkedHashMap<>();
        alert.put("rule", "Protected setting changed"); alert.put("kind", "settings_guarded"); alert.put("severity", "warning");
        alert.put("subject", String.join(", ", clean.keySet())); alert.put("message", text); alert.put("link", "#/settings"); alert.put("to", others);
        try { cr.events.emit("alert.raised", alert); } catch (RuntimeException ignored) { /* the audit trail has it */ }
        if (!mail.isEmpty() && cr.mailer.configured())
            try { cr.mailer.send(mail, "ONEOFFICEAUTOMATION: protected settings changed", text + "\n\nSee Manage > Settings and the audit trail (settings.guarded_change)."); }
            catch (RuntimeException ignored) { /* the bell and the audit trail have it */ }
    }

    // ---------------------------------------------------------------- PL3 history, revert, reset, export, import

    /** A setting's earlier values, newest first (at most 50): when, who, was and now. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> history(User by, String name) {
        cr.require(by, "settings.manage", "see the settings");
        if (name == null || !Platform.DEFAULTS.containsKey(name)) throw new OoaException("CR.BAD_INPUT", "Unknown setting '" + name + "'", "Give the setting's name, as Settings shows it under each field.");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> a : db.query("SELECT ts, actor, details FROM audit WHERE action = 'settings.update' AND details LIKE ? ORDER BY seq DESC", "%\"" + name + "\"%")) {
            Object d;
            try { d = JsonLite.parse(String.valueOf(a.get("details"))); } catch (RuntimeException e) { continue; }
            if (!(d instanceof Map<?, ?> m) || !(m.get(name) instanceof Map<?, ?> wn)) continue;
            Map<String, Object> h = new LinkedHashMap<>();
            h.put("at", a.get("ts")); h.put("by", a.get("actor")); h.put("was", wn.get("was")); h.put("now", wn.get("now"));
            out.add(h);
            if (out.size() >= 50) break;
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("name", name); res.put("value", platform.setting(name)); res.put("default", platform.defaultOf(name)); res.put("history", out);
        return res;
    }

    /** Puts a setting back to its default ({"name", "default": true}) or to an earlier value ({"name", "value"}); guards apply. */
    public Map<String, Object> reset(User by, Map<String, Object> body, String ip) {
        cr.require(by, "settings.manage", "change settings");
        String name = body.get("name") == null ? null : String.valueOf(body.get("name"));
        if (name == null || !Platform.DEFAULTS.containsKey(name)) throw new OoaException("CR.BAD_INPUT", "Unknown setting '" + name + "'", "Give the setting's name, as Settings shows it under each field.");
        Map<String, Object> change = new LinkedHashMap<>();
        change.put(name, Boolean.TRUE.equals(body.get("default")) ? platform.defaultOf(name) : body.get("value"));
        if (body.get("_confirm") != null) change.put("_confirm", body.get("_confirm"));
        return platform.updateSettingsGuarded(by, change, ip);
    }

    /** Every setting but those that belong to this install (its address, folders), for another environment. */
    public Map<String, Object> export(User by) {
        cr.require(by, "settings.manage", "export the settings");
        Map<String, Object> s = new TreeMap<>(platform.settings());
        TenantMove.OWN_SETTINGS.forEach(s::remove);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("format", EXPORT_FORMAT); out.put("exported", ControlRoom.now().toString()); out.put("settings", s);
        return out;
    }

    /**
     * Imports an export: only known settings that differ, never this install's own. With dry_run the differences are listed
     * and nothing is saved; otherwise they are saved as one change (checks and guards apply, _confirm passes through).
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> importSettings(User by, Map<String, Object> body, String ip) {
        cr.require(by, "settings.manage", "import settings");
        if (!EXPORT_FORMAT.equals(body.get("format")) || !(body.get("settings") instanceof Map<?, ?> in))
            throw new OoaException("CR.BAD_INPUT", "This is not a settings export", "Choose a file made with Export settings in Manage > Settings.");
        Map<String, Object> current = platform.settings();
        Map<String, Object> diff = new LinkedHashMap<>();
        List<String> skipped = new ArrayList<>();
        for (var e : ((Map<String, Object>) in).entrySet()) {
            String k = e.getKey();
            if (!Platform.DEFAULTS.containsKey(k) || TenantMove.OWN_SETTINGS.contains(k) || k.startsWith("otlp_")) { skipped.add(k); continue; }
            if (!String.valueOf(current.get(k)).equals(String.valueOf(e.getValue()))) diff.put(k, e.getValue());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> changes = new ArrayList<>();
        for (var e : diff.entrySet()) changes.add(Map.of("name", e.getKey(), "was", String.valueOf(current.get(e.getKey())), "now", String.valueOf(e.getValue())));
        out.put("changes", changes); out.put("skipped", skipped); out.put("exposures", exposures(current, diff));
        if (Boolean.TRUE.equals(body.get("dry_run")) || diff.isEmpty()) { out.put("saved", false); return out; }
        Map<String, Object> save = new LinkedHashMap<>(diff);
        if (body.get("_confirm") != null) save.put("_confirm", body.get("_confirm"));
        platform.updateSettingsGuarded(by, save, ip);
        out.put("saved", true);
        return out;
    }
}
