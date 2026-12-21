package com.oneofficeautomation.modules.coe;

import com.oneofficeautomation.controlroom.module.CommandCenterModule;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.OoaException;

import java.util.List;
import java.util.Map;

/**
 * Automation ideas (gap G65), a feature module of One CommandCenter (docs/architecture/13-modules.md): Build >
 * Automation ideas, Monitor > Ideas business view, /api/ideas. Its table ideas is in the kernel's frozen baseline
 * (version 41); version 2.0.0 (20 Dec 2026) adds its own tables for settings, comments, files, stage history and each
 * person's saved views, and new columns on ideas (schema below).
 */
public final class CoeModule implements CommandCenterModule {
    public static final String VERSION = "2.0.0";

    public String id() { return "coe"; }
    public String name() { return "Automation ideas"; }
    public String version() { return VERSION; }

    /** Version 1 (20 Dec 2026): the Ideas settings, comments, files, history, saved views, and the new fields of an idea. */
    public List<List<String>> schema() {
        return List.of(List.of(
                "CREATE TABLE idea_config (name VARCHAR(40) PRIMARY KEY, content VARCHAR(100000) NOT NULL, updated TIMESTAMP NOT NULL, updated_by VARCHAR(80))",
                "CREATE TABLE idea_comments (id VARCHAR(40) PRIMARY KEY, idea_id VARCHAR(40) NOT NULL, body VARCHAR(4000) NOT NULL, author VARCHAR(80) NOT NULL, created TIMESTAMP NOT NULL)",
                "CREATE INDEX idea_comments_idea ON idea_comments (idea_id)",
                "CREATE TABLE idea_files (id VARCHAR(40) PRIMARY KEY, idea_id VARCHAR(40) NOT NULL, name VARCHAR(200) NOT NULL, content_type VARCHAR(100) NOT NULL, "
                        + "size_bytes BIGINT NOT NULL, uploaded_by VARCHAR(80) NOT NULL, uploaded TIMESTAMP NOT NULL)",
                "CREATE INDEX idea_files_idea ON idea_files (idea_id)",
                "CREATE TABLE idea_history (id VARCHAR(40) PRIMARY KEY, idea_id VARCHAR(40) NOT NULL, from_stage VARCHAR(20), to_stage VARCHAR(20) NOT NULL, "
                        + "reason VARCHAR(1000), by_user VARCHAR(80), moved_at TIMESTAMP NOT NULL)",
                "CREATE INDEX idea_history_idea ON idea_history (idea_id)",
                "CREATE TABLE idea_views (id VARCHAR(40) PRIMARY KEY, username VARCHAR(80) NOT NULL, name VARCHAR(80) NOT NULL, query VARCHAR(1000) NOT NULL, created TIMESTAMP NOT NULL)",
                "CREATE INDEX idea_views_user ON idea_views (username)",
                "CREATE TABLE idea_prefs (username VARCHAR(80) PRIMARY KEY, hidden_columns VARCHAR(1000), updated TIMESTAMP NOT NULL)",
                "ALTER TABLE ideas ADD COLUMN owner VARCHAR(80)",
                "ALTER TABLE ideas ADD COLUMN builder VARCHAR(80)",
                "ALTER TABLE ideas ADD COLUMN target_date VARCHAR(10)",
                "ALTER TABLE ideas ADD COLUMN money_year BIGINT",
                "ALTER TABLE ideas ADD COLUMN error_rate INT",
                "ALTER TABLE ideas ADD COLUMN compliance_risk INT",
                "ALTER TABLE ideas ADD COLUMN customer_impact INT",
                "ALTER TABLE ideas ADD COLUMN marks VARCHAR(2000)",
                "ALTER TABLE ideas ADD COLUMN inputs VARCHAR(1000)",
                "ALTER TABLE ideas ADD COLUMN pending_stage VARCHAR(20)",
                "ALTER TABLE ideas ADD COLUMN approval_task VARCHAR(40)",
                "ALTER TABLE ideas ADD COLUMN approval_state VARCHAR(20)",
                "ALTER TABLE ideas ADD COLUMN approval_by VARCHAR(80)",
                "ALTER TABLE ideas ADD COLUMN approval_at TIMESTAMP",
                "ALTER TABLE ideas ADD COLUMN approval_comment VARCHAR(1000)",
                // the workflow (21 Dec 2026): who has it now, since when, where it was before a hold, the planned stage dates
                "ALTER TABLE ideas ADD COLUMN assignee VARCHAR(300)",
                "ALTER TABLE ideas ADD COLUMN stage_entered TIMESTAMP",
                "ALTER TABLE ideas ADD COLUMN hold_from VARCHAR(20)",
                "ALTER TABLE ideas ADD COLUMN plan VARCHAR(4000)",
                "ALTER TABLE idea_history ADD COLUMN action VARCHAR(20)",
                "CREATE TABLE idea_tests (id VARCHAR(40) PRIMARY KEY, idea_id VARCHAR(40) NOT NULL, stage VARCHAR(20) NOT NULL, round_no INT NOT NULL, "
                        + "passed INT, failed INT, result VARCHAR(10) NOT NULL, notes VARCHAR(2000), tester VARCHAR(80) NOT NULL, tested_at TIMESTAMP NOT NULL)",
                "CREATE INDEX idea_tests_idea ON idea_tests (idea_id)",
                "UPDATE ideas SET stage_entered = updated"));
    }

