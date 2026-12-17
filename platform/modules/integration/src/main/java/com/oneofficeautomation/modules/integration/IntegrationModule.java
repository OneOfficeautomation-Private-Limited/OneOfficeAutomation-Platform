package com.oneofficeautomation.modules.integration;

import com.oneofficeautomation.controlroom.module.CommandCenterModule;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.OoaException;

import java.util.Map;

/**
 * Integration, a feature module of One CommandCenter (docs/architecture/13-modules.md): Agent APIs (agents behind their
 * own URL and token: /api/apitasks, run with the task token before sign-in), the MCP server for AI assistants (/api/mcp,
 * with every module's tools and the exposed agents) and Git sync of the repository (/api/git; it follows repository
 * changes). The server-side runner that serverless Agent APIs use and SCIM provisioning stay the kernel's. Its first
 * tables are in the kernel's frozen baseline; outside tools (Phase 4.9: MCP servers and A2A agents per folder,
 * /api/outside-tools) are in its own schema.
 */
public final class IntegrationModule implements CommandCenterModule {
    public static final String VERSION = "1.1.0";

    public String id() { return "integration"; }
    public String name() { return "Integration"; }
    public String version() { return VERSION; }

    /** The module's own tables. Version 1 (Phase 4.9a): outside_tools, the registry of outside MCP servers and A2A agents per folder. */
    public java.util.List<java.util.List<String>> schema() {
        return java.util.List.of(java.util.List.of(
                "CREATE TABLE outside_tools (id VARCHAR(40) PRIMARY KEY, name VARCHAR(60) NOT NULL, kind VARCHAR(10) NOT NULL, url VARCHAR(500) NOT NULL, "
                        + "token_ref VARCHAR(300), folder VARCHAR(400) NOT NULL, tools VARCHAR(8000), approval_tools VARCHAR(8000), description VARCHAR(2000), "
                        + "enabled BOOLEAN NOT NULL, created_by VARCHAR(80) NOT NULL, created TIMESTAMP NOT NULL, updated_by VARCHAR(80), updated TIMESTAMP)",
                "CREATE UNIQUE INDEX outside_tools_name ON outside_tools (name)",
                "CREATE INDEX outside_tools_folder ON outside_tools (folder)"));
    }

    public void start(ModuleContext ctx) {
        // its permissions (administrators have them all; the built-in roles named here too)
        ctx.permission("apitasks.manage", "bot_creator");
        ctx.permission("outside_tools.manage");   // 4.9: administrators at first; a custom role can be given it
        ApiTasks apiTasks = new ApiTasks(ctx);
        // S4 (20 Nov 2026), Settings > AI assistants > Outside assistants (MCP): the most runs a person may start from
        // AI assistants in an hour; 0 (the default, as before) sets no limit
        ctx.defineSetting("mcp_runs_per_hour", 0, (v, saas) -> {
            int n;
            try { n = Integer.parseInt(v.trim()); } catch (NumberFormatException e) { n = -1; }
            if (n < 0 || n > 10000) throw new com.oneofficeautomation.sdk.OoaException("CR.BAD_INPUT", "Runs per person an hour is from 0 (no limit) to 10000");
        });
        McpServer mcp = new McpServer(ctx);
        GitSync git = new GitSync(ctx, ctx.dataDir());
        ctx.provide(ApiTasks.class, apiTasks);
        ctx.provide(McpServer.class, mcp);
        ctx.provide(GitSync.class, git);

        // Agent APIs: run and poll with the task token (X-OOA-Task-Token, or a bearer token), before sign-in
        ctx.publicRoute("apitasks", (ex, m, route, ip) -> {
            String[] seg = route.isEmpty() ? new String[0] : route.split("/");
            if (seg.length < 2 || !(seg[1].equals("run") || seg[1].equals("runs"))) return false;   // the signed-in routes below
            String t = ex.getRequestHeaders().getFirst("X-OOA-Task-Token");
            if (t == null) t = ctx.requestToken(ex);
            if (m.equals("POST") && seg.length == 2 && seg[1].equals("run")) {
                Map<String, Object> b = ctx.jsonBody(ex);
                @SuppressWarnings("unchecked")
                Map.Entry<Boolean, Map<String, Object>> r = apiTasks.run(seg[0], t, b.get("inputs") instanceof Map<?, ?> im ? (Map<String, Object>) im : Map.of(), ip);
                ctx.sendJson(ex, r.getKey() ? 200 : 202, r.getValue());
            } else if (m.equals("GET") && seg.length == 3 && seg[1].equals("runs")) ctx.sendJson(ex, 200, apiTasks.poll(seg[0], t, seg[2], ip));
            else throw ModuleContext.notFound("The route /api/apitasks/" + route);
            return true;
        });
        ctx.route("apitasks", (ex, u, m, route, ip) -> {
            String[] seg = route.isEmpty() ? new String[0] : route.split("/");
            Object out;
            if (m.equals("GET") && seg.length == 0) out = Map.of("tasks", apiTasks.list(u));
            else if (m.equals("POST") && seg.length == 0) out = apiTasks.create(u, ctx.jsonBody(ex), ip);
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("token")) out = apiTasks.newToken(u, seg[0], ip);
            else if (m.equals("PATCH") && seg.length == 1) { apiTasks.setEnabled(u, seg[0], Boolean.TRUE.equals(ctx.jsonBody(ex).get("enabled")), ip); out = Map.of("ok", true); }
            else if (m.equals("DELETE") && seg.length == 1) { apiTasks.delete(u, seg[0], ip); out = Map.of("ok", true); }
            else throw ModuleContext.notFound("The route /api/apitasks/" + route);
            ctx.sendJson(ex, 200, out);
        });

