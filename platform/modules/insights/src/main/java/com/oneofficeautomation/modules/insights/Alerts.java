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
 * (31 Oct 2026). A rule watches one condition; the server clock checks the rules once a
 * minute on the leader node. Each condition met raises one alert per subject (a run, an agent, a runner, a queue, a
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
    public static final Set<String> AGENT_KINDS = Set.of("run_failed", "failure_rate", "run_long", "agent_raised", "run_succeeded");
    /** Alerts one run may raise: an agent stuck in a loop cannot flood people. */
    public static final int PER_RUN = 20;
    /** At most this many new alerts per rule per check: a storm of failures raises a summary for the rest (up to 1,000 failures a check are read). */
    public static final int BURST = 20;
    /** Finished runs needed before a failure rate counts. */
    public static final int MIN_RUNS = 3;
    private final ModuleContext ctx;
    private final Db db;
    private Instant lastCheck = Instant.EPOCH;

    public Alerts(ModuleContext ctx) { this.ctx = ctx; this.db = ctx.db(); }

    // ---------- rules ----------

    public List<Map<String, Object>> rules(User by) {
        ctx.require(by, "analytics.view", "view alert rules");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT * FROM alert_rules ORDER BY name")) {
            if (AGENT_KINDS.contains(r.get("kind")) && r.get("scope") != null && !ctx.mayView(by, (String) r.get("scope"))) continue;
            Map<String, Object> m = new LinkedHashMap<>(r);
            m.put("notify_to", csv(r.get("notify_to")));
            m.put("open", ctx.count("SELECT COUNT(*) AS n FROM alerts WHERE rule_id = ? AND status = 'open'", r.get("id")));
            out.add(m);
        }
        return out;
    }

    public Map<String, Object> saveRule(User by, String id, Map<String, Object> b, String ip) {
        ctx.require(by, "alerts.manage", "manage alert rules");
        String name = String.valueOf(b.getOrDefault("name", "")).trim();
        if (name.isEmpty() || name.length() > 120) throw new OoaException("CR.BAD_INPUT", "Alert rule names have 1 to 120 characters");
        String kind = String.valueOf(b.get("kind"));
        if (!KINDS.contains(kind)) throw new OoaException("CR.BAD_INPUT", "Alert kinds: " + KINDS);
        String scope = b.get("scope") instanceof String s && !s.isBlank() ? s.trim() : null;
        if (scope != null) checkScope(by, kind, scope);
        Double threshold = switch (kind) {
            case "failure_rate" -> number(b.get("threshold"), 50, 1, 100, "The failure rate is 1 to 100%");
            case "queue_overdue" -> number(b.get("threshold"), 1, 1, 1_000_000, "Overdue items are 1 or more");
            case "ai_budget" -> number(b.get("threshold"), 80, 1, 100, "The share of the budget is 1 to 100%");
            case "trigger_events_kept" -> number(b.get("threshold"), 1, 1, 1_000_000, "Events waiting are 1 or more");
            default -> null;
        };
        Integer window = switch (kind) {
            case "failure_rate" -> (int) (double) number(b.get("window_minutes"), 60, 5, 10_080, "The period is 5 minutes to 7 days");
            case "run_long" -> (int) (double) number(b.get("window_minutes"), 60, 1, 10_080, "Running longer than 1 minute to 7 days");
            case "runner_offline" -> (int) (double) number(b.get("window_minutes"), 5, 1, 1_440, "Silent for 1 minute to 1 day");
            case "run_waiting" -> (int) (double) number(b.get("window_minutes"), 15, 1, 10_080, "Waiting longer than 1 minute to 7 days");
            case "pool_no_runner" -> (int) (double) number(b.get("window_minutes"), 5, 1, 1_440, "No free runner for 1 minute to 1 day");
            default -> null;
        };
        List<String> to = new ArrayList<>();
        if (b.get("notify_to") instanceof List<?> l) for (Object o : l) {
            String s = String.valueOf(o).trim();
            if (s.isEmpty()) continue;
            if (!s.matches("(role|user):[A-Za-z0-9_.@-]{1,80}") && !s.matches("[^@\\s,]{1,80}@[^@\\s,]{1,200}") && !s.matches(TEAMS))
                throw new OoaException("CR.BAD_INPUT", "Send to user:NAME, role:NAME, an e-mail address or teams:FOLDER/CREDENTIAL/ATTRIBUTE (the Teams address in the vault): " + s);
            if (s.startsWith("teams:") && !ctx.consumesVaultFolder(by.username(), by.role(), s.substring(6, s.indexOf('/'))))
                throw new OoaException("CR.FORBIDDEN", "You may not use the vault folder " + s.substring(6, s.indexOf('/')) + " for the Teams address",
                        "Ask the folder's owner to add you as a consumer, or keep the Teams address in a vault folder you may use.");
            to.add(s);
        }
        if (to.size() > 30) throw new OoaException("CR.BAD_INPUT", "At most 30 recipients");
        String webhook = b.get("webhook_url") instanceof String w && !w.isBlank() ? w.trim() : null;
        if (webhook != null) {
            if (!webhook.matches("https?://\\S{1,990}")) throw new OoaException("CR.BAD_INPUT", "The webhook is an http or https address");
            ctx.checkHost(webhook, "The webhook");
        }
        if (to.isEmpty() && webhook == null) throw new OoaException("CR.BAD_INPUT", "Send the alert to someone or to a webhook");
        String severity = "critical".equals(b.get("severity")) ? "critical" : "warning";
        boolean enabled = !Boolean.FALSE.equals(b.get("enabled"));
        if (id == null || id.isBlank()) {
            id = id("alrule");
            // last_checked: a new rule counts what happens from now on, not what happened before it
            db.update("INSERT INTO alert_rules (id, name, kind, scope, threshold, window_minutes, notify_to, webhook_url, severity, enabled, created_by, created, updated, updated_by, last_checked) "
                    + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)", id, name, kind, scope, threshold, window, String.join(",", to), webhook, severity, enabled, by.username(), now(), now(), by.username(), now());
        } else {
            if (db.one("SELECT id FROM alert_rules WHERE id = ?", id) == null) throw notFound("Alert rule");
            db.update("UPDATE alert_rules SET name = ?, kind = ?, scope = ?, threshold = ?, window_minutes = ?, notify_to = ?, webhook_url = ?, severity = ?, enabled = ?, updated = ?, updated_by = ? WHERE id = ?",
                    name, kind, scope, threshold, window, String.join(",", to), webhook, severity, enabled, now(), by.username(), id);
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("name", name); details.put("kind", kind); details.put("scope", scope); details.put("notify_to", to); details.put("webhook", webhook != null); details.put("enabled", enabled);
        ctx.audit(by.username(), "alert.rule.save", "alert_rule", id, details, "ok", ip);
        return Map.of("id", id);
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
        if (d < min || d > max) throw new OoaException("CR.BAD_INPUT", rule);
        return d;
    }

    public void setEnabled(User by, String id, boolean enabled, String ip) {
        ctx.require(by, "alerts.manage", "manage alert rules");
        if (db.update("UPDATE alert_rules SET enabled = ?, updated = ?, updated_by = ? WHERE id = ?", enabled, now(), by.username(), id) == 0) throw notFound("Alert rule");
        ctx.audit(by.username(), enabled ? "alert.rule.enable" : "alert.rule.disable", "alert_rule", id, null, "ok", ip);
    }

    public void deleteRule(User by, String id, String ip) {
        ctx.require(by, "alerts.manage", "manage alert rules");
        if (db.update("DELETE FROM alert_rules WHERE id = ?", id) == 0) throw notFound("Alert rule");
        db.update("UPDATE alerts SET status = 'cleared', cleared = ? WHERE rule_id = ? AND status <> 'cleared'", now(), id);   // their history stays
        ctx.audit(by.username(), "alert.rule.delete", "alert_rule", id, null, "ok", ip);
    }

    /** Sends a test alert through the rule's recipients and webhook, to check they arrive. */
    public Map<String, Object> test(User by, String id, String ip) {
        ctx.require(by, "alerts.manage", "manage alert rules");
        Map<String, Object> rule = db.one("SELECT * FROM alert_rules WHERE id = ?", id);
        if (rule == null) throw notFound("Alert rule");
        String text = "Test of the alert rule " + rule.get("name") + ", sent by " + by.username() + ".";
        Map<String, Object> sent = deliver(rule, "test_" + id("t"), text, "#/alerts", null);
        if (sent.get("bell") instanceof List<?> to) {   // N4: the named people see the test in their bell (nothing to acknowledge)
            Map<String, Object> ev = new LinkedHashMap<>();
            ev.put("rule", rule.get("name")); ev.put("kind", rule.get("kind")); ev.put("severity", rule.get("severity"));
            ev.put("subject", "Test"); ev.put("message", text); ev.put("to", to);
            ctx.emitEvent("alert.raised", ev);
        }
        ctx.audit(by.username(), "alert.rule.test", "alert_rule", id, sent, "ok", ip);
        return sent;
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

    /** The person's own notices: what each tells them about. */
    public List<Map<String, Object>> mine(User by) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT id, name, kind, scope, created FROM alert_rules WHERE created_by = ? AND notify_to = ? ORDER BY created",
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
        db.update("UPDATE alerts SET status = 'cleared', cleared = ? WHERE rule_id = ? AND status <> 'cleared'", now(), id);
        ctx.audit(by.username(), "alert.notify_me.remove", "alert_rule", id, null, "ok", ip);
    }

    // ---------- alerts ----------

    /**
     * Alerts, newest first: status open (the default), acknowledged, cleared or all; rule; severity (critical or
     * warning); q, words in the message, rule or subject; paged by limit and offset. more says a next page exists
     * (Phase 3.1: the console pages the list, so its filters are applied here, not to one page in the browser).
     */
    public Map<String, Object> list(User by, Map<String, String> q) {
        ctx.require(by, "analytics.view", "view alerts");
        List<String> conds = new ArrayList<>();
        List<Object> p = new ArrayList<>();
        String status = q.getOrDefault("status", "open");
        if (Set.of("open", "acknowledged", "cleared").contains(status)) { conds.add("status = ?"); p.add(status); }
        if (q.get("rule") != null && !q.get("rule").isBlank()) { conds.add("rule_id = ?"); p.add(q.get("rule")); }
        if (Set.of("critical", "warning").contains(q.getOrDefault("severity", ""))) { conds.add("severity = ?"); p.add(q.get("severity")); }
        String words = q.getOrDefault("q", "").trim().toLowerCase(Locale.ROOT);
        if (!words.isEmpty()) {
            conds.add("(LOWER(COALESCE(message, '')) LIKE ? OR LOWER(COALESCE(rule_name, '')) LIKE ? OR LOWER(COALESCE(subject_label, '')) LIKE ? OR LOWER(COALESCE(subject, '')) LIKE ?)");
            String like = "%" + words + "%";
            p.addAll(List.of(like, like, like, like));
        }
        String where = conds.isEmpty() ? "" : " WHERE " + String.join(" AND ", conds);   // constant conditions with ? placeholders
        int limit = Math.max(1, Math.min(500, intOr(q.get("limit"), 100))), offset = Math.max(0, intOr(q.get("offset"), 0));
        List<Map<String, Object>> out = new ArrayList<>();
        int skipped = 0;
        boolean more = false;
        for (Map<String, Object> a : db.query("SELECT * FROM alerts" + where + " ORDER BY raised DESC, id DESC LIMIT " + (limit + offset + 500), p.toArray())) {
            if (a.get("bot_path") != null && !ctx.mayView(by, (String) a.get("bot_path"))) continue;
            if (skipped++ < offset) continue;
            if (out.size() >= limit) { more = true; break; }   // one more the person may see: there is a next page
            Map<String, Object> m = new LinkedHashMap<>(a);
            if (a.get("delivery") instanceof String d && !d.isBlank()) { try { m.put("delivery", JsonLite.parse(d)); } catch (RuntimeException ignored) { } }
            out.add(m);
        }
        return Map.of("alerts", out, "open", ctx.count("SELECT COUNT(*) AS n FROM alerts WHERE status = 'open'"), "more", more);
    }

    /** Marks alerts as seen: an event alert is then done; a state alert stays until its state ends. */
    public Map<String, Object> acknowledge(User by, List<?> ids, String ip) {
        ctx.require(by, "analytics.view", "acknowledge alerts");
        int n = 0;
        for (Object o : ids) {
            String id = String.valueOf(o);
            Map<String, Object> a = db.one("SELECT bot_path FROM alerts WHERE id = ? AND status = 'open'", id);
            if (a == null || (a.get("bot_path") != null && !ctx.mayView(by, (String) a.get("bot_path")))) continue;
            n += db.update("UPDATE alerts SET status = 'acknowledged', acknowledged = ?, acknowledged_by = ? WHERE id = ? AND status = 'open'", now(), by.username(), id);
            ctx.audit(by.username(), "alert.acknowledge", "alert", id, null, "ok", ip);
        }
        return Map.of("acknowledged", n);
    }

    // ---------- checking ----------

    /** Called by the server clock (every 15 seconds on the leader): checks the rules once a minute. */
    public void checkIfDue() {
        if (Duration.between(lastCheck, Instant.now()).toSeconds() < 60) return;
        lastCheck = Instant.now();
        check();
    }

    /** Checks every enabled rule now; one rule failing to check never stops the others. */
    public void check() {
        for (Map<String, Object> rule : db.query("SELECT * FROM alert_rules WHERE enabled = ?", true)) {
            try { checkRule(rule); }
            catch (RuntimeException e) { ctx.audit("system", "alert.check", "alert_rule", (String) rule.get("id"), Map.of("error", String.valueOf(e.getMessage())), "failed", null); }
        }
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
        String kind = (String) rule.get("kind"), scope = (String) rule.get("scope");
        Instant now = now();
        Instant since = rule.get("last_checked") == null ? now : Instant.parse(String.valueOf(rule.get("last_checked")));
        double threshold = rule.get("threshold") instanceof Number n ? n.doubleValue() : 0;
        int window = rule.get("window_minutes") instanceof Number n ? n.intValue() : 0;
        List<Hit> hits = new ArrayList<>();
        switch (kind) {
            case "run_failed" -> {
                for (Map<String, Object> r : db.query("SELECT id, bot_path, error FROM runs WHERE status = 'failed' AND finished > ? AND finished <= ?" + (scope == null ? "" : " AND bot_path = ?")
                        + " ORDER BY finished LIMIT 1000", scope == null ? new Object[] {since, now} : new Object[] {since, now, scope}))
                    hits.add(new Hit((String) r.get("id"), name((String) r.get("bot_path")), name((String) r.get("bot_path")) + " failed" + errorText(r.get("error")),
                            "#/activity?run=" + r.get("id"), (String) r.get("bot_path")));
            }
            case "run_succeeded" -> {
                for (Map<String, Object> r : db.query("SELECT id, bot_path FROM runs WHERE status = 'success' AND finished > ? AND finished <= ?" + (scope == null ? "" : " AND bot_path = ?")
                        + " ORDER BY finished LIMIT 1000", scope == null ? new Object[] {since, now} : new Object[] {since, now, scope}))
                    hits.add(new Hit((String) r.get("id"), name((String) r.get("bot_path")), name((String) r.get("bot_path")) + " finished successfully",
                            "#/activity?run=" + r.get("id"), (String) r.get("bot_path")));
            }
            case "run_ended" -> {   // one run: told once when it ends, however it ends (it may have ended before the check)
                Map<String, Object> r = scope == null ? null : db.one("SELECT id, bot_path, status, error FROM runs WHERE id = ?", scope);
                if (r != null && RUN_ENDS.contains(String.valueOf(r.get("status")))) {
                    String st = String.valueOf(r.get("status"));
                    hits.add(new Hit((String) r.get("id"), name((String) r.get("bot_path")), name((String) r.get("bot_path")) + (st.equals("success") ? " finished successfully"
                            : st.equals("failed") ? " failed" + errorText(r.get("error")) : " ended: " + st.replace('_', ' ')), "#/activity?run=" + r.get("id"), (String) r.get("bot_path")));
                } else if (r == null) db.update("DELETE FROM alert_rules WHERE id = ?", rule.get("id"));   // the run is gone: nothing to wait for
            }
            case "schedule_missed" -> {
                for (Map<String, Object> r : db.query("SELECT seq, object_id, action, details, result FROM audit WHERE action IN (?,?,?) AND ts > ? AND ts <= ?"
                        + (scope == null ? "" : " AND object_id = ?") + " ORDER BY seq LIMIT 1000",
                        scope == null ? new Object[] {SCHEDULE_PROBLEMS.get(0), SCHEDULE_PROBLEMS.get(1), SCHEDULE_PROBLEMS.get(2), since, now}
                                : new Object[] {SCHEDULE_PROBLEMS.get(0), SCHEDULE_PROBLEMS.get(1), SCHEDULE_PROBLEMS.get(2), since, now, scope})) {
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
                Instant from = now.minus(Duration.ofMinutes(window));
                Map<String, long[]> per = new LinkedHashMap<>();   // agent (or * for all): failed, finished
                for (Map<String, Object> r : db.query("SELECT bot_path, status FROM runs WHERE status IN ('success', 'failed') AND finished > ?" + (scope == null ? "" : " AND bot_path = ?"),
                        scope == null ? new Object[] {from} : new Object[] {from, scope})) {
                    long[] c = per.computeIfAbsent(scope == null ? "*" : scope, k -> new long[2]);
                    if ("failed".equals(r.get("status"))) c[0]++;
                    c[1]++;
                }
                for (var e : per.entrySet()) {
                    long failed = e.getValue()[0], finished = e.getValue()[1];
                    if (finished < MIN_RUNS || 100.0 * failed / finished < threshold) continue;
                    String who = e.getKey().equals("*") ? "all agents" : name(e.getKey());
                    hits.add(new Hit(e.getKey(), who, Math.round(100.0 * failed / finished) + "% of the runs of " + who + " failed in the last " + minutes(window) + " (" + failed + " of " + finished + ")",
                            "#/activity?tab=completed&status=failed" + (e.getKey().equals("*") ? "" : "&bot=" + java.net.URLEncoder.encode(e.getKey(), java.nio.charset.StandardCharsets.UTF_8)),
                            e.getKey().equals("*") ? null : e.getKey()));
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
                for (Map<String, Object> qu : db.query("SELECT id, name, sla_minutes, sla_pause_deferred FROM queues WHERE sla_minutes > 0" + (scope == null ? "" : " AND id = ?"), scope == null ? new Object[0] : new Object[] {scope})) {
                    long overdue = ctx.count("SELECT COUNT(*) AS n FROM queue_items WHERE queue_id = ? AND status IN (" + ModuleContext.queueSlaStatuses(qu.get("sla_pause_deferred")) + ") AND created < ?",
                            qu.get("id"), now.minus(Duration.ofMinutes(((Number) qu.get("sla_minutes")).intValue())));
                    if (overdue >= Math.max(1, threshold))
                        hits.add(new Hit((String) qu.get("id"), (String) qu.get("name"), overdue + " item" + (overdue == 1 ? " is" : "s are") + " overdue in the work queue " + qu.get("name")
                                + " (waiting more than " + minutes(((Number) qu.get("sla_minutes")).intValue()) + ")", "#/queues", null));
                }
            }
            case "ai_budget" -> {
                String month = YearMonth.now(ZoneOffset.UTC).toString();
                for (Map<String, Object> c : db.query("SELECT name, monthly_tokens FROM model_connections WHERE monthly_tokens > 0" + (scope == null ? "" : " AND name = ?"), scope == null ? new Object[0] : new Object[] {scope})) {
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
                for (Map<String, Object> p : db.query("SELECT id, name, devices FROM device_pools" + (scope == null ? "" : " WHERE id = ?"), scope == null ? new Object[0] : new Object[] {scope})) {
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
                        + (scope == null ? "" : " WHERE t.id = ?") + " GROUP BY t.id, t.name, t.bot_path", scope == null ? new Object[0] : new Object[] {scope})) {
                    long n = ((Number) t.get("n")).longValue(), dead = t.get("dead") == null ? 0 : ((Number) t.get("dead")).longValue();
                    if (n < Math.max(1, threshold)) continue;
                    hits.add(new Hit((String) t.get("id"), (String) t.get("name"), n + " event" + (n == 1 ? "" : "s") + " of the trigger " + t.get("name") + " could not start a run"
                            + (dead > 0 ? " (" + dead + " given up)" : " and will be tried again"), "#/triggers?open=" + t.get("id"), (String) t.get("bot_path")));
                }
            }
            case "queue_held" -> {   // run review Q3/X6: a queue whose agent could not start; its items are kept and it waits before trying again
                for (Map<String, Object> qu : db.query("SELECT id, name, dispatch_error FROM queues WHERE dispatch_error IS NOT NULL" + (scope == null ? "" : " AND id = ?"), scope == null ? new Object[0] : new Object[] {scope}))
                    hits.add(new Hit((String) qu.get("id"), (String) qu.get("name"), "The work queue " + qu.get("name") + " could not start its agent: " + qu.get("dispatch_error"),
                            "#/queues?queue=" + qu.get("id"), null));
            }
            default -> { }
        }
        raise(rule, hits, now);
        db.update("UPDATE alert_rules SET last_checked = ? WHERE id = ?", now, rule.get("id"));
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
            raised.add(insert(r, key, label, text, "#/activity?run=" + runId, bot, now));
        }
        ctx.audit("agent:" + runId, "alert.raise", "alert", key, Map.of("agent", bot, "severity", sev, "alerts", raised.size()), "ok", null);
        return Map.of("alerts", raised);
    }

    /** Raises an alert for each new subject; for a state rule, clears the alerts whose state has ended. */
    private void raise(Map<String, Object> rule, List<Hit> hits, Instant now) {
        String ruleId = (String) rule.get("id"), kind = (String) rule.get("kind");
        boolean event = EVENTS.contains(kind);
        Set<String> current = new HashSet<>();
        int raised = 0, held = 0;
        for (Hit h : hits) {
            current.add(h.subject());
            if (!event && db.one("SELECT id FROM alerts WHERE rule_id = ? AND subject = ? AND status <> 'cleared'", ruleId, h.subject()) != null) continue;
            if (event && db.one("SELECT id FROM alerts WHERE rule_id = ? AND subject = ?", ruleId, h.subject()) != null) continue;
            if (raised >= BURST) { held++; continue; }
            insert(rule, h.subject(), h.label(), h.message(), h.link(), h.bot(), now);
            raised++;
        }
        if (held > 0) insert(rule, "burst@" + now, String.valueOf(rule.get("name")), held + (held == 1 ? " more alert" : " more alerts") + " of this rule held back: look at the agents' runs", "#/activity?tab=completed&status=failed", null, now);
        if (kind.equals("run_ended") && !hits.isEmpty()) db.update("DELETE FROM alert_rules WHERE id = ?", ruleId);   // a one-run notice has told
        if (!event)
            for (Map<String, Object> a : db.query("SELECT id, subject FROM alerts WHERE rule_id = ? AND status <> 'cleared'", ruleId))
                if (!current.contains((String) a.get("subject"))) db.update("UPDATE alerts SET status = 'cleared', cleared = ? WHERE id = ?", now, a.get("id"));
    }

    private Map<String, Object> insert(Map<String, Object> rule, String subject, String label, String message, String link, String bot, Instant now) {
        String id = id("alert");
        String text = message.length() > 1900 ? message.substring(0, 1900) : message;
        db.update("INSERT INTO alerts (id, rule_id, rule_name, kind, subject, subject_label, message, severity, status, raised, link, bot_path) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                id, rule.get("id"), rule.get("name"), rule.get("kind"), subject, label, text, rule.get("severity"), "open", now, link, bot);
        Map<String, Object> sent = deliver(rule, id, text, link, bot);
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("alert_id", id); ev.put("rule", rule.get("name")); ev.put("kind", rule.get("kind")); ev.put("severity", rule.get("severity"));
        ev.put("subject", label); ev.put("message", text); if (bot != null) ev.put("bot_path", bot);
        // N4: the people and roles the rule names are told in the bell; a Notify me notice only its owner
        if (sent.get("bell") instanceof List<?> to) ev.put("to", to);
        if (link != null) ev.put("link", link);
        if (String.valueOf(rule.get("name")).startsWith(MINE)) { ev.put("personal", true); ev.put("rule", String.valueOf(rule.get("name")).substring(MINE.length())); }
        ctx.emitEvent("alert.raised", ev);
        db.update("UPDATE alerts SET delivery = ? WHERE id = ?", JsonLite.write(sent), id);
        return Map.of("id", id, "rule", String.valueOf(rule.get("name")), "sent", sent);
    }

    /**
     * Whether the bell's list is on (the notifications module's setting; without the module there is no such setting):
     * then the people and roles a rule names are told in the bell instead of a Task inbox task (G2 N4, 16 Dec 2026).
     */
    boolean bellOn() {
        Object v = ctx.setting("notifications_on");
        return v != null && !"0".equals(String.valueOf(v)) && !"false".equals(String.valueOf(v));
    }

    /** Sends an alert to the rule's inbox recipients (or the bell), e-mail addresses and webhook; says what was sent and what was not. */
    private Map<String, Object> deliver(Map<String, Object> rule, String alertId, String message, String link, String bot) {
        List<String> inbox = new ArrayList<>(), mail = new ArrayList<>(), teams = new ArrayList<>();
        for (String t : csv(rule.get("notify_to"))) if (t.startsWith("user:") || t.startsWith("role:")) inbox.add(t); else if (t.startsWith("teams:")) teams.add(t.substring(6)); else mail.add(t);
        String title = ("critical".equals(rule.get("severity")) ? "Critical alert: " : "Alert: ") + rule.get("name");
        Map<String, Object> sent = new LinkedHashMap<>();
        if (!inbox.isEmpty() && bellOn()) sent.put("bell", inbox);   // N4: the bell, not the Task inbox
        else if (!inbox.isEmpty()) {
            db.update("INSERT INTO human_tasks (id, workflow_run_id, stage, kind, title, description, data, assignee, status, created) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    id("task"), null, null, "notification", title, message, JsonLite.write(Map.of("alert_id", alertId, "link", link == null ? "" : link)), String.join(",", inbox), "open", now());
            sent.put("inbox", inbox);
        }
        if (!mail.isEmpty()) {
            if (!ctx.mailConfigured()) { sent.put("not_emailed", mail); sent.put("note", "E-mail is not set up (Manage > Settings > E-mail)"); }
            else {
                try { ctx.sendMail(mail, title, message + "\n\nOpen ONEOFFICEAUTOMATION One CommandCenter to see it (Monitor > Alerts)."); sent.put("emailed", mail); }
                catch (OoaException e) { sent.put("not_emailed", mail); sent.put("note", e.getMessage()); }
            }
        }
        List<String> teamsSent = new ArrayList<>(), teamsNot = new ArrayList<>();
        for (String ref : teams) {
            String url;
            try { url = ctx.systemCredential(ref); }
            catch (OoaException e) { teamsNot.add(ref); sent.put("teams_note", "The Teams address in the vault (" + ref + ") cannot be read: " + e.getMessage()); continue; }
            if (url == null || !url.trim().startsWith("https://")) { teamsNot.add(ref); sent.put("teams_note", "The vault value " + ref + " is not an https address"); continue; }
            Object base = ctx.setting("public_url");
            post(url.trim(), alertId, teamsCard(title, message, rule, link, bot, base == null ? "" : String.valueOf(base)));
            teamsSent.add(ref);
        }
        if (!teamsSent.isEmpty()) sent.put("teams", teamsSent);
        if (!teamsNot.isEmpty()) sent.put("not_teams", teamsNot);
        if (rule.get("webhook_url") instanceof String url && !url.isBlank()) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("alert_id", alertId); body.put("rule", rule.get("name")); body.put("kind", rule.get("kind")); body.put("severity", rule.get("severity"));
            body.put("message", message); body.put("agent", bot); body.put("raised", now().toString());
            post(url, alertId, body);
            sent.put("webhook", "sent in the background");
        }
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

    /** Posts to the webhook in the background (3 attempts, like run callbacks); the outcome is audited, never raised. */
    private void post(String url, String alertId, Map<String, Object> body) {
        Thread t = new Thread(() -> {
            try { ctx.checkHost(url, "The webhook"); }
            catch (OoaException e) { ctx.audit("system", "alert.webhook", "alert", alertId, Map.of("error", e.getMessage()), "failed", null); return; }
            java.net.http.HttpClient http = java.net.http.HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
            for (int attempt = 1; attempt <= 3; attempt++) {
                try {
                    var res = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(url)).timeout(Duration.ofSeconds(20))
                            .header("Content-Type", "application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString(JsonLite.write(body))).build(),
                            java.net.http.HttpResponse.BodyHandlers.discarding());
                    if (res.statusCode() < 300) { ctx.audit("system", "alert.webhook", "alert", alertId, Map.of("status", res.statusCode()), "ok", null); return; }
                } catch (Exception ignored) { /* retry */ }
                try { Thread.sleep(1000L * attempt); } catch (InterruptedException e) { return; }
            }
            ctx.audit("system", "alert.webhook", "alert", alertId, Map.of("url", url), "failed", null);
        }, "ooa-alert-webhook");
        t.setDaemon(true);
        t.start();
    }

    // ---------- helpers ----------

    public static String name(String path) {
        String n = path == null ? "" : path.substring(path.lastIndexOf('/') + 1);
        return n.replaceAll("\\.(flow|process)\\.json$", "");
    }

    public static String minutes(int m) { return m < 120 ? m + " minutes" : m % 60 == 0 ? m / 60 + " hours" : m / 60 + " h " + m % 60 + " min"; }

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
