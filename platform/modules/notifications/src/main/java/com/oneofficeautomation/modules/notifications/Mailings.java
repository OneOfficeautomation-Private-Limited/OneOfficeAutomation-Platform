package com.oneofficeautomation.modules.notifications;

import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.sdk.OoaException;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Notification e-mails (G2 N3, 16 Dec 2026; docs/design/notifications-architecture.md): "e-mail at once" for the events
 * a person chose, and a summary e-mail every hour or every day with what they chose for the summary. Both go through
 * the workspace's mail account an administrator picks (setting notification_mail_account); until one is picked,
 * nothing is sent. Each person chooses how often their summary comes (off, hourly, daily; the workspace default is
 * notification_summary_default) in table notification_mail; daily summaries go at notification_summary_hour in the
 * workspace's time zone (default_time_zone, else the server's).
 */
public final class Mailings {
    public static final List<String> EVERY = List.of("off", "hourly", "daily");
    /** At most this many notifications are listed in one summary. */
    static final int SUMMARY_MAX = 50;

    private final ModuleContext ctx;
    private final Db db;
    private final Notifications notifications;

    Mailings(ModuleContext ctx, Notifications notifications) { this.ctx = ctx; this.db = ctx.db(); this.notifications = notifications; }

    /** The account notification e-mails go through, or null when none is picked. */
    public String account() {
        Object v = ctx.setting("notification_mail_account");
        return v == null || String.valueOf(v).isBlank() ? null : String.valueOf(v).trim();
    }

    /** Whether e-mail can go out: an account is picked and it can send. */
    public boolean ready() {
        String a = account();
        if (a == null) return false;
        for (Map<String, Object> s : ctx.mailSenders()) if (a.equals(s.get("id")) || a.equals(s.get("name"))) return Boolean.TRUE.equals(s.get("can_send"));
        return false;
    }

    // ---------- a person's summary ----------

    /** How often this person's summary comes: their own choice, else the workspace's default. */
    public String every(User u) {
        Map<String, Object> r = db.one("SELECT every FROM notification_mail WHERE username = ?", u.username());
        if (r != null) return String.valueOf(r.get("every"));
        String d = String.valueOf(ctx.setting("notification_summary_default"));
        return EVERY.contains(d) ? d : "daily";
    }

