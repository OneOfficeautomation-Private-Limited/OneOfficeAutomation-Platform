package com.oneofficeautomation.agent;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Keeps a runner started at sign-in running (RU-057). The sign-in task starts this instead of the runner itself: Windows'
 * task restart covers a task that fails to start, not a runner that stops later, so a runner that stopped stayed
 * stopped, with nothing written anywhere (javaw has no console).
 *
 * <p>The supervisor starts the runner as a child process, writes everything it prints to {@code logs/runner.log} beside
 * its configuration (kept to a few files of a few MB), and starts it again when it stops unexpectedly, waiting longer
 * each time it stops again soon (5 s, 15 s, 1 min, then 5 min). It ends with the runner when the runner ends normally
 * (exit code 0) or for an update (exit code 75): the update helper waits for this process too, then starts the task
 * again. The reason the runner stopped is handed to the next runner in {@link #LAST_STOP_ENV}, which logs it and tells
 * One CommandCenter.
 */
public final class Supervisor {
    /** The runner's exit code when it stops for an update (Agent.update). */
    public static final int UPDATE_EXIT = 75;
    /** Environment variable that tells the restarted runner why the previous one stopped. */
    public static final String LAST_STOP_ENV = "OOA_RUNNER_LAST_STOP";
    /** System property, set on the runner, with this supervisor's process id (the update helper waits for it). */
    public static final String PID_PROPERTY = "ooa.runner.supervisor";
    static final long MAX_LOG_BYTES = 5L * 1024 * 1024;
    static final int LOG_FILES = 3;
    static final Duration STEADY = Duration.ofMinutes(10);

    private final List<String> command;
    private final Path logFile;
    /** Waits between restarts (a test makes them short). */
    Sleeper sleeper = d -> Thread.sleep(d.toMillis());
    interface Sleeper { void sleep(Duration d) throws InterruptedException; }
    /** At most this many starts (tests); 0 means no limit. */
    int maxStarts = 0;

    /** {@code command} starts the runner (its java and arguments); {@code configDir} is the folder of agent.json. */
    public Supervisor(List<String> command, Path configDir) {
        this.command = List.copyOf(command);
        this.logFile = configDir.resolve("logs").resolve("runner.log");
    }

    public Path logFile() { return logFile; }

    /** How long to wait before the next start after {@code quickStops} stops in a row that came soon after a start. */
    static Duration backoff(int quickStops) {
        return switch (Math.max(quickStops, 1)) {
            case 1 -> Duration.ofSeconds(5);
            case 2 -> Duration.ofSeconds(15);
            case 3 -> Duration.ofMinutes(1);
            default -> Duration.ofMinutes(5);
        };
    }

    /** Runs the runner until it ends normally or for an update; returns its exit code. */
    public int run() throws IOException, InterruptedException {
        Files.createDirectories(logFile.getParent());
        note("Supervisor started (process " + ProcessHandle.current().pid() + "); starting the runner");
        String lastStop = null;
        int quickStops = 0, starts = 0;
        while (true) {
            starts++;
            List<String> cmd = new ArrayList<>(command);
            cmd.add(1, "-D" + PID_PROPERTY + "=" + ProcessHandle.current().pid());
            ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
            if (lastStop != null) pb.environment().put(LAST_STOP_ENV, lastStop);
            else pb.environment().remove(LAST_STOP_ENV);
            Instant began = Instant.now();
            Process p;
            try { p = pb.start(); }
            catch (IOException e) { note("Cannot start the runner: " + e.getMessage()); return 1; }
            Deque<String> tail = new ArrayDeque<>();
            Thread pump = new Thread(() -> copy(p.getInputStream(), tail), "ooa-supervisor-log");
            pump.setDaemon(true);
            pump.start();
            int code = p.waitFor();
            pump.join(2000);
            if (code == 0) { note("The runner ended normally"); return 0; }
            if (code == UPDATE_EXIT) { note("The runner stopped for an update; the update starts it again"); return UPDATE_EXIT; }
            String last;
            synchronized (tail) { last = tail.isEmpty() ? "" : tail.peekLast(); }
            lastStop = java.time.format.DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(LocalDateTime.now().withNano(0)) + " exit code " + code + (last.isBlank() ? "" : ": " + clip(last.strip(), 300));
            quickStops = Duration.between(began, Instant.now()).compareTo(STEADY) < 0 ? quickStops + 1 : 1;
            Duration wait = backoff(quickStops);
            note("The runner stopped unexpectedly (" + lastStop + "); starting it again in " + wait.toSeconds() + " s");
            if (maxStarts > 0 && starts >= maxStarts) return code;
            sleeper.sleep(wait);
        }
    }

    /** Copies the runner's output into the log, keeping its last lines for the stop reason. */
    private void copy(InputStream in, Deque<String> tail) {
        StringBuilder line = new StringBuilder();
        byte[] buf = new byte[8192];
        try {
            for (int n; (n = in.read(buf)) > 0; ) {
                append(buf, n);
                String s = new String(buf, 0, n, StandardCharsets.UTF_8);
                for (char c : s.toCharArray()) {
                    if (c == '\n') { synchronized (tail) { tail.addLast(line.toString()); if (tail.size() > 20) tail.removeFirst(); } line.setLength(0); }
                    else if (c != '\r' && line.length() < 2000) line.append(c);
                }
            }
        } catch (IOException ignored) { }
        if (!line.isEmpty()) synchronized (tail) { tail.addLast(line.toString()); }
    }

    private synchronized void note(String msg) {
        byte[] b = (java.time.format.DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(LocalDateTime.now().withNano(0)) + "  SUPERVISOR  " + msg + System.lineSeparator()).getBytes(StandardCharsets.UTF_8);
        append(b, b.length);
    }

    private synchronized void append(byte[] b, int n) {
        try {
            rotate();
            try (OutputStream o = Files.newOutputStream(logFile, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) { o.write(b, 0, n); }
        } catch (IOException ignored) { }   // a full or locked disk must not stop the runner
    }

    /** runner.log becomes runner.1.log (and so on) once it passes the size limit; the oldest is dropped. */
    private void rotate() throws IOException {
        if (!Files.isRegularFile(logFile) || Files.size(logFile) < MAX_LOG_BYTES) return;
        String base = logFile.getFileName().toString().replaceFirst("\\.log$", "");
        Files.deleteIfExists(logFile.resolveSibling(base + "." + (LOG_FILES - 1) + ".log"));
        for (int i = LOG_FILES - 2; i >= 1; i--) {
            Path f = logFile.resolveSibling(base + "." + i + ".log");
            if (Files.exists(f)) Files.move(f, logFile.resolveSibling(base + "." + (i + 1) + ".log"), StandardCopyOption.REPLACE_EXISTING);
        }
        Files.move(logFile, logFile.resolveSibling(base + ".1.log"), StandardCopyOption.REPLACE_EXISTING);
    }

    static String clip(String s, int max) { return s.length() <= max ? s : s.substring(0, max) + "…"; }

    /** The process the update helper waits for: the supervisor when there is one, else this runner. */
    public static long processToWaitFor() {
        Long sup = Long.getLong(PID_PROPERTY);
        return sup != null && ProcessHandle.of(sup).map(ProcessHandle::isAlive).orElse(false) ? sup : ProcessHandle.current().pid();
    }

    /** Ends this runner when its supervisor is gone (the sign-in task was stopped), so no runner is left behind. */
    public static void endWithSupervisor(Runnable stop) {
        Long sup = Long.getLong(PID_PROPERTY);
        if (sup == null) return;
        ProcessHandle.of(sup).ifPresentOrElse(h -> h.onExit().thenRun(stop), stop);
    }
}
