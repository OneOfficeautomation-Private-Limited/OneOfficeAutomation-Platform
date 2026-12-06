package com.oneofficeautomation.controlroom.runs;

import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.Security;
import com.oneofficeautomation.runner.*;
import com.oneofficeautomation.sdk.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.oneofficeautomation.controlroom.ControlRoom.*;

/**
 * Serverless Agent APIs (C7): agents that only call web services and work on data run inside One CommandCenter, with
 * no runner. They run on a virtual runner, "One CommandCenter (serverless)", so they are queued, logged, audited, licensed
 * and finished like any other run. Only the toolkits below may be used (no desktop, browser, programs, scripts or
 * databases), every file path stays inside the run's own temporary workspace. How many run at once (1 to 16, four at
 * first) and how long a run may last (1 to 60 minutes, five at first) are settings (gap G55: longer integration runs).
 */
public final class ServerlessRuns {
    public static final String DEVICE = "dev_serverless";
    public static final String NAME = "One CommandCenter (serverless)";
    static final int PARALLEL = 4, MAX_PARALLEL = 16;
    static final double MAX_SECONDS = 300;
    /** The longest a serverless run may last now (Settings: serverless_max_minutes). */
    public double maxSeconds() { int m = cr.platform.intSetting("serverless_max_minutes"); return m <= 0 ? MAX_SECONDS : m * 60.0; }
    /** How many serverless runs at once (Settings: serverless_parallel). */
    public int parallel() { int n = cr.platform.intSetting("serverless_parallel"); return n <= 0 ? PARALLEL : Math.min(MAX_PARALLEL, n); }
    private final java.util.concurrent.atomic.AtomicInteger active = new java.util.concurrent.atomic.AtomicInteger();
    /** Toolkits that need no desktop and cannot reach the server's programs, settings or databases. */
    static final Set<String> TOOLKITS = Set.of("core", "ooa.string", "ooa.number", "ooa.boolean", "ooa.convert", "ooa.datetime", "ooa.list", "ooa.dictionary",
        "ooa.datatable", "ooa.json", "ooa.csv", "ooa.xml", "ooa.log", "ooa.crypto", "ooa.fuzzy", "ooa.currency", "ooa.global_values", "ooa.vault", "ooa.pgp",
        "ooa.rest", "ooa.soap", "ooa.genai", "ooa.ai_skills", "ooa.knowledge", "ooa.workload", "ooa.pdf", "ooa.excel", "ooa.word", "ooa.powerpoint", "ooa.email",
        "ooa.microsoft365", "ooa.google", "ooa.salesforce", "ooa.servicenow", "ooa.jira", "ooa.slack", "ooa.workday", "ooa.github", "ooa.azure_devops",
        "ooa.asana", "ooa.zendesk", "ooa.okta", "ooa.box", "ooa.docusign", "ooa.snowflake", "ooa.databricks", "ooa.kafka", "ooa.connector");