    /** What the cog shows about e-mail: whether it can go out, the person's address and their summary choice. */
    public Map<String, Object> mine(User u) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ready", ready());
        Map<String, Object> row = db.one("SELECT email FROM users WHERE username = ?", u.username());
        m.put("has_address", row != null && row.get("email") != null && !String.valueOf(row.get("email")).isBlank());
        m.put("summary_every", every(u));
        m.put("summary_hour", ctx.intSetting("notification_summary_hour"));
        return m;
    }

    /** A person changes how often their summary comes. */
    public void setEvery(User u, Object value) {
        String v = value == null ? "" : String.valueOf(value);
        if (!EVERY.contains(v)) throw new OoaException("CR.BAD_INPUT", "The summary comes off, hourly or daily", "Choose one of: " + String.join(", ", EVERY));
        Instant now = ControlRoom.now();
        if (db.update("UPDATE notification_mail SET every = ?, updated = ? WHERE username = ?", v, now, u.username()) == 0)
            db.update("INSERT INTO notification_mail (username, every, last_sent, updated) VALUES (?,?,?,?)", u.username(), v, now, now);
    }

    /** For administrators: the accounts that can be picked, and the current mail settings. */
    public Map<String, Object> settings(User by) {
        ctx.require(by, "settings.manage", "choose the mail account for notification e-mails");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("accounts", ctx.mailSenders());
        m.put("account", account());
        m.put("ready", ready());
        return m;
    }

    // ---------- sending ----------

    /** The people (with an address) the e-mail of one notification may reach, with their resolved choices. */
    private List<Map.Entry<String, Preferences.Choice>> people(Map<String, Object> n) {
        List<Map.Entry<String, Preferences.Choice>> out = new ArrayList<>();
        String event = String.valueOf(n.get("event"));
        for (Map<String, Object> r : db.query("SELECT username, email FROM users WHERE enabled = TRUE")) {
            if (r.get("email") == null || String.valueOf(r.get("email")).isBlank()) continue;
            User u = ctx.activeUser(String.valueOf(r.get("username")));
            if (u == null || !notifications.visible(u, n)) continue;
            Preferences.Choice c = notifications.preferences.forPerson(u).get(event);
            if (c != null) out.add(Map.entry(String.valueOf(r.get("email")), c));
        }
        return out;
    }

    /** One small daemon thread for the process: e-mail at once never holds up the bell. */
    private static final ExecutorService OUT = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ooa-notification-mail");
        t.setDaemon(true);
        return t;
    });
    /** Tests send in the caller's thread. */
    public boolean inline = false;

    /** E-mail at once for a notification just kept, on the mail thread (nothing when no account is picked). */
    void later(String notificationId) {
        if (account() == null) return;
        Runnable job = () -> {
            try { now(notificationId); }
            catch (RuntimeException e) { ctx.audit("system", "notification.mail", "notifications", notificationId, String.valueOf(e.getMessage()), "failed", null); }
        };
        if (inline) job.run(); else OUT.execute(job);
    }

    /** Right after a notification is kept: e-mail at once to the people who chose it (one e-mail, each person in To). */
    void now(String notificationId) {
        String account = account();
        if (account == null) return;
        Map<String, Object> n = db.one("SELECT * FROM notifications WHERE id = ?", notificationId);
        if (n == null) return;
        List<String> to = new ArrayList<>();
        for (Map.Entry<String, Preferences.Choice> p : people(n)) if (p.getValue().emailNow() && !to.contains(p.getKey())) to.add(p.getKey());
        // one e-mail per person, so no one sees the others' addresses
        for (String addr : to) send(account, List.of(addr), String.valueOf(n.get("title")), body(List.of(n), null), "notification " + n.get("event"));
    }

    /**
     * The summaries that are due (the module's clock, every five minutes on the leader): for each person with an
     * address whose summary is hourly, or daily and the hour has come, the notifications they chose for the summary
     * since the last one. Nothing new: no e-mail, and the time moves on.
     */
    public int summaries() {
        String account = account();
        if (account == null) return 0;
        Instant now = ControlRoom.now();
        int sent = 0;
        String dflt = String.valueOf(ctx.setting("notification_summary_default"));
        for (Map<String, Object> r : db.query("SELECT u.username, u.email, m.every, m.last_sent FROM users u LEFT JOIN notification_mail m ON m.username = u.username WHERE u.enabled = TRUE")) {
            if (r.get("email") == null || String.valueOf(r.get("email")).isBlank()) continue;
            String user = String.valueOf(r.get("username"));
            String every = r.get("every") != null ? String.valueOf(r.get("every")) : EVERY.contains(dflt) ? dflt : "daily";
            Instant last = r.get("last_sent") == null ? null : instant(r.get("last_sent"));
            if (last == null) {   // a first look: the summary starts from now, nothing older is sent
                if (r.get("every") == null) db.update("INSERT INTO notification_mail (username, every, last_sent, updated) VALUES (?,?,?,?)", user, every, now, now);
                else db.update("UPDATE notification_mail SET last_sent = ? WHERE username = ?", now, user);
                continue;
            }
            if (!due(every, last, now)) continue;
            User u = ctx.activeUser(user);
            if (u == null) continue;
            Map<String, Preferences.Choice> mine = notifications.preferences.forPerson(u);
            List<Map<String, Object>> items = new ArrayList<>();
            int more = 0;
            for (Map<String, Object> n : db.query("SELECT * FROM notifications WHERE created > ? AND created <= ? ORDER BY created DESC", last, now)) {
                Preferences.Choice c = mine.get(String.valueOf(n.get("event")));
                if (c == null || !c.summary() || !notifications.visible(u, n)) continue;
                if (items.size() < SUMMARY_MAX) items.add(n); else more++;
            }
            db.update("UPDATE notification_mail SET last_sent = ? WHERE username = ?", now, user);
            if (items.isEmpty()) continue;
            String subject = items.size() + more == 1 ? "1 notification" : (items.size() + more) + " notifications";
            if (send(account, List.of(String.valueOf(r.get("email"))), "Summary: " + subject, body(items, more), "notification summary")) sent++;
        }
        return sent;
    }

    /** Whether a summary is due: hourly after an hour; daily once the day's hour has come in the workspace's time zone. */
    boolean due(String every, Instant last, Instant now) {
        if ("hourly".equals(every)) return !now.isBefore(last.plus(Duration.ofMinutes(60)).minusSeconds(30));
        if (!"daily".equals(every)) return false;
        ZonedDateTime local = now.atZone(zone());
        ZonedDateTime slot = local.withHour(Math.max(0, Math.min(23, ctx.intSetting("notification_summary_hour")))).withMinute(0).withSecond(0).withNano(0);
        if (local.isBefore(slot)) slot = slot.minusDays(1);
        return last.isBefore(slot.toInstant());
    }

    private ZoneId zone() {
        Object z = ctx.setting("default_time_zone");
        try { return z == null || String.valueOf(z).isBlank() ? ZoneId.systemDefault() : ZoneId.of(String.valueOf(z)); }
        catch (RuntimeException e) { return ZoneId.systemDefault(); }
    }

    private boolean send(String account, List<String> to, String subject, String body, String purpose) {
        try { ctx.sendMailFrom(account, to, cut(subject, 200), body, purpose); return true; }
        catch (RuntimeException e) {
            ctx.audit("system", "notification.mail", "notifications", null, String.valueOf(e.getMessage()), "failed", null);
            return false;
        }
    }

    /** The e-mail's text: each notification with its time and link, and how to change what comes. */
    String body(List<Map<String, Object>> items, Integer more) {
        String base = String.valueOf(ctx.setting("public_url") == null ? "" : ctx.setting("public_url")).replaceAll("/+$", "");
        StringBuilder b = new StringBuilder();
        for (Map<String, Object> n : items) {
            b.append("- ").append(n.get("title"));
            if (n.get("severity") != null) b.append(" (").append(n.get("severity")).append(")");
            b.append("\n  ").append(utc(n.get("created")));
            if (n.get("message") != null) b.append("\n  ").append(n.get("message"));
            if (n.get("link") != null && !base.isEmpty()) b.append("\n  ").append(base).append("/").append(n.get("link"));
            b.append("\n\n");
        }
        if (more != null && more > 0) b.append("…and ").append(more).append(" more in the console.\n\n");
        b.append("You get this e-mail because of your notification settings. To change them, open the bell in the console and choose the cog");
        b.append(base.isEmpty() ? "." : ": " + base + "/");
        return b.append("\n").toString();
    }

    /** A time as "2026-12-16 17:22 UTC". */
    static String utc(Object v) {
        Instant i = instant(v);
        return i == null ? String.valueOf(v) : java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(java.time.ZoneOffset.UTC).format(i) + " UTC";
    }

    static Instant instant(Object v) {
        if (v instanceof Instant i) return i;
        if (v instanceof java.sql.Timestamp t) return t.toInstant();
        try { return v == null ? null : Instant.parse(String.valueOf(v)); } catch (java.time.format.DateTimeParseException e) { return null; }
    }

    private static String cut(String s, int max) { return s == null || s.length() <= max ? s : s.substring(0, max - 1) + "…"; }
}
