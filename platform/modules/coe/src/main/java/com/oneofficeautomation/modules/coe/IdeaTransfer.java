package com.oneofficeautomation.modules.coe;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.OoaException;

import java.time.Instant;
import java.util.*;

import static com.oneofficeautomation.controlroom.module.ModuleContext.*;

/**
 * Ideas out of and into One CommandCenter (C13, X5). Export CSV: the ideas a person sees in the list (with its filters)
 * as a spreadsheet, for anyone who may see the list; audited. Export / import between environments (Dev to
 * Production): the Ideas settings and every idea with its comments and stage history, as JSON, for ideas.configure;
 * an import adds the ideas the target does not have (by id) and leaves the ones it has, and replaces the settings it
 * carries. Votes, files and approval tasks stay where they were made.
 */
public final class IdeaTransfer {
    static final List<String> CSV_COLUMNS = List.of("id", "title", "department", "status", "score", "hours_year", "value_year", "currency", "votes",
            "process_owner", "owner", "builder", "target_date", "bot_path", "expected_hours_month", "hours_saved_30_days", "submitted_by", "submitted");
    static final List<String> COPY = List.of("id", "title", "description", "department", "process_owner", "status", "volume_month", "minutes_each", "hourly_cost",
            "complexity", "rules_score", "structured_score", "stable_score", "bot_path", "notes", "submitted_by", "submitted", "updated", "updated_by", "owner",
            "builder", "target_date", "money_year", "error_rate", "compliance_risk", "customer_impact", "marks", "inputs", "assignee", "stage_entered", "hold_from", "plan");

    private final ModuleContext ctx;
    private final Ideas ideas;

    public IdeaTransfer(ModuleContext ctx, Ideas ideas) { this.ctx = ctx; this.ideas = ideas; }

    /** The ideas with these ids (all when none are named) as CSV, in the order given. */
    @SuppressWarnings("unchecked")
    public byte[] csv(User by, List<String> ids, String ip) {
        if (!ideas.on("export")) throw new OoaException("CR.BAD_INPUT", "Exporting ideas is switched off", "An administrator can switch it on in the Ideas settings.");
        List<Map<String, Object>> all = (List<Map<String, Object>>) ideas.list(by).get("ideas");
        Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
        for (Map<String, Object> i : all) byId.put(String.valueOf(i.get("id")), i);
        List<Map<String, Object>> rows = new ArrayList<>();
        if (ids == null || ids.isEmpty()) rows.addAll(all);
        else for (String id : ids) if (byId.containsKey(id)) rows.add(byId.get(id));
        StringBuilder sb = new StringBuilder("\uFEFF");
        sb.append(csvRow(CSV_COLUMNS));
        for (Map<String, Object> r : rows) {
            List<String> cells = new ArrayList<>();
            for (String c : CSV_COLUMNS) {
                Object v = r.get(c);
                cells.add(v == null ? "" : String.valueOf(v));   // csvRow keeps a cell that looks like a formula as text
            }
            sb.append(csvRow(cells));
        }
        ctx.audit(by.username(), "idea.export_csv", "ideas", null, Map.of("ideas", rows.size()), "ok", ip);
        return sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    /** The settings and the ideas, for another environment. */
    public Map<String, Object> bundle(User by, String ip) {
        ctx.require(by, "ideas.configure", "export the automation ideas");
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> r : ctx.db().query("SELECT " + String.join(", ", COPY) + " FROM ideas ORDER BY submitted")) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (String k : COPY) m.put(k, r.get(k) instanceof Instant t ? t.toString() : r.get(k));
            String id = String.valueOf(r.get("id"));
            m.put("comment_list", ctx.db().query("SELECT body, author, created FROM idea_comments WHERE idea_id = ? ORDER BY created", id));
            m.put("history", ctx.db().query("SELECT from_stage, to_stage, reason, by_user, moved_at, action FROM idea_history WHERE idea_id = ? ORDER BY moved_at", id));
            m.put("tests", ctx.db().query("SELECT stage, round_no, passed, failed, result, notes, tester, tested_at FROM idea_tests WHERE idea_id = ? ORDER BY tested_at", id));
            list.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", "ooa.ideas");
        out.put("version", 1);
        out.put("exported", now().toString());
        out.put("settings", ideas.config.all());
        out.put("ideas", list);
        ctx.audit(by.username(), "idea.export", "ideas", null, Map.of("ideas", list.size()), "ok", ip);
        return out;
    }

    private static Instant at(Object o) {
        if (o == null) return now();
        try { return Instant.parse(String.valueOf(o)); } catch (RuntimeException e) { return now(); }
    }

    private static Object cut(Object o, int max) {
        if (o == null) return null;
        String s = String.valueOf(o);
        return s.length() > max ? s.substring(0, max) : s;
    }

    private static Object number(Object o) { return o instanceof Number n ? (Object) n.longValue() : null; }

