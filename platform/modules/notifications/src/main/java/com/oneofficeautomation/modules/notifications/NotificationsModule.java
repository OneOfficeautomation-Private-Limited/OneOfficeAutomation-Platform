package com.oneofficeautomation.modules.notifications;

import com.oneofficeautomation.controlroom.module.CommandCenterModule;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.OoaException;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Notifications (G2 N1, 16 Dec 2026; docs/design/notifications-architecture.md): the bell's list for everyone. It
 * hears the kernel's events (ModuleContext.onEvent), keeps the catalogued ones (Catalogue) and shows each person only
 * those about what they may see, with their own read state. It calls no other module; alert rules (insights) reach it
 * as the alert.raised event.
 *
 * <p>What it adds: /api/notifications (list, count, read), its tables notifications and notification_reads, the
 * settings notifications_on and notification_retention_days, a worker that writes the heard events, and an hourly
 * clean-up on the leader. N2 adds notification_prefs: each person's choices per event (in the app, e-mail at once,
 * in the summary), with defaults for the workspace and each role and an administrator's lock (Preferences). N3 adds
 * the e-mails (Mailings: at once, and a summary each hour or day through the mail account an administrator picks;
 * notification_mail keeps each person's summary choice) and five events found by looking every 15 minutes (Checks),
 * each with a setting for how early or late it is said (0: off). N4: alert rules' named people and roles, and Notify me
 * notices, reach the bell instead of the Task inbox (the insights module reads notifications_on to know), and the
 * alerts already in Task inboxes move to the bell once.
 * Switched off (notifications_on = 0) or left out, the bell works as before.
 */
public final class NotificationsModule implements CommandCenterModule {
    public static final String VERSION = "1.3.0";

    /** One small daemon thread for the process: it writes the heard events of every One CommandCenter in it. */
    private static final ScheduledExecutorService WORKER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "ooa-notifications");
        t.setDaemon(true);
        return t;
    });

    public String id() { return "notifications"; }
    public String name() { return "Notifications"; }
    public String version() { return VERSION; }

    /**
     * Version 1: one row per notification, and who has read it. Version 2 (N2): the preferences. Version 3 (N3): summary
     * choices. Version 4 (N4): the people and roles a notification names.
     */
    public List<List<String>> schema() {
        return List.of(List.of(
                "CREATE TABLE notifications (id VARCHAR(40) PRIMARY KEY, event VARCHAR(60) NOT NULL, severity VARCHAR(10) NOT NULL, title VARCHAR(300) NOT NULL, "
                        + "message VARCHAR(1000), link VARCHAR(400), subject VARCHAR(400), bot_path VARCHAR(400), audience VARCHAR(20) NOT NULL, alert_id VARCHAR(40), "
                        + "created TIMESTAMP NOT NULL, cleared TIMESTAMP)",
                "CREATE INDEX notifications_created ON notifications (created)",
                "CREATE INDEX notifications_subject ON notifications (event, subject)",
                "CREATE TABLE notification_reads (notification_id VARCHAR(40) NOT NULL, username VARCHAR(80) NOT NULL, read_at TIMESTAMP NOT NULL, "
                        + "PRIMARY KEY (notification_id, username))"),
                List.of("CREATE TABLE notification_prefs (scope VARCHAR(10) NOT NULL, scope_key VARCHAR(80) NOT NULL, event VARCHAR(60) NOT NULL, "
                        + "in_app BOOLEAN NOT NULL, email_now BOOLEAN NOT NULL, summary BOOLEAN NOT NULL, locked BOOLEAN NOT NULL, "
                        + "updated TIMESTAMP NOT NULL, updated_by VARCHAR(80), PRIMARY KEY (scope, scope_key, event))"),
                List.of("CREATE TABLE notification_mail (username VARCHAR(80) PRIMARY KEY, every VARCHAR(10) NOT NULL, last_sent TIMESTAMP, updated TIMESTAMP NOT NULL)"),
                List.of("ALTER TABLE notifications ADD COLUMN recipients VARCHAR(2000)"));
    }

    public void start(ModuleContext ctx) {
        ctx.defineSetting("notifications_on", 1, (v, saas) -> {
            if (!v.equals("0") && !v.equals("1")) throw new OoaException("CR.BAD_INPUT", "Setting 'notifications_on' must be 0 or 1");
        });
        ctx.defineSetting("notification_retention_days", 30, (v, saas) -> {
            if (!v.matches("\\d{1,4}") || Integer.parseInt(v) < 1 || Integer.parseInt(v) > 3650)
                throw new OoaException("CR.BAD_INPUT", "Keep notifications for: 1 to 3650 days");
        });

        // N3: e-mail goes through this mail account (Manage > Connections); empty: no notification e-mail at all
        ctx.defineSetting("notification_mail_account", "", (v, saas) -> {
            if (v.length() > 120) throw new OoaException("CR.BAD_INPUT", "Choose one of the workspace's mail accounts");
        });
        ctx.defineSetting("notification_summary_default", "daily", (v, saas) -> {
            if (!Mailings.EVERY.contains(v)) throw new OoaException("CR.BAD_INPUT", "The summary comes off, hourly or daily");
        });
        ctx.defineSetting("notification_summary_hour", 8, (v, saas) -> range(v, 0, 23, "The daily summary goes at an hour from 0 to 23"));
        ctx.defineSetting("notification_licence_days", 30, (v, saas) -> range(v, 0, 365, "Say a licence is expiring 0 (off) to 365 days before"));
        ctx.defineSetting("notification_credential_days", 14, (v, saas) -> range(v, 0, 365, "Say a saved credential is expiring 0 (off) to 365 days before"));
        ctx.defineSetting("notification_waiting_run_minutes", 30, (v, saas) -> range(v, 0, 10080, "Say a run is waiting after 0 (off) to 10080 minutes"));
        ctx.defineSetting("notification_schedule_late_minutes", 15, (v, saas) -> range(v, 0, 10080, "Say a schedule did not start after 0 (off) to 10080 minutes"));
        ctx.defineSetting("notification_queue_overdue", 1, (v, saas) -> range(v, 0, 1, "notification_queue_overdue is 0 or 1"));

        Notifications notifications = new Notifications(ctx);
        ctx.provide(Notifications.class, notifications);
        ctx.onEvent(notifications::heard);
        ctx.onPathMoved(notifications::pathMoved);   // a notice is shown by the access its agent has now

        // the heard events are written on this node (each event is heard once, on the node where it happened)
        WORKER.scheduleWithFixedDelay(notifications::drain, 1, 1, TimeUnit.SECONDS);
        ctx.every(Duration.ofMinutes(5), Duration.ofHours(1), () -> {
            try { notifications.cleanUp(); }
            catch (RuntimeException e) { ctx.audit("system", "notification.cleanup", "notifications", null, String.valueOf(e.getMessage()), "failed", null); }
        });

        // N4: alerts that went to Task inboxes move to the bell (once; again for any made while the list was off)
        ctx.every(Duration.ofSeconds(30), Duration.ofHours(1), () -> {
            try { notifications.moveInboxAlerts(); }
            catch (RuntimeException e) { ctx.audit("system", "notification.move_inbox", "notifications", null, String.valueOf(e.getMessage()), "failed", null); }
        });
        // N3: the events found by looking, and the summaries that are due
        ctx.every(Duration.ofMinutes(2), Duration.ofMinutes(15), notifications.checks::run);
        ctx.every(Duration.ofMinutes(1), Duration.ofMinutes(5), () -> {
            try { notifications.mailings.summaries(); }
            catch (RuntimeException e) { ctx.audit("system", "notification.summary", "notifications", null, String.valueOf(e.getMessage()), "failed", null); }
        });

        // signed-in people only; each sees their own list
        ctx.route("notifications", (ex, u, m, route, ip) -> {
            Object out;
            if (m.equals("GET") && route.isEmpty()) out = notifications.list(u, ctx.query(ex));
            else if (m.equals("GET") && route.equals("count")) out = notifications.enabled() ? Map.of("enabled", true, "unread", notifications.unread(u)) : Map.of("enabled", false);
            // N2: each person's choices from the bell's cog, and the administrators' defaults and locks
            else if (m.equals("GET") && route.equals("preferences")) out = withMail(notifications, u, notifications.preferences.mine(u));
            else if (m.equals("PUT") && route.equals("preferences")) {
                Map<String, Object> b = ctx.jsonBody(ex);
                if (b.containsKey("summary_every")) notifications.mailings.setEvery(u, b.get("summary_every"));
                out = withMail(notifications, u, b.containsKey("event") ? notifications.preferences.setMine(u, b) : notifications.preferences.mine(u));
            }
            // N3: the mail accounts an administrator may pick for notification e-mails (the choice is a setting)
            else if (m.equals("GET") && route.equals("mail")) out = notifications.mailings.settings(u);
            else if (m.equals("GET") && route.equals("preferences/defaults")) out = notifications.preferences.defaults(u);
            else if (m.equals("PUT") && route.equals("preferences/defaults")) out = notifications.preferences.setDefault(u, ctx.jsonBody(ex), ip);
            else if (m.equals("POST") && route.equals("read")) {
                Map<String, Object> b = ctx.jsonBody(ex);
                out = notifications.markRead(u, b.get("ids") instanceof List<?> l ? l : List.of(), Boolean.TRUE.equals(b.get("all")));
            }
            else throw ModuleContext.notFound("The route /api/notifications/" + route);
            ctx.sendJson(ex, 200, out);
        });
    }

    /** The cog's view with what it needs to say about e-mail (N3). */
    private static Map<String, Object> withMail(Notifications n, com.oneofficeautomation.controlroom.ControlRoom.User u, Map<String, Object> view) {
        Map<String, Object> out = new java.util.LinkedHashMap<>(view);
        out.put("mail", n.mailings.mine(u));
        return out;
    }

    private static void range(String v, int min, int max, String message) {
        if (!v.matches("\\d{1,5}") || Integer.parseInt(v) < min || Integer.parseInt(v) > max) throw new OoaException("CR.BAD_INPUT", message);
    }
}
