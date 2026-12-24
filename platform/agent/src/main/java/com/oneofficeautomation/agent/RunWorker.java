package com.oneofficeautomation.agent;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.runner.*;
import com.oneofficeautomation.sdk.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Runs one bot in its own process. Line protocol with the agent (one JSON object per line):
 * stdin: the job, then {"type":"credential","id","value"|"error"}, {"type":"cancel"|"pause"|"resume"};
 * stdout: {"type":"event"}, {"type":"credential","id","ref"} requests and finally {"type":"result"}; also
 * {"type":"global_value"|"vault","id",...} changes an agent asks One CommandCenter to make (answered with "result" or "error"),
 * and {"type":"docflow"}, {"type":"cr","id","call","args"} and {"type":"queue","id","request"} requests, answered with the same type and id.
 * Environment locks: {"type":"locks","id","op","name",...} out, {"type":"locks","id","result"|"error"} back.
 * A job with "resume" {step_id, values, answer} is a suspended run carried on (long-running agents): it starts at that step.
 * Secrets arrive only on request, live only in memory and are masked in every event.
 */
public final class RunWorker {
    private static PrintStream protocol;
    private static final Map<Long, CompletableFuture<Map<String, Object>>> waiting = new ConcurrentHashMap<>();
    private static final AtomicLong ids = new AtomicLong();

    /**
     * Places the repository files the agent requires at the same path in the workspace (base64 contents). Paths come
     * from One CommandCenter, but are still kept inside the workspace.
     */
    static void writeFiles(Path workspace, Map<String, Object> files) throws IOException {
        Path root = workspace.toAbsolutePath().normalize();
        for (Map.Entry<String, Object> f : files.entrySet()) {
            Path target = root.resolve(f.getKey()).normalize();
            if (!target.startsWith(root) || target.equals(root)) throw new IOException("A repository file path leaves the workspace: " + f.getKey());
            java.nio.file.Files.createDirectories(target.getParent());
            java.nio.file.Files.write(target, java.util.Base64.getDecoder().decode(String.valueOf(f.getValue())));
        }
    }

    /** Without a limit from One CommandCenter (an older One CommandCenter), a run may last 24 hours, as before. */
    static final double DEFAULT_MAX_RUN_SECONDS = 24 * 3600.0;

    /** The run time limit One CommandCenter sends with the job (Settings run_max_hours), else 24 hours. */
    static double maxRunSeconds(Map<String, Object> job) {
        return job.get("max_run_seconds") instanceof Number n && n.doubleValue() > 0 ? n.doubleValue() : DEFAULT_MAX_RUN_SECONDS;
    }

    /** From here on, what the run prints goes to its own log; a worker started ahead did not know the run yet. */
    static void logTo(Path workspace, Object runId) {
        if (!(runId instanceof String id) || !id.matches("[A-Za-z0-9_-]+")) return;
        try {
            Path f = workspace.resolve("logs").resolve(id + ".log");
            java.nio.file.Files.createDirectories(f.getParent());
            PrintStream log = new PrintStream(new FileOutputStream(f.toFile(), true), true, StandardCharsets.UTF_8);
            System.setErr(log);
            System.setOut(log);
        } catch (IOException e) { System.err.println("No log file for this run: " + e); }
    }

    static synchronized void send(Object msg) { protocol.println(JsonLite.write(msg)); protocol.flush(); }

    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        protocol = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
        System.setOut(System.err);   // nothing but protocol messages may reach stdout
        Path workspace = Path.of(args.length > 0 ? args[0] : ".");
        // the toolkits load while the job is still on its way: a worker the runner started ahead has them ready by then
        CompletableFuture<PackageRegistry> toolkits = CompletableFuture.supplyAsync(() -> { PackageRegistry r = FirstPartyPackages.registry(); RunWindow.available(); return r; });
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String first = in.readLine();
        if (first == null) System.exit(0);   // started ahead and not needed: the runner went away or took a new worker
        Map<String, Object> job = (Map<String, Object>) JsonLite.parse(first);
        logTo(workspace, job.get("run_id"));
        RunWindow[] shown = new RunWindow[1];
        AtomicBoolean closeWindow = new AtomicBoolean();
        AtomicBoolean cancel = new AtomicBoolean(), pause = new AtomicBoolean();
        Thread control = new Thread(() -> {
            try {
                for (String line; (line = in.readLine()) != null; ) {
                    Map<String, Object> m = (Map<String, Object>) JsonLite.parse(line);
                    switch (String.valueOf(m.get("type"))) {
                        case "cancel" -> { cancel.set(true); pause.set(false); }
                        case "pause" -> pause.set(true);
                        case "resume" -> pause.set(false);
                        case "close" -> { closeWindow.set(true); RunWindow w = shown[0]; if (w != null) w.closeNow(); }   // the next run waits
                        case "credential", "docflow", "cr", "global_value", "vault", "queue", "locks", "data", "knowledge" -> { CompletableFuture<Map<String, Object>> f = waiting.remove(((Number) m.get("id")).longValue()); if (f != null) f.complete(m); }
                        default -> { }
                    }
                }
            } catch (Exception ignored) { }
            cancel.set(true);   // the agent went away: stop safely
        }, "ooa-worker-control");
        control.setDaemon(true);
        control.start();

