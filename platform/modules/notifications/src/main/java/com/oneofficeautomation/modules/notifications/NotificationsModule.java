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
 * clean-up on the leader. Switched off (notifications_on = 0) or left out, the bell works as before.
 */
public final class NotificationsModule implements CommandCenterModule {
    public static final String VERSION = "1.0.0";

    /** One small daemon thread for the process: it writes the heard events of every One CommandCenter in it. */
    private static final ScheduledExecutorService WORKER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "ooa-notifications");
        t.setDaemon(true);
        return t;
    });

    public String id() { return "notifications"; }
    public String name() { return "Notifications"; }
    public String version() { return VERSION; }

    /** Version 1: one row per notification, and who has read it. */
    public List<List<String>> schema() {
        return List.of(List.of(
                "CREATE TABLE notifications (id VARCHAR(40) PRIMARY KEY, event VARCHAR(60) NOT NULL, severity VARCHAR(10) NOT NULL, title VARCHAR(300) NOT NULL, "
                        + "message VARCHAR(1000), link VARCHAR(400), subject VARCHAR(400), bot_path VARCHAR(400), audience VARCHAR(20) NOT NULL, alert_id VARCHAR(40), "
                        + "created TIMESTAMP NOT NULL, cleared TIMESTAMP)",
                "CREATE INDEX notifications_created ON notifications (created)",
                "CREATE INDEX notifications_subject ON notifications (event, subject)",
                "CREATE TABLE notification_reads (notification_id VARCHAR(40) NOT NULL, username VARCHAR(80) NOT NULL, read_at TIMESTAMP NOT NULL, "
                        + "PRIMARY KEY (notification_id, username))"));
    }

    public void start(ModuleContext ctx) {
        ctx.defineSetting("notifications_on", 1, (v, saas) -> {
            if (!v.equals("0") && !v.equals("1")) throw new OoaException("CR.BAD_INPUT", "Setting 'notifications_on' must be 0 or 1");
        });
        ctx.defineSetting("notification_retention_days", 30, (v, saas) -> {
            if (!v.matches("\\d{1,4}") || Integer.parseInt(v) < 1 || Integer.parseInt(v) > 3650)
                throw new OoaException("CR.BAD_INPUT", "Keep notifications for: 1 to 3650 days");
        });

        Notifications notifications = new Notifications(ctx);
        ctx.provide(Notifications.class, notifications);
        ctx.onEvent(notifications::heard);

        // the heard events are written on this node (each event is heard once, on the node where it happened)
        WORKER.scheduleWithFixedDelay(notifications::drain, 1, 1, TimeUnit.SECONDS);
        ctx.every(Duration.ofMinutes(5), Duration.ofHours(1), () -> {
            try { notifications.cleanUp(); }
            catch (RuntimeException e) { ctx.audit("system", "notification.cleanup", "notifications", null, String.valueOf(e.getMessage()), "failed", null); }
        });

        // signed-in people only; each sees their own list
        ctx.route("notifications", (ex, u, m, route, ip) -> {
            Object out;
            if (m.equals("GET") && route.isEmpty()) out = notifications.list(u, ctx.query(ex));
            else if (m.equals("GET") && route.equals("count")) out = notifications.enabled() ? Map.of("enabled", true, "unread", notifications.unread(u)) : Map.of("enabled", false);
            else if (m.equals("POST") && route.equals("read")) {
                Map<String, Object> b = ctx.jsonBody(ex);
                out = notifications.markRead(u, b.get("ids") instanceof List<?> l ? l : List.of(), Boolean.TRUE.equals(b.get("all")));
            }
            else throw ModuleContext.notFound("The route /api/notifications/" + route);
            ctx.sendJson(ex, 200, out);
        });
    }
}
