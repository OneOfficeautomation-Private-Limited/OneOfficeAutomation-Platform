package com.oneofficeautomation.modules.ai;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import static com.oneofficeautomation.controlroom.module.ModuleContext.id;

import com.oneofficeautomation.sdk.ActionContext;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import com.oneofficeautomation.sdk.SecureString;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * RU-079 (decision D2): the Try box of a Prompt Skill and the Ask box of a knowledge base, so a person checks what they
 * built from the page instead of writing an agent for it. Both run the very actions agents run (Prompt Skills > Run,
 * Knowledge Q&A > Search and Ask) inside One CommandCenter, with the model connections the person's roles allow (as for
 * their runs); a connection's key is read for that call only; AI switched off stops them; every model call is kept in
 * AI governance and every try in the Audit Trail, done or failed (which skill or base, which connection; never the values
 * typed). Every model call, an index's embeddings too, goes only through a connection the person's roles allow: never an
 * address an index file names (review of F14).
 */
public final class TryBoxes {
    static final String SKILL_TRY = "Prompt Skill try";
    static final String KB_ASK = "Knowledge base ask";
    private final ModuleContext ctx;
    private final PromptSkills skills;
    private final KnowledgeBases knowledge;

    public TryBoxes(ModuleContext ctx, PromptSkills skills, KnowledgeBases knowledge) { this.ctx = ctx; this.skills = skills; this.knowledge = knowledge; this.catalogue = new ModelCatalogue(ctx); }

    private final ModelCatalogue catalogue;

