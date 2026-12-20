package com.oneofficeautomation.modules.ai;

import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Prompt Skills as SKILL.md files (AI building blocks upgrade B37, 21 Dec 2026): the open skill file format many AI
 * tools read, a Markdown file whose front matter (between --- lines) names and describes the skill and whose body holds
 * its instructions. Export writes the skill's instructions and prompt in the body and the whole definition in the front
 * matter field "metadata.ooa-definition" (one line of JSON), so a file made here comes back as it was. A SKILL.md made
 * elsewhere becomes a skill whose instructions are the body and whose prompt is $task$: the agent's step passes the task.
 * Plain functions over text; nothing here reads or writes the database.
 */
public final class SkillFiles {
    private SkillFiles() {}

    private static final Pattern FRONT = Pattern.compile("\\A---\\r?\\n(.*?)\\r?\\n---\\r?\\n?(.*)\\z", Pattern.DOTALL);
    private static final Pattern LINE = Pattern.compile("^(\\s*)([A-Za-z0-9_.-]+):\\s*(.*)$");

    /** The SKILL.md text of an exported skill (the map PromptSkills.export gives). */
    @SuppressWarnings("unchecked")
    public static String toMarkdown(Map<String, Object> exported) {
        Map<String, Object> def = exported.get("definition") instanceof Map<?, ?> d ? (Map<String, Object>) d : Map.of();
        StringBuilder b = new StringBuilder("---\n");
        b.append("name: ").append(yaml(String.valueOf(exported.get("name")).toLowerCase(Locale.ROOT).replace('_', '-'))).append('\n');
        String desc = String.valueOf(exported.getOrDefault("description", ""));
        b.append("description: ").append(yaml(desc.isBlank() ? String.valueOf(exported.getOrDefault("display_name", exported.get("name"))) : desc)).append('\n');
        b.append("metadata:\n");
        b.append("  ooa-name: ").append(yaml(String.valueOf(exported.get("name")))).append('\n');
        if (exported.get("display_name") != null) b.append("  ooa-display-name: ").append(yaml(String.valueOf(exported.get("display_name")))).append('\n');
        if (exported.get("version") != null) b.append("  ooa-version: ").append(exported.get("version")).append('\n');
        b.append("  ooa-definition: ").append(yaml(JsonLite.write(def))).append('\n');
        if (exported.get("tests") instanceof List<?> t && !t.isEmpty()) b.append("  ooa-tests: ").append(yaml(JsonLite.write(t))).append('\n');
        b.append("---\n\n# ").append(exported.getOrDefault("display_name", exported.get("name"))).append("\n\n");
        if (def.get("system") instanceof String s && !s.isBlank()) b.append("## Instructions\n\n").append(s.strip()).append("\n\n");
        if (def.get("prompt") instanceof String p && !p.isBlank()) b.append("## Prompt\n\n").append(p.strip()).append("\n\n");
        if (def.get("inputs") instanceof List<?> in && !in.isEmpty()) {
            b.append("## Inputs\n\n");
            for (Object o : in) if (o instanceof Map<?, ?> i) b.append("- `").append(i.get("name")).append("`")
                .append(i.get("description") instanceof String ds && !ds.isBlank() ? ": " + ds : "").append('\n');
            b.append('\n');
        }
        return b.toString();
    }

    /** An export-format map (as PromptSkills.importSkill takes) from a SKILL.md text. */
    public static Map<String, Object> fromMarkdown(String text) {
        if (text == null || text.length() > 200_000) throw bad();
        Matcher m = FRONT.matcher(text.replace("\uFEFF", ""));
        if (!m.matches()) throw bad();
        Map<String, String> front = new LinkedHashMap<>();
        String parent = "";
        for (String line : m.group(1).split("\\r?\\n")) {
            Matcher l = LINE.matcher(line);
            if (!l.matches()) continue;
            boolean nested = !l.group(1).isEmpty();
            if (!nested) parent = l.group(3).isBlank() ? l.group(2) : "";
            front.put(nested && !parent.isEmpty() ? parent + "." + l.group(2) : l.group(2), unyaml(l.group(3)));
        }
        String body = m.group(2).strip();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("format", PromptSkills.EXPORT_FORMAT); out.put("format_version", 1);
        String name = front.getOrDefault("metadata.ooa-name", front.getOrDefault("name", "")).replaceAll("[^A-Za-z0-9_]", "_");
        if (name.isBlank()) throw new OoaException("CR.BAD_INPUT", "The SKILL.md file has no name", "Its front matter needs a line such as name: sort-emails.");
        out.put("name", name.length() > 64 ? name.substring(0, 64) : name);
        out.put("description", front.getOrDefault("description", ""));
        if (front.containsKey("metadata.ooa-display-name")) out.put("display_name", front.get("metadata.ooa-display-name"));
        String def = front.get("metadata.ooa-definition");
        if (def != null && JsonLite.parse(def) instanceof Map<?, ?> d) {
            out.put("definition", d);
            if (front.get("metadata.ooa-tests") != null && JsonLite.parse(front.get("metadata.ooa-tests")) instanceof List<?> t) out.put("tests", t);
            return out;
        }
        if (body.isEmpty()) throw new OoaException("CR.BAD_INPUT", "The SKILL.md file has no instructions", "Write them below the front matter.");
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("system", body.length() > 50_000 ? body.substring(0, 50_000) : body);
        d.put("prompt", "$task$"); d.put("output", "text"); d.put("temperature", 0.2);
        d.put("inputs", List.of(Map.of("name", "task", "type", "text", "required", true, "description", "What to do, for the instructions above")));
        out.put("definition", d);
        out.put("display_name", front.getOrDefault("name", name));
        return out;
    }

    private static OoaException bad() {
        return new OoaException("CR.BAD_INPUT", "This is not a SKILL.md file", "A SKILL.md file starts with front matter between --- lines, with name: and description:.");
    }

    private static String yaml(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "") + "\"";
    }

    private static String unyaml(String v) {
        String s = v.strip();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            StringBuilder b = new StringBuilder();
            for (int i = 1; i < s.length() - 1; i++) {
                char c = s.charAt(i);
                if (c == '\\' && i + 1 < s.length() - 1) { char n = s.charAt(++i); b.append(n == 'n' ? '\n' : n == 't' ? '\t' : n); }
                else b.append(c);
            }
            return b.toString();
        }
        if (s.length() >= 2 && s.startsWith("'") && s.endsWith("'")) return s.substring(1, s.length() - 1).replace("''", "'");
        return s;
    }
}