        Map<String, Object> bots = (Map<String, Object>) job.getOrDefault("bots", Map.of());
        Map<String, Object> main = (Map<String, Object>) job.get("flow");
        AutomationRepository repo = (id, version) -> {
            if (id.equals(main.get("id"))) return main;
            Object f = bots.get(id);
            if (f == null) throw new OoaException("REPO.NOT_FOUND", "Agent '" + id + "' is not published in One CommandCenter (no live production version)", "Check it in and set a live production version.");
            return (Map<String, Object>) f;
        };
        CredentialVault vault = (ref, principal) -> {
            long id = ids.incrementAndGet();
            CompletableFuture<Map<String, Object>> f = new CompletableFuture<>();
            waiting.put(id, f);
            send(Map.of("type", "credential", "id", id, "ref", ref));
            Map<String, Object> r;
            try { r = f.get(60, TimeUnit.SECONDS); }
            catch (Exception e) { throw new OoaException("VAULT.TIMEOUT", "No answer from One CommandCenter for credential " + ref, "Check that One CommandCenter is running and not overloaded; the step can be run again.", true, null); }
            if (r.get("error") instanceof Map<?, ?> e) throw new OoaException(String.valueOf(e.get("code")), String.valueOf(e.get("message")), "See the message; One CommandCenter refused the request (the run log has the details).");
            return new SecureString(String.valueOf(r.get("value")), ref, Boolean.TRUE.equals(r.get("password_only")));
        };
        Map<String, Object> globals = (Map<String, Object>) job.getOrDefault("global_values", Map.of());
        writeFiles(workspace, (Map<String, Object>) job.getOrDefault("files", Map.of()));
        Map<String, Object> skills = (Map<String, Object>) job.getOrDefault("skills", Map.of());
        // Document Automation's "Send document to process": the runner sends the file to the Command Center for this run
        java.util.function.Function<Map<String, Object>, Map<String, Object>> docflow = req -> {
            long id = ids.incrementAndGet();
            CompletableFuture<Map<String, Object>> f = new CompletableFuture<>();
            waiting.put(id, f);
            Map<String, Object> msg = new LinkedHashMap<>(req);
            msg.put("type", "docflow");
            msg.put("id", id);
            send(msg);
            Map<String, Object> r;
            try { r = f.get(16, TimeUnit.MINUTES); }
            catch (Exception e) { throw new OoaException("DOCS.TIMEOUT", "No answer from the Command Center about the document", "Check that the Document Automation service is running and set up (Administration > Settings > Document Automation); the message has its answer.", true, null); }
            if (r.get("error") instanceof Map<?, ?> e) throw new OoaException(String.valueOf(e.get("code")), String.valueOf(e.get("message")), "See the message; One CommandCenter refused the request (the run log has the details).");
            return (Map<String, Object>) r.getOrDefault("result", Map.of());
        };
        // the Jobs and alerts toolkit: a request to One CommandCenter for this run ({"call", "args"} in, its answer out)
        java.util.function.Function<Map<String, Object>, Map<String, Object>> commandCenter = req -> {
            long id = ids.incrementAndGet();
            CompletableFuture<Map<String, Object>> f = new CompletableFuture<>();
            waiting.put(id, f);
            send(Map.of("type", "cr", "id", id, "call", String.valueOf(req.get("call")), "args", req.getOrDefault("args", Map.of())));
            Map<String, Object> r;
            try { r = f.get(60, TimeUnit.SECONDS); }
            catch (Exception e) { throw new OoaException("JOBS.TIMEOUT", "No answer from One CommandCenter", "Check that One CommandCenter is running and not overloaded; the step can be run again.", true, null); }
            if (r.get("error") instanceof Map<?, ?> e) throw new OoaException(String.valueOf(e.get("code")), String.valueOf(e.get("message")), "See the message; One CommandCenter refused the request (the run log has the details).");
            return (Map<String, Object>) r.getOrDefault("result", Map.of());
        };
        // gap G30: an agent changes a shared value or saves a credential; One CommandCenter decides as the run's user
        java.util.function.Function<Map<String, Object>, Map<String, Object>> globalWrite = req -> relay("global_value", req, "GLOBALS.TIMEOUT", "the shared value");
        java.util.function.Function<Map<String, Object>, Map<String, Object>> vaultWrite = req -> relay("vault", req, "VAULT.TIMEOUT", "the credential");
        // Work queues in One CommandCenter (ooa.workload with central on): each command goes to the Command Center for this run
        java.util.function.Function<Map<String, Object>, Map<String, Object>> queues = req -> {
            long id = ids.incrementAndGet();
            CompletableFuture<Map<String, Object>> f = new CompletableFuture<>();
            waiting.put(id, f);
            send(Map.of("type", "queue", "id", id, "request", req));
            Map<String, Object> r;
            try { r = f.get(2, TimeUnit.MINUTES); }
            catch (Exception e) { waiting.remove(id); throw new OoaException("QUEUE.TIMEOUT", "No answer from One CommandCenter about the work queue", "Check that One CommandCenter is running and not overloaded; the step can be run again.", true, null); }
            if (r.get("error") instanceof Map<?, ?> e) throw new OoaException(String.valueOf(e.get("code")), String.valueOf(e.get("message")), "See the message; One CommandCenter refused the request (the run log has the details).");
            return (Map<String, Object>) r.getOrDefault("result", Map.of());
        };
        // Environment locks: the runner asks One CommandCenter, which keeps every lock and knows which run asks
        java.util.function.Function<Map<String, Object>, Map<String, Object>> locks = req -> {
            long id = ids.incrementAndGet();
            CompletableFuture<Map<String, Object>> f = new CompletableFuture<>();
            waiting.put(id, f);
            Map<String, Object> msg = new LinkedHashMap<>(req);
            msg.put("type", "locks");
            msg.put("id", id);
            send(msg);
            Map<String, Object> r;
            try { r = f.get(60, TimeUnit.SECONDS); }
            catch (Exception e) { waiting.remove(id); throw new OoaException("LOCK.NO_ANSWER", "No answer from One CommandCenter about the lock", "Check that One CommandCenter is running and not overloaded; the step can be run again.", true, null); }
            if (r.get("error") instanceof Map<?, ?> e) throw new OoaException(String.valueOf(e.get("code")), String.valueOf(e.get("message")), "See the message; One CommandCenter refused the request (the run log has the details).");
            return (Map<String, Object>) r.getOrDefault("result", Map.of());
        };
        PackageRegistry registry = toolkits.join();
        String toolkitProblem = loadCustomToolkits(registry, workspace, (List<Object>) job.getOrDefault("custom_toolkits", List.of()));
        // the run window (item 1, 21 Nov 2026): One CommandCenter puts run_window in the job when the window is to be
        // shown (Settings > Runs, or the person's choice in Run now); it reads the same events that go to One CommandCenter
        RunWindow.Options window = RunWindow.available() ? RunWindow.Options.from(job.get("run_window")) : null;
        EventSink.ListSink windowEvents = window == null ? null : new EventSink.ListSink();
        // Phase 4 G-b: one numbering for the whole job, child agents and AI agent tool runs included
        EventSink sink = EventSink.oneNumbering(e -> { send(Map.of("type", "event", "event", e.toMap())); if (windowEvents != null) windowEvents.emit(e); });
        String principal = String.valueOf(job.getOrDefault("principal", "agent"));
        Runner[] holder = new Runner[1];
        BotInvoker invoker = new BotInvoker() {
            public RunResult invoke(String automationId, Map<String, Object> in2) {
                return holder[0].run(repo.get(automationId, "production"), in2, new Runner.RunOptions().cancel(cancel).pause(pause));
            }
            // Phase 4 G-b: an AI agent's tool run has a run id of its own under the run's, and names the run and step that started it
            public RunResult invoke(String automationId, Map<String, Object> in2, SubRun sub) {
                return holder[0].run(repo.get(automationId, "production"), in2, new Runner.RunOptions().runId(sub.id()).parent(sub.parentRunId(), sub.parentStep()).cancel(cancel).pause(pause));
            }
        };
        holder[0] = Runner.builder(registry).sink(sink).workDir(workspace).service("repository", repo).service("vault", vault)
                .service("global_values", (java.util.function.Supplier<Object>) () -> globals).service("bot_invoker", invoker)
                // saved connections (address and vault references per connector) from One CommandCenter; secrets resolve through the vault above
                .service("connections", (java.util.function.Supplier<Object>) () -> job.getOrDefault("connections", Map.of()))
                // Model connections from One CommandCenter; their keys are vault references resolved through the vault above.
                .service("model_connections", (java.util.function.Supplier<Object>) () -> job.getOrDefault("model_connections", Map.of()))
                // Prompt skills kept in One CommandCenter; a skill file in the workspace is used when One CommandCenter sends none
                .service("prompt_skills", (java.util.function.Supplier<Object>) () -> skills)
                // the folder's AI guardrails (Administration > Policies): masking, models allowed, content check
                .service("ai_guardrails", (java.util.function.Supplier<Object>) () -> job.getOrDefault("guardrails", Map.of()))
                // Settings: no pictures of the screen when a step fails
                .service("error_screenshots", !Boolean.FALSE.equals(job.get("error_screenshots")))
                .service("docflow", docflow)
                .service("command_center", commandCenter)
                .service("global_values_write", globalWrite).service("vault_write", vaultWrite)
                .service("work_queues", queues)
                .service("environment_locks", locks)
                // Data store (G66): entities and storage buckets in One CommandCenter; the request travels as {request}, files as Base64
                .service("data_store", (java.util.function.Function<Map<String, Object>, Map<String, Object>>) req -> relay("data", Map.of("request", req), "DATA.TIMEOUT", "the data store"))
                // Knowledge bases (G71): kept in One CommandCenter; the request travels as {request}, the index as Base64
                .service("knowledge_bases", (java.util.function.Function<Map<String, Object>, Map<String, Object>>) req -> relay("knowledge", Map.of("request", req), "KNOWLEDGE.TIMEOUT", "the knowledge base"))
                .principal(principal).build();
        RunResult result;
        AtomicBoolean runEnded = new AtomicBoolean();
        // AI calls are appended to ai-governance.jsonl in the workspace; remember where this run starts reading.
        Path aiLog = workspace.resolve("ai-governance.jsonl");
        long aiStart = 0;
        try { aiStart = java.nio.file.Files.exists(aiLog) ? java.nio.file.Files.size(aiLog) : 0; } catch (IOException ignored) { }
        try {
            if (toolkitProblem != null) throw new OoaException("RUN.TOOLKIT_LOAD", toolkitProblem, "Install the toolkit on the runner (Manage > Toolkits) or update it; the message names it.");
            Runner.RunOptions opts = new Runner.RunOptions().runId(String.valueOf(job.get("run_id"))).cancel(cancel).pause(pause).maxRunSeconds(maxRunSeconds(job));
            // a resumed run (long-running agents, G36): it starts at the step that suspended, with the values saved then
            if (job.get("resume") instanceof Map<?, ?> res)
                opts.resume(String.valueOf(res.get("step_id")), (Map<String, Object>) res.get("values"), (Map<String, Object>) res.get("answer"));
            if (window != null)
                shown[0] = RunWindow.open(String.valueOf(main.getOrDefault("name", job.getOrDefault("bot_path", "Agent"))), main, windowEvents, pause, cancel,
                        runEnded::get, RunWindow.names(registry.allManifests()), window);
            result = holder[0].run(main, (Map<String, Object>) job.getOrDefault("inputs", Map.of()), opts);
        } catch (OoaException e) {
            result = new RunResult(String.valueOf(job.get("run_id")), String.valueOf(main.get("id")), "failed", Map.of(), e.toMap(), 0, null, 0);
        } catch (RuntimeException e) {
            result = new RunResult(String.valueOf(job.get("run_id")), String.valueOf(main.get("id")), "failed", Map.of(),
                    Map.of("code", "AGENT.RUN_CRASHED", "message", String.valueOf(e)), 0, null, 0);
        }
        runEnded.set(true);
        Map<String, Object> resultMap = new LinkedHashMap<>(result.toMap());
        // Phase 2.12: private outputs stay out of run history (masked); a parent agent in the same run still gets them
        @SuppressWarnings("unchecked") Map<String, Object> shownOutputs = Runner.maskPrivateOutputs(main, (Map<String, Object>) resultMap.get("outputs"));
        resultMap.put("outputs", shownOutputs);
        List<Object> aiCalls = aiCalls(aiLog, aiStart);
        if (!aiCalls.isEmpty()) resultMap.put("ai_calls", aiCalls);
        send(Map.of("type", "result", "result", resultMap));
        if (shown[0] != null && !closeWindow.get()) shown[0].waitUntilClosed(10_000);   // let the window show how the run ended
        System.exit(0);
    }

    /** Sends a request to the agent (and so to One CommandCenter) and waits up to a minute for its answer. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> relay(String type, Map<String, Object> req, String timeoutCode, String what) {
        long id = ids.incrementAndGet();
        CompletableFuture<Map<String, Object>> f = new CompletableFuture<>();
        waiting.put(id, f);
        Map<String, Object> msg = new LinkedHashMap<>(req);
        msg.put("type", type);
        msg.put("id", id);
        send(msg);
        Map<String, Object> r;
        try { r = f.get(60, TimeUnit.SECONDS); }
        catch (Exception e) { waiting.remove(id); throw new OoaException(timeoutCode, "No answer from One CommandCenter about " + what, "Check that One CommandCenter is running and not overloaded; the step can be run again.", true, null); }
        if (r.get("error") instanceof Map<?, ?> e) throw new OoaException(String.valueOf(e.get("code")), String.valueOf(e.get("message")), e.get("fix") == null ? null : String.valueOf(e.get("fix")));
        return (Map<String, Object>) r.getOrDefault("result", Map.of());
    }

    /**
     * Custom toolkits One CommandCenter sent with the run (K6): each jar's hash and publisher signature are checked here
     * again before it is loaded in a class loader of its own. Returns why one could not be loaded, or null.
     */
    @SuppressWarnings("unchecked")
    static String loadCustomToolkits(PackageRegistry registry, Path workspace, List<Object> toolkits) {
        for (Object o : toolkits) {
            Map<String, Object> t = (Map<String, Object>) o;
            String name = t.get("id") + " " + t.get("version");
            try {
                byte[] jar = Base64.getDecoder().decode(String.valueOf(t.get("jar")));
                if (!ToolkitJar.sha256(jar).equals(t.get("sha256"))) return "The jar of " + name + " was changed on the way";
                Path f = workspace.resolve(".ooa-toolkits").resolve(t.get("sha256") + ".jar");
                java.nio.file.Files.createDirectories(f.getParent());
                java.nio.file.Files.write(f, jar);
                // K1/K2: the signature is checked over the whole jar before any of its code is loaded; the old format only for
                // a version One CommandCenter installed before the new format (it says so)
                java.security.PublicKey key = ToolkitJar.publicKey(String.valueOf(t.get("public_key")));
                ToolkitJar.Loaded l = ToolkitJar.load(f, RunWorker.class.getClassLoader(), key, Boolean.TRUE.equals(t.get("legacy_signature")));
                if (l.signature() == null || !String.valueOf(t.get("publisher")).equals(l.signature().publisher())) { l.discard(); return name + " is not signed by its publisher"; }
                registry.trust(new PackageSigning.PublisherKey(String.valueOf(t.get("publisher")), null, key));
                registry.installJar(l);
                if (Boolean.TRUE.equals(t.get("default"))) registry.setDefault(String.valueOf(t.get("id")), String.valueOf(t.get("version")));
            } catch (OoaException e) { return "Cannot load " + name + ": " + e.getMessage(); }
            catch (IOException | IllegalArgumentException e) { return "Cannot load " + name + ": " + e; }
        }
        return null;
    }

    /** The AI call records this run appended to the governance log (at most 500), for One CommandCenter's AI governance view. */
    static List<Object> aiCalls(Path log, long from) {
        List<Object> out = new ArrayList<>();
        try (RandomAccessFile f = new RandomAccessFile(log.toFile(), "r")) {
            if (f.length() <= from) return out;
            f.seek(from);
            byte[] b = new byte[(int) Math.min(f.length() - from, 4_000_000)];
            f.readFully(b);
            for (String line : new String(b, StandardCharsets.UTF_8).split("\n")) {
                if (line.isBlank() || out.size() >= 500) continue;
                try { out.add(JsonLite.parse(line)); } catch (RuntimeException ignored) { }
            }
        } catch (IOException ignored) { /* no AI calls */ }
        return out;
    }
}