    /** The model connections the person may try with (their roles decide) and the default one: {connections: [names], default}. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> connections(User u) {
        Map<String, Object> c = ctx.modelConnectionsFor(ctx.rolesOf(u.username(), u.role()));
        List<String> names = new ArrayList<>();
        Map<String, Object> about = new LinkedHashMap<>();   // B28/B30: what each connection's model can do, and whether it stays on the own network
        for (Map<String, Object> m : (List<Map<String, Object>>) c.getOrDefault("connections", List.of())) {
            names.add(String.valueOf(m.get("name")));
            Map<String, Object> a = new LinkedHashMap<>(catalogue.of(m.get("model") == null ? null : String.valueOf(m.get("model"))));
            a.put("model", m.get("model") == null ? "" : m.get("model"));
            a.put("own_network", ModelCatalogue.onOwnNetwork(m.get("base_url")));
            about.put(String.valueOf(m.get("name")), a);
        }
        Object def = c.get("default");
        // B10/B27: the model task names too, so a skill picks a task (mapped by an administrator) or a connection from a list
        List<Map<String, Object>> tasks = new ArrayList<>();
        for (Map<String, Object> a : ctx.modelAliases()) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("name", a.get("alias")); t.put("description", a.get("description") == null ? "" : a.get("description"));
            t.put("connection", a.get("connection")); t.put("model", a.get("model") == null ? "" : a.get("model"));
            tasks.add(t);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("connections", names);
        out.put("about", about);
        out.put("default", def == null || !names.contains(String.valueOf(def)) ? "" : String.valueOf(def));
        out.put("tasks", tasks);
        out.put("may_manage", ctx.can(u, "connections.manage"));
        return out;
    }

    /**
     * Runs a skill once with the values typed: {text, json?, input_tokens, output_tokens, sources, version, connection,
     * problems}. B6: with "definition" in the body, the text being edited is run (a draft, not saved as a version);
     * otherwise the version asked for, or the newest. Guardrails and the Safety section apply as for a run.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> trySkill(User u, String name, Map<String, Object> b, String ip) {
        ctx.require(u, "skills.manage", "try Prompt Skills");
        boolean draft = b.get("definition") != null;
        String skill;
        Map<String, Object> def;
        Object version;
        if ("draft".equals(name) && draft) {   // a skill not saved yet
            skill = "draft"; version = "draft";
            PromptSkills.checkDefinition(b.get("definition"));
            def = (Map<String, Object>) b.get("definition");
        } else {
            Map<String, Object> s = skills.forTry(u, name);   // the skill must be one the person may see
            skill = (String) s.get("name");
            if (draft) { PromptSkills.checkDefinition(b.get("definition")); def = (Map<String, Object>) b.get("definition"); version = "draft"; }
            else {
                Integer v = b.get("version") instanceof Number n ? n.intValue() : null;
                def = skills.definitionOf(s, v);
                version = v != null ? v : s.get("version");
            }
        }
        Map<String, Object> tried = new LinkedHashMap<>(Map.of("version", version, "connection", text(b.get("connection"))));
        try {
            Map<String, Object> out = runSkill(u, skill, def, values(b.get("values")), text(b.get("connection")), tried);
            out.put("version", version);
            ctx.audit(u.username(), "skill.try", "skill", skill, tried, "ok", ip);
            return out;
        } catch (RuntimeException e) {
            failed(u, "skill.try", "skill", skill, tried, e, ip);
            throw e;
        }
    }

    private static Map<String, Object> values(Object v) {
        Map<String, Object> values = new LinkedHashMap<>();
        if (v instanceof Map<?, ?> m) for (Map.Entry<?, ?> e : m.entrySet()) values.put(String.valueOf(e.getKey()), e.getValue() == null ? "" : e.getValue());
        return values;
    }

    /** One run of a skill's definition with values, as an agent's step runs it; the answer is checked against the declared outputs. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> runSkill(User u, String skill, Map<String, Object> def, Map<String, Object> values, String chosen, Map<String, Object> tried) {
        return runSkill(u, skill, def, values, chosen, tried, SKILL_TRY);
    }

    /**
     * One model call of a definition as this person, for the module's other parts (the skill assistant, MCP tools):
     * the same checks as a Try (AI on, the person's connections, the Safety section), recorded as recordedAs.
     */
    Map<String, Object> call(User u, String skill, Map<String, Object> def, Map<String, Object> values, String connection, String recordedAs) {
        return runSkill(u, skill, def, values, connection == null ? "" : connection, new LinkedHashMap<>(), recordedAs);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> runSkill(User u, String skill, Map<String, Object> def, Map<String, Object> values, String chosen, Map<String, Object> tried, String recordedAs) {
        String connection = chosen.isEmpty() ? taskOrOwn(u, def) : pickConnection(u, chosen, text(def.get("connection")));
        tried.put("connection", connection);
        SkillSafety.connectionAllowed(def, connection);
        skills.safety.withinCap(skill, def);
        aiOn();
        // B29: a picture input names a file on the machine that runs the skill; the server never reads its own files for a person
        if (def.get("inputs") instanceof List<?> ins) for (Object o : ins)
            if (o instanceof Map<?, ?> i && "image".equals(i.get("type")) && values.get(String.valueOf(i.get("name"))) != null && !String.valueOf(values.get(String.valueOf(i.get("name")))).isBlank())
                throw new OoaException("CR.BAD_INPUT", "Pictures are sent from an agent's step on a runner, not from here", "Leave " + i.get("name") + " empty to try the rest, or run the skill in an agent.");
        Map<String, Object> eff = new LinkedHashMap<>(skills.effective(def));
        // the answer's shape is checked here, so the page shows the answer and what is wrong with it together
        eff.remove("outputs"); eff.remove("output_schema");
        Map<String, Object> in = new HashMap<>();
        in.put("skill", skill); in.put("values", values); in.put("connection", connection); in.put("fail_on_error", true);
        in.put("timeout_seconds", def.get("timeout_seconds") instanceof Number t && t.intValue() > 0 ? t.intValue() : 120);
        Function<Map<String, Object>, Map<String, Object>> kbs = null;
        if (def.get("knowledge") instanceof Map<?, ?> k && k.get("base") instanceof String base && !base.isBlank()) {
            Map<String, Object> kb = knowledge.byName(base);
            kbs = req -> {
                if (!String.valueOf(kb.get("name")).equalsIgnoreCase(String.valueOf(req.get("name")).strip()) || !"fetch".equals(req.get("op")))
                    throw new OoaException("CR.FORBIDDEN", "Only the skill's knowledge base can be read here", "Ground the skill in one knowledge base.");
                return knowledge.fetch(kb, req.get("sha256"), f -> ctx.mayView(u, f + "/_"));   // B25: only documents the person may see
            };
        }
        Map<String, Object> r = run(u, connection, Map.of(skill, eff), recordedAs, kbs, a -> ToolkitCall.run(ToolkitCall.SKILLS, "run", a, in));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("text", r.get("text"));
        if (r.get("json") != null) out.put("json", r.get("json"));
        out.put("input_tokens", r.get("input_tokens"));
        out.put("output_tokens", r.get("output_tokens"));
        out.put("sources", r.getOrDefault("sources", List.of()));
        out.put("connection", connection);
        out.put("problems", SkillOutputs.problems(def, r.get("json"), r.get("text") == null ? null : String.valueOf(r.get("text"))));
        return out;
    }

    /**
     * B7: runs every test of a skill on the saved version (or the version asked for), or on the draft being edited,
     * and keeps the results with that version (a draft's are given the version it is saved as).
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> runTests(User u, String name, Map<String, Object> b, String ip) {
        ctx.require(u, "skills.manage", "test Prompt Skills");
        Map<String, Object> s = skills.forTry(u, name);
        String skill = (String) s.get("name");
        List<Map<String, Object>> cases = skills.tests.cases(skill);
        if (cases.isEmpty()) throw new OoaException("CR.BAD_INPUT", "This skill has no tests yet", "Add a test with its inputs and the answer expected, then run the tests.");
        Integer version;
        Map<String, Object> def;
        if (b.get("definition") != null) { PromptSkills.checkDefinition(b.get("definition")); def = (Map<String, Object>) b.get("definition"); version = null; }
        else { Integer v = b.get("version") instanceof Number n ? n.intValue() : null; def = skills.definitionOf(s, v); version = v != null ? v : ((Number) s.get("version")).intValue(); }
        String connection = text(b.get("connection"));
        List<Map<String, Object>> results = new ArrayList<>();
        String used = connection;
        for (Map<String, Object> c : cases) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", c.get("id")); r.put("name", c.get("name"));
            Map<String, Object> tried = new LinkedHashMap<>();
            try {
                Map<String, Object> out = runSkill(u, skill, def, values(c.get("inputs")), connection, tried);
                used = String.valueOf(out.get("connection"));
                String answer = out.get("json") != null ? JsonLite.write(out.get("json")) : String.valueOf(out.get("text"));
                Map<String, Object> verdict = "ai_check".equals(c.get("check"))
                        ? aiCheck(u, skill, String.valueOf(c.get("expected")), answer, String.valueOf(out.get("connection")))
                        : SkillTests.judge(c, String.valueOf(out.get("text")), out.get("json"));
                List<String> problems = (List<String>) out.get("problems");
                if (Boolean.TRUE.equals(verdict.get("passed")) && !problems.isEmpty()) { verdict.put("passed", false); verdict.put("reason", String.join("; ", problems)); }
                r.putAll(verdict);
                r.put("answer", answer.length() > 2000 ? answer.substring(0, 2000) + "…" : answer);
            } catch (OoaException e) {
                r.put("passed", false); r.put("reason", e.getMessage()); r.put("answer", "");
                // the person's own setup is wrong (AI off, no connection, over the cap): the same for every test, so stop
                if (Set.of("AI.DISABLED", "AI.NO_CONNECTION", "AI.SKILL_COST_CAP", "AI.MODEL_NOT_ALLOWED", "AI.TRY_UNAVAILABLE").contains(e.code())) {
                    failed(u, "skill.test", "skill", skill, Map.of("version", version == null ? "draft" : version), e, ip);
                    throw e;
                }
            }
            results.add(r);
        }
        Map<String, Object> kept = skills.tests.keep(skill, version, u.username(), used, results);
        ctx.audit(u.username(), "skill.test", "skill", skill, Map.of("version", version == null ? "draft" : version, "passed", kept.get("passed"), "failed", kept.get("failed")), "ok", ip);
        return kept;
    }

    /** The marking prompt of an AI check (B31): the model marks an answer against what the test says a good one does. */
    static final String MARKING = "You mark an answer given by an AI model. A good answer: $criteria$\n\nThe answer to mark:\n<<<\n$answer$\n>>>\n\n"
            + "Reply with JSON only: {\"pass\": true or false, \"reason\": \"one short sentence\"}. Pass it only if it does what a good answer does.";

    /**
     * B31: an AI check, where a second call (same connection, temperature 0) marks the answer against the test's words
     * on what a good answer does. Its cost counts to the skill, as the test's own call does.
     */
    private Map<String, Object> aiCheck(User u, String skill, String criteria, String answer, String connection) {
        Map<String, Object> def = new LinkedHashMap<>();
        def.put("prompt", MARKING); def.put("output", "json"); def.put("temperature", 0); def.put("max_tokens", 300);
        def.put("inputs", List.of(Map.of("name", "criteria"), Map.of("name", "answer")));
        Map<String, Object> got = runSkill(u, skill, def, new LinkedHashMap<>(Map.of("criteria", criteria, "answer", answer)), connection, new LinkedHashMap<>());
        Map<String, Object> r = new LinkedHashMap<>();
        if (got.get("json") instanceof Map<?, ?> j && j.get("pass") instanceof Boolean pass) {
            r.put("passed", pass);
            r.put("reason", pass ? "" : "AI check: " + (j.get("reason") == null ? "the answer does not do what a good one does" : j.get("reason")));
        } else { r.put("passed", false); r.put("reason", "AI check: the marking model did not answer pass or fail"); }
        return r;
    }

    /**
     * Asks a knowledge base: the best passages with their scores, and, when a model connection is chosen, the answer the
     * model gives from them only. {results: [{n, source, passage, score, text}], answer?, input_tokens?, output_tokens?}.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> ask(User u, String kbId, Map<String, Object> b, String ip) {
        ctx.require(u, "knowledge.manage", "ask knowledge bases from the page");
        Map<String, Object> kb = knowledge.byName(kbId);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("name", kb.get("name"));
        detail.put("connection", text(b.get("connection")));
        try {
            Map<String, Object> out = ask(u, kb, b);
            detail.put("connection", out.get("connection"));
            detail.put("passages", ((List<?>) out.getOrDefault("results", List.of())).size());
            ctx.audit(u.username(), "knowledge.ask", "knowledge_base", (String) kb.get("id"), detail, "ok", ip);
            return out;
        } catch (RuntimeException e) {
            failed(u, "knowledge.ask", "knowledge_base", (String) kb.get("id"), detail, e, ip);
            throw e;
        }
    }

    private Map<String, Object> ask(User u, Map<String, Object> kb, Map<String, Object> b) {
        String question = text(b.get("question"));
        if (question.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Type a question", "Ask what an agent would ask, such as How many days of leave do I get?");
        if (question.length() > 2000) throw new OoaException("CR.BAD_INPUT", "The question is up to 2,000 characters");
        int topK = b.get("top_k") instanceof Number n ? n.intValue() : 5;
        if (topK < 1 || topK > 20) throw new OoaException("CR.BAD_INPUT", "Passages is between 1 and 20");
        String asked = text(b.get("connection"));
        String connection = asked.isEmpty() ? null : pickConnection(u, asked, null);
        if (connection != null) aiOn();
        String name = (String) kb.get("name");
        // the toolkit fetches the base by name, as a run does; here it is read from this server's own copy
        Function<Map<String, Object>, Map<String, Object>> kbs = req -> {
            if (!name.equalsIgnoreCase(String.valueOf(req.get("name")).strip()) || !"fetch".equals(req.get("op")))
                throw new OoaException("CR.FORBIDDEN", "Only the knowledge base asked can be read here", "Ask one knowledge base at a time.");
            return knowledge.fetch(kb, req.get("sha256"), f -> ctx.mayView(u, f + "/_"));   // B25: only documents the person may see
        };
        Map<String, Object> out = new LinkedHashMap<>();
        // B4: the passages' real similarity (by meaning with embeddings, else the share of the question's words found),
        // weak ones marked, and the base's "no good match" cut-off: under it the model is not asked
        double cutoff = KnowledgeSettings.of(kb).minSimilarity();
        Map<String, Object> in = new HashMap<>();
        in.put("knowledge_base", name); in.put("top_k", topK); in.put("query", question);
        Map<String, Object> found = embeddingsVia(() -> run(u, null, Map.of(), KB_ASK, kbs, a -> ToolkitCall.run(ToolkitCall.KNOWLEDGE, "search", a, in)));
        List<Map<String, Object>> results = marked(found.get("results"), cutoff);
        double best = results.stream().mapToDouble(r -> ((Number) r.get("similarity")).doubleValue()).max().orElse(0);
        boolean noGoodMatch = results.isEmpty() || best < cutoff;
        out.put("results", results);
        out.put("min_similarity", cutoff);
        out.put("no_good_match", noGoodMatch);
        if (connection != null && !noGoodMatch) {
            Map<String, Object> ask = new HashMap<>();
            ask.put("knowledge_base", name); ask.put("top_k", topK); ask.put("question", question); ask.put("connection", connection); ask.put("provider", "openai");
            ask.put("max_tokens", 1024); ask.put("mask_pii", true); ask.put("timeout_seconds", 120); ask.put("min_score", java.math.BigDecimal.ZERO); ask.put("rerank", KnowledgeSettings.of(kb).rerank());
            Map<String, Object> r = embeddingsVia(() -> run(u, connection, Map.of(), KB_ASK, kbs, a -> ToolkitCall.run(ToolkitCall.KNOWLEDGE, "ask", a, ask)));
            out.put("results", marked(r.get("sources"), cutoff));
            out.put("answer", r.get("answer"));
            out.put("input_tokens", r.get("input_tokens"));
            out.put("output_tokens", r.get("output_tokens"));
        }
        out.put("connection", connection == null ? "" : connection);
        return out;
    }

    /** The passages with their similarity (the toolkit's, else its score) and whether each is under the cut-off. */
    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> marked(Object list, double cutoff) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (list instanceof List<?> l) for (Object o : l) {
            if (!(o instanceof Map<?, ?> p)) continue;
            Map<String, Object> m = new LinkedHashMap<>((Map<String, Object>) p);
            Object sim = m.get("similarity") instanceof Number n ? n : m.get("score");
            double v = sim instanceof Number n ? n.doubleValue() : 0;
            m.put("similarity", java.math.BigDecimal.valueOf(v).setScale(4, java.math.RoundingMode.HALF_UP));
            m.put("weak", v < cutoff);
            out.add(m);
        }
        return out;
    }

