package com.oneofficeautomation.controlroom.repository;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * RU-080: says why an agent's repository path is refused, naming the characters the repository does not take (an
 * apostrophe in "order desk's knowledge base"), so the person knows what to rename. The rule itself stays the
 * repository's path pattern: letters and digits of any language, spaces and . _ ( ) -, up to 8 folders, a known file
 * ending. The letters are here once, for every name people give (full product test 23 Dec 2026, L4-01): folders, agents,
 * files, calendars, snippets and knowledge bases; names used inside expressions keep their own, plainer rule.
 */
public final class RepoNames {
    /** Letters (with their accents and vowel signs) and digits of any language, for a pattern's [ ]. */
    public static final String LETTERS = "\\p{L}\\p{M}\\p{N}";
    /** What a folder, agent or file name is made of, for a pattern's [ ]. */
    public static final String NAME_CHARS = LETTERS + " _.()-";

    private RepoNames() { }

    /** One way to write a name: an accent typed as its own character joins its letter, so two names that look the same are the same. */
    public static String composed(String name) {
        return name == null ? null : java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFC);
    }

    /** The most characters in a new folder's name, and in a new file's (with its ending). */
    public static final int FOLDER_MAX = 80, FILE_MAX = 120;

    /**
     * Why a new folder or file cannot have this name although its letters are fine; null when it can (L4-06). Agents are kept
     * as files on Windows and Linux computers: Windows keeps CON, NUL, COM1 ... for itself and drops a dot at the end, a
     * name that starts with a dot is hidden, and long names do not fit in a path. Names that are there already stay.
     */
    public static String newNameProblem(String name, int max) {
        if (name.startsWith(".")) return "A name cannot start with a dot: it would be hidden";
        if (name.endsWith(".")) return "A name cannot end with a dot";
        if (name.matches("(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9])( *\\..*)?")) return "Windows keeps the name " + name.split("\\.")[0].trim() + " for itself";
        if (name.length() > max) return "The name has " + name.length() + " characters; at most " + max + " fit";
        return null;
    }

    /** As above; refuses the name with CR.BAD_PATH. */
    static void requireNewName(String name, int max) {
        String why = newNameProblem(name, max);
        if (why != null) throw new com.oneofficeautomation.sdk.OoaException("CR.BAD_PATH", why, "Choose another name.");
    }

    /**
     * An agent's id made from its name: letters a to z, digits, _ . and - as they are, the rest _. A name with other letters
     * also gets a short number made from it, as every name in, say, Japanese would otherwise get the same id.
     */
    public static String idFrom(String name) {
        String n = composed(name).trim(), id = n.replaceAll("[^A-Za-z0-9_.-]+", "_");
        if (!n.matches(".*[^\\x00-\\x7F].*")) return id;
        return (id.replaceAll("^_+|_+$", "") + "_" + Integer.toHexString(n.hashCode())).replaceAll("^_", "a_");
    }

    /** The value of a download's Content-Disposition: a plain name for old programs and the real one for the others. */
    public static String attachment(String fileName) {
        String n = fileName.replaceAll("[\\r\\n\"]", ""), plain = n.replaceAll("[^\\x20-\\x7E]", "_");
        return "attachment; filename=\"" + plain + "\"" + (plain.equals(n) ? "" : "; filename*=UTF-8''"
            + java.net.URLEncoder.encode(n, java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20"));
    }

    private static final java.util.regex.Pattern ALLOWED = java.util.regex.Pattern.compile("[" + NAME_CHARS + "]");

    private static boolean allowed(int c) {
        return ALLOWED.matcher(Character.toString(c)).matches();
    }

    /** A character as a person reads it: its own look and, for the easily missed ones, its name. */
    static String describe(int c) {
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
        String s = Character.toString(c);
        return name == null ? "'" + s + "'" : (c == '\t' ? "" : s + " ") + "(" + name + ")";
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
        path.codePoints().filter(c -> c != '/' && !allowed(c)).forEach(c -> bad.add(describe(c)));
        if (!bad.isEmpty()) return "The repository does not take " + String.join(", ", bad) + " in names; use letters, digits, spaces and . _ ( ) -.";
        return null;
    }
}
