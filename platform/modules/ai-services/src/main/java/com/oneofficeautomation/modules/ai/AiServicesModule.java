package com.oneofficeautomation.modules.ai;

import com.oneofficeautomation.controlroom.module.CommandCenterModule;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.OoaException;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * AI services, a feature module of One CommandCenter (docs/architecture/13-modules.md): Prompt Skills (AI > Prompt
 * Skills, /api/skills, and the skills a run's agent names, sent with its job) and knowledge bases (AI > Knowledge
 * bases, /api/knowledge-bases, and /api/agent/knowledge for runners). Model connections, the AI gateway, stay in the
 * kernel. The first tables are in the kernel's frozen baseline; the permission knowledge.manage is still listed by the kernel.
 * <p>Upgrade review 20 Dec 2026 (B1-B23): its own tables (schema step 1) for skill display names, live versions and
 * sharing, skill tests and their runs, and guardrail sets; knowledge base sources and settings in each base's folder.
 */
public final class AiServicesModule implements CommandCenterModule {
    public static final String VERSION = "1.1.0";

    public String id() { return "ai-services"; }
    public String name() { return "AI services"; }
    public String version() { return VERSION; }

    @Override
    public List<List<String>> schema() {
        return List.of(List.of(
            "CREATE TABLE ai_skill_meta (name VARCHAR(80) PRIMARY KEY, display_name VARCHAR(200), live_version INT, shared_with VARCHAR(4000), updated TIMESTAMP)",
            "CREATE TABLE ai_skill_tests (id VARCHAR(40) PRIMARY KEY, skill VARCHAR(80) NOT NULL, seq INT NOT NULL, name VARCHAR(200), inputs VARCHAR(20000), "
                + "check_kind VARCHAR(20) NOT NULL, expected VARCHAR(4000), json_field VARCHAR(200))",
            "CREATE INDEX ai_skill_tests_skill ON ai_skill_tests (skill, seq)",
            "CREATE TABLE ai_skill_test_runs (id VARCHAR(40) PRIMARY KEY, skill VARCHAR(80) NOT NULL, version INT, ts TIMESTAMP NOT NULL, run_by VARCHAR(80), "
                + "connection VARCHAR(60), passed INT NOT NULL, failed INT NOT NULL, results VARCHAR(100000))",
            "CREATE INDEX ai_skill_test_runs_skill ON ai_skill_test_runs (skill, ts)",
            "CREATE TABLE ai_guardrail_sets (id VARCHAR(40) PRIMARY KEY, name VARCHAR(80) NOT NULL, description VARCHAR(1000), rules VARCHAR(20000) NOT NULL, "
                + "owner VARCHAR(80), updated TIMESTAMP NOT NULL, updated_by VARCHAR(80))"));
    }

    private static void zeroOrOne(String key, String v) {
        if (!v.equals("0") && !v.equals("1")) throw new OoaException("CR.BAD_INPUT", "Setting '" + key + "' must be 0 or 1");
    }

