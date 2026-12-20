package com.oneofficeautomation.packages;

import com.oneofficeautomation.sdk.ActionException;
import com.oneofficeautomation.sdk.JsonLite;

import java.util.*;
import java.util.regex.Pattern;

/**
 * The rules a Prompt Skill's definition may carry (upgrade review 20 Dec 2026, B8, B11, B19), applied each time a skill
 * runs: the model connections it may use, words and topics that must not be in the question or the answer (from its
 * guardrails), citations required when it is grounded in documents, and the answer's declared shape (output fields or a
 * JSON schema). A definition without them runs as before.
 */
final class SkillRules {
    private SkillRules() { }

    static void connectionAllowed(Map<String, Object> s, String name, String connection) {
        if (s.get("allowed_connections") instanceof List<?> l && !l.isEmpty() && (connection == null || !l.contains(connection)))
            throw new ActionException("AI.MODEL_NOT_ALLOWED", "Prompt Skill '" + name + "' may only use the model connections " + String.join(", ", l.stream().map(String::valueOf).toList()),
                "Use one of them in the step's connection, or change the skill's Safety section.");
    }

    /** A blocked word or topic found in the text (whole words, any case), or null. */
    static String blocked(Map<String, Object> s, String text) {
        if (!(s.get("blocked_words") instanceof List<?> l) || text == null) return null;
        for (Object o : l) {
            String w = String.valueOf(o).strip();
            if (!w.isEmpty() && Pattern.compile("(?iu)(?<![\\p{L}\\p{N}])" + Pattern.quote(w) + "(?![\\p{L}\\p{N}])").matcher(text).find()) return w;
        }
        return null;
    }

    static void checkQuestion(Map<String, Object> s, String name, String prompt) {
        String w = blocked(s, prompt);
        if (w != null) throw new ActionException("AI.BLOCKED", "Prompt Skill '" + name + "' was not run: the question has a blocked word or topic (" + w + ")",
            "Change the values given to the skill, or the skill's guardrails.");
    }

    static void checkAnswer(Map<String, Object> s, String name, String answer, boolean grounded, Object json) {
        String w = blocked(s, answer);
        if (w != null) throw new ActionException("AI.BLOCKED", "Prompt Skill '" + name + "' answered with a blocked word or topic (" + w + ")",
            "Change the skill's instructions so the model avoids it, or the skill's guardrails.");
        if (grounded && Boolean.TRUE.equals(s.get("require_citations")) && (answer == null || !answer.matches("(?s).*\\[\\d+].*")))
            throw new ActionException("AI.NO_CITATION", "Prompt Skill '" + name + "' answered without citing the documents it was given",
                "Ask the model to cite passages like [1] in the skill's instructions, or switch off required citations in its guardrails.");
        List<String> problems = shape(s, json, answer);
        if (!problems.isEmpty()) throw new ActionException("AI.OUTPUT_SHAPE", "Prompt Skill '" + name + "' answered in another shape: " + String.join("; ", problems),
            "Make the prompt ask for these fields, or change the skill's output fields.");
    }

    /** What is wrong with the answer against the declared output fields or JSON schema; empty when it fits. */
    @SuppressWarnings("unchecked")
    static List<String> shape(Map<String, Object> s, Object json, String text) {
        List<String> out = new ArrayList<>();
        Object fields = s.get("outputs"), schema = s.get("output_schema");
        if (!(fields instanceof List<?> fl && !fl.isEmpty()) && !(schema instanceof Map)) return out;
        Object answer = json;
        if (answer == null && text != null) try { answer = JsonLite.parse(text.strip()); } catch (RuntimeException e) { answer = null; }
        if (!(answer instanceof Map<?, ?> m)) { out.add("the answer is not a JSON object"); return out; }
        if (fields instanceof List<?> l) for (Object f : l) {
            if (!(f instanceof Map<?, ?> fm)) continue;
            String n = String.valueOf(fm.get("name"));
            Object v = m.get(n);
            if (v == null) { if (Boolean.TRUE.equals(fm.get("required"))) out.add("the field " + n + " is missing"); continue; }
            if (!fits(v, fm.get("type") == null ? "any" : String.valueOf(fm.get("type")))) out.add("the field " + n + " is not " + fm.get("type"));
        }
        if (schema instanceof Map<?, ?> sm) {
            if (sm.get("required") instanceof List<?> req) for (Object r : req) if (m.get(String.valueOf(r)) == null) out.add("the field " + r + " is missing");
            if (sm.get("properties") instanceof Map<?, ?> props) for (Map.Entry<?, ?> p : props.entrySet())
                if (m.get(String.valueOf(p.getKey())) != null && p.getValue() instanceof Map<?, ?> ps && ps.get("type") instanceof String t && !fits(m.get(String.valueOf(p.getKey())), schemaType(t)))
                    out.add("the field " + p.getKey() + " is not " + t);
        }
        return out;
    }

    private static String schemaType(String t) {
        return switch (t) { case "string" -> "text"; case "integer", "number" -> "number"; case "array" -> "list"; case "boolean" -> "boolean"; case "object" -> "object"; default -> "any"; };
    }

    static boolean fits(Object v, String type) {
        return switch (type) {
            case "text" -> v instanceof String;
            case "number" -> v instanceof Number;
            case "boolean" -> v instanceof Boolean;
            case "list" -> v instanceof List;
            case "object" -> v instanceof Map;
            default -> true;
        };
    }
}
