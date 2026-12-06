package com.oneofficeautomation.modules.chat;

import com.oneofficeautomation.sdk.OoaException;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Phase 4.4: the "What changed" note that Studio's check-in dialog suggests when the person clicks Suggest. Studio sends
 * an outline of the change: for each step that was added, removed, moved or changed, its name (the command's name) and
 * command, and for a changed step the names of the fields that changed; the variables and agent settings that changed,
 * by name. Values are never in it, and only those keys are read here, so nothing else Studio might send reaches the
 * model. The answer is tidied to one or two plain sentences of at most 300 characters; a new agent's starts with
 * "First version: ". One CommandCenter's Studio assistant and Studio on its own (its fallback) both use this class.
 */
public final class ChangeNote {
    private ChangeNote() { }

    /** The longest note, the most entries read from each list, and the longest name or field read. */
    public static final int MAX_CHARS = 300, MAX_ITEMS = 200, MAX_TEXT = 120;
    /** How a new agent's note starts. */
    public static final String FIRST = "First version: ";
    /** The purpose the model call is recorded under in AI governance. */
    public static final String PURPOSE = "studio_change_note";

    private static final List<String> CHANGES = List.of("added", "removed", "moved", "changed");
    private static final Pattern LABEL = Pattern.compile("^(?i)(what changed|change note|check-in note|note|summary)\\s*:\\s*");
    private static final Pattern SENTENCE_END = Pattern.compile("(?<=[.!?])\\s+");

    /** The model's instructions; language is the answer language's name, or null for English. */
    public static String system(boolean first, String language) {
        StringBuilder s = new StringBuilder("You write the \"What changed\" note for a new version of an automation agent; it is shown in the agent's version history. "
                + "Answer with one or two plain sentences, at most " + MAX_CHARS + " characters in all: no list, no heading, no quotes and no markdown. "
                + "Say what the change does, in words the agent's owner understands, from the step names, commands and field names you are given. "
                + "You are never given values (texts, addresses, numbers, file names): do not guess or invent them.");
        if (first) s.append(" This is the agent's first version: say in brief what the agent does, from its steps, and start with \"").append(FIRST.trim()).append("\".");
        if (language != null && !language.isBlank()) s.append(" Write it in ").append(language).append('.');
        return s.toString();
    }

    /**
     * The outline as text for the model: {agent, first, steps: [{change, name, action, fields}], variables: [{change,
     * name, fields}], settings: [label]}. Refuses an outline with nothing in it.
     */
    public static String prompt(Map<String, Object> body) {
        StringBuilder out = new StringBuilder();
        String agent = clean(body.get("agent"));
        boolean first = Boolean.TRUE.equals(body.get("first"));
        out.append(first ? "A new agent" : "Agent").append(agent.isEmpty() ? "" : " \"" + agent + "\"").append(first ? ", its steps in order:\n" : ", what changed:\n");
        int lines = 0;
        lines += each(body.get("steps"), out, m -> {
            String change = change(m.get("change"));
            String name = clean(m.get("name")), action = clean(m.get("action"));
            if (name.isEmpty() && action.isEmpty()) return null;
            String what = (first ? "step " : change + " step ") + (name.isEmpty() ? action : "\"" + name + "\"" + (action.isEmpty() ? "" : " (" + action + ")"));
            List<String> fields = names(m.get("fields"));
            return fields.isEmpty() ? what : what + ": fields " + String.join(", ", fields);
        });
        lines += each(body.get("variables"), out, m -> {
            String name = clean(m.get("name"));
            if (name.isEmpty()) return null;
            List<String> fields = names(m.get("fields"));
            return change(m.get("change")) + " variable \"" + name + "\"" + (fields.isEmpty() ? "" : ": " + String.join(", ", fields));
        });
        List<String> settings = names(body.get("settings"));
        if (!settings.isEmpty()) { out.append("- changed agent settings: ").append(String.join(", ", settings)).append('\n'); lines++; }
        if (lines == 0 && first) throw new OoaException("ASSISTANT.EMPTY", "The new agent has no steps to describe", "Add steps first, or write the note yourself.");
        if (lines == 0) throw new OoaException("ASSISTANT.EMPTY", "There is no change to describe", "Write the note yourself, or change the agent first.");
        return out.toString();
    }

    /**
     * The model's answer as the note: on one line, without a label, quotes or markdown, at most two sentences and
     * MAX_CHARS characters (cut at a word, ending with an ellipsis); a first version's starts with FIRST.
     */
    public static String tidy(String text, boolean first) {
        String t = text == null ? "" : text;
        t = t.replaceAll("```[a-zA-Z]*", " ").replaceAll("(?m)^\\s*(#+|[-*•]|\\d+[.)])\\s+", " ").replace("**", "").replace("__", "").replace("`", "");
        t = t.replaceAll("\\s+", " ").trim();
        t = LABEL.matcher(t).replaceFirst("");
        t = strip(t);
        if (t.isEmpty()) throw new OoaException("ASSISTANT.EMPTY", "The model gave no note", "Try Suggest again, or write the note yourself.");
        String[] sentences = SENTENCE_END.split(t);
        if (sentences.length > 2) t = sentences[0] + " " + sentences[1];
        if (first) {
            String rest = t.regionMatches(true, 0, FIRST.trim(), 0, FIRST.trim().length()) ? t.substring(FIRST.trim().length()).trim() : t;
            t = FIRST + (rest.isEmpty() ? "" : Character.toUpperCase(rest.charAt(0)) + rest.substring(1));
        }
        if (t.length() > MAX_CHARS) {
            int cut = t.lastIndexOf(' ', MAX_CHARS - 1);
            t = t.substring(0, cut > MAX_CHARS / 2 ? cut : MAX_CHARS - 1).replaceAll("[\\s,;:.–—-]+$", "") + "…";
        }
        return t;
    }

    // ------------------------------------------------------------------ helpers

    private static int each(Object list, StringBuilder out, java.util.function.Function<Map<?, ?>, String> line) {
        if (!(list instanceof List<?> l)) return 0;
        int n = 0, skipped = 0;
        for (Object o : l) {
            if (!(o instanceof Map<?, ?> m)) continue;
            if (n >= MAX_ITEMS) { skipped++; continue; }
            String s = line.apply(m);
            if (s == null) continue;
            out.append("- ").append(s).append('\n');
            n++;
        }
        if (skipped > 0) out.append("- and ").append(skipped).append(" more\n");
        return n;
    }

    private static String change(Object o) {
        String c = o == null ? "" : String.valueOf(o).trim().toLowerCase(Locale.ROOT);
        return CHANGES.contains(c) ? c : "changed";
    }

    /** Names from a list of strings: each cleaned, at most 30. */
    private static List<String> names(Object o) {
        List<String> out = new ArrayList<>();
        if (o instanceof List<?> l) for (Object x : l) {
            String s = x instanceof String ? clean(x) : "";
            if (!s.isEmpty() && out.size() < 30) out.add(s);
        }
        return out;
    }

    /** One short line: no line breaks or control characters, no quotes, at most MAX_TEXT characters. */
    static String clean(Object o) {
        if (!(o instanceof String s)) return "";
        String t = s.replaceAll("[\\p{Cntrl}\\s]+", " ").replace("\"", "'").trim();
        return t.length() > MAX_TEXT ? t.substring(0, MAX_TEXT - 1) + "…" : t;
    }

    private static String strip(String t) {
        String s = t;
        for (int i = 0; i < 2 && s.length() >= 2; i++) {
            char a = s.charAt(0), b = s.charAt(s.length() - 1);
            if ((a == '"' && b == '"') || (a == '\'' && b == '\'') || (a == '“' && b == '”')) s = s.substring(1, s.length() - 1).trim();
        }
        return s;
    }
}
