package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.runs.RunTrace;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static com.oneofficeautomation.controlroom.ControlRoom.*;

/**
 * Trace export (Phase 4.11, Q19): each finished run's trace goes to an OpenTelemetry collector, as one OTLP/HTTP JSON
 * request (POST {address}/v1/traces), so the runs show beside the customer's other traces. Off by default; set on Manage >
 * Event subscriptions (events.manage): the address, headers whose values are vault references (a collector's API key),
 * on or off, and a test send.
 * <p>
 * A trace holds the spans {@link RunTrace} builds: the run, its child agents and tool runs, each step pass, and each AI
 * call as a span with OpenTelemetry's GenAI attribute names (gen_ai.operation.name, gen_ai.provider.name,
 * gen_ai.request.model, gen_ai.usage.input_tokens and output_tokens) plus its cost. No variable values, inputs,
 * prompts, answers or messages are sent: only action names, step ids, times, statuses, error codes, model, tokens and cost.
 * <p>
 * Sending runs on its own thread behind a bounded queue (500 runs), a few seconds after the run ends, from the node where
 * it ended. A failed send (HTTP 408, 429, 5xx or no answer) is tried again, less and less often, until an hour after the
 * first try; other answers are final. The address follows the event subscriptions' rules (https unless allowed, public
 * unless allowed), checked again before every try; redirects are not followed. No library is added.
 */
public final class TraceExport {
    static final int MAX_QUEUED = 500;
    static final long RETRY_FOR_MS = 3_600_000;
    static final Set<String> RESERVED = Set.of("host", "content-length", "content-type", "connection", "transfer-encoding", "expect", "upgrade");

    private final ControlRoom cr;
    /** The wait before the first try (the run's last writes are in by then) and between tries; tests shorten them. */
    volatile long firstDelayMs = 3_000;
    volatile long[] backoffMs = { 5_000, 30_000, 120_000, 600_000 };
    private final ScheduledThreadPoolExecutor sender;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final AtomicInteger queued = new AtomicInteger();
    final AtomicLong sent = new AtomicLong(), failed = new AtomicLong(), dropped = new AtomicLong();
    private volatile String lastStatus, lastError, lastAt;
    /** The header values from the vault, kept 5 minutes (each vault read is audited). */
    private volatile Map<String, String> headerValues;
    private volatile long headersAt;
    private volatile String headersFor;

    record Outcome(boolean ok, int status, boolean retry, String error) { }

    TraceExport(ControlRoom cr) {
        this.cr = cr;
        sender = new ScheduledThreadPoolExecutor(1, r -> { Thread t = new Thread(r, "ooa-traces-send"); t.setDaemon(true); return t; });
        sender.setRemoveOnCancelPolicy(true);
    }

    boolean enabled() {
        try { return cr.platform.intSetting("otlp_enabled") == 1 && !String.valueOf(cr.platform.setting("otlp_url")).isBlank(); }
        catch (RuntimeException e) { return false; }
    }

    // ===================== runs out =====================

    /** A run ended (the audit's run.finish or run.lost, inside its transaction): its trace is queued when export is on. Never fails. */
    void runEnded(String runId) {
        try {
            if (runId == null || !enabled()) return;
            if (queued.incrementAndGet() > MAX_QUEUED) { queued.decrementAndGet(); dropped.incrementAndGet(); return; }
            long first = System.currentTimeMillis();
            sender.schedule(() -> attempt(runId, first, 1), firstDelayMs, TimeUnit.MILLISECONDS);
        } catch (RuntimeException ignored) { /* exporting never fails the run's end */ }
    }

