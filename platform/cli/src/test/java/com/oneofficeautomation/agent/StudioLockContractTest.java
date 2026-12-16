package com.oneofficeautomation.agent;

import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** The lock file OneAgentStudio writes (cli StudioLock) as the runner reads it (Updater.studioOpen): the contract. */
class StudioLockContractTest {
    @Test void theRunnerReadsTheLockStudioWrites() throws Exception {
        Path home = Files.createTempDirectory("ooa-s1-contract");
        assertFalse(Updater.studioOpen(home), "no lock");
        Class<?> lock = Class.forName("com.oneofficeautomation.cli.StudioLock");
        var write = lock.getDeclaredMethod("write", Path.class, int.class);
        write.setAccessible(true);
        write.invoke(null, home, 8710);
        assertTrue(Updater.studioOpen(home), "a live Studio holds the installation");

        Process done = new ProcessBuilder(ProcessHandle.current().info().command().orElseThrow(), "-version").start();
        done.waitFor(30, TimeUnit.SECONDS);
        Files.writeString(home.resolve("studio.lock"), "{\"pid\": " + done.pid() + ", \"port\": 8710, \"started\": \"2026-12-15T09:00:00Z\"}");
        assertFalse(Updater.studioOpen(home), "a lock whose process has ended is stale");
        Files.writeString(home.resolve("studio.lock"), "not json");
        assertFalse(Updater.studioOpen(home));
    }
}