    /**
     * A base built with embeddings searches by meaning with the model connection saved in its index. That connection
     * must be one the person may use (the guardrails of run() refuse any other, and any address of the index's own);
     * said here in the words of the page.
     */
    private static Map<String, Object> embeddingsVia(Supplier<Map<String, Object>> search) {
        try {
            return search.get();
        } catch (OoaException e) {
            if (!"AI.MODEL_NOT_ALLOWED".equals(e.code()) && !("AI.NO_CONNECTION".equals(e.code()) && String.valueOf(e.getMessage()).startsWith("There is no model connection named")))
                throw e;
            throw new OoaException("AI.NO_CONNECTION", "This knowledge base searches by meaning with a model connection that is not available to you",
                "Ask an administrator to allow your role on the embedding connection the base was built with.");
        }
    }

    /** A try that failed, in the Audit Trail: what was tried and the error's code; never the values typed or the message. */
    private void failed(User u, String action, String type, String id, Map<String, Object> detail, RuntimeException e, String ip) {
        Map<String, Object> d = new LinkedHashMap<>(detail);
        d.put("error", e instanceof OoaException o ? o.code() : e.getClass().getSimpleName());
        try { ctx.audit(u.username(), action, type, id, d, "failed", ip); } catch (RuntimeException ignored) { /* the error the person sees stays the first one */ }
    }

