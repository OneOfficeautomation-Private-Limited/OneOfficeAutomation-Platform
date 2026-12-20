package com.oneofficeautomation.modules.ai;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

import static com.oneofficeautomation.controlroom.module.ModuleContext.*;

/**
 * Prompt Skills kept in One CommandCenter: named, reviewed prompt templates ({system, prompt, connection, output,
 * temperature, inputs}) that agents run with ooa.ai_skills/run. Each save is a new version. A skill is private to its
 * owner until shared; templates are starting points people copy. Runs receive the skills their agents name (shared
 * ones, and the owner's own private ones).
 * <p>Upgrade review 20 Dec 2026: a display name beside the code name (B20); structured inputs (B9), declared outputs
 * (B8), a Safety section (B11) and guardrails (B19) in the definition; a live version agents get, which follows the
 * newest until someone chooses one, and versions an agent pins by naming the skill NAME@VERSION (B12); sharing with
 * roles, teams, people and folders (B14); duplicate, export and import (B13); tests (B7).
 */
public final class PromptSkills {
    static final int MAX_DEFINITION = 100_000;
    static final List<String> INPUT_TYPES = List.of("text", "number", "boolean", "list", "dictionary", "file", "image", "any");
    static final String EXPORT_FORMAT = "ooa-prompt-skill";
    private final ModuleContext ctx;
    private final Db db;
    final SkillMeta meta;
    final SkillSharing sharing;
    final SkillTests tests;
    final SkillUsage usage;
    final SkillSafety safety;
    GuardrailSets guardrails;
    SkillTemplates gallery = new SkillTemplates();

    public PromptSkills(ModuleContext ctx) {
        this.ctx = ctx; this.db = ctx.db();
        this.meta = new SkillMeta(db); this.sharing = new SkillSharing(ctx); this.tests = new SkillTests(db); this.usage = new SkillUsage(ctx); this.safety = new SkillSafety(db);
        this.guardrails = new GuardrailSets(ctx);
    }

    /** Starting points shipped with the product (our own wording); the gallery's registry holds them and any a module adds. */
    public static List<Map<String, Object>> builtInTemplates() { return new SkillTemplates().all(); }

    static String checkName(String name) {
        String n = name == null ? "" : name.trim();
        if (!n.matches("^[A-Za-z0-9_-]{1,80}$")) throw new OoaException("CR.BAD_INPUT", "Skill names use letters, digits, - and _ (up to 80)");
        return n;
    }

    private boolean visible(User by, Map<String, Object> s, List<String> share) {
        return Boolean.TRUE.equals(s.get("shared")) || Boolean.TRUE.equals(s.get("template")) || by.username().equals(s.get("owner")) || ctx.can(by, "skills.all")
            || sharing.allows(by, share);
    }

    private boolean visible(User by, Map<String, Object> s) {
        return visible(by, s, List.of()) || sharing.allows(by, sharedWith(String.valueOf(s.get("name"))));
    }

    @SuppressWarnings("unchecked")
    private List<String> sharedWith(String name) { return (List<String>) meta.of(name).get("share"); }

    private boolean mayChange(User by, Map<String, Object> s) { return by.username().equals(s.get("owner")) || ctx.can(by, "skills.all"); }

