package com.oneofficeautomation.modules.coe;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

import static com.oneofficeautomation.controlroom.module.ModuleContext.*;

/**
 * Automation ideas (gap G65; upgraded 20-21 Dec 2026: C1-C18 and the workflow plan W1-W8, R1-R6 in
 * docs/backlog/ideas-workflow-plan-2026-12-21.md). Anyone allowed suggests a process to automate, votes and comments;
 * the idea then goes through a workflow of stages (IdeaStages) from assessment to building, SIT, UAT and live.
 * <ul>
 * <li>Workflow: each stage lists the moves it allows and their actions (forward, send back, reject, hold, withdraw,
 * decommission, reopen); a hold remembers where to resume. Every idea is with someone (its assignee), set from the
 * stage's default when it comes in and changed with Reassign. Every action is in the history and the audit trail, and
 * the people involved hear of it in the bell. Exit checks (score, agent, test passed, signed off) are met before an idea
 * moves forward.</li>
 * <li>Access (R1-R6): ideas.view sees ideas (or, with the access setting "teams", only ideas of the person's teams and
 * their own, unless they assess ideas); acting in a stage needs the stage's permission and being its assignee or named
 * (IdeaStages.mayAct); ideas.manage may do anything. Who changes which part of an idea: the submitter the process and
 * value while it is in the first stage; assessors the assessment; the builder the delivery; separation of duties stops
 * people approving their own idea or signing off what they built. The server checks everything; the console only
 * hides what a person may not do.</li>
 * <li>Score (0-100), worked out by the scoring rules in Settings (IdeaScoring); money a year from the cost of an hour
 * (IdeaValue); expected against actual hours once an agent is linked; stage dates planned and actual (IdeaPlan).</li>
 * </ul>
 */
public final class Ideas {
    /** The first seven default stages: the statuses before the workflow (kept for callers that list them). */
    static final List<String> STATUSES = List.of("submitted", "assessing", "approved", "building", "live", "rejected", "on_hold");
    static final Map<String, Integer> EASE = Map.of("low", 100, "medium", 60, "high", 25);
    /** Idea fields that are also marks a scoring question may use (by its key). */
    static final List<String> MARK_FIELDS = List.of("compliance_risk", "customer_impact");
    static final String COLS = "id, title, description, department, process_owner, status, volume_month, minutes_each, hourly_cost, complexity, "
        + "rules_score, structured_score, stable_score, bot_path, notes, voters, submitted_by, submitted, updated, updated_by, "
        + "owner, builder, target_date, money_year, error_rate, compliance_risk, customer_impact, marks, inputs, "
        + "pending_stage, approval_task, approval_state, approval_by, approval_at, approval_comment, assignee, stage_entered, hold_from, plan";
    static final Map<String, String> ACTION_WORDS = Map.of("forward", "Moved on", "back", "Sent back", "reject", "Rejected", "hold", "Put on hold",
        "resume", "Resumed", "withdraw", "Withdrawn", "decommission", "Decommissioned", "reopen", "Reopened", "move", "Moved by a manager");

    private final ModuleContext ctx;
    private final Db db;
    public final IdeaConfig config;
    public final IdeaStages stages;
    public final IdeaScoring scoring;
    public final IdeaValue value;
    public final IdeaHistory history;
    public final IdeaComments comments;
    public final IdeaFiles files;
    public final IdeaBuilder builder;
    public final IdeaViews views;
    public final IdeaApprovals approvals;
    public final IdeaTests tests;
    public final IdeaTransfer transfer;

    public Ideas(ModuleContext ctx) {
        this.ctx = ctx;
        this.db = ctx.db();
        this.config = new IdeaConfig(ctx);
        this.stages = new IdeaStages(ctx, config);
        this.scoring = new IdeaScoring(config);
        this.value = new IdeaValue(ctx, config);
        this.history = new IdeaHistory(ctx);
        this.comments = new IdeaComments(ctx);
        this.files = new IdeaFiles(ctx, config);
        this.builder = new IdeaBuilder(ctx, config);
        this.views = new IdeaViews(ctx);
        this.approvals = new IdeaApprovals(ctx, this::decided);
        this.tests = new IdeaTests(ctx);
        config.part("features", IdeaFeatures.defaults(), IdeaFeatures::check);
        config.part("access", accessDefaults(), Ideas::checkAccess);
        this.transfer = new IdeaTransfer(ctx, this);
    }

    // ---------- access settings (R4, R5) ----------

    static Map<String, Object> accessDefaults() {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("visibility", "all");
        d.put("separation", true);
        return d;
    }

    static Object checkAccess(Object raw) {
        Map<String, Object> in = IdeaConfig.mapOf(raw, "the access settings");
        String vis = IdeaConfig.str(in.get("visibility"), "who sees ideas", 10, false);
        if (vis.isEmpty()) vis = "all";
        if (!vis.equals("all") && !vis.equals("teams")) throw IdeaConfig.bad("Who sees ideas is all or teams");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("visibility", vis);
        out.put("separation", IdeaConfig.bool(in.get("separation"), true));
        return out;
    }

    /** Whether a feature is switched on in Settings > Features. */
    public boolean on(String feature) { return IdeaFeatures.on(config.map("features"), feature); }

    /** Hours saved a year: cases a month times minutes each. */
    public static double hoursYear(Integer volumeMonth, Integer minutesEach) {
        return volumeMonth == null || minutesEach == null ? 0 : volumeMonth * 12.0 * minutesEach / 60.0;
    }

    /** The score 0-100 by the default rules (today's formula), or null while the three automatable marks are not all given. */
    public static Integer score(Integer rules, Integer structured, Integer stable, String complexity, double hoursYear) {
        Map<String, Integer> marks = new HashMap<>();
        if (rules != null) marks.put("rules", rules);
        if (structured != null) marks.put("structured", structured);
        if (stable != null) marks.put("stable", stable);
        return IdeaScoring.score(IdeaScoring.defaults(), marks, complexity, hoursYear);
    }

    /** The formula used before 20 Dec 2026, kept to prove the default rules give the same scores (IdeasTest). */
    public static Integer legacyScore(Integer rules, Integer structured, Integer stable, String complexity, double hoursYear) {
        if (rules == null || structured == null || stable == null) return null;
        double potential = (rules + structured + stable) / 15.0 * 100;
        double benefit = Math.min(100, 25 * Math.log10(1 + hoursYear));
        int ease = EASE.getOrDefault(complexity == null ? "medium" : complexity, 60);
        return (int) Math.round(0.5 * potential + 0.3 * benefit + 0.2 * ease);
    }

    private static Integer num(Object o) { return o instanceof Number n ? n.intValue() : null; }

    private static Set<String> voters(Object raw) {
        Set<String> s = new LinkedHashSet<>();
        if (raw != null) for (String v : String.valueOf(raw).split(",")) if (!v.isBlank()) s.add(v);
        return s;
    }

    /** Settings and the person's rights, read once for a listing. */
    record View(Map<String, Object> rules, String currency, int flagPercent, String firstStage, Map<String, Map<String, Object>> stageByKey,
                List<Map<String, Object>> stageList, User by, Set<String> mine, boolean manage, boolean assess, boolean build, boolean test,
                boolean separation, String visibility, Map<String, Set<String>> teamsOf) { }

    View view(User by) {
        Map<String, Map<String, Object>> byKey = new LinkedHashMap<>();
        List<Map<String, Object>> list = stages.list();
        for (Map<String, Object> s : list) byKey.put(String.valueOf(s.get("key")), s);
        Map<String, Object> access = config.map("access");
        return new View(scoring.rules(), value.currency(), value.flagBelowPercent(), stages.first(), byKey, list, by,
            new HashSet<>(ctx.principalsOf(by.username(), by.role())), ctx.can(by, "ideas.manage"), ctx.can(by, "ideas.assess"),
            ctx.can(by, "ideas.build"), ctx.can(by, "ideas.test"), !Boolean.FALSE.equals(access.get("separation")),
            String.valueOf(access.getOrDefault("visibility", "all")), new HashMap<>());
    }

