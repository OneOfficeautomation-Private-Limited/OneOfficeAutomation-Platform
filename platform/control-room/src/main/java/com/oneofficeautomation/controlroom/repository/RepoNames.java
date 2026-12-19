package com.oneofficeautomation.controlroom.repository;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * RU-080: says why an agent's repository path is refused, naming the characters the repository does not take (an
 * apostrophe in "order desk's knowledge base"), so the person knows what to rename. The rule itself stays the
 * repository's path pattern: letters, digits, spaces and . _ ( ) -, up to 8 folders, a known file ending.
 */
public final class RepoNames {
    private RepoNames() { }

    private static boolean allowed(char c) {
        return c < 128 && (Character.isLetterOrDigit(c) || " _.()-".indexOf(c) >= 0);
    }

    /** A character as a person reads it: its own look and, for the easily missed ones, its name. */
    static String describe(char c) {
        String name = switch (c) {
            case '\'' -> "apostrophe";
            case '’', '‘' -> "curly apostrophe";
            case '"', '“', '”' -> "quotation mark";
            case '&' -> "ampersand";
            case ',' -> "comma";
            case ':' -> "colon";
            case ';' -> "semicolon";
            case '\\' -> "backslash";
            case '#' -> "hash";
            case '%' -> "percent sign";
            case '+' -> "plus sign";
            case '–', '—' -> "long dash";
            case '\t' -> "tab";
            default -> null;
        };
        return name == null ? "'" + c + "'" : (c == '\t' ? "" : c + " ") + "(" + name + ")";
    }

    /** Why the path is refused, in a sentence; null when it is a valid agent, workflow or form path. */
    public static String problem(String path) {
        if (path == null || path.isBlank()) return "The path is empty.";
        if (!path.matches("(?s).*\\.(flow|process|form)\\.json$")) return "The name must end in .flow.json (an agent), .process.json or .form.json.";
        if (path.contains("..")) return "The path may not contain two dots in a row (..).";
        String[] parts = path.split("/", -1);
        if (parts.length > 9) return "Folders go at most 8 deep.";
        for (String p : parts) if (p.isEmpty()) return "A folder name is empty (two / in a row, or a / at the start or end).";
        Set<String> bad = new LinkedHashSet<>();
        for (char c : path.toCharArray()) if (c != '/' && !allowed(c)) bad.add(describe(c));
        if (!bad.isEmpty()) return "The repository does not take " + String.join(", ", bad) + " in names; use letters, digits, spaces and . _ ( ) -.";
        return null;
    }
}
