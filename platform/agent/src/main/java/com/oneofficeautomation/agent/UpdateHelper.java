package com.oneofficeautomation.agent;

import java.nio.file.*;
import java.time.Duration;
import java.util.*;

/**
 * Finishes a runner update in its own process, started from a copy of this jar in the temp folder (so it holds no file
 * in the program folder): waits for the runner to exit, moves update/lib into place of lib (keeping the old lib until
 * the new one is in), removes the leftovers and, for a runner started at sign-in, starts its task again (also when the
 * swap failed, so the runner goes on with its old files). Uses the JDK
 * only. Arguments: installation folder, the runner's process id, and optionally the task name.
 */
public final class UpdateHelper {
    private UpdateHelper() { }

    public static void main(String[] a) throws Exception {
        apply(Path.of(a[0]), Long.parseLong(a[1]), a.length > 2 ? a[2] : null);
    }

    /** Moves a folder (a test replaces it to make a move fail). */
    interface Move { void move(Path from, Path to) throws Exception; }
    static Move move = (from, to) -> Files.move(from, to);
    /** Starts a program and does not wait (a test replaces it, so no task is really started). */
    static java.util.function.Consumer<List<String>> start = cmd -> {
        try { new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start(); } catch (Exception ignored) { }
    };
    static int tries = 30;
    static Duration pause = Duration.ofSeconds(1);

    /**
     * True when the new program files are in place. The sign-in task is started again either way: when the swap fails the
     * runner goes on with its old files (kept in lib, or put back from lib.old) instead of staying stopped until the next
     * sign-in. The staged files then stay in update/lib for the next try.
     */
    static boolean apply(Path home, long pid, String task) throws Exception {
        ProcessHandle.of(pid).ifPresent(h -> { try { h.onExit().get(); } catch (Exception ignored) { } });
        Path lib = home.resolve("lib"), staged = home.resolve("update").resolve("lib"), old = home.resolve("lib.old");
        boolean swapped = false;
        try {
            // files may stay locked for a moment after the runner exits (virus scanners, the service manager)
            for (int attempt = 0; attempt < tries && Files.isDirectory(staged) && !swapped; attempt++) {
                try {
                    putBack(lib, old);   // a try before may have failed half-way: the old files go back first
                    Updater.deleteTree(old);
                    move.move(lib, old);
                    try { move.move(staged, lib); swapped = true; }
                    catch (Exception e) { move.move(old, lib); throw e; }
                } catch (Exception e) { Thread.sleep(pause); }
            }
            if (swapped) {
                try { Updater.deleteTree(old); Updater.deleteTree(home.resolve("update")); } catch (Exception ignored) { }
            } else {
                putBack(lib, old);
                Files.deleteIfExists(home.resolve("update").resolve("waiting"));   // nothing waits for OneAgentStudio any more (Updater.waitingMarker)
            }
        } finally {
            if (task != null) start.accept(restartTask(task));
        }
        return swapped;
    }

    /** With lib gone and lib.old there (a swap stopped half-way), lib.old becomes lib again. */
    private static void putBack(Path lib, Path old) {
        if (Files.isDirectory(lib) || !Files.isDirectory(old)) return;
        try { Files.move(old, lib); } catch (Exception ignored) { }
    }

    /** Starts the runner's sign-in task again (a service is started again by Windows itself). */
    static List<String> restartTask(String task) { return List.of("schtasks.exe", "/run", "/tn", task); }
}
