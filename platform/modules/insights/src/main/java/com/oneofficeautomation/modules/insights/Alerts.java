package com.oneofficeautomation.modules.insights;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.time.*;
import java.util.*;

import static com.oneofficeautomation.controlroom.module.ModuleContext.*;

/**
 * Alerts (Monitor > Alerts): real-time monitoring alerts on processes, queues and machines
 * (31 Oct 2026). A rule watches one condition; the server clock checks the rules once a minute on the leader node. Each condition met raises one alert per subject (a run, an agent, a runner, a queue, a
 * connection) and sends it to the task inbox (user:NAME, role:NAME), to e-mail addresses (Settings > E-mail), to Microsoft
 * Teams (teams:FOLDER/CREDENTIAL/ATTRIBUTE: the Teams Workflows or incoming-webhook address kept in the vault; an Adaptive
 * Card) and to a webhook. Alerts on a state (a failure rate, a runner offline, a queue overdue, a run running long) clear by
 * themselves when the state ends; alerts on an event (a failed run) stay open until someone acknowledges them.
 * <pre>
 *   kind            scope (optional)   threshold                   window_minutes
 *   run_failed      agent path         -                           -
 *   failure_rate    agent path         % of finished runs (50)     the period looked at (60)
 *   run_long        agent path         -                           running longer than (60)
 *   runner_offline  runner id          -                           silent for (5)
 *   queue_overdue   queue id           overdue items (1)           -
 *   ai_budget       model connection   % of the monthly budget (80) -
 *   agent_raised    agent path         -                           -
 *   schedule_missed schedule id        -                           -
 * </pre>
 * agent_raised: an agent's Raise alert step (gap G32) raises the alert itself, when it runs; the rule only says who
 * gets the alerts of all agents, or of one. An agent's alert that no rule takes is still listed, for those who see alerts.
 * Viewing alerts and rules needs analytics.view (alerts about agents only for those who may see the agent); changing
 * rules needs alerts.manage.
 * <p>
 * Monitor review (22 Dec 2026): who sees and who is told follows folder, runner, queue, connection and trigger access
 * (AlertAudience, AL1/AL3/AL7); webhook addresses live in the vault and are never listed (AlertSecrets, AL2);
 * acknowledging is its own permission, with comments, undo, "who is on it" and a history (AlertActions, AL4); an
 * alert on a state clears after alert_clear_after_checks clean checks in a row and alert_min_open_minutes open, and
 * says so (alert.cleared, the bell, a resolved webhook post; AL5); the database keeps one open alert per rule and
 * subject (open_key) and event rules read every new row (AL6); rules can be snoozed, have quiet hours and escalate
 * (AlertTiming, AL8); an "any agent" failure rate counts each agent (AL9); webhook and Teams posts are signed, kept
 * and sent from the database with their real outcome (AlertSender, AL10); a rule shows what it matches now and the
 * list exports as CSV (AL11).
 */
public final class Alerts {
    public static final List<String> KINDS = List.of("run_failed", "failure_rate", "run_long", "runner_offline", "queue_overdue", "ai_budget", "agent_raised",
            "schedule_missed", "run_succeeded", "run_ended",
            // run review X6 (21 Dec 2026): starts that wait, runner health, events and items that could not start
            "run_waiting", "runner_old_version", "pool_no_runner", "trigger_events_kept", "queue_held");
    /** Kinds that raise an alert per event (cleared by acknowledging); the others follow a state. */
    public static final Set<String> EVENTS = Set.of("run_failed", "agent_raised", "schedule_missed", "run_succeeded", "run_ended");
    /**
     * Notify me (29 Nov 2026): anyone who may see an agent can ask to be told, in their own task inbox (in the bell
     * when the bell's list is on, N4), when its runs fail
     * or succeed (rules run_failed / run_succeeded scoped to the agent), or when one run ends (run_ended, scoped to the run,
     * removed once it has told them). These personal rules need no alerts.manage; their owner lists and removes them.
     */
    static final String MINE = "My notice: ";
    static final Set<String> RUN_ENDS = Set.of("success", "failed", "stopped");
    /**
     * schedule_missed (29 Nov 2026): a schedule's run did not start: its time was missed, the previous run was still
     * going, or starting it failed (its owner disabled, no runner, a licence limit...). A holiday skip is meant, so it
     * raises nothing. What the scheduler wrote to the audit trail is read.
     */
    static final List<String> SCHEDULE_PROBLEMS = List.of("schedule.skip_missed", "schedule.skip_overlap", "schedule.fire");
    /** Teams recipients: teams:FOLDER/CREDENTIAL/ATTRIBUTE, the Teams address kept in the vault (anyone with it can post). */
    static final String TEAMS = "teams:[A-Za-z0-9_.\\- ]{1,80}/[A-Za-z0-9_.\\- ]{1,120}/[A-Za-z0-9_.\\- ]{1,80}";
    /** A webhook kept as a vault reference, like a Teams address: vault:FOLDER/CREDENTIAL/ATTRIBUTE. */
    static final String VAULT_REF = "vault:[A-Za-z0-9_.\\- ]{1,80}/[A-Za-z0-9_.\\- ]{1,120}/[A-Za-z0-9_.\\- ]{1,80}";
    public static final Set<String> AGENT_KINDS = Set.of("run_failed", "failure_rate", "run_long", "agent_raised", "run_succeeded", "run_waiting");
    /** AL1: kinds about agents; a rule of these for any agent that sends outside needs its maker to see every folder. */
    static final Set<String> ANY_AGENT_KINDS = Set.of("run_failed", "failure_rate", "run_long", "agent_raised", "run_succeeded", "run_waiting", "schedule_missed", "trigger_events_kept");
    /** Alerts one run may raise: an agent stuck in a loop cannot flood people. */
    public static final int PER_RUN = 20;
    /** At most this many new alerts per rule per check: a storm of failures raises a summary for the rest. */
    public static final int BURST = 20;
    /** Finished runs needed before a failure rate counts (a rule may ask for more: min_runs). */
    public static final int MIN_RUNS = 3;
    /** AL6: event rules read new rows in pages of this many, until caught up (at most PAGES pages a check). */
    static final int PAGE = 1000, PAGES = 50;
    /** AL11: the most alerts one CSV holds. */
    static final int EXPORT_MAX = 10_000;

    private final ModuleContext ctx;
    private final Db db;
    final AlertSecrets secrets;
    final AlertAudience audience;
    final AlertActions actions;
    final AlertSender sender;
    private Instant lastCheck = Instant.EPOCH;

    public Alerts(ModuleContext ctx) {
        this.ctx = ctx; this.db = ctx.db();
        this.secrets = new AlertSecrets(ctx);
        this.audience = new AlertAudience(ctx);
        this.actions = new AlertActions(ctx, audience);
        this.sender = new AlertSender(ctx, secrets);
    }

    public AlertActions actions() { return actions; }
    public AlertSender sender() { return sender; }

    // ---------- rules ----------

