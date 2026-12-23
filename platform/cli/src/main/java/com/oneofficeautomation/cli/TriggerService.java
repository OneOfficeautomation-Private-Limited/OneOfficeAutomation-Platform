package com.oneofficeautomation.cli;

import com.oneofficeautomation.runner.RunResult;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BiFunction;

/**
 * Event triggers for Studio: run a bot when a file arrives in a folder, on a schedule (every N minutes or daily at a
 * time), or when a local webhook is called. Definitions live in triggers.json in the workspace (TriggerList); every
 * firing is logged. One that cannot work now waits, and starts working when its agent or folder is back.
 * A trigger never starts a second run while its previous run is still going. The Bot Agent takes this over for
 * unattended devices (with email, window and hotkey triggers).
 */
final class TriggerService {
    private final Workspace ws;
    private final BiFunction<String, Map<String, Object>, RunResult> runBot;   // (bot path, inputs) -> result
    private final ScheduledExecutorService clock = Executors.newSingleThreadScheduledExecutor(r -> daemon(r, "ooa-trigger-clock"));
    private final ExecutorService runs = Executors.newFixedThreadPool(2, r -> daemon(r, "ooa-trigger-run"));
    private final Deque<Map<String, Object>> log = new ConcurrentLinkedDeque<>();
    private final Set<String> running = ConcurrentHashMap.newKeySet();
    private final Map<String, Long> lastFired = new ConcurrentHashMap<>();
    private volatile List<Map<String, Object>> triggers = List.of();
    private final TriggerList list;
    private volatile boolean watchLost;   // a watched folder went away
    private WatchService watcher;
    private Thread watchThread;

    TriggerService(Workspace ws, BiFunction<String, Map<String, Object>, RunResult> runBot) {
        this.ws = ws; this.runBot = runBot;
        list = new TriggerList(ws, why -> addLog(null, "load", "error", null, why));
    }

    private static Thread daemon(Runnable r, String name) { Thread t = new Thread(r, name); t.setDaemon(true); return t; }

    void start() {
        try { triggers = list.read(); }
        catch (Exception e) { addLog(null, "load", "error", null, "triggers.json could not be loaded: " + e.getMessage()); }
        for (Map<String, Object> t : triggers) logProblem(t);
        clock.scheduleAtFixedRate(this::tick, 5, 20, TimeUnit.SECONDS);
        restartWatcher();
    }

    private static boolean works(Map<String, Object> t) { return Boolean.TRUE.equals(t.get("enabled")) && !t.containsKey(TriggerList.PROBLEM); }
    private void logProblem(Map<String, Object> t) {
        if (t.get(TriggerList.PROBLEM) instanceof Map<?, ?> p) addLog(t, "check", "error", null, String.valueOf(p.get("message")));
    }

    /** The triggers as they are now: a folder that is back shows at once. */
    List<Map<String, Object>> list() { recheck(); return triggers; }
    List<Map<String, Object>> recentLog() { return new ArrayList<>(log); }

    interface Change { List<Map<String, Object>> apply(TriggerList list) throws IOException; }
    /** One change of the list in the file; the others stay as they are. */
    synchronized List<Map<String, Object>> change(Change c) throws IOException {
        triggers = c.apply(list);
        restartWatcher();
        return triggers;
    }

    /** An agent or folder was renamed or moved. That is done already, so a failure here is only logged: the trigger then shows its problem. */
    void moved(String from, String to) {
        try { if (Files.exists(list.file())) change(l -> l.moved(from, to)); }
        catch (IOException | RuntimeException e) { addLog(null, "move", "error", null, "The triggers of " + from + " still point to it: " + e.getMessage()); }
    }

    interface FileWork { String run() throws IOException; }
    /** Renames, moves or deletes an item. Windows refuses that for a folder with a watched folder inside, so watching pauses meanwhile. */
    synchronized String unwatched(String path, FileWork work) throws IOException {
        Path p = ws.resolve(path);
        boolean watched = triggers.stream().anyMatch(t -> "file".equals(t.get("type")) && works(t) && list.folder(t).startsWith(p));
        if (!watched) return work.run();
        try { if (watcher != null) watcher.close(); } catch (IOException ignored) { }
        try { return work.run(); } finally { triggers = list.checked(triggers); restartWatcher(); }
    }

