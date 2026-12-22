package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.packages.AiBridge;
import com.oneofficeautomation.runner.CredentialVault;
import com.oneofficeautomation.sdk.ActionContext;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import com.oneofficeautomation.sdk.SecureString;
import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * The AI gateway (ADR-002, ARC-4, 4.0): one route through which other services call language models,
 * POST /api/ai/v1/chat, built on the platform's own model client (AiBridge, LlmClient), so the providers, masking,
 * call limits and AI-call records are the ones agents use.
 *
 * <p>Callers are services a feature module registers (ModuleContext.aiCaller: DocFlow for Document Automation), each
 * with its own token and purpose; the kernel never names the module. A caller asks for a model alias
 * (document-extract, document-classify...) that an administrator maps to a model connection and its fallbacks
 * (table ai_model_aliases), or names a connection. On every call: AI switched off is refused; the organisation's
 * guardrail prompt is added; personal data is masked (setting ai_gateway_mask_pii) and the answer unmasked; a
 * connection whose monthly budget is used up, or that fails (time-out, unreachable, refused key, busy, server error),
 * gives way to the next one in the alias; and every attempt is recorded in ai_calls with the caller, document,
 * process, pages and cost (from the connection's price), and a fingerprint of the prompt, never the prompt.
 */
public final class AiGateway {
    /** A service that may call the gateway; token: its current token (read on each call, so a change applies at once). */
    public record Caller(String name, String purpose, String recordedAs, Supplier<String> token) {}

    /** Errors after which the next connection of an alias is tried: the provider, its key or its budget, not the request. */
    static final Set<String> FALL_BACK = AiBridge.FALL_BACK;   // the same list a connection's own fallback uses (4.8)
    static final String ALIAS = "^[a-z0-9][a-z0-9._-]{0,59}$";
    static final String GUARDRAIL_HEADING = "Organisation instructions (always follow these):\n";

    private final ControlRoom cr;
    private final Map<String, Caller> callers = new ConcurrentHashMap<>();

    AiGateway(ControlRoom cr) { this.cr = cr; }

    /** Registers a caller (once per name; a feature module does this when it starts). */
    public void register(Caller c) {
        if (c.name() == null || !c.name().matches("^[a-z0-9][a-z0-9-]{0,39}$")) throw new IllegalArgumentException("AI gateway caller names use a-z, 0-9 and -");
        Caller before = callers.putIfAbsent(c.name(), c);
        if (before != null && !(before.purpose().equals(c.purpose()) && before.recordedAs().equals(c.recordedAs())))
            throw new IllegalStateException("Two services call the AI gateway as " + c.name());
        if (before != null) callers.put(c.name(), c);   // the same module started again
    }

    // ===================== who is calling =====================

    /** The caller whose token the request carries (Authorization: Bearer), for this tenant (X-OOA-Tenant); refusals are audited. */
    Caller authenticate(HttpExchange ex, String ip) {
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        String tenant = ex.getRequestHeaders().getFirst("X-OOA-Tenant");
        Caller found = null;
        if (auth != null && auth.startsWith("Bearer "))
            for (Caller c : callers.values()) {
                String t = c.token().get();
                if (t != null && !t.isBlank() && MessageDigest.isEqual(auth.getBytes(StandardCharsets.UTF_8), ("Bearer " + t).getBytes(StandardCharsets.UTF_8))) { found = c; break; }
            }
        if (found == null) {
            cr.audit.record("service", "ai.gateway.refused", "ai_gateway", null, Map.of("reason", auth == null ? "no token" : "unknown token"), "denied", ip);
            throw new OoaException("CR.UNAUTHENTICATED", "The AI gateway does not know this service's token", "Check the service's token (for DocFlow: the same token on both sides).");
        }
        String mine = cr.tenant == null ? "default" : cr.tenant;
        if (tenant != null && !tenant.isBlank() && !java.net.URLDecoder.decode(tenant, StandardCharsets.UTF_8).equals(mine)) {
            cr.audit.record("service:" + found.name(), "ai.gateway.refused", "ai_gateway", null, Map.of("reason", "tenant " + tenant), "denied", ip);
            throw new OoaException("CR.FORBIDDEN", "This service is set up for another tenant", "Point the service at its own tenant's One CommandCenter.");
        }
        return found;
    }

    // ===================== health =====================

    /** Whether AI is on, and every alias with its connection, model, provider, place and whether its model retires soon. */
    Map<String, Object> health(Caller c) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("enabled", cr.platform.intSetting("ai_enabled") == 1);
        out.put("caller", c.name());
        out.put("aliases", aliases());
        String d = defaultConnection();
        out.put("defaultConnection", d);
        // whether the default connection (used by an alias not set) is a model on this server or network
        Map<String, Object> dc = d == null ? null : cr.db.one("SELECT provider, base_url FROM model_connections WHERE name = ?", d);
        out.put("defaultLocal", dc != null && local((String) dc.get("provider"), (String) dc.get("base_url")));
        out.put("maxMb", cr.platform.intSetting("ai_gateway_max_mb"));
        return out;
    }

    // ===================== aliases =====================

    /** Every alias: {alias, connection, fallbacks, description, provider, model, local, retiring, updated, updated_by}. */
    public List<Map<String, Object>> aliases() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> a : cr.db.query("SELECT alias, connection, fallbacks, description, unavailable, updated, updated_by FROM ai_model_aliases ORDER BY alias")) {
            Map<String, Object> m = new LinkedHashMap<>(a);
            m.put("unavailable", Boolean.TRUE.equals(a.get("unavailable")));   // manage review CN7
            m.put("fallbacks", list(a.get("fallbacks")));
            Map<String, Object> conn = cr.db.one("SELECT provider, model, base_url, retires_on FROM model_connections WHERE name = ?", a.get("connection"));
            if (conn != null) {
                m.put("provider", conn.get("provider"));
                m.put("model", conn.get("model"));
                m.put("local", local((String) conn.get("provider"), (String) conn.get("base_url")));
                m.put("retiring", retiring((String) conn.get("retires_on")));
            } else m.put("missing", true);
            out.add(m);
        }
        return out;
    }

    /** Sets an alias: {connection, fallbacks: [names], description}; every connection must exist. */
    public Map<String, Object> saveAlias(User by, String alias, Map<String, Object> body, String ip) {
        cr.require(by, "connections.manage", "manage model aliases");
        if (alias == null || !alias.matches(ALIAS)) throw new OoaException("CR.BAD_INPUT", "Alias names use a-z, 0-9, . _ - (up to 60), such as document-extract");
        String conn = String.valueOf(body.getOrDefault("connection", "")).trim();
        List<String> fallbacks = new ArrayList<>();
        if (body.get("fallbacks") instanceof List<?> l) for (Object o : l) { String f = String.valueOf(o).trim(); if (!f.isEmpty() && !f.equals(conn) && !fallbacks.contains(f)) fallbacks.add(f); }
        if (fallbacks.size() > 5) throw new OoaException("CR.BAD_INPUT", "An alias takes at most 5 fallback connections");
        for (String name : concat(conn, fallbacks))
            if (cr.db.one("SELECT name FROM model_connections WHERE name = ?", name) == null)
                throw new OoaException("CR.BAD_INPUT", "There is no model connection named '" + name + "'", "Create it under One Model connections first.");
        String description = body.get("description") == null ? null : cut(String.valueOf(body.get("description")).trim(), 500);
        String fb = fallbacks.isEmpty() ? null : JsonLite.write(fallbacks);
        if (cr.db.update("UPDATE ai_model_aliases SET connection = ?, fallbacks = ?, description = ?, updated = ?, updated_by = ? WHERE alias = ?",
                conn, fb, description, ControlRoom.now(), by.username(), alias) == 0)
            cr.db.update("INSERT INTO ai_model_aliases (alias, connection, fallbacks, description, updated, updated_by) VALUES (?,?,?,?,?,?)",
                    alias, conn, fb, description, ControlRoom.now(), by.username());
        cr.audit.record(by.username(), "ai.alias.save", "ai_alias", alias, Map.of("connection", conn, "fallbacks", fallbacks), "ok", ip);
        return aliases().stream().filter(a -> alias.equals(a.get("alias"))).findFirst().orElseThrow();
    }

    public void deleteAlias(User by, String alias, String ip) {
        cr.require(by, "connections.manage", "manage model aliases");
        if (cr.db.update("DELETE FROM ai_model_aliases WHERE alias = ?", alias) == 0)
            throw new OoaException("CR.NOT_FOUND", "There is no alias named '" + alias + "'", "Check the alias name in the list of model aliases.");
        cr.audit.record(by.username(), "ai.alias.delete", "ai_alias", alias, null, "ok", ip);
    }

    /** The connections an alias uses, in order: its connection, then its fallbacks; an alias not set uses the default connection. */
    List<String> route(String alias, String connection) {
        if (connection != null && !connection.isBlank()) return List.of(connection.trim());
        if (alias != null && !alias.isBlank()) {
            Map<String, Object> a = cr.db.one("SELECT connection, fallbacks, unavailable FROM ai_model_aliases WHERE alias = ?", alias.trim());
            // manage review CN7: a model name kept as unavailable answers an error instead of going to the default connection
            if (a != null && Boolean.TRUE.equals(a.get("unavailable")))
                throw new OoaException("AI.UNAVAILABLE", "The model name '" + alias.trim() + "' is switched off", "Ask an administrator to make it available again in Model names, or use another model name.");
            if (a != null) return concat((String) a.get("connection"), list(a.get("fallbacks")));
        }
        String d = defaultConnection();
        if (d == null) throw new OoaException("AI.NO_CONNECTION", "No One Model Connection is set up", "An administrator adds one in One Model connections, and maps the alias to it.");
        return List.of(d);
    }

    /**
     * The connection an alias not set uses: the one chosen on Model names (ai_default_connection) while it exists, else
     * the first by name (as for agents that name none), or null when there is none.
     */
    String defaultConnection() {
        String chosen = String.valueOf(cr.platform.setting("ai_default_connection")).trim();
        if (!chosen.isEmpty() && !"null".equals(chosen) && cr.db.one("SELECT name FROM model_connections WHERE name = ?", chosen) != null) return chosen;
        Map<String, Object> r = cr.db.one("SELECT name FROM model_connections ORDER BY name LIMIT 1");
        return r == null ? null : (String) r.get("name");
    }

    /** The default connection for Model names: {chosen (the setting, may be empty), defaultConnection (the one used now)}. */
    public Map<String, Object> defaults() {
        Map<String, Object> out = new LinkedHashMap<>();
        Object chosen = cr.platform.setting("ai_default_connection");
        out.put("chosen", chosen == null ? "" : String.valueOf(chosen));
        out.put("defaultConnection", defaultConnection());
        return out;
    }

    /** Chooses the default connection ({connection: name, or "" for the first by name}); connections.manage. */
    public Map<String, Object> saveDefault(User by, Map<String, Object> body, String ip) {
        Object c = body.get("connection");
        cr.platform.saveAiDefaultConnection(by, c == null ? "" : String.valueOf(c), ip);
        return defaults();
    }

    /**
     * Every alias with this month's use, for Model names: calls, tokens and cost (per currency) through the alias, how
     * many calls went to each connection (fallbacks and failed attempts included), and the services that asked for it.
     */
    public List<Map<String, Object>> aliasesWithUsage() {
        java.time.Instant month = java.time.LocalDate.now(java.time.ZoneOffset.UTC).withDayOfMonth(1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant();
        Map<String, Map<String, Object>> use = new LinkedHashMap<>();
        Map<String, String> currency = new HashMap<>();
        for (Map<String, Object> r : cr.db.query("SELECT name, currency FROM model_connections"))
            currency.put((String) r.get("name"), r.get("currency") == null ? "" : String.valueOf(r.get("currency")));
        for (Map<String, Object> r : cr.db.query("SELECT alias, connection, caller, COUNT(*) AS n, SUM(COALESCE(input_tokens, 0) + COALESCE(output_tokens, 0)) AS t, SUM(cost) AS c "
                + "FROM ai_calls WHERE alias IS NOT NULL AND ts >= ? GROUP BY alias, connection, caller", month)) {
            Map<String, Object> u = use.computeIfAbsent((String) r.get("alias"), k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("calls", 0L); m.put("tokens", 0L); m.put("cost", new LinkedHashMap<String, Double>()); m.put("byConnection", new LinkedHashMap<String, Long>()); m.put("askedBy", new ArrayList<String>());
                return m;
            });
            long n = ((Number) r.get("n")).longValue(), t = r.get("t") == null ? 0 : ((Number) r.get("t")).longValue();
            u.put("calls", (Long) u.get("calls") + n);
            u.put("tokens", (Long) u.get("tokens") + t);
            String conn = r.get("connection") == null ? "" : (String) r.get("connection");
            @SuppressWarnings("unchecked") Map<String, Long> by = (Map<String, Long>) u.get("byConnection");
            if (!conn.isEmpty()) by.merge(conn, n, Long::sum);
            if (r.get("c") instanceof Number cost) {
                @SuppressWarnings("unchecked") Map<String, Double> costs = (Map<String, Double>) u.get("cost");
                costs.merge(currency.getOrDefault(conn, ""), Math.round(cost.doubleValue() * 1_000_000) / 1_000_000.0, Double::sum);
            }
            String caller = (String) r.get("caller");
            Caller known = caller == null ? null : callers.get(caller);
            String asked = known != null ? known.recordedAs() : caller;
            @SuppressWarnings("unchecked") List<String> askedBy = (List<String>) u.get("askedBy");
            if (asked != null && !askedBy.contains(asked)) askedBy.add(asked);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> a : aliases()) {
            Map<String, Object> m = new LinkedHashMap<>(a);
            m.put("thisMonth", use.getOrDefault((String) a.get("alias"), Map.of("calls", 0L, "tokens", 0L, "cost", Map.of(), "byConnection", Map.of(), "askedBy", List.of())));
            out.add(m);
        }
        return out;
    }

    // ===================== a call =====================

    /**
     * {alias | connection, purpose?, messages: [{role, content: text | [{type: text|image}]}], json?, temperature?,
     * maxTokens?, timeoutSeconds?, providerOptions?, documentId?, processId?, pages?} -> {text, alias, connection,
     * provider, model, input_tokens, output_tokens, masked, latency_ms, fallbackFrom: [{connection, code}]}.
     */
    @SuppressWarnings("unchecked")
    Map<String, Object> chat(Caller c, Map<String, Object> req, int bodyBytes) {
        if (cr.platform.intSetting("ai_enabled") != 1)
            throw new OoaException("AI.DISABLED", "AI is switched off in One CommandCenter", "Ask an administrator to switch it on (Manage > Settings > AI).");
        long max = (long) cr.platform.intSetting("ai_gateway_max_mb") * 1024 * 1024 * 4 / 3;   // base64 page images
        if (bodyBytes > max) throw new OoaException("AI.TOO_LARGE", "The request is larger than the AI gateway takes (" + cr.platform.intSetting("ai_gateway_max_mb") + " MB)",
                "Send fewer or smaller page images, or raise Settings > AI gateway largest request.");
        List<Map<String, Object>> messages = messages(req.get("messages"));
        String guard = String.valueOf(cr.platform.setting("ai_guardrail_prompt")).trim();
        if (!guard.isEmpty()) { messages = new ArrayList<>(messages); messages.add(0, Map.of("role", "system", "content", GUARDRAIL_HEADING + guard)); }
        String alias = text(req.get("alias"), 60), connection = text(req.get("connection"), 60);
        String purpose = text(req.get("purpose"), 60);
        purpose = purpose == null ? c.purpose() : c.purpose() + ":" + purpose.replaceAll("[^a-z0-9_-]", "");
        boolean json = Boolean.TRUE.equals(req.get("json"));
        double temperature = number(req.get("temperature"), 0, 0, 2);
        int maxTokens = (int) number(req.get("maxTokens"), 4096, 1, 64000);
        int timeout = (int) number(req.get("timeoutSeconds"), 180, 5, 1800);
        Map<String, Object> options = req.get("providerOptions") instanceof Map<?, ?> po ? (Map<String, Object>) po : null;
        boolean mask = cr.platform.intSetting("ai_gateway_mask_pii") == 1;
        String documentId = text(req.get("documentId"), 80), processId = text(req.get("processId"), 80);
        Integer pages = req.get("pages") instanceof Number n ? n.intValue() : null;

        List<String> chain = route(alias, connection);
        List<Map<String, Object>> fellBack = new ArrayList<>();
        OoaException last = null;
        long t0 = System.currentTimeMillis();
        for (int i = 0; i < chain.size(); i++) {
            String name = chain.get(i);
            Map<String, Object> conn = connection(name);
            if (conn == null) { fellBack.add(Map.of("connection", name, "code", "AI.NO_CONNECTION")); continue; }
            String runId = "ai-gateway:" + c.name() + ":" + (documentId == null ? ControlRoom.id("call") : documentId);
            Path work = null;
            boolean recorded = false;
            try {
                work = Files.createDirectories(cr.dataDir.resolve("ai-gateway").resolve(ControlRoom.id("call")));
                ActionContext ctx = context(conn, runId, work);
                Map<String, Object> r = AiBridge.chat(ctx, new AiBridge.Settings(name, null, null, null, null, temperature, maxTokens, mask, null, null, timeout),
                        messages, json, options, purpose);
                record(c, work, conn, alias, documentId, processId, pages);
                recorded = true;
                Map<String, Object> out = new LinkedHashMap<>(r);
                out.put("alias", alias);
                out.put("connection", name);
                out.put("latency_ms", System.currentTimeMillis() - t0);
                out.put("fallbackFrom", fellBack);
                return out;
            } catch (OoaException e) {
                last = e;
                if (!FALL_BACK.contains(e.code()) || i == chain.size() - 1) throw e;
                fellBack.add(Map.of("connection", name, "code", e.code()));
            } catch (IOException e) {
                throw new OoaException("AI.WORKDIR", "Cannot prepare the AI call: " + e.getMessage(), "Check that the server's data folder has space and that the service account may write there.");
            } finally {
                if (work != null) {
                    if (!recorded) record(c, work, conn, alias, documentId, processId, pages);   // a failed attempt that reached the model is kept too
                    try (var files = Files.walk(work)) { files.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); } catch (IOException ignored) { }
                }
            }
        }
        throw last != null ? last : new OoaException("AI.NO_CONNECTION", "None of the alias's model connections exists any more", "An administrator maps the alias to a model connection again.");
    }

    /** One connection as the model client takes it (key as a vault reference, limits, budget state), or null. */
    Map<String, Object> connection(String name) {
        Map<String, Object> c = cr.db.one("SELECT * FROM model_connections WHERE name = ?", name);
        if (c == null) return null;
        // B1: the gateway calls from the server, so on the cloud an internal address is refused here too (saved before the check)
        if (c.get("base_url") instanceof String u) cr.platform.checkModelAddress(u, "The model");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", c.get("name")); m.put("provider", c.get("provider"));
        if (c.get("model") != null) m.put("model", c.get("model"));
        if (c.get("base_url") != null) m.put("base_url", c.get("base_url"));
        if (c.get("key_ref") != null) m.put("api_key", Map.of("$credential", c.get("key_ref")));
        if (c.get("region") instanceof String r && !r.isBlank()) m.put("region", r);
        long monthly = c.get("monthly_tokens") instanceof Number n ? n.longValue() : 0;
        if (monthly > 0 && cr.platform.tokensThisMonth(name) >= monthly)
            m.put("blocked", "The connection's budget of " + monthly + " tokens this month is used up");
        if (c.get("calls_per_minute") instanceof Number n && n.intValue() > 0) m.put("calls_per_minute", n.intValue());
        if (c.get("calls_per_run") instanceof Number n && n.intValue() > 0) m.put("calls_per_run", n.intValue());
        if (c.get("pii_analyzer_url") instanceof String pa && !pa.isBlank()) m.put("pii_analyzer_url", pa);
        if ("moderation".equals(c.get("content_check"))) m.put("content_check", "moderation");
        for (String k : List.of("price_in_per_1k", "price_out_per_1k")) if (c.get(k) instanceof Number n) m.put(k, n.doubleValue());
        return m;
    }

    /** The model client's context for one call: this connection only, its key read from the vault for this call only. */
    private ActionContext context(Map<String, Object> conn, String runId, Path work) {
        Set<String> keyRefs = new HashSet<>();
        if (conn.get("api_key") instanceof Map<?, ?> k && k.get("$credential") instanceof String ref) keyRefs.add(ref);
        CredentialVault vault = (ref, principal) -> {
            if (!keyRefs.contains(ref)) throw new OoaException("AI.KEY_REFUSED", "Only the model connection's own key can be read here", "Nothing to do; only the model connection reads its own key.");
            return new SecureString(cr.systemCredential(ref), ref, false);
        };
        Map<String, Object> services = new HashMap<>();
        Map<String, Object> visible = new LinkedHashMap<>(conn);
        visible.keySet().removeAll(List.of("price_in_per_1k", "price_out_per_1k"));
        services.put("model_connections", (Supplier<Object>) () -> Map.of("default", conn.get("name"), "connections", List.of(visible)));
        services.put("vault", vault);
        Map<String, Object> guard = new HashMap<>();
        if (cr.platform.intSetting("ai_log_content") == 1) guard.put("log_content", true);
        services.put("ai_guardrails", (Supplier<Object>) () -> guard);
        return new ActionContext(runId, "ai-gateway", null, work, new HashMap<>(), services, new AtomicBoolean(), List::of, null);
    }

    /** The attempt's governance record as ai_calls rows, with the caller, the alias asked for, document, process, pages and cost. */
    private void record(Caller c, Path work, Map<String, Object> conn, String alias, String documentId, String processId, Integer pages) {
        Path log = work.resolve("ai-governance.jsonl");
        if (!Files.exists(log)) return;
        try {
            List<Object> calls = new ArrayList<>();
            for (String line : Files.readAllLines(log, StandardCharsets.UTF_8)) {
                if (line.isBlank()) continue;
                Map<String, Object> call = new LinkedHashMap<>((Map<String, Object>) JsonLite.parse(line));
                call.put("caller", c.name());
                call.put("alias", alias);
                call.put("document_id", documentId);
                call.put("process_id", processId);
                call.put("pages", pages);
                call.put("cost", cost(conn, call.get("input_tokens"), call.get("output_tokens")));
                calls.add(call);
            }
            Map<String, Object> run = new HashMap<>();
            run.put("id", null);
            run.put("bot_path", c.recordedAs());
            run.put("requested_by", "service:" + c.name());
            cr.platform.recordAiCalls(run, calls);
        } catch (IOException | RuntimeException ignored) { /* the record never breaks the call */ }
    }

    /** The cost of a call from the connection's prices per 1,000 tokens; null when it has none. */
    static Double cost(Map<String, Object> conn, Object in, Object out) {
        Double pin = conn.get("price_in_per_1k") instanceof Number n ? n.doubleValue() : null, pout = conn.get("price_out_per_1k") instanceof Number n ? n.doubleValue() : null;
        if (pin == null && pout == null) return null;
        double i = in instanceof Number n ? n.doubleValue() : 0, o = out instanceof Number n ? n.doubleValue() : 0;
        return Math.round(((pin == null ? 0 : pin) * i + (pout == null ? 0 : pout) * o) / 1000.0 * 1_000_000) / 1_000_000.0;
    }

    // ===================== helpers =====================

    /** A model on this server or the customer's own network: an OpenAI-compatible connection at a local or private address. */
    static boolean local(String provider, String baseUrl) {
        if (!"openai_compatible".equals(provider) || baseUrl == null) return false;
        try {
            String h = java.net.URI.create(baseUrl.trim()).getHost();
            if (h == null) return false;
            return h.equals("localhost") || h.startsWith("127.") || h.equals("[::1]") || h.startsWith("10.") || h.startsWith("192.168.")
                    || h.matches("172\\.(1[6-9]|2\\d|3[01])\\..*") || h.endsWith(".local") || h.endsWith(".internal") || !h.contains(".");
        } catch (IllegalArgumentException e) { return false; }
    }

    /** Whether a model retires within the warning time (setting ai_model_retire_warn_days; 0 = no warning). */
    boolean retiring(String retiresOn) {
        int days = cr.platform.intSetting("ai_model_retire_warn_days");
        if (retiresOn == null || retiresOn.isBlank() || days <= 0) return false;
        try { return !LocalDate.parse(retiresOn).isAfter(LocalDate.now(ZoneOffset.UTC).plusDays(days)); } catch (RuntimeException e) { return false; }
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> messages(Object v) {
        if (!(v instanceof List<?> l) || l.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Send messages: [{role, content}]");
        if (l.size() > 200) throw new OoaException("CR.BAD_INPUT", "At most 200 messages a call");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object o : l) {
            if (!(o instanceof Map<?, ?> m)) throw new OoaException("CR.BAD_INPUT", "Each message is {role, content}");
            String role = String.valueOf(m.get("role"));
            if (!Set.of("system", "user", "assistant").contains(role)) throw new OoaException("CR.BAD_INPUT", "A message's role is system, user or assistant");
            Object content = m.get("content");
            if (content instanceof List<?> parts) {
                for (Object p : parts) {
                    if (!(p instanceof Map<?, ?> part)) throw new OoaException("CR.BAD_INPUT", "A content part is {type: text, text} or {type: image, media_type, data}");
                    String type = String.valueOf(part.get("type"));
                    if (type.equals("image") && !(part.get("data") instanceof String))
                        throw new OoaException("CR.BAD_INPUT", "An image part carries its data (base64), not an address");
                    if (!type.equals("text") && !type.equals("image")) throw new OoaException("CR.BAD_INPUT", "Content parts are text or image");
                }
            } else if (!(content instanceof String)) throw new OoaException("CR.BAD_INPUT", "A message's content is text or a list of parts");
            out.add((Map<String, Object>) m);
        }
        return out;
    }

    static List<String> concat(String first, List<String> rest) {
        List<String> out = new ArrayList<>();
        if (first != null && !first.isBlank()) out.add(first);
        for (String r : rest) if (!out.contains(r)) out.add(r);
        return out;
    }

    @SuppressWarnings("unchecked")
    static List<String> list(Object json) {
        if (!(json instanceof String s) || s.isBlank()) return List.of();
        try { Object v = JsonLite.parse(s); if (v instanceof List<?> l) { List<String> out = new ArrayList<>(); for (Object o : l) out.add(String.valueOf(o)); return out; } }
        catch (RuntimeException ignored) { }
        return List.of();
    }

    private static String text(Object v, int max) { if (v == null) return null; String s = String.valueOf(v).trim(); return s.isEmpty() ? null : s.length() > max ? s.substring(0, max) : s; }
    private static String cut(String s, int max) { return s.length() > max ? s.substring(0, max) : s; }

    private static double number(Object v, double dflt, double min, double max) {
        if (v == null) return dflt;
        double d;
        try { d = v instanceof Number n ? n.doubleValue() : Double.parseDouble(String.valueOf(v)); }
        catch (NumberFormatException e) { throw new OoaException("CR.BAD_INPUT", "A number was expected, not " + v); }
        if (d < min || d > max) throw new OoaException("CR.BAD_INPUT", v + " is outside " + min + " to " + max);
        return d;
    }
}