    private static String text(Object o) { return o == null ? "" : String.valueOf(o).strip(); }

    void aiOn() {
        if (ctx.intSetting("ai_enabled") != 1)
            throw new OoaException("AI.DISABLED", "AI is switched off in One CommandCenter", "Ask an administrator to switch it on (Manage > Settings > AI).");
    }

    /** The connection to use: the one chosen, else the skill's own, else the person's default; it must be one their roles allow. */
    /** B27: the first connection of the skill's task name the person may use (its fallbacks next), else the skill's own. */
    @SuppressWarnings("unchecked")
    private String taskOrOwn(User u, Map<String, Object> def) {
        List<String> task = skills.taskConnections(def);
        if (task.isEmpty()) return pickConnection(u, "", text(def.get("connection")));
        List<String> mine = (List<String>) connections(u).get("connections");
        for (String c : task) if (mine.contains(c)) return c;
        throw new OoaException("AI.NO_CONNECTION", "None of the connections of the model name " + def.get("model_task") + " is available to you",
                "Choose a model connection in Try, or ask an administrator to allow your role on " + String.join(" or ", task) + ".");
    }

    private String pickConnection(User u, String chosen, String skillOwn) {
        Map<String, Object> c = connections(u);
        @SuppressWarnings("unchecked") List<String> names = (List<String>) c.get("connections");
        String name = !chosen.isEmpty() ? chosen : skillOwn != null && !skillOwn.isEmpty() ? skillOwn : String.valueOf(c.get("default"));
        if (names.isEmpty()) throw new OoaException("AI.NO_CONNECTION", "No One Model Connection is available to you", "An administrator adds one in One Model Connections, or allows your role on one.");
        if (name.isEmpty()) throw new OoaException("AI.NO_CONNECTION", "Choose a model connection to try it with", "Pick one in Model connection.");
        if (!names.contains(name)) throw new OoaException("AI.NO_CONNECTION", "The model connection " + name + " is not available to you", "Choose another one, or ask an administrator to allow your role on it.");
        return name;
    }