    public void start(ModuleContext ctx) {
        // its permissions (administrators have them all; the built-in roles named here too)
        ctx.permission("skills.view", "viewer", "bot_runner", "bot_creator");
        ctx.permission("skills.manage", "bot_creator");
        ctx.permission("skills.all");
        ctx.permission("knowledge.manage", "bot_creator");
        ctx.permission(GuardrailSets.MANAGE);
        // its switches: reading web pages into knowledge bases, and refreshing bases on their schedules
        ctx.defineSetting(KnowledgeSources.WEB_PAGES_SETTING, 1, (v, saas) -> zeroOrOne(KnowledgeSources.WEB_PAGES_SETTING, v));
        ctx.defineSetting(KnowledgeSources.SCHEDULE_SETTING, 1, (v, saas) -> zeroOrOne(KnowledgeSources.SCHEDULE_SETTING, v));
        PromptSkills skills = new PromptSkills(ctx);
        KnowledgeBases knowledge = new KnowledgeBases(ctx);
        ctx.provide(PromptSkills.class, skills);
        ctx.provide(KnowledgeBases.class, knowledge);
        ctx.provide(GuardrailSets.class, skills.guardrails);
        ctx.provide(SkillTemplates.class, skills.gallery);   // other modules add templates to the gallery
        ctx.jobPart("skills", skills::forJob);
        TryBoxes tries = new TryBoxes(ctx, skills, knowledge);
        ctx.provide(TryBoxes.class, tries);
        SkillAssistant assistant = new SkillAssistant(ctx, tries);   // B36
        // B38: skills offered to AI assistants as MCP tools; the setting mcp_skills turns them off
        ctx.defineSetting("mcp_skills", 1, (v, saas) -> {
            if (!v.equals("0") && !v.equals("1")) throw new OoaException("CR.BAD_INPUT", "Setting 'mcp_skills' must be from 0 to 1");
        });
        McpSkills mcp = new McpSkills(ctx, skills, tries);
        ctx.mcpTools(mcp);
        ctx.defineSetting("ai_model_catalogue", "", (v, saas) -> ModelCatalogue.check(v));   // B28: models added as data
        ctx.provide(McpSkills.class, mcp);
        ctx.provide(SkillAssistant.class, assistant);
        AiOverview overview = new AiOverview(ctx, tries, knowledge);   // B17, B34, B35, B40
        ctx.provide(AiOverview.class, overview);
        ctx.route("ai-overview", (ex, u, m, route, ip) -> {
            if (!m.equals("GET") || !route.isEmpty()) throw ModuleContext.notFound("The route /api/ai-overview/" + route);
            ctx.sendJson(ex, 200, overview.overview(u));
        });

        // /api/skills: GET list; /templates: GET; /from-template, /import: POST; /{name}: GET (?version), PUT, DELETE;
        // /{name}/live, /sharing, /tests: PUT; /{name}/restore, /duplicate: POST; /{name}/export, /used-by, /tests, /test-runs(/{id}): GET
        ctx.route("skills", (ex, u, m, route, ip) -> {
            String[] seg = route.isEmpty() ? new String[0] : route.split("/");
            Object out;
            if (m.equals("GET") && seg.length == 0) out = Map.of("skills", skills.list(u));
            else if (m.equals("GET") && route.equals("templates")) out = Map.of("templates", skills.templates(u));
            else if (m.equals("POST") && route.equals("from-template")) {
                Map<String, Object> b = ctx.jsonBody(ex);
                out = skills.fromTemplate(u, (String) b.get("template"), (String) b.get("name"), ip);
            }
            else if (m.equals("POST") && route.equals("import")) out = skills.importSkill(u, ctx.jsonBody(ex), ip);
            else if (m.equals("GET") && seg.length == 1) {
                String v = ctx.query(ex).get("version");
                out = skills.get(u, seg[0], v == null ? null : Integer.valueOf(v));
            }
            else if (m.equals("PUT") && seg.length == 1) out = skills.save(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("DELETE") && seg.length == 1) { skills.delete(u, seg[0], ip); out = Map.of("ok", true); }
            else if (m.equals("PUT") && seg.length == 2 && seg[1].equals("live")) out = skills.setLive(u, seg[0], ctx.jsonBody(ex).get("version"), ip);
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("restore")) out = skills.restore(u, seg[0], ctx.jsonBody(ex).get("version"), ip);
            else if (m.equals("PUT") && seg.length == 2 && seg[1].equals("sharing")) out = skills.setSharing(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("duplicate")) out = skills.duplicate(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("GET") && seg.length == 2 && seg[1].equals("export")) {
                Map<String, Object> file = skills.export(u, seg[0], ip);
                out = "md".equals(ctx.query(ex).get("as")) ? Map.of("file_name", "SKILL.md", "content", SkillFiles.toMarkdown(file)) : file;   // B37
            }
            else if (m.equals("POST") && route.equals("assistant")) out = assistant.draft(u, ctx.jsonBody(ex), ip);   // B36
            else if (m.equals("GET") && seg.length == 2 && seg[1].equals("used-by")) out = skills.usedBy(u, seg[0]);
            else if (m.equals("GET") && seg.length == 2 && seg[1].equals("calls")) out = Map.of("calls", skills.calls(u, seg[0]), "days", SkillUsage.DAYS);
            else if (m.equals("GET") && seg.length == 2 && seg[1].equals("tests")) out = Map.of("tests", skills.tests(u, seg[0]));
            else if (m.equals("PUT") && seg.length == 2 && seg[1].equals("tests")) out = Map.of("tests", skills.saveTests(u, seg[0], ctx.jsonBody(ex), ip));
            else if (m.equals("GET") && seg.length == 2 && seg[1].equals("test-runs")) out = Map.of("runs", skills.testRuns(u, seg[0]));
            else if (m.equals("GET") && seg.length == 3 && seg[1].equals("test-runs")) out = skills.testRun(u, seg[0], seg[2]);
            else throw ModuleContext.notFound("The route /api/skills/" + route);
            ctx.sendJson(ex, 200, out);
        });

        // /api/ai-guardrails (B19): GET list, POST new; /{id}: PUT, DELETE
        ctx.route("ai-guardrails", (ex, u, m, route, ip) -> {
            String[] seg = route.isEmpty() ? new String[0] : route.split("/");
            Object out;
            if (m.equals("GET") && seg.length == 0) out = Map.of("guardrails", skills.guardrails.list(u));
            else if (m.equals("POST") && seg.length == 0) out = skills.guardrails.save(u, null, ctx.jsonBody(ex), ip);
            else if (m.equals("PUT") && seg.length == 1) out = skills.guardrails.save(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("DELETE") && seg.length == 1) { skills.guardrails.delete(u, seg[0], ip); out = Map.of("ok", true); }
            else throw ModuleContext.notFound("The route /api/ai-guardrails/" + route);
            ctx.sendJson(ex, 200, out);
        });

