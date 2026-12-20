package com.oneofficeautomation.modules.ai;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

import static com.oneofficeautomation.controlroom.module.ModuleContext.*;

/**
 * Build > AI building blocks > Guardrails (upgrade review 20 Dec 2026, B19): named rule sets that Prompt Skills choose,
 * so many skills (and the AI agents that call them) share one reviewed set of rules: topics and words that must not
 * appear in a question or an answer, personal data masked before anything goes to a model, citations required when the
 * answer is grounded in documents, and answer rules the model is told. Kept in the module's own table
 * ai_guardrail_sets; a skill names a set by name in its definition ("guardrail"), and the rules are applied each time
 * the skill runs (a run's job, a Try, a test), never trusted from the browser.
 */
public final class GuardrailSets {
    static final String MANAGE = "ai_guardrails.manage";
    static final int MAX_ITEMS = 200, MAX_RULES = 4000;
    private final ModuleContext ctx;
    private final Db db;

    GuardrailSets(ModuleContext ctx) { this.ctx = ctx; this.db = ctx.db(); }

    public List<Map<String, Object>> list(User by) {
        ctx.require(by, "skills.view", "see guardrails");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT id, name, description, rules, owner, updated, updated_by FROM ai_guardrail_sets ORDER BY name")) out.add(view(r));
        // the skills that use each set, so a person sees what a change affects
        Map<String, List<String>> users = usedBy();
        for (Map<String, Object> m : out) m.put("used_by", users.getOrDefault(String.valueOf(m.get("name")).toLowerCase(Locale.ROOT), List.of()));
        return out;
    }

