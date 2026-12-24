package com.oneofficeautomation.packages;

import com.oneofficeautomation.runner.CredentialVault;
import com.oneofficeautomation.sdk.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Supplier;

/**
 * Model connections: named language-model settings (provider, model, endpoint, API key reference) that AI actions,
 * Prompt skills and AI agents use by name. They come from the "model_connections" service (One CommandCenter hands
 * them to its runners) or from model-connections.json in the workspace:
 * {"default": "gpt", "connections": [{"name": "gpt", "provider": "openai", "model": "gpt-4o-mini",
 *   "api_key_env": "OPENAI_API_KEY"} or {"api_key": {"$credential": "ai/openai/key"}}]}. Keys themselves are never stored here.
 */
final class ModelConnections {
    private ModelConnections() {}

    static final String D_CONNECTION = "Name of a Model Connection (provider, model and key managed in one place). Leave empty to set them on this action.";

    @SuppressWarnings("unchecked")
    static Map<String, Object> all(ActionContext ctx) {
        try {
            Supplier<Object> svc = ctx.service("model_connections", Supplier.class);
            if (svc != null && svc.get() instanceof Map<?, ?> m) return (Map<String, Object>) m;
        } catch (RuntimeException ignored) { /* no service: use the workspace file */ }
        Path p = ctx.workDir().resolve("model-connections.json");
        if (!Files.isRegularFile(p)) return Map.of();
        try { Object v = JsonLite.parse(Files.readString(p)); return v instanceof Map ? (Map<String, Object>) v : Map.of(); }
        catch (Exception e) { throw new ActionException("AI.BAD_CONNECTIONS", "model-connections.json is not valid JSON: " + e.getMessage(), "Fix the file, or edit connections in OneAgentStudio."); }
    }