        // the MCP server (JSON-RPC over POST): a notification gets 202 and no body
        ctx.route("mcp", (ex, u, m, route, ip) -> {
            if (!m.equals("POST")) { ex.getResponseHeaders().set("Allow", "POST"); ex.sendResponseHeaders(405, -1); return; }
            Map<String, Object> res = mcp.handle(u, ctx.jsonValue(ex), ip);
            if (res == null) ex.sendResponseHeaders(202, -1); else ctx.sendJson(ex, 200, res);
        });

        // 4.9: outside tools, /api/outside-tools: GET list, POST new; /{id}: PUT, PATCH {enabled}, DELETE; /{id}/test: POST
        OutsideTools outside = new OutsideTools(ctx);
        ctx.provide(OutsideTools.class, outside);
        ctx.route("outside-tools", (ex, u, m, route, ip) -> {
            String[] seg = route.isEmpty() ? new String[0] : route.split("/");
            Object out;
            if (m.equals("GET") && seg.length == 0) out = outside.list(u);
            else if (m.equals("POST") && seg.length == 0) out = outside.save(u, null, ctx.jsonBody(ex), ip);
            else if (m.equals("PUT") && seg.length == 1) out = outside.save(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("PATCH") && seg.length == 1) { outside.setEnabled(u, seg[0], Boolean.TRUE.equals(ctx.jsonBody(ex).get("enabled")), ip); out = Map.of("ok", true); }
            else if (m.equals("DELETE") && seg.length == 1) { outside.delete(u, seg[0], ip); out = Map.of("ok", true); }
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("test")) out = outside.test(u, seg[0], ip);
            else throw ModuleContext.notFound("The route /api/outside-tools/" + route);
            ctx.sendJson(ex, 200, out);
        });
        // a running agent asks for an outside tool by name (an AI agent step's outside_tools, the A2A toolkit)
        ctx.runRequest("outside_tool", (run, as, args, actor) -> outside.forRun(run, String.valueOf(args.get("name"))));

        // Git sync: follows every repository change; /api/git/status, /sync, /pull (Git as the source of truth, G70)
        ctx.onRepositoryChanged(git::changed);
        ctx.route("git", (ex, u, m, route, ip) -> {
            if (m.equals("GET") && route.equals("status")) { ctx.sendJson(ex, 200, git.status(u)); return; }
            try {
                if (m.equals("POST") && route.equals("sync")) ctx.sendJson(ex, 200, git.syncNow(u, ip));
                else if (m.equals("POST") && route.equals("pull")) ctx.sendJson(ex, 200, git.pullNow(u, ip));
                else throw ModuleContext.notFound("The route /api/git/" + route);
            } catch (OoaException e) { throw e; }
            catch (java.io.IOException e) { throw e; }
            catch (Exception e) { throw new OoaException("CR.GIT", (route.equals("pull") ? "Reading from Git failed: " : "Git sync failed: ") + e.getMessage(), "Check the Git remote, branch and token in Manage > Settings > Git; the message has Git's answer."); }
        });
    }
}