    /** Adds what the bundle has and this environment does not; returns what was added and kept. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> load(User by, Map<String, Object> bundle, String ip) {
        ctx.require(by, "ideas.configure", "import automation ideas");
        if (!"ooa.ideas".equals(bundle.get("kind"))) throw new OoaException("CR.BAD_INPUT", "This is not an export of automation ideas", "Export it from the Ideas settings of the other environment.");
        List<Object> list = bundle.get("ideas") instanceof List<?> l ? (List<Object>) l : List.of();
        if (list.size() > 10000) throw new OoaException("CR.BAD_INPUT", "An import holds up to 10,000 ideas");
        // all or nothing: a fault part way leaves this environment as it was
        int[] counts = ctx.db().tx(() -> {
        if (bundle.get("settings") instanceof Map<?, ?> s) ideas.config.save(by, (Map<String, Object>) s, ip);
        int added = 0, kept = 0;
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> raw)) continue;
            Map<String, Object> i = (Map<String, Object>) raw;
            String id = String.valueOf(i.get("id"));
            if (!id.matches("[A-Za-z0-9_-]{1,40}") || i.get("title") == null) continue;
            if (ctx.db().one("SELECT id FROM ideas WHERE id = ?", id) != null) { kept++; continue; }
            ctx.db().update("INSERT INTO ideas (id, title, description, department, process_owner, status, volume_month, minutes_each, hourly_cost, complexity, "
                    + "rules_score, structured_score, stable_score, bot_path, notes, voters, submitted_by, submitted, updated, updated_by, owner, builder, target_date, "
                    + "money_year, error_rate, compliance_risk, customer_impact, marks, inputs, assignee, stage_entered, hold_from, plan) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    id, cut(i.get("title"), 200), cut(i.get("description"), 4000), cut(i.get("department"), 120), cut(i.get("process_owner"), 120),
                    cut(i.get("status") == null ? ideas.stages.first() : i.get("status"), 20), number(i.get("volume_month")), number(i.get("minutes_each")),
                    number(i.get("hourly_cost")), cut(i.get("complexity"), 10), number(i.get("rules_score")), number(i.get("structured_score")), number(i.get("stable_score")),
                    cut(i.get("bot_path"), 400), cut(i.get("notes"), 4000), "", cut(i.get("submitted_by") == null ? by.username() : i.get("submitted_by"), 80),
                    at(i.get("submitted")), now(), by.username(), cut(i.get("owner"), 80), cut(i.get("builder"), 80), cut(i.get("target_date"), 10),
                    number(i.get("money_year")), number(i.get("error_rate")), number(i.get("compliance_risk")), number(i.get("customer_impact")),
                    cut(i.get("marks"), 2000), cut(i.get("inputs"), 1000), cut(i.get("assignee"), 300),
                    i.get("stage_entered") == null ? at(i.get("submitted")) : at(i.get("stage_entered")), cut(i.get("hold_from"), 20),
                    i.get("plan") instanceof Map<?, ?> pm ? cut(com.oneofficeautomation.sdk.JsonLite.write(pm), 4000) : cut(i.get("plan"), 4000));
            for (Object c : i.get("comment_list") instanceof List<?> cl ? cl : List.of())
                if (c instanceof Map<?, ?> cm && cm.get("body") != null)
                    ctx.db().update("INSERT INTO idea_comments (id, idea_id, body, author, created) VALUES (?,?,?,?,?)", id("icm"), id, cut(cm.get("body"), 4000),
                            cut(cm.get("author") == null ? by.username() : cm.get("author"), 80), at(cm.get("created")));
            for (Object h : i.get("history") instanceof List<?> hl ? hl : List.of())
                if (h instanceof Map<?, ?> hm && hm.get("to_stage") != null)
                    ctx.db().update("INSERT INTO idea_history (id, idea_id, from_stage, to_stage, reason, by_user, moved_at, action) VALUES (?,?,?,?,?,?,?,?)", id("ihs"), id,
                            cut(hm.get("from_stage"), 20), cut(hm.get("to_stage"), 20), cut(hm.get("reason"), 1000), cut(hm.get("by_user"), 80), at(hm.get("moved_at")),
                            cut(hm.get("action"), 20));
            for (Object t : i.get("tests") instanceof List<?> tl ? tl : List.of())
                if (t instanceof Map<?, ?> tm && tm.get("stage") != null && tm.get("result") != null)
                    ctx.db().update("INSERT INTO idea_tests (id, idea_id, stage, round_no, passed, failed, result, notes, tester, tested_at) VALUES (?,?,?,?,?,?,?,?,?,?)",
                            id("itr"), id, cut(tm.get("stage"), 20), tm.get("round_no") instanceof Number rn ? rn.intValue() : 1, number(tm.get("passed")), number(tm.get("failed")),
                            "passed".equals(tm.get("result")) ? "passed" : "failed", cut(tm.get("notes"), 2000), cut(tm.get("tester") == null ? by.username() : tm.get("tester"), 80), at(tm.get("tested_at")));
            added++;
        }
        return new int[] { added, kept };
        });
        int added = counts[0], kept = counts[1];
        ctx.audit(by.username(), "idea.import", "ideas", null, Map.of("added", added, "kept", kept), "ok", ip);
        return Map.of("added", added, "kept", kept);
    }
}
