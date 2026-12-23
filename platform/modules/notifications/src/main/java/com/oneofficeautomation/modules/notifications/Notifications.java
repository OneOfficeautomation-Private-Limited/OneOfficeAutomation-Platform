package com.oneofficeautomation.modules.notifications;

import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.JsonLite;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The notifications store (G2 N1, 16 Dec 2026): the catalogued kernel events, kept as one row each, read per person,
 * and shown only to the people who may see what they are about. The event listener only queues (it may be called
 * inside the transaction of the work it describes); {@link #drain()} writes them, on the module's own worker.
 */
public final class Notifications {
    /** How many recent rows one look at the list or the count goes through (the bell shows the newest). */
    static final int SCAN = 1000;
    static final int QUEUE = 5000;

    private final ModuleContext ctx;
    private final Db db;
    /** Each person's choices (N2): an event they turned off for the app is left out of their list and count. */
    public final Preferences preferences;
    private final ArrayBlockingQueue<Map.Entry<String, Map<String, Object>>> queue = new ArrayBlockingQueue<>(QUEUE);
    final AtomicLong dropped = new AtomicLong();

    /** N3: e-mail at once and the summaries. */
    public final Mailings mailings;
    /** N3: the events found by looking (licences, credentials, waiting runs, missed schedules, overdue queue items). */
    public final Checks checks;

    public Notifications(ModuleContext ctx) {
        this.ctx = ctx; this.db = ctx.db(); this.preferences = new Preferences(ctx);
        this.mailings = new Mailings(ctx, this);
        this.checks = new Checks(ctx, this);
    }

    /** Switched on (Settings > General > Notifications)? Off: nothing is kept and the bell works as before. */
    public boolean enabled() { return !"0".equals(String.valueOf(ctx.setting("notifications_on"))); }

    /** The kernel's event: queued when it is a catalogued one; never fails, never waits. */
    public void heard(String type, Map<String, Object> data) {
        // monitor review AL5: an alert that cleared clears its notice in the bell (not a notice of its own)
        if (!Catalogue.has(type) && !type.equals("alert.cleared")) return;
        if (!queue.offer(Map.entry(type, data == null ? Map.of() : new LinkedHashMap<>(data)))) dropped.incrementAndGet();
    }

    /** Writes the queued events, one caller at a time (the module's worker, every second; tests call it): two at once could both open a runner's one notice. */
    public synchronized void drain() {
        Map.Entry<String, Map<String, Object>> e;
        while ((e = queue.poll()) != null) {
            try { if (enabled() || e.getKey().equals("alert.cleared")) record(e.getKey(), e.getValue()); }
            catch (RuntimeException ex) { ctx.audit("system", "notification.record", "event", e.getKey(), String.valueOf(ex.getMessage()), "failed", null); }
        }
    }

    // ---------- from events to rows ----------

    void record(String type, Map<String, Object> d) {
        Catalogue.Event ev = Catalogue.EVENTS.get(type);
        switch (type) {
            case "run.failed" -> {
                String runId = str(d.get("run_id"));
                if (runId == null) return;
                Map<String, Object> run = db.one("SELECT bot_path, error FROM runs WHERE id = ?", runId);
                if (run == null) return;
                String bot = (String) run.get("bot_path");
                String why = errorText(run.get("error"), str(d.get("error_code")));
                keep(type, ev.severity(), "Run failed: " + agentName(bot), why, "#/activity?run=" + runId, runId, bot, "agent", null);
            }
            case "runner.offline" -> {
                String id = str(d.get("runner_id"));
                if (id == null) return;
                // one open notice per runner: it stays until the runner is back
                if (db.one("SELECT id FROM notifications WHERE event = 'runner.offline' AND subject = ? AND cleared IS NULL", id) != null) return;
                String name = Objects.requireNonNullElse(str(d.get("name")), id);
                keep(type, ev.severity(), "Runner stopped reporting: " + name, "Runs wait for it, or go to another runner of its pool.",
                        "#/devices?runner=" + id, id, null, "runners", null);
            }
            case "runner.online" -> {
                String id = str(d.get("runner_id"));
                if (id == null) return;
                int n = db.update("UPDATE notifications SET cleared = ? WHERE event = 'runner.offline' AND subject = ? AND cleared IS NULL", ControlRoom.now(), id);
                if (n == 0) return;   // back after a restart, not after a notice: nothing to say
                String name = Objects.requireNonNullElse(str(d.get("name")), id);
                keep(type, ev.severity(), "Runner back: " + name, null, "#/devices?runner=" + id, id, null, "runners", null);
            }
            case "runner.restarted" -> {
                String id = str(d.get("runner_id"));
                if (id == null) return;
                String name = Objects.requireNonNullElse(str(d.get("name")), id);
                keep(type, ev.severity(), "Runner started again: " + name, "It had stopped: " + Objects.requireNonNullElse(str(d.get("reason")), "no reason given")
                        + ". Its log (logs\\runner.log beside its configuration) has the details.", "#/devices?runner=" + id, id, null, "runners", null);
            }
            case "alert.raised" -> {
                String severity = "critical".equals(d.get("severity")) ? "critical" : "warning";
                String bot = str(d.get("bot_path"));
                String rule = Objects.requireNonNullElse(str(d.get("rule")), "Alert");
                String subject = str(d.get("subject"));
                // N4: the people and roles a rule names (user:, role:); a Notify me notice goes to its owner only
                String to = recipients(d.get("to"));
                boolean personal = Boolean.TRUE.equals(d.get("personal")) && to != null;
                boolean only = personal || (Boolean.TRUE.equals(d.get("test")) && to != null);   // a rule's test goes to the people it names, nobody else
                String about = rule + (subject == null || subject.equals(rule) ? "" : " (" + subject + ")");
                keep(personal ? "notice.mine" : type, severity, (personal ? "Notice: " : "Alert: ") + about, str(d.get("message")),
                        personal && str(d.get("link")) != null ? str(d.get("link")) : "#/alerts", str(d.get("alert_id")), bot,
                        only ? "people" : bot == null ? "monitor" : "agent", str(d.get("alert_id")), to);
            }
            case "alert.cleared" -> {
                String alertId = str(d.get("alert_id"));
                if (alertId != null) db.update("UPDATE notifications SET cleared = ? WHERE alert_id = ? AND cleared IS NULL", ControlRoom.now(), alertId);
            }
            default -> { }
        }
    }

    /** An agent or folder moved: its notices follow, so they are shown to those who may see it where it is now. */
    void pathMoved(String from, String to) {
        for (Map<String, Object> r : db.query("SELECT DISTINCT bot_path FROM notifications WHERE bot_path = ? OR SUBSTRING(bot_path, 1, ?) = ?", from, from.length() + 1, from + "/")) {
            String moved = ModuleContext.movedPath((String) r.get("bot_path"), from, to);
            if (moved != null) db.update("UPDATE notifications SET bot_path = ? WHERE bot_path = ?", moved, r.get("bot_path"));
        }
    }

    /** Keeps one notification, then e-mails it at once to the people who chose that (N3); returns its id. */
    String keep(String event, String severity, String title, String message, String link, String subject, String bot, String audience, String alertId) {
        return keep(event, severity, title, message, link, subject, bot, audience, alertId, null);
    }

    /** The same, also told to the people and roles in recipients (user:NAME, role:NAME, comma-separated; N4). */
    String keep(String event, String severity, String title, String message, String link, String subject, String bot, String audience, String alertId, String recipients) {
        return keep(event, severity, title, message, link, subject, bot, audience, alertId, recipients, ControlRoom.now());
    }

    private String keep(String event, String severity, String title, String message, String link, String subject, String bot, String audience, String alertId,
                        String recipients, Instant created) {
        String id = ControlRoom.id("ntf");
        db.update("INSERT INTO notifications (id, event, severity, title, message, link, subject, bot_path, audience, alert_id, recipients, created) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                id, event, severity, cut(title, 300), cut(message, 1000), link, cut(subject, 400), bot, audience, alertId, cut(recipients, 2000), created);
        mailings.later(id);
        return id;
    }

    // ---------- who sees what ----------

    /** Whether the person may see this notification: their permissions and folders now, not when it was raised. */
    public boolean visible(User u, Map<String, Object> n) {
        // monitor review AL1: being named does not show what the person may not see (an agent's folder, as they are now)
        if (named(u, n.get("recipients"))) return n.get("bot_path") == null || ctx.mayView(u, (String) n.get("bot_path"));
        return switch (String.valueOf(n.get("audience"))) {
            case "agent" -> n.get("bot_path") != null && ctx.can(u, "runs.view") && ctx.mayView(u, (String) n.get("bot_path"));
            case "runners" -> ctx.can(u, "devices.manage");
            case "monitor" -> ctx.can(u, "analytics.view");
            case "admins" -> ctx.can(u, "settings.manage");
            case "vault" -> ctx.can(u, "lockers.manage");
            case "queues" -> ctx.can(u, "queues.view");
            case "people" -> false;   // only the people and roles named (above)
            default -> false;
        };
    }

    /** The newest notifications this person may see; attention = critical and error only. */
    public Map<String, Object> list(User u, Map<String, String> q) {
        if (!enabled()) return Map.of("enabled", false);
        int limit = Math.max(1, Math.min(100, intOr(q.get("limit"), 20)));
        boolean attention = "attention".equals(q.get("filter"));
        String sql = "SELECT n.*, r.read_at FROM notifications n LEFT JOIN notification_reads r ON r.notification_id = n.id AND r.username = ?"
                + (attention ? " WHERE n.severity IN ('critical', 'error')" : "") + " ORDER BY n.created DESC, n.id DESC LIMIT " + SCAN;
        List<Map<String, Object>> out = new ArrayList<>();
        boolean more = false;
        Set<String> hidden = preferences.hiddenInApp(u);
        for (Map<String, Object> n : db.query(sql, u.username())) {
            if (hidden.contains(String.valueOf(n.get("event"))) || !visible(u, n)) continue;
            if (out.size() >= limit) { more = true; break; }
            Map<String, Object> m = new LinkedHashMap<>();
            for (String k : List.of("id", "event", "severity", "title", "message", "link", "alert_id", "created", "cleared")) m.put(k, n.get(k) == null ? null : n.get(k) instanceof String s ? s : String.valueOf(n.get(k)));
            m.put("read", n.get("read_at") != null);
            out.add(m);
        }
        return Map.of("enabled", true, "notifications", out, "unread", unread(u, hidden), "more", more);
    }

    /** How many notifications this person has not read (cleared ones do not count), up to the newest SCAN. */
    public int unread(User u) { return unread(u, preferences.hiddenInApp(u)); }

    private int unread(User u, Set<String> hidden) {
        int n = 0;
        for (Map<String, Object> row : unreadRows(u)) if (!hidden.contains(String.valueOf(row.get("event"))) && visible(u, row)) n++;
        return n;
    }

    private List<Map<String, Object>> unreadRows(User u) {
        return db.query("SELECT n.id, n.event, n.audience, n.bot_path, n.recipients FROM notifications n LEFT JOIN notification_reads r ON r.notification_id = n.id AND r.username = ? "
                + "WHERE r.notification_id IS NULL AND n.cleared IS NULL ORDER BY n.created DESC, n.id DESC LIMIT " + SCAN, u.username());
    }

    /** Marks some (ids) or all of this person's notifications as read; returns how many changed. */
    public Map<String, Object> markRead(User u, List<?> ids, boolean all) {
        if (!enabled()) return Map.of("read", 0);
        Set<String> wanted = new HashSet<>();
        if (ids != null) for (Object o : ids) wanted.add(String.valueOf(o));
        int n = 0;
        Instant now = ControlRoom.now();
        for (Map<String, Object> row : db.query("SELECT n.id, n.audience, n.bot_path, n.recipients FROM notifications n LEFT JOIN notification_reads r ON r.notification_id = n.id AND r.username = ? "
                + "WHERE r.notification_id IS NULL ORDER BY n.created DESC, n.id DESC LIMIT " + SCAN, u.username())) {
            String id = (String) row.get("id");
            if ((!all && !wanted.contains(id)) || !visible(u, row)) continue;
            n += db.update("INSERT INTO notification_reads (notification_id, username, read_at) VALUES (?,?,?)", id, u.username(), now);
        }
        return Map.of("read", n);
    }

    /** Removes notifications older than notification_retention_days (the module's clock, once an hour). */
    public int cleanUp() {
        int days = Math.max(1, ctx.intSetting("notification_retention_days"));
        Instant before = ControlRoom.now().minus(Duration.ofDays(days));
        db.update("DELETE FROM notification_reads WHERE notification_id IN (SELECT id FROM notifications WHERE created < ?)", before);
        return db.update("DELETE FROM notifications WHERE created < ?", before);
    }

    /** Whether the person is one of the people or roles named (user:NAME, role:NAME). */
    static boolean named(User u, Object recipients) {
        if (recipients == null) return false;
        for (String r : String.valueOf(recipients).split(",")) {
            String t = r.trim();
            if (t.equals("user:" + u.username()) || (u.role() != null && t.equals("role:" + u.role()))) return true;
        }
        return false;
    }

    /** The user: and role: entries of an event's list, comma-separated, or null. */
    static String recipients(Object to) {
        if (!(to instanceof java.util.Collection<?> c)) return null;
        List<String> out = new ArrayList<>();
        for (Object o : c) {
            String t = String.valueOf(o).trim();
            if ((t.startsWith("user:") || t.startsWith("role:")) && t.length() > 5 && !out.contains(t)) out.add(t);
        }
        return out.isEmpty() ? null : String.join(",", out);
    }

    /**
     * N4, once: the alerts that went to Task inboxes as notification tasks (an alert rule's user: and role: recipients,
     * Notify me) move to the bell, for the same people, and the tasks are completed as moved. Workflow and chat
     * notification tasks stay. Runs on the module's clock while the bell's list is on, so tasks made while it was off
     * move when it is switched on again; returns how many moved.
     */
    public int moveInboxAlerts() {
        if (!enabled()) return 0;
        int n = 0;
        for (Map<String, Object> t : db.query("SELECT id, title, description, data, assignee, created FROM human_tasks WHERE kind = 'notification' AND status = 'open' "
                + "AND workflow_run_id IS NULL AND stage IS NULL")) {
            Map<?, ?> data;
            try { data = JsonLite.parse(String.valueOf(t.get("data"))) instanceof Map<?, ?> m ? m : Map.of(); } catch (RuntimeException e) { continue; }
            if (data.get("alert_id") == null) continue;   // not an alert
            String title = String.valueOf(t.get("title"));
            boolean critical = title.startsWith("Critical alert: ");
            String rule = title.replaceFirst("^(Critical alert|Alert): ", "");
            boolean mine = rule.startsWith("My notice: ");
            String link = data.get("link") == null || String.valueOf(data.get("link")).isBlank() ? "#/alerts" : String.valueOf(data.get("link"));
            Instant created = t.get("created") instanceof Instant i ? i : Mailings.instant(t.get("created"));
            keep(mine ? "notice.mine" : "alert.raised", critical ? "critical" : "warning", (mine ? "Notice: " + rule.substring("My notice: ".length()) : "Alert: " + rule),
                    str(t.get("description")), link, "task:" + t.get("id"), null, "people", String.valueOf(data.get("alert_id")), str(t.get("assignee")),
                    created == null ? ControlRoom.now() : created);
            db.update("UPDATE human_tasks SET status = 'completed', outcome = ?, completed = ?, completed_by = ? WHERE id = ? AND status = 'open'",
                    "moved_to_bell", ControlRoom.now(), "system", t.get("id"));
            n++;
        }
        if (n > 0) ctx.audit("system", "notification.move_inbox", "notifications", null, Map.of("moved", n), "ok", null);
        return n;
    }

    // ---------- small helpers ----------

    /** An agent's name from its path: Finance/Pay.flow.json -> Pay. */
    static String agentName(String path) {
        if (path == null) return "";
        String name = path.substring(path.lastIndexOf('/') + 1);
        int dot = name.indexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /** A run's error as one short line: "CODE: message", or the event's error code. */
    static String errorText(Object error, String fallback) {
        if (error instanceof String s && !s.isBlank()) {
            try {
                if (JsonLite.parse(s) instanceof Map<?, ?> m) {
                    String code = m.get("code") == null ? "" : String.valueOf(m.get("code"));
                    String msg = m.get("message") == null ? "" : String.valueOf(m.get("message"));
                    String t = (code + (code.isEmpty() || msg.isEmpty() ? "" : ": ") + msg).trim();
                    if (!t.isEmpty()) return cut(t.replaceAll("\\s+", " "), 300);
                }
            } catch (RuntimeException ignored) { return cut(s.replaceAll("\\s+", " "), 300); }
        }
        return fallback;
    }

    static String cut(String s, int max) { return s == null || s.length() <= max ? s : s.substring(0, max - 1) + "…"; }
    private static String str(Object o) { return o == null || String.valueOf(o).isBlank() ? null : String.valueOf(o); }
    private static int intOr(String s, int dflt) { try { return s == null ? dflt : Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return dflt; } }
}
