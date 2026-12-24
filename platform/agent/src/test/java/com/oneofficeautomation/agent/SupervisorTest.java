package com.oneofficeautomation.agent;

import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.time.Duration;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** RU-057: the supervisor starts a runner that stopped again, logs why, and ends with it when it ends on purpose. */
class SupervisorTest {

    /** A child that exits with the next code from codes.txt each time it starts, printing a line and its last-stop variable. */
    private static List<String> child(Path dir, int... codes) throws Exception {
        Files.writeString(dir.resolve("codes.txt"), String.join(",", Arrays.stream(codes).mapToObj(String::valueOf).toList()));
        Files.writeString(dir.resolve("Child.java"), """
                import java.nio.file.*;
                public class Child {
                    public static void main(String[] a) throws Exception {
                        Path f = Path.of(a[0]);
                        String[] codes = Files.readString(f).split(",");
                        Files.writeString(f, String.join(",", java.util.Arrays.copyOfRange(codes, 1, codes.length)));
                        System.out.println("last stop seen: " + System.getenv("OOA_RUNNER_LAST_STOP"));
                        System.err.println("Fatal: the disk is full (code " + codes[0] + ")");
                        System.exit(Integer.parseInt(codes[0].trim()));
                    }
                }
                """);
        String java = ProcessHandle.current().info().command().orElseThrow();
        return List.of(java, dir.resolve("Child.java").toString(), dir.resolve("codes.txt").toString());
    }

    @Test void aRunnerThatStopsIsStartedAgainAndTheReasonIsLoggedAndPassedOn() throws Exception {
        Path dir = Files.createTempDirectory("ooa-sup");
        Supervisor s = new Supervisor(child(dir, 3, 0), dir);
        List<Duration> waits = new ArrayList<>();
        s.sleeper = waits::add;
        assertEquals(0, s.run(), "ends when the runner ends normally");
        assertEquals(List.of(Duration.ofSeconds(5)), waits, "one restart after the first quick stop");
        String log = Files.readString(s.logFile());
        assertTrue(log.contains("The runner stopped unexpectedly") && log.contains("exit code 3: Fatal: the disk is full (code 3)"), log);
        assertTrue(log.contains("last stop seen: null"), "the first runner has no last stop");
        assertTrue(log.matches("(?s).*last stop seen: \\d{4}-\\d\\d-\\d\\dT[0-9:]+ exit code 3: Fatal: the disk is full \\(code 3\\).*"), "the second runner is told why: " + log);
        assertTrue(log.contains("The runner ended normally"));
    }

    @Test void anUpdateEndsTheSupervisorSoTheUpdateCanRestartTheTask() throws Exception {
        Path dir = Files.createTempDirectory("ooa-sup");
        Supervisor s = new Supervisor(child(dir, Supervisor.UPDATE_EXIT, 0), dir);
        s.sleeper = d -> fail("no restart for an update");
        assertEquals(Supervisor.UPDATE_EXIT, s.run());
        assertTrue(Files.readString(s.logFile()).contains("stopped for an update"));
    }

    @Test void stopsSoonAfterAStartWaitLongerEachTime() throws Exception {
        assertEquals(Duration.ofSeconds(5), Supervisor.backoff(1));
        assertEquals(Duration.ofSeconds(15), Supervisor.backoff(2));
        assertEquals(Duration.ofMinutes(1), Supervisor.backoff(3));
        assertEquals(Duration.ofMinutes(5), Supervisor.backoff(9));
        Path dir = Files.createTempDirectory("ooa-sup");
        Supervisor s = new Supervisor(child(dir, 1, 1, 1, 0), dir);
        List<Duration> waits = new ArrayList<>();
        s.sleeper = waits::add;
        assertEquals(0, s.run());
        assertEquals(List.of(Duration.ofSeconds(5), Duration.ofSeconds(15), Duration.ofMinutes(1)), waits);
    }

    @Test void withoutASupervisorTheUpdateWaitsForTheRunnerItself() {
        System.clearProperty(Supervisor.PID_PROPERTY);
        assertEquals(ProcessHandle.current().pid(), Supervisor.processToWaitFor());
    }
}