    private static boolean named(View v, Object list) {
        if (list == null || String.valueOf(list).isBlank()) return false;
        for (String p : String.valueOf(list).split(",")) if (v.mine().contains(p.trim())) return true;
        return false;
    }

    /** IdeaStages.mayAct with the person's principals read once. */
    boolean mayAct(View v, Map<String, Object> idea, Map<String, Object> stage) {
        if (v.manage()) return true;
        if (stage == null) return false;
        String assignee = idea.get("assignee") == null ? "" : String.valueOf(idea.get("assignee"));
        String actors = String.valueOf(stage.getOrDefault("actors", ""));
        boolean mine = named(v, assignee) || named(v, actors);
        String acts = String.valueOf(stage.getOrDefault("acts", ""));
        if (acts.isEmpty()) return mine;
        boolean has = switch (acts) { case "assess" -> v.assess(); case "build" -> v.build(); case "test" -> v.test(); default -> false; };
        return has && (mine || (assignee.isBlank() && actors.isBlank()));
    }

    private Set<String> teamsOf(View v, String username) {
        return v.teamsOf().computeIfAbsent(username, n -> {
            Map<String, Object> u = db.one("SELECT role FROM users WHERE username = ?", n);
            Set<String> t = new HashSet<>();
            if (u != null) for (String p : ctx.principalsOf(n, String.valueOf(u.get("role")))) if (p.startsWith("team:")) t.add(p);
            return t;
        });
    }

    /** Whether the person sees the idea (R5): all ideas, or with "teams" those of their teams, their own and those they work on. */
    boolean sees(View v, Map<String, Object> r) {
        if (!"teams".equals(v.visibility()) || v.manage() || v.assess()) return true;
        String me = v.by().username();
        if (me.equals(r.get("submitted_by")) || me.equals(r.get("owner")) || me.equals(r.get("builder")) || named(v, r.get("assignee"))) return true;
        for (String t : teamsOf(v, String.valueOf(r.get("submitted_by")))) if (v.mine().contains(t)) return true;
        return false;
    }

    /** May the person see ideas at all (R1). */
    void requireView(User by) {
        if (!ctx.can(by, "ideas.view") && !ctx.can(by, "ideas.manage") && !ctx.can(by, "ideas.assess"))
            throw new OoaException("CR.FORBIDDEN", "You may not see automation ideas", "Ask an administrator for the permission See automation ideas.");
    }

    /** Every mark of an idea: the three default questions' columns, the benefit fields, and the others kept as JSON. */
    @SuppressWarnings("unchecked")
    static Map<String, Integer> marksOf(Map<String, Object> r) {
        Map<String, Integer> m = new LinkedHashMap<>();
        Object raw = r.get("marks");
        if (raw != null && !String.valueOf(raw).isBlank()) {
            try { if (JsonLite.parse(String.valueOf(raw)) instanceof Map<?, ?> j) for (Map.Entry<?, ?> e : j.entrySet()) if (e.getValue() instanceof Number n) m.put(String.valueOf(e.getKey()), n.intValue()); }
            catch (RuntimeException ignored) { /* marks unreadable: as if none */ }
        }
        for (Map.Entry<String, String> e : IdeaScoring.COLUMNS.entrySet()) { Integer v = num(r.get(e.getValue())); if (v != null) m.put(e.getKey(), v); else m.remove(e.getKey()); }
        for (String f : MARK_FIELDS) { Integer v = num(r.get(f)); if (v != null) m.put(f, v); }
        return m;
    }

