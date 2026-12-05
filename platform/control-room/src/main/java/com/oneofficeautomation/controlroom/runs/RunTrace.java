package com.oneofficeautomation.controlroom.runs;

import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.sdk.JsonLite;

import java.time.Instant;
import java.util.*;

import static com.oneofficeautomation.controlroom.ControlRoom.notFound;

/**
 * A run's trace (Phase 4.11, Q17): its steps as nested spans, with times, status and error code, and the AI calls of
 * each step (tokens, cost, model, connection). There is no spans table: the trace is built from the run's events when
 * it is opened. Child agents and AI agent tool runs come as spans of their own under the step that started them
 * (their run.started names it), and step.started names the step it sits in, so parallel branches nest exactly. Events
 * from older releases have no such field; a step then sits in the innermost step of its run still open, which is right
 * for steps that ran one after another.
 * <p>
 * Nothing in a trace is a value: no variables, inputs, prompts or answers, only action names, step ids, times, statuses
 * and AI figures. The same trace is what Trace export (OTLP) sends.
 */
public final class RunTrace {
    /** Events read for one trace at most; a longer run's trace says it is cut ("truncated"). */
    static final int MAX_EVENTS = 20_000;

    private final ControlRoom cr;

    public RunTrace(ControlRoom cr) { this.cr = cr; }

    /** The trace of a run the person may see: runs.view and View on the agent's folder. */
    public Map<String, Object> trace(User by, String runId) {
        cr.require(by, "runs.view", "view runs");
        Map<String, Object> r = cr.db.one("SELECT bot_path FROM runs WHERE id = ?", runId);
        if (r == null) throw notFound("Run");
        cr.folders.require(by, (String) r.get("bot_path"), "view", "view this agent's runs");
        return build(runId);
    }

