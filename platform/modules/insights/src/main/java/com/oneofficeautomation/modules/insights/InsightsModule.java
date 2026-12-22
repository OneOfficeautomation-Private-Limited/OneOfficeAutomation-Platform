package com.oneofficeautomation.modules.insights;

import com.oneofficeautomation.sdk.OoaException;
import com.oneofficeautomation.controlroom.module.CommandCenterModule;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Insights, a feature module of One CommandCenter (docs/architecture/13-modules.md): Operational Insights
 * (/api/analytics, and its data API for Power BI or a warehouse), dashboards (/api/dashboards, KPIs from successful
 * runs, mailed on a schedule) and alerts (/api/alerts, /api/alert-rules, checked on the clock, raised by agents with
 * raise_alert). Events out, metrics and syslog stay the kernel's; so do the savings settings (analytics/goal,
 * analytics/queue-savings). Its tables are in the kernel's frozen baseline.
 */
public final class InsightsModule implements CommandCenterModule {
    public static final String VERSION = "1.0.0";

    public String id() { return "insights"; }
    public String name() { return "Insights"; }
    public String version() { return VERSION; }

    public void start(ModuleContext ctx) {
        // its permissions (administrators have them all; the built-in roles named here too)
        ctx.permission("analytics.view", "viewer", "bot_runner", "bot_creator");
        ctx.permission("alerts.manage");
        // monitor review AL4: acknowledging alerts (rule managers keep it through the schema; administrators have it; not the viewer role)
        ctx.permission("alerts.acknowledge");
        // monitor review AL5: an alert on a state clears after this many clean checks in a row, and not before it was open this long
        ctx.defineSetting("alert_clear_after_checks", 3, (v, saas) -> {
            if (!v.matches("\\d{1,2}") || Integer.parseInt(v) < 1 || Integer.parseInt(v) > 60)
                throw new com.oneofficeautomation.sdk.OoaException("CR.BAD_INPUT", "Clear alerts after 1 to 60 clean checks", "Give a whole number from 1 to 60; 3 is the default.");
        });
        ctx.defineSetting("alert_min_open_minutes", 0, (v, saas) -> {
            if (!v.matches("\\d{1,5}") || Integer.parseInt(v) > 10_080) throw new com.oneofficeautomation.sdk.OoaException("CR.BAD_INPUT", "Keep alerts open 0 minutes to 7 days at least", "Give a whole number of minutes from 0 to 10080; 0 means no minimum.");
        });
        // monitor review BU1: the e-mail domains outside addresses of mailed dashboards may have (comma-separated); empty: none
        ctx.defineSetting(Dashboards.MAIL_DOMAINS, "", (v, saas) -> Dashboards.checkDomains(v));
        // monitor review AL2: alert rules' webhooks are encrypted again when the master key rotates
        ModuleContext.onVaultRotation("insights-alert-rules", AlertSecrets.ROTATION);
        ctx.permission("insights.design");
        ctx.permission("insights.admin");
        Analytics analytics = new Analytics(ctx);
        Dashboards dashboards = new Dashboards(ctx);
        Alerts alerts = new Alerts(ctx);
        ctx.provide(Analytics.class, analytics);
        ctx.provide(Dashboards.class, dashboards);
        ctx.provide(Alerts.class, alerts);
        // a moved agent or folder: the rules, Notify me notices and widgets that name it follow
        ctx.onPathMoved(alerts::pathMoved);
        ctx.onPathMoved(dashboards::pathMoved);

        // a successful run's outputs feed the KPIs; alert rules and mailed dashboards on the clock (every 15 s, the leader)
        ctx.onRunEnded((run, status, result) -> {
            if (!status.equals("success")) return;
            try { dashboards.recordKpis(run, result.get("outputs")); }
            catch (RuntimeException e) { ctx.audit("system", "kpi.record", "run", (String) run.get("id"), String.valueOf(e.getMessage()), "failed", null); }
        });
        ctx.every(Duration.ofSeconds(5), Duration.ofSeconds(15), alerts::checkIfDue);
        ctx.every(Duration.ofSeconds(7), Duration.ofSeconds(15), alerts.sender()::sendDueInBackground);   // AL10: webhook and Teams posts kept in the database
        ctx.every(Duration.ofSeconds(5), Duration.ofSeconds(15), dashboards::mailIfDue);
        // an agent raises an alert (the Jobs and alerts toolkit)
        ctx.runRequest("raise_alert", (run, as, args, actor) ->
                alerts.raiseFromRun(run, (String) args.get("message"), (String) args.get("severity"), (String) args.get("subject")));

        ctx.route("dashboards", (ex, u, m, route, ip) -> {
            String[] seg = route.isEmpty() ? new String[0] : route.split("/");
            Object out;
            if (m.equals("GET") && seg.length == 0) out = Map.of("dashboards", dashboards.list(u));
            else if (m.equals("GET") && route.equals("deleted")) out = Map.of("dashboards", dashboards.deleted(u));
            else if (m.equals("GET") && route.equals("kpis")) out = Map.of("kpis", dashboards.kpis(u));
            // e-mailed on a schedule: dashboards/{id}/mail lists and adds; dashboards/mail/{schedule} stops; .../send sends now
            else if (m.equals("GET") && seg.length == 2 && seg[1].equals("mail")) out = Map.of("schedules", dashboards.mailList(u, seg[0]));
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("mail")) out = dashboards.mailSave(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("DELETE") && seg.length == 2 && seg[0].equals("mail")) { dashboards.mailDelete(u, seg[1], ip); out = Map.of("ok", true); }
            else if (m.equals("POST") && seg.length == 3 && seg[0].equals("mail") && seg[2].equals("send")) out = dashboards.mailNow(u, seg[1], ip);
            // monitor review OV5: the person's Overview as a dashboard, to e-mail with the dashboards' own schedules
            else if (m.equals("POST") && route.equals("overview")) out = OverviewMail.dashboard(dashboards, u, ctx.jsonBody(ex), ip);
            else if (m.equals("POST") && seg.length == 0) out = dashboards.save(u, null, ctx.jsonBody(ex), ip);
            else if (m.equals("PUT") && seg.length == 1) out = dashboards.save(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("DELETE") && seg.length == 1) { dashboards.delete(u, seg[0], ip); out = Map.of("ok", true); }
            // BU7: deleted dashboards (with their e-mail schedules) kept for a while, restorable
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("restore")) out = dashboards.restore(u, seg[0], ip);
            else if (m.equals("GET") && seg.length == 2 && seg[1].equals("data")) out = dashboards.data(u, seg[0], ctx.query(ex).get("tz"));
            else throw ModuleContext.notFound("The route /api/dashboards/" + route);
            ctx.sendJson(ex, 200, out);
        });
        ctx.route("alerts", (ex, u, m, route, ip) -> {
            Object out;
            String[] seg = route.isEmpty() ? new String[0] : route.split("/");
            if (m.equals("GET") && route.isEmpty()) out = alerts.list(u, ctx.query(ex));
            else if (m.equals("GET") && route.equals("export")) {   // AL11: the list as CSV, with its filters
                ctx.sendFile(ex, alerts.csvExport(u, ctx.query(ex), ip).getBytes(StandardCharsets.UTF_8), "text/csv; charset=utf-8", "alerts.csv");
                return;
            }
            else if (m.equals("POST") && route.equals("acknowledge")) {
                Map<String, Object> b = ctx.jsonBody(ex);
                if (!(b.get("ids") instanceof List<?> ids)) throw new OoaException("CR.BAD_INPUT", "ids is the list of alerts to acknowledge", "Send the alerts' ids as a list.");
                out = alerts.actions().acknowledge(u, ids, b.get("comment"), ip);
            }
            // AL4: undo, who is on it, comments, history
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("undo")) out = alerts.actions().undo(u, seg[0], ip);
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("take")) out = alerts.actions().take(u, seg[0], Boolean.TRUE.equals(ctx.jsonBody(ex).get("release")), ip);
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("comment")) out = alerts.actions().comment(u, seg[0], ctx.jsonBody(ex).get("comment"), ip);
            else if (m.equals("GET") && seg.length == 2 && seg[1].equals("history")) out = alerts.actions().history(u, seg[0]);
            // Notify me (29 Nov 2026): a person's own notices about an agent or a run, in their task inbox
            else if (m.equals("POST") && route.equals("notify-me")) out = alerts.notifyMe(u, ctx.jsonBody(ex), ip);
            else if (m.equals("GET") && route.equals("mine")) out = Map.of("notices", alerts.mine(u));
            else if (m.equals("DELETE") && route.startsWith("mine/")) { alerts.removeMine(u, route.substring(5), ip); out = Map.of("ok", true); }
            else throw ModuleContext.notFound("The route /api/alerts/" + route);
            ctx.sendJson(ex, 200, out);
        });
        ctx.route("alert-rules", (ex, u, m, route, ip) -> {
            String[] seg = route.isEmpty() ? new String[0] : route.split("/");
            Object out;
            if (m.equals("GET") && seg.length == 0) out = Map.of("rules", alerts.rules(u));
            else if (m.equals("POST") && seg.length == 0) out = alerts.saveRule(u, null, ctx.jsonBody(ex), ip);
            else if (m.equals("PUT") && seg.length == 1) out = alerts.saveRule(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("PATCH") && seg.length == 1) {
                if (!(ctx.jsonBody(ex).get("enabled") instanceof Boolean on)) throw new OoaException("CR.BAD_INPUT", "enabled is true or false", "Say whether the rule is on.");
                alerts.setEnabled(u, seg[0], on, ip); out = Map.of("ok", true);
            }
            else if (m.equals("DELETE") && seg.length == 1) { alerts.deleteRule(u, seg[0], ip); out = Map.of("ok", true); }
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("test")) out = alerts.test(u, seg[0], ip);
            else if (m.equals("POST") && route.equals("preview")) out = alerts.preview(u, ctx.jsonBody(ex));   // AL11: what a rule matches now
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("snooze")) out = alerts.snooze(u, seg[0], ctx.jsonBody(ex).get("minutes"), ip);   // AL8
            else throw ModuleContext.notFound("The route /api/alert-rules/" + route);
            ctx.sendJson(ex, 200, out);
        });
        // Operational Insights (the kernel keeps analytics/goal and analytics/queue-savings, its savings settings)
        ctx.route("analytics", (ex, u, m, route, ip) -> {
            Map<String, String> q = ctx.query(ex);
            if (!m.equals("GET")) throw ModuleContext.notFound("The route /api/analytics/" + route);
            if (route.equals("export")) {
                String report = q.getOrDefault("report", "");
                byte[] file = analytics.csv(u, report, q).getBytes(StandardCharsets.UTF_8);
                // monitor review BU10: every download is recorded, with its report and filters
                Map<String, String> what = new java.util.TreeMap<>(q);
                ctx.audit(u.username(), "analytics.export", "report", report, what, "ok", ip);
                ctx.sendFile(ex, file, "text/csv; charset=utf-8", "operations-" + report + ".csv");
                return;
            }
            Object out = switch (route) {
                case "" -> analytics.overview(u, q);
                case "agent" -> analytics.agent(u, q.get("path"), q);
                case "capacity" -> analytics.capacity(u, q);
                case "audit" -> analytics.audit(u, q);
                case "business-agents" -> analytics.businessAgents(u, q);
                case "runner-history" -> analytics.runnerHistory(u, q);   // monitor review OP7: online and offline spans
                // the analytics data API: pages of rows ({items, next}) for Power BI, Tableau or a data warehouse
                case "data/runs" -> analytics.dataRuns(u, q);
                case "data/kpis" -> analytics.dataKpis(u, q);
                case "data/audit" -> analytics.dataAudit(u, q);
                case "queues" -> analytics.queues(u, q);
                case "value" -> analytics.value(u, q);
                case "variables" -> analytics.variables(u, q.get("path"), q);
                default -> throw ModuleContext.notFound("The route /api/analytics/" + route);
            };
            ctx.sendJson(ex, 200, out);
        });
    }
}