    /** The actions the person may take on the idea now, as the console offers them: [{action, to, name}]. */
    @SuppressWarnings("unchecked")
    List<Map<String, Object>> actionsFor(View v, Map<String, Object> r) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (r.get("pending_stage") != null) return out;   // waiting for an approval: the approvers decide
        String status = String.valueOf(r.get("status"));
        Map<String, Object> stage = v.stageByKey().get(status);
        boolean act = mayAct(v, r, stage);
        boolean mine = v.by().username().equals(r.get("submitted_by"));
        String kind = stage == null ? "open" : String.valueOf(stage.get("kind"));
        if (stage != null) for (Map<String, Object> m : (List<Map<String, Object>>) stage.getOrDefault("moves", List.of())) {
            String action = String.valueOf(m.get("action")), to = String.valueOf(m.get("to"));
            Map<String, Object> target = v.stageByKey().get(to);
            if (target == null) continue;
            boolean ok = act || (action.equals("withdraw") && mine && kind.equals("open"));
            if (!ok) continue;
            // separation of duties: no approving your own idea, no signing off what you built
            if (v.separation() && !v.manage() && action.equals("forward")) {
                if ("approved".equals(target.get("kind")) && mine) continue;
                if (((List<Object>) stage.getOrDefault("checks", List.of())).contains("signed_off") && v.by().username().equals(r.get("builder"))) continue;
            }
            out.add(Map.of("action", action, "to", to, "name", String.valueOf(target.get("name"))));
        }
        Object from = r.get("hold_from");
        if (act && from != null && v.stageByKey().containsKey(String.valueOf(from)))
            out.add(Map.of("action", "resume", "to", String.valueOf(from), "name", String.valueOf(v.stageByKey().get(String.valueOf(from)).get("name"))));
        if (act) out.add(Map.of("action", "reassign", "to", status, "name", ""));
        return out;
    }

    private Map<String, Object> row(Map<String, Object> r, View v) {
        Map<String, Object> m = new LinkedHashMap<>(r);
        Set<String> vs = voters(r.get("voters"));
        m.remove("voters");
        m.remove("plan");
        m.put("votes", vs.size());
        m.put("voted", vs.contains(v.by().username()));
        Map<String, Integer> marks = marksOf(r);
        Map<String, Object> own = new LinkedHashMap<>(marks);
        for (String c : IdeaScoring.COLUMNS.keySet()) own.remove(c);
        for (String f : MARK_FIELDS) own.remove(f);
        m.put("marks", own);
        Integer vol = num(r.get("volume_month")), min = num(r.get("minutes_each"));
        double hours = hoursYear(vol, min);
        m.put("hours_year", Math.round(hours));
        int c = value.hourlyCost(num(r.get("hourly_cost")), (String) r.get("department"));
        m.put("cost_of_hour", c > 0 ? c : null);
        m.put("value_year", c > 0 ? Math.round(hours * c) : null);
        m.put("currency", v.currency());
        Map<String, Object> explained = IdeaScoring.explain(v.rules(), marks, (String) r.get("complexity"), hours);
        m.put("score", explained.get("score"));
        m.put("score_parts", explained);
        Map<String, Object> stage = v.stageByKey().get(String.valueOf(r.get("status")));
        m.put("stage_kind", stage == null ? "open" : stage.get("kind"));
        m.put("stage_name", stage == null ? r.get("status") : stage.get("name"));
        String path = (String) r.get("bot_path");
        double expectedMonth = Math.round(hours / 12.0 * 10) / 10.0;
        m.put("expected_hours_month", hours > 0 ? expectedMonth : null);
        if (path != null && !path.isBlank()) {
            long runs = ctx.count("SELECT COUNT(*) AS n FROM runs WHERE bot_path = ? AND status = 'success' AND created >= ?", path, now().minus(Duration.ofDays(30)));
            Map<String, Object> bot = db.one("SELECT minutes_saved FROM bots WHERE path = ?", path);
            Integer per = bot != null && bot.get("minutes_saved") instanceof Number n ? n.intValue() : min;
            m.put("runs_30_days", runs);
            Double saved = per == null ? null : Math.round(runs * per / 6.0) / 10.0;
            m.put("hours_saved_30_days", saved);
            // C15: a live idea far below what it was expected to save
            boolean low = "live".equals(m.get("stage_kind")) && hours > 0 && v.flagPercent() > 0 && (saved == null ? 0 : saved) < expectedMonth * v.flagPercent() / 100.0;
            m.put("below_expected", low);
        }
        // W8: dates in the stage
        Instant entered = IdeaPlan.instant(r.get("stage_entered")) != null ? IdeaPlan.instant(r.get("stage_entered")) : IdeaPlan.instant(r.get("submitted"));
        m.put("stage_entered", entered == null ? null : entered.toString());
        m.put("days_in_stage", IdeaPlan.daysSince(entered));
        LocalDate due = IdeaPlan.due(IdeaPlan.parse(r.get("plan")), stage, entered);
        m.put("due", due == null ? null : due.toString());
        m.put("overdue", due != null && IdeaPlan.today().isAfter(due) ? java.time.temporal.ChronoUnit.DAYS.between(due, IdeaPlan.today()) : 0);
        boolean mine = v.by().username().equals(r.get("submitted_by"));
        m.put("mine", mine);
        m.put("assigned_to_me", named(v, r.get("assignee")));
        List<Map<String, Object>> actions = actionsFor(v, r);
        m.put("actions", actions);
        m.put("may_act", mayAct(v, r, stage));
        m.put("can_edit", canEditAny(v, r));
        return m;
    }

    // ---------- who changes which part (R3) ----------

    boolean canEditProcess(View v, Map<String, Object> r) {
        return v.manage() || (v.by().username().equals(r.get("submitted_by")) && v.firstStage().equals(r.get("status")));
    }

    boolean canAssess(View v, Map<String, Object> r) {
        if (v.manage()) return true;
        String kind = String.valueOf(v.stageByKey().getOrDefault(String.valueOf(r.get("status")), Map.of("kind", "open")).get("kind"));
        return v.assess() && (kind.equals("open") || kind.equals("approved"));
    }

    boolean canDeliver(View v, Map<String, Object> r) {
        if (v.manage() || v.assess()) return true;
        return v.by().username().equals(r.get("builder")) || (v.build() && mayAct(v, r, v.stageByKey().get(String.valueOf(r.get("status")))));
    }

    boolean canEditAny(View v, Map<String, Object> r) { return canEditProcess(v, r) || canAssess(v, r) || canDeliver(v, r); }

    /** The list with what the page needs to show and edit it (stages, scoring, departments, features, the person's views). */
    public Map<String, Object> list(User by) {
        requireView(by);
        View v = view(by);
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Long> commentCounts = new HashMap<>(), fileCounts = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT idea_id, COUNT(*) AS n FROM idea_comments GROUP BY idea_id")) commentCounts.put(String.valueOf(r.get("idea_id")), ((Number) r.get("n")).longValue());
        for (Map<String, Object> r : db.query("SELECT idea_id, COUNT(*) AS n FROM idea_files GROUP BY idea_id")) fileCounts.put(String.valueOf(r.get("idea_id")), ((Number) r.get("n")).longValue());
        Map<String, Map<String, Object>> lastTest = new HashMap<>();
        for (Map<String, Object> t : db.query("SELECT idea_id, stage, round_no, passed, failed, result, tester, tested_at FROM idea_tests ORDER BY tested_at, id"))
            lastTest.put(t.get("idea_id") + "/" + t.get("stage"), t);
        for (Map<String, Object> r : db.query("SELECT " + COLS + " FROM ideas ORDER BY submitted DESC")) {
            if (!sees(v, r)) continue;
            Map<String, Object> m = row(r, v);
            m.put("comments", commentCounts.getOrDefault(String.valueOf(r.get("id")), 0L));
            m.put("files", fileCounts.getOrDefault(String.valueOf(r.get("id")), 0L));
            Map<String, Object> t = lastTest.get(r.get("id") + "/" + r.get("status"));
            if (t != null) m.put("last_test", t);
            out.add(m);
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("ideas", out);
        res.put("can_manage", v.manage());
        res.put("can_assess", v.assess() || v.manage());
        res.put("can_configure", ctx.can(by, "ideas.configure"));
        res.put("can_suggest", ctx.can(by, "ideas.suggest") || v.manage());
        res.put("can_build", v.manage() && ctx.can(by, "repo.checkin"));
        res.put("statuses", new ArrayList<>(v.stageByKey().keySet()));
        res.put("stages", v.stageList());
        res.put("scoring", v.rules());
        res.put("departments", value.departments());
        res.put("currency", v.currency());
        res.put("features", config.map("features"));
        res.put("files", config.map("files"));
        res.put("access", config.map("access"));
        res.put("flag_below_percent", v.flagPercent());
        res.put("me", by.username());
        res.put("my_principals", new ArrayList<>(v.mine()));
        res.putAll(views.mine(by));
        return res;
    }

    private Map<String, Object> raw(String id) {
        Map<String, Object> r = db.one("SELECT " + COLS + " FROM ideas WHERE id = ?", id);
        if (r == null) throw notFound("Idea " + id);
        return r;
    }

    /** One idea as the person may see it. */
    private Map<String, Object> seen(User by, String id, View v) {
        Map<String, Object> r = raw(id);
        if (!sees(v, r)) throw notFound("Idea " + id);
        return r;
    }

    public Map<String, Object> get(User by, String id) {
        requireView(by);
        View v = view(by);
        return row(seen(by, id, v), v);
    }

    /** One idea with its comments, files, stage history, test rounds, stage dates and what the person may change (the read view). */
    public Map<String, Object> detail(User by, String id) {
        requireView(by);
        View v = view(by);
        Map<String, Object> r = seen(by, id, v);
        Map<String, Object> m = row(r, v);
        m.put("comment_list", comments.list(id));
        m.put("file_list", files.list(id));
        List<Map<String, Object>> h = history.list(id);
        m.put("history", h);
        m.put("tests", tests.list(id));
        Map<String, Map<String, Object>> plan = IdeaPlan.parse(r.get("plan"));
        m.put("plan", plan);
        m.put("timeline", IdeaPlan.timeline(v.stageList(), h, plan, String.valueOf(r.get("status")),
            IdeaPlan.instant(r.get("stage_entered"))));
        m.put("can_edit_process", canEditProcess(v, r));
        m.put("can_assess", canAssess(v, r));
        m.put("can_deliver", canDeliver(v, r));
        m.put("can_assign", v.manage() || v.assess());
        m.put("can_plan", v.manage() || mayAct(v, r, v.stageByKey().get(String.valueOf(r.get("status")))));
        m.put("can_test", mayTest(v, r) == null);
        if (!v.manage() && !v.assess()) m.remove("notes");   // R3: team notes only for the automation team
        return m;
    }

    private static String text(Map<String, Object> b, String k, int max, boolean required) {
        Object o = b.get(k);
        String s = o == null ? "" : String.valueOf(o).trim();
        if (required && s.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Give the idea a " + k.replace('_', ' '), "Fill in " + k.replace('_', ' ') + ".");
        if (s.length() > max) throw new OoaException("CR.BAD_INPUT", "The " + k.replace('_', ' ') + " is up to " + max + " characters", "Shorten it.");
        return s.isEmpty() ? null : s;
    }

    private static Integer whole(Map<String, Object> b, String k, int min, int max) {
        Object o = b.get(k);
        if (o == null || String.valueOf(o).isBlank()) return null;
        long v;
        try { v = o instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(o).trim()); }
        catch (NumberFormatException e) { throw new OoaException("CR.BAD_INPUT", k.replace('_', ' ') + " is a whole number", "Give a whole number."); }
        if (v < min || v > max) throw new OoaException("CR.BAD_INPUT", k.replace('_', ' ') + " is between " + min + " and " + max, "Give a number from " + min + " to " + max + ".");
        return (int) v;
    }

    private static Long bigWhole(Map<String, Object> b, String k, long max) {
        Object o = b.get(k);
        if (o == null || String.valueOf(o).isBlank()) return null;
        long v;
        try { v = o instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(o).trim()); }
        catch (NumberFormatException e) { throw new OoaException("CR.BAD_INPUT", k.replace('_', ' ') + " is a whole number", "Give a whole number."); }
        if (v < 0 || v > max) throw new OoaException("CR.BAD_INPUT", k.replace('_', ' ') + " is between 0 and " + max, "Give a smaller number.");
        return v;
    }

    private String person(Map<String, Object> b, String k) {
        String s = text(b, k, 80, false);
        if (s != null && db.one("SELECT username FROM users WHERE username = ?", s) == null) throw new OoaException("CR.BAD_INPUT", "There is no user " + s, "Pick the " + k + " from the list of people.");
        return s;
    }

    /** Values the old row had, or null for a new idea. */
    private static Object was(Map<String, Object> old, String k) { return old == null ? null : old.get(k); }

    /**
     * Suggests an idea (Suggest ideas), or changes one, each part by the people who may (R3): the process and value by
     * the submitter while it is in the first stage (and by the automation team); the assessment by assessors while it is
     * being assessed; the delivery (agent built, target date) by its builder and the team; owner and builder by the
     * team. Parts the person may not change are kept as they were. A stage change goes through {@link #act}.
     */
    public Map<String, Object> save(User by, String id, Map<String, Object> body, String ip) {
        // one transaction: a stage move refused after the fields are saved leaves the idea as it was
        return db.tx(() -> saveNow(by, id, body, ip));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> saveNow(User by, String id, Map<String, Object> body, String ip) {
        Map<String, Object> b = new LinkedHashMap<>(body);
        View v = view(by);
        Map<String, Object> old = id == null ? null : db.one("SELECT " + COLS + " FROM ideas WHERE id = ?", id);
        if (id != null && (old == null || !sees(v, old))) throw notFound("Idea " + id);
        String first = stages.first();
        if (old == null && !v.manage() && !ctx.can(by, "ideas.suggest"))
            throw new OoaException("CR.FORBIDDEN", "You may not suggest automation ideas", "Ask an administrator for the permission Suggest automation ideas.");
        boolean process = old == null || canEditProcess(v, old), assess = old == null ? v.manage() || v.assess() : canAssess(v, old),
            deliver = old == null ? v.manage() : canDeliver(v, old), assign = v.manage() || v.assess();
        if (old != null && !process && !assess && !deliver)
            throw new OoaException("CR.FORBIDDEN", "You may not change this idea now", "You may change your own ideas while they are in the first stage; the automation team changes them after that.");
        String title = (String) was(old, "title"), description = (String) was(old, "description"), department = (String) was(old, "department"),
            owner = (String) was(old, "process_owner"), inputs = (String) was(old, "inputs");
        Integer vol = num(was(old, "volume_month")), min = num(was(old, "minutes_each")), errorRate = num(was(old, "error_rate")),
            compliance = num(was(old, "compliance_risk")), customer = num(was(old, "customer_impact"));
        Long moneyYear = was(old, "money_year") instanceof Number n ? n.longValue() : null;
        if (process) {
            title = text(b, "title", 200, true); description = text(b, "description", 4000, false); department = text(b, "department", 120, false);
            owner = text(b, "process_owner", 120, false); inputs = text(b, "inputs", 1000, false);
            vol = whole(b, "volume_month", 0, 10_000_000); min = whole(b, "minutes_each", 0, 100_000);
            // C11: benefits besides hours
            moneyYear = bigWhole(b, "money_year", 1_000_000_000_000L);
            errorRate = whole(b, "error_rate", 0, 100); compliance = whole(b, "compliance_risk", 1, 5); customer = whole(b, "customer_impact", 1, 5);
        }
        Integer cost = num(was(old, "hourly_cost")), rules = num(was(old, "rules_score")), structured = num(was(old, "structured_score")), stable = num(was(old, "stable_score"));
        String complexity = (String) was(old, "complexity"), path = (String) was(old, "bot_path"), notes = (String) was(old, "notes"),
            ownerPerson = (String) was(old, "owner"), builderPerson = (String) was(old, "builder"), target = (String) was(old, "target_date"),
            marksJson = (String) was(old, "marks");
        if (assess) {
            cost = whole(b, "hourly_cost", 0, 100_000);
            Map<String, Object> marks = b.get("marks") instanceof Map<?, ?> mm ? new LinkedHashMap<>((Map<String, Object>) mm) : new LinkedHashMap<>();
            // the three default questions may come as their own fields (as before) or as marks
            for (Map.Entry<String, String> e : IdeaScoring.COLUMNS.entrySet()) if (!b.containsKey(e.getValue()) && marks.containsKey(e.getKey())) b.put(e.getValue(), marks.get(e.getKey()));
            rules = whole(b, "rules_score", 1, 5); structured = whole(b, "structured_score", 1, 5); stable = whole(b, "stable_score", 1, 5);
            Map<String, Object> other = new LinkedHashMap<>();
            Set<String> known = new HashSet<>();
            for (Map<String, Object> q : scoring.questions()) known.add(String.valueOf(q.get("key")));
            for (Map.Entry<String, Object> e : marks.entrySet()) {
                if (IdeaScoring.COLUMNS.containsKey(e.getKey()) || MARK_FIELDS.contains(e.getKey())) continue;
                if (!known.contains(e.getKey())) throw new OoaException("CR.BAD_INPUT", "There is no scoring question " + e.getKey(), "Use the questions in the Ideas settings.");
                Integer mk = whole(Map.of("mark", e.getValue() == null ? "" : e.getValue()), "mark", 1, 5);
                if (mk != null) other.put(e.getKey(), mk);
            }
            marksJson = other.isEmpty() ? null : JsonLite.write(other);
            complexity = text(b, "complexity", 10, false);
            if (complexity != null && !scoring.hasLevel(complexity)) throw new OoaException("CR.BAD_INPUT", "The complexity is one of the levels in the Ideas settings", "Pick a level from the list.");
            notes = text(b, "notes", 4000, false);
        }
        if (deliver) {
            String wasPath = path;
            if (b.containsKey("bot_path")) path = text(b, "bot_path", 400, false);
            // RU-081: the agent built must be one in the repository; a link kept as it was is not checked again (its agent may since be deleted).
            if (path != null && !path.equals(wasPath) && db.one("SELECT path FROM bots WHERE path = ? AND deleted_at IS NULL", path) == null)
                throw new OoaException("CR.BAD_INPUT", "There is no agent " + path + " in the repository", "Pick the agent built from the list.");
            if (b.containsKey("target_date")) target = text(b, "target_date", 10, false);
            if (target != null) {
                try { LocalDate.parse(target); } catch (RuntimeException e) { throw new OoaException("CR.BAD_INPUT", "The target date is a date such as 2027-03-31", "Pick the date from the calendar."); }
            }
        }
        if (assign) {
            // C8: the business owner and the builder
            if (b.containsKey("owner")) ownerPerson = person(b, "owner");
            if (b.containsKey("builder")) builderPerson = person(b, "builder");
        }
        String iid = id == null ? id("idea") : id;
        if (id == null) db.update("INSERT INTO ideas (id, title, description, department, process_owner, status, volume_month, minutes_each, hourly_cost, complexity, "
                + "rules_score, structured_score, stable_score, bot_path, notes, voters, submitted_by, submitted, updated, updated_by, owner, builder, target_date, "
                + "money_year, error_rate, compliance_risk, customer_impact, marks, inputs, assignee, stage_entered) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            iid, title, description, department, owner, first, vol, min, cost, complexity, rules, structured, stable, path, notes, "", by.username(), now(), now(), by.username(),
            ownerPerson, builderPerson, target, moneyYear, errorRate, compliance, customer, marksJson, inputs,
            assigneeFor(stages.find(first), Map.of("submitted_by", by.username())), now());
        else db.update("UPDATE ideas SET title = ?, description = ?, department = ?, process_owner = ?, volume_month = ?, minutes_each = ?, hourly_cost = ?, "
                + "complexity = ?, rules_score = ?, structured_score = ?, stable_score = ?, bot_path = ?, notes = ?, updated = ?, updated_by = ?, owner = ?, builder = ?, "
                + "target_date = ?, money_year = ?, error_rate = ?, compliance_risk = ?, customer_impact = ?, marks = ?, inputs = ? WHERE id = ?",
            title, description, department, owner, vol, min, cost, complexity, rules, structured, stable, path, notes, now(), by.username(), ownerPerson, builderPerson,
            target, moneyYear, errorRate, compliance, customer, marksJson, inputs, iid);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("title", title);
        detail.put("status", id == null ? first : old.get("status"));
        ctx.audit(by.username(), id == null ? "idea.create" : "idea.update", "idea", iid, detail, "ok", ip);
        if (id == null) history.record(iid, null, first, by.username(), "Suggested", "forward");
        // a new stage given with the save: as an action (who may, allowed moves, checks, approvals, history)
        if (old != null && b.get("status") != null && !String.valueOf(b.get("status")).isBlank() && !String.valueOf(b.get("status")).equals(old.get("status")))
            act(by, iid, String.valueOf(b.get("status")), b.get("reason") == null ? null : String.valueOf(b.get("reason")), ip);
        return get(by, iid);
    }

    // ---------- the workflow (W2-W5) ----------

    /** The assignee an idea gets when it comes into a stage: the stage's default (builder, owner and submitter are the idea's own). */
    static String assigneeFor(Map<String, Object> stage, Map<String, Object> idea) {
        if (stage == null) return null;
        String a = String.valueOf(stage.getOrDefault("assignee", ""));
        String person = switch (a) {
            case "builder" -> (String) idea.get("builder");
            case "owner" -> (String) idea.get("owner");
            case "submitter" -> (String) idea.get("submitted_by");
            default -> null;
        };
        if (List.of("builder", "owner", "submitter").contains(a)) return person == null || person.isBlank() ? null : "user:" + person;
        return a.isBlank() ? null : a;
    }

    /** Tells people in the bell (a personal notice; nothing is sent without the notifications module). */
    void tell(Collection<String> to, String by, String rule, Map<String, Object> idea, String message) {
        List<String> list = new ArrayList<>();
        for (String t : to) if (t != null && !t.isBlank() && !t.equals("user:" + by) && !list.contains(t)) list.add(t);
        if (list.isEmpty()) return;
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("personal", true);
        ev.put("to", list);
        ev.put("rule", rule);
        ev.put("subject", String.valueOf(idea.get("title")));
        ev.put("message", message == null ? "" : message.length() > 300 ? message.substring(0, 300) + "…" : message);
        ev.put("link", "#/ideas?idea=" + idea.get("id"));
        ev.put("severity", "warning");
        try { ctx.emitEvent("alert.raised", ev); } catch (RuntimeException ignored) { /* a notice never stops the action */ }
    }

    private static String nameOf(Map<String, Object> stage, String key) { return stage == null ? key : String.valueOf(stage.get("name")); }

    /** Why an idea may not leave its stage yet (W5), or null when every exit check is met. */
    @SuppressWarnings("unchecked")
    String unmetCheck(Map<String, Object> idea, Map<String, Object> stage, View v) {
        if (stage == null) return null;
        Instant since = IdeaPlan.instant(idea.get("stage_entered"));
        String key = String.valueOf(stage.get("key"));
        for (Object c : (List<Object>) stage.getOrDefault("checks", List.of())) {
            switch (String.valueOf(c)) {
                case "score" -> {
                    if (IdeaScoring.explain(v.rules(), marksOf(idea), (String) idea.get("complexity"), hoursYear(num(idea.get("volume_month")), num(idea.get("minutes_each")))).get("score") == null)
                        return "it needs a score: mark every assessment question";
                }
                case "agent" -> { if (idea.get("bot_path") == null || String.valueOf(idea.get("bot_path")).isBlank()) return "it needs the agent built: link it or use Start building"; }
                case "test_passed" -> {
                    Map<String, Object> t = tests.latest(String.valueOf(idea.get("id")), key, since);
                    if (t == null || !"passed".equals(t.get("result"))) return "it needs a passed test round in " + stage.get("name");
                }
                case "signed_off" -> {
                    Map<String, Object> t = tests.latest(String.valueOf(idea.get("id")), key, since);
                    String owner = (String) idea.get("owner");
                    if (t == null || !"passed".equals(t.get("result"))) return "it needs the business owner's sign-off: a passed round in " + stage.get("name");
                    String tester = String.valueOf(t.get("tester"));
                    if (owner != null && !owner.isBlank() && !owner.equals(tester)) return "the sign-off must come from the business owner, " + owner;
                    if (tester.equals(idea.get("builder"))) return "the sign-off cannot come from the person who built it";
                }
                default -> { }
            }
        }
        return null;
    }

    /**
     * Moves an idea to a stage (the action bar, the board, a stage list's bulk actions): the move must be one the
     * workflow allows from where the idea is (a manager may move it anywhere, with a reason), by someone who works on
     * it in its stage (the submitter may withdraw their own idea while it is open), with a reason where the action
     * needs one, past the exit checks when it moves forward. A stage with an approval opens an approval task first.
     */
    public Map<String, Object> act(User by, String id, String to, String reason, String ip) {
        View v = view(by);
        Map<String, Object> idea = seen(by, id, v);
        Map<String, Object> target = stages.find(to);
        if (target == null) throw new OoaException("CR.BAD_INPUT", "The stage is one of " + String.join(", ", v.stageByKey().keySet()), "Pick a stage from the workflow.");
        String from = String.valueOf(idea.get("status"));
        if (from.equals(to)) return get(by, id);
        if (idea.get("pending_stage") != null && !v.manage())
            throw new OoaException("CR.CONFLICT", "This idea waits for approval to " + nameOf(stages.find(String.valueOf(idea.get("pending_stage"))), String.valueOf(idea.get("pending_stage"))),
                "The approvers decide it in the Task inbox.");
        Map<String, Object> stage = stages.find(from);
        Map<String, Object> move = stages.moveOf(from, to);
        String action = move == null ? null : String.valueOf(move.get("action"));
        if (action == null && to.equals(idea.get("hold_from"))) action = "resume";
        boolean mine = by.username().equals(idea.get("submitted_by"));
        if (action == null) {
            if (!v.manage()) throw new OoaException("CR.FORBIDDEN", "The workflow does not move ideas from " + nameOf(stage, from) + " to " + target.get("name"),
                "Pick one of the moves offered for this stage; the Workflow settings list them.");
            action = "move";
        }
        boolean allowed = mayAct(v, idea, stage) || (action.equals("withdraw") && mine && "open".equals(stages.kindOf(from)));
        if (!allowed) throw new OoaException("CR.FORBIDDEN", "You may not move ideas out of " + nameOf(stage, from),
            "The idea is with " + (idea.get("assignee") == null ? "the automation team" : idea.get("assignee")) + "; ask them, or ask to have it reassigned to you.");
        String why = reason == null ? null : reason.trim().length() > 1000 ? reason.trim().substring(0, 1000) : reason.trim();
        if (IdeaStages.NEED_REASON.contains(action) && (why == null || why.isEmpty()))
            throw new OoaException("CR.BAD_INPUT", "Give a reason to " + ACTION_WORDS.getOrDefault(action, action).toLowerCase(Locale.ROOT) + " the idea",
                "The reason is kept in the idea's history and told to the people involved.");
        if (action.equals("forward")) {
            if (v.separation() && !v.manage()) {
                if ("approved".equals(target.get("kind")) && mine) throw new OoaException("CR.FORBIDDEN", "You cannot approve your own idea", "Someone else in the automation team approves it.");
            }
            String unmet = unmetCheck(idea, stage, v);
            if (unmet != null) throw new OoaException("CR.BAD_INPUT", "Before it leaves " + nameOf(stage, from) + ", " + unmet, "Complete it on the idea's page, then move it on.");
            if (Boolean.TRUE.equals(target.get("approval")) && on("approvals")) {
                Map<String, Object> st = new LinkedHashMap<>(target);
                if ("owner".equals(st.get("approvers"))) st.put("approvers", idea.get("owner") == null ? "role:admin" : "user:" + idea.get("owner"));
                approvals.cancel((String) idea.get("approval_task"));
                String task = approvals.request(by, idea, st, why);
                db.update("UPDATE ideas SET pending_stage = ?, approval_task = ?, approval_state = 'pending', approval_by = NULL, approval_at = NULL, approval_comment = NULL, updated = ?, updated_by = ? WHERE id = ?",
                    to, task, now(), by.username(), id);
                ctx.audit(by.username(), "idea.approval_request", "idea", id, Map.of("title", idea.get("title"), "to_status", to, "task", task), "ok", ip);
                return get(by, id);
            }
        }
        approvals.cancel((String) idea.get("approval_task"));
        transition(by.username(), idea, from, to, action, why, ip);
        return get(by, id);
    }

    /** Moves the idea (after every check): its stage, since when, its assignee, the hold, the plan; history, audit, the bell. */
    void transition(String by, Map<String, Object> idea, String from, String to, String action, String why, String ip) {
        String id = String.valueOf(idea.get("id"));
        Map<String, Object> target = stages.find(to);
        String assignee = assigneeFor(target, idea);
        String holdFrom = action.equals("hold") ? from : null;
        Map<String, Map<String, Object>> plan = IdeaPlan.parse(idea.get("plan"));
        if (target != null && "approved".equals(target.get("kind")) && action.equals("forward")) plan = IdeaPlan.fill(plan, stages.list(), to, IdeaPlan.today());
        db.update("UPDATE ideas SET status = ?, stage_entered = ?, assignee = ?, hold_from = ?, plan = ?, pending_stage = NULL, approval_task = NULL, "
            + "approval_state = CASE WHEN approval_state = 'pending' THEN NULL ELSE approval_state END, updated = ?, updated_by = ? WHERE id = ?",
            to, now(), assignee, holdFrom, IdeaPlan.write(plan), now(), by, id);
        String words = ACTION_WORDS.getOrDefault(action, "Moved");
        history.record(id, from, to, by, why == null || why.isEmpty() ? words : why, action);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("title", idea.get("title"));
        detail.put("status", to);
        detail.put("from_status", from);
        detail.put("action", action);
        if (why != null && !why.isEmpty()) detail.put("reason", why);
        ctx.audit(by, "idea.update", "idea", id, detail, "ok", ip);
        // the bell: the new assignee, and the submitter when their idea is sent back, rejected, goes live or is closed
        String toName = nameOf(target, to);
        List<String> people = new ArrayList<>();
        if (assignee != null) people.add(assignee);
        if (List.of("back", "reject", "reopen", "decommission", "move").contains(action) || "live".equals(stages.kindOf(to)))
            people.add("user:" + idea.get("submitted_by"));
        tell(people, by, by + ": " + words.toLowerCase(Locale.ROOT) + " to " + toName, idea, why);
    }

    /** An approver decided (IdeaApprovals): approved, the idea moves; rejected, it stays. The decision is kept on the idea. */
    void decided(String ideaId, String to, boolean approved, User approver, String comment, String ip) {
        Map<String, Object> idea = db.one("SELECT " + COLS + " FROM ideas WHERE id = ?", ideaId);
        if (idea == null || !to.equals(idea.get("pending_stage"))) return;   // deleted, or moved elsewhere since
        String from = String.valueOf(idea.get("status"));
        String c = comment == null || comment.isBlank() ? null : comment.length() > 1000 ? comment.substring(0, 1000) : comment.trim();
        String name = nameOf(stages.find(to), to);
        db.update("UPDATE ideas SET pending_stage = NULL, approval_task = NULL, approval_state = ?, approval_by = ?, approval_at = ?, approval_comment = ?, updated = ?, updated_by = ? WHERE id = ?",
            approved ? "approved" : "rejected", approver.username(), now(), c, now(), approver.username(), ideaId);
        if (approved) transition(approver.username(), idea, from, to, "forward", "Approved for " + name + (c == null ? "" : ": " + c), ip);
        else {
            history.record(ideaId, from, from, approver.username(), "Not approved for " + name + (c == null ? "" : ": " + c), "reject");
            tell(List.of("user:" + idea.get("submitted_by"), idea.get("assignee") == null ? "" : String.valueOf(idea.get("assignee"))), approver.username(),
                approver.username() + " did not approve the move to " + name, idea, c);
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("title", idea.get("title"));
        detail.put("to_status", to);
        detail.put("decision", approved ? "approved" : "rejected");
        ctx.audit(approver.username(), "idea.approval_decided", "idea", ideaId, detail, "ok", ip);
    }

    /** Gives the idea to someone else in its stage (W3/W4): a person, a team or a role. */
    public Map<String, Object> reassign(User by, String id, String to, String reason, String ip) {
        View v = view(by);
        Map<String, Object> idea = seen(by, id, v);
        Map<String, Object> stage = stages.find(String.valueOf(idea.get("status")));
        if (!mayAct(v, idea, stage) && !v.assess())
            throw new OoaException("CR.FORBIDDEN", "You may not reassign this idea", "The person it is with, the automation team or a manager can reassign it.");
        String who = to == null ? "" : to.trim();
        if (!who.isEmpty()) {
            who = IdeaStages.principals(who);
            if (who.contains(",")) throw new OoaException("CR.BAD_INPUT", "Give the idea to one person, team or role", "Pick one from the list.");
            if (who.startsWith("user:") && ctx.activeUser(who.substring(5)) == null)
                throw new OoaException("CR.BAD_INPUT", "There is no active user " + who.substring(5), "Pick the person from the list.");
        }
        String was = idea.get("assignee") == null ? "nobody" : String.valueOf(idea.get("assignee"));
        db.update("UPDATE ideas SET assignee = ?, updated = ?, updated_by = ? WHERE id = ?", who.isEmpty() ? null : who, now(), by.username(), id);
        String why = reason == null || reason.isBlank() ? "" : ": " + reason.trim();
        String status = String.valueOf(idea.get("status"));
        history.record(id, status, status, by.username(), "Reassigned from " + was + " to " + (who.isEmpty() ? "nobody (the stage's team)" : who) + why, "reassign");
        ctx.audit(by.username(), "idea.reassign", "idea", id, Map.of("title", idea.get("title"), "from", was, "to", who.isEmpty() ? "" : who), "ok", ip);
        if (!who.isEmpty()) tell(List.of(who), by.username(), by.username() + " gave you an idea in " + nameOf(stage, status), idea, reason);
        return detail(by, id);
    }

    /** Why the person may not record a test round on the idea now, or null when they may (W6, R4). */
    @SuppressWarnings("unchecked")
    String mayTest(View v, Map<String, Object> idea) {
        Map<String, Object> stage = v.stageByKey().get(String.valueOf(idea.get("status")));
        if (stage == null || !"testing".equals(stage.get("kind"))) return "Test rounds are recorded while the idea is in a testing stage, such as SIT or UAT";
        boolean signOff = ((List<Object>) stage.getOrDefault("checks", List.of())).contains("signed_off");
        if (signOff) {
            String me = v.by().username(), owner = (String) idea.get("owner");
            if (me.equals(idea.get("builder")) && v.separation()) return "The person who built it cannot sign it off";
            if (owner != null && !owner.isBlank() ? !owner.equals(me) && !v.manage() && !mayAct(v, idea, stage) : !mayAct(v, idea, stage))
                return "The business owner signs it off";
            return null;
        }
        return mayAct(v, idea, stage) ? null : "You may not test ideas in " + stage.get("name");
    }

    /** Records a test round in the idea's testing stage. */
    public Map<String, Object> recordTest(User by, String id, Map<String, Object> body, String ip) {
        View v = view(by);
        Map<String, Object> idea = seen(by, id, v);
        String why = mayTest(v, idea);
        if (why != null) throw new OoaException("CR.FORBIDDEN", why, "The idea's assignee or the testers of the stage record the rounds.");
        String status = String.valueOf(idea.get("status"));
        Map<String, Object> t = tests.add(id, status, by.username(), body);
        String words = "Round " + t.get("round_no") + " " + t.get("result") + (body.get("notes") == null || String.valueOf(body.get("notes")).isBlank() ? "" : ": " + body.get("notes"));
        history.record(id, status, status, by.username(), words, "test");
        ctx.audit(by.username(), "idea.test", "idea", id, Map.of("title", idea.get("title"), "stage", status, "result", t.get("result")), "ok", ip);
        tell(List.of(idea.get("builder") == null ? "" : "user:" + idea.get("builder"), idea.get("assignee") == null ? "" : String.valueOf(idea.get("assignee"))),
            by.username(), by.username() + " recorded a test round in " + nameOf(stages.find(status), status), idea, words);
        return detail(by, id);
    }

    /** Changes the planned stage dates (W8), with a reason when a date already planned changes. */
    public Map<String, Object> plan(User by, String id, Map<String, Object> body, String ip) {
        View v = view(by);
        Map<String, Object> idea = seen(by, id, v);
        if (!v.manage() && !mayAct(v, idea, stages.find(String.valueOf(idea.get("status")))))
            throw new OoaException("CR.FORBIDDEN", "You may not change this idea's planned dates", "The person it is with or a manager changes them.");
        Map<String, Map<String, Object>> have = IdeaPlan.parse(idea.get("plan"));
        Map<String, Map<String, Object>> next = IdeaPlan.merge(have, body.get("plan"), v.stageByKey().keySet());
        List<String> changed = new ArrayList<>();
        for (String k : v.stageByKey().keySet()) {
            Map<String, Object> a = have.get(k), b = next.get(k);
            if (!Objects.equals(a, b)) changed.add(nameOf(v.stageByKey().get(k), k) + " " + (b == null ? "cleared" : b.getOrDefault("start", "") + " to " + b.getOrDefault("end", "")));
        }
        if (changed.isEmpty()) return detail(by, id);
        boolean hadDates = !have.isEmpty();
        String reason = body.get("reason") == null ? "" : String.valueOf(body.get("reason")).trim();
        if (hadDates && reason.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Give a reason for changing the planned dates", "The reason is kept in the idea's history.");
        db.update("UPDATE ideas SET plan = ?, updated = ?, updated_by = ? WHERE id = ?", IdeaPlan.write(next), now(), by.username(), id);
        String status = String.valueOf(idea.get("status"));
        history.record(id, status, status, by.username(), "Planned dates: " + String.join("; ", changed) + (reason.isEmpty() ? "" : ". Why: " + reason), "plan");
        ctx.audit(by.username(), "idea.plan", "idea", id, Map.of("title", idea.get("title"), "changed", changed), "ok", ip);
        return detail(by, id);
    }

    /** Adds the person's vote, or takes it back. */
    public Map<String, Object> vote(User by, String id) {
        requireView(by);
        View v = view(by);
        Map<String, Object> r = seen(by, id, v);
        Set<String> vs = voters(r.get("voters"));
        if (!vs.remove(by.username())) vs.add(by.username());
        String joined = String.join(",", vs);
        if (joined.length() > 20000) throw new OoaException("CR.BAD_INPUT", "This idea has too many votes to count more", "The votes so far are kept.");
        db.update("UPDATE ideas SET voters = ? WHERE id = ?", joined, id);
        return get(by, id);
    }

    public void delete(User by, String id, String ip) {
        Map<String, Object> r = db.one("SELECT title, status, submitted_by, approval_task FROM ideas WHERE id = ?", id);
        if (r == null) throw notFound("Idea " + id);
        if (!ctx.can(by, "ideas.manage") && !(by.username().equals(r.get("submitted_by")) && stages.first().equals(r.get("status"))))
            throw new OoaException("CR.FORBIDDEN", "You may delete your own ideas while they are in the first stage", "Ask the automation team to remove it, or withdraw it.");
        approvals.cancel((String) r.get("approval_task"));
        files.deleteAll(id);
        tests.deleteAll(id);
        db.update("DELETE FROM idea_comments WHERE idea_id = ?", id);
        db.update("DELETE FROM idea_history WHERE idea_id = ?", id);
        db.update("DELETE FROM ideas WHERE id = ?", id);
        ctx.audit(by.username(), "idea.delete", "idea", id, Map.of("title", r.get("title")), "ok", ip);
    }

    // ---------- comments and files (C7) ----------

    public Map<String, Object> comment(User by, String id, Map<String, Object> b, String ip) {
        if (!on("comments")) throw new OoaException("CR.BAD_INPUT", "Comments on ideas are switched off", "An administrator can switch them on in the Ideas settings.");
        requireView(by);
        Map<String, Object> r = comments.add(by, seen(by, id, view(by)), b.get("text") == null ? null : String.valueOf(b.get("text")), ip);
        Map<String, Object> out = detail(by, id);
        out.put("mentioned", r.get("mentioned"));
        return out;
    }

    private void mayChangeFiles(User by, Map<String, Object> idea) {
        if (!on("attachments")) throw new OoaException("CR.BAD_INPUT", "Files on ideas are switched off", "An administrator can switch them on in the Ideas settings.");
        View v = view(by);
        boolean mine = by.username().equals(idea.get("submitted_by")) && stages.first().equals(idea.get("status"));
        if (!mine && !v.manage() && !mayAct(v, idea, stages.find(String.valueOf(idea.get("status")))))
            throw new OoaException("CR.FORBIDDEN", "You may add files to your own ideas while they are in the first stage, or to ideas you work on", "Add a link in a comment, or ask the automation team.");
    }

    public Map<String, Object> addFile(User by, String id, String name, String type, byte[] content, String ip) {
        requireView(by);
        mayChangeFiles(by, seen(by, id, view(by)));
        files.add(by, id, name, type, content, ip);
        return detail(by, id);
    }

    public Map<String, Object> deleteFile(User by, String id, String fileId, String ip) {
        requireView(by);
        seen(by, id, view(by));
        files.delete(by, id, fileId, ip);
        return detail(by, id);
    }

    /** A file's row and content, for someone who may see the idea. */
    public Map<String, Object> fileRow(User by, String id, String fileId) {
        requireView(by);
        seen(by, id, view(by));
        return files.row(id, fileId);
    }

    // ---------- start building (C10) ----------

    public Map<String, Object> startBuilding(User by, String id, String ip) {
        ctx.require(by, "ideas.manage", "start building automation ideas");
        if (!on("start_building")) throw new OoaException("CR.BAD_INPUT", "Start building is switched off", "An administrator can switch it on in the Ideas settings.");
        Map<String, Object> idea = raw(id);
        String path = builder.build(by, idea, ip);
        db.update("UPDATE ideas SET bot_path = ?, builder = COALESCE(builder, ?), updated = ?, updated_by = ? WHERE id = ?", path, by.username(), now(), by.username(), id);
        ctx.audit(by.username(), "idea.start_building", "idea", id, Map.of("title", idea.get("title"), "bot_path", path), "ok", ip);
        // into the building stage when the workflow moves there from where the idea is
        idea = raw(id);
        String building = stages.firstOfKind("building");
        String from = String.valueOf(idea.get("status"));
        String kind = stages.kindOf(from);
        if (building != null && (kind.equals("open") || kind.equals("approved")) && !building.equals(from))
            transition(by.username(), idea, from, building, "forward", "Started building: " + path, ip);
        return detail(by, id);
    }

    // ---------- duplicates (C12) ----------

    static Set<String> words(String s) {
        Set<String> w = new HashSet<>();
        for (String t : s.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) if (t.length() > 2) w.add(t);
        return w;
    }

    /** Ideas whose titles share most of their words with this one (to warn about a duplicate before suggesting it). */
    public Map<String, Object> similar(User by, String title) {
        View v = view(by);
        Set<String> mine = words(title == null ? "" : title);
        List<Map<String, Object>> out = new ArrayList<>();
        if (mine.isEmpty()) return Map.of("ideas", out);
        for (Map<String, Object> r : db.query("SELECT id, title, status, submitted_by, owner, builder, assignee FROM ideas")) {
            if (!sees(v, r)) continue;
            Set<String> theirs = words(String.valueOf(r.get("title")));
            if (theirs.isEmpty()) continue;
            Set<String> both = new HashSet<>(mine);
            both.retainAll(theirs);
            Set<String> any = new HashSet<>(mine);
            any.addAll(theirs);
            double sim = (double) both.size() / any.size();
            if (sim >= 0.5 || (both.size() >= 3 && sim >= 0.34)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", r.get("id")); m.put("title", r.get("title")); m.put("status", r.get("status")); m.put("submitted_by", r.get("submitted_by"));
                m.put("similarity", Math.round(sim * 100));
                out.add(m);
            }
        }
        out.sort((a, b) -> Long.compare((Long) b.get("similarity"), (Long) a.get("similarity")));
        return Map.of("ideas", out.size() > 5 ? out.subList(0, 5) : out);
    }

    // ---------- report (C13, C15, U5) ----------

    /**
     * Ideas by stage (count, hours a year, money a year, average days spent there, planned against actual), how often
     * ideas were sent back from each stage, test pass rates, and for live ideas the hours expected a month against those saved.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> report(User by) {
        Map<String, Object> l = list(by);
        List<Map<String, Object>> ideas = (List<Map<String, Object>>) l.get("ideas");
        Set<String> visible = new HashSet<>();
        for (Map<String, Object> i : ideas) visible.add(String.valueOf(i.get("id")));
        // days spent in each stage, from the history (moves only)
        Map<String, List<Long>> spent = new HashMap<>();
        Map<String, Long> sentBack = new HashMap<>();
        Map<String, Instant> cameIn = new HashMap<>();
        for (Map<String, Object> h : db.query("SELECT idea_id, from_stage, to_stage, moved_at, action FROM idea_history ORDER BY idea_id, moved_at, id")) {
            String idea = String.valueOf(h.get("idea_id"));
            if (!visible.contains(idea)) continue;
            String f = (String) h.get("from_stage"), t = (String) h.get("to_stage");
            if (f != null && f.equals(t)) continue;
            Instant at = IdeaPlan.instant(h.get("moved_at"));
            if (f != null && at != null && cameIn.containsKey(idea + "/" + f))
                spent.computeIfAbsent(f, k -> new ArrayList<>()).add(Duration.between(cameIn.get(idea + "/" + f), at).toDays());
            if ("back".equals(h.get("action")) && f != null) sentBack.merge(f, 1L, Long::sum);
            if (t != null && at != null) cameIn.put(idea + "/" + t, at);
        }
        Map<String, long[]> testCounts = new HashMap<>();
        for (Map<String, Object> t : db.query("SELECT idea_id, stage, result FROM idea_tests")) {
            if (!visible.contains(String.valueOf(t.get("idea_id")))) continue;
            long[] c = testCounts.computeIfAbsent(String.valueOf(t.get("stage")), k -> new long[2]);
            c[0]++;
            if ("passed".equals(t.get("result"))) c[1]++;
        }
        List<Map<String, Object>> byStage = new ArrayList<>();
        for (Map<String, Object> s : stages.list()) {
            String key = String.valueOf(s.get("key"));
            long n = 0, hours = 0, money = 0, late = 0;
            for (Map<String, Object> i : ideas) if (key.equals(i.get("status"))) {
                n++;
                hours += ((Number) i.get("hours_year")).longValue();
                if (i.get("value_year") instanceof Number v) money += v.longValue();
                if (i.get("overdue") instanceof Number o && o.longValue() > 0) late++;
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("key", key); r.put("name", s.get("name")); r.put("kind", s.get("kind")); r.put("colour", s.get("colour"));
            r.put("count", n); r.put("hours_year", hours); r.put("value_year", money); r.put("late", late);
            List<Long> d = spent.getOrDefault(key, List.of());
            r.put("average_days", d.isEmpty() ? null : Math.round(d.stream().mapToLong(Long::longValue).average().orElse(0) * 10) / 10.0);
            r.put("limit_days", s.get("limit_days"));
            r.put("sent_back", sentBack.getOrDefault(key, 0L));
            long[] tc = testCounts.get(key);
            r.put("test_rounds", tc == null ? 0 : tc[0]);
            r.put("test_pass_percent", tc == null || tc[0] == 0 ? null : Math.round(tc[1] * 100.0 / tc[0]));
            byStage.add(r);
        }
        List<Map<String, Object>> live = new ArrayList<>();
        double expected = 0, saved = 0;
        for (Map<String, Object> i : ideas) {
            if (!"live".equals(i.get("stage_kind"))) continue;
            Map<String, Object> r = new LinkedHashMap<>();
            for (String k : List.of("id", "title", "department", "bot_path", "expected_hours_month", "hours_saved_30_days", "runs_30_days", "below_expected")) r.put(k, i.get(k));
            live.add(r);
            if (i.get("expected_hours_month") instanceof Number n) expected += n.doubleValue();
            if (i.get("hours_saved_30_days") instanceof Number n) saved += n.doubleValue();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("stages", byStage);
        out.put("live", live);
        out.put("expected_hours_month", Math.round(expected * 10) / 10.0);
        out.put("saved_hours_30_days", Math.round(saved * 10) / 10.0);
        out.put("currency", l.get("currency"));
        out.put("flag_below_percent", l.get("flag_below_percent"));
        return out;
    }
}
