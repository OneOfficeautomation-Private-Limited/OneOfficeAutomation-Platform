package com.oneofficeautomation.agent;

import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.io.*;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;

/**
 * The Bot Agent: registers this device with Control Room, sends heartbeats, takes jobs one at a time and runs each bot
 * in its own worker process (crash isolation), relays live events, credential requests and stop/pause/resume, and
 * watches this machine for One CommandCenter triggers (files and folders, windows, processes, services, hotkeys).
 */
public final class Agent {
    public static final String VERSION = com.oneofficeautomation.sdk.BuildInfo.VERSION;
    private final Path configFile, workspace;
    private final Map<String, Object> config;
    private final AgentClient client;
    private volatile Worker active;
    private volatile boolean stopping;
    /** The build of this runner's program files (null for a build from source); sent with each heartbeat. */
    private final String build = Updater.build(Updater.lib());
    private volatile boolean updating;
    /** The toolkits this runner has (id@version), sent with the first heartbeat and when One CommandCenter asks. */
    static final List<String> TOOLKITS = toolkits();
    private volatile boolean toolkitsSent;

    static List<String> toolkits() {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> m : com.oneofficeautomation.packages.FirstPartyPackages.registry().allManifests()) out.add(m.get("id") + "@" + m.get("version"));
        return out;
    }
    private final ExecutorService io = Executors.newCachedThreadPool(r -> { Thread t = new Thread(r, "ooa-agent-io"); t.setDaemon(true); return t; });
    private final LocalTriggers localTriggers;
    long heartbeatMs = 10_000, pollMs = 2_000, triggerPollMs = 2_000;
    /** How long One CommandCenter may hold a request for work before answering (the long poll), in seconds. */
    long waitSeconds = 25;

    /** Heartbeat and job-poll intervals in milliseconds (defaults 10 s and 2 s); a poll under a second also turns the long poll off. */
    public Agent intervals(long heartbeat, long poll) { heartbeatMs = heartbeat; pollMs = poll; if (poll < 1000) waitSeconds = 0; return this; }

    // ---------------- configuration ----------------
    public static Path defaultConfig() { return Path.of(System.getProperty("user.home"), ".ooa-agent", "agent.json"); }

    public static String hostname() { try { return InetAddress.getLocalHost().getHostName(); } catch (Exception e) { return "unknown"; } }

    /** One-time registration with a key created in Control Room > Devices. Writes the device credentials to the config file. */
    public static Map<String, Object> register(String url, String key, String name, Path configFile) throws IOException { return register(url, key, name, configFile, null); }

    /** As above; {@code ca} is a certificate to trust for an HTTPS One CommandCenter (copied next to the config as ca.cer). */
    public static Map<String, Object> register(String url, String key, String name, Path configFile, Path ca) throws IOException { return register(url, key, name, configFile, ca, null, null, null); }

    /**
     * As above, with the network settings: {@code proxy} system, none or http://host:port; {@code proxyUser} and
     * {@code proxyPassword} (plain text here; stored encrypted) for a proxy that asks for them.
     */
    public static Map<String, Object> register(String url, String key, String name, Path configFile, Path ca, String proxy, String proxyUser, String proxyPassword) throws IOException {
        Path keptCa = null;
        if (ca != null) {
            Files.createDirectories(configFile.getParent());
            keptCa = configFile.resolveSibling("ca.cer");
            if (!ca.toAbsolutePath().equals(keptCa.toAbsolutePath())) Files.copy(ca, keptCa, StandardCopyOption.REPLACE_EXISTING);
        }
        Network net = new Network(keptCa, proxy, proxyUser, proxyUser == null || proxyPassword == null ? null : Network.protect(proxyPassword, configFile.toAbsolutePath().getParent()));
        Map<String, Object> r = new AgentClient(url, null, null, net).post("register",
                Map.of("key", key, "name", name == null ? hostname() : name, "hostname", hostname(), "os", System.getProperty("os.name") + " " + System.getProperty("os.version"), "agent_version", VERSION));
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("url", url.replaceAll("/+$", ""));
        cfg.put("device_id", r.get("device_id"));
        cfg.put("secret", r.get("secret"));
        cfg.put("name", r.get("name"));
        net.into(cfg);
        Files.createDirectories(configFile.getParent());
        Files.writeString(configFile, JsonLite.write(cfg), StandardCharsets.UTF_8);
        try { Files.setPosixFilePermissions(configFile, PosixFilePermissions.fromString("rw-------")); } catch (UnsupportedOperationException ignored) { /* Windows: user profile ACLs apply */ }
        return Map.of("device_id", r.get("device_id"), "name", r.get("name"), "config", configFile.toString());
    }

    /**
     * The registration in {@code configFile} when it is for One CommandCenter at {@code url} and that One CommandCenter
     * still accepts it, else null: setup run again (an update or repair) keeps the runner instead of registering anew.
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> existingRegistration(String url, Path configFile) {
        try {
            if (!Files.exists(configFile)) return null;
            Map<String, Object> cfg = (Map<String, Object>) JsonLite.parse(Files.readString(configFile));
            if (!url.replaceAll("/+$", "").equalsIgnoreCase(String.valueOf(cfg.get("url")))) return null;
            new AgentClient(url, (String) cfg.get("device_id"), (String) cfg.get("secret"), Network.from(cfg)).post("heartbeat", Map.of("agent_version", VERSION, "diagnose", true));
            return Map.of("device_id", cfg.get("device_id"), "name", String.valueOf(cfg.get("name")), "config", configFile.toString());
        } catch (Exception e) {
            return null;    // unreadable, deleted or disabled on One CommandCenter, or not reachable: register again
        }
    }

    @SuppressWarnings("unchecked")
    public Agent(Path configFile, Path workspace) throws IOException {
        this.configFile = configFile;
        if (!Files.exists(configFile)) throw new OoaException("AGENT.NOT_REGISTERED", "This runner is not registered (no " + configFile + ")", "Run: ooa agent register --url <One CommandCenter URL> --key <registration key>");
        this.config = (Map<String, Object>) JsonLite.parse(Files.readString(configFile));
        this.workspace = workspace;
        Files.createDirectories(workspace.resolve("logs"));
        this.client = new AgentClient((String) config.get("url"), (String) config.get("device_id"), (String) config.get("secret"), Network.from(config));
        this.localTriggers = new LocalTriggers(new LocalTriggers.Reporter() {
            public void fired(String id, Map<String, Object> event) { client.post("trigger-fired", Map.of("trigger_id", id, "event", event)); }
            public void status(String id, String error) { Map<String, Object> b = new HashMap<>(); b.put("trigger_id", id); b.put("error", error); client.post("trigger-status", b); }
        }, new LocalTriggers.SystemProbe(), LocalTriggers.systemHotkeys(), LocalTriggers.systemInput(), this::log);
    }

    /**
     * Changes the network settings in a runner's config file (ooa agent network); null leaves a value as it is. Returns
     * the settings now in force, without the password.
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> network(Path configFile, String proxy, String proxyUser, String proxyPassword, Path ca) throws IOException {
        if (!Files.exists(configFile)) throw new OoaException("AGENT.NOT_REGISTERED", "This runner is not registered (no " + configFile + ")", "Register the runner first: ooa agent register --url <One CommandCenter address> --key <registration key>.");
        Map<String, Object> cfg = new LinkedHashMap<>((Map<String, Object>) JsonLite.parse(Files.readString(configFile)));
        Network now = Network.from(cfg);
        Path keptCa = now.ca();
        if (ca != null) { keptCa = configFile.resolveSibling("ca.cer"); if (!ca.toAbsolutePath().equals(keptCa.toAbsolutePath())) Files.copy(ca, keptCa, StandardCopyOption.REPLACE_EXISTING); }
        String user = proxyUser == null ? now.proxyUser() : proxyUser.isBlank() ? null : proxyUser;
        String pw = user == null ? null : proxyPassword != null ? Network.protect(proxyPassword, configFile.toAbsolutePath().getParent()) : now.proxyPassword();
        Network next = new Network(keptCa, proxy == null ? now.proxy() : proxy, user, pw);
        next.into(cfg);
        Files.writeString(configFile, JsonLite.write(cfg), StandardCharsets.UTF_8);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("proxy", next.proxy()); out.put("proxy_user", next.proxyUser() == null ? "" : next.proxyUser()); out.put("ca", next.ca() == null ? "" : next.ca().toString());
        return out;
    }

    /**
     * Points a registered runner at a new One CommandCenter address (ooa agent move), keeping its registration: for a
     * One CommandCenter that moved (to the cloud, a new server) with its data copied or restored. The new address must
     * accept this runner's credentials before anything is saved; a new certificate authority file may come along.
     */
    @SuppressWarnings("unchecked")
    public static String moveTo(Path configFile, String url, Path ca) throws IOException {
        if (!Files.exists(configFile)) throw new OoaException("AGENT.NOT_REGISTERED", "This runner is not registered (no " + configFile + ")", "Register the runner first: ooa agent register --url <One CommandCenter address> --key <registration key>.");
        if (url == null || !url.matches("(?i)https?://[^\\s/]+.*")) throw new OoaException("AGENT.BAD_URL", "One CommandCenter address starts with https:// (or http://)", "Give One CommandCenter's address starting with https:// (or http://).");
        Map<String, Object> cfg = new LinkedHashMap<>((Map<String, Object>) JsonLite.parse(Files.readString(configFile)));
        Network now = Network.from(cfg);
        Path newCa = null;
        if (ca != null) { newCa = configFile.resolveSibling("ca.cer.new"); Files.copy(ca, newCa, StandardCopyOption.REPLACE_EXISTING); }
        String clean = url.replaceAll("/+$", "");
        try {
            new AgentClient(clean, (String) cfg.get("device_id"), (String) cfg.get("secret"), new Network(newCa != null ? newCa : now.ca(), now.proxy(), now.proxyUser(), now.proxyPassword()))
                .post("heartbeat", Map.of("agent_version", VERSION, "diagnose", true));
        } catch (RuntimeException e) {
            if (newCa != null) Files.deleteIfExists(newCa);
            throw new OoaException("AGENT.MOVE_REFUSED", "One CommandCenter at " + clean + " did not accept this runner: " + e.getMessage(),
                "Copy or restore the old One CommandCenter's data there first (its runners come with it), or register this runner again");
        }
        Path keptCa = now.ca();
        if (newCa != null) { keptCa = configFile.resolveSibling("ca.cer"); Files.move(newCa, keptCa, StandardCopyOption.REPLACE_EXISTING); }
        new Network(keptCa, now.proxy(), now.proxyUser(), now.proxyPassword()).into(cfg);
        String old = String.valueOf(cfg.get("url"));
        cfg.put("url", clean);
        Path tmp = configFile.resolveSibling(configFile.getFileName() + ".new");
        Files.writeString(tmp, JsonLite.write(cfg), StandardCharsets.UTF_8);
        Files.move(tmp, configFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        return old;
    }

    /**
     * Updates the program files from One CommandCenter (it asked, and nothing is running): stages them, starts the helper
     * that swaps them once this process ends, and exits. A service is started again by Windows; a runner started at sign-in
     * by the helper. Failing leaves everything as it was.
     */
    void update(Map<String, Object> u) {
        Path lib = Updater.lib();
        try {
            if (lib == null || !DesktopSession.WINDOWS) { log("info", "One CommandCenter offers update " + u.get("version") + ", but this runner is not an installation on Windows; update it by hand"); return; }
            Path home = lib.getParent();
            if (Updater.heldFor(home, u.get("build"))) return;   // waits for OneAgentStudio to close, as logged before
            // staged earlier and held for OneAgentStudio: the files are there and checked again, nothing is downloaded
            if (!Updater.staged(home, u.get("build"))) {
                log("Updating to " + u.get("version") + " (build " + u.get("build") + ") from One CommandCenter");
                Updater.stage(lib, new Updater.Source() {
                    public Map<String, Object> manifest() { return client.getJson("update/manifest"); }
                    public byte[] file(String name) { return client.getBytes("update/file?name=" + java.net.URLEncoder.encode(name, StandardCharsets.UTF_8)); }
                });
            }
            if (active != null) { log("warning", "A run started while updating; the update waits for the next heartbeat"); Updater.deleteTree(home.resolve("update")); return; }
            // OneAgentStudio open from this installation (its studio.lock): restarting would take its files away, so the
            // update waits, staged, until Studio is closed; the next heartbeat tries again
            switch (Updater.holdForStudio(home, u.get("build"))) {
                case NEW -> { log("The update waits until OneAgentStudio is closed"); return; }
                case STILL -> { return; }
                case NO -> { }
            }
            stopping = true;
            endWorkers();   // a process of this runner still open would hold the program files
            String task = System.getProperty("ooa.runner.task");
            Updater.launch(lib.getParent(), task);
            log("Update staged; restarting " + (task != null ? "through the task " + task : System.getProperty("ooa.runner.service") != null ? "(Windows starts the service again)" : "(start the runner again)"));
            System.exit(75);
        } catch (Exception e) {
            log("error", "Update failed, staying on this version: " + e.getMessage());
        } finally { updating = false; }
    }

    /**
     * Takes a new secret from One CommandCenter (its heartbeat asked for it) and saves it in the config file: written to
     * a new file first, then moved over the old one, so the file always holds a working secret.
     */
    synchronized void rotateSecret() {
        try {
            Map<String, Object> r = client.post("rotate", Map.of());
            String s = (String) r.get("secret");
            if (s == null || s.isBlank()) return;
            Map<String, Object> cfg = new LinkedHashMap<>(config);
            cfg.put("secret", s);
            Path tmp = configFile.resolveSibling(configFile.getFileName() + ".new");
            Files.writeString(tmp, JsonLite.write(cfg), StandardCharsets.UTF_8);
            Files.move(tmp, configFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            config.put("secret", s);
            client.secret(s);
            log("Runner secret rotated");
        } catch (Exception e) { log("warning", "Could not rotate the runner secret (the old one keeps working): " + e.getMessage()); }
    }

    /** The runner's log level, set in One CommandCenter and received with each heartbeat: error, warning, info or debug. */
    volatile String logLevel = "info";
    /** What to do with the screen after an unattended run (nothing, lock, sign_out), set in One CommandCenter. */
    volatile String afterRun = "nothing";
    static final List<String> LEVELS = List.of("error", "warning", "info", "debug");

    void log(String msg) { log("info", msg); }

    void log(String level, String msg) {
        if (LEVELS.indexOf(level) > LEVELS.indexOf(logLevel)) return;
        String line = java.time.format.DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(LocalDateTime.now().withNano(0)) + "  " + (level.equals("info") ? "" : level.toUpperCase(Locale.ROOT) + "  ") + msg;
        System.err.println(line);
        health.remember(line);
    }

    /** CPU and memory use, recent log lines and a screen picture, for One CommandCenter's Runners page. */
    final RunnerHealth health = new RunnerHealth();
    /** Maintenance set in One CommandCenter (drain or stop), or null; the runner takes no new work meanwhile. */
    volatile String maintenance;

    /** Sends what One CommandCenter asked for: the logs, or a picture of the screen (or why there is none). */
    void send(String kind) {
        Map<String, Object> b = new HashMap<>();
        try {
            if (kind.equals("logs")) b.put("text", health.logs(workspace));
            else b.put("image", RunnerHealth.screen(DesktopSession.state()));
        } catch (IOException | RuntimeException e) { b.put("error", e.getMessage() == null ? e.toString() : e.getMessage()); }
        try { client.post(kind, b); log(kind.equals("logs") ? "Sent the logs One CommandCenter asked for" : "Sent the screen picture One CommandCenter asked for"); }
        catch (OoaException e) { log("warning", "Could not send the " + kind + " One CommandCenter asked for: " + e.getMessage()); }
    }

    /**
     * A person's device credentials from My devices (round 3, item 9 B4): check them on this computer, and with
     * {@code apply} also set them as the Windows sign-in after a restart. The answer says only whether it worked.
     */
    void deviceLogin(Map<String, Object> dl) {
        boolean apply = Boolean.TRUE.equals(dl.get("apply"));
        Map<String, Object> b = new HashMap<>();
        try {
            AutoLogon.check((String) dl.get("username"), (String) dl.get("password"));
            if (apply) AutoLogon.apply((String) dl.get("username"), (String) dl.get("password"));
            b.put("ok", true);
        } catch (RuntimeException e) { b.put("error", e.getMessage() == null ? e.toString() : e.getMessage()); }
        try {
            client.post("login", b);
            if (b.containsKey("ok")) log(apply ? "Device credentials checked and set as the Windows sign-in, as asked in My devices" : "Device credentials checked, as asked in My devices");
            else log("warning", "Device credentials did not work: " + b.get("error"));
        } catch (OoaException e) { log("warning", "Could not answer the device credentials check: " + e.getMessage()); }
    }

    // ---------------- main loop ----------------
    public void run() {
        log("ONEOFFICEAUTOMATION OneRunner " + VERSION + " for runner '" + config.get("name") + "' connected to " + config.get("url"));
        log("Workspace: " + workspace);
        if (lastStop != null) log("warning", "Started again by the supervisor; the runner had stopped unexpectedly at " + lastStop + ". The full output is in logs\\runner.log beside the runner's configuration.");
        com.oneofficeautomation.packages.FirstPartyPackages.warmUp();   // e.g. PDF's font list, so the first PDF step does not wait for it
        ScheduledExecutorService hb = Executors.newSingleThreadScheduledExecutor(r -> { Thread t = new Thread(r, "ooa-agent-heartbeat"); t.setDaemon(true); return t; });
        dropOldOutput();
        sendKeptResults();
        hb.scheduleWithFixedDelay(this::heartbeat, 0, heartbeatMs, TimeUnit.MILLISECONDS);
        localTriggers.start(triggerPollMs);
        while (!stopping) {
            try {
                if (active == null) {
                    long asked = System.currentTimeMillis();
                    Map<String, Object> r = client.post(waitSeconds > 0 ? "jobs/next?wait=" + waitSeconds : "jobs/next", Map.of());
                    if (r.get("job") instanceof Map<?, ?> job) { @SuppressWarnings("unchecked") Map<String, Object> j = (Map<String, Object>) job; execute(j); continue; }
                    if (Boolean.TRUE.equals(r.get("check"))) io.submit(this::heartbeat);
                    // One CommandCenter held the request (long poll): ask again at once; an older one answers at once, so wait as before
                    if (System.currentTimeMillis() - asked >= pollMs) continue;
                }
            } catch (OoaException e) { log("warning", "One CommandCenter: " + e.getMessage()); }
            try { Thread.sleep(pollMs); } catch (InterruptedException e) { break; }
        }
        hb.shutdownNow();
        localTriggers.stop();
        endWorkers();
    }

    /** Why the runner before this one stopped (from the supervisor, RU-057), sent once with the first heartbeat. */
    final String lastStop = Optional.ofNullable(System.getenv(Supervisor.LAST_STOP_ENV)).filter(s -> !s.isBlank()).map(s -> Supervisor.clip(s, 400)).orElse(null);
    private volatile boolean lastStopSent;

    public void stop() { stopping = true; Worker w = active; if (w != null) w.send(Map.of("type", "cancel")); }

    @SuppressWarnings("unchecked")
    void heartbeat() {
        try {
            Worker w = active;
            dropIdleStandby(System.currentTimeMillis());
            Map<String, Object> beat = new HashMap<>(Map.of("agent_version", VERSION, "hostname", hostname(), "os", System.getProperty("os.name"),
                    "running", running(w), "up_seconds", (System.nanoTime() - startedNanos) / 1_000_000_000L, "session", DesktopSession.state(), "build", build == null ? "" : build));
            if (!toolkitsSent) beat.put("toolkits", TOOLKITS);
            if (lastStop != null && !lastStopSent) beat.put("last_stop", lastStop);
            beat.putAll(health.usage());
            Map<String, Object> r = client.post("heartbeat", beat);
            toolkitsSent = !Boolean.TRUE.equals(r.get("send_toolkits"));
            lastStopSent = true;
            if (r.get("update") instanceof Map<?, ?> u && w == null && !updating) { updating = true; io.submit(() -> update((Map<String, Object>) u)); }
            if (w != null) {
                if (((List<Object>) r.getOrDefault("cancel", List.of())).contains(w.runId)) w.cancel();
                else if (((List<Object>) r.getOrDefault("pause", List.of())).contains(w.runId)) w.send(Map.of("type", "pause"));
                else if (((List<Object>) r.getOrDefault("resume", List.of())).contains(w.runId)) w.send(Map.of("type", "resume"));
            }
            localTriggers.update(r.get("local_triggers") instanceof List<?> l ? (List<Object>) l : (List<Object>) r.getOrDefault("file_triggers", List.of()));
            if (r.get("log_level") instanceof String lv && LEVELS.contains(lv) && !lv.equals(logLevel)) { logLevel = lv; log("Log level set to " + lv + " by One CommandCenter"); }
            if (r.get("after_run") instanceof String ar && !ar.equals(afterRun)) { afterRun = ar; log("After unattended runs: " + ar + " (set in One CommandCenter)"); }
            if (Boolean.TRUE.equals(r.get("rotate"))) rotateSecret();
            String mt = r.get("maintenance") instanceof String x ? x : null;
            if (!Objects.equals(mt, maintenance)) { maintenance = mt; log(mt == null ? "Maintenance ended in One CommandCenter" : "In maintenance (" + mt + ", set in One CommandCenter): no new work"); }
            if (Boolean.TRUE.equals(r.get("send_logs"))) io.submit(() -> send("logs"));
            if (Boolean.TRUE.equals(r.get("send_screen"))) io.submit(() -> send("screen"));
            if (r.get("device_login") instanceof Map<?, ?> dl) io.submit(() -> deviceLogin((Map<String, Object>) dl));
        } catch (OoaException e) { log("warning", "Heartbeat failed: " + e.getMessage()); }
        catch (RuntimeException e) { log("error", "Heartbeat error: " + e); }
    }

    // ---------------- running one job ----------------
    /** A bot running in its own JVM; the protocol is one JSON object per line on stdin/stdout. */
    final class Worker {
        final String runId; final Process proc; final BufferedWriter in;
        /** Done when the worker has sent its result; it may stay a few seconds longer to show how the run ended. */
        final CompletableFuture<Void> ended = new CompletableFuture<>();
        final List<Object> pending = Collections.synchronizedList(new ArrayList<>());
        volatile Map<String, Object> result; volatile boolean cancelled;
        Worker(String runId, Process p) { this.runId = runId; this.proc = p; this.in = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8)); }
        synchronized void send(Object msg) {
            try { in.write(JsonLite.write(msg)); in.newLine(); in.flush(); } catch (IOException ignored) { /* worker already ended */ }
        }
        void cancel() {
            if (cancelled) return;
            cancelled = true;
            send(Map.of("type", "cancel"));
            io.submit(() -> { try { if (!proc.waitFor(15, TimeUnit.SECONDS)) { log("warning", "Run " + runId + " did not stop in time; ending its worker"); proc.descendants().forEach(ProcessHandle::destroyForcibly); proc.destroyForcibly(); } } catch (InterruptedException ignored) { } });
        }
    }

    /** The run's mode from One CommandCenter: attended, unattended (the default) or headless. */
    /** How long the runner waits for a run's worker before ending it: the run time limit plus 10 minutes. */
    static long backstopSeconds(Map<String, Object> job) { return (long) RunWorker.maxRunSeconds(job) + 600; }

    static String workerMode(Map<String, Object> job) {
        String m = String.valueOf(job.getOrDefault("mode", "unattended"));
        return List.of("attended", "unattended", "headless").contains(m) ? m : "unattended";
    }

    /**
     * The worker's command line. A headless run gets no desktop (java.awt.headless, and browsers open without a window);
     * every run tells its commands the mode (ooa.runMode), so an unattended one never waits for a person.
     */
    static List<String> workerCommand(String javaBin, String mode, String runnerHeadless, Path workspace) {
        return List.of(javaBin, "-Djava.awt.headless=" + (mode.equals("headless") ? "true" : runnerHeadless), "-Dooa.runMode=" + mode,
                "-cp", System.getProperty("java.class.path"), RunWorker.class.getName(), workspace.toString());
    }

    // ---------------- workers started ahead ----------------
    /** A worker process that waits for its job; its own output goes to {@code log} until it knows its run. */
    record Started(Process proc, String mode, Path log, long at) {}

    /** The worker kept ready for the next run, so the run does not wait for the program and its toolkits to load. */
    private Started standby;
    /** The last run's worker, which may still show how that run ended. */
    private volatile Worker previous;
    /** Without a new run for this long, the ready worker ends and gives its memory back. */
    static final long STANDBY_MS = 5 * 60_000L;
    /** A ready worker is not started when the computer has less free memory than this. */
    static final long STANDBY_FREE_BYTES = 1_500_000_000L;

    private Started startWorker(String mode) throws IOException {
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Path out = workspace.resolve("logs").resolve("worker-" + UUID.randomUUID() + ".tmp");
        ProcessBuilder pb = new ProcessBuilder(workerCommand(javaBin, mode, System.getProperty("java.awt.headless", "false"), workspace));
        pb.redirectError(ProcessBuilder.Redirect.appendTo(out.toFile()));
        return new Started(pb.start(), mode, out, System.currentTimeMillis());
    }

    private synchronized Started takeStandby(String mode) {
        Started s = standby;
        standby = null;
        if (s == null) return null;
        if (s.proc().isAlive() && s.mode().equals(mode)) return s;
        endStandby(s);
        return null;
    }

    private synchronized void prepareStandby(String mode) {
        if (standby != null && standby.proc().isAlive() && standby.mode().equals(mode)) return;
        if (standby != null) { endStandby(standby); standby = null; }
        if (stopping || updating || maintenance != null || freeMemory() < STANDBY_FREE_BYTES) return;
        try { standby = startWorker(mode); }
        catch (IOException e) { log("debug", "No worker started ahead: " + e.getMessage()); }
    }

    synchronized void dropIdleStandby(long now) {
        if (standby == null || (now - standby.at() < STANDBY_MS && maintenance == null && standby.proc().isAlive())) return;
        endStandby(standby);
        standby = null;
    }

    private static long freeMemory() {
        return java.lang.management.ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os ? os.getFreeMemorySize() : Long.MAX_VALUE;
    }

    /** The output files of workers that ended together with the runner before this one (a crash, a power cut). */
    private void dropOldOutput() {
        try (var files = Files.list(workspace.resolve("logs"))) {
            for (Path f : files.filter(x -> x.getFileName().toString().matches("worker-[0-9a-f-]{36}\\.tmp")).toList()) Files.deleteIfExists(f);
        } catch (IOException ignored) { /* still in use: next time */ }
    }

    /** Ends a worker that has no job yet; it holds nothing to save. */
    private static void endStandby(Started s) {
        s.proc().destroy();
        s.proc().onExit().thenRun(() -> { try { Files.deleteIfExists(s.log()); } catch (IOException ignored) { } });
    }

    /** What a worker printed before it knew its run (or when it crashed) joins the run's log. */
    private static synchronized void keepOutput(Started s, Path logFile) {
        try {
            if (!Files.exists(s.log())) return;
            byte[] b = Files.readAllBytes(s.log());
            if (b.length > 0) Files.write(logFile, b, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            Files.deleteIfExists(s.log());
        } catch (IOException ignored) { /* the log is a help, never a reason for a run to fail */ }
    }

    /** Waits until the last run's worker has ended, asking it to close its window now: two runs never share the desktop. */
    private void closePrevious() {
        Worker p = previous;
        previous = null;
        if (p == null || !p.proc.isAlive()) return;
        p.send(Map.of("type", "close"));
        try { if (!p.proc.waitFor(60, TimeUnit.SECONDS)) { log("warning", "The worker of run " + p.runId + " did not end; ending it"); p.proc.destroyForcibly(); } }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private void endWorkers() {
        synchronized (this) { if (standby != null) { endStandby(standby); standby = null; } }
        closePrevious();
    }

    @SuppressWarnings("unchecked")
    void execute(Map<String, Object> job) {
        String runId = (String) job.get("run_id");
        String mode = workerMode(job);
        log("Starting run " + runId + ": " + job.get("bot_path") + " v" + job.get("version") + " (" + mode + ")");
        Path logFile = workspace.resolve("logs").resolve(runId + ".log");
        String screen = DesktopSession.problem(mode, (Map<String, Object>) job.get("flow"), DesktopSession.state());
        if (screen != null) {
            log("warning", "Run " + runId + " not started: " + screen);
            reportResult(runId, Map.of("status", "failed", "error", Map.of("code", "RUN.NO_DESKTOP", "message", screen,
                    "suggestedFix", "Sign in on the runner and leave it unlocked, or send the run to a runner where someone is signed in")));
            return;
        }
        closePrevious();
        Worker w;
        Started s;
        try {
            Started ahead = takeStandby(mode);
            s = ahead != null ? ahead : startWorker(mode);
            w = new Worker(runId, s.proc());
            if (ahead != null) prepareStandby(mode);   // runs come one after another: have the next one's worker ready too
        } catch (IOException e) {
            client.post("runs/" + runId + "/finish", Map.of("result", Map.of("status", "failed", "error", Map.of("code", "AGENT.WORKER_START_FAILED", "message", e.getMessage()))));
            return;
        }
        active = w;
        Worker wk = w;
        Future<?> reader = io.submit(() -> readWorker(wk, job));
        ScheduledExecutorService flusher = Executors.newSingleThreadScheduledExecutor(r -> { Thread t = new Thread(r, "ooa-agent-events"); t.setDaemon(true); return t; });
        flusher.scheduleWithFixedDelay(() -> flush(wk), 1, 1, TimeUnit.SECONDS);
        w.send(job);
        try {
            // a backstop for a worker that never ends: the run time limit plus 10 minutes for the worker to report
            try { CompletableFuture.anyOf(w.ended, w.proc.onExit()).get(backstopSeconds(job), TimeUnit.SECONDS); }
            catch (TimeoutException e) { w.proc.destroyForcibly(); }
            if (!w.ended.isDone()) reader.get(10, TimeUnit.SECONDS);   // it ended without a word: read what it still said
        } catch (Exception ignored) { }
        flusher.shutdown();   // lines being sent just now arrive before the result
        try { flusher.awaitTermination(65, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        Map<String, Object> result = w.result;
        if (result == null) {
            String tail = "";
            try { w.proc.waitFor(10, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            keepOutput(s, logFile);
            try { List<String> lines = Files.readAllLines(logFile); tail = String.join("\n", lines.subList(Math.max(0, lines.size() - 5), lines.size())); } catch (IOException ignored) { }
            result = w.cancelled ? Map.of("status", "stopped", "error", Map.of("code", "RUN.CANCELLED", "message", "Stopped from One CommandCenter"))
                    : Map.of("status", "failed", "error", Map.of("code", "AGENT.WORKER_CRASHED", "message", "The agent's worker process ended unexpectedly (exit " + w.proc.exitValue() + ")",
                            "suggestedFix", "See the agent log " + logFile + (tail.isBlank() ? "" : ": " + tail)));
        }
        deliver(runId, result, w);
        log("Finished run " + runId + ": " + result.get("status"));
        previous = w;
        w.proc.onExit().thenRun(() -> keepOutput(s, logFile));
        active = null;
        prepareStandby(mode);
        if (mode.equals("unattended") && !"nothing".equals(afterRun)) closePrevious();   // before the screen is locked or signed out
        if (mode.equals("unattended")) { String done = DesktopSession.afterRun(afterRun); if (done != null) log("After the run: " + done); }
    }

    /** Sends a result without a worker (a run that did not start). */
    void reportResult(String runId, Map<String, Object> result) { deliver(runId, result, null); }

    private final long startedNanos = System.nanoTime();
    /** Runs that ended here and whose result One CommandCenter does not have yet; each heartbeat names them. */
    private final Set<String> unsent = ConcurrentHashMap.newKeySet();

    private List<String> running(Worker w) {
        Set<String> out = new LinkedHashSet<>(unsent);
        if (w != null) out.add(w.runId);
        return List.copyOf(out);
    }

    /**
     * Sends the last log lines and the result of a run. While One CommandCenter cannot be reached (a cut line, a restart)
     * it tries again until it can, and the result is kept on disk meanwhile, so a restart of the runner does not lose it:
     * work that was done is never reported as lost, nor done again. Sending it twice is harmless, as One CommandCenter
     * ignores a result for a run that is no longer running.
     */
    private void deliver(String runId, Map<String, Object> result, Worker w) {
        unsent.add(runId);
        Path kept = unsentFile(runId);
        try {
            for (int attempt = 1; ; attempt++) {
                try {
                    try { if (w != null) sendEvents(w); }
                    catch (OoaException e) { if (laterMayWork(e)) throw e; }   // log lines refused never hold up the result
                    client.post("runs/" + runId + "/finish", Map.of("result", result));
                    break;
                } catch (OoaException e) {
                    if (!laterMayWork(e)) { log("error", "Could not report the result of " + runId + ": " + e.getMessage()); break; }
                    if (attempt == 1) {
                        log("warning", "The result of " + runId + " waits until One CommandCenter can be reached: " + e.getMessage());
                        try { Files.createDirectories(kept.getParent()); Files.writeString(kept, JsonLite.write(result), StandardCharsets.UTF_8); }
                        catch (IOException x) { log("warning", "The result could not be kept on disk: " + x.getMessage()); }
                    }
                    if (stopping) return;   // the file is sent when the runner starts again
                    try { Thread.sleep(Math.min(15_000L, 1000L << Math.min(attempt - 1, 4))); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); return; }
                }
            }
            try { Files.deleteIfExists(kept); } catch (IOException ignored) { }
        } finally { unsent.remove(runId); }
    }

    /** One CommandCenter is away for now: no connection, or a proxy in front of it answers for it. */
    static boolean laterMayWork(OoaException e) {
        return "AGENT.UNREACHABLE".equals(e.code()) || String.valueOf(e.code()).matches("AGENT\\.HTTP_50[234]")
                || "AGENT.BAD_RESPONSE".equals(e.code()) && String.valueOf(e.getMessage()).matches(".*HTTP 50[234].*");
    }

    private Path unsentFile(String runId) { return workspace.resolve("unsent-results").resolve(runId + ".json"); }

    /** Results the runner before this one could not send: sent now, named in the heartbeat from the first one on. */
    @SuppressWarnings("unchecked")
    private void sendKeptResults() {
        Path dir = workspace.resolve("unsent-results");
        if (!Files.isDirectory(dir)) return;
        try (var files = Files.list(dir)) {
            for (Path f : files.filter(x -> x.getFileName().toString().matches("run_[A-Za-z0-9_-]+\\.json")).toList()) {
                String runId = f.getFileName().toString().replace(".json", "");
                Map<String, Object> result;
                try { result = (Map<String, Object>) JsonLite.parse(Files.readString(f)); }
                catch (IOException | RuntimeException e) { log("warning", "A kept result cannot be read: " + f.getFileName()); Files.deleteIfExists(f); continue; }
                unsent.add(runId);
                log("Sending the result of " + runId + " from before this start");
                io.submit(() -> deliver(runId, result, null));
            }
        } catch (IOException e) { log("warning", "Could not look for kept results: " + e.getMessage()); }
    }

    @SuppressWarnings("unchecked")
    private void readWorker(Worker w, Map<String, Object> job) {
        try (BufferedReader out = new BufferedReader(new InputStreamReader(w.proc.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; (line = out.readLine()) != null; ) {
                Map<String, Object> msg;
                try { msg = (Map<String, Object>) JsonLite.parse(line); } catch (RuntimeException e) { continue; }
                switch (String.valueOf(msg.get("type"))) {
                    case "event" -> w.pending.add(msg.get("event"));
                    case "result" -> { w.result = (Map<String, Object>) msg.get("result"); w.ended.complete(null); }
                    case "credential" -> io.submit(() -> {
                        try {
                            Map<String, Object> r = client.post("credential", Map.of("run_id", w.runId, "ref", msg.get("ref")));
                            w.send(Map.of("type", "credential", "id", msg.get("id"), "value", r.get("value"), "password_only", Boolean.TRUE.equals(r.get("password_only"))));
                        } catch (OoaException e) {
                            w.send(Map.of("type", "credential", "id", msg.get("id"), "error", Map.of("code", e.code(), "message", e.getMessage())));
                        }
                    });
                    // the Jobs and alerts toolkit: One CommandCenter answers as the run's user
                    case "cr" -> io.submit(() -> {
                        try {
                            Map<String, Object> r = client.post("run-request", Map.of("run_id", w.runId, "call", String.valueOf(msg.get("call")),
                                    "args", msg.get("args") instanceof Map<?, ?> a ? a : Map.of()));
                            w.send(Map.of("type", "cr", "id", msg.get("id"), "result", r));
                        } catch (OoaException e) {
                            w.send(Map.of("type", "cr", "id", msg.get("id"), "error", Map.of("code", e.code(), "message", e.getMessage())));
                        }
                    });
                    // gap G30: shared value and credential changes; the run id is added here, One CommandCenter checks the run's user
                    case "global_value", "vault" -> io.submit(() -> {
                        String type = String.valueOf(msg.get("type"));
                        Map<String, Object> body = new LinkedHashMap<>(msg);
                        body.remove("type"); body.remove("id");
                        body.put("run_id", w.runId);
                        try {
                            Map<String, Object> r = client.post(type.equals("vault") ? "vault" : "global-values", body);
                            w.send(Map.of("type", type, "id", msg.get("id"), "result", r));
                        } catch (OoaException e) {
                            Map<String, Object> err = new LinkedHashMap<>();
                            err.put("code", e.code()); err.put("message", e.getMessage());
                            if (e.suggestedFix() != null) err.put("fix", e.suggestedFix());
                            w.send(Map.of("type", type, "id", msg.get("id"), "error", err));
                        }
                    });
                    case "docflow" -> io.submit(() -> {
                        try {
                            if (msg.get("op") instanceof String) {
                                // Get document result, List finished documents, Mark collected (D1): JSON to /api/agent/docflow/results
                                Map<String, Object> body = new LinkedHashMap<>(msg);
                                body.remove("type"); body.remove("id");
                                body.put("run_id", w.runId);
                                w.send(Map.of("type", "docflow", "id", msg.get("id"), "result", client.post("docflow/results", body)));
                                return;
                            }
                            Path file = Path.of(String.valueOf(msg.get("file")));
                            String query = "run_id=" + enc(w.runId) + "&process=" + enc(String.valueOf(msg.get("process"))) + "&wait=" + Boolean.TRUE.equals(msg.get("wait"))
                                    + (msg.get("process_version") == null ? "" : "&process_version=" + enc(String.valueOf(msg.get("process_version"))));   // G6
                            Map<String, Object> r = client.postFile("docflow/documents?" + query, file.getFileName().toString(), Files.readAllBytes(file));
                            w.send(Map.of("type", "docflow", "id", msg.get("id"), "result", r));
                        } catch (OoaException e) {
                            w.send(Map.of("type", "docflow", "id", msg.get("id"), "error", Map.of("code", e.code(), "message", e.getMessage())));
                        } catch (IOException | RuntimeException e) {
                            w.send(Map.of("type", "docflow", "id", msg.get("id"), "error", Map.of("code", "DOCS.FILE", "message", String.valueOf(e.getMessage()))));
                        }
                    });
                    case "queue" -> io.submit(() -> {
                        try {
                            Map<String, Object> r = client.post("queues", Map.of("run_id", w.runId, "request", msg.getOrDefault("request", Map.of())));
                            w.send(Map.of("type", "queue", "id", msg.get("id"), "result", r));
                        } catch (OoaException e) {
                            w.send(Map.of("type", "queue", "id", msg.get("id"), "error", Map.of("code", e.code(), "message", e.getMessage())));
                        }
                    });
                    case "data" -> io.submit(() -> {   // Data store (G66): One CommandCenter checks the run is this runner's, running, and in the folder
                        try {
                            Map<String, Object> r = client.post("data", Map.of("run_id", w.runId, "request", msg.getOrDefault("request", Map.of())));
                            w.send(Map.of("type", "data", "id", msg.get("id"), "result", r));
                        } catch (OoaException e) {
                            w.send(Map.of("type", "data", "id", msg.get("id"), "error", Map.of("code", e.code(), "message", e.getMessage())));
                        }
                    });
                    case "knowledge" -> io.submit(() -> {   // Knowledge bases (G71): One CommandCenter checks the run and the base's folder
                        try {
                            Map<String, Object> r = client.post("knowledge", Map.of("run_id", w.runId, "request", msg.getOrDefault("request", Map.of())));
                            w.send(Map.of("type", "knowledge", "id", msg.get("id"), "result", r));
                        } catch (OoaException e) {
                            w.send(Map.of("type", "knowledge", "id", msg.get("id"), "error", Map.of("code", e.code(), "message", e.getMessage())));
                        }
                    });
                    case "locks" -> io.submit(() -> {   // Environment locks: One CommandCenter checks the run is this runner's and running
                        try {
                            Map<String, Object> body = new LinkedHashMap<>(msg);
                            body.remove("type"); body.remove("id");
                            body.put("run_id", w.runId);   // always the worker's own run, never what the worker says
                            w.send(Map.of("type", "locks", "id", msg.get("id"), "result", client.post("locks", body)));
                        } catch (OoaException e) {
                            w.send(Map.of("type", "locks", "id", msg.get("id"), "error", Map.of("code", e.code(), "message", e.getMessage())));
                        }
                    });
                    default -> { }
                }
            }
        } catch (IOException ignored) { }
    }

    private static String enc(String s) { return java.net.URLEncoder.encode(s, StandardCharsets.UTF_8); }

    private void flush(Worker w) { try { sendEvents(w); } catch (OoaException ignored) { /* sent with the next ones, or with the result */ } }

    /** Sends the log lines collected so far; they stay collected when that fails. */
    private void sendEvents(Worker w) {
        List<Object> batch;
        synchronized (w.pending) { if (w.pending.isEmpty()) return; batch = new ArrayList<>(w.pending); w.pending.clear(); }
        try { client.post("runs/" + w.runId + "/events", Map.of("events", batch)); }
        catch (OoaException e) { synchronized (w.pending) { w.pending.addAll(0, batch); } throw e; }
    }
}
