package com.oneofficeautomation.cli;

import com.oneofficeautomation.sdk.JsonLite;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/**
 * OneAgentStudio's lock file, while {@code ooa studio} runs on its own from an installation. The runner of the same
 * installation reads it (agent module, Updater.studioOpen) and holds a program update until Studio is closed, so the
 * file is a contract between the two; keep both comments alike.
 * <pre>
 *   &lt;install&gt;/studio.lock   {"pid": 1234, "port": 8710, "started": "2026-12-15T09:00:00Z"}
 * </pre>
 * pid is Studio's process, port its address on this computer, started when it began (ISO-8601, UTC). The file is
 * removed when Studio ends; a lock whose pid is no longer alive is stale and counts as none.
 * While the runner holds an update it keeps the marker &lt;install&gt;/update/waiting; Studio then shows "An update is ready".
 */
final class StudioLock {
    static final String FILE = "studio.lock";

    private StudioLock() { }

    /** The installation folder (with bin and lib) this program runs from, or null for a build from source. */
    static Path installHome() {
        try {
            Path p = Path.of(StudioLock.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path lib = p.getParent();
            if (p.toString().endsWith(".jar") && lib != null && lib.getFileName() != null && lib.getFileName().toString().equals("lib")) return lib.getParent();
        } catch (Exception ignored) { }
        return null;
    }

    /** Writes the lock for this process; it is removed again when the process ends (while it still names this process). */
    static Path write(Path home, int port) throws IOException {
        Path lock = home.resolve(FILE);
        long pid = ProcessHandle.current().pid();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("pid", pid);
        m.put("port", port);
        m.put("started", Instant.now().toString());
        Files.writeString(lock, JsonLite.write(m), StandardCharsets.UTF_8);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> remove(lock, pid), "ooa-studio-lock"));
        return lock;
    }

    /** Removes the lock when it is this process's (another Studio may have written its own since). */
    static void remove(Path lock, long pid) {
        try { if (pid(lock) == pid) Files.deleteIfExists(lock); } catch (Exception ignored) { }
    }

    /** The pid in a lock file, or -1 when it is missing or unreadable. */
    static long pid(Path lock) {
        try { return ((Map<?, ?>) JsonLite.parse(Files.readString(lock))).get("pid") instanceof Number n ? n.longValue() : -1; }
        catch (Exception e) { return -1; }
    }

    /** True when the runner of this installation holds an update until Studio is closed. */
    static boolean updateWaiting(Path home) { return home != null && Files.exists(home.resolve("update").resolve("waiting")); }
}
