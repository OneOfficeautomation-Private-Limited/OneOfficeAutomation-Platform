package com.oneofficeautomation.packages;

import com.oneofficeautomation.sdk.ActionContext;

import java.util.*;

/**
 * The model client for toolkits in other modules (the web goal agent): one call with messages and tools, in the
 * neutral format LlmClient uses, with the same masking and governance records.
 */
public final class AiBridge {
    private AiBridge() {}

    /**
     * Errors after which a call moves to another model connection: the provider, its key or its budget, not the request.
     * The AI gateway follows a model alias's fallbacks on them, and every model call a connection's own fallback (4.8, Q12).
     */
    public static final Set<String> FALL_BACK = Set.of("AI.TIMEOUT", "AI.UNREACHABLE", "AI.SERVER_ERROR", "AI.RATE_LIMITED", "AI.AUTH_FAILED",
            "AI.FORBIDDEN", "AI.NOT_FOUND", "AI.BUDGET_REACHED", "AI.CALL_LIMIT", "AI.NO_KEY", "VAULT.NOT_FOUND");
    /** A connection's fallbacks are followed at most this many in a row (One CommandCenter refuses longer chains when saving). */
    public static final int FALLBACK_STEPS = 3;

    /** Connection settings an action passes through; values set on the action win over the named connection. */
    public record Settings(String connection, String provider, String model, Object apiKey, String baseUrl, double temperature, int maxTokens, boolean maskPii,
                           Object awsAccessKeyId, String awsRegion, int timeoutSeconds) {}

    /**
     * A text with its personal data (e-mail addresses, phone numbers, card numbers, IBANs, ID numbers, IP addresses)
     * replaced by tokens, by the same patterns the model client masks prompts with. For texts kept or sent beside model
     * calls: the log lines "Why did this fail?" sends (Phase 4.12), the snapshots kept with feedback (4.13).
     */
    public static String maskPersonalData(String text) {
        return text == null || text.isEmpty() ? text : LlmClient.mask(text, new HashMap<>(), new HashMap<>());
    }

    /** {text, tool_calls: [{id, name, args}], input_tokens, output_tokens}. */
    public static Map<String, Object> call(ActionContext ctx, Settings s, List<Map<String, Object>> messages, List<Map<String, Object>> tools, String purpose) {
        LlmClient.Config c = ModelConnections.config(ctx, s.connection(), s.provider(), s.model(), s.apiKey(), s.baseUrl(), s.temperature(), s.maxTokens(), s.maskPii(),
                s.awsAccessKeyId(), s.awsRegion()).with(LlmClient.Options.of(null, null, null, null, null, null, null, null, s.timeoutSeconds()));
        LlmClient.Reply r = LlmClient.chat(ctx, c, messages, tools, false, purpose);
        List<Object> calls = new ArrayList<>();
        for (LlmClient.ToolCall tc : r.toolCalls()) calls.add(Map.of("id", tc.id(), "name", tc.name(), "args", tc.args()));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("text", r.text());
        out.put("tool_calls", calls);
        out.put("input_tokens", r.inTokens());
        out.put("output_tokens", r.outTokens());
        return out;
    }

    /**
     * One call for the AI gateway (One CommandCenter's /api/ai/v1, 4.0): messages in the neutral format (text and image
     * parts), a JSON answer when asked, and provider options merged into the request (such as reasoning_effort for a
     * local model). Masking, call limits, the content check and the governance record work as for any AI step.
     * Returns {text, provider, model, input_tokens, output_tokens, masked: {kind: count}}.
     */
    public static Map<String, Object> chat(ActionContext ctx, Settings s, List<Map<String, Object>> messages, boolean jsonMode,
                                           Map<String, Object> providerOptions, String purpose) {
        LlmClient.Options o = LlmClient.Options.of(null, null, null, null, null, null, null, null, s.timeoutSeconds());
        if (providerOptions != null && !providerOptions.isEmpty()) o = o.plus(null, null, providerOptions, null);
        LlmClient.Config c = ModelConnections.config(ctx, s.connection(), s.provider(), s.model(), s.apiKey(), s.baseUrl(), s.temperature(), s.maxTokens(), s.maskPii(),
                s.awsAccessKeyId(), s.awsRegion()).with(o);
        LlmClient.Reply r = LlmClient.chat(ctx, c, messages, List.of(), jsonMode, purpose);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("text", r.text());
        out.put("provider", c.provider());
        out.put("model", c.model());
        out.put("input_tokens", r.inTokens());
        out.put("output_tokens", r.outTokens());
        out.put("masked", r.masked() == null ? Map.of() : r.masked());
        return out;
    }

    /** Descriptions shared with the AI toolkits, so every AI action explains its settings the same way. */
    public static final String D_PROVIDER = GenAiPackage.D_PROVIDER, D_MODEL = GenAiPackage.D_MODEL, D_KEY = GenAiPackage.D_KEY, D_BASE = GenAiPackage.D_BASE,
            D_MASK = GenAiPackage.D_MASK, D_AWS_KEY_ID = GenAiPackage.D_AWS_KEY_ID, D_AWS_REGION = GenAiPackage.D_AWS_REGION, D_CONNECTION = ModelConnections.D_CONNECTION;
}
