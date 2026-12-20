package com.oneofficeautomation.modules.ai;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

/**
 * The skill assistant (AI building blocks upgrade B36, 21 Dec 2026): a person describes the task in their own words and
 * a model drafts the skill (instructions, prompt with $inputs$, inputs, answer and its fields); or, given the skill being
 * edited, it suggests an improved version with the reasons. Nothing is saved: the draft fills the page, the person
 * checks it, tries it and saves it. The call goes through the person's own model connections, as a Try does, and is
 * kept in AI governance as "skill:assistant".
 */
public final class SkillAssistant {
    static final String RECORDED_AS = "Prompt Skill assistant";
    static final String RULES = "You design prompt skills: reusable prompts that automation agents call with input values. "
        + "Write $name$ in the prompt for each input (letters, digits and _). Keep instructions short and concrete. "
        + "Prefer a JSON answer with named fields when the result is used by a program; else text. Never invent facts the task does not give. "
        + "Reply with JSON only: {\"display_name\": \"...\", \"description\": \"one sentence\", \"system\": \"...\", \"prompt\": \"...\", "
        + "\"output\": \"text\" or \"json\", \"temperature\": 0 to 1, "
        + "\"inputs\": [{\"name\": \"...\", \"type\": \"text|number|boolean|list|dictionary|any\", \"required\": true, \"description\": \"...\", \"example\": \"...\"}], "
        + "\"outputs\": [{\"name\": \"...\", \"type\": \"text|number|boolean|list|object|any\", \"required\": true, \"description\": \"...\"}], "
        + "\"tests\": [{\"name\": \"...\", \"inputs\": {\"name\": \"value\"}, \"check\": \"contains\", \"expected\": \"...\"}], \"notes\": \"what you changed or assumed\"}.";

    private final ModuleContext ctx;
    private final TryBoxes tries;

    SkillAssistant(ModuleContext ctx, TryBoxes tries) { this.ctx = ctx; this.tries = tries; }

    /** {task, definition?, connection?} in; {draft: {display_name, description, definition}, tests, notes, connection} out. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> draft(User u, Map<String, Object> b, String ip) {
        ctx.require(u, "skills.manage", "draft Prompt Skills with AI");
        String task = b.get("task") == null ? "" : String.valueOf(b.get("task")).strip();
        Object current = b.get("definition");
        if (task.isEmpty() && current == null) throw new OoaException("CR.BAD_INPUT", "Say what the skill should do", "Such as: Sort a customer e-mail into orders, returns or complaints.");
        if (task.length() > 4000) throw new OoaException("CR.BAD_INPUT", "The description is up to 4,000 characters");
        String ask = current == null ? "Design a skill for this task:\n" + task
            : "Improve this skill" + (task.isEmpty() ? "" : " so that: " + task) + ". Keep its inputs' names unless a change is needed.\n\nThe skill now:\n" + JsonLite.write(current);
        Map<String, Object> def = new LinkedHashMap<>();
        def.put("system", RULES); def.put("prompt", "$ask$"); def.put("output", "json"); def.put("temperature", 0.2); def.put("max_tokens", 3000);
        def.put("inputs", List.of(Map.of("name", "ask")));
        Map<String, Object> got;
        try { got = tries.call(u, "assistant", def, new LinkedHashMap<>(Map.of("ask", ask)), b.get("connection") == null ? "" : String.valueOf(b.get("connection")), RECORDED_AS); }
        catch (RuntimeException e) { ctx.audit(u.username(), "skill.assist", "skill", "assistant", Map.of("improve", current != null), "failed", ip); throw e; }
        if (!(got.get("json") instanceof Map<?, ?> j)) throw new OoaException("AI.BAD_ANSWER", "The model did not answer with a skill", "Try again, or describe the task more precisely.");
        Map<String, Object> d = new LinkedHashMap<>();
        for (String k : List.of("system", "prompt", "output", "temperature", "inputs", "outputs")) if (j.get(k) != null) d.put(k, j.get(k));
        if (!"json".equals(d.get("output"))) { d.put("output", "text"); d.remove("outputs"); }
        if (!(d.get("temperature") instanceof Number)) d.put("temperature", 0.2);
        if (current instanceof Map<?, ?> cm) for (String keep : List.of("connection", "model_task", "knowledge", "guardrail", "max_tokens", "timeout_seconds", "mask_pii", "allowed_connections", "monthly_cost_cap"))
            if (cm.get(keep) != null) d.put(keep, cm.get(keep));   // what the person chose stays
        try { PromptSkills.checkDefinition(d); }
        catch (OoaException e) { throw new OoaException("AI.BAD_ANSWER", "The model's draft is not a valid skill: " + e.getMessage(), "Try again, or describe the task more precisely."); }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("draft", Map.of("display_name", text(j.get("display_name"), 120), "description", text(j.get("description"), 500), "definition", d));
        out.put("tests", j.get("tests") instanceof List<?> t ? t.subList(0, Math.min(10, t.size())) : List.of());
        out.put("notes", text(j.get("notes"), 2000));
        out.put("connection", got.get("connection"));
        ctx.audit(u.username(), "skill.assist", "skill", "assistant", Map.of("improve", current != null, "connection", String.valueOf(got.get("connection"))), "ok", ip);
        return out;
    }

    private static String text(Object o, int max) {
        String s = o == null ? "" : String.valueOf(o).strip();
        return s.length() > max ? s.substring(0, max) : s;
    }
}
