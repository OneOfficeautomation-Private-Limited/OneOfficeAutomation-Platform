package com.oneofficeautomation.cli;

import com.oneofficeautomation.sdk.OoaException;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Files named on the command line (RU-020, RU-021): Git Bash style paths, a clear message for a file that is not there,
 * and which kind of workspace item a file is, so ooa validate says so instead of reading a form as an agent.
 */
final class CliFiles {
    private CliFiles() {}

    private static final Pattern MSYS = Pattern.compile("^/([a-zA-Z])(?:/(.*))?$");

    /** RU-020: /c/Users/me/a.flow.json (Git Bash, MSYS) is C:/Users/me/a.flow.json on Windows when the name as given is not there. */
    static Path path(String arg, boolean windows) {
        if (arg == null || arg.isBlank()) throw new OoaException("CLI.NO_FILE", "No file given", "Name the file, e.g. ooa run invoices.flow.json.");
        Matcher m = MSYS.matcher(arg.replace('\\', '/'));
        if (windows && m.matches()) {
            Path as = Path.of(m.group(1).toUpperCase(Locale.ROOT) + ":/" + (m.group(2) == null ? "" : m.group(2)));
            if (!exists(arg)) return as;
        }
        try { return Path.of(arg); }
        catch (InvalidPathException e) {
            throw new OoaException("CLI.BAD_PATH", "'" + arg + "' is not a file name this computer accepts: " + e.getReason(),
                    "Write the path as C:/folder/file.flow.json, and put a name with spaces or ' in double quotes.");
        }
    }

    static Path path(String arg) { return path(arg, System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")); }

    private static boolean exists(String arg) {
        try { return Files.exists(Path.of(arg)); } catch (InvalidPathException e) { return false; }
    }

    /** The file's text, or a clear message when it is not there (instead of NoSuchFileException with the bare path). */
    static String read(String arg) throws java.io.IOException {
        Path p = path(arg);
        if (!Files.isRegularFile(p))
            throw new OoaException("CLI.FILE_NOT_FOUND", "File not found: " + p.toAbsolutePath(),
                    "Check the name and folder. In Git Bash put a name with spaces or ' in double quotes (\"Bob's invoices.flow.json\"); "
                            + "C:/folder/file and /c/folder/file paths both work.");
        return Files.readString(p);
    }

    /**
     * RU-021: what kind of item a file is when it is not an agent, by its name the way Studio names items, or by its
     * content for other .json files; null for an agent (*.flow.json, or JSON with an agent's kind).
     */
    static String notAnAgent(String file, Object content) {
        String n = file.replace('\\', '/').toLowerCase(Locale.ROOT);
        String name = n.substring(n.lastIndexOf('/') + 1);
        if (name.endsWith(".flow.json")) return null;
        if (name.endsWith(".form.json")) return "a form";
        if (name.endsWith(".process.json")) return "a workflow (process)";
        if (name.endsWith(".doc.json")) return "a document type";
        if (name.endsWith(".objects.json")) return "an object repository";
        if (n.contains("/ai-skills/") || n.startsWith("ai-skills/")) return "a Prompt Skill";
        if (name.endsWith(".py") || name.endsWith(".ps1") || name.endsWith(".vbs") || name.endsWith(".js")) return "a script";
        if (content instanceof Map<?, ?> m && m.get("kind") instanceof String k
                && java.util.Set.of("TaskBot", "ApiTask", "Process", "Form", "Agent").contains(k)) return null;
        if (content instanceof Map<?, ?> m && m.containsKey("steps")) return null;
        return "not an agent file";
    }
}
