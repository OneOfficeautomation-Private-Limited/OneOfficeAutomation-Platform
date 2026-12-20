package com.oneofficeautomation.modules.coe;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.time.Duration;
import java.time.LocalDate;
import java.util.*;

import static com.oneofficeautomation.controlroom.module.ModuleContext.*;

/**
 * Automation ideas (gap G65; upgraded 20 Dec 2026, C1-C18): anyone signed in with Suggest ideas
 * suggests a process to automate, and anyone votes and comments; the automation team (permission ideas.manage) assesses
 * each one, moves it through the pipeline and starts building it.
 * <ul>
 * <li>Stages: a list in Settings (IdeaStages), by default today's seven (submitted ... on hold). The person who suggested
 * an idea may change and delete it while it is in the first stage; after that only the team can. A stage may ask for an
 * approval first (IdeaApprovals); every move is kept in the idea's history (IdeaHistory).</li>
 * <li>Score (0-100), worked out, never typed, by the scoring rules in Settings (IdeaScoring), whose default is the
 * formula used before: half how automatable it is (rules, structured inputs, stability, each 1-5), three tenths the
 * benefit (hours saved a year, on a log scale that reaches 100 at 10,000 hours) and a fifth how easy it is to build.
 * Without a mark for every "automatable" question there is no score. Each idea carries the explanation.</li>
 * <li>Estimated savings: cases a month times minutes each, as hours a year and, with the cost of an hour (the idea's
 * own, its department's, the Ideas default or Settings' hourly cost: IdeaValue), as money a year in the currency
 * chosen. Once an agent is linked, its successful runs over the last 30 days give the hours actually saved, so estimate
 * and result sit side by side, and a live idea far below its estimate is flagged.</li>
 * </ul>
 */
public final class Ideas {
    /** Today's seven statuses: the default stages (kept for callers that list them). */
    static final List<String> STATUSES = List.of("submitted", "assessing", "approved", "building", "live", "rejected", "on_hold");
    static final Map<String, Integer> EASE = Map.of("low", 100, "medium", 60, "high", 25);
    /** Idea fields that are also marks a scoring question may use (by its key). */
    static final List<String> MARK_FIELDS = List.of("compliance_risk", "customer_impact");
    static final String COLS = "id, title, description, department, process_owner, status, volume_month, minutes_each, hourly_cost, complexity, "
        + "rules_score, structured_score, stable_score, bot_path, notes, voters, submitted_by, submitted, updated, updated_by, "
        + "owner, builder, target_date, money_year, error_rate, compliance_risk, customer_impact, marks, inputs, "
        + "pending_stage, approval_task, approval_state, approval_by, approval_at, approval_comment";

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
        config.part("features", IdeaFeatures.defaults(), IdeaFeatures::check);
        this.transfer = new IdeaTransfer(ctx, this);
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

    /** Settings read once for a listing. */
    record View(Map<String, Object> rules, String currency, int flagPercent, String firstStage, Map<String, String> kinds) { }