    /** Runs one toolkit action in a work folder of its own, with the person's connections, then records its model calls and removes the folder. */
    @SuppressWarnings("unchecked")
    Map<String, Object> run(User u, String connection, Map<String, Object> skillDefs, String recordedAs, Function<Map<String, Object>, Map<String, Object>> kbs,
                                    Function<ActionContext, Map<String, Object>> action) {
        Map<String, Object> allowed = ctx.modelConnectionsFor(ctx.rolesOf(u.username(), u.role()));
        List<Map<String, Object>> list = (List<Map<String, Object>>) allowed.getOrDefault("connections", List.of());
        // only the keys of the connections this person may use, and only during this call
        Set<String> keyRefs = new HashSet<>();
        for (Map<String, Object> c : list) if (c.get("api_key") instanceof Map<?, ?> k && k.get("$credential") instanceof String ref) keyRefs.add(ref);
        Object vault = ToolkitCall.vault(ref -> {
            if (!keyRefs.contains(ref)) throw new OoaException("AI.KEY_REFUSED", "Only a model connection's own key can be read here", "Nothing to do; only the model connection reads its own key.");
            return new SecureString(ctx.systemCredential(ref), ref, false);
        });
        Path work;
        try { work = Files.createDirectories(ctx.dataDir().resolve("ai-try").resolve(id("try"))); }
        catch (IOException e) { throw new OoaException("AI.WORKDIR", "Cannot prepare the try: " + e.getMessage(), "Check that the server's data folder has space and that the service account may read and write there."); }
        Map<String, Object> services = new HashMap<>();
        Object def = connection != null ? connection : allowed.get("default");
        services.put("model_connections", (Supplier<Object>) () -> Map.of("default", def == null ? "" : def, "connections", list));
        services.put("vault", vault);
        services.put("prompt_skills", (Supplier<Object>) () -> skillDefs);
        if (kbs != null) services.put("knowledge_bases", kbs);
        // review of F14: every model call of the try, an index's embeddings too, goes through one of the person's own
        // connections (by name; an address or a connection an index names is refused before any call), and none at all
        // while AI is switched off
        List<String> names = new ArrayList<>();
        for (Map<String, Object> c : list) names.add(String.valueOf(c.get("name")));
        Map<String, Object> guard = new HashMap<>();
        guard.put("name", "your model connections");
        guard.put("models", names.isEmpty() ? List.of("\u0000none") : names);
        if (ctx.intSetting("ai_enabled") != 1) guard.put("disabled", true);
        if (ctx.intSetting("ai_log_content") == 1) guard.put("log_content", true);
        services.put("ai_guardrails", (Supplier<Object>) () -> guard);
        ActionContext a = new ActionContext(null, "try", null, work, new HashMap<>(), services, new AtomicBoolean(), List::of, null);
        try {
            return action.apply(a);
        } finally {
            record(u, work.resolve("ai-governance.jsonl"), recordedAs);
            try (var files = Files.walk(work)) { files.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); } catch (IOException ignored) { }
        }
    }

    private void record(User u, Path log, String recordedAs) {
        if (!Files.exists(log)) return;
        try {
            List<Object> calls = new ArrayList<>();
            for (String line : Files.readAllLines(log, StandardCharsets.UTF_8)) if (!line.isBlank()) calls.add(JsonLite.parse(line));
            Map<String, Object> run = new HashMap<>();
            run.put("id", null);
            run.put("bot_path", recordedAs);
            run.put("requested_by", u.username());
            ctx.recordAiCalls(run, calls);
        } catch (IOException | RuntimeException ignored) { /* governance logging never breaks the try */ }
    }
}
