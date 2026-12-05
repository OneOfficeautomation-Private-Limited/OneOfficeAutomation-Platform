package com.oneofficeautomation.agent;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The runner starts each run's worker with its mode: headless gets no desktop, and every mode reaches the commands. */
class RunModeWorkerTest {

    @Test void theModeComesFromTheJobAndDefaultsToUnattended() {
        assertEquals("attended", Agent.workerMode(Map.of("mode", "attended")));
        assertEquals("headless", Agent.workerMode(Map.of("mode", "headless")));
        assertEquals("unattended", Agent.workerMode(Map.of()));
        assertEquals("unattended", Agent.workerMode(Map.of("mode", "something-else")));
    }

    @Test void headlessWorkersHaveNoDesktopAndEveryWorkerKnowsItsMode() {
        List<String> headless = Agent.workerCommand("java", "headless", "false", Path.of("ws"));
        assertTrue(headless.contains("-Djava.awt.headless=true"), headless.toString());
        assertTrue(headless.contains("-Dooa.runMode=headless"));
        List<String> unattended = Agent.workerCommand("java", "unattended", "false", Path.of("ws"));
        assertTrue(unattended.contains("-Djava.awt.headless=false"), "unattended runs keep the desktop: " + unattended);
        assertTrue(unattended.contains("-Dooa.runMode=unattended"));
        assertTrue(Agent.workerCommand("java", "attended", "true", Path.of("ws")).contains("-Djava.awt.headless=true"), "a runner without a desktop stays without one");
        assertEquals(RunWorker.class.getName(), unattended.get(unattended.size() - 2));
    }

    /** Phase 0.4: the run time limit comes with the job (Settings run_max_hours); without one a run may last 24 hours. */
    @Test void theRunTimeLimitComesFromTheJob() {
        assertEquals(6 * 3600.0, RunWorker.maxRunSeconds(Map.of("max_run_seconds", 6 * 3600)));
        assertEquals(24 * 3600.0, RunWorker.maxRunSeconds(Map.of()), "an older One CommandCenter sends none");
        assertEquals(24 * 3600.0, RunWorker.maxRunSeconds(Map.of("max_run_seconds", 0)));
        assertEquals(24 * 3600.0, RunWorker.maxRunSeconds(Map.of("max_run_seconds", "soon")));
        assertEquals(6 * 3600 + 600, Agent.backstopSeconds(Map.of("max_run_seconds", 6 * 3600)), "the runner's backstop waits 10 minutes more");
        assertEquals(24 * 3600 + 600, Agent.backstopSeconds(Map.of()));
    }
}