    /** The trace of a run, without a person's checks (Trace export, which an administrator switched on). Null when the run is gone. */
    public Map<String, Object> build(String runId) {
        Map<String, Object> run = cr.db.one("SELECT id, bot_path, version, status, requested_by, source, started, finished, duration_ms, error FROM runs WHERE id = ?", runId);
        if (run == null) return null;
        List<Map<String, Object>> rows = cr.db.query("SELECT seq, event FROM run_events WHERE run_id = ? ORDER BY seq LIMIT 20001", runId);
        boolean truncated = rows.size() > MAX_EVENTS;
        if (truncated) rows = rows.subList(0, MAX_EVENTS);

        List<Span> spans = new ArrayList<>();
        Map<String, Span> runSpans = new HashMap<>();               // sub-run id -> its run span
        Map<String, Deque<Span>> openByKey = new HashMap<>();       // run|step -> its open spans (a loop repeats a step)
        Map<String, List<Span>> byKey = new HashMap<>();            // run|step -> all its spans
        Map<String, Deque<Span>> openInRun = new HashMap<>();       // run -> its open steps, innermost last
        Span root = new Span(spans.size(), null, "run", runId, null, String.valueOf(run.get("bot_path")));
        root.start = millis(run.get("started"));
        spans.add(root);
        runSpans.put(runId, root);

        for (Map<String, Object> row : rows) {
            Map<String, Object> e;
            try { e = JsonLite.parse((String) row.get("event")) instanceof Map<?, ?> m ? cast(m) : null; } catch (RuntimeException unreadable) { e = null; }
            if (e == null) continue;
            String type = String.valueOf(e.get("type"));
            String sub = e.get("runId") instanceof String s && !s.isBlank() ? s : runId;
            String sid = e.get("stepId") == null ? null : String.valueOf(e.get("stepId"));
            Map<String, Object> d = e.get("data") instanceof Map<?, ?> m ? cast(m) : Map.of();
            Long ts = e.get("ts") instanceof Number n ? Math.round(n.doubleValue() * 1000) : null;
            switch (type) {
                case "run.started" -> {
                    if (sub.equals(runId)) { if (root.start == null || (ts != null && ts < root.start)) root.start = ts; continue; }
                    if (runSpans.containsKey(sub)) continue;
                    String fromRun = d.get("parentRunId") instanceof String p ? p : callerOf(sub, runSpans.keySet(), runId);
                    String fromStep = d.get("parentStep") == null ? null : String.valueOf(d.get("parentStep"));
                    Span parent = fromStep == null ? null : latest(openByKey.get(fromRun + "|" + fromStep), byKey.get(fromRun + "|" + fromStep));
                    if (parent == null) parent = runSpans.getOrDefault(fromRun, root);
                    Span s = new Span(spans.size(), parent, "run", sub, null, String.valueOf(d.getOrDefault("automation", sub)));
                    s.start = ts;
                    spans.add(s);
                    runSpans.put(sub, s);
                }
                case "run.finished" -> {
                    Span s = runSpans.get(sub);
                    if (s == null) continue;
                    s.end = ts;
                    s.status = String.valueOf(d.getOrDefault("status", "success"));
                    if (d.get("error") instanceof Map<?, ?> err && err.get("code") != null) s.code = String.valueOf(err.get("code"));
                }
                case "step.started" -> {
                    if (sid == null) continue;
                    Span parent = null;
                    if (d.get("parent") != null) {
                        String key = sub + "|" + d.get("parent");
                        parent = latest(openByKey.get(key), byKey.get(key));
                    } else {
                        Deque<Span> open = openInRun.get(sub);
                        if (open != null && !open.isEmpty() && !d.containsKey("subRun")) parent = open.peekLast();   // an older release's event
                    }
                    if (parent == null) parent = runSpans.getOrDefault(sub, root);
                    Span s = new Span(spans.size(), parent, "step", sub, sid, String.valueOf(d.getOrDefault("action", "")));
                    s.start = ts;
                    s.status = "running";
                    spans.add(s);
                    openByKey.computeIfAbsent(sub + "|" + sid, k -> new ArrayDeque<>()).addLast(s);
                    byKey.computeIfAbsent(sub + "|" + sid, k -> new ArrayList<>()).add(s);
                    openInRun.computeIfAbsent(sub, k -> new ArrayDeque<>()).addLast(s);
                }
                case "step.finished", "step.failed" -> {
                    Deque<Span> open = sid == null ? null : openByKey.get(sub + "|" + sid);
                    Span s = open == null ? null : open.pollLast();
                    if (s == null) continue;
                    Deque<Span> inRun = openInRun.get(sub);
                    if (inRun != null) inRun.removeLastOccurrence(s);
                    s.end = ts;
                    if (d.get("durationMs") instanceof Number n && s.start != null && s.end == null) s.end = s.start + n.longValue();
                    s.status = type.equals("step.failed") ? "failed" : "success";
                    if (type.equals("step.failed") && d.get("code") != null) s.code = String.valueOf(d.get("code"));
                }
                case "step.retry" -> { Span s = sid == null ? null : latest(openByKey.get(sub + "|" + sid), null); if (s != null) s.retries++; }
                case "step.healed" -> { Span s = sid == null ? null : latest(openByKey.get(sub + "|" + sid), byKey.get(sub + "|" + sid)); if (s != null) s.healed = String.valueOf(d.getOrDefault("by", "fallback")); }
                default -> { }
            }
        }

        // the run itself: its end, status and error code as One CommandCenter keeps them
        String status = String.valueOf(run.get("status"));
        boolean ended = !Set.of("queued", "running", "paused").contains(status);
        if (root.start == null) root.start = millis(run.get("started"));
        Long finished = millis(run.get("finished"));
        if (finished != null) root.end = finished;
        root.status = status;
        String code = codeOf(run.get("error"));
        if (code != null) root.code = code;
        for (Span s : spans) if (s.end == null && s != root) s.status = ended ? "stopped" : s.status == null ? "running" : s.status;

        // the AI calls, each under the span of its step (in a loop, the pass it was made in)
        Map<String, String> currencies = currencies();
        Map<String, Double> costs = new LinkedHashMap<>();
        long calls = 0, in = 0, out = 0;
        for (Map<String, Object> c : cr.db.query("SELECT ts, purpose, provider, model, connection, input_tokens, output_tokens, latency_ms, cost, step_id, sub_run_id "
                + "FROM ai_calls WHERE run_id = ? ORDER BY ts", runId)) {
            String sub = c.get("sub_run_id") instanceof String s && !s.isBlank() ? s : runId;
            Long at = millis(c.get("ts"));
            Span s = c.get("step_id") == null ? null : during(byKey.get(sub + "|" + c.get("step_id")), at);
            if (s == null) s = runSpans.getOrDefault(sub, root);
            Map<String, Object> call = new LinkedHashMap<>();
            call.put("ts", c.get("ts"));
            call.put("purpose", c.get("purpose"));
            call.put("provider", c.get("provider"));
            call.put("model", c.get("model"));
            call.put("connection", c.get("connection"));
            call.put("input_tokens", c.get("input_tokens"));
            call.put("output_tokens", c.get("output_tokens"));
            call.put("latency_ms", c.get("latency_ms"));
            String currency = c.get("connection") == null ? "" : currencies.getOrDefault(String.valueOf(c.get("connection")), "");
            if (c.get("cost") instanceof Number cost) {
                double v = cost.doubleValue();
                call.put("cost", v);
                call.put("currency", currency);
                costs.merge(currency, v, Double::sum);
                s.costs.merge(currency, v, Double::sum);
            }
            s.calls.add(call);
            long ci = c.get("input_tokens") instanceof Number n ? n.longValue() : 0, co = c.get("output_tokens") instanceof Number n ? n.longValue() : 0;
            s.inTokens += ci; s.outTokens += co;
            calls++; in += ci; out += co;
        }

        List<Map<String, Object>> list = new ArrayList<>();
        int steps = 0, failed = 0;
        for (Span s : spans) {
            list.add(s.view());
            if (s.kind.equals("step")) { steps++; if ("failed".equals(s.status)) failed++; }
        }
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("spans", spans.size());
        totals.put("steps", steps);
        totals.put("failed_steps", failed);
        totals.put("sub_runs", runSpans.size() - 1);
        totals.put("ai_calls", calls);
        totals.put("input_tokens", in);
        totals.put("output_tokens", out);
        totals.put("cost", rounded(costs));
        Long took = run.get("duration_ms") instanceof Number n ? Long.valueOf(n.longValue()) : root.start != null && root.end != null ? Long.valueOf(root.end - root.start) : null;
        totals.put("duration_ms", took);
        Map<String, Object> m = new LinkedHashMap<>();
        Map<String, Object> about = new LinkedHashMap<>();
        for (String k : List.of("id", "bot_path", "version", "status", "requested_by", "source", "started", "finished", "duration_ms")) about.put(k, run.get(k));
        if (code != null) about.put("error_code", code);
        m.put("run", about);
        m.put("spans", list);
        m.put("totals", totals);
        m.put("truncated", truncated);
        return m;
    }