    /** The rules this person may see; the webhook only as has_webhook, and only to rule managers (AL2). */
    public List<Map<String, Object>> rules(User by) {
        ctx.require(by, "analytics.view", "view alert rules");
        boolean manager = ctx.can(by, "alerts.manage");
        List<Object> vp = new ArrayList<>();
        List<String> vc = new ArrayList<>(List.of("rule_id = ?", "status = 'open'"));
        vp.add("");
        audience.where(by, vc, vp);
        String where = " WHERE " + String.join(" AND ", vc);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT * FROM alert_rules ORDER BY name")) {
            if (hidden(by, r)) continue;
            boolean hook = secrets.migrate(new LinkedHashMap<>(r));
            Map<String, Object> m = new LinkedHashMap<>(r);
            m.remove("webhook_url"); m.remove("webhook_vault");
            if (manager) m.put("has_webhook", hook);
            m.put("notify_to", csv(r.get("notify_to")));
            m.put("escalate_to", csv(r.get("escalate_to")));
            m.put("quiet_days", csv(r.get("quiet_days")));
            String held = AlertTiming.held(r, now());
            if (held != null) m.put("held", held);
            vp.set(0, r.get("id"));
            m.put("open", ctx.count("SELECT COUNT(*) AS n FROM alerts" + where, vp.toArray()));
            out.add(m);
        }
        return out;
    }

    /** Whether a rule is about an agent (or a run of one) this person may not see. */
    private boolean hidden(User by, Map<String, Object> r) {
        if (!(r.get("scope") instanceof String scope)) return false;
        if (AGENT_KINDS.contains(r.get("kind"))) return !ctx.mayView(by, scope);
        if (!"run_ended".equals(r.get("kind"))) return false;
        Map<String, Object> run = db.one("SELECT bot_path FROM runs WHERE id = ?", scope);
        return run != null && !ctx.mayView(by, (String) run.get("bot_path"));
    }

    /** The rule, when it exists and this person may see it; else not found (so its existence is not told). */
    private Map<String, Object> visibleRule(User by, String id) {
        Map<String, Object> r = db.one("SELECT * FROM alert_rules WHERE id = ?", id);
        if (r == null || hidden(by, r)) throw notFound("Alert rule");
        return r;
    }

    /** An agent or folder moved: rules and Notify me notices about it follow, and its open failure-rate alerts stay the same alerts. */
    void pathMoved(String from, String to) {
        for (Map<String, Object> r : db.query("SELECT id, kind, name, scope FROM alert_rules WHERE scope IS NOT NULL")) {
            if (!AGENT_KINDS.contains(r.get("kind"))) continue;
            String old = (String) r.get("scope"), moved = ModuleContext.movedPath(old, from, to), name = (String) r.get("name");
            if (moved == null) continue;
            if (name.startsWith(MINE + name(old))) name = MINE + name(moved) + name.substring((MINE + name(old)).length());
            db.update("UPDATE alert_rules SET scope = ?, name = ? WHERE id = ?", moved, name.length() > 120 ? name.substring(0, 120) : name, r.get("id"));
        }
        for (Map<String, Object> a : db.query("SELECT id, rule_id, subject FROM alerts WHERE kind = 'failure_rate' AND open_key IS NOT NULL")) {
            String moved = ModuleContext.movedPath((String) a.get("subject"), from, to);
            if (moved != null) db.update("UPDATE alerts SET subject = ?, open_key = ? WHERE id = ?", moved, openKey(a.get("rule_id"), moved), a.get("id"));
        }
    }

    private static String openKey(Object ruleId, String subject) {
        String key = ruleId + "|" + subject;
        return key.length() > 450 ? ruleId + "|#" + sha256(subject) : key;
    }

    /** People and roles named now must exist (one removed since the last save stays until someone takes it off). */
    private void known(List<String> to, Object before) {
        List<String> had = csv(before);
        for (String s : to) if ((s.startsWith("user:") || s.startsWith("role:")) && !had.contains(s) && !ctx.principalExists(s))
            throw new OoaException("CR.BAD_INPUT", "There is no " + (s.startsWith("user:") ? "person " : "role ") + s.substring(5), "Choose people and roles from the list.");
    }

    /** Checks a list of recipients (people, roles, addresses, Teams in the vault) and returns it. */
    private List<String> recipients(User by, Object v, String what) {
        List<String> to = new ArrayList<>();
        if (v instanceof List<?> l) for (Object o : l) {
            String s = String.valueOf(o).trim();
            if (s.isEmpty() || to.contains(s)) continue;
            if (!s.matches("(role|user):[A-Za-z0-9_.@-]{1,80}") && !s.matches("[^@\\s,]{1,80}@[^@\\s,]{1,200}") && !s.matches(TEAMS))
                throw new OoaException("CR.BAD_INPUT", what + ": user:NAME, role:NAME, an e-mail address or teams:FOLDER/CREDENTIAL/ATTRIBUTE (the Teams address in the vault): " + s);
            if (s.startsWith("teams:") && !ctx.consumesVaultFolder(by.username(), by.role(), s.substring(6, s.indexOf('/'))))
                throw new OoaException("CR.FORBIDDEN", "You may not use the vault folder " + s.substring(6, s.indexOf('/')) + " for the Teams address",
                        "Ask the folder's owner to add you as a consumer, or keep the Teams address in a vault folder you may use.");
            to.add(s);
        }
        if (to.size() > 30) throw new OoaException("CR.BAD_INPUT", "At most 30 recipients");
        return to;
    }

    /** Whether a list sends outside One CommandCenter's people: an address no person has, or Teams. */
    private boolean outside(List<String> to) {
        for (String s : to) if (s.startsWith("teams:") || (s.contains("@") && !s.startsWith("user:") && !s.startsWith("role:") && audience.personByAddress(s) == null)) return true;
        return false;
    }

    /**
     * Makes or changes a rule. The webhook: webhook_url (an http or https address, or vault:FOLDER/CREDENTIAL/ATTRIBUTE)
     * replaces it, remove_webhook takes it off, new_secret makes a new signing secret; left out, it stays. The answer
     * carries the signing secret when it is new (shown once).
     */
    public Map<String, Object> saveRule(User by, String id, Map<String, Object> b, String ip) {
        ctx.require(by, "alerts.manage", "manage alert rules");
        String name = b.get("name") instanceof String given ? given.trim() : "";
        if (name.isEmpty() || name.length() > 120) throw new OoaException("CR.BAD_INPUT", "Alert rule names have 1 to 120 characters");
        Map<String, Object> before = id == null || id.isBlank() ? null : visibleRule(by, id);
        if (name.startsWith(MINE) && (before == null || !String.valueOf(before.get("name")).startsWith(MINE)))
            throw new OoaException("CR.BAD_INPUT", "Names starting with \"" + MINE.strip() + "\" are kept for people's own notices", "Choose another name.");
        if (before != null && b.get("updated") instanceof String seen && !seen.isBlank() && !Dashboards.sameTime(seen, before.get("updated")))
            throw new OoaException("ALERT.RULE_CHANGED", "Someone changed this alert rule after you opened it", "Close it, open the rule again and make your changes there.");
        String kind = String.valueOf(b.get("kind"));
        if (!KINDS.contains(kind)) throw new OoaException("CR.BAD_INPUT", "Alert kinds: " + KINDS);
        String scope = b.get("scope") instanceof String s && !s.isBlank() ? s.trim() : null;
        if (scope != null) checkScope(by, kind, scope);
        Double threshold = threshold(kind, b);
        Integer window = window(kind, b);
        Integer minRuns = kind.equals("failure_rate") && b.get("min_runs") != null && !String.valueOf(b.get("min_runs")).isBlank()
                ? (int) (double) number(b.get("min_runs"), MIN_RUNS, 1, 100_000, "Count from 1 to 100,000 finished runs") : null;
        List<String> to = recipients(by, b.get("notify_to"), "Send to");
        List<String> escalateTo = recipients(by, b.get("escalate_to"), "Escalate to");
        known(to, before == null ? null : before.get("notify_to"));
        known(escalateTo, before == null ? null : before.get("escalate_to"));
        Integer escalate = b.get("escalate_minutes") != null && !String.valueOf(b.get("escalate_minutes")).isBlank()
                ? (int) (double) number(b.get("escalate_minutes"), 30, 1, 10_080, "Escalate after 1 minute to 7 days") : null;
        if (escalate != null && escalateTo.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Say whom to escalate to", "Add people, roles or addresses to Escalate to, or leave the minutes empty.");
        if (escalate == null) escalateTo = List.of();
        String[] quiet = AlertTiming.quietOf(b);
        // the webhook (AL2): a new address or vault reference, or kept as it is
        String hookUrl = null, hookRef = null;
        boolean removeHook = Boolean.TRUE.equals(b.get("remove_webhook"));
        if (b.get("webhook_url") instanceof String w && !w.isBlank()) {
            w = w.trim();
            if (w.matches(VAULT_REF)) {
                String folder = w.substring(6, w.indexOf('/'));
                if (!ctx.consumesVaultFolder(by.username(), by.role(), folder))
                    throw new OoaException("CR.FORBIDDEN", "You may not use the vault folder " + folder + " for the webhook", "Ask the folder's owner to add you as a consumer, or keep the address in a vault folder you may use.");
                hookRef = w.substring(6);
            } else {
                if (!w.matches("https?://\\S{1,990}")) throw new OoaException("CR.BAD_INPUT", "The webhook is an http or https address, or vault:FOLDER/CREDENTIAL/ATTRIBUTE");
                ctx.checkHost(w, "The webhook");
                hookUrl = w;
            }
        }
        boolean hadHook = id != null && !id.isBlank() && secrets.read(id) != null;
        boolean hook = hookUrl != null || hookRef != null || (hadHook && !removeHook);
        if (to.isEmpty() && !hook) throw new OoaException("CR.BAD_INPUT", "Send the alert to someone or to a webhook");
        // AL1: a rule about any agent that sends outside needs its maker to see every folder
        if (scope == null && ANY_AGENT_KINDS.contains(kind) && (hook || outside(to) || outside(escalateTo)) && ctx.folderScope(by, "view", "bot_path", new ArrayList<>()) != null)
            throw new OoaException("ALERT.OUTSIDE_NEEDS_ALL_FOLDERS", "A rule about any agent that sends to e-mail addresses outside, Teams or a webhook needs access to every folder",
                    "Choose one agent you may see, send only to people and roles (each is told only what they may see), or ask someone who sees every folder to make the rule.");
        String severity = "critical".equals(b.get("severity")) ? "critical" : "warning";
        boolean enabled = !Boolean.FALSE.equals(b.get("enabled"));
        boolean created = id == null || id.isBlank();
        if (created) {
            id = id("alrule");
            // last_checked: a new rule counts what happens from now on, not what happened before it
            db.update("INSERT INTO alert_rules (id, name, kind, scope, threshold, window_minutes, notify_to, webhook_url, severity, enabled, created_by, created, updated, updated_by, last_checked, "
                    + "min_runs, escalate_minutes, escalate_to, quiet_days, quiet_from, quiet_to, quiet_zone) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    id, name, kind, scope, threshold, window, String.join(",", to), null, severity, enabled, by.username(), now(), now(), by.username(), now(),
                    minRuns, escalate, String.join(",", escalateTo), quiet[0], quiet[1], quiet[2], quiet[3]);
        } else {
            db.update("UPDATE alert_rules SET name = ?, kind = ?, scope = ?, threshold = ?, window_minutes = ?, notify_to = ?, severity = ?, enabled = ?, updated = ?, updated_by = ?, "
                    + "min_runs = ?, escalate_minutes = ?, escalate_to = ?, quiet_days = ?, quiet_from = ?, quiet_to = ?, quiet_zone = ? WHERE id = ?",
                    name, kind, scope, threshold, window, String.join(",", to), severity, enabled, now(), by.username(), minRuns, escalate, String.join(",", escalateTo),
                    quiet[0], quiet[1], quiet[2], quiet[3], id);
        }
        String secret = null;
        if (hookUrl != null || hookRef != null) secret = secrets.store(id, hookUrl, hookRef, Boolean.TRUE.equals(b.get("new_secret")));
        else if (removeHook) secrets.store(id, null, null, false);
        else if (hadHook && Boolean.TRUE.equals(b.get("new_secret"))) secret = secrets.newSecret(id);
        boolean newSecret = secret != null && (!hadHook || Boolean.TRUE.equals(b.get("new_secret")));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("name", name); details.put("kind", kind); details.put("scope", scope); details.put("notify_to", to); details.put("webhook", hook); details.put("enabled", enabled);
        if (escalate != null) { details.put("escalate_minutes", escalate); details.put("escalate_to", escalateTo); }
        if (quiet[1] != null) details.put("quiet", quiet[1] + "-" + quiet[2] + " " + quiet[3]);
        if (newSecret) details.put("new_signing_secret", true);
        ctx.audit(by.username(), "alert.rule.save", "alert_rule", id, details, "ok", ip);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("updated", String.valueOf(db.one("SELECT updated FROM alert_rules WHERE id = ?", id).get("updated")));
        if (newSecret) out.put("webhook_secret", secret);   // shown once, to set up the receiver's check
        return out;
    }

    private static Double threshold(String kind, Map<String, Object> b) {
        return switch (kind) {
            case "failure_rate" -> number(b.get("threshold"), 50, 1, 100, "The failure rate is 1 to 100%");
            case "queue_overdue" -> number(b.get("threshold"), 1, 1, 1_000_000, "Overdue items are 1 or more");
            case "ai_budget" -> number(b.get("threshold"), 80, 1, 100, "The share of the budget is 1 to 100%");
            case "trigger_events_kept" -> number(b.get("threshold"), 1, 1, 1_000_000, "Events waiting are 1 or more");
            default -> null;
        };
    }

    private static Integer window(String kind, Map<String, Object> b) {
        return switch (kind) {
            case "failure_rate" -> (int) (double) number(b.get("window_minutes"), 60, 5, 10_080, "The period is 5 minutes to 7 days");
            case "run_long" -> (int) (double) number(b.get("window_minutes"), 60, 1, 10_080, "Running longer than 1 minute to 7 days");
            case "runner_offline" -> (int) (double) number(b.get("window_minutes"), 5, 1, 1_440, "Silent for 1 minute to 1 day");
            case "run_waiting" -> (int) (double) number(b.get("window_minutes"), 15, 1, 10_080, "Waiting longer than 1 minute to 7 days");
            case "pool_no_runner" -> (int) (double) number(b.get("window_minutes"), 5, 1, 1_440, "No free runner for 1 minute to 1 day");
            default -> null;
        };
    }

    private void checkScope(User by, String kind, String scope) {
        switch (kind) {
            case "run_failed", "failure_rate", "run_long", "agent_raised" -> ctx.requirePathAccess(by.username(), by.role(), scope, "view", "watch this agent");
            case "runner_offline" -> { if (db.one("SELECT id FROM devices WHERE id = ?", scope) == null) throw notFound("Runner"); }
            case "queue_overdue" -> { if (db.one("SELECT id FROM queues WHERE id = ?", scope) == null) throw notFound("Work queue"); }
            case "ai_budget" -> { if (db.one("SELECT name FROM model_connections WHERE name = ?", scope) == null) throw notFound("Model connection"); }
            case "schedule_missed" -> { if (db.one("SELECT id FROM schedules WHERE id = ?", scope) == null) throw notFound("Schedule"); }
            case "run_succeeded", "run_waiting" -> ctx.requirePathAccess(by.username(), by.role(), scope, "view", "watch this agent");
            case "runner_old_version" -> { if (db.one("SELECT id FROM devices WHERE id = ?", scope) == null) throw notFound("Runner"); }
            case "pool_no_runner" -> { if (db.one("SELECT id FROM device_pools WHERE id = ?", scope) == null) throw notFound("Runner pool"); }
            case "trigger_events_kept" -> { if (db.one("SELECT id FROM triggers WHERE id = ?", scope) == null) throw notFound("Trigger"); }
            case "queue_held" -> { if (db.one("SELECT id FROM queues WHERE id = ?", scope) == null) throw notFound("Work queue"); }
            case "run_ended" -> {
                Map<String, Object> run = db.one("SELECT bot_path FROM runs WHERE id = ?", scope);
                if (run == null) throw notFound("Run");
                ctx.requirePathAccess(by.username(), by.role(), (String) run.get("bot_path"), "view", "watch this run");
            }
            default -> { }
        }
    }

    private static double number(Object v, double dflt, double min, double max, String rule) {
        if (v == null || String.valueOf(v).isBlank()) return dflt;
        double d;
        try { d = v instanceof Number n ? n.doubleValue() : Double.parseDouble(String.valueOf(v).trim()); }
        catch (NumberFormatException e) { throw new OoaException("CR.BAD_INPUT", rule); }
        if (!(d >= min && d <= max)) throw new OoaException("CR.BAD_INPUT", rule);
        return d;
    }

    public void setEnabled(User by, String id, boolean enabled, String ip) {
        ctx.require(by, "alerts.manage", "manage alert rules");
        visibleRule(by, id);
        if (db.update("UPDATE alert_rules SET enabled = ?, updated = ?, updated_by = ? WHERE id = ?", enabled, now(), by.username(), id) == 0) throw notFound("Alert rule");
        ctx.audit(by.username(), enabled ? "alert.rule.enable" : "alert.rule.disable", "alert_rule", id, null, "ok", ip);
    }

    /** AL8: snoozes a rule for some minutes (0 ends the snooze): its alerts are still raised and listed, nobody is told. */
    public Map<String, Object> snooze(User by, String id, Object minutes, String ip) {
        ctx.require(by, "alerts.manage", "manage alert rules");
        int m = (int) number(minutes, 60, 0, 43_200, "Snooze for 0 minutes to 30 days");
        visibleRule(by, id);
        Instant until = m == 0 ? null : now().plus(Duration.ofMinutes(m));
        if (db.update("UPDATE alert_rules SET snooze_until = ? WHERE id = ?", until, id) == 0) throw notFound("Alert rule");
        ctx.audit(by.username(), m == 0 ? "alert.rule.unsnooze" : "alert.rule.snooze", "alert_rule", id, until == null ? null : Map.of("until", until.toString()), "ok", ip);
        return Map.of("snooze_until", until == null ? "" : until.toString());
    }

    public void deleteRule(User by, String id, String ip) {
        ctx.require(by, "alerts.manage", "manage alert rules");
        visibleRule(by, id);
        if (db.update("DELETE FROM alert_rules WHERE id = ?", id) == 0) throw notFound("Alert rule");
        for (Map<String, Object> a : db.query("SELECT id FROM alerts WHERE rule_id = ? AND status <> 'cleared'", id)) {   // their history stays, and says why they ended
            db.update("UPDATE alerts SET status = 'cleared', cleared = ?, open_key = NULL WHERE id = ?", now(), a.get("id"));
            AlertActions.history(db, (String) a.get("id"), by.username(), "cleared", "the rule was deleted");
            ctx.emitEvent("alert.cleared", Map.of("alert_id", a.get("id")));   // the bell's notice ends too
        }
        db.update("UPDATE alert_sends SET status = 'failed', last_error = 'The rule was deleted' WHERE rule_id = ? AND status = 'pending'", id);
        ctx.audit(by.username(), "alert.rule.delete", "alert_rule", id, null, "ok", ip);
    }

    /** Sends a test alert through the rule's recipients and webhook now, to check they arrive; says what happened to each. */
    public Map<String, Object> test(User by, String id, String ip) {
        ctx.require(by, "alerts.manage", "manage alert rules");
        Map<String, Object> rule = visibleRule(by, id);
        String text = "Test of the alert rule " + rule.get("name") + ", sent by " + by.username() + ".";
        String testId = "test_" + id("t");
        Map<String, Object> sent = deliver(rule, testId, text, "#/alerts", Map.of("kind", "test"), null, "test");
        // the posts go now, so the answer says how they went
        for (Map<String, Object> s : db.query("SELECT id, target FROM alert_sends WHERE alert_id = ?", testId)) {
            AlertSender.Outcome o = sender.attempt((String) s.get("id"));
            String t = String.valueOf(s.get("target"));
            String how = o.ok() ? "sent" + (o.status() > 0 ? " (HTTP " + o.status() + ")" : "") : "failed: " + o.error();
            if (t.equals("webhook")) sent.put("webhook", how);
            else {
                String key = o.ok() ? "teams" : "not_teams";
                @SuppressWarnings("unchecked") List<Object> l = new ArrayList<>(sent.get(key) instanceof List<?> x ? (List<Object>) x : List.of());
                l.add(t.substring(6));
                sent.put(key, l);
                if (!o.ok()) sent.put("teams_note", "Teams " + t.substring(6) + ": " + how);
            }
        }
        db.update("UPDATE alert_sends SET status = 'failed' WHERE alert_id = ? AND status = 'pending'", testId);   // a test is tried once
        sent.remove("teams_waiting");
        if (sent.get("bell") instanceof List<?> to) {   // N4: the named people see the test in their bell (nothing to acknowledge)
            Map<String, Object> ev = new LinkedHashMap<>();
            ev.put("rule", rule.get("name")); ev.put("kind", rule.get("kind")); ev.put("severity", rule.get("severity"));
            ev.put("subject", "Test"); ev.put("message", text); ev.put("to", to); ev.put("test", true);
            ctx.emitEvent("alert.raised", ev);
        }
        ctx.audit(by.username(), "alert.rule.test", "alert_rule", id, sent, "ok", ip);
        return sent;
    }

    /** AL11: what a rule (as it would be saved) matches now, as the person may see it; event rules look back a day. */
    public Map<String, Object> preview(User by, Map<String, Object> b) {
        ctx.require(by, "alerts.manage", "manage alert rules");
        String kind = String.valueOf(b.get("kind"));
        if (!KINDS.contains(kind) || kind.equals("agent_raised") || kind.equals("run_ended"))
            throw new OoaException("CR.BAD_INPUT", "A preview is for a rule that watches runs, runners, queues, budgets, schedules, pools or triggers", "Choose what to watch for first.");
        String scope = b.get("scope") instanceof String s && !s.isBlank() ? s.trim() : null;
        if (scope != null) checkScope(by, kind, scope);
        Map<String, Object> rule = new HashMap<>();
        rule.put("id", "preview"); rule.put("kind", kind); rule.put("scope", scope); rule.put("threshold", threshold(kind, b)); rule.put("window_minutes", window(kind, b));
        if (kind.equals("failure_rate") && b.get("min_runs") != null && !String.valueOf(b.get("min_runs")).isBlank()) rule.put("min_runs", (int) number(b.get("min_runs"), MIN_RUNS, 1, 100_000, "Count from 1 to 100,000 finished runs"));
        Instant now = now();
        boolean event = EVENTS.contains(kind);
        List<Map<String, Object>> out = new ArrayList<>();
        int hidden = 0, total = 0;
        for (Hit h : hits(rule, event ? now.minus(Duration.ofDays(1)) : now, now, false)) {
            Map<String, Object> a = new HashMap<>();
            a.put("kind", kind); a.put("subject", h.subject()); a.put("bot_path", h.bot());
            if (!audience.visible(by, a)) { hidden++; continue; }
            total++;
            if (out.size() < 50) out.add(new LinkedHashMap<>(Map.of("subject", h.label() == null ? h.subject() : h.label(), "message", h.message(), "link", h.link() == null ? "" : h.link())));
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("matches", out); r.put("count", total);
        if (hidden > 0) r.put("hidden", hidden);
        r.put("looked_at", event ? "the last 24 hours" : "now");
        return r;
    }

    // ---------- Notify me (personal rules) ----------

    /**
     * Tells the person in their task inbox: when the agent's runs fail, succeed or either (b.agent, b.on), or when one run
     * ends (b.run). Needs only that they may see the agent. Asking again for the same thing changes nothing.
     */
    public Map<String, Object> notifyMe(User by, Map<String, Object> b, String ip) {
        String to = "user:" + by.username();
        List<String[]> wanted = new ArrayList<>();   // {kind, scope, label}
        if (b.get("run") instanceof String run && !run.isBlank()) {
            checkScope(by, "run_ended", run.strip());
            Map<String, Object> r = db.one("SELECT bot_path FROM runs WHERE id = ?", run.strip());
            wanted.add(new String[] {"run_ended", run.strip(), name((String) r.get("bot_path")) + " (this run) ends"});
        } else if (b.get("agent") instanceof String agent && !agent.isBlank()) {
            String on = String.valueOf(b.getOrDefault("on", "failure"));
            // run review R11: also when a run takes too long or waits too long to start (window: minutes)
            if (!Set.of("failure", "success", "either", "long", "waiting").contains(on)) throw new OoaException("CR.BAD_INPUT", "on is failure, success, either, long or waiting");
            ctx.requirePathAccess(by.username(), by.role(), agent.strip(), "view", "be told about this agent");
            if (on.equals("long") || on.equals("waiting")) {
                int minutes = (int) (double) number(b.get("window_minutes"), on.equals("long") ? 60 : 15, 1, 10_080, "1 minute to 7 days");
                wanted.add(new String[] {on.equals("long") ? "run_long" : "run_waiting", agent.strip(), name(agent.strip()) + (on.equals("long") ? " runs longer than " : " waits to start longer than ") + minutes(minutes), String.valueOf(minutes)});
            } else {
                if (!on.equals("success")) wanted.add(new String[] {"run_failed", agent.strip(), name(agent.strip()) + " fails"});
                if (!on.equals("failure")) wanted.add(new String[] {"run_succeeded", agent.strip(), name(agent.strip()) + " succeeds"});
            }
        } else throw new OoaException("CR.BAD_INPUT", "Give the agent (and on: failure, success or either) or the run to be told about");
        List<String> ids = new ArrayList<>();
        for (String[] w : wanted) {
            Integer window = w.length > 3 ? Integer.valueOf(w[3]) : null;
            Map<String, Object> have = db.one("SELECT id FROM alert_rules WHERE kind = ? AND scope = ? AND notify_to = ? AND created_by = ?", w[0], w[1], to, by.username());
            if (have != null) {
                if (window != null) db.update("UPDATE alert_rules SET window_minutes = ?, name = ? WHERE id = ?", window, MINE + w[2], have.get("id"));
                ids.add((String) have.get("id"));
                continue;
            }
            String id = id("alrule");
            db.update("INSERT INTO alert_rules (id, name, kind, scope, threshold, window_minutes, notify_to, webhook_url, severity, enabled, created_by, created, updated, updated_by, last_checked) "
                    + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)", id, MINE + w[2], w[0], w[1], null, window, to, null, "warning", true, by.username(), now(), now(), by.username(), now());
            ctx.audit(by.username(), "alert.notify_me", "alert_rule", id, Map.of("kind", w[0], "scope", w[1]), "ok", ip);
            ids.add(id);
        }
        return Map.of("ids", ids, "notices", mine(by));
    }

    /** The person's own notices: what each tells them about (and the minutes, for runs too long or waiting too long). */
    public List<Map<String, Object>> mine(User by) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT id, name, kind, scope, window_minutes, created FROM alert_rules WHERE created_by = ? AND notify_to = ? ORDER BY created",
                by.username(), "user:" + by.username())) {
            if (!String.valueOf(r.get("name")).startsWith(MINE)) continue;
            Map<String, Object> m = new LinkedHashMap<>(r);
            m.put("name", String.valueOf(r.get("name")).substring(MINE.length()));
            out.add(m);
        }
        return out;
    }

    /** Removes one of the person's own notices. */
    public void removeMine(User by, String id, String ip) {
        Map<String, Object> r = db.one("SELECT name FROM alert_rules WHERE id = ? AND created_by = ? AND notify_to = ?", id, by.username(), "user:" + by.username());
        if (r == null || !String.valueOf(r.get("name")).startsWith(MINE)) throw notFound("Notice");
        db.update("DELETE FROM alert_rules WHERE id = ?", id);
        db.update("UPDATE alerts SET status = 'cleared', cleared = ?, open_key = NULL WHERE rule_id = ? AND status <> 'cleared'", now(), id);
        ctx.audit(by.username(), "alert.notify_me.remove", "alert_rule", id, null, "ok", ip);
    }

    // ---------- alerts ----------

    /** The list's filters (status, rule, severity, words) and what the person may see, as SQL conditions. */
    private String filters(User by, Map<String, String> q, List<Object> p) {
        List<String> conds = new ArrayList<>();
        String status = q.getOrDefault("status", "open");
        if (Set.of("open", "acknowledged", "cleared").contains(status)) { conds.add("status = ?"); p.add(status); }
        if (q.get("rule") != null && !q.get("rule").isBlank()) { conds.add("rule_id = ?"); p.add(q.get("rule")); }
        if (Set.of("critical", "warning").contains(q.getOrDefault("severity", ""))) { conds.add("severity = ?"); p.add(q.get("severity")); }
        if ("me".equals(q.get("taken"))) { conds.add("taken_by = ?"); p.add(by.username()); }
        // a person's own notices (Notify me) are theirs: not in other people's list or count
        conds.add("(rule_name IS NULL OR rule_name NOT LIKE 'My notice: %' OR rule_id IN (SELECT id FROM alert_rules WHERE created_by = ?))");
        p.add(by.username());
        String words = q.getOrDefault("q", "").trim().toLowerCase(Locale.ROOT);
        if (!words.isEmpty()) {
            conds.add("(LOWER(COALESCE(message, '')) LIKE ? ESCAPE '!' OR LOWER(COALESCE(rule_name, '')) LIKE ? ESCAPE '!' OR LOWER(COALESCE(subject_label, '')) LIKE ? ESCAPE '!' OR LOWER(COALESCE(subject, '')) LIKE ? ESCAPE '!')");
            String like = "%" + words.replace("!", "!!").replace("%", "!%").replace("_", "!_").replace("[", "![") + "%";
            p.addAll(List.of(like, like, like, like));
        }
        audience.where(by, conds, p);   // AL3/AL7: only what the person may see, before paging
        return conds.isEmpty() ? "" : " WHERE " + String.join(" AND ", conds);
    }

    /**
     * Alerts, newest first: status open (the default), acknowledged, cleared or all; rule; severity (critical or
     * warning); q, words in the message, rule or subject; taken=me; paged by limit and offset. more says a next page
     * exists. Only alerts the person may see are read and counted (AL3/AL7).
     */
    public Map<String, Object> list(User by, Map<String, String> q) {
        ctx.require(by, "analytics.view", "view alerts");
        List<Object> p = new ArrayList<>();
        String where = filters(by, q, p);
        int limit = Math.max(1, Math.min(500, intOr(q.get("limit"), 100))), offset = Math.max(0, intOr(q.get("offset"), 0));
        List<Map<String, Object>> out = new ArrayList<>();
        boolean more = false;
        for (Map<String, Object> a : db.query("SELECT * FROM alerts" + where + " ORDER BY raised DESC, id DESC LIMIT " + (limit + 1) + " OFFSET " + offset, p.toArray())) {
            if (out.size() >= limit) { more = true; break; }
            Map<String, Object> m = new LinkedHashMap<>(a);
            m.remove("open_key"); m.remove("clean_checks");
            if (a.get("delivery") instanceof String d && !d.isBlank()) { try { m.put("delivery", JsonLite.parse(d)); } catch (RuntimeException ignored) { } }
            out.add(m);
        }
        List<Object> op = new ArrayList<>();
        String openWhere = filters(by, Map.of("status", "open"), op);
        return Map.of("alerts", out, "open", ctx.count("SELECT COUNT(*) AS n FROM alerts" + openWhere, op.toArray()), "more", more);
    }

    /** AL11: the alerts list as CSV, with the same filters (at most 10,000 rows); audited. */
    public String csvExport(User by, Map<String, String> q, String ip) {
        ctx.require(by, "analytics.view", "view alerts");
        List<Object> p = new ArrayList<>();
        String where = filters(by, q, p);
        StringBuilder sb = new StringBuilder(ModuleContext.csvRow(List.of("Raised", "Severity", "Status", "Rule", "Alert", "About", "On it", "Acknowledged by", "Acknowledged", "Comment", "Cleared")));
        int n = 0;
        for (Map<String, Object> a : db.query("SELECT * FROM alerts" + where + " ORDER BY raised DESC, id DESC LIMIT " + EXPORT_MAX, p.toArray())) {
            List<String> cells = new ArrayList<>();
            for (String k : List.of("raised", "severity", "status", "rule_name", "message", "subject_label", "taken_by", "acknowledged_by", "acknowledged", "ack_comment", "cleared"))
                cells.add(a.get(k) == null ? "" : String.valueOf(a.get(k)));
            sb.append(ModuleContext.csvRow(cells));
            n++;
        }
        ctx.audit(by.username(), "alert.export", "alerts", null, Map.of("rows", n, "filters", new TreeMap<>(q)), "ok", ip);
        return sb.toString();
    }

    /** Marks alerts as seen (AL4: alerts.acknowledge); kept for callers without a comment. */
    public Map<String, Object> acknowledge(User by, List<?> ids, String ip) { return actions.acknowledge(by, ids, null, ip); }

    // ---------- checking ----------

    /** Called by the server clock (every 15 seconds on the leader): checks the rules once a minute. */
    public void checkIfDue() {
        if (Duration.between(lastCheck, Instant.now()).toSeconds() < 60) return;
        lastCheck = Instant.now();
        check();
    }

    /**
     * Checks every enabled rule now (one rule failing to check never stops the others), then escalates. One check at a
     * time; each rule is read when its turn comes, so one snoozed, changed or deleted meanwhile is taken as it is then.
     */
    public synchronized void check() {
        for (Map<String, Object> listed : db.query("SELECT id FROM alert_rules WHERE enabled = ?", true)) {
            Map<String, Object> rule = db.one("SELECT * FROM alert_rules WHERE id = ? AND enabled = ?", listed.get("id"), true);
            if (rule == null) continue;
            try { checkRule(rule); }
            catch (RuntimeException e) { ctx.audit("system", "alert.check", "alert_rule", (String) rule.get("id"), Map.of("error", String.valueOf(e.getMessage())), "failed", null); }
        }
        try { tellHeld(now()); }
        catch (RuntimeException e) { ctx.audit("system", "alert.tell", "alerts", null, Map.of("error", String.valueOf(e.getMessage())), "failed", null); }
        try { escalate(now()); }
        catch (RuntimeException e) { ctx.audit("system", "alert.escalate", "alerts", null, Map.of("error", String.valueOf(e.getMessage())), "failed", null); }
    }

    /** Compares dotted versions number by number (2.10 is after 2.9); text parts compare as text. */
    static int compareVersions(String a, String b) {
        String[] x = a.split("[.-]"), y = b.split("[.-]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            String p = i < x.length ? x[i] : "0", q = i < y.length ? y[i] : "0";
            int c;
            try { c = Long.compare(Long.parseLong(p), Long.parseLong(q)); } catch (NumberFormatException e) { c = p.compareTo(q); }
            if (c != 0) return c;
        }
        return 0;
    }

    /** One condition found: the subject it is about, what to say, where it leads and the agent it concerns (for who may see it). */
    record Hit(String subject, String label, String message, String link, String bot) {}

    public void checkRule(Map<String, Object> rule) {
        Instant now = now();
        Instant since = rule.get("last_checked") == null ? now : Instant.parse(String.valueOf(rule.get("last_checked")));
        List<Hit> hits = hits(rule, since, now, true);
        raise(rule, hits, now);
        db.update("UPDATE alert_rules SET last_checked = ? WHERE id = ?", now, rule.get("id"));
    }

    /** Event rows (runs, audit entries) read in pages until caught up (AL6); the rows' time column gives the next page's start. */
    private List<Map<String, Object>> pages(String select, String timeColumn, Instant since, Instant now, Object[] extra) {
        List<Map<String, Object>> all = new ArrayList<>();
        Instant from = since;
        boolean first = true;
        for (int page = 0; page < PAGES; page++) {
            Object[] params = new Object[2 + extra.length];
            params[0] = from; params[1] = now;
            System.arraycopy(extra, 0, params, 2, extra.length);
            // the first page starts after the last check; the next ones at the time the page before ended (rows at that
            // time may be read twice: the database keeps one alert per rule and subject)
            List<Map<String, Object>> rows = db.query(select.replace("@FROM", first ? timeColumn + " > ?" : timeColumn + " >= ?") + " LIMIT " + PAGE, params);
            all.addAll(rows);
            if (rows.size() < PAGE) break;
            Instant last = Instant.parse(String.valueOf(rows.get(rows.size() - 1).get(timeColumn)));
            if (!first && !last.isAfter(from)) break;   // a whole page at one moment: the rest waits for the next check
            from = last;
            first = false;
        }
        return all;
    }

    /** What the rule finds between since and now (live: a one-run notice whose run is gone is removed). */
    List<Hit> hits(Map<String, Object> rule, Instant since, Instant now, boolean live) {
        String kind = (String) rule.get("kind"), scope = (String) rule.get("scope");
        double threshold = rule.get("threshold") instanceof Number n ? n.doubleValue() : 0;
        int window = rule.get("window_minutes") instanceof Number n ? n.intValue() : 0;
        List<Hit> hits = new ArrayList<>();
        Object[] scoped = scope == null ? new Object[0] : new Object[] {scope};
        switch (kind) {
            case "run_failed" -> {
                for (Map<String, Object> r : pages("SELECT id, bot_path, error, finished FROM runs WHERE status = 'failed' AND @FROM AND finished <= ?" + (scope == null ? "" : " AND bot_path = ?")
                        + " ORDER BY finished, id", "finished", since, now, scoped))
                    hits.add(new Hit((String) r.get("id"), name((String) r.get("bot_path")), name((String) r.get("bot_path")) + " failed" + errorText(r.get("error")),
                            "#/activity?run=" + r.get("id"), (String) r.get("bot_path")));
            }
            case "run_succeeded" -> {
                for (Map<String, Object> r : pages("SELECT id, bot_path, finished FROM runs WHERE status = 'success' AND @FROM AND finished <= ?" + (scope == null ? "" : " AND bot_path = ?")
                        + " ORDER BY finished, id", "finished", since, now, scoped))
                    hits.add(new Hit((String) r.get("id"), name((String) r.get("bot_path")), name((String) r.get("bot_path")) + " finished successfully",
                            "#/activity?run=" + r.get("id"), (String) r.get("bot_path")));
            }
            case "run_ended" -> {   // one run: told once when it ends, however it ends (it may have ended before the check)
                Map<String, Object> r = scope == null ? null : db.one("SELECT id, bot_path, status, error FROM runs WHERE id = ?", scope);
                if (r != null && RUN_ENDS.contains(String.valueOf(r.get("status")))) {
                    String st = String.valueOf(r.get("status"));
                    hits.add(new Hit((String) r.get("id"), name((String) r.get("bot_path")), name((String) r.get("bot_path")) + (st.equals("success") ? " finished successfully"
                            : st.equals("failed") ? " failed" + errorText(r.get("error")) : " ended: " + st.replace('_', ' ')), "#/activity?run=" + r.get("id"), (String) r.get("bot_path")));
                } else if (r == null && live) db.update("DELETE FROM alert_rules WHERE id = ?", rule.get("id"));   // the run is gone: nothing to wait for
            }
            case "schedule_missed" -> {
                Object[] extra = scope == null ? new Object[] {SCHEDULE_PROBLEMS.get(0), SCHEDULE_PROBLEMS.get(1), SCHEDULE_PROBLEMS.get(2)}
                        : new Object[] {SCHEDULE_PROBLEMS.get(0), SCHEDULE_PROBLEMS.get(1), SCHEDULE_PROBLEMS.get(2), scope};
                for (Map<String, Object> r : pages("SELECT seq, object_id, action, details, result, ts FROM audit WHERE @FROM AND ts <= ? AND action IN (?,?,?)"
                        + (scope == null ? "" : " AND object_id = ?") + " ORDER BY ts, seq", "ts", since, now, extra)) {
                    String action = (String) r.get("action");
                    if (action.equals("schedule.fire") && !"failed".equals(r.get("result"))) continue;
                    String sid = (String) r.get("object_id");
                    Map<String, Object> s = db.one("SELECT name, bot_path FROM schedules WHERE id = ?", sid);
                    String label = s == null ? sid : String.valueOf(s.get("name"));
                    String why = switch (action) {
                        case "schedule.skip_missed" -> "its time was missed (the server was off or busy) and it is set to skip missed runs";
                        case "schedule.skip_overlap" -> "the previous run was still going and it is set to skip overlapping runs";
                        default -> "it could not be started" + detailText(r.get("details"));
                    };
                    hits.add(new Hit("audit:" + r.get("seq"), label, "Schedule " + label + " did not run: " + why, "#/schedules",
                            s == null ? null : (String) s.get("bot_path")));
                }
            }
            case "failure_rate" -> {
                // AL9: each agent on its own (an "any agent" rule no longer pools them), from min_runs finished runs
                int least = rule.get("min_runs") instanceof Number n ? Math.max(1, n.intValue()) : MIN_RUNS;
                Instant from = now.minus(Duration.ofMinutes(window));
                for (Map<String, Object> r : db.query("SELECT bot_path, SUM(CASE WHEN status = 'failed' THEN 1 ELSE 0 END) AS failed, COUNT(*) AS n FROM runs "
                        + "WHERE status IN ('success', 'failed') AND finished > ?" + (scope == null ? "" : " AND bot_path = ?") + " GROUP BY bot_path",
                        scope == null ? new Object[] {from} : new Object[] {from, scope})) {
                    long failed = r.get("failed") == null ? 0 : ((Number) r.get("failed")).longValue(), finished = ((Number) r.get("n")).longValue();
                    if (finished < least || 100.0 * failed / finished < threshold) continue;
                    String bot = (String) r.get("bot_path"), who = name(bot);
                    hits.add(new Hit(bot, who, Math.round(100.0 * failed / finished) + "% of the runs of " + who + " failed in the last " + minutes(window) + " (" + failed + " of " + finished + ")",
                            "#/activity?tab=completed&status=failed&bot=" + java.net.URLEncoder.encode(bot, java.nio.charset.StandardCharsets.UTF_8), bot));
                }
            }
            case "run_long" -> {
                for (Map<String, Object> r : db.query("SELECT id, bot_path, started FROM runs WHERE status = 'running' AND started < ?" + (scope == null ? "" : " AND bot_path = ?"),
                        scope == null ? new Object[] {now.minus(Duration.ofMinutes(window))} : new Object[] {now.minus(Duration.ofMinutes(window)), scope}))
                    hits.add(new Hit((String) r.get("id"), name((String) r.get("bot_path")), "A run of " + name((String) r.get("bot_path")) + " has been running for "
                            + minutes((int) Duration.between(Instant.parse(String.valueOf(r.get("started"))), now).toMinutes()) + " (more than " + minutes(window) + ")",
                            "#/activity?run=" + r.get("id"), (String) r.get("bot_path")));
            }
            case "runner_offline" -> {
                for (Map<String, Object> d : db.query("SELECT id, name, nickname, last_seen FROM devices WHERE enabled = ? AND maintenance IS NULL" + (scope == null ? "" : " AND id = ?"),
                        scope == null ? new Object[] {true} : new Object[] {true, scope})) {
                    Instant seen = d.get("last_seen") == null ? null : Instant.parse(String.valueOf(d.get("last_seen")));
                    if (seen != null && seen.isAfter(now.minus(Duration.ofMinutes(window)))) continue;
                    String who = d.get("nickname") != null ? (String) d.get("nickname") : (String) d.get("name");
                    hits.add(new Hit((String) d.get("id"), who, "Runner " + who + (seen == null ? " has never reported" : " has not reported since " + seen), "#/devices", null));
                }
            }
            case "queue_overdue" -> {
                for (Map<String, Object> qu : db.query("SELECT id, name, sla_minutes, sla_pause_deferred FROM queues WHERE sla_minutes > 0" + (scope == null ? "" : " AND id = ?"), scoped)) {
                    long overdue = ctx.count("SELECT COUNT(*) AS n FROM queue_items WHERE queue_id = ? AND status IN (" + ModuleContext.queueSlaStatuses(qu.get("sla_pause_deferred")) + ") AND created < ?",
                            qu.get("id"), now.minus(Duration.ofMinutes(((Number) qu.get("sla_minutes")).intValue())));
                    if (overdue >= Math.max(1, threshold))
                        hits.add(new Hit((String) qu.get("id"), (String) qu.get("name"), overdue + " item" + (overdue == 1 ? " is" : "s are") + " overdue in the work queue " + qu.get("name")
                                + " (waiting more than " + minutes(((Number) qu.get("sla_minutes")).intValue()) + ")", "#/queues", null));
                }
            }
            case "ai_budget" -> {
                String month = YearMonth.now(ZoneOffset.UTC).toString();
                for (Map<String, Object> c : db.query("SELECT name, monthly_tokens FROM model_connections WHERE monthly_tokens > 0" + (scope == null ? "" : " AND name = ?"), scoped)) {
                    long used = ctx.tokensThisMonth((String) c.get("name")), budget = ((Number) c.get("monthly_tokens")).longValue();
                    long pct = Math.round(100.0 * used / budget);
                    if (pct >= threshold)
                        hits.add(new Hit(c.get("name") + "@" + month, (String) c.get("name"), "The model connection " + c.get("name") + " has used " + pct + "% of its monthly budget ("
                                + used + " of " + budget + " tokens)", "#/connections", null));
                }
            }
            case "run_waiting" -> {   // run review X6/R19: a run queued longer than the window (no free runner, a lock, a runner offline)
                for (Map<String, Object> r : db.query("SELECT id, bot_path, created FROM runs WHERE status = 'queued' AND created < ?" + (scope == null ? "" : " AND bot_path = ?") + " ORDER BY created LIMIT 1000",
                        scope == null ? new Object[] {now.minus(Duration.ofMinutes(window))} : new Object[] {now.minus(Duration.ofMinutes(window)), scope}))
                    hits.add(new Hit((String) r.get("id"), name((String) r.get("bot_path")), "A run of " + name((String) r.get("bot_path")) + " has waited to start for "
                            + minutes((int) Duration.between(Instant.parse(String.valueOf(r.get("created"))), now).toMinutes()) + " (more than " + minutes(window) + ")",
                            "#/activity?run=" + r.get("id"), (String) r.get("bot_path")));
            }
            case "runner_old_version" -> {   // run review R18: runners behind the newest version any runner reports
                List<Map<String, Object>> all = db.query("SELECT id, name, nickname, agent_version FROM devices WHERE enabled = ? AND agent_version IS NOT NULL", true);
                String newest = null;
                for (Map<String, Object> d : all) if (newest == null || compareVersions(String.valueOf(d.get("agent_version")), newest) > 0) newest = String.valueOf(d.get("agent_version"));
                for (Map<String, Object> d : all) {
                    if (scope != null && !scope.equals(d.get("id"))) continue;
                    String v = String.valueOf(d.get("agent_version"));
                    if (newest == null || compareVersions(v, newest) >= 0) continue;
                    String who = d.get("nickname") != null ? (String) d.get("nickname") : (String) d.get("name");
                    hits.add(new Hit(d.get("id") + "@" + newest, who, "Runner " + who + " runs version " + v + "; others run " + newest, "#/devices", null));
                }
            }
            case "pool_no_runner" -> {   // run review R18: a pool whose runners are all offline, in maintenance or switched off
                Instant cut = now.minus(Duration.ofMinutes(window));
                for (Map<String, Object> p : db.query("SELECT id, name, devices FROM device_pools" + (scope == null ? "" : " WHERE id = ?"), scoped)) {
                    List<String> ids = csv(p.get("devices"));
                    if (ids.isEmpty()) continue;
                    boolean free = false;
                    for (String id : ids) {
                        Map<String, Object> d = db.one("SELECT enabled, maintenance, last_seen FROM devices WHERE id = ?", id);
                        if (d != null && Boolean.TRUE.equals(d.get("enabled")) && d.get("maintenance") == null && d.get("last_seen") != null
                                && Instant.parse(String.valueOf(d.get("last_seen"))).isAfter(cut)) { free = true; break; }
                    }
                    if (!free) hits.add(new Hit((String) p.get("id"), (String) p.get("name"), "No runner of the pool " + p.get("name") + " is available: they are offline, in maintenance or switched off",
                            "#/devices?tab=pools", null));
                }
            }
            case "trigger_events_kept" -> {   // run review S15/X6: events whose run could not start, waiting to be tried again or given up
                for (Map<String, Object> t : db.query("SELECT t.id, t.name, t.bot_path, COUNT(p.id) AS n, SUM(CASE WHEN p.status = 'dead' THEN 1 ELSE 0 END) AS dead FROM triggers t JOIN trigger_pending p ON p.trigger_id = t.id"
                        + (scope == null ? "" : " WHERE t.id = ?") + " GROUP BY t.id, t.name, t.bot_path", scoped)) {
                    long n = ((Number) t.get("n")).longValue(), dead = t.get("dead") == null ? 0 : ((Number) t.get("dead")).longValue();
                    if (n < Math.max(1, threshold)) continue;
                    hits.add(new Hit((String) t.get("id"), (String) t.get("name"), n + " event" + (n == 1 ? "" : "s") + " of the trigger " + t.get("name") + " could not start a run"
                            + (dead > 0 ? " (" + dead + " given up)" : " and will be tried again"), "#/triggers?open=" + t.get("id"), (String) t.get("bot_path")));
                }
            }
            case "queue_held" -> {   // run review Q3/X6: a queue whose agent could not start; its items are kept and it waits before trying again
                for (Map<String, Object> qu : db.query("SELECT id, name, dispatch_error FROM queues WHERE dispatch_error IS NOT NULL" + (scope == null ? "" : " AND id = ?"), scoped))
                    hits.add(new Hit((String) qu.get("id"), (String) qu.get("name"), "The work queue " + qu.get("name") + " could not start its agent: " + qu.get("dispatch_error"),
                            "#/queues?queue=" + qu.get("id"), null));
            }
            default -> { }
        }
        return hits;
    }

    /**
     * An agent's Raise alert step: one alert for each enabled agent_raised rule of all agents or of this agent, sent to
     * its recipients; with no such rule, one alert listed under "Raised by an agent" and sent to nobody. Returns the
     * alerts raised and where they went.
     */
    public Map<String, Object> raiseFromRun(Map<String, Object> run, String message, String severity, String subject) {
        String bot = (String) run.get("bot_path"), runId = (String) run.get("id");
        String text = message == null ? "" : message.strip();
        if (text.isEmpty()) throw new OoaException("ALERT.NO_MESSAGE", "The alert has no message", "Say what happened, e.g. the invoice and why it needs a person.");
        if (ctx.count("SELECT COUNT(*) AS n FROM alerts WHERE kind = 'agent_raised' AND subject LIKE ?", "run:" + runId + ":%") >= PER_RUN)
            throw new OoaException("ALERT.TOO_MANY", "This run has already raised " + PER_RUN + " alerts", "Raise one alert for many items, or look at why the agent raises so many.");
        String sev = "critical".equals(severity) ? "critical" : "warning";
        String key = "run:" + runId + ":" + (subject == null || subject.isBlank() ? id("a") : subject.strip());
        String label = name(bot) + (subject == null || subject.isBlank() ? "" : ": " + subject.strip());
        Instant now = now();
        List<Map<String, Object>> rules = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT * FROM alert_rules WHERE kind = 'agent_raised' AND enabled = ?", true))
            if (r.get("scope") == null || r.get("scope").equals(bot)) rules.add(r);
        if (rules.isEmpty()) rules.add(Map.of("id", "agent_raised", "name", "Raised by an agent", "kind", "agent_raised", "severity", sev));
        List<Object> raised = new ArrayList<>();
        for (Map<String, Object> rule : rules) {
            Map<String, Object> r = new HashMap<>(rule);
            r.put("severity", sev);   // the step says how serious it is
            if (db.one("SELECT id FROM alerts WHERE rule_id = ? AND subject = ?", r.get("id"), key) != null) continue;   // the same subject once per run
            Map<String, Object> a = insert(r, key, label, text, "#/activity?run=" + runId, bot, now, true);
            if (a != null) raised.add(a);
        }
        ctx.audit("agent:" + runId, "alert.raise", "alert", key, Map.of("agent", bot, "severity", sev, "alerts", raised.size()), "ok", null);
        return Map.of("alerts", raised);
    }

    /** AL5 settings: clean checks in a row before an alert on a state clears (at least 1), and the least time it stays open. */
    int clearAfterChecks() { Object v = ctx.setting("alert_clear_after_checks"); return v == null ? 3 : Math.max(1, ctx.intSetting("alert_clear_after_checks")); }
    int minOpenMinutes() { return Math.max(0, ctx.intSetting("alert_min_open_minutes")); }

    /**
     * Raises an alert for each new subject; for a state rule, counts the clean checks of the alerts whose state has ended
     * and clears them after enough (AL5: an alert that flaps stays one alert, and nobody is told twice).
     */
    private void raise(Map<String, Object> rule, List<Hit> hits, Instant now) {
        String ruleId = (String) rule.get("id"), kind = (String) rule.get("kind");
        boolean event = EVENTS.contains(kind);
        Set<String> current = new HashSet<>();
        int raised = 0, held = 0;
        for (Hit h : hits) {
            if (!current.add(h.subject())) continue;
            if (!event && db.one("SELECT id FROM alerts WHERE rule_id = ? AND subject = ? AND status <> 'cleared'", ruleId, h.subject()) != null) continue;
            if (event && db.one("SELECT id FROM alerts WHERE rule_id = ? AND subject = ?", ruleId, h.subject()) != null) continue;
            if (raised >= BURST) { held++; continue; }
            if (insert(rule, h.subject(), h.label(), h.message(), h.link(), h.bot(), now, event) != null) raised++;
        }
        if (held > 0) insert(rule, "burst@" + now, String.valueOf(rule.get("name")), held + (held == 1 ? " more alert" : " more alerts") + " of this rule held back: look at the agents' runs",
                "#/activity?tab=completed&status=failed", null, now, true);
        if (kind.equals("run_ended") && !hits.isEmpty()) db.update("DELETE FROM alert_rules WHERE id = ?", ruleId);   // a one-run notice has told
        if (event) return;
        int need = clearAfterChecks();
        Duration least = Duration.ofMinutes(minOpenMinutes());
        for (Map<String, Object> a : db.query("SELECT * FROM alerts WHERE rule_id = ? AND status <> 'cleared'", ruleId)) {
            int clean = a.get("clean_checks") instanceof Number n ? n.intValue() : 0;
            if (current.contains((String) a.get("subject"))) {
                if (clean > 0) db.update("UPDATE alerts SET clean_checks = 0 WHERE id = ?", a.get("id"));   // back again: the count starts over
                continue;
            }
            clean++;
            boolean longEnough = !Instant.parse(String.valueOf(a.get("raised"))).plus(least).isAfter(now);
            if (clean >= need && longEnough) clear(rule, a, now, clean);
            else db.update("UPDATE alerts SET clean_checks = ? WHERE id = ?", clean, a.get("id"));
        }
    }

    /** Clears an alert whose state has ended: the bell's notice is cleared (alert.cleared), and a webhook or Teams is told it is resolved. */
    private void clear(Map<String, Object> rule, Map<String, Object> a, Instant now, int clean) {
        if (db.update("UPDATE alerts SET status = 'cleared', cleared = ?, open_key = NULL, clean_checks = ? WHERE id = ? AND status <> 'cleared'", now, clean, a.get("id")) == 0) return;
        String id = (String) a.get("id");
        AlertActions.history(db, id, "system", "cleared", "the condition ended (" + clean + " clean check" + (clean == 1 ? "" : "s") + " in a row)");
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("alert_id", id); ev.put("rule", rule.get("name")); ev.put("kind", rule.get("kind")); ev.put("severity", rule.get("severity"));
        ev.put("subject", a.get("subject_label")); ev.put("message", "Cleared: " + a.get("message")); ev.put("cleared", now.toString());
        if (a.get("bot_path") != null) ev.put("bot_path", a.get("bot_path"));
        ctx.emitEvent("alert.cleared", ev);
        // whoever was told it was raised is told it ended; an alert held since it was raised was told to nobody
        if (told(a) == null) return;
        boolean quiet = AlertTiming.held(rule, now) != null;   // people are left alone now; a webhook closes what it opened
        boolean full = audience.outsideInFull(rule, a);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("event", "alert.cleared"); body.put("alert_id", id); body.put("rule", rule.get("name")); body.put("kind", rule.get("kind")); body.put("severity", rule.get("severity"));
        body.put("message", full ? "Cleared: " + a.get("message") : "An alert of the rule " + rule.get("name") + " has cleared."); body.put("agent", full ? a.get("bot_path") : null);
        body.put("raised", String.valueOf(a.get("raised"))); body.put("cleared", now.toString());
        if (secrets.read((String) rule.get("id")) != null) sender.enqueue(id, (String) rule.get("id"), "webhook", "cleared", body);
        String title = "Cleared: " + rule.get("name");
        if (!quiet) for (String t : csv(rule.get("notify_to"))) if (t.startsWith("teams:"))
            sender.enqueue(id, (String) rule.get("id"), t, "cleared", teamsCard(title, String.valueOf(body.get("message")), rule, (String) a.get("link"), full ? (String) a.get("bot_path") : null, publicUrl()));
    }

    /**
     * Keeps the alert, once (AL6: the database refuses a second open alert of the rule for the subject, raised by another
     * node at the same moment; then nothing is sent), and tells its recipients. Returns {id, rule, sent}, or null when
     * the alert was there already.
     */
    private Map<String, Object> insert(Map<String, Object> rule, String subject, String label, String message, String link, String bot, Instant now, boolean event) {
        String id = id("alert");
        String text = message.length() > 1900 ? message.substring(0, 1900) : message;
        String key = openKey(rule.get("id"), subject);
        try {
            db.update("INSERT INTO alerts (id, rule_id, rule_name, kind, subject, subject_label, message, severity, status, raised, link, bot_path, open_key, clean_checks) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    id, rule.get("id"), rule.get("name"), rule.get("kind"), subject, label, text, rule.get("severity"), "open", now, link, bot, key, 0);
        } catch (OoaException e) {
            if ("CR.CONFLICT".equals(e.code())) return null;   // raised already (another node, or a page read twice)
            throw e;
        }
        String held = AlertTiming.held(rule, now);
        if (held != null) {   // a rule that keeps quiet tells nobody, the bell included
            Map<String, Object> sent = new LinkedHashMap<>(Map.of("held", "Nobody was told: the rule is " + held));
            AlertActions.history(db, id, "system", "held", held);
            db.update("UPDATE alerts SET delivery = ? WHERE id = ?", JsonLite.write(sent), id);
            return Map.of("id", id, "rule", String.valueOf(rule.get("name")), "sent", sent);
        }
        return Map.of("id", id, "rule", String.valueOf(rule.get("name")), "sent", tell(rule, id, subject, label, text, link, bot));
    }

    /** What the alert's delivery says when somebody was told; null when the alert was held since it was raised. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> told(Map<String, Object> a) {
        if (!(a.get("delivery") instanceof String d) || d.isBlank()) return Map.of();
        try { return JsonLite.parse(d) instanceof Map<?, ?> m && !m.containsKey("held") ? (Map<String, Object>) m : null; } catch (RuntimeException e) { return Map.of(); }
    }

    /**
     * A snooze or quiet hours ended: the alerts raised meanwhile whose condition still holds are told now. Events (a run
     * that failed) are over: they stay in the list.
     */
    void tellHeld(Instant now) {
        for (Map<String, Object> a : db.query("SELECT * FROM alerts WHERE status = 'open' AND COALESCE(clean_checks, 0) = 0 AND delivery LIKE '{\"held\"%' ORDER BY raised LIMIT 200")) {
            if (EVENTS.contains(String.valueOf(a.get("kind"))) || told(a) != null) continue;
            Map<String, Object> rule = db.one("SELECT * FROM alert_rules WHERE id = ? AND enabled = ?", a.get("rule_id"), true);
            if (rule == null || AlertTiming.held(rule, now) != null) continue;
            tell(rule, (String) a.get("id"), (String) a.get("subject"), (String) a.get("subject_label"), String.valueOf(a.get("message")), (String) a.get("link"), (String) a.get("bot_path"));
            AlertActions.history(db, (String) a.get("id"), "system", "sent", "the rule tells people again and the alert is still open");
        }
    }

    /** Tells the rule's recipients, its webhook and the bell of an alert, and keeps where it went. */
    private Map<String, Object> tell(Map<String, Object> rule, String id, String subject, String label, String text, String link, String bot) {
        Map<String, Object> about = new HashMap<>();
        about.put("kind", rule.get("kind")); about.put("subject", subject); about.put("bot_path", bot);
        Map<String, Object> sent = deliver(rule, id, text, link, about, null, "raised");
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("alert_id", id); ev.put("rule", rule.get("name")); ev.put("kind", rule.get("kind")); ev.put("severity", rule.get("severity"));
        ev.put("subject", label); ev.put("message", text); if (bot != null) ev.put("bot_path", bot);
        // N4: the people and roles the rule names are told in the bell (those who may see it, AL1); a Notify me notice only its owner
        if (sent.get("bell") instanceof List<?> to) ev.put("to", to);
        if (link != null) ev.put("link", link);
        if (String.valueOf(rule.get("name")).startsWith(MINE)) { ev.put("personal", true); ev.put("rule", String.valueOf(rule.get("name")).substring(MINE.length())); }
        ctx.emitEvent("alert.raised", ev);
        db.update("UPDATE alerts SET delivery = ? WHERE id = ?", JsonLite.write(sent), id);
        if (sent.containsKey("webhook") || sent.containsKey("teams_waiting")) sender.release(id);   // AL10: after the delivery is stored
        return sent;
    }

    /** AL8: open alerts not acknowledged after the rule's escalate_minutes go once to its second list. */
    void escalate(Instant now) {
        for (Map<String, Object> rule : db.query("SELECT * FROM alert_rules WHERE enabled = ? AND escalate_minutes > 0", true)) {
            if (csv(rule.get("escalate_to")).isEmpty() || AlertTiming.held(rule, now) != null) continue;
            Instant before = now.minus(Duration.ofMinutes(((Number) rule.get("escalate_minutes")).intValue()));
            for (Map<String, Object> a : db.query("SELECT * FROM alerts WHERE rule_id = ? AND status = 'open' AND escalated IS NULL AND raised <= ? ORDER BY raised LIMIT 100", rule.get("id"), before)) {
                if (db.update("UPDATE alerts SET escalated = ? WHERE id = ? AND escalated IS NULL", now, a.get("id")) == 0) continue;
                String text = "Not acknowledged after " + minutes(((Number) rule.get("escalate_minutes")).intValue()) + ": " + a.get("message");
                Map<String, Object> sent = deliver(rule, (String) a.get("id"), text, (String) a.get("link"), a, csv(rule.get("escalate_to")), "escalated");
                AlertActions.history(db, (String) a.get("id"), "system", "escalated", "to " + String.join(", ", csv(rule.get("escalate_to"))));
                if (sent.containsKey("webhook") || sent.containsKey("teams_waiting")) sender.release((String) a.get("id"));
                if (sent.get("bell") instanceof List<?> to) {
                    Map<String, Object> ev = new LinkedHashMap<>();
                    ev.put("alert_id", a.get("id")); ev.put("rule", rule.get("name")); ev.put("kind", rule.get("kind")); ev.put("severity", "critical");
                    ev.put("subject", a.get("subject_label")); ev.put("message", text); ev.put("to", to);
                    if (a.get("bot_path") != null) ev.put("bot_path", a.get("bot_path"));
                    if (a.get("link") != null) ev.put("link", a.get("link"));
                    ctx.emitEvent("alert.raised", ev);
                }
            }
        }
    }

    /**
     * Whether the bell's list is on (the notifications module's setting; without the module there is no such setting):
     * then the people and roles a rule names are told in the bell instead of a Task inbox task (G2 N4, 16 Dec 2026).
     */
    boolean bellOn() {
        Object v = ctx.setting("notifications_on");
        return v != null && !"0".equals(String.valueOf(v)) && !"false".equals(String.valueOf(v));
    }

    private String publicUrl() { Object base = ctx.setting("public_url"); return base == null ? "" : String.valueOf(base); }

    /**
     * Sends an alert to the rule's recipients (or the list given: escalation) and webhook; says what was sent and what
     * was not. AL1: each person and role is checked against what the alert is about (about) as they are now; those who
     * may not see it are left out (left_out); addresses outside, Teams and the webhook get the details only while the
     * rule's last editor may see it, else a notice without them (without_details). Teams and webhook posts go through
     * the sender (AL10), so the delivery says they wait until the sender records the outcome.
     */
    private Map<String, Object> deliver(Map<String, Object> rule, String alertId, String message, String link, Map<String, Object> about, List<String> list, String purpose) {
        List<String> inbox = new ArrayList<>(), mail = new ArrayList<>(), outsideMail = new ArrayList<>(), teams = new ArrayList<>(), leftOut = new ArrayList<>();
        for (String t : list != null ? list : csv(rule.get("notify_to"))) {
            if (t.startsWith("user:") || t.startsWith("role:")) { if (audience.mayBeTold(t, about)) inbox.add(t); else leftOut.add(t); }
            else if (t.startsWith("teams:")) teams.add(t.substring(6));
            else {   // an address: a person's is checked as that person; any other is outside
                User person = audience.personByAddress(t);
                if (person == null) outsideMail.add(t);
                else if (!AlertAudience.restricted(about) || audience.visible(person, about)) mail.add(t);
                else leftOut.add(t);
            }
        }
        boolean full = audience.outsideInFull(rule, about), hook = list == null && secrets.read((String) rule.get("id")) != null;
        boolean test = purpose.equals("test");
        String title = ("critical".equals(rule.get("severity")) || "escalated".equals(purpose) ? "Critical alert: " : "Alert: ") + rule.get("name");
        String brief = "An alert of the rule " + rule.get("name") + " was raised (" + rule.get("severity") + "). Open ONEOFFICEAUTOMATION One CommandCenter to see it (Monitor > Alerts).";
        Map<String, Object> sent = new LinkedHashMap<>();
        if (!inbox.isEmpty() && bellOn()) sent.put("bell", inbox);   // N4: the bell, not the Task inbox
        else if (!inbox.isEmpty()) {
            db.update("INSERT INTO human_tasks (id, workflow_run_id, stage, kind, title, description, data, assignee, status, created) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    id("task"), null, null, "notification", title, message, JsonLite.write(Map.of("alert_id", alertId, "link", link == null ? "" : link)), String.join(",", inbox), "open", now());
            sent.put("inbox", inbox);
        }
        if (!leftOut.isEmpty()) sent.put("left_out", leftOut);
        if (!full && (!outsideMail.isEmpty() || !teams.isEmpty() || hook)) sent.put("without_details", true);
        List<String[]> mails = new ArrayList<>();   // {addresses, body}
        if (!mail.isEmpty()) mails.add(new String[] {String.join(",", mail), message + "\n\nOpen ONEOFFICEAUTOMATION One CommandCenter to see it (Monitor > Alerts)."});
        if (!outsideMail.isEmpty()) mails.add(new String[] {String.join(",", outsideMail), full ? message + "\n\nOpen ONEOFFICEAUTOMATION One CommandCenter to see it (Monitor > Alerts)." : brief});
        List<String> emailed = new ArrayList<>(), notEmailed = new ArrayList<>();
        for (String[] m : mails) {
            List<String> to = List.of(m[0].split(","));
            if (!ctx.mailConfigured()) { notEmailed.addAll(to); sent.put("note", "E-mail is not set up (Manage > Settings > E-mail)"); continue; }
            try { ctx.sendMail(to, title, m[1]); emailed.addAll(to); }
            catch (OoaException e) { notEmailed.addAll(to); sent.put("note", e.getMessage()); }
        }
        if (!emailed.isEmpty()) sent.put("emailed", emailed);
        if (!notEmailed.isEmpty()) sent.put("not_emailed", notEmailed);
        List<String> teamsWaiting = new ArrayList<>(), teamsNot = new ArrayList<>();
        for (String ref : teams) {
            String url;
            try { url = ctx.systemCredential(ref); }
            catch (OoaException e) { teamsNot.add(ref); sent.put("teams_note", "The Teams address in the vault (" + ref + ") cannot be read: " + e.getMessage()); continue; }
            if (url == null || !url.trim().startsWith("https://")) { teamsNot.add(ref); sent.put("teams_note", "The vault value " + ref + " is not an https address"); continue; }
            sender.enqueue(alertId, (String) rule.get("id"), "teams:" + ref, test ? "test" : "raised",
                    teamsCard(title, full ? message : brief, rule, link, full ? (String) about.get("bot_path") : null, publicUrl()));
            teamsWaiting.add(ref);
        }
        if (!teamsWaiting.isEmpty()) sent.put("teams_waiting", teamsWaiting);
        if (!teamsNot.isEmpty()) sent.put("not_teams", teamsNot);
        if (hook) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("event", test ? "alert.test" : "alert.raised");
            body.put("alert_id", alertId); body.put("rule", rule.get("name")); body.put("kind", rule.get("kind")); body.put("severity", rule.get("severity"));
            body.put("message", full ? message : brief); body.put("agent", full ? about.get("bot_path") : null); body.put("raised", now().toString());
            if (link != null && full) body.put("link", link);
            sender.enqueue(alertId, (String) rule.get("id"), "webhook", test ? "test" : "raised", body);
            sent.put("webhook", "waiting to be sent");
        }
        // the posts are sent by the caller once the alert's delivery is stored (else a quick answer could be overwritten)
        return sent;
    }

    /**
     * A Microsoft Teams message with an Adaptive Card, as Teams Workflows ("When a Teams webhook request is received") and
     * incoming webhooks take it: the title in red for critical alerts, the message, the rule and agent, and a button to
     * the alert in One CommandCenter when its address is known.
     */
    public static Map<String, Object> teamsCard(String title, String message, Map<String, Object> rule, String link, String bot, String publicUrl) {
        List<Object> facts = new ArrayList<>();
        facts.add(Map.of("title", "Rule", "value", String.valueOf(rule.get("name"))));
        facts.add(Map.of("title", "Severity", "value", "critical".equals(rule.get("severity")) ? "Critical" : "Warning"));
        if (bot != null) facts.add(Map.of("title", "Agent", "value", name(bot)));
        facts.add(Map.of("title", "Raised", "value", now().toString()));
        List<Object> body = new ArrayList<>();
        body.add(new LinkedHashMap<>(Map.of("type", "TextBlock", "text", title, "weight", "Bolder", "size", "Medium", "wrap", true,
                "color", "critical".equals(rule.get("severity")) ? "Attention" : "Warning")));
        body.add(Map.of("type", "TextBlock", "text", message, "wrap", true));
        body.add(Map.of("type", "FactSet", "facts", facts));
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("type", "AdaptiveCard");
        card.put("$schema", "http://adaptivecards.io/schemas/adaptive-card.json");
        card.put("version", "1.4");
        card.put("body", body);
        String base = publicUrl == null ? "" : publicUrl.trim().replaceAll("/+$", "");   // Settings > public_url
        if (link != null && !base.isBlank()) card.put("actions", List.of(Map.of("type", "Action.OpenUrl", "title", "Open in One CommandCenter", "url", base + "/next/" + link)));
        return Map.of("type", "message", "attachments", List.of(Map.of("contentType", "application/vnd.microsoft.card.adaptive", "content", card)));
    }

    // ---------- helpers ----------

    public static String name(String path) {
        String n = path == null ? "" : path.substring(path.lastIndexOf('/') + 1);
        return n.replaceAll("\\.(flow|process)\\.json$", "");
    }

    public static String minutes(int m) { return m == 1 ? "1 minute" : m < 120 ? m + " minutes" : m % 60 == 0 ? m / 60 + " hours" : m / 60 + " h " + m % 60 + " min"; }

    @SuppressWarnings("unchecked")
    public static String errorText(Object error) {
        if (error == null) return "";
        try {
            Object e = JsonLite.parse(String.valueOf(error));
            if (e instanceof Map<?, ?> m) return ": " + (m.get("code") != null ? m.get("code") + " " : "") + (m.get("message") != null ? m.get("message") : "");
        } catch (RuntimeException ignored) { }
        return ": " + error;
    }

    /** ": why" from an audit entry's details (text or JSON), empty when there is none. */
    static String detailText(Object details) {
        if (details == null || String.valueOf(details).isBlank()) return "";
        String d = String.valueOf(details);
        return ": " + (d.length() > 300 ? d.substring(0, 300) : d);
    }

    private static List<String> csv(Object v) {
        List<String> out = new ArrayList<>();
        if (v != null) for (String s : String.valueOf(v).split(",")) if (!s.isBlank()) out.add(s.trim());
        return out;
    }
}