    private void attempt(String runId, long firstAt, int n) {
        Outcome o;
        try {
            if (!enabled()) { queued.decrementAndGet(); return; }
            Map<String, Object> trace = new RunTrace(cr).build(runId);
            if (trace == null) { queued.decrementAndGet(); return; }
            o = send(otlp(trace));
        } catch (RuntimeException e) { o = new Outcome(false, 0, false, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()); }
        if (o.ok()) { queued.decrementAndGet(); sent.incrementAndGet(); note(o); return; }
        long wait = backoffMs[Math.min(n, backoffMs.length) - 1];
        if (o.retry() && System.currentTimeMillis() + wait - firstAt <= RETRY_FOR_MS) {
            note(o);
            sender.schedule(() -> attempt(runId, firstAt, n + 1), wait, TimeUnit.MILLISECONDS);
            return;
        }
        queued.decrementAndGet();
        failed.incrementAndGet();
        note(new Outcome(false, o.status(), false, o.error() + (n > 1 ? " (after " + n + " tries)" : "")));
    }

    private void note(Outcome o) {
        lastStatus = o.ok() ? String.valueOf(o.status()) : o.status() == 0 ? "error" : String.valueOf(o.status());
        lastError = o.ok() ? null : o.error();
        lastAt = now().toString();
    }