    private final ControlRoom cr;
    private final Db db;
    private final PackageRegistry registry;
    private final Path dataDir;
    private final ExecutorService pool = Executors.newFixedThreadPool(MAX_PARALLEL, Thread.ofPlatform().daemon().name("ooa-serverless-", 0).factory());
    private final ScheduledExecutorService beat = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("ooa-serverless-beat").factory());

    public ServerlessRuns(ControlRoom cr, PackageRegistry registry, Path dataDir) {
        this.cr = cr; this.db = cr.db; this.registry = registry; this.dataDir = dataDir;
    }

    private boolean started;

    /**
     * When the server starts (every node of a cluster): the virtual runner shows as online, queued runs start, and runs
     * cut off by a stopped node are failed once they are past the longest a serverless run may take.
     */
    public synchronized void start() {
        if (started || db.one("SELECT id FROM devices WHERE id = ?", DEVICE) == null) return;
        started = true;
        beat.scheduleAtFixedRate(() -> {
            try {
                db.update("UPDATE devices SET last_seen = ? WHERE id = ?", now(), DEVICE);
                db.update("UPDATE runs SET status = 'failed', finished = ?, error = ? WHERE device_id = ? AND status = 'running' AND started < ?", now(),
                    JsonLite.write(new OoaException("RUN.INTERRUPTED", "One CommandCenter stopped during the run", "Run the agent again.").toMap()), DEVICE, now().minusSeconds((long) maxSeconds() + 120));
            } catch (RuntimeException ignored) { }
        }, 0, 30, TimeUnit.SECONDS);
        kick();
    }

    /** The virtual runner's row, made the first time a serverless API task is made. Nobody knows its secret, so no real runner can sign in as it. */
    public synchronized Map<String, Object> device() {
        Map<String, Object> d = db.one("SELECT * FROM devices WHERE id = ?", DEVICE);
        if (d != null) return d;
        db.update("INSERT INTO devices (id, name, hostname, os, agent_version, secret_hash, enabled, last_seen, registered, registered_by, lifespan, secret_set) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
            DEVICE, NAME, "command-center", "One CommandCenter", VERSION, Security.sha256(Security.token(32)), true, now(), now(), "system", "persistent", now());
        db.update("UPDATE devices SET device_type = 'serverless' WHERE id = ?", DEVICE);
        start();
        return db.one("SELECT * FROM devices WHERE id = ?", DEVICE);
    }

    /** Refuses an agent (or an agent it calls) that uses a toolkit serverless runs may not use. */
    @SuppressWarnings("unchecked")
    public void check(Map<String, Object> main) {
        if (cr.tenant != null && !cr.serverlessAllowed) throw ControlRoom.notInSaas("Running agents in One CommandCenter (serverless)");
        Map<String, Object> bundle = new LinkedHashMap<>();
        cr.collect(main, bundle, 0);
        List<Map<String, Object>> flows = new ArrayList<>(List.of(main));
        for (Object b : bundle.values()) if (b instanceof Map<?, ?> m) flows.add((Map<String, Object>) m);
        Set<String> bad = new TreeSet<>();
        for (Map<String, Object> f : flows)
            for (Map<String, Object> s : Steps.walkFlow(f)) {
                String a = String.valueOf(s.get("action"));
                String pid = a.contains("/") ? a.substring(0, a.indexOf('/')) : "core";
                if (!TOOLKITS.contains(pid)) bad.add(pid);
            }
        if (!bad.isEmpty()) throw new OoaException("CR.NOT_SERVERLESS", "The agent uses " + String.join(", ", bad) + ", which serverless runs cannot use",
            "Run it on a runner, or keep to web services and data toolkits (REST, SOAP, the cloud apps, Excel, PDF, JSON and the like).");
    }

    /** Looks for queued serverless runs; at most parallel() threads take runs, each one at a time. */
    public void kick() { if (active.get() < parallel()) pool.submit(this::drain); }

    private void drain() {
        if (active.incrementAndGet() > parallel()) { active.decrementAndGet(); return; }
        try {
            for (Map<String, Object> job; (job = cr.claimNext(device())) != null; ) execute(job);
        } catch (RuntimeException e) {
            cr.audit.record("system", "serverless.run", "device", DEVICE, String.valueOf(e.getMessage()), "failed", null);
        } finally { active.decrementAndGet(); }
    }

    @SuppressWarnings("unchecked")
    void execute(Map<String, Object> job) {
        Map<String, Object> d = device();
        String runId = String.valueOf(job.get("run_id"));
        Path ws = dataDir.resolve("serverless").resolve(runId);
        AtomicBoolean cancel = new AtomicBoolean();
        ScheduledFuture<?> watch = beat.scheduleAtFixedRate(() -> {
            try { Map<String, Object> r = db.one("SELECT cancel_requested FROM runs WHERE id = ?", runId); if (r != null && Boolean.TRUE.equals(r.get("cancel_requested"))) cancel.set(true); }
            catch (RuntimeException ignored) { }
        }, 1, 1, TimeUnit.SECONDS);
        List<Object> events = new ArrayList<>();
        Map<String, Object> resultMap;
        try {
            Files.createDirectories(ws);
            writeFiles(ws, (Map<String, Object>) job.getOrDefault("files", Map.of()));
            Map<String, Object> bots = (Map<String, Object>) job.getOrDefault("bots", Map.of());
            Map<String, Object> main = (Map<String, Object>) job.get("flow");
            check(main);
            AutomationRepository repo = (id, version) -> {
                if (id.equals(main.get("id"))) return main;
                Object f = bots.get(id);
                if (f == null) throw new OoaException("REPO.NOT_FOUND", "Agent '" + id + "' is not published in One CommandCenter (no live production version)", "Check the agent in and set a version live for production on its Versions tab.");
                return (Map<String, Object>) f;
            };
            CredentialVault vault = (ref, principal) -> new SecureString(cr.credentialForRun(d, runId, ref), ref, false);
            Map<String, Object> globals = (Map<String, Object>) job.getOrDefault("global_values", Map.of());
            // Phase 4 G-b: one numbering for the whole job, child agents and AI agent tool runs included
            EventSink sink = EventSink.oneNumbering(e -> {
                synchronized (events) {
                    events.add(e.toMap());
                    if (events.size() >= 25) { cr.appendEvents(d, runId, new ArrayList<>(events)); events.clear(); }
                }
            });
            Runner[] holder = new Runner[1];
            BotInvoker invoker = new BotInvoker() {
                public RunResult invoke(String automationId, Map<String, Object> in2) { return holder[0].run(repo.get(automationId, "production"), in2, new Runner.RunOptions().cancel(cancel)); }
                // Phase 4 G-b: an AI agent's tool run has a run id of its own under the run's, and names the run and step that started it
                public RunResult invoke(String automationId, Map<String, Object> in2, SubRun sub) {
                    return holder[0].run(repo.get(automationId, "production"), in2, new Runner.RunOptions().runId(sub.id()).parent(sub.parentRunId(), sub.parentStep()).cancel(cancel));
                }
            };
            holder[0] = Runner.builder(registry).sink(sink).workDir(ws).service("repository", repo).service("vault", vault)
                .service("global_values", (java.util.function.Supplier<Object>) () -> globals).service("bot_invoker", invoker)
                .service("connections", (java.util.function.Supplier<Object>) () -> job.getOrDefault("connections", Map.of()))
                .service("model_connections", (java.util.function.Supplier<Object>) () -> job.getOrDefault("model_connections", Map.of()))
                .service("prompt_skills", (java.util.function.Supplier<Object>) () -> job.getOrDefault("skills", Map.of()))
                .service("ai_guardrails", (java.util.function.Supplier<Object>) () -> job.getOrDefault("guardrails", Map.of()))
                .service("error_screenshots", !Boolean.FALSE.equals(job.get("error_screenshots")))
                .service("confine_paths", Boolean.TRUE)
                // gap G30: shared value and credential changes, checked as the run's user as for a runner
                .service("global_values_write", (java.util.function.Function<Map<String, Object>, Map<String, Object>>) req -> cr.agentWrites.setGlobal(d, runId, (String) req.get("name"), req.get("value")))
                .service("vault_write", (java.util.function.Function<Map<String, Object>, Map<String, Object>>) req -> "expiry".equals(req.get("op"))
                    ? cr.agentWrites.credentialExpiry(d, runId, (String) req.get("ref"))
                    : cr.agentWrites.setCredential(d, runId, (String) req.get("ref"), (String) req.get("value"), req.get("expires")))
                // requests to One CommandCenter as the run's user (gap G34: holiday calendars for ooa.datetime)
                .service("command_center", (java.util.function.Function<Map<String, Object>, Map<String, Object>>) req ->
                    cr.runRequest(d, runId, String.valueOf(req.get("call")), req.get("args") instanceof Map<?, ?> a ? (Map<String, Object>) a : Map.of()))
                .principal(String.valueOf(job.getOrDefault("principal", "agent"))).build();
            RunResult result = holder[0].run(main, (Map<String, Object>) job.getOrDefault("inputs", Map.of()),
                new Runner.RunOptions().runId(runId).cancel(cancel).maxRunSeconds(maxSeconds()));
            resultMap = new LinkedHashMap<>(result.toMap());
            List<Object> ai = aiCalls(ws.resolve("ai-governance.jsonl"));
            if (!ai.isEmpty()) resultMap.put("ai_calls", ai);
        } catch (OoaException e) {
            resultMap = Map.of("status", "failed", "error", e.toMap());
        } catch (IOException | RuntimeException e) {
            resultMap = Map.of("status", "failed", "error", Map.of("code", "AGENT.RUN_CRASHED", "message", String.valueOf(e)));
        } finally { watch.cancel(false); }
        synchronized (events) { if (!events.isEmpty()) cr.appendEvents(d, runId, new ArrayList<>(events)); }
        cr.finish(d, runId, resultMap);
        deleteTree(ws);
    }

    static void writeFiles(Path ws, Map<String, Object> files) throws IOException {
        Path root = ws.toAbsolutePath().normalize();
        for (Map.Entry<String, Object> f : files.entrySet()) {
            Path target = root.resolve(f.getKey()).normalize();
            if (!target.startsWith(root) || target.equals(root)) throw new IOException("A repository file path leaves the workspace: " + f.getKey());
            Files.createDirectories(target.getParent());
            Files.write(target, Base64.getDecoder().decode(String.valueOf(f.getValue())));
        }
    }

    static List<Object> aiCalls(Path log) {
        List<Object> out = new ArrayList<>();
        try {
            if (!Files.exists(log)) return out;
            for (String line : Files.readAllLines(log, StandardCharsets.UTF_8)) {
                if (line.isBlank() || out.size() >= 500) continue;
                try { out.add(JsonLite.parse(line)); } catch (RuntimeException ignored) { }
            }
        } catch (IOException ignored) { /* no AI calls */ }
        return out;
    }

    private static void deleteTree(Path p) {
        try (var s = Files.walk(p)) { s.sorted(Comparator.reverseOrder()).forEach(x -> { try { Files.deleteIfExists(x); } catch (IOException ignored) { } }); }
        catch (IOException ignored) { }
    }
}