    private static Map<String, Object> view(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.get("id")); m.put("name", r.get("name")); m.put("description", r.get("description") == null ? "" : r.get("description"));
        m.put("rules", JsonLite.parse(String.valueOf(r.get("rules"))));
        m.put("owner", r.get("owner")); m.put("updated", r.get("updated")); m.put("updated_by", r.get("updated_by"));
        return m;
    }

    /** The rules of the set with this name (any case), or null when there is none. */
    @SuppressWarnings("unchecked")
    Map<String, Object> rules(String name) {
        if (name == null || name.isBlank()) return null;
        for (Map<String, Object> r : db.query("SELECT name, rules FROM ai_guardrail_sets"))
            if (String.valueOf(r.get("name")).equalsIgnoreCase(name.strip())) return (Map<String, Object>) JsonLite.parse(String.valueOf(r.get("rules")));
        return null;
    }

    /** Every skill whose saved or live definition names a set, by the set's name in lower case. */
    @SuppressWarnings("unchecked")
    Map<String, List<String>> usedBy() {
        Map<String, List<String>> out = new HashMap<>();
        for (Map<String, Object> s : db.query("SELECT name, definition FROM prompt_skills WHERE definition LIKE ?", "%\"guardrail\"%")) {
            Object g = ((Map<String, Object>) JsonLite.parse(String.valueOf(s.get("definition")))).get("guardrail");
            if (g instanceof String n && !n.isBlank()) out.computeIfAbsent(n.toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(String.valueOf(s.get("name")));
        }
        return out;
    }

    /** The rules as kept: lists of topics and words, yes/no switches, and answer rules as text. */
    static Map<String, Object> checkRules(Object value) {
        if (!(value instanceof Map<?, ?> in)) throw new OoaException("CR.BAD_INPUT", "Give the rules: blocked topics, blocked words, masking, citations, answer rules");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("blocked_topics", items(in.get("blocked_topics"), "Blocked topics"));
        out.put("blocked_words", items(in.get("blocked_words"), "Blocked words"));
        out.put("mask_pii", Boolean.TRUE.equals(in.get("mask_pii")));
        out.put("require_citations", Boolean.TRUE.equals(in.get("require_citations")));
        String rules = in.get("answer_rules") == null ? "" : String.valueOf(in.get("answer_rules")).strip();
        if (rules.length() > MAX_RULES) throw new OoaException("CR.BAD_INPUT", "Answer rules are up to " + MAX_RULES + " characters");
        out.put("answer_rules", rules);
        return out;
    }

    private static List<String> items(Object v, String what) {
        List<String> out = new ArrayList<>();
        if (v == null) return out;
        if (!(v instanceof List<?> l)) throw new OoaException("CR.BAD_INPUT", what + " is a list");
        for (Object o : l) {
            String s = String.valueOf(o).strip();
            if (s.isEmpty() || out.contains(s)) continue;
            if (s.length() > 200) throw new OoaException("CR.BAD_INPUT", what + ": each is up to 200 characters");
            out.add(s);
        }
        if (out.size() > MAX_ITEMS) throw new OoaException("CR.BAD_INPUT", what + ": up to " + MAX_ITEMS);
        return out;
    }

    public Map<String, Object> save(User by, String id, Map<String, Object> b, String ip) {
        ctx.require(by, MANAGE, "manage guardrails");
        String name = b.get("name") == null ? "" : String.valueOf(b.get("name")).strip();
        if (!name.matches("[\\p{L}\\p{N} _.-]{1,80}")) throw new OoaException("CR.BAD_INPUT", "Give the guardrails a name of up to 80 letters, digits, spaces and _ . -");
        String desc = b.get("description") == null ? "" : String.valueOf(b.get("description")).strip();
        if (desc.length() > 1000) throw new OoaException("CR.BAD_INPUT", "The description is up to 1,000 characters");
        String rules = JsonLite.write(checkRules(b.get("rules")));
        Map<String, Object> r = db.tx(() -> {
            for (Map<String, Object> o : db.query("SELECT id, name FROM ai_guardrail_sets"))
                if (String.valueOf(o.get("name")).equalsIgnoreCase(name) && !o.get("id").equals(id))
                    throw new OoaException("CR.CONFLICT", "Guardrails are already called '" + name + "'", "Choose another name, or open the ones that have it.");
            String key = id;
            if (id == null) {
                key = id("grd");
                db.update("INSERT INTO ai_guardrail_sets (id, name, description, rules, owner, updated, updated_by) VALUES (?,?,?,?,?,?,?)", key, name, desc, rules, by.username(), now(), by.username());
            } else {
                Map<String, Object> old = db.one("SELECT name FROM ai_guardrail_sets WHERE id = ?", id);
                if (old == null) throw notFound("Guardrails " + id);
                // skills name a set by its name: a set in use keeps it
                if (!String.valueOf(old.get("name")).equalsIgnoreCase(name) && usedBy().containsKey(String.valueOf(old.get("name")).toLowerCase(Locale.ROOT)))
                    throw new OoaException("CR.CONFLICT", "Skills use these guardrails by their name, so it cannot change", "Make a copy with the new name and move the skills to it.");
                db.update("UPDATE ai_guardrail_sets SET name = ?, description = ?, rules = ?, updated = ?, updated_by = ? WHERE id = ?", name, desc, rules, now(), by.username(), id);
            }
            return view(db.one("SELECT * FROM ai_guardrail_sets WHERE id = ?", key));
        });
        ctx.audit(by.username(), id == null ? "guardrails.create" : "guardrails.update", "ai_guardrails", (String) r.get("id"), Map.of("name", name), "ok", ip);
        return r;
    }

    public void delete(User by, String id, String ip) {
        ctx.require(by, MANAGE, "manage guardrails");
        Map<String, Object> old = db.one("SELECT name FROM ai_guardrail_sets WHERE id = ?", id);
        if (old == null) throw notFound("Guardrails " + id);
        List<String> users = usedBy().get(String.valueOf(old.get("name")).toLowerCase(Locale.ROOT));
        if (users != null && !users.isEmpty())
            throw new OoaException("CR.CONFLICT", "Skills use these guardrails: " + String.join(", ", users), "Choose other guardrails in those skills first.");
        db.update("DELETE FROM ai_guardrail_sets WHERE id = ?", id);
        ctx.audit(by.username(), "guardrails.delete", "ai_guardrails", id, Map.of("name", old.get("name")), "ok", ip);
    }

    /**
     * A skill's definition with its guardrails applied, as runs, tries and tests get it: the answer rules and blocked
     * topics told to the model, blocked words and topics checked by the toolkit before the model is asked and on the
     * answer, personal data masked, citations required. A set that no longer exists stops the skill (never runs it
     * without the rules it was given).
     */
    @SuppressWarnings("unchecked")
    Map<String, Object> apply(Map<String, Object> definition) {
        Object g = definition.get("guardrail");
        if (!(g instanceof String name) || name.isBlank()) return definition;
        Map<String, Object> rules = rules(name);
        if (rules == null) throw new OoaException("AI.NO_GUARDRAILS", "The guardrails '" + name + "' this skill uses no longer exist",
            "Choose other guardrails in the skill, or ask an administrator to make them again in AI building blocks > Guardrails.");
        Map<String, Object> d = new LinkedHashMap<>(definition);
        List<String> topics = (List<String>) rules.getOrDefault("blocked_topics", List.of()), words = (List<String>) rules.getOrDefault("blocked_words", List.of());
        StringBuilder told = new StringBuilder();
        if (!topics.isEmpty()) told.append("Do not discuss these topics; if asked, say you cannot help with them: ").append(String.join("; ", topics)).append(".\n");
        if (Boolean.TRUE.equals(rules.get("require_citations"))) told.append("Cite the passages you use like [1] or [2][3].\n");
        String answerRules = String.valueOf(rules.getOrDefault("answer_rules", ""));
        if (!answerRules.isBlank()) told.append(answerRules.strip()).append('\n');
        if (told.length() > 0) {
            String system = d.get("system") instanceof String s && !s.isBlank() ? s.strip() + "\n\n" : "";
            d.put("system", system + "Rules (" + name + "):\n" + told.toString().strip());
        }
        List<String> blocked = new ArrayList<>(words);
        for (String t : topics) if (!blocked.contains(t)) blocked.add(t);
        if (!blocked.isEmpty()) d.put("blocked_words", blocked);
        if (Boolean.TRUE.equals(rules.get("mask_pii"))) d.put("mask_pii", true);
        if (Boolean.TRUE.equals(rules.get("require_citations"))) d.put("require_citations", true);
        return d;
    }
}