    /** The list: each skill with its display name, model, live version, sharing, use in the last 30 days and last test. */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> list(User by) {
        ctx.require(by, "skills.view", "view Prompt Skills");
        Map<String, Map<String, Object>> metas = meta.all();
        Map<String, int[]> recent = usage.recent();
        Map<String, Map<String, Object>> lastTests = tests.latestBySkill();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> s : db.query("SELECT name, description, definition, version, shared, template, owner, updated, updated_by FROM prompt_skills ORDER BY name")) {
            String name = String.valueOf(s.get("name"));
            Map<String, Object> m = metas.getOrDefault(name, Map.of());
            List<String> share = (List<String>) m.getOrDefault("share", List.of());
            if (!visible(by, s, share)) continue;
            Map<String, Object> row = new LinkedHashMap<>(s);
            row.remove("definition");
            Map<String, Object> def;
            try { def = (Map<String, Object>) JsonLite.parse(String.valueOf(s.get("definition"))); } catch (RuntimeException e) { def = Map.of(); }
            row.put("display_name", m.getOrDefault("display_name", ""));
            row.put("live_version", m.get("live_version"));
            row.put("share", share);
            row.put("connection", def.get("connection") == null ? "" : def.get("connection"));
            row.put("model_task", def.get("model_task") == null ? "" : def.get("model_task"));
            row.put("output", def.getOrDefault("output", "text"));
            row.put("guardrail", def.get("guardrail") == null ? "" : def.get("guardrail"));
            int[] u = recent.getOrDefault(name, new int[]{0, 0});
            row.put("runs_30d", u[0]);
            row.put("agents_30d", u[1]);
            row.put("last_test", lastTests.get(name));
            out.add(row);
        }
        return out;
    }

    /** The template gallery: the registry's templates, then the skills saved as templates, each with a category. */
    public List<Map<String, Object>> templates(User by) {
        ctx.require(by, "skills.view", "view Prompt Skills");
        List<Map<String, Object>> out = new ArrayList<>(gallery.all());
        for (Map<String, Object> s : db.query("SELECT name, description, definition FROM prompt_skills WHERE template = TRUE ORDER BY name")) {
            Map<String, Object> m = new LinkedHashMap<>(s);
            m.put("definition", JsonLite.parse((String) s.get("definition")));
            Object title = meta.of(String.valueOf(s.get("name"))).get("display_name");
            if (title != null && !String.valueOf(title).isBlank()) m.put("title", title);
            m.put("category", "Your organisation");
            m.put("built_in", false);
            out.add(m);
        }
        return out;
    }

    private Map<String, Object> row(User by, String name) {
        Map<String, Object> s = db.one("SELECT * FROM prompt_skills WHERE name = ?", checkName(name));
        if (s == null || !visible(by, s)) throw notFound("Prompt Skill " + name);
        return s;
    }

    private Map<String, Object> owned(User by, String name, String what) {
        ctx.require(by, "skills.manage", "change Prompt Skills");
        Map<String, Object> s = db.one("SELECT * FROM prompt_skills WHERE name = ?", checkName(name));
        if (s == null) throw notFound("Prompt Skill " + name);
        if (!mayChange(by, s)) throw denied(what);
        return s;
    }

    /** The definition of one version (null: the newest), as saved. */
    @SuppressWarnings("unchecked")
    Map<String, Object> definitionOf(Map<String, Object> s, Integer version) {
        String def = (String) s.get("definition");
        if (version != null && version != ((Number) s.get("version")).intValue()) {
            Map<String, Object> v = db.one("SELECT definition FROM prompt_skill_versions WHERE name = ? AND version = ?", s.get("name"), version);
            if (v == null) throw notFound("Version " + version + " of " + s.get("name"));
            def = (String) v.get("definition");
        }
        return (Map<String, Object>) JsonLite.parse(def);
    }

    /** The version agents that name no version get: the one chosen as live, else the newest. */
    int liveVersion(Map<String, Object> s) {
        Object live = meta.of(String.valueOf(s.get("name"))).get("live_version");
        return live instanceof Number n ? n.intValue() : ((Number) s.get("version")).intValue();
    }

    public Map<String, Object> get(User by, String name, Integer version) {
        ctx.require(by, "skills.view", "view Prompt Skills");
        Map<String, Object> s = row(by, name);
        Map<String, Object> out = new LinkedHashMap<>(s);
        out.put("definition", definitionOf(s, version));
        if (version != null) out.put("version", version);
        out.put("newest_version", s.get("version"));
        Map<String, Object> m = meta.of(String.valueOf(s.get("name")));
        out.put("display_name", m.get("display_name"));
        out.put("live_version", m.get("live_version"));
        out.put("live", liveVersion(s));
        out.put("share", m.get("share"));
        out.put("may_change", ctx.can(by, "skills.manage") && mayChange(by, s));
        Map<Integer, Map<String, Object>> tested = tests.latestByVersion(String.valueOf(s.get("name")));
        List<Map<String, Object>> versions = new ArrayList<>();
        for (Map<String, Object> v : db.query("SELECT version, updated, updated_by, comment FROM prompt_skill_versions WHERE name = ? ORDER BY version DESC", s.get("name"))) {
            Map<String, Object> x = new LinkedHashMap<>(v);
            x.put("test", tested.get(((Number) v.get("version")).intValue()));
            versions.add(x);
        }
        out.put("versions", versions);
        return out;
    }

    @SuppressWarnings("unchecked")
    static void checkDefinition(Object d) {
        if (!(d instanceof Map<?, ?> m) || !(m.get("prompt") instanceof String p) || p.isBlank())
            throw new OoaException("CR.BAD_INPUT", "A skill needs at least a prompt", "For example {\"prompt\": \"Summarise: $text$\"}.");
        Object out = m.get("output");
        if (out != null && !"text".equals(out) && !"json".equals(out)) throw new OoaException("CR.BAD_INPUT", "output is text or json");
        if (m.get("temperature") != null && !(m.get("temperature") instanceof Number)) throw new OoaException("CR.BAD_INPUT", "temperature is a number");
        if (m.get("inputs") != null) {
            if (!(m.get("inputs") instanceof List<?> ins)) throw new OoaException("CR.BAD_INPUT", "inputs is a list of {name, type, required, example, description, default}");
            Set<String> seen = new HashSet<>();
            for (Object i : ins) {
                if (!(i instanceof Map<?, ?> im) || !(im.get("name") instanceof String n) || !n.matches("[A-Za-z_][A-Za-z0-9_]{0,79}"))
                    throw new OoaException("CR.BAD_INPUT", "Each input has a name of letters, digits and _ (up to 80), starting with a letter or _");
                if (!seen.add(n)) throw new OoaException("CR.BAD_INPUT", "The input " + n + " is listed twice");
                if (im.get("type") != null && !INPUT_TYPES.contains(String.valueOf(im.get("type")))) throw new OoaException("CR.BAD_INPUT", "An input's type is one of " + String.join(", ", INPUT_TYPES));
                if (im.get("required") != null && !(im.get("required") instanceof Boolean)) throw new OoaException("CR.BAD_INPUT", "An input's required is true or false");
            }
        }
        if (m.get("knowledge") != null) {
            if (!(m.get("knowledge") instanceof Map<?, ?> k) || !(k.get("index") instanceof String ix && !ix.isBlank() || k.get("base") instanceof String kb && !kb.isBlank()))
                throw new OoaException("CR.BAD_INPUT", "knowledge is {\"base\": \"HR policies\"} or {\"index\": \"knowledge/policies.json\"}, with \"top_k\": 4 and \"query\": \"...\"");
            if (k.get("top_k") != null && (!(k.get("top_k") instanceof Number t) || t.intValue() < 1 || t.intValue() > 20)) throw new OoaException("CR.BAD_INPUT", "knowledge top_k is between 1 and 20");
            if (k.get("query") != null && !(k.get("query") instanceof String)) throw new OoaException("CR.BAD_INPUT", "knowledge query is text");
        }
        if (m.get("guardrail") != null && (!(m.get("guardrail") instanceof String g) || g.length() > 80)) throw new OoaException("CR.BAD_INPUT", "guardrail is the name of guardrails");
        if (m.get("connection") != null && !(m.get("connection") instanceof String)) throw new OoaException("CR.BAD_INPUT", "connection is the name of a model connection");
        if (m.get("model_task") != null && (!(m.get("model_task") instanceof String t) || t.length() > 80)) throw new OoaException("CR.BAD_INPUT", "model_task is the name of a model task");
        if (m.get("as_tool") != null && !(m.get("as_tool") instanceof Boolean)) throw new OoaException("CR.BAD_INPUT", "as_tool is true or false");
        SkillOutputs.check(m);
        SkillSafety.check(m);
        if (JsonLite.write(d).length() > MAX_DEFINITION) throw new OoaException("CR.TOO_LARGE", "A skill is at most " + MAX_DEFINITION + " characters", "Shorten the skill's instructions.");
    }

    /** A guardrail a definition names must exist when it is saved (a later deletion is refused while skills use it). */
    private void checkGuardrail(Object d) {
        if (d instanceof Map<?, ?> m && m.get("guardrail") instanceof String g && !g.isBlank() && guardrails.rules(g) == null)
            throw new OoaException("CR.NOT_FOUND", "There are no guardrails called '" + g + "'", "Choose guardrails from the list, or make them under Guardrails first.");
    }

    /** Creates the skill or saves a new version of it. Only the owner (or someone with skills.all) changes a skill. */
    public Map<String, Object> save(User by, String name, Map<String, Object> b, String ip) {
        ctx.require(by, "skills.manage", "change Prompt Skills");
        String n = checkName(name);
        Object def = b.get("definition");
        checkDefinition(def);
        checkGuardrail(def);
        if (def instanceof Map<?, ?> dm) taskConnections((Map<String, Object>) dm);   // B27: a task name must exist when saved
        String json = JsonLite.write(def);
        boolean shared = Boolean.TRUE.equals(b.get("shared")), template = Boolean.TRUE.equals(b.get("template"));
        if (template && !ctx.can(by, "skills.all")) throw denied("publish skill templates");
        String display = b.containsKey("display_name") ? SkillMeta.checkDisplay(b.get("display_name")) : null;
        List<String> share = b.containsKey("share") ? sharing.check(b.get("share")) : null;
        Object description = b.get("description");
        if (description != null && String.valueOf(description).length() > 500) throw new OoaException("CR.BAD_INPUT", "The description is up to 500 characters");
        Map<String, Object> r = db.tx(() -> {
            Map<String, Object> old = db.one("SELECT owner, version FROM prompt_skills WHERE name = ?", n);
            int v;
            if (old == null) {
                v = 1;
                db.update("INSERT INTO prompt_skills (name, description, definition, version, shared, template, created, updated, updated_by, owner) VALUES (?,?,?,?,?,?,?,?,?,?)",
                        n, description, json, v, shared, template, now(), now(), by.username(), by.username());
            } else {
                if (!by.username().equals(old.get("owner")) && !ctx.can(by, "skills.all")) throw denied("change a skill someone else owns");
                v = ((Number) old.get("version")).intValue() + 1;
                db.update("UPDATE prompt_skills SET description = ?, definition = ?, version = ?, shared = ?, template = ?, updated = ?, updated_by = ? WHERE name = ?",
                        description, json, v, shared, template, now(), by.username(), n);
            }
            db.update("INSERT INTO prompt_skill_versions (name, version, definition, updated, updated_by, comment) VALUES (?,?,?,?,?,?)", n, v, json, now(), by.username(), cut(b.get("comment"), 500));
            if (display != null) meta.setDisplay(n, display);
            if (share != null) meta.setShare(n, share);
            if (b.get("test_run") instanceof String run) tests.attach(n, run, v, by.username());
            return Map.of("name", (Object) n, "version", v);
        });
        Map<String, Object> detail = new LinkedHashMap<>(Map.of("version", r.get("version"), "shared", shared, "template", template));
        if (share != null) detail.put("share", share);
        ctx.audit(by.username(), "skill.save", "skill", n, detail, "ok", ip);
        return r;
    }

    private static String cut(Object o, int max) {
        if (o == null) return null;
        String s = String.valueOf(o);
        return s.length() > max ? s.substring(0, max) : s;
    }

    /** A new private skill from a template (built-in or saved). */
    @SuppressWarnings("unchecked")
    public Map<String, Object> fromTemplate(User by, String template, String name, String ip) {
        for (Map<String, Object> t : templates(by))
            if (t.get("name").equals(template)) {
                Map<String, Object> b = new HashMap<>(Map.of("description", t.getOrDefault("description", ""), "definition", t.get("definition"), "comment", "From template " + template));
                if (t.get("title") != null) b.put("display_name", t.get("title"));
                return save(by, name, b, ip);
            }
        throw notFound("Template " + template);
    }

    /** B12: the version agents that name no version get; null follows the newest (as before). */
    public Map<String, Object> setLive(User by, String name, Object version, String ip) {
        Map<String, Object> s = owned(by, name, "choose the live version of a skill someone else owns");
        Integer v = null;
        if (version != null) {
            if (!(version instanceof Number num)) throw new OoaException("CR.BAD_INPUT", "The live version is a version number, or none to follow the newest");
            v = num.intValue();
            if (db.one("SELECT version FROM prompt_skill_versions WHERE name = ? AND version = ?", s.get("name"), v) == null) throw notFound("Version " + v + " of " + s.get("name"));
        }
        meta.setLive(String.valueOf(s.get("name")), v);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("live_version", v == null ? "newest" : v);
        ctx.audit(by.username(), "skill.live", "skill", String.valueOf(s.get("name")), d, "ok", ip);
        return Map.of("name", s.get("name"), "live", v == null ? s.get("version") : v, "follows_newest", v == null);
    }

    /** B12: an earlier version saved again as the newest, so nothing is lost; the live version follows the rules above. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> restore(User by, String name, Object version, String ip) {
        Map<String, Object> s = owned(by, name, "restore a skill someone else owns");
        if (!(version instanceof Number num)) throw new OoaException("CR.BAD_INPUT", "Say which version to restore");
        Map<String, Object> def = definitionOf(s, num.intValue());
        Map<String, Object> b = new HashMap<>();
        b.put("description", s.get("description")); b.put("definition", def); b.put("shared", s.get("shared")); b.put("template", s.get("template"));
        b.put("comment", "Restored from version " + num.intValue());
        return save(by, name, b, ip);
    }

    /** B14: who the skill is shared with: everyone (shared) and chosen roles, teams, people and folders. */
    public Map<String, Object> setSharing(User by, String name, Map<String, Object> b, String ip) {
        Map<String, Object> s = owned(by, name, "share a skill someone else owns");
        List<String> share = sharing.check(b.get("share"));
        boolean shared = Boolean.TRUE.equals(b.get("shared"));
        db.update("UPDATE prompt_skills SET shared = ?, updated = ?, updated_by = ? WHERE name = ?", shared, now(), by.username(), s.get("name"));
        meta.setShare(String.valueOf(s.get("name")), share);
        ctx.audit(by.username(), "skill.share", "skill", String.valueOf(s.get("name")), Map.of("shared", shared, "share", share), "ok", ip);
        return Map.of("name", s.get("name"), "shared", shared, "share", share);
    }

    /** B13: a private copy under a new name, with the original's newest definition and tests. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> duplicate(User by, String name, Map<String, Object> b, String ip) {
        ctx.require(by, "skills.manage", "change Prompt Skills");
        Map<String, Object> s = row(by, name);
        String to = checkName(String.valueOf(b.get("name")));
        if (db.one("SELECT name FROM prompt_skills WHERE name = ?", to) != null) throw new OoaException("CR.CONFLICT", "A skill is already called " + to, "Choose another name.");
        Map<String, Object> copy = new HashMap<>();
        copy.put("description", s.get("description")); copy.put("definition", definitionOf(s, null)); copy.put("comment", "Copy of " + s.get("name"));
        String display = String.valueOf(meta.of(String.valueOf(s.get("name"))).get("display_name"));
        copy.put("display_name", b.get("display_name") != null ? b.get("display_name") : display.isBlank() ? "" : "Copy of " + display);
        Map<String, Object> r = save(by, to, copy, ip);
        List<Map<String, Object>> cases = tests.cases(String.valueOf(s.get("name")));
        if (!cases.isEmpty()) tests.replace(to, cases);
        return r;
    }

    /** B13/X5: one JSON file with everything needed to make the skill in another One CommandCenter (Dev to Production). */
    public Map<String, Object> export(User by, String name, String ip) {
        Map<String, Object> s = row(by, name);
        Map<String, Object> m = meta.of(String.valueOf(s.get("name")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("format", EXPORT_FORMAT); out.put("format_version", 1);
        out.put("name", s.get("name")); out.put("display_name", m.get("display_name"));
        out.put("description", s.get("description") == null ? "" : s.get("description"));
        out.put("version", liveVersion(s));
        out.put("definition", definitionOf(s, liveVersion(s)));
        out.put("tests", tests.cases(String.valueOf(s.get("name"))).stream().map(c -> { Map<String, Object> x = new LinkedHashMap<>(c); x.remove("id"); return (Object) x; }).toList());
        out.put("exported", now().toString());
        ctx.audit(by.username(), "skill.export", "skill", String.valueOf(s.get("name")), Map.of("version", out.get("version")), "ok", ip);
        return out;
    }

    /**
     * B13/X5: makes a skill from an exported file, or a new version of it when it exists and the person may change it.
     * Sharing is never imported: the skill starts private (or keeps its sharing), as the people differ between places.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> importSkill(User by, Map<String, Object> b, String ip) {
        ctx.require(by, "skills.manage", "change Prompt Skills");
        Object f = b.get("file");
        if (f instanceof String md) f = SkillFiles.fromMarkdown(md);   // B37: a SKILL.md file
        if (!(f instanceof Map<?, ?> file) || !EXPORT_FORMAT.equals(file.get("format")))
            throw new OoaException("CR.BAD_INPUT", "This is not a Prompt Skill file", "Choose a file made with Export on a skill's menu.");
        String name = checkName(b.get("name") instanceof String n && !n.isBlank() ? n : String.valueOf(file.get("name")));
        Map<String, Object> existing = db.one("SELECT shared, template FROM prompt_skills WHERE name = ?", name);
        Map<String, Object> save = new HashMap<>();
        save.put("description", file.get("description")); save.put("definition", file.get("definition"));
        save.put("comment", "Imported" + (file.get("version") != null ? " (version " + file.get("version") + " where it was exported)" : ""));
        if (file.get("display_name") != null) save.put("display_name", file.get("display_name"));
        if (existing != null) { save.put("shared", existing.get("shared")); save.put("template", existing.get("template")); }
        Map<String, Object> r = save(by, name, save, ip);
        if (file.get("tests") instanceof List<?> l && !l.isEmpty()) tests.replace(name, l);
        ctx.audit(by.username(), "skill.import", "skill", name, Map.of("version", r.get("version"), "new", existing == null), "ok", ip);
        Map<String, Object> out = new LinkedHashMap<>(r);
        out.put("created", existing == null);
        return out;
    }

    public void delete(User by, String name, String ip) {
        ctx.require(by, "skills.manage", "change Prompt Skills");
        String n = checkName(name);
        Map<String, Object> s = db.one("SELECT owner FROM prompt_skills WHERE name = ?", n);
        if (s == null) throw notFound("Prompt Skill " + n);
        if (!by.username().equals(s.get("owner")) && !ctx.can(by, "skills.all")) throw denied("delete a skill someone else owns");
        db.tx(() -> {
            db.update("DELETE FROM prompt_skill_versions WHERE name = ?", n);
            db.update("DELETE FROM prompt_skills WHERE name = ?", n);
            meta.delete(n);
            tests.delete(n);
            return null;
        });
        ctx.audit(by.username(), "skill.delete", "skill", n, null, "ok", ip);
    }

    // ------------------------------------------------------------------ tests (B7)

    public List<Map<String, Object>> tests(User by, String name) { ctx.require(by, "skills.view", "view Prompt Skills"); return tests.cases(String.valueOf(row(by, name).get("name"))); }

    public List<Map<String, Object>> saveTests(User by, String name, Map<String, Object> b, String ip) {
        Map<String, Object> s = owned(by, name, "change the tests of a skill someone else owns");
        List<Map<String, Object>> out = tests.replace(String.valueOf(s.get("name")), b.get("tests"));
        ctx.audit(by.username(), "skill.tests", "skill", String.valueOf(s.get("name")), Map.of("tests", out.size()), "ok", ip);
        return out;
    }

    public List<Map<String, Object>> testRuns(User by, String name) { ctx.require(by, "skills.view", "view Prompt Skills"); return tests.runs(String.valueOf(row(by, name).get("name")), 20); }

    public Map<String, Object> testRun(User by, String name, String id) { ctx.require(by, "skills.view", "view Prompt Skills"); return tests.run(String.valueOf(row(by, name).get("name")), id); }

    public List<Map<String, Object>> calls(User by, String name) { ctx.require(by, "skills.view", "view Prompt Skills"); return usage.calls(by, String.valueOf(row(by, name).get("name"))); }

    public Map<String, Object> usedBy(User by, String name) { ctx.require(by, "skills.view", "view Prompt Skills"); return usage.usedBy(by, String.valueOf(row(by, name).get("name"))); }

    /** The skill as runs and tries get it: guardrails applied. */
    Map<String, Object> effective(Map<String, Object> definition) {
        Map<String, Object> eff = guardrails.apply(definition);
        List<String> task = taskConnections(definition);
        if (task.isEmpty()) return eff;
        // B27: a task name is turned into the connection it is mapped to now, so switching the model needs no skill change
        Map<String, Object> out = new LinkedHashMap<>(eff);
        out.put("connection", task.get(0));   // a run then falls back as that connection's own fallback says (LlmClient.chat)
        return out;
    }

    /**
     * B27: the connections a skill's model task name stands for, the main one first, then its fallbacks; empty when the
     * skill names no task. A task name that no longer exists stops the run with the reason.
     */
    @SuppressWarnings("unchecked")
    List<String> taskConnections(Map<String, Object> definition) {
        if (!(definition.get("model_task") instanceof String t) || t.isBlank()) return List.of();
        for (Map<String, Object> a : ctx.modelAliases())
            if (t.equals(a.get("alias"))) {
                List<String> out = new ArrayList<>();
                if (a.get("connection") instanceof String c && !c.isBlank()) out.add(c);
                if (a.get("fallbacks") instanceof List<?> f) for (Object x : f) if (x != null && !out.contains(String.valueOf(x))) out.add(String.valueOf(x));
                if (out.isEmpty()) break;
                return out;
            }
        throw new OoaException("AI.NO_MODEL_TASK", "There is no model name '" + t + "'", "An administrator adds it under Connections > Model names, or choose another one in the skill.");
    }

    /** For a Try or a test: the skill's row as the person may see it. */
    Map<String, Object> forTry(User by, String name) { return row(by, name); }

    /** Every skill row, for the MCP tools' names (B38); who may use each is checked when tools are listed or called. */
    List<Map<String, Object>> allForTools() { return db.query("SELECT * FROM prompt_skills ORDER BY name"); }

    /**
     * The skills a run may use, as {name: definition}: those its agents name in ooa.ai_skills steps, each at its live
     * version, or at the version a step pins (NAME@VERSION, sent under that key). When a step names the skill through
     * a variable, or lists skills, every skill the run's person may use is sent. Guardrails are applied; a skill over
     * its monthly cost cap fails the run before it starts.
     */
    @SuppressWarnings("unchecked")
    Map<String, Object> forJob(Map<String, Object> flow, Map<String, Object> bundle, String principal) {
        Set<String> named = new TreeSet<>();
        boolean any[] = {false};
        List<Object> flows = new ArrayList<>(List.of(flow));
        if (bundle != null) flows.addAll(bundle.values());
        for (Object f : flows) walk(f, named, any);
        if (named.isEmpty() && !any[0]) return Map.of();
        Map<String, Map<String, Object>> metas = meta.all();
        Map<String, Object> out = new TreeMap<>();
        for (Map<String, Object> s : db.query("SELECT name, definition, version, shared, owner FROM prompt_skills")) {
            String n = (String) s.get("name");
            List<String> share = (List<String>) metas.getOrDefault(n, Map.of()).getOrDefault("share", List.of());
            boolean namedHere = named.contains(n) || named.stream().anyMatch(x -> x.startsWith(n + "@"));
            if (!any[0] && !namedHere) continue;
            if (!Boolean.TRUE.equals(s.get("shared")) && !String.valueOf(principal).equals(s.get("owner")) && !sharing.allowsRunAs(principal, share)) continue;
            Object live = metas.getOrDefault(n, Map.of()).get("live_version");
            try {
                Map<String, Object> def = live instanceof Number lv ? definitionOf(s, lv.intValue()) : (Map<String, Object>) JsonLite.parse((String) s.get("definition"));
                safety.withinCap(n, def);
                out.put(n, effective(def));
                for (String pinned : named)
                    if (pinned.startsWith(n + "@")) {
                        Map<String, Object> pd = definitionOf(s, Integer.valueOf(pinned.substring(n.length() + 1)));
                        out.put(pinned, effective(pd));
                    }
            } catch (OoaException e) {
                if (namedHere) throw e;   // a skill the agent names, over its cap or without its guardrails: the run stops, with the reason
            }
        }
        return out;
    }

    private static void walk(Object o, Set<String> named, boolean[] any) {
        if (o instanceof Map<?, ?> m) {
            if (m.get("action") instanceof String a && a.startsWith("ooa.ai_skills/")) {
                Object skill = m.get("args") instanceof Map<?, ?> in ? in.get("skill") : m.get("inputs") instanceof Map<?, ?> in2 ? in2.get("skill") : null;
                if (a.equals("ooa.ai_skills/run") && skill instanceof String s && s.matches("^[A-Za-z0-9_-]{1,80}(@[0-9]{1,6})?$")) named.add(s);
                else any[0] = true;
            }
            for (Object v : m.values()) walk(v, named, any);
        } else if (o instanceof List<?> l) for (Object v : l) walk(v, named, any);
    }
}
