package com.oneofficeautomation.agent;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Studio step S1, item 6: a runner update waits, staged, while OneAgentStudio is open from the same installation, and
 * the update helper starts the runner's sign-in task again also when the folders could not be swapped.
 */
class StudioUpdateHoldTest {
    final UpdateHelper.Move move = UpdateHelper.move;
    final Consumer<List<String>> start = UpdateHelper.start;
    final int tries = UpdateHelper.tries;
    final Duration pause = UpdateHelper.pause;

    @AfterEach void restore() { UpdateHelper.move = move; UpdateHelper.start = start; UpdateHelper.tries = tries; UpdateHelper.pause = pause; }

    static Path install() throws Exception {
        Path home = Files.createTempDirectory("ooa-s1-update");
        Files.writeString(Files.createDirectories(home.resolve("lib")).resolve("cli-1.jar"), "old");
        Files.writeString(Files.createDirectories(home.resolve("update/lib")).resolve("cli-2.jar"), "new");
        return home;
    }

    static void lock(Path home, long pid) throws Exception {
        Files.writeString(home.resolve("studio.lock"), "{\"pid\": " + pid + ", \"port\": 8710, \"started\": \"2026-12-15T09:00:00Z\"}");
    }

    @Test void theUpdateWaitsWhileStudioIsOpen() throws Exception {
        Path home = install();
        String build = Updater.build(home.resolve("update/lib"));
        assertTrue(Updater.staged(home, build), "staged already: no download needed");
        assertFalse(Updater.staged(home, "another"));

        lock(home, ProcessHandle.current().pid());   // a live process
        assertEquals(Updater.Hold.NEW, Updater.holdForStudio(home, build));
        assertEquals(build, Files.readString(home.resolve("update/waiting")), "Studio sees the marker");
        assertTrue(Updater.heldFor(home, build), "the next heartbeat only checks, nothing is hashed or downloaded");
        assertEquals(Updater.Hold.STILL, Updater.holdForStudio(home, build), "logged once");
        assertEquals("new", Files.readString(home.resolve("update/lib/cli-2.jar")), "the staged files are kept");

        Process done = new ProcessBuilder(ProcessHandle.current().info().command().orElseThrow(), "-version").start();
        done.waitFor(30, java.util.concurrent.TimeUnit.SECONDS);
        lock(home, done.pid());   // Studio closed without removing its lock
        assertFalse(Updater.heldFor(home, build));
        assertEquals(Updater.Hold.NO, Updater.holdForStudio(home, build), "a stale lock does not hold the update");
        assertFalse(Files.exists(home.resolve("update/waiting")));
        Files.delete(home.resolve("studio.lock"));
        assertEquals(Updater.Hold.NO, Updater.holdForStudio(home, build));
    }

    @Test void theSignInTaskStartsAgainWhenTheSwapFails() throws Exception {
        Path home = install();
        Files.writeString(home.resolve("update/waiting"), "b");
        Path staged = home.resolve("update/lib");
        UpdateHelper.move = (from, to) -> { if (from.equals(staged)) throw new java.io.IOException("locked"); Files.move(from, to); };
        UpdateHelper.tries = 2;
        UpdateHelper.pause = Duration.ofMillis(10);
        List<List<String>> started = new ArrayList<>();
        UpdateHelper.start = started::add;

        assertFalse(UpdateHelper.apply(home, -1, "OOA Runner"));
        assertEquals(List.of(List.of("schtasks.exe", "/run", "/tn", "OOA Runner")), started, "the runner does not stay stopped");
        assertEquals("old", Files.readString(home.resolve("lib/cli-1.jar")), "the old program files are intact");
        assertFalse(Files.exists(home.resolve("lib.old")));
        assertEquals("new", Files.readString(staged.resolve("cli-2.jar")), "the staged files stay for the next try");
        assertFalse(Files.exists(home.resolve("update/waiting")));

        // a swap that stopped half-way (lib moved aside) is put back first
        Files.move(home.resolve("lib"), home.resolve("lib.old"));
        assertFalse(UpdateHelper.apply(home, -1, "OOA Runner"));
        assertEquals("old", Files.readString(home.resolve("lib/cli-1.jar")));
        assertEquals(2, started.size());

        // and once the files are free it goes through, starting the task again too
        UpdateHelper.move = move;
        assertTrue(UpdateHelper.apply(home, -1, "OOA Runner"));
        assertEquals("new", Files.readString(home.resolve("lib/cli-2.jar")));
        assertFalse(Files.exists(home.resolve("update")));
        assertEquals(3, started.size());
    }
}
