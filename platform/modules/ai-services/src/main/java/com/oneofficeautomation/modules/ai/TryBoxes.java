package com.oneofficeautomation.modules.ai;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import static com.oneofficeautomation.controlroom.module.ModuleContext.id;

import com.oneofficeautomation.packages.AiSkillsPackage;
import com.oneofficeautomation.packages.KnowledgePackage;
import com.oneofficeautomation.runner.CredentialVault;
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
 * AI governance and every try in the Audit Trail (which skill or base, which connection; never the values typed).
 */
public final class TryBoxes {
    static final String SKILL_TRY = "Prompt Skill try";
    static final String KB_ASK = "Knowledge base ask";
    private final ModuleContext ctx;
    private final PromptSkills skills;
    private final KnowledgeBases knowledge;

    public TryBoxes(ModuleContext ctx, PromptSkills skills, KnowledgeBases knowledge) { this.ctx = ctx; this.skills = skills; this.knowledge = knowledge; }

    /** The model connections the person may try with (their roles decide) and the default one: {connections: [names], default}. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> connections(User u) {
        Map<String, Object> c = ctx.modelConnectionsFor(ctx.rolesOf(u.username(), u.role()));
        List<String> names = new ArrayList<>();
        for (Map<String, Object> m : (List<Map<String, Object>>) c.getOrDefault("connections", List.of())) names.add(String.valueOf(m.get("name")));
        Object def = c.get("default");
        return Map.of("connections", names, "default", def == null || !names.contains(String.valueOf(def)) ? "" : String.valueOf(def));
    }

    /** Runs a skill once with the values typed: {text, json?, input_tokens, output_tokens, sources, version, connection}. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> trySkill(User u, String name, Map<String, Object> b, String ip) {
        ctx.require(u, "skills.manage", "try Prompt Skills");
        Map<String, Object> s = skills.get(u, name, null);   // the skill must be one the person may see
        Map<String, Object> def = (Map<String, Object>) s.get("definition");
        Map<String, Object> values = new LinkedHashMap<>();
        if (b.get("values") instanceof Map<?, ?> v) for (Map.Entry<?, ?> e : v.entrySet()) values.put(String.valueOf(e.getKey()), e.getValue() == null ? "" : e.getValue());
        String connection = pickConnection(u, text(b.get("connection")), text(def.get("connection")));
        aiOn();
        String skill = (String) s.get("name");
        Map<String, Object> r = run(u, connection, Map.of(skill, def), SKILL_TRY, null, a ->
            new AiSkillsPackage().run(a, skill, values, connection, null, null, null, null, null, null, null, true, 120, null, null, null));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("text", r.get("text"));
        if (r.get("json") != null) out.put("json", r.get("json"));
        out.put("input_tokens", r.get("input_tokens"));
        out.put("output_tokens", r.get("output_tokens"));
        out.put("sources", r.getOrDefault("sources", List.of()));
        out.put("version", s.get("version"));
        out.put("connection", connection);
        ctx.audit(u.username(), "skill.try", "skill", skill, Map.of("version", s.get("version"), "connection", connection), "ok", ip);
        return out;
    }

    /**
     * Asks a knowledge base: the best passages with their scores, and, when a model connection is chosen, the answer the
     * model gives from them only. {results: [{n, source, passage, score, text}], answer?, input_tokens?, output_tokens?}.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> ask(User u, String kbId, Map<String, Object> b, String ip) {
        ctx.require(u, "knowledge.manage", "ask knowledge bases from the page");
        Map<String, Object> kb = knowledge.byName(kbId);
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
            return knowledge.fetch(kb, req.get("sha256"));
        };
        Map<String, Object> out = new LinkedHashMap<>();
        if (connection == null) {
            Map<String, Object> r = run(u, null, Map.of(), KB_ASK, kbs, a -> new KnowledgePackage().search(a, null, question, topK, null, null, name));
            out.put("results", r.get("results"));
        } else {
            Map<String, Object> r = run(u, connection, Map.of(), KB_ASK, kbs, a ->
                new KnowledgePackage().ask(a, null, question, topK, connection, "openai", null, null, null, null, 1024, true, 120, name));
            out.put("results", r.get("sources"));
            out.put("answer", r.get("answer"));
            out.put("input_tokens", r.get("input_tokens"));
            out.put("output_tokens", r.get("output_tokens"));
        }
        out.put("connection", connection == null ? "" : connection);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("name", name);
        detail.put("connection", connection == null ? "" : connection);
        detail.put("passages", ((List<?>) out.getOrDefault("results", List.of())).size());
        ctx.audit(u.username(), "knowledge.ask", "knowledge_base", (String) kb.get("id"), detail, "ok", ip);
        return out;
    }

    private static String text(Object o) { return o == null ? "" : String.valueOf(o).strip(); }

    private void aiOn() {
        if (ctx.intSetting("ai_enabled") != 1)
            throw new OoaException("AI.DISABLED", "AI is switched off in One CommandCenter", "Ask an administrator to switch it on (Manage > Settings > AI).");
    }

    /** The connection to use: the one chosen, else the skill's own, else the person's default; it must be one their roles allow. */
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
    private Map<String, Object> run(User u, String connection, Map<String, Object> skillDefs, String recordedAs, Function<Map<String, Object>, Map<String, Object>> kbs,
                                    Function<ActionContext, Map<String, Object>> action) {
        Map<String, Object> allowed = ctx.modelConnectionsFor(ctx.rolesOf(u.username(), u.role()));
        List<Map<String, Object>> list = (List<Map<String, Object>>) allowed.getOrDefault("connections", List.of());
        // only the keys of the connections this person may use, and only during this call
        Set<String> keyRefs = new HashSet<>();
        for (Map<String, Object> c : list) if (c.get("api_key") instanceof Map<?, ?> k && k.get("$credential") instanceof String ref) keyRefs.add(ref);
        CredentialVault vault = (ref, principal) -> {
            if (!keyRefs.contains(ref)) throw new OoaException("AI.KEY_REFUSED", "Only a model connection's own key can be read here", "Nothing to do; only the model connection reads its own key.");
            return new SecureString(ctx.systemCredential(ref), ref, false);
        };
        Path work;
        try { work = Files.createDirectories(ctx.dataDir().resolve("ai-try").resolve(id("try"))); }
        catch (IOException e) { throw new OoaException("AI.WORKDIR", "Cannot prepare the try: " + e.getMessage(), "Check that the server's data folder has space and that the service account may read and write there."); }
        Map<String, Object> services = new HashMap<>();
        Object def = connection != null ? connection : allowed.get("default");
        services.put("model_connections", (Supplier<Object>) () -> Map.of("default", def == null ? "" : def, "connections", list));
        services.put("vault", vault);
        services.put("prompt_skills", (Supplier<Object>) () -> skillDefs);
        if (kbs != null) services.put("knowledge_bases", kbs);
        Map<String, Object> guard = new HashMap<>();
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