    /** Agents and folders come and go outside Studio: a trigger stops or starts with them. */
    private void recheck() {
        List<Map<String, Object>> before = triggers, now = list.checked(before);
        boolean same = now.equals(before);
        if (same && !watchLost) return;
        synchronized (this) {
            if (triggers != before) return;   // changed meanwhile; the next look is soon
            watchLost = false;
            triggers = now;
            restartWatcher();
        }
        for (int i = 0; i < now.size(); i++) if (!now.get(i).equals(before.get(i))) logProblem(now.get(i));
    }

    private synchronized void restartWatcher() {
        try { if (watcher != null) watcher.close(); } catch (IOException ignored) { }
        if (watchThread != null) watchThread.interrupt();
        Map<WatchKey, List<Map<String, Object>>> keys = new HashMap<>();
        try {
            watcher = FileSystems.getDefault().newWatchService();
            for (Map<String, Object> t : triggers) {
                if (!"file".equals(t.get("type")) || !works(t)) continue;
                try {
                    WatchKey k = list.folder(t).register(watcher, StandardWatchEventKinds.ENTRY_CREATE);
                    keys.computeIfAbsent(k, x -> new ArrayList<>()).add(t);
                } catch (IOException e) { watchLost = true; addLog(t, "watch", "error", null, "Cannot watch the folder: " + e.getMessage()); }   // tried again at the next look
            }
        } catch (IOException e) { addLog(null, "watch", "error", null, "Cannot watch folders: " + e.getMessage()); return; }
        WatchService w = watcher;
        watchThread = daemon(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                WatchKey k;
                try { k = w.take(); } catch (InterruptedException | ClosedWatchServiceException e) { return; }
                for (WatchEvent<?> ev : k.pollEvents()) {
                    if (!(ev.context() instanceof Path name)) continue;
                    for (Map<String, Object> t : keys.getOrDefault(k, List.of())) {
                        PathMatcher pm = FileSystems.getDefault().getPathMatcher("glob:" + t.get("pattern"));
                        if (pm.matches(name)) {
                            Path full = list.folder(t).resolve(name);
                            fire(t, "file " + name, Map.of("trigger_file", full.toString()), true);
                        }
                    }
                }
                if (!k.reset()) watchLost = true;
            }
        }, "ooa-trigger-watch");
        watchThread.start();
    }

    private void tick() {
        // an exception would end the clock for every trigger
        try { due(); } catch (RuntimeException e) { addLog(null, "schedule", "error", null, String.valueOf(e.getMessage())); }
        try { recheck(); } catch (RuntimeException e) { addLog(null, "check", "error", null, String.valueOf(e.getMessage())); }
    }

    private void due() {
        LocalDateTime now = LocalDateTime.now();
        for (Map<String, Object> t : triggers) {
            if (!"schedule".equals(t.get("type")) || !works(t)) continue;
            String id = (String) t.get("id");
            long last = lastFired.getOrDefault(id, 0L);
            boolean due;
            if (t.get("every_minutes") != null) {
                long every = Long.parseLong(String.valueOf(t.get("every_minutes")).replaceAll("\\..*", "")) * 60_000L;
                due = System.currentTimeMillis() - last >= every;
            } else {
                LocalTime at = LocalTime.parse(String.valueOf(t.get("daily_at")));
                LocalDateTime todayAt = now.toLocalDate().atTime(at);
                boolean ranToday = last > 0 && Instant.ofEpochMilli(last).atZone(ZoneId.systemDefault()).toLocalDate().equals(now.toLocalDate());
                due = !now.isBefore(todayAt) && now.isBefore(todayAt.plusMinutes(15)) && !ranToday;
            }
            if (due) fire(t, "schedule", Map.of(), false);
        }
    }

    /** Runs the trigger's bot in the background; skips if its previous run is still going. */
    void fire(Map<String, Object> t, String reason, Map<String, Object> event, boolean waitForFile) {
        String id = (String) t.get("id");
        lastFired.put(id, System.currentTimeMillis());
        if (!running.add(id)) { addLog(t, reason, "skipped", null, "previous run still in progress"); return; }
        runs.submit(() -> {
            try {
                if (waitForFile && event.get("trigger_file") instanceof String f) waitUntilStable(Path.of(f));
                RunResult r = runBot.apply((String) t.get("bot"), event);
                addLog(t, reason, r.status(), r, r.error() == null ? null : String.valueOf(r.error().get("code")));
            } catch (RuntimeException e) {
                addLog(t, reason, "failed", null, e.getMessage());
            } finally { running.remove(id); }
        });
    }

    RunResult runNow(String id) {
        Map<String, Object> t = triggers.stream().filter(x -> id.equals(x.get("id"))).findFirst()
                .orElseThrow(() -> new OoaException("TRIGGER.NOT_FOUND", "Trigger '" + id + "' not found", "Reload Details > Triggers; it may have been deleted."));
        refuseBroken(t);
        RunResult r = runBot.apply((String) t.get("bot"), Map.of());
        addLog(t, "manual test", r.status(), r, r.error() == null ? null : String.valueOf(r.error().get("code")));
        return r;
    }

    Map<String, Object> webhook(String id, String secret, Object payload) {
        Map<String, Object> t = triggers.stream().filter(x -> id.equals(x.get("id")) && "webhook".equals(x.get("type"))).findFirst()
                .orElseThrow(() -> new OoaException("TRIGGER.NOT_FOUND", "Webhook '" + id + "' not found", "Check the webhook's address in Details > Triggers."));
        if (!Boolean.TRUE.equals(t.get("enabled"))) throw new OoaException("TRIGGER.DISABLED", "Webhook '" + id + "' is disabled", "Enable the webhook in Details > Triggers.");
        if (secret == null || !java.security.MessageDigest.isEqual(secret.getBytes(StandardCharsets.UTF_8), String.valueOf(t.get("secret")).getBytes(StandardCharsets.UTF_8)))
            throw new OoaException("TRIGGER.FORBIDDEN", "Wrong webhook secret", "Use the webhook's current secret from Details > Triggers.");
        refuseBroken(t);
        fire(t, "webhook", payload == null ? Map.of() : Map.of("payload", payload), false);
        return Map.of("accepted", true);
    }

    private static void refuseBroken(Map<String, Object> t) {
        if (t.get(TriggerList.PROBLEM) instanceof Map<?, ?> p) throw new OoaException(String.valueOf(p.get("code")), String.valueOf(p.get("message")), String.valueOf(p.get("suggested_fix")));
    }

    private static void waitUntilStable(Path f) {
        long prev = -1;
        for (int i = 0; i < 60; i++) {
            try { long size = Files.size(f); if (size == prev && size > 0) return; prev = size; Thread.sleep(500); }
            catch (IOException e) { return; } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
        }
    }

    private void addLog(Map<String, Object> t, String reason, String status, RunResult r, String detail) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("ts", LocalDateTime.now().withNano(0).toString());
        e.put("trigger", t == null ? null : t.get("id"));
        e.put("name", t == null ? null : t.get("name"));
        e.put("bot", t == null ? null : t.get("bot"));
        e.put("reason", reason);
        e.put("status", status);
        e.put("run_id", r == null ? null : r.runId());
        e.put("duration_ms", r == null ? null : r.durationMs());
        e.put("detail", detail);
        log.addFirst(e);
        while (log.size() > 200) log.removeLast();
        try { Files.writeString(ws.root.resolve("triggers-log.jsonl"), JsonLite.write(e) + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND); }
        catch (IOException ignored) { }
    }

    void stop() { clock.shutdownNow(); runs.shutdownNow(); try { if (watcher != null) watcher.close(); } catch (IOException ignored) { } }
}