        // RU-079 (D2): the pages' Try box (a skill) and Ask box (a knowledge base). /api/ai-try/connections: GET the
        // person's model connections; /api/ai-try/skill/{name}: POST {values, connection, definition?, version?} (name
        // "draft" with a definition: a skill not saved yet); /api/ai-try/tests/{name}: POST {connection, definition?,
        // version?}; /api/ai-try/knowledge/{id}: POST {question, top_k, connection}
        ctx.route("ai-try", (ex, u, m, route, ip) -> {
            String[] seg = route.isEmpty() ? new String[0] : route.split("/");
            Object out;
            if (m.equals("GET") && route.equals("connections")) out = tries.connections(u);
            else if (m.equals("POST") && seg.length == 2 && seg[0].equals("skill")) out = tries.trySkill(u, seg[1], ctx.jsonBody(ex), ip);
            else if (m.equals("POST") && seg.length == 2 && seg[0].equals("tests")) out = tries.runTests(u, seg[1], ctx.jsonBody(ex), ip);
            else if (m.equals("POST") && seg.length == 2 && seg[0].equals("knowledge")) out = tries.ask(u, seg[1], ctx.jsonBody(ex), ip);
            else throw ModuleContext.notFound("The route /api/ai-try/" + route);
            ctx.sendJson(ex, 200, out);
        });

        // /api/knowledge-bases: GET list, POST new; /import: POST; /{id}: PUT, DELETE; /{id}/settings: PUT;
        // /{id}/export, /{id}/sources, /{id}/passages?source=: GET; /{id}/sources/file, /sources/page, /sources/remove,
        // /documents/remove, /refresh: POST
        KnowledgeSources sources = new KnowledgeSources(ctx, knowledge, tries);
        ctx.provide(KnowledgeSources.class, sources);
        ctx.route("knowledge-bases", (ex, u, m, route, ip) -> {
            String[] seg = route.isEmpty() ? new String[0] : route.split("/");
            Object out;
            if (m.equals("GET") && seg.length == 0) out = Map.of("knowledge_bases", knowledge.list(u));
            else if (m.equals("POST") && seg.length == 0) out = knowledge.save(u, null, ctx.jsonBody(ex), ip);
            else if (m.equals("POST") && route.equals("import")) out = knowledge.importSettings(u, ctx.jsonBody(ex), ip);
            else if (m.equals("PUT") && seg.length == 1) out = knowledge.save(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("DELETE") && seg.length == 1) { knowledge.delete(u, seg[0], ip); out = Map.of("ok", true); }
            else if (m.equals("PUT") && seg.length == 2 && seg[1].equals("settings")) out = knowledge.saveSettings(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("GET") && seg.length == 2 && seg[1].equals("export")) out = knowledge.export(u, seg[0], ip);
            else if (m.equals("GET") && seg.length == 2 && seg[1].equals("sources")) out = sources.sources(u, seg[0]);
            else if (m.equals("GET") && seg.length == 2 && seg[1].equals("passages")) out = Map.of("passages", sources.passages(u, seg[0], ctx.query(ex).get("source")));
            else if (m.equals("POST") && seg.length == 3 && seg[1].equals("sources") && seg[2].equals("file")) out = sources.addFile(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("POST") && seg.length == 3 && seg[1].equals("sources") && seg[2].equals("page")) out = sources.addPage(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("POST") && seg.length == 3 && seg[1].equals("sources") && seg[2].equals("records")) out = sources.addRecords(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("POST") && seg.length == 3 && seg[1].equals("documents") && seg[2].equals("folder")) out = sources.setDocumentFolder(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("POST") && seg.length == 3 && seg[1].equals("sources") && seg[2].equals("remove")) out = sources.removeSource(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("POST") && seg.length == 3 && seg[1].equals("documents") && seg[2].equals("remove")) out = sources.removeDocument(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("refresh")) out = sources.refresh(u, seg[0], ip);
            else throw ModuleContext.notFound("The route /api/knowledge-bases/" + route);
            ctx.sendJson(ex, 200, out);
        });
        // B15: bases refreshed on their schedules (checked every 15 minutes)
        ctx.every(Duration.ofMinutes(5), Duration.ofMinutes(15), sources::scheduled);
        // a runner's run asks for a knowledge base (Knowledge Q&A with Knowledge base set)
        ctx.agentRoute("knowledge", (ex, device, q) -> knowledge.forRun(device, ctx.jsonBody(ex)));
    }
}