    View view() {
        Map<String, String> kinds = new HashMap<>();
        for (Map<String, Object> s : stages.list()) kinds.put(String.valueOf(s.get("key")), String.valueOf(s.get("kind")));
        return new View(scoring.rules(), value.currency(), value.flagBelowPercent(), stages.first(), kinds);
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

    private Map<String, Object> row(User by, Map<String, Object> r, View v) {
        Map<String, Object> m = new LinkedHashMap<>(r);
        Set<String> vs = voters(r.get("voters"));
        m.remove("voters");
        m.put("votes", vs.size());
        m.put("voted", vs.contains(by.username()));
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
        m.put("stage_kind", v.kinds().getOrDefault(String.valueOf(r.get("status")), "open"));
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
        boolean mine = by.username().equals(r.get("submitted_by"));
        m.put("mine", mine);
        m.put("can_edit", ctx.can(by, "ideas.manage") || (mine && v.firstStage().equals(r.get("status"))));
        return m;
    }

    /** The list with what the page needs to show and edit it (stages, scoring, departments, features, the person's views). */
    public Map<String, Object> list(User by) {
        View v = view();
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Long> commentCounts = new HashMap<>(), fileCounts = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT idea_id, COUNT(*) AS n FROM idea_comments GROUP BY idea_id")) commentCounts.put(String.valueOf(r.get("idea_id")), ((Number) r.get("n")).longValue());
        for (Map<String, Object> r : db.query("SELECT idea_id, COUNT(*) AS n FROM idea_files GROUP BY idea_id")) fileCounts.put(String.valueOf(r.get("idea_id")), ((Number) r.get("n")).longValue());
        for (Map<String, Object> r : db.query("SELECT " + COLS + " FROM ideas ORDER BY submitted DESC")) {
            Map<String, Object> m = row(by, r, v);
            m.put("comments", commentCounts.getOrDefault(String.valueOf(r.get("id")), 0L));
            m.put("files", fileCounts.getOrDefault(String.valueOf(r.get("id")), 0L));
            out.add(m);
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("ideas", out);
        res.put("can_manage", ctx.can(by, "ideas.manage"));
        res.put("can_configure", ctx.can(by, "ideas.configure"));
        res.put("can_suggest", ctx.can(by, "ideas.suggest") || ctx.can(by, "ideas.manage"));
        res.put("can_build", ctx.can(by, "ideas.manage") && ctx.can(by, "repo.checkin"));
        List<String> keys = new ArrayList<>();
        List<Map<String, Object>> st = new ArrayList<>();
        for (Map<String, Object> s : stages.list()) {
            keys.add(String.valueOf(s.get("key")));
            Map<String, Object> copy = new LinkedHashMap<>(s);
            copy.put("may_move", stages.mayMoveInto(by, s));
            st.add(copy);
        }
        res.put("statuses", keys);
        res.put("stages", st);
        res.put("scoring", v.rules());
        res.put("departments", value.departments());
        res.put("currency", v.currency());
        res.put("features", config.map("features"));
        res.put("files", config.map("files"));
        res.put("flag_below_percent", v.flagPercent());
        res.put("me", by.username());
        res.putAll(views.mine(by));
        return res;
    }

    private Map<String, Object> raw(String id) {
        Map<String, Object> r = db.one("SELECT " + COLS + " FROM ideas WHERE id = ?", id);
        if (r == null) throw notFound("Idea " + id);
        return r;
    }

    public Map<String, Object> get(User by, String id) { return row(by, raw(id), view()); }

    /** One idea with its comments, files and stage history (the read view). */
    public Map<String, Object> detail(User by, String id) {
        Map<String, Object> m = get(by, id);
        m.put("comment_list", comments.list(id));
        m.put("file_list", files.list(id));
        m.put("history", history.list(id));
        return m;
    }

    private static String text(Map<String, Object> b, String k, int max, boolean required) {
        Object o = b.get(k);
        String s = o == null ? "" : String.valueOf(o).trim();
        if (required && s.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Give the idea a " + k.replace('_', ' '));
        if (s.length() > max) throw new OoaException("CR.BAD_INPUT", "The " + k.replace('_', ' ') + " is up to " + max + " characters");
        return s.isEmpty() ? null : s;
    }

    private static Integer whole(Map<String, Object> b, String k, int min, int max) {
        Object o = b.get(k);
        if (o == null || String.valueOf(o).isBlank()) return null;
        long v;
        try { v = o instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(o).trim()); }
        catch (NumberFormatException e) { throw new OoaException("CR.BAD_INPUT", k.replace('_', ' ') + " is a whole number"); }
        if (v < min || v > max) throw new OoaException("CR.BAD_INPUT", k.replace('_', ' ') + " is between " + min + " and " + max);
        return (int) v;
    }

    private static Long bigWhole(Map<String, Object> b, String k, long max) {
        Object o = b.get(k);
        if (o == null || String.valueOf(o).isBlank()) return null;
        long v;
        try { v = o instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(o).trim()); }
        catch (NumberFormatException e) { throw new OoaException("CR.BAD_INPUT", k.replace('_', ' ') + " is a whole number"); }
        if (v < 0 || v > max) throw new OoaException("CR.BAD_INPUT", k.replace('_', ' ') + " is between 0 and " + max);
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
     * Suggests an idea (Suggest ideas), or changes one: the team any field; the person who suggested it, the process and
     * value fields while it is in the first stage. A changed stage goes through {@link #move} (who may, approvals, history).
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> save(User by, String id, Map<String, Object> body, String ip) {
        Map<String, Object> b = new LinkedHashMap<>(body);
        boolean manage = ctx.can(by, "ideas.manage");
        Map<String, Object> old = id == null ? null : db.one("SELECT " + COLS + " FROM ideas WHERE id = ?", id);
        if (id != null && old == null) throw notFound("Idea " + id);
        String first = stages.first();
        if (old == null && !manage && !ctx.can(by, "ideas.suggest"))
            throw new OoaException("CR.FORBIDDEN", "You may not suggest automation ideas", "Ask an administrator for the permission Suggest automation ideas.");
        if (old != null && !manage && !(by.username().equals(old.get("submitted_by")) && first.equals(old.get("status"))))
            throw new OoaException("CR.FORBIDDEN", "You may change your own ideas while they are in the first stage; after that the automation team changes them", "Ask the automation team to change it.");
        String title = text(b, "title", 200, true), description = text(b, "description", 4000, false), department = text(b, "department", 120, false),
            owner = text(b, "process_owner", 120, false), inputs = text(b, "inputs", 1000, false);
        Integer vol = whole(b, "volume_month", 0, 10_000_000), min = whole(b, "minutes_each", 0, 100_000);
        // C11: benefits besides hours (anyone who may edit the idea)
        Long moneyYear = bigWhole(b, "money_year", 1_000_000_000_000L);
        Integer errorRate = whole(b, "error_rate", 0, 100), compliance = whole(b, "compliance_risk", 1, 5), customer = whole(b, "customer_impact", 1, 5);
        // what only the team sets: kept as it was when someone else saves
        Integer cost = num(was(old, "hourly_cost")), rules = num(was(old, "rules_score")), structured = num(was(old, "structured_score")), stable = num(was(old, "stable_score"));
        String complexity = (String) was(old, "complexity"), path = (String) was(old, "bot_path"), notes = (String) was(old, "notes"),
            ownerPerson = (String) was(old, "owner"), builderPerson = (String) was(old, "builder"), target = (String) was(old, "target_date"),
            marksJson = (String) was(old, "marks");
        if (manage) {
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
                if (!known.contains(e.getKey())) throw new OoaException("CR.BAD_INPUT", "There is no scoring question " + e.getKey());
                Integer mk = whole(Map.of("mark", e.getValue() == null ? "" : e.getValue()), "mark", 1, 5);
                if (mk != null) other.put(e.getKey(), mk);
            }
            marksJson = other.isEmpty() ? null : JsonLite.write(other);
            complexity = text(b, "complexity", 10, false);
            if (complexity != null && !scoring.hasLevel(complexity)) throw new OoaException("CR.BAD_INPUT", "The complexity is one of the levels in the Ideas settings");
            String wasPath = path;
            path = text(b, "bot_path", 400, false);
            // RU-081: the agent built must be one in the repository; a link kept as it was is not checked again (its agent may since be deleted).
            if (path != null && !path.equals(wasPath) && db.one("SELECT path FROM bots WHERE path = ? AND deleted_at IS NULL", path) == null)
                throw new OoaException("CR.BAD_INPUT", "There is no agent " + path + " in the repository", "Pick the agent built from the list.");
            notes = text(b, "notes", 4000, false);
            // C8: delivery
            ownerPerson = person(b, "owner");
            builderPerson = person(b, "builder");
            target = text(b, "target_date", 10, false);
            if (target != null) {
                try { LocalDate.parse(target); } catch (RuntimeException e) { throw new OoaException("CR.BAD_INPUT", "The target date is a date such as 2027-03-31"); }
            }
        }
        String iid = id == null ? id("idea") : id;
        if (id == null) db.update("INSERT INTO ideas (id, title, description, department, process_owner, status, volume_month, minutes_each, hourly_cost, complexity, "
                + "rules_score, structured_score, stable_score, bot_path, notes, voters, submitted_by, submitted, updated, updated_by, owner, builder, target_date, "
                + "money_year, error_rate, compliance_risk, customer_impact, marks, inputs) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            iid, title, description, department, owner, first, vol, min, cost, complexity, rules, structured, stable, path, notes, "", by.username(), now(), now(), by.username(),
            ownerPerson, builderPerson, target, moneyYear, errorRate, compliance, customer, marksJson, inputs);
        else db.update("UPDATE ideas SET title = ?, description = ?, department = ?, process_owner = ?, volume_month = ?, minutes_each = ?, hourly_cost = ?, "
                + "complexity = ?, rules_score = ?, structured_score = ?, stable_score = ?, bot_path = ?, notes = ?, updated = ?, updated_by = ?, owner = ?, builder = ?, "
                + "target_date = ?, money_year = ?, error_rate = ?, compliance_risk = ?, customer_impact = ?, marks = ?, inputs = ? WHERE id = ?",
            title, description, department, owner, vol, min, cost, complexity, rules, structured, stable, path, notes, now(), by.username(), ownerPerson, builderPerson,
            target, moneyYear, errorRate, compliance, customer, marksJson, inputs, iid);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("title", title);
        detail.put("status", id == null ? first : old.get("status"));
        ctx.audit(by.username(), id == null ? "idea.create" : "idea.update", "idea", iid, detail, "ok", ip);
        if (id == null) history.record(iid, null, first, by.username(), "Suggested");
        // a new stage: as a move (who may, approval, history)
        if (manage && b.get("status") != null && !String.valueOf(b.get("status")).isBlank()) {
            String to = String.valueOf(b.get("status"));
            if (!to.equals(id == null ? first : old.get("status"))) move(by, iid, to, b.get("reason") == null ? null : String.valueOf(b.get("reason")), ip);
        }
        return get(by, iid);
    }

    /**
     * Moves an idea to a stage (the form, the board): only people who assess ideas and whom the stage allows; a stage
     * with an approval opens an approval task instead, and the idea waits. Every move is in the history and the audit.
     */
    public Map<String, Object> move(User by, String id, String to, String reason, String ip) {
        Map<String, Object> idea = raw(id);
        Map<String, Object> stage = stages.find(to);
        if (stage == null) {
            List<String> keys = new ArrayList<>();
            for (Map<String, Object> s : stages.list()) keys.add(String.valueOf(s.get("key")));
            throw new OoaException("CR.BAD_INPUT", "The stage is one of " + String.join(", ", keys));
        }
        if (!stages.mayMoveInto(by, stage))
            throw new OoaException("CR.FORBIDDEN", "You may not move ideas to " + stage.get("name"), "The Ideas settings name who may move ideas into each stage.");
        String from = String.valueOf(idea.get("status"));
        if (from.equals(to) && idea.get("pending_stage") == null) return get(by, id);
        String why = reason == null ? null : reason.length() > 1000 ? reason.substring(0, 1000) : reason.trim();
        if (Boolean.TRUE.equals(stage.get("approval")) && on("approvals") && !from.equals(to)) {
            if (to.equals(idea.get("pending_stage"))) throw new OoaException("CR.CONFLICT", "This idea already waits for approval to " + stage.get("name"), "The approvers decide it in the Task inbox.");
            approvals.cancel((String) idea.get("approval_task"));
            String task = approvals.request(by, idea, stage, why);
            db.update("UPDATE ideas SET pending_stage = ?, approval_task = ?, approval_state = 'pending', approval_by = NULL, approval_at = NULL, approval_comment = NULL, updated = ?, updated_by = ? WHERE id = ?",
                to, task, now(), by.username(), id);
            ctx.audit(by.username(), "idea.approval_request", "idea", id, Map.of("title", idea.get("title"), "to_status", to, "task", task), "ok", ip);
            return get(by, id);
        }
        approvals.cancel((String) idea.get("approval_task"));
        db.update("UPDATE ideas SET status = ?, pending_stage = NULL, approval_task = NULL, approval_state = CASE WHEN approval_state = 'pending' THEN NULL ELSE approval_state END, "
            + "updated = ?, updated_by = ? WHERE id = ?", to, now(), by.username(), id);
        if (!from.equals(to)) history.record(id, from, to, by.username(), why);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("title", idea.get("title"));
        detail.put("status", to);
        detail.put("from_status", from);
        if (why != null && !why.isEmpty()) detail.put("reason", why);
        ctx.audit(by.username(), "idea.update", "idea", id, detail, "ok", ip);
        return get(by, id);
    }

    /** An approver decided (IdeaApprovals): approved, the idea moves; rejected, it stays. The decision is kept on the idea. */
    void decided(String ideaId, String to, boolean approved, User approver, String comment, String ip) {
        Map<String, Object> idea = db.one("SELECT " + COLS + " FROM ideas WHERE id = ?", ideaId);
        if (idea == null || !to.equals(idea.get("pending_stage"))) return;   // deleted, or moved elsewhere since
        String from = String.valueOf(idea.get("status"));
        String c = comment == null || comment.isBlank() ? null : comment.length() > 1000 ? comment.substring(0, 1000) : comment.trim();
        Map<String, Object> stage = stages.find(to);
        String name = stage == null ? to : String.valueOf(stage.get("name"));
        db.update("UPDATE ideas SET status = ?, pending_stage = NULL, approval_task = NULL, approval_state = ?, approval_by = ?, approval_at = ?, approval_comment = ?, updated = ?, updated_by = ? WHERE id = ?",
            approved ? to : from, approved ? "approved" : "rejected", approver.username(), now(), c, now(), approver.username(), ideaId);
        history.record(ideaId, from, approved ? to : from, approver.username(), (approved ? "Approved for " : "Not approved for ") + name + (c == null ? "" : ": " + c));
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("title", idea.get("title"));
        detail.put("to_status", to);
        detail.put("decision", approved ? "approved" : "rejected");
        ctx.audit(approver.username(), "idea.approval_decided", "idea", ideaId, detail, "ok", ip);
    }

    /** Adds the person's vote, or takes it back. */
    public Map<String, Object> vote(User by, String id) {
        Map<String, Object> r = db.one("SELECT voters FROM ideas WHERE id = ?", id);
        if (r == null) throw notFound("Idea " + id);
        Set<String> v = voters(r.get("voters"));
        if (!v.remove(by.username())) v.add(by.username());
        String joined = String.join(",", v);
        if (joined.length() > 20000) throw new OoaException("CR.BAD_INPUT", "This idea has too many votes to count more");
        db.update("UPDATE ideas SET voters = ? WHERE id = ?", joined, id);
        return get(by, id);
    }

    public void delete(User by, String id, String ip) {
        Map<String, Object> r = db.one("SELECT title, status, submitted_by, approval_task FROM ideas WHERE id = ?", id);
        if (r == null) throw notFound("Idea " + id);
        if (!ctx.can(by, "ideas.manage") && !(by.username().equals(r.get("submitted_by")) && stages.first().equals(r.get("status"))))
            throw new OoaException("CR.FORBIDDEN", "You may delete your own ideas while they are in the first stage", "Ask the automation team to remove it.");
        approvals.cancel((String) r.get("approval_task"));
        files.deleteAll(id);
        db.update("DELETE FROM idea_comments WHERE idea_id = ?", id);
        db.update("DELETE FROM idea_history WHERE idea_id = ?", id);
        db.update("DELETE FROM ideas WHERE id = ?", id);
        ctx.audit(by.username(), "idea.delete", "idea", id, Map.of("title", r.get("title")), "ok", ip);
    }

    // ---------- comments and files (C7) ----------

    public Map<String, Object> comment(User by, String id, Map<String, Object> b, String ip) {
        if (!on("comments")) throw new OoaException("CR.BAD_INPUT", "Comments on ideas are switched off", "An administrator can switch them on in the Ideas settings.");
        Map<String, Object> r = comments.add(by, raw(id), b.get("text") == null ? null : String.valueOf(b.get("text")), ip);
        Map<String, Object> out = detail(by, id);
        out.put("mentioned", r.get("mentioned"));
        return out;
    }

    private void mayChangeFiles(User by, Map<String, Object> idea) {
        if (!on("attachments")) throw new OoaException("CR.BAD_INPUT", "Files on ideas are switched off", "An administrator can switch them on in the Ideas settings.");
        boolean mine = by.username().equals(idea.get("submitted_by")) && stages.first().equals(idea.get("status"));
        if (!mine && !ctx.can(by, "ideas.manage"))
            throw new OoaException("CR.FORBIDDEN", "You may add files to your own ideas while they are in the first stage", "Add a link in a comment, or ask the automation team.");
    }

    public Map<String, Object> addFile(User by, String id, String name, String type, byte[] content, String ip) {
        mayChangeFiles(by, raw(id));
        files.add(by, id, name, type, content, ip);
        return detail(by, id);
    }

    public Map<String, Object> deleteFile(User by, String id, String fileId, String ip) {
        raw(id);
        files.delete(by, id, fileId, ip);
        return detail(by, id);
    }

    // ---------- start building (C10) ----------

    public Map<String, Object> startBuilding(User by, String id, String ip) {
        ctx.require(by, "ideas.manage", "start building automation ideas");
        if (!on("start_building")) throw new OoaException("CR.BAD_INPUT", "Start building is switched off", "An administrator can switch it on in the Ideas settings.");
        Map<String, Object> idea = raw(id);
        String path = builder.build(by, idea, ip);
        db.update("UPDATE ideas SET bot_path = ?, builder = COALESCE(builder, ?), updated = ?, updated_by = ? WHERE id = ?", path, by.username(), now(), by.username(), id);
        ctx.audit(by.username(), "idea.start_building", "idea", id, Map.of("title", idea.get("title"), "bot_path", path), "ok", ip);
        // into the first building stage, when the person may move it there and it is not already further on
        String building = stages.firstOfKind("building");
        String kind = stages.kindOf(String.valueOf(idea.get("status")));
        if (building != null && (kind.equals("open") || kind.equals("approved")) && stages.mayMoveInto(by, stages.find(building))) {
            db.update("UPDATE ideas SET status = ?, updated = ? WHERE id = ?", building, now(), id);
            history.record(id, String.valueOf(idea.get("status")), building, by.username(), "Started building: " + path);
        }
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
        Set<String> mine = words(title == null ? "" : title);
        List<Map<String, Object>> out = new ArrayList<>();
        if (mine.isEmpty()) return Map.of("ideas", out);
        for (Map<String, Object> r : db.query("SELECT id, title, status, submitted_by FROM ideas")) {
            Set<String> theirs = words(String.valueOf(r.get("title")));
            if (theirs.isEmpty()) continue;
            Set<String> both = new HashSet<>(mine);
            both.retainAll(theirs);
            Set<String> any = new HashSet<>(mine);
            any.addAll(theirs);
            double sim = (double) both.size() / any.size();
            if (sim >= 0.5 || (both.size() >= 3 && sim >= 0.34)) {
                Map<String, Object> m = new LinkedHashMap<>(r);
                m.put("similarity", Math.round(sim * 100));
                out.add(m);
            }
        }
        out.sort((a, b) -> Long.compare((Long) b.get("similarity"), (Long) a.get("similarity")));
        return Map.of("ideas", out.size() > 5 ? out.subList(0, 5) : out);
    }

    // ---------- report (C13, C15) ----------

    /** Ideas by stage (count and hours a year) and, for live ideas, the hours expected a month against those saved. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> report(User by) {
        Map<String, Object> l = list(by);
        List<Map<String, Object>> ideas = (List<Map<String, Object>>) l.get("ideas");
        List<Map<String, Object>> byStage = new ArrayList<>();
        for (Map<String, Object> s : stages.list()) {
            long n = 0, hours = 0, money = 0;
            for (Map<String, Object> i : ideas) if (s.get("key").equals(i.get("status"))) {
                n++;
                hours += ((Number) i.get("hours_year")).longValue();
                if (i.get("value_year") instanceof Number v) money += v.longValue();
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("key", s.get("key")); r.put("name", s.get("name")); r.put("kind", s.get("kind")); r.put("colour", s.get("colour"));
            r.put("count", n); r.put("hours_year", hours); r.put("value_year", money);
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
