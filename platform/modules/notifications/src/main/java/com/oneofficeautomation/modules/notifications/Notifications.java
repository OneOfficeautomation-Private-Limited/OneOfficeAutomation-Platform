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
        if (!Catalogue.has(type)) return;
        if (!queue.offer(Map.entry(type, data == null ? Map.of() : new LinkedHashMap<>(data)))) dropped.incrementAndGet();
    }

    /** Writes the queued events (the module's worker, every second; tests call it). */
    public void drain() {
        Map.Entry<String, Map<String, Object>> e;
        while ((e = queue.poll()) != null) {
            try { if (enabled()) record(e.getKey(), e.getValue()); }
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
            case "alert.raised" -> {
                String severity = "critical".equals(d.get("severity")) ? "critical" : "warning";
                String bot = str(d.get("bot_path"));
                String rule = Objects.requireNonNullElse(str(d.get("rule")), "Alert");
                String subject = str(d.get("subject"));
                keep(type, severity, "Alert: " + rule + (subject == null || subject.equals(rule) ? "" : " (" + subject + ")"), str(d.get("message")),
                        "#/alerts", str(d.get("alert_id")), bot, bot == null ? "monitor" : "agent", str(d.get("alert_id")));
            }
            default -> { }
        }
    }

    /** Keeps one notification, then e-mails it at once to the people who chose that (N3); returns its id. */
    String keep(String event, String severity, String title, String message, String link, String subject, String bot, String audience, String alertId) {
        String id = ControlRoom.id("ntf");
        db.update("INSERT INTO notifications (id, event, severity, title, message, link, subject, bot_path, audience, alert_id, created) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                id, event, severity, cut(title, 300), cut(message, 1000), link, cut(subject, 400), bot, audience, alertId, ControlRoom.now());
        mailings.later(id);
        return id;
    }

    // ---------- who sees what ----------

    /** Whether the person may see this notification: their permissions and folders now, not when it was raised. */
    public boolean visible(User u, Map<String, Object> n) {
        return switch (String.valueOf(n.get("audience"))) {
            case "agent" -> n.get("bot_path") != null && ctx.can(u, "runs.view") && ctx.mayView(u, (String) n.get("bot_path"));
            case "runners" -> ctx.can(u, "devices.manage");
            case "monitor" -> ctx.can(u, "analytics.view");
            case "admins" -> ctx.can(u, "settings.manage");
            case "vault" -> ctx.can(u, "lockers.manage");
            case "queues" -> ctx.can(u, "queues.view");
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
        return db.query("SELECT n.id, n.event, n.audience, n.bot_path FROM notifications n LEFT JOIN notification_reads r ON r.notification_id = n.id AND r.username = ? "
                + "WHERE r.notification_id IS NULL AND n.cleared IS NULL ORDER BY n.created DESC, n.id DESC LIMIT " + SCAN, u.username());
    }

    /** Marks some (ids) or all of this person's notifications as read; returns how many changed. */
    public Map<String, Object> markRead(User u, List<?> ids, boolean all) {
        if (!enabled()) return Map.of("read", 0);
        Set<String> wanted = new HashSet<>();
        if (ids != null) for (Object o : ids) wanted.add(String.valueOf(o));
        int n = 0;
        Instant now = ControlRoom.now();
        for (Map<String, Object> row : db.query("SELECT n.id, n.audience, n.bot_path FROM notifications n LEFT JOIN notification_reads r ON r.notification_id = n.id AND r.username = ? "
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