    /**
     * The AI guardrails for this run (Manage > Policies, 1 Nov 2026), sent by One CommandCenter with the job for
     * the agent's folder: mask (personal data always masked), models (the model connections allowed; empty: any) and
     * content (off, log or block). Empty when the folder has none, or outside One CommandCenter.
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> guardrails(ActionContext ctx) {
        try {
            Supplier<Object> svc = ctx.service("ai_guardrails", Supplier.class);
            if (svc != null && svc.get() instanceof Map<?, ?> m) return (Map<String, Object>) m;
        } catch (RuntimeException ignored) { /* no service: no guardrails */ }
        return Map.of();
    }

    /** The kinds of personal data the guardrails mask (names, contacts, payment, government, network); null: every kind. */
    static Set<String> maskKinds(ActionContext ctx) {
        if (guardrails(ctx).get("mask_kinds") instanceof List<?> l && !l.isEmpty()) { Set<String> s = new LinkedHashSet<>(); for (Object o : l) s.add(String.valueOf(o)); return s; }
        return null;
    }

    /** How a model's answer is checked for harmful content: "block", "log", or null (not checked); the guardrails win over the connection. */
    static String contentCheck(ActionContext ctx, LlmClient.Config cfg) {
        Object g = guardrails(ctx).get("content");
        if ("block".equals(g) || "log".equals(g)) return (String) g;
        if ("off".equals(g)) return null;
        return "moderation".equals(option(cfg, "content_check")) ? "block" : null;
    }

    /** The named connection, or the default one when the name is "default"; null when name is empty. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> find(ActionContext ctx, String name) {
        if (name == null || name.isBlank()) return null;
        Map<String, Object> all = all(ctx);
        String wanted = "default".equals(name) && all.get("default") instanceof String d ? d : name;
        for (Object o : (List<Object>) all.getOrDefault("connections", List.of()))
            if (o instanceof Map<?, ?> c && wanted.equals(c.get("name"))) return (Map<String, Object>) c;
        throw new ActionException("AI.NO_CONNECTION", "There is no model connection named '" + name + "'", "Create it under Model connections, or pick another name.");
    }

    /** Settings for one call: the connection supplies provider, model, endpoint and key; values set on the action win. */
    static LlmClient.Config config(ActionContext ctx, String connection, String provider, String model, Object key, String base, double temp, int max, boolean mask) {
        return config(ctx, connection, provider, model, key, base, temp, max, mask, null, null);
    }

    /**
     * As above, plus the AWS settings used by aws_bedrock_sagemaker. A connection may carry them as "region" and
     * "aws_access_key_id" ({"$credential": ...}) or "aws_access_key_id_env".
     */
    static LlmClient.Config config(ActionContext ctx, String connection, String provider, String model, Object key, String base, double temp, int max, boolean mask,
                                   Object accessKeyId, String region) {
        return config(ctx, connection, provider, model, key, base, temp, max, mask, accessKeyId, region, null);
    }

    /**
     * G6: as above, plus the AWS session token of temporary credentials; a connection may carry it as
     * "aws_session_token" ({"$credential": ...}) or "aws_session_token_env".
     */
    static LlmClient.Config config(ActionContext ctx, String connection, String provider, String model, Object key, String base, double temp, int max, boolean mask,
                                   Object accessKeyId, String region, Object sessionToken) {
        // Settings > AI (item 4n): an administrator can switch AI off for every agent; then no step calls a model
        if (Boolean.TRUE.equals(guardrails(ctx).get("disabled")))
            throw new ActionException("AI.DISABLED", "AI is switched off in One CommandCenter", "Ask an administrator to switch it on (Manage > Settings > AI).");
        // I1 (command review, batch 9): a step that names no connection and sets no key, model or address of its own
        // uses the organisation's default model connection, so keys stay in Model connections, not in steps
        if ((connection == null || connection.isBlank()) && key == null && (model == null || model.isBlank()) && (base == null || base.isBlank())
                && all(ctx).get("default") instanceof String d && !d.isBlank()) connection = "default";
        Map<String, Object> c = find(ctx, connection);
        // the folder's AI guardrails: only the models allowed, and personal data always masked
        Map<String, Object> g = guardrails(ctx);
        if (g.get("models") instanceof List<?> allowed && !allowed.isEmpty()) {
            String name = c == null ? null : String.valueOf(c.get("name"));
            if (name == null || !allowed.contains(name))
                throw new ActionException("AI.MODEL_NOT_ALLOWED", (name == null ? "A model set on the action" : "The model connection '" + name + "'")
                        + " is not allowed by the AI guardrails '" + g.get("name") + "'", "Use one of these model connections: " + allowed.stream().map(String::valueOf).reduce((a, b) -> a + ", " + b).orElse("") + ".");
        }
        // 4.8 (Q14): settings typed on the action have no data region, so a folder that allows only some cannot use them
        if (c == null && !regions(g).isEmpty()) throw stop(ctx, null, REGION);
        if (Boolean.TRUE.equals(g.get("mask"))) mask = true;
        // 4.8 (Q12-Q14): retired, over its budget or outside the folder's data regions: the call moves to the fallback
        // (LlmClient.chat); without a fallback it may use it stops here, or keeps working when it is only retired (Q13)
        Move move = c == null ? null : moveFor(ctx, c);
        if (c != null) {
            provider = String.valueOf(c.getOrDefault("provider", provider));
            if (model == null || model.isBlank()) model = (String) c.get("model");
            if (base == null || base.isBlank()) base = (String) c.get("base_url");
            if ((region == null || region.isBlank()) && c.get("region") instanceof String r) region = r;
            try {
                if (key == null) key = key(ctx, c, "api_key");
                if (accessKeyId == null) accessKeyId = key(ctx, c, "aws_access_key_id");
                if (sessionToken == null) sessionToken = key(ctx, c, "aws_session_token");
            } catch (ActionException e) {
                // 4.8: a key that cannot be read (not set, not in the vault) moves the call to a fallback the run may use
                if (!FALL_BACK.contains(e.code()) || move != null && move.error() != null || next(ctx, c, firstTried(c), false) == null) throw e;
                move = new Move("cannot read its key (" + e.code() + ")", e);
            }
        }
        if (model == null || model.isBlank()) throw new ActionException("AI.NO_MODEL", "No model chosen", "Pick a Model Connection, or set provider and model on this action.");
        LlmClient.Config cfg = GenAiPackage.cfg(provider, model, key, base, temp, max, mask, accessKeyId, region).withSessionToken(sessionToken);
        if (c != null) {
            USED.put(cfg, c);
            Step st = step(ctx);
            synchronized (st) { if (move != null) st.moves.put(String.valueOf(c.get("name")), move); else st.moves.remove(String.valueOf(c.get("name"))); }
        }
        return cfg;
    }

    // ---------- 4.8 (Q12-Q14): the fallback connection, the retirement date and the folder's data regions ----------

    /** Errors after which a call moves to the connection's fallback: the provider, its key or its budget, not the request (the AI gateway's list). */
    static final Set<String> FALL_BACK = AiBridge.FALL_BACK;
    /** At most this many fallbacks after the first connection (One CommandCenter refuses longer chains when they are saved). */
    static final int FALLBACK_STEPS = AiBridge.FALLBACK_STEPS;
    static final String RETIRED = "retired", REGION = "region", BUDGET = "budget", MODEL = "model";

    /** Why a connection moves to its fallback before its first call; error: what stops the step without one (null: it keeps working). */
    record Move(String why, ActionException error) {}

    /** What one step (its ActionContext) knows: the moves decided when its settings were made, and the fallback in use per connection. */
    private static final class Step {
        final Map<String, Move> moves = new HashMap<>();
        final Map<String, LlmClient.Config> inUse = new HashMap<>();
    }
    private static final Map<ActionContext, Step> STEPS = Collections.synchronizedMap(new WeakHashMap<>());
    private static Step step(ActionContext ctx) { synchronized (STEPS) { return STEPS.computeIfAbsent(ctx, k -> new Step()); } }

    /** The data regions the folder's AI guardrails allow; empty: any. */
    static Set<String> regions(Map<String, Object> g) {
        Set<String> out = new LinkedHashSet<>();
        if (g.get("data_regions") instanceof List<?> l) for (Object o : l) if (o != null && !String.valueOf(o).isBlank()) out.add(String.valueOf(o).strip().toLowerCase(Locale.ROOT));
        return out;
    }

    /** Why a connection cannot be used as it is in this run (MODEL, REGION, BUDGET, RETIRED), or null. A connection with no data region fails a region list. */
    static String moveReason(ActionContext ctx, Map<String, Object> c) {
        Map<String, Object> g = guardrails(ctx);
        if (g.get("models") instanceof List<?> allowed && !allowed.isEmpty() && !allowed.contains(c.get("name"))) return MODEL;
        Set<String> regions = regions(g);
        if (!regions.isEmpty() && !(c.get("data_region") instanceof String r && regions.contains(r.strip().toLowerCase(Locale.ROOT)))) return REGION;
        if (c.get("blocked") instanceof String) return BUDGET;
        if (c.get("retires_on") instanceof String d) {
            try { if (!today().isBefore(java.time.LocalDate.parse(d))) return RETIRED; }
            catch (java.time.format.DateTimeParseException ignored) { /* not a date: not retired */ }
        }
        return null;
    }

    static java.time.LocalDate today() { return java.time.Instant.ofEpochMilli(clock.getAsLong()).atZone(java.time.ZoneOffset.UTC).toLocalDate(); }

    /** The reason in words, for log lines and errors. */
    static String reasonText(ActionContext ctx, Map<String, Object> c, String why) {
        Object policy = guardrails(ctx).get("name");
        return switch (why) {
            case MODEL -> "is not among the model connections the AI guardrails '" + policy + "' allow";
            case REGION -> (c == null ? "set on the action has no data region" : c.get("data_region") instanceof String r && !r.isBlank() ? "keeps data in " + r : "has no data region")
                    + ", and the AI guardrails '" + policy + "' allow only these data regions: " + String.join(", ", allowedRegions(ctx));
            case BUDGET -> "reached its budget (" + c.get("blocked") + ")";
            case RETIRED -> "retired on " + c.get("retires_on");
            default -> why;
        };
    }

    private static List<String> allowedRegions(ActionContext ctx) {
        List<String> out = new ArrayList<>();
        if (guardrails(ctx).get("data_regions") instanceof List<?> l) for (Object o : l) out.add(String.valueOf(o));
        return out;
    }

    /** The error a reason stops the step with when no fallback can take over. */
    static ActionException stop(ActionContext ctx, Map<String, Object> c, String why) {
        if (BUDGET.equals(why))
            return new ActionException("AI.BUDGET_REACHED", String.valueOf(c.get("blocked")), "An administrator raises the budget in Model connections, or the budget starts again next month.");
        return new ActionException("AI.REGION_NOT_ALLOWED", (c == null ? "A model" : "The model connection '" + c.get("name") + "'") + " " + reasonText(ctx, c, REGION),
                "Give the connection a fallback in an allowed data region, or ask an administrator to allow its data region in the folder's AI guardrails policy (Manage > Policies).");
    }

    private static Set<String> firstTried(Map<String, Object> c) { Set<String> t = new HashSet<>(); t.add(String.valueOf(c.get("name"))); return t; }

    /** The move a connection needs before its first call, or null; throws when it cannot be used and no fallback can take over. */
    private static Move moveFor(ActionContext ctx, Map<String, Object> c) {
        String why = moveReason(ctx, c);
        if (why == null || MODEL.equals(why)) return null;   // MODEL: refused above with its own error
        boolean fallback = next(ctx, c, firstTried(c), false) != null;
        if (RETIRED.equals(why)) return fallback ? new Move(reasonText(ctx, c, why), null) : null;
        ActionException stop = stop(ctx, c, why);
        if (!fallback) throw stop;
        return new Move(reasonText(ctx, c, why), stop);
    }

    /** A connection of this run by name, or null when the run may not use it (its roles) or it does not exist. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> named(ActionContext ctx, String name) {
        for (Object o : (List<Object>) all(ctx).getOrDefault("connections", List.of()))
            if (o instanceof Map<?, ?> m && name.equals(m.get("name"))) return (Map<String, Object>) m;
        return null;
    }

    /**
     * The next fallback along the chain from a connection that the run may use: its roles allow it (it is in the run's
     * list), the folder's AI guardrails allow its model connection and data region, and its budget is not used up.
     * A retired one is taken only when nothing better follows (it keeps working). tried: names already used, so the
     * chain never goes round; at most FALLBACK_STEPS after the first. say: log why a fallback is skipped.
     */
    static Map<String, Object> next(ActionContext ctx, Map<String, Object> from, Set<String> tried, boolean say) {
        Map<String, Object> at = from, retired = null;
        while (at.get("fallback") instanceof String f && !f.isBlank() && tried.size() <= FALLBACK_STEPS) {
            if (!tried.add(f)) { if (say) ctx.warn("The fallbacks of the model connection '" + from.get("name") + "' come back to '" + f + "': no more fallbacks"); break; }
            Map<String, Object> n = named(ctx, f);
            if (n == null) { if (say) ctx.warn("The fallback '" + f + "' of the model connection '" + at.get("name") + "' is not available to this run (its roles), skipped"); break; }
            String why = moveReason(ctx, n);
            if (why == null) return n;
            if (RETIRED.equals(why)) { if (retired == null) retired = n; }
            else if (say) ctx.warn("The fallback '" + f + "' " + reasonText(ctx, n, why) + ", skipped");
            at = n;
        }
        return retired;
    }

    /** Settings for a fallback: its own provider, model, address and keys; the call's temperature, length, masking and options. */
    private static LlmClient.Config configFor(ActionContext ctx, Map<String, Object> n, LlmClient.Config from) {
        String model = n.get("model") instanceof String m && !m.isBlank() ? m : null;
        if (model == null) throw new ActionException("AI.NO_MODEL", "The fallback '" + n.get("name") + "' names no model", "Choose its model in Model connections.");
        LlmClient.Config cfg = GenAiPackage.cfg(String.valueOf(n.getOrDefault("provider", "openai")), model, key(ctx, n, "api_key"), (String) n.get("base_url"),
                from.temperature(), from.maxTokens(), from.maskPii() || Boolean.TRUE.equals(guardrails(ctx).get("mask")), key(ctx, n, "aws_access_key_id"),
                n.get("region") instanceof String r && !r.isBlank() ? r : null).withSessionToken(key(ctx, n, "aws_session_token"));
        USED.put(cfg, n);
        return from.options() == null ? cfg : cfg.with(from.options());
    }

    /** Moves a call from one connection to the next fallback it may use, with a log line; the step keeps it for this connection. */
    private static LlmClient.Config moveOn(ActionContext ctx, LlmClient.Config from, String first, String why, Set<String> tried) {
        Map<String, Object> at = USED.get(from);
        while (at != null) {
            Map<String, Object> n = next(ctx, at, tried, true);
            if (n == null) return null;
            try {
                LlmClient.Config cfg = configFor(ctx, n, from);
                ctx.warn("Model connection '" + at.get("name") + "' " + why + ": using its fallback '" + n.get("name") + "'");
                Step st = step(ctx);
                synchronized (st) { st.inUse.put(first, cfg); }
                return cfg;
            } catch (ActionException e) {
                if (!FALL_BACK.contains(e.code())) throw e;
                ctx.warn("The fallback '" + n.get("name") + "' cannot be used (" + e.code() + "), skipped");
                why = "has a fallback that cannot be used";
                at = n;
            }
        }
        return null;
    }

    /**
     * One model call's way through the fallbacks (LlmClient.chat): first() gives the settings to start with (the
     * fallback already in use in this step, or the one a move needs), after() the next fallback when a call fails for a
     * reason worth retrying elsewhere, or null.
     */
    static final class Route {
        private final ActionContext ctx;
        private final LlmClient.Config cfg;
        private final String first;
        private final Set<String> tried = new HashSet<>();
        Route(ActionContext ctx, LlmClient.Config cfg) { this.ctx = ctx; this.cfg = cfg; this.first = connectionOf(cfg); }

        LlmClient.Config first() {
            if (first == null) return cfg;
            tried.add(first);
            Step st = step(ctx);
            LlmClient.Config inUse; Move move;
            synchronized (st) { inUse = st.inUse.get(first); move = st.moves.get(first); }
            if (inUse != null) { tried.add(connectionOf(inUse)); return inUse; }   // Q12: within one step, once on the fallback it stays there
            if (move == null) return cfg;
            LlmClient.Config to = moveOn(ctx, cfg, first, move.why(), tried);
            if (to != null) return to;
            if (move.error() != null) throw move.error();
            return cfg;   // Q13: retired with no fallback it may use: it keeps working
        }

        LlmClient.Config after(LlmClient.Config failed, ActionException e) {
            if (first == null || !FALL_BACK.contains(e.code())) return null;
            return moveOn(ctx, failed, first, "failed (" + e.code() + ")", tried);
        }
    }

    // ---------- call limits of a connection (A4), kept by the runner within a run ----------

    /** The connection each config came from (that very config, never an equal one), so a call can be limited and recorded under its connection. */
    private static final WeakIdentityMap<LlmClient.Config, Map<String, Object>> USED = new WeakIdentityMap<>();
    /** Calls made per run and connection, and the times of the latest calls (for calls a minute). */
    private static final Map<String, Integer> PER_RUN = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<String, Deque<Long>> RECENT = new java.util.concurrent.ConcurrentHashMap<>();
    /** The clock and the wait (tests replace them). */
    static java.util.function.LongSupplier clock = System::currentTimeMillis;
    static java.util.function.LongConsumer sleeper = ms -> { try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } };

    /** A config made from another keeps its connection. */
    static void carry(LlmClient.Config from, LlmClient.Config to) { Map<String, Object> c = USED.get(from); if (c != null) USED.put(to, c); }

    /** A text option of the connection a config came from (pii_analyzer_url, content_check), or null. */
    static String option(LlmClient.Config cfg, String name) { Map<String, Object> c = USED.get(cfg); return c != null && c.get(name) instanceof String v && !v.isBlank() ? v : null; }

    /** The connection name of a config, or null for settings typed on the action. */
    static String connectionOf(LlmClient.Config cfg) { Map<String, Object> c = USED.get(cfg); return c == null ? null : (String) c.get("name"); }

    /**
     * Before each model call: refuses the call beyond the connection's calls a run, and waits (up to a minute) when the
     * connection's calls a minute are used, so a busy agent slows down instead of failing.
     */
    static void beforeCall(ActionContext ctx, LlmClient.Config cfg) {
        Map<String, Object> c = USED.get(cfg);
        if (c == null) return;
        String name = String.valueOf(c.get("name"));
        // 4.8: chat calls moved to the fallback before this; embeddings and direct endpoint calls do not move (another model
        // gives other vectors or needs another body), so they stop with the reason; a retired connection keeps working
        Step st = step(ctx);
        Move move;
        synchronized (st) { move = st.moves.get(name); }
        if (move != null && move.error() != null) throw move.error();
        if (c.get("calls_per_run") instanceof Number n && n.intValue() > 0) {
            int made = PER_RUN.merge(ctx.runId() + "|" + name, 1, Integer::sum);
            if (made > n.intValue())
                throw new ActionException("AI.CALL_LIMIT", "This run reached the limit of " + n.intValue() + " calls through the model connection '" + name + "'",
                    "An administrator raises Calls a run in Model connections.");
        }
        if (c.get("calls_per_minute") instanceof Number n && n.intValue() > 0) {
            Deque<Long> times = RECENT.computeIfAbsent(ctx.runId() + "|" + name, k -> new ArrayDeque<>());
            synchronized (times) {
                long now = clock.getAsLong();
                while (!times.isEmpty() && times.peekFirst() <= now - 60_000) times.pollFirst();
                if (times.size() >= n.intValue()) {
                    long wait = times.peekFirst() + 60_000 - now;
                    ctx.info("Model connection '" + name + "' allows " + n.intValue() + " calls a minute: waiting " + Math.max(1, wait / 1000) + " s");
                    sleeper.accept(wait);
                    now = clock.getAsLong();
                    while (!times.isEmpty() && times.peekFirst() <= now - 60_000) times.pollFirst();
                }
                times.addLast(now);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Object key(ActionContext ctx, Map<String, Object> c, String field) {
        if (c.get(field + "_env") instanceof String env && !env.isBlank()) {
            String v = System.getenv(env);
            if (v == null || v.isBlank()) throw new ActionException("AI.NO_KEY", "The environment variable " + env + " is not set", "Set it on the runner, or point the connection at a vault credential.");
            return new SecureString(v, "env:" + env);
        }
        if (c.get(field) instanceof Map<?, ?> m && m.get("$credential") instanceof String ref) {
            CredentialVault vault = ctx.service("vault", CredentialVault.class);
            if (vault == null) throw new ActionException("AI.NO_VAULT", "No vault is available for the connection's API key", "Run the agent where a vault is available (in One CommandCenter, or with the Private workspace's vault set up).");
            return vault.getSecret(ref, null);
        }
        return null;
    }
}