    /** One span: a run (the run itself, a child agent, a tool run) or one pass of a step. */
    static final class Span {
        final int id;
        final Span parent;
        final String kind, run, step, name;
        final int depth;
        Long start, end;
        String status, code, healed;
        int retries;
        long inTokens, outTokens;
        final List<Map<String, Object>> calls = new ArrayList<>();
        final Map<String, Double> costs = new LinkedHashMap<>();

        Span(int id, Span parent, String kind, String run, String step, String name) {
            this.id = id; this.parent = parent; this.kind = kind; this.run = run; this.step = step; this.name = name;
            this.depth = parent == null ? 0 : parent.depth + 1;
        }

        Map<String, Object> view() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", String.valueOf(id));
            m.put("parent", parent == null ? null : String.valueOf(parent.id));
            m.put("depth", depth);
            m.put("kind", kind);
            m.put("run", run);
            if (step != null) m.put("step", step);
            m.put("name", name);
            m.put("start", start);
            m.put("end", end);
            m.put("duration_ms", start != null && end != null ? Math.max(0, end - start) : null);
            m.put("status", status);
            if (code != null) m.put("code", code);
            if (retries > 0) m.put("retries", retries);
            if (healed != null) m.put("healed", healed);
            if (!calls.isEmpty()) {
                Map<String, Object> ai = new LinkedHashMap<>();
                ai.put("calls", calls.size());
                ai.put("input_tokens", inTokens);
                ai.put("output_tokens", outTokens);
                ai.put("cost", rounded(costs));
                m.put("ai", ai);
                m.put("ai_calls", calls);
            }
            return m;
        }
    }

    /** The currency of each model connection (its prices are in it); "" when it names none. */
    Map<String, String> currencies() {
        Map<String, String> m = new HashMap<>();
        for (Map<String, Object> r : cr.db.query("SELECT name, currency FROM model_connections"))
            m.put(String.valueOf(r.get("name")), r.get("currency") == null ? "" : String.valueOf(r.get("currency")));
        return m;
    }

    /** Amounts per currency, rounded to 6 places. */
    static Map<String, Double> rounded(Map<String, Double> costs) {
        Map<String, Double> m = new LinkedHashMap<>();
        for (var e : costs.entrySet()) m.put(e.getKey(), Math.round(e.getValue() * 1_000_000) / 1_000_000.0);
        return m;
    }

    /** The open span of a step, else its last span. */
    static Span latest(Deque<Span> open, List<Span> all) {
        if (open != null && !open.isEmpty()) return open.peekLast();
        return all == null || all.isEmpty() ? null : all.get(all.size() - 1);
    }

    /** The pass of a step a call at this time belongs to: the last one started before it, else the last one. */
    static Span during(List<Span> all, Long at) {
        if (all == null || all.isEmpty()) return null;
        if (at != null) for (int i = all.size() - 1; i >= 0; i--) { Span s = all.get(i); if (s.start != null && s.start <= at + 1000) return s; }
        return all.get(all.size() - 1);
    }

    /** The run a sub-run's id names as its caller (run.step[.N], run.step.tool-N, run.handler-x), for events without parentRunId. */
    static String callerOf(String sub, Set<String> known, String top) {
        String s = sub;
        while (s.contains(".")) {
            s = s.substring(0, s.lastIndexOf('.'));
            if (known.contains(s)) return s;
        }
        return top;
    }

    static String codeOf(Object error) {
        if (!(error instanceof String s) || s.isBlank()) return null;
        try { return JsonLite.parse(s) instanceof Map<?, ?> m && m.get("code") != null ? String.valueOf(m.get("code")) : null; }
        catch (RuntimeException e) { return null; }
    }

    static Long millis(Object v) {
        if (v == null) return null;
        try { return Instant.parse(String.valueOf(v)).toEpochMilli(); } catch (RuntimeException e) { return null; }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Map<?, ?> m) { return (Map<String, Object>) m; }
}