    public void start(ModuleContext ctx) {
        // its permissions (administrators have them all; the built-in roles named here too)
        ctx.permission("ideas.manage");
        ctx.permission("ideas.configure");
        // C12: everyone signed in may suggest (custom roles get it when an administrator ticks it)
        ctx.permission("ideas.suggest", "viewer", "bot_runner", "bot_creator");
        // the workflow (R1, 21 Dec 2026): see ideas; assess them (score, approve, assign); build them; test them (SIT, UAT)
        ctx.permission("ideas.view", "viewer", "bot_runner", "bot_creator");
        ctx.permission("ideas.assess");
        ctx.permission("ideas.build", "bot_creator");
        ctx.permission("ideas.test", "bot_runner", "bot_creator");
        Ideas ideas = new Ideas(ctx);
        IdeaTransfer transfer = ideas.transfer;
        ctx.provide(Ideas.class, ideas);
        // /api/ideas: GET list, POST new; /api/ideas/{id}: GET (with comments, files, history), PUT change, DELETE;
        // /api/ideas/{id}/vote|move|assign|tests|plan|comments|files|start-building; bulk-move; settings, views, similar, report, export, bundle
        ctx.route("ideas", (ex, u, m, route, ip) -> {
            String[] seg = route.isEmpty() ? new String[0] : route.split("/");
            Map<String, String> q = ctx.query(ex);
            Object out;
            if (m.equals("GET") && seg.length == 0) out = ideas.list(u);
            else if (m.equals("POST") && seg.length == 0) out = ideas.save(u, null, ctx.jsonBody(ex), ip);
            // the Ideas settings (C3-C6, C11, X2)
            else if (seg.length == 1 && seg[0].equals("settings") && m.equals("GET")) out = ideas.config.all();
            else if (seg.length == 1 && seg[0].equals("settings") && m.equals("PUT")) out = ideas.config.save(u, ctx.jsonBody(ex), ip);
            // the person's saved views and hidden columns (C1, C18)
            else if (seg.length == 1 && seg[0].equals("views") && m.equals("GET")) out = ideas.views.mine(u);
            else if (seg.length == 1 && seg[0].equals("views") && m.equals("POST")) out = ideas.views.save(u, ctx.jsonBody(ex));
            else if (seg.length == 2 && seg[0].equals("views") && m.equals("DELETE")) out = ideas.views.delete(u, seg[1]);
            else if (seg.length == 1 && seg[0].equals("columns") && m.equals("PUT")) out = ideas.views.columns(u, ctx.jsonBody(ex).get("hidden"));
            else if (seg.length == 1 && seg[0].equals("similar") && m.equals("GET")) out = ideas.similar(u, q.get("title"));
            else if (seg.length == 1 && seg[0].equals("report") && m.equals("GET")) {
                if (!ideas.on("report")) throw new OoaException("CR.BAD_INPUT", "The ideas report is switched off", "An administrator can switch it on in the Ideas settings.");
                out = ideas.report(u);
            }
            // C13: the filtered list as CSV (the ids in the list's order)
            else if (seg.length == 1 && seg[0].equals("export") && m.equals("POST")) {
                Object ids = ctx.jsonBody(ex).get("ids");
                List<String> list = ids instanceof List<?> l ? l.stream().map(String::valueOf).toList() : List.of();
                ctx.sendFile(ex, transfer.csv(u, list, ip), "text/csv; charset=utf-8", "automation-ideas.csv");
                return;
            }
            // X5: settings and ideas between environments
            else if (seg.length == 1 && seg[0].equals("bundle") && m.equals("GET")) out = transfer.bundle(u, ip);
            else if (seg.length == 1 && seg[0].equals("bundle") && m.equals("POST")) out = transfer.load(u, ctx.jsonBody(ex), ip);
            else if (m.equals("GET") && seg.length == 1) out = ideas.detail(u, seg[0]);
            else if (m.equals("PUT") && seg.length == 1) out = ideas.save(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("vote")) out = ideas.vote(u, seg[0]);
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("move")) {
                Map<String, Object> b = ctx.jsonBody(ex);
                out = ideas.act(u, seg[0], String.valueOf(b.get("stage")), b.get("reason") == null ? null : String.valueOf(b.get("reason")), ip);
            }
            // the workflow: several ideas moved at once from a stage list (each checked as if moved alone)
            else if (m.equals("POST") && seg.length == 1 && seg[0].equals("bulk-move")) {
                Map<String, Object> b = ctx.jsonBody(ex);
                List<Map<String, Object>> results = new java.util.ArrayList<>();
                Object ids = b.get("ids");
                List<String> list = ids instanceof List<?> l ? l.stream().map(String::valueOf).toList() : List.of();
                if (list.size() > 200) throw new OoaException("CR.BAD_INPUT", "Move up to 200 ideas at once", "Select fewer ideas.");
                for (String id : list) {
                    Map<String, Object> r = new java.util.LinkedHashMap<>();
                    r.put("id", id);
                    try {
                        if (b.get("assignee") != null) ideas.reassign(u, id, String.valueOf(b.get("assignee")), b.get("reason") == null ? null : String.valueOf(b.get("reason")), ip);
                        else ideas.act(u, id, String.valueOf(b.get("stage")), b.get("reason") == null ? null : String.valueOf(b.get("reason")), ip);
                        r.put("ok", true);
                    } catch (OoaException e) { r.put("ok", false); r.put("error", e.getMessage()); }
                    results.add(r);
                }
                out = Map.of("results", results);
            }
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("assign")) {
                Map<String, Object> b = ctx.jsonBody(ex);
                out = ideas.reassign(u, seg[0], b.get("assignee") == null ? null : String.valueOf(b.get("assignee")), b.get("reason") == null ? null : String.valueOf(b.get("reason")), ip);
            }
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("tests")) out = ideas.recordTest(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("PUT") && seg.length == 2 && seg[1].equals("plan")) out = ideas.plan(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("start-building")) out = ideas.startBuilding(u, seg[0], ip);
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("comments")) out = ideas.comment(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("DELETE") && seg.length == 3 && seg[1].equals("comments")) { ideas.comments.delete(u, seg[0], seg[2], ip); out = ideas.detail(u, seg[0]); }
            // C7: files: the body is the file itself, its name in ?name=
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("files")) {
                long max = Math.min(ctx.maxBody(), 1024L * 1024 * 1024);
                byte[] content = ex.getRequestBody().readNBytes((int) Math.min(Integer.MAX_VALUE - 8, max + 1));
                String name = q.get("name");
                out = ideas.addFile(u, seg[0], name, ex.getRequestHeaders().getFirst("Content-Type"), content, ip);
            }
            else if (m.equals("GET") && seg.length == 3 && seg[1].equals("files")) {
                Map<String, Object> f = ideas.fileRow(u, seg[0], seg[2]);
                ctx.sendFile(ex, ideas.files.read(seg[0], seg[2]), String.valueOf(f.get("content_type")), String.valueOf(f.get("name")));
                return;
            }
            else if (m.equals("DELETE") && seg.length == 3 && seg[1].equals("files")) out = ideas.deleteFile(u, seg[0], seg[2], ip);
            else if (m.equals("DELETE") && seg.length == 1) { ideas.delete(u, seg[0], ip); out = Map.of("ok", true); }
            else throw ModuleContext.notFound("The route /api/ideas/" + route);
            ctx.sendJson(ex, 200, out);
        });
    }
}
