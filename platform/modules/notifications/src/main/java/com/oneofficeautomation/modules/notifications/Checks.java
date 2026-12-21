package com.oneofficeautomation.modules.notifications;

import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;

/**
 * Events found by looking rather than heard (G2 N3, 16 Dec 2026): a licence or a saved credential about to expire, a
 * run waiting too long for a runner, a schedule that did not start, queue items past their queue's time limit. The
 * module's clock runs them every 15 minutes on the leader. Each is said once per subject (the subject names the
 * licence and its end date, the run, the schedule and its start, the queue and the day). Each has its own setting for
 * how early or late it is said; 0 switches that check off. Whether a person hears of it is their choice (N2).
 */
public final class Checks {
    private final ModuleContext ctx;
    private final Notifications notifications;

    Checks(ModuleContext ctx, Notifications notifications) { this.ctx = ctx; this.notifications = notifications; }

    /** Runs every check; returns how many notifications were kept. A check that fails is audited and the rest go on. */
    public int run() {
        if (!notifications.enabled()) return 0;
        Instant now = ControlRoom.now();
        int n = 0;
        n += guarded("licence", () -> licences(now));
        n += guarded("credential", () -> credentials(now));
        n += guarded("run", () -> waitingRuns(now));
        n += guarded("schedule", () -> missedSchedules(now));
        n += guarded("queue", () -> overdueQueues(now));
        return n;
    }

    private int guarded(String what, java.util.function.IntSupplier check) {
        try { return check.getAsInt(); }
        catch (RuntimeException e) { ctx.audit("system", "notification.check", "notifications", what, String.valueOf(e.getMessage()), "failed", null); return 0; }
    }

    private boolean said(String event, String subject) {
        return ctx.db().one("SELECT id FROM notifications WHERE event = ? AND subject = ?", event, subject) != null;
    }

    private static long daysLeft(String date, Instant now) {
        return ChronoUnit.DAYS.between(now.atZone(ZoneOffset.UTC).toLocalDate(), LocalDate.parse(date.trim().substring(0, 10)));
    }

    private static String days(long d) { return d < 0 ? "has expired" : d == 0 ? "expires today" : d == 1 ? "expires tomorrow" : "expires in " + d + " days"; }

    int licences(Instant now) {
        int within = ctx.intSetting("notification_licence_days");
        if (within <= 0) return 0;
        int n = 0;
        for (Map<String, Object> l : ctx.db().query("SELECT id, customer, expires FROM licenses WHERE active = TRUE")) {
            String exp = String.valueOf(l.get("expires"));
            long d;
            try { d = daysLeft(exp, now); } catch (RuntimeException e) { continue; }
            if (d > within) continue;
            String subject = l.get("id") + "@" + exp;
            if (said("licence.expiring", subject)) continue;
            notifications.keep("licence.expiring", d <= 7 ? "critical" : "warning", "Licence " + days(d) + (l.get("customer") == null ? "" : ": " + l.get("customer")),
                    "Ends " + exp + ". Install the renewed licence in Manage > Licences.", "#/licenses", subject, null, "admins", null);
            n++;
        }
        return n;
    }

    int credentials(Instant now) {
        int within = ctx.intSetting("notification_credential_days");
        if (within <= 0) return 0;
        int n = 0;
        for (Map<String, Object> c : ctx.db().query("SELECT locker, name, expires FROM credential_meta WHERE expires IS NOT NULL")) {
            String exp = String.valueOf(c.get("expires"));
            if (exp.isBlank()) continue;
            long d;
            try { d = daysLeft(exp, now); } catch (RuntimeException e) { continue; }
            if (d > within) continue;
            String subject = c.get("locker") + "/" + c.get("name") + "@" + exp;
            if (said("credential.expiring", subject)) continue;
            notifications.keep("credential.expiring", d <= 3 ? "error" : "warning", "Saved credential " + days(d) + ": " + c.get("locker") + " / " + c.get("name"),
                    "Ends " + exp + ". Agents that use it stop working then: change it in the Credential vault.", "#/credentials", subject, null, "vault", null);
            n++;
        }
        return n;
    }

    int waitingRuns(Instant now) {
        int minutes = ctx.intSetting("notification_waiting_run_minutes");
        if (minutes <= 0) return 0;
        int n = 0;
        for (Map<String, Object> r : ctx.db().query("SELECT id, bot_path FROM runs WHERE status = 'queued' AND created < ? ORDER BY created LIMIT 200", now.minus(Duration.ofMinutes(minutes)))) {
            String id = String.valueOf(r.get("id"));
            if (said("run.waiting", id)) continue;
            String bot = (String) r.get("bot_path");
            notifications.keep("run.waiting", "warning", "Run waiting for a runner: " + Notifications.agentName(bot),
                    "Waiting more than " + minutes + " minutes. Check that its runner or pool is online.", "#/activity?run=" + id, id, bot, "agent", null);
            n++;
        }
        return n;
    }

    int missedSchedules(Instant now) {
        int minutes = ctx.intSetting("notification_schedule_late_minutes");
        if (minutes <= 0) return 0;
        int n = 0;
        for (Map<String, Object> s : ctx.db().query("SELECT id, name, bot_path, next_run FROM schedules WHERE enabled = TRUE AND next_run IS NOT NULL AND next_run < ?",
                now.minus(Duration.ofMinutes(minutes)))) {
            String subject = s.get("id") + "@" + s.get("next_run");
            if (said("schedule.missed", subject)) continue;
            notifications.keep("schedule.missed", "error", "Schedule did not start: " + s.get("name"),
                    "Due " + Mailings.utc(s.get("next_run")) + " and not started after " + minutes + " minutes.",
                    "#/schedules", subject, (String) s.get("bot_path"), "agent", null);
            n++;
        }
        return n;
    }

    int overdueQueues(Instant now) {
        if (ctx.intSetting("notification_queue_overdue") <= 0) return 0;
        int n = 0;
        String day = now.atZone(ZoneOffset.UTC).toLocalDate().toString();
        for (Map<String, Object> q : ctx.db().query("SELECT id, name, sla_minutes, sla_pause_deferred FROM queues WHERE sla_minutes IS NOT NULL AND sla_minutes > 0")) {
            int sla = ((Number) q.get("sla_minutes")).intValue();
            Map<String, Object> c = ctx.db().one("SELECT COUNT(*) AS n FROM queue_items WHERE queue_id = ? AND status IN (" + ModuleContext.queueSlaStatuses(q.get("sla_pause_deferred")) + ") AND created < ?",
                    q.get("id"), now.minus(Duration.ofMinutes(sla)));
            long late = c == null || c.get("n") == null ? 0 : ((Number) c.get("n")).longValue();
            if (late == 0) continue;
            String subject = q.get("id") + "@" + day;   // at most once a day per queue
            if (said("queue.overdue", subject)) continue;
            notifications.keep("queue.overdue", "warning", "Queue items overdue: " + q.get("name"),
                    late + (late == 1 ? " item has" : " items have") + " waited longer than the queue's " + sla + " minutes.", "#/queues?queue=" + q.get("id"), subject, null, "queues", null);
            n++;
        }
        return n;
    }
}
