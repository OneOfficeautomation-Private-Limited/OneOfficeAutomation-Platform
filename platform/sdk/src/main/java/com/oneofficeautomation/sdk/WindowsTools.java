package com.oneofficeautomation.sdk;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

/**
 * Windows' own programs (powershell, reg, rundll32, cmd) by their full path in the Windows folder. Started by name only,
 * Windows looks in the current folder first, so a program of the same name left there would run instead (code scanning,
 * 28 Nov 2026). Elsewhere, or when the file is not where Windows keeps it, the name is used as before.
 */
public final class WindowsTools {
    private WindowsTools() { }

    private static final Map<String, String> UNDER_SYSTEM32 = Map.of(
            "powershell", "WindowsPowerShell\\v1.0\\powershell.exe",
            "reg", "reg.exe",
            "rundll32", "rundll32.exe",
            "cmd", "cmd.exe");

    /** The full path of one of Windows' own programs (powershell, reg, rundll32, cmd; ".exe" may be given), or the name. */
    public static String path(String program) {
        String name = program.toLowerCase(Locale.ROOT).replaceFirst("\\.exe$", "");
        String rel = UNDER_SYSTEM32.get(name);
        if (rel == null || !System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) return program;
        String root = System.getenv("SystemRoot");
        if (root == null || root.isBlank()) root = System.getenv("windir");
        if (root == null || root.isBlank()) return program;
        Path full = Path.of(root, "System32", rel);
        return Files.isRegularFile(full) ? full.toString() : program;
    }
}
