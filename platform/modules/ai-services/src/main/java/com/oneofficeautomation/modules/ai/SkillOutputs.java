package com.oneofficeautomation.modules.ai;

import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

/**
 * A skill's declared answer (upgrade review 20 Dec 2026, B8): output fields (name, type, required) or a JSON schema, so
 * agents know the field names and the answer is checked. The toolkit makes the same check when an agent runs the skill;
 * here it is made for the page's Try and tests, so the answer is shown together with what is wrong with it.
 */
final class SkillOutputs {
    static final List<String> TYPES = List.of("text", "number", "boolean", "list", "object", "any");
    static final int MAX_FIELDS = 100;

    private SkillOutputs() { }

    /** Checks the declared outputs of a definition (fields and schema are both optional). */
    static void check(Map<?, ?> def) {
        Object o = def.get("outputs");
        if (o != null) {
            if (!(o instanceof List<?> l)) throw new OoaException("CR.BAD_INPUT", "outputs is a list of {name, type, required}");
            if (l.size() > MAX_FIELDS) throw new OoaException("CR.BAD_INPUT", "A skill declares up to " + MAX_FIELDS + " output fields");
            Set<String> seen = new HashSet<>();
            for (Object f : l) {
                if (!(f instanceof Map<?, ?> m) || !(m.get("name") instanceof String n) || !n.matches("[A-Za-z_][A-Za-z0-9_.-]{0,79}"))
                    throw new OoaException("CR.BAD_INPUT", "Each output field has a name of letters, digits and _ (up to 80)");
                if (!seen.add(n)) throw new OoaException("CR.BAD_INPUT", "The output field " + n + " is listed twice");
                if (m.get("type") != null && !TYPES.contains(String.valueOf(m.get("type")))) throw new OoaException("CR.BAD_INPUT", "An output field's type is one of " + String.join(", ", TYPES));
            }
        }
        Object s = def.get("output_schema");
        if (s != null && !(s instanceof Map)) throw new OoaException("CR.BAD_INPUT", "output_schema is a JSON schema object, such as {\"type\": \"object\", \"required\": [\"category\"]}");
        boolean declared = o instanceof List<?> l0 && !l0.isEmpty() || s != null;
        if (declared && !"json".equals(def.get("output")))
            throw new OoaException("CR.BAD_INPUT", "Output fields need the answer to be JSON", "Set Answer to JSON, or remove the output fields.");
    }

    /** What is wrong with an answer, empty when it fits (or nothing is declared). */
    @SuppressWarnings("unchecked")
    static List<String> problems(Map<String, Object> def, Object json, String text) {
        List<String> out = new ArrayList<>();
        Object fields = def.get("outputs"), schema = def.get("output_schema");
        boolean declared = fields instanceof List<?> l && !l.isEmpty() || schema instanceof Map;
        if (!declared) return out;
        Object answer = json;
        if (answer == null && text != null) try { answer = JsonLite.parse(text.strip()); } catch (RuntimeException e) { answer = null; }
        if (!(answer instanceof Map<?, ?> m)) { out.add("The answer is not a JSON object"); return out; }
        if (fields instanceof List<?> l) for (Object f : l) {
            Map<String, Object> fm = (Map<String, Object>) f;
            String name = String.valueOf(fm.get("name"));
            Object v = m.get(name);
            if (v == null) { if (Boolean.TRUE.equals(fm.get("required"))) out.add("The field " + name + " is missing"); continue; }
            String type = fm.get("type") == null ? "any" : String.valueOf(fm.get("type"));
            if (!fits(v, type)) out.add("The field " + name + " is not " + word(type));
        }
        if (schema instanceof Map<?, ?> sm) schemaProblems((Map<String, Object>) sm, m, "", out);
        return out;
    }

    /** A small part of JSON schema: type, required, properties (nested), items' type, enum. */
    @SuppressWarnings("unchecked")
    private static void schemaProblems(Map<String, Object> schema, Object v, String at, List<String> out) {
        if (out.size() > 20) return;
        String where = at.isEmpty() ? "The answer" : "The field " + at;
        Object type = schema.get("type");
        if (type instanceof String t && !fits(v, schemaType(t))) { out.add(where + " is not " + word(schemaType(t))); return; }
        if (schema.get("enum") instanceof List<?> e && !e.contains(v)) out.add(where + " is not one of " + e);
        if (v instanceof Map<?, ?> m) {
            if (schema.get("required") instanceof List<?> req) for (Object r : req) if (m.get(String.valueOf(r)) == null) out.add("The field " + join(at, String.valueOf(r)) + " is missing");
            if (schema.get("properties") instanceof Map<?, ?> props)
                for (Map.Entry<?, ?> p : props.entrySet())
                    if (m.get(String.valueOf(p.getKey())) != null && p.getValue() instanceof Map<?, ?> ps)
                        schemaProblems((Map<String, Object>) ps, m.get(String.valueOf(p.getKey())), join(at, String.valueOf(p.getKey())), out);
        }
        if (v instanceof List<?> l && schema.get("items") instanceof Map<?, ?> is) {
            int i = 0;
            for (Object x : l) schemaProblems((Map<String, Object>) is, x, at + "[" + (i++) + "]", out);
        }
    }

    private static String join(String at, String k) { return at.isEmpty() ? k : at + "." + k; }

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

    private static String word(String type) {
        return switch (type) { case "text" -> "text"; case "number" -> "a number"; case "boolean" -> "yes/no"; case "list" -> "a list"; case "object" -> "an object"; default -> type; };
    }
}