    /** Sends one OTLP request once to the address in Settings and says how it went. */
    Outcome send(String body) {
        String url = address(String.valueOf(cr.platform.setting("otlp_url")));
        try { cr.events.checkAddress(url); }
        catch (OoaException x) { return new Outcome(false, 0, false, x.getMessage()); }
        Map<String, String> headers;
        try { headers = headerValues(); }
        catch (OoaException x) { return new Outcome(false, 0, false, "A header's vault reference cannot be read: " + x.getMessage()); }
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20))
            .header("Content-Type", "application/json").header("User-Agent", "OOA-Traces/1");
        for (var h : headers.entrySet()) req.header(h.getKey(), h.getValue());
        try {
            HttpResponse<Void> res = http.send(req.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build(), HttpResponse.BodyHandlers.discarding());
            int c = res.statusCode();
            if (c / 100 == 2) return new Outcome(true, c, false, null);
            return new Outcome(false, c, c == 408 || c == 429 || c >= 500, "The collector answered HTTP " + c);
        } catch (InterruptedException x) {
            Thread.currentThread().interrupt();
            return new Outcome(false, 0, false, "Stopped");
        } catch (Exception x) {
            return new Outcome(false, 0, true, "No answer: " + (x.getMessage() == null ? x.getClass().getSimpleName() : x.getMessage()));
        }
    }

    /** The collector's traces address: /v1/traces is added when the address has no path. */
    static String address(String url) {
        String u = url == null ? "" : url.trim();
        try {
            URI x = URI.create(u);
            if (x.getRawPath() == null || x.getRawPath().isEmpty() || x.getRawPath().equals("/")) return u.replaceAll("/+$", "") + "/v1/traces";
        } catch (IllegalArgumentException ignored) { /* checkAddress says what is wrong */ }
        return u;
    }

    /** The headers to send, their values read from the vault (kept 5 minutes; a change of the list reads them again). */
    private Map<String, String> headerValues() {
        String list = String.valueOf(cr.platform.setting("otlp_headers"));
        Map<String, String> c = headerValues;
        if (c != null && list.equals(headersFor) && System.currentTimeMillis() - headersAt < 300_000) return c;
        Map<String, String> out = new LinkedHashMap<>();
        for (Map<String, Object> h : headers(list)) out.put(String.valueOf(h.get("name")), cr.systemCredential(String.valueOf(h.get("ref"))));
        headerValues = out;
        headersFor = list;
        headersAt = System.currentTimeMillis();
        return out;
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> headers(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            List<Map<String, Object>> out = new ArrayList<>();
            if (JsonLite.parse(json) instanceof List<?> l) for (Object o : l) if (o instanceof Map<?, ?> m) out.add((Map<String, Object>) m);
            return out;
        } catch (RuntimeException e) { return List.of(); }
    }

    // ===================== the OTLP body =====================

    /** A trace as OTLP/HTTP JSON: one resource (this One CommandCenter), one scope, a span per run, step pass and AI call. */
    @SuppressWarnings("unchecked")
    String otlp(Map<String, Object> trace) {
        Map<String, Object> run = (Map<String, Object>) trace.get("run");
        String runId = String.valueOf(run.get("id"));
        String traceId = hex(runId, 16);
        List<Object> spans = new ArrayList<>();
        for (Object o : (List<Object>) trace.get("spans")) {
            Map<String, Object> s = (Map<String, Object>) o;
            String spanId = hex(runId + "/" + s.get("id"), 8);
            Long start = s.get("start") instanceof Number n ? n.longValue() : null, end = s.get("end") instanceof Number n ? n.longValue() : null;
            if (start == null) continue;
            if (end == null) end = start;
            Map<String, Object> span = new LinkedHashMap<>();
            span.put("traceId", traceId);
            span.put("spanId", spanId);
            if (s.get("parent") != null) span.put("parentSpanId", hex(runId + "/" + s.get("parent"), 8));
            span.put("name", String.valueOf(s.get("name")));
            span.put("kind", 1);   // internal
            span.put("startTimeUnixNano", String.valueOf(start * 1_000_000));
            span.put("endTimeUnixNano", String.valueOf(end * 1_000_000));
            List<Object> attrs = new ArrayList<>();
            boolean isRun = "run".equals(s.get("kind"));
            attr(attrs, "ooa.run.id", s.get("run"));
            if (isRun) attr(attrs, "ooa.agent", s.get("name"));
            else { attr(attrs, "ooa.step.id", s.get("step")); attr(attrs, "ooa.action", s.get("name")); }
            attr(attrs, "ooa.status", s.get("status"));
            if (s.get("code") != null) { attr(attrs, "ooa.error.code", s.get("code")); attr(attrs, "error.type", s.get("code")); }
            if (s.get("retries") instanceof Number r) attr(attrs, "ooa.step.retries", r.longValue());
            if (s.get("parent") == null) { attr(attrs, "ooa.agent.version", run.get("version")); attr(attrs, "ooa.run.source", run.get("source")); }
            span.put("attributes", attrs);
            span.put("status", status(String.valueOf(s.get("status")), (String) s.get("code")));
            spans.add(span);
            // each AI call of the step: a client span with the GenAI attribute names
            int k = 0;
            for (Object c : (List<Object>) s.getOrDefault("ai_calls", List.of())) {
                Map<String, Object> call = (Map<String, Object>) c;
                Long at = millis(call.get("ts"));
                if (at == null) continue;
                long took = call.get("latency_ms") instanceof Number n ? n.longValue() : 0;
                String op = "chat", model = call.get("model") == null ? "" : String.valueOf(call.get("model"));
                Map<String, Object> ai = new LinkedHashMap<>();
                ai.put("traceId", traceId);
                ai.put("spanId", hex(runId + "/" + s.get("id") + "/ai-" + (k++), 8));
                ai.put("parentSpanId", spanId);
                ai.put("name", (op + " " + model).trim());
                ai.put("kind", 3);   // client
                ai.put("startTimeUnixNano", String.valueOf((at - took) * 1_000_000));
                ai.put("endTimeUnixNano", String.valueOf(at * 1_000_000));
                List<Object> a = new ArrayList<>();
                attr(a, "gen_ai.operation.name", op);
                attr(a, "gen_ai.provider.name", call.get("provider"));
                attr(a, "gen_ai.system", call.get("provider"));
                attr(a, "gen_ai.request.model", call.get("model"));
                if (call.get("input_tokens") instanceof Number n) attr(a, "gen_ai.usage.input_tokens", n.longValue());
                if (call.get("output_tokens") instanceof Number n) attr(a, "gen_ai.usage.output_tokens", n.longValue());
                attr(a, "ooa.ai.purpose", call.get("purpose"));
                attr(a, "ooa.ai.connection", call.get("connection"));
                if (call.get("cost") instanceof Number n) { attr(a, "ooa.ai.cost", n.doubleValue()); attr(a, "ooa.ai.currency", call.get("currency")); }
                ai.put("attributes", a);
                ai.put("status", Map.of("code", 0));
                spans.add(ai);
            }
        }
        return JsonLite.write(Map.of("resourceSpans", List.of(Map.of("resource", Map.of("attributes", resource()),
            "scopeSpans", List.of(Map.of("scope", Map.of("name", "oneofficeautomation.runs", "version", "1"), "spans", spans))))));
    }

    private List<Object> resource() {
        List<Object> r = new ArrayList<>();
        attr(r, "service.name", "one-commandcenter");
        attr(r, "service.instance.id", cr.cluster.nodeId);
        if (cr.tenant != null) attr(r, "ooa.tenant", cr.tenant);
        return r;
    }

    static Map<String, Object> status(String status, String code) {
        if ("success".equals(status)) return Map.of("code", 1);
        if ("failed".equals(status)) return code == null ? Map.of("code", 2) : Map.of("code", 2, "message", code);
        return Map.of("code", 0);
    }

    static void attr(List<Object> attrs, String key, Object v) {
        if (v == null) return;
        Map<String, Object> value = v instanceof Long || v instanceof Integer ? Map.of("intValue", String.valueOf(v))
            : v instanceof Double d ? Map.of("doubleValue", d) : v instanceof Boolean b ? Map.of("boolValue", b) : Map.of("stringValue", String.valueOf(v));
        attrs.add(Map.of("key", key, "value", value));
    }

    /** A trace or span id: the first bytes of SHA-256 of the name, in hex (the same run always gives the same trace id). */
    static String hex(String name, int bytes) {
        try { return HexFormat.of().formatHex(Arrays.copyOf(MessageDigest.getInstance("SHA-256").digest(name.getBytes(StandardCharsets.UTF_8)), bytes)); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    static Long millis(Object v) {
        if (v == null) return null;
        try { return Instant.parse(String.valueOf(v)).toEpochMilli(); } catch (RuntimeException e) { return null; }
    }

    // ===================== Manage > Event subscriptions =====================

    /** The export as set (headers by name and vault reference, never their values) and how sending goes on this node. */
    public Map<String, Object> view(User by) {
        cr.require(by, "events.manage", "manage event subscriptions");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", cr.platform.intSetting("otlp_enabled") == 1);
        m.put("url", String.valueOf(cr.platform.setting("otlp_url")));
        List<Map<String, Object>> hs = new ArrayList<>();
        for (Map<String, Object> h : headers(String.valueOf(cr.platform.setting("otlp_headers")))) hs.add(Map.of("name", String.valueOf(h.get("name")), "ref", String.valueOf(h.get("ref"))));
        m.put("headers", hs);
        Map<String, Object> st = new LinkedHashMap<>();
        st.put("sent", sent.get()); st.put("failed", failed.get()); st.put("dropped", dropped.get()); st.put("waiting", queued.get());
        st.put("last_status", lastStatus); st.put("last_error", lastError); st.put("last_at", lastAt);
        m.put("this_node", st);
        return m;
    }

    /**
     * Saves the export: enabled, url, headers [{name, ref}] where ref is a vault reference (vault folder/credential/
     * attribute) the person may use. The address follows the event subscriptions' rules. One audit entry.
     */
    public Map<String, Object> save(User by, Map<String, Object> b, String ip) {
        cr.require(by, "events.manage", "manage event subscriptions");
        boolean enabled = b.containsKey("enabled") ? Boolean.TRUE.equals(b.get("enabled")) : cr.platform.intSetting("otlp_enabled") == 1;
        String url = b.containsKey("url") ? String.valueOf(b.get("url") == null ? "" : b.get("url")).trim() : String.valueOf(cr.platform.setting("otlp_url"));
        if (url.length() > 1000) throw new OoaException("CR.BAD_INPUT", "The address is longer than 1000 characters");
        if (enabled && url.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Give the collector's address to switch trace export on", "For example https://otel.example.com:4318 (/v1/traces is added when the address has no path).");
        if (!url.isEmpty()) cr.events.checkAddress(address(url));
        List<Map<String, Object>> headers = new ArrayList<>();
        if (b.containsKey("headers")) {
            if (!(b.get("headers") instanceof List<?> l)) throw new OoaException("CR.BAD_INPUT", "Headers are a list of names and vault references");
            if (l.size() > 10) throw new OoaException("CR.BAD_INPUT", "At most 10 headers");
            Set<String> seen = new HashSet<>();
            for (Object o : l) {
                if (!(o instanceof Map<?, ?> h)) throw new OoaException("CR.BAD_INPUT", "Headers are a list of names and vault references");
                String name = String.valueOf(h.get("name") == null ? "" : h.get("name")).trim(), ref = String.valueOf(h.get("ref") == null ? "" : h.get("ref")).trim();
                if (!name.matches("[A-Za-z0-9!#$%&'*+.^_`|~-]{1,100}")) throw new OoaException("CR.BAD_INPUT", "Not a header name: " + name, "For example Authorization or x-api-key.");
                if (RESERVED.contains(name.toLowerCase(Locale.ROOT))) throw new OoaException("CR.BAD_INPUT", "The header " + name + " is set by One CommandCenter");
                if (!seen.add(name.toLowerCase(Locale.ROOT))) throw new OoaException("CR.BAD_INPUT", "The header " + name + " is given twice");
                String[] p = ref.split("/");
                if (p.length != 3 || ref.length() > 300) throw new OoaException("CR.BAD_INPUT", "A header's value is a vault reference: vault folder/credential/attribute",
                    "Store the collector's key in a vault folder first, then give it here as folder/credential/attribute.");
                Map<String, Object> locker = cr.db.one("SELECT * FROM lockers WHERE name = ?", p[0]);
                if (locker == null) throw notFound("Vault folder " + p[0]);
                if (!cr.ownsLocker(by, locker) && !cr.consumes(by.username(), by.role(), locker))
                    throw new OoaException("VAULT.DENIED", "You may not use vault folder '" + p[0] + "'", "Ask an administrator to give your role the vault folder.");
                headers.add(Map.of("name", name, "ref", ref));
            }
        } else headers.addAll(headers(String.valueOf(cr.platform.setting("otlp_headers"))));
        Map<String, Object> clean = new LinkedHashMap<>();
        clean.put("otlp_enabled", enabled ? 1L : 0L);
        clean.put("otlp_url", url);
        clean.put("otlp_headers", headers.isEmpty() ? "" : JsonLite.write(headers));
        cr.platform.saveTraceExport(by, clean, ip);
        headerValues = null;
        return view(by);
    }

    /** Sends a test trace (one span, no run) to the saved address now, once, and says what the collector answered. Works while export is off. */
    public Map<String, Object> test(User by, String ip) {
        cr.require(by, "events.manage", "manage event subscriptions");
        if (String.valueOf(cr.platform.setting("otlp_url")).isBlank()) throw new OoaException("CR.BAD_INPUT", "Save the collector's address first");
        long t = System.currentTimeMillis();
        Map<String, Object> span = new LinkedHashMap<>();
        span.put("id", "0"); span.put("parent", null); span.put("kind", "run"); span.put("run", "test"); span.put("name", "One CommandCenter test trace");
        span.put("start", t - 5); span.put("end", t); span.put("status", "success");
        Map<String, Object> trace = Map.of("run", Map.of("id", "test-" + id("trace")), "spans", List.of(span));
        headerValues = null;
        Outcome o = send(otlp(trace));
        note(o);
        cr.audit.record(by.username(), "events.otlp_test", "settings", "otlp", o.ok() ? Map.of("status", o.status()) : Map.of("error", String.valueOf(o.error())), o.ok() ? "ok" : "failed", ip);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", o.ok());
        if (o.status() != 0) out.put("status", o.status());
        if (!o.ok()) out.put("error", o.error());
        return out;
    }

    /** Runs waiting to be sent (queued or between tries), for the metrics. */
    int waiting() { return queued.get(); }
}
