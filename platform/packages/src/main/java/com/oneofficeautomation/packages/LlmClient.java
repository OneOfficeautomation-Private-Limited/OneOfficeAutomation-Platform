package com.oneofficeautomation.packages;

import com.oneofficeautomation.runner.Values;
import com.oneofficeautomation.sdk.*;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Provider-neutral LLM client for the AI packages: OpenAI, Azure OpenAI, Anthropic, any OpenAI-compatible
 * endpoint (LiteLLM, vLLM, Ollama), Hugging Face (Inference Providers router or a self-hosted TGI server),
 * models hosted on Amazon SageMaker endpoints (signed with AWS Signature V4), Amazon Bedrock (Converse API, also
 * signed with Signature V4) and Google Vertex AI (Gemini models, with a service-account key or an access token).
 * A message's content is text, or a list of parts for prompts with pictures:
 * [{"type": "text", "text": ...}, {"type": "image", "media_type": "image/png", "data": base64}]. Every call masks personal data first (unless disabled), restores it in the
 * answer, and writes a governance record (who, which run, model, tokens, masking; never the prompt text) to
 * ai-governance.jsonl in the workspace.
 */
final class LlmClient {
    static final String P = "AI";

    /**
     * One call's settings. For aws_bedrock_sagemaker, model is the SageMaker endpoint name, apiKey the AWS secret access key,
     * accessKeyId the AWS access key id and region the AWS region.
     */
    record Config(String provider, String model, Object apiKey, String baseUrl, double temperature, int maxTokens, boolean maskPii,
                  Object accessKeyId, String region, Options options, Object sessionToken) {
        Config(String provider, String model, Object apiKey, String baseUrl, double temperature, int maxTokens, boolean maskPii) {
            this(provider, model, apiKey, baseUrl, temperature, maxTokens, maskPii, null, null, null, null);
        }
        Config(String provider, String model, Object apiKey, String baseUrl, double temperature, int maxTokens, boolean maskPii, Object accessKeyId, String region) {
            this(provider, model, apiKey, baseUrl, temperature, maxTokens, maskPii, accessKeyId, region, null, null);
        }
        Config(String provider, String model, Object apiKey, String baseUrl, double temperature, int maxTokens, boolean maskPii, Object accessKeyId, String region, Options options) {
            this(provider, model, apiKey, baseUrl, temperature, maxTokens, maskPii, accessKeyId, region, options, null);
        }
        /** The same settings with call options; it stays linked to its model connection (limits, masking, content check). */
        Config with(Options o) { Config c = new Config(provider, model, apiKey, baseUrl, temperature, maxTokens, maskPii, accessKeyId, region, o, sessionToken); ModelConnections.carry(this, c); return c; }
        /** G6: the same settings with an AWS session token (temporary credentials), kept linked to its model connection. */
        Config withSessionToken(Object token) {
            if (token == null) return this;
            Config c = new Config(provider, model, apiKey, baseUrl, temperature, maxTokens, maskPii, accessKeyId, region, options, token);
            ModelConnections.carry(this, c);
            return c;
        }
        Options opts() { return options == null ? Options.NONE : options; }
    }

    /**
     * Optional sampling settings; null fields are not sent, so each provider keeps its own default. topK is used by
     * Anthropic only; presence and frequency penalties, seed, user and n by OpenAI-style APIs only.
     */
    record Options(Double topP, Integer topK, List<String> stop, Double presencePenalty, Double frequencyPenalty, Integer seed, String user,
                   Integer n, Integer timeoutSeconds, Map<String, Object> logitBias, String imageDetail, Map<String, Object> providerOptions, String apiVersion) {
        static final Options NONE = new Options(null, null, null, null, null, null, null, null, null, null, null, null, null);
        static final String AZURE_API_VERSION = "2024-06-01";
        int timeout() { return timeoutSeconds == null || timeoutSeconds <= 0 ? 180 : timeoutSeconds; }
        String azureVersion() { return apiVersion == null ? AZURE_API_VERSION : apiVersion; }

        /**
         * G6: the same options plus word weights (logit bias), picture detail, provider settings merged into the request
         * and the Azure OpenAI API version; each checked here, empty values left out.
         */
        Options plus(Map<String, Object> logitBias, String imageDetail, Map<String, Object> providerOptions, String apiVersion) {
            Map<String, Object> bias = null;
            if (logitBias != null && !logitBias.isEmpty()) {
                if (logitBias.size() > 300) throw new ActionException(P + ".BAD_OPTION", "logit_bias holds at most 300 tokens", "Give at most 300 token ids in logit_bias.");
                bias = new LinkedHashMap<>();
                for (var e : logitBias.entrySet()) {
                    String k = String.valueOf(e.getKey()).strip();
                    if (!k.matches("^\\d{1,9}$")) throw new ActionException(P + ".BAD_OPTION", "logit_bias keys are token ids (whole numbers), not '" + k + "'", "Use the model's token ids as keys, for example {\"50256\": -100}.");
                    BigDecimal v;
                    try { v = Values.toNumber(e.getValue()); } catch (RuntimeException x) { v = null; }
                    if (v == null || v.compareTo(BigDecimal.valueOf(-100)) < 0 || v.compareTo(BigDecimal.valueOf(100)) > 0)
                        throw new ActionException(P + ".BAD_OPTION", "logit_bias values must be numbers from -100 to 100", "Give each token a weight from -100 (never) to 100 (always).");
                    bias.put(k, v);
                }
            }
            String detail = imageDetail == null || imageDetail.isBlank() ? null : imageDetail.strip().toLowerCase(Locale.ROOT);
            if (detail != null && !Set.of("auto", "high", "low").contains(detail)) throw new ActionException(P + ".BAD_OPTION", "image_detail is auto, high or low, not '" + imageDetail + "'", "Choose auto, high or low.");
            String version = apiVersion == null || apiVersion.isBlank() ? null : apiVersion.strip();
            if (version != null && !version.matches("^[A-Za-z0-9.-]{4,40}$")) throw new ActionException(P + ".BAD_OPTION", "'" + apiVersion + "' is not an API version", "Write the version as the provider names it, for example 2024-10-21.");
            Map<String, Object> extra = null;
            if (providerOptions != null && !providerOptions.isEmpty()) {
                for (Object v : providerOptions.values()) if (v instanceof SecureString) throw new ActionException(P + ".BAD_OPTION", "provider_options cannot hold a Credential", "Pass plain settings only; keys belong in api_key.");
                @SuppressWarnings("unchecked") Map<String, Object> copy = (Map<String, Object>) Values.toJsonable(new LinkedHashMap<>(providerOptions));
                extra = copy;
            }
            return new Options(topP, topK, stop, presencePenalty, frequencyPenalty, seed, user, n, timeoutSeconds, bias, detail, extra, version);
        }

        /** Builds options from action inputs, checking ranges; empty values mean "provider default". */
        static Options of(Double topP, Integer topK, List<Object> stop, Double presence, Double frequency, Integer seed, String user, Integer n, Integer timeout) {
            if (topP != null && (topP <= 0 || topP > 1)) throw new ActionException(P + ".BAD_OPTION", "top_p must be above 0 and at most 1", "Set top_p above 0 and at most 1.");
            if (topK != null && (topK < 1 || topK > 500)) throw new ActionException(P + ".BAD_OPTION", "top_k must be between 1 and 500", "Set top_k between 1 and 500.");
            if (presence != null && (presence < -2 || presence > 2)) throw new ActionException(P + ".BAD_OPTION", "presence_penalty must be between -2 and 2", "Set presence_penalty between -2 and 2.");
            if (frequency != null && (frequency < -2 || frequency > 2)) throw new ActionException(P + ".BAD_OPTION", "frequency_penalty must be between -2 and 2", "Set frequency_penalty between -2 and 2.");
            if (n != null && (n < 1 || n > 10)) throw new ActionException(P + ".BAD_OPTION", "number_of_responses must be between 1 and 10", "Set number_of_responses between 1 and 10.");
            if (timeout != null && (timeout < 0 || timeout > 1800)) throw new ActionException(P + ".BAD_OPTION", "timeout_seconds must be between 1 and 1800", "Set timeout_seconds between 1 and 1800.");
            List<String> s = null;
            if (stop != null && !stop.isEmpty()) {
                s = new ArrayList<>();
                for (Object o : stop) { String t = Values.text(o); if (!t.isEmpty()) s.add(t); }
                if (s.size() > 4) throw new ActionException(P + ".BAD_OPTION", "Give at most 4 stop sequences", "Give at most 4 stop sequences.");
                if (s.isEmpty()) s = null;
            }
            return new Options(topP, topK, s, presence, frequency, seed, user == null || user.isBlank() ? null : user.strip(), n == null || n == 1 ? null : n, timeout == null || timeout == 0 ? null : timeout,
                    null, null, null, null);
        }
    }

    static final String HUGGINGFACE_URL = "https://router.huggingface.co/v1";
    record ToolCall(String id, String name, Map<String, Object> args) {}
    record Reply(String text, List<ToolCall> toolCalls, int inTokens, int outTokens, Map<String, Integer> masked, List<String> choices) {
        Reply(String text, List<ToolCall> toolCalls, int inTokens, int outTokens, Map<String, Integer> masked) { this(text, toolCalls, inTokens, outTokens, masked, null); }
        /** Every answer when several were asked for; just the one answer otherwise. */
        List<String> all() { return choices != null && !choices.isEmpty() ? choices : text == null ? List.of() : List.of(text); }
    }

    // ---------- PII guard (same rules as the Python reference) ----------
    private static final Map<String, Pattern> PII = new LinkedHashMap<>();
    static {
        PII.put("EMAIL", Pattern.compile("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b"));
        PII.put("IBAN", Pattern.compile("\\b[A-Z]{2}\\d{2}[A-Z0-9]{11,30}\\b"));
        PII.put("CREDIT_CARD", Pattern.compile("(?<![\\w.-])(?:\\d{4}(?:[ -]\\d{4}){2}[ -]\\d{1,7}|\\d{4}[ -]\\d{6}[ -]\\d{4,5}|\\d{13,19})(?![\\w-])(?!\\.\\d)"));
        PII.put("US_SSN", Pattern.compile("\\b\\d{3}-\\d{2}-\\d{4}\\b"));
        PII.put("IP_ADDRESS", Pattern.compile("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b"));
        PII.put("PHONE", Pattern.compile("(?<!\\w)(?<!\\d[ .-])\\+?\\d{1,3}[ .-]?\\(?\\d{2,4}\\)?[ .-]?\\d{3,4}[ .-]?\\d{3,4}(?!\\w)(?![ .-]?\\d)"));
    }

    static boolean luhn(String digits) {
        int sum = 0; boolean alt = false;
        for (int i = digits.length() - 1; i >= 0; i--) { int n = digits.charAt(i) - '0'; if (alt) { n *= 2; if (n > 9) n -= 9; } sum += n; alt = !alt; }
        return sum % 10 == 0;
    }

    static String token(String entity, String value) {
        try { return "<" + entity + "_" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(("ooa" + value).getBytes(StandardCharsets.UTF_8))).substring(0, 6) + ">"; }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    /** The kinds of personal data an AI guardrails policy can choose to mask, and the patterns of each (names: the analyzer). */
    static final Map<String, List<String>> MASK_KINDS = new LinkedHashMap<>();
    static {
        MASK_KINDS.put("names", List.of());   // names, places and the like: what a Presidio analyzer finds
        MASK_KINDS.put("contacts", List.of("EMAIL", "PHONE"));
        MASK_KINDS.put("payment", List.of("CREDIT_CARD", "IBAN"));
        MASK_KINDS.put("government", List.of("US_SSN"));
        MASK_KINDS.put("network", List.of("IP_ADDRESS"));
    }

    /** Masks text in place; fills mapping (token → original) and counts. */
    static String mask(String text, Map<String, String> mapping, Map<String, Integer> counts) { return mask(text, mapping, counts, null); }

    /** Masks only the patterns of these kinds (null: every kind). */
    static String mask(String text, Map<String, String> mapping, Map<String, Integer> counts, Set<String> kinds) {
        Set<String> only = null;
        if (kinds != null) { only = new HashSet<>(); for (String k : kinds) only.addAll(MASK_KINDS.getOrDefault(k, List.of())); }
        String out = text;
        for (var e : PII.entrySet()) {
            if (only != null && !only.contains(e.getKey())) continue;
            Matcher m = e.getValue().matcher(out);
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                String v = m.group();
                if (e.getKey().equals("CREDIT_CARD")) { String d = v.replaceAll("\\D", ""); if (d.length() < 13 || d.length() > 19 || !luhn(d)) { m.appendReplacement(sb, Matcher.quoteReplacement(v)); continue; } }
                String t = token(e.getKey(), v);
                mapping.put(t, v);
                counts.merge(e.getKey(), 1, Integer::sum);
                m.appendReplacement(sb, Matcher.quoteReplacement(t));
            }
            m.appendTail(sb);
            out = sb.toString();
        }
        return out;
    }

    /**
     * Masks what a Microsoft Presidio analyzer finds (names, places, IDs in many languages) besides the built-in patterns
     * (A3): POST {analyzer}/analyze, each span replaced by the same kind of token, restored in the answer. Without an
     * analyzer the text is returned as it is. The analyzer runs inside the company, so the text does not leave it.
     */
    static String presidio(ActionContext ctx, String analyzer, String text, Map<String, String> mapping, Map<String, Integer> counts) {
        if (analyzer == null || analyzer.isBlank() || text == null || text.isBlank()) return text;
        Object found = HttpJson.req(P, "POST", analyzer.replaceAll("/+$", "") + "/analyze").json(Map.of("text", text, "language", "en")).timeout(30).send(ctx).json();
        if (!(found instanceof List<?> spans) || spans.isEmpty()) return text;
        List<Map<?, ?>> sorted = new ArrayList<>();
        for (Object o : spans) if (o instanceof Map<?, ?> m && m.get("start") instanceof Number && m.get("end") instanceof Number) sorted.add(m);
        sorted.sort((a, b) -> Integer.compare(((Number) b.get("start")).intValue(), ((Number) a.get("start")).intValue()));
        StringBuilder sb = new StringBuilder(text);
        int lastStart = Integer.MAX_VALUE;
        for (Map<?, ?> m : sorted) {
            int st = ((Number) m.get("start")).intValue(), en = ((Number) m.get("end")).intValue();
            if (st < 0 || en > text.length() || st >= en || en > lastStart) continue;   // overlapping spans: the later one wins
            String value = text.substring(st, en);
            if (value.startsWith("<") && value.endsWith(">")) continue;   // already a token
            String kind = String.valueOf(m.get("entity_type")).replaceAll("[^A-Z_]", "");
            String t = token(kind.isEmpty() ? "PII" : kind, value);
            mapping.put(t, value);
            counts.merge(kind.isEmpty() ? "PII" : kind, 1, Integer::sum);
            sb.replace(st, en, t);
            lastStart = st;
        }
        return sb.toString();
    }

    /** The provider's moderation check on an answer (OpenAI and OpenAI-compatible endpoints); a flagged answer fails the step. */
    @SuppressWarnings("unchecked")
    static void moderate(ActionContext ctx, Config cfg, String provider, String text) { moderate(ctx, cfg, provider, text, true); }

    /** The content check of an answer; with block a flagged answer fails the step, otherwise it is only logged (AI guardrails' Log only). */
    static void moderate(ActionContext ctx, Config cfg, String provider, String text, boolean block) {
        if (!List.of("openai", "openai_compatible", "azure_openai").contains(provider)) {
            if (!block) { ctx.warn("The content check is set to log only, but " + provider + " has no moderation service: the answer was not checked."); return; }
            throw new ActionException(P + ".NO_MODERATION", "The content check uses an OpenAI-style moderation endpoint; " + provider + " has none", "Turn the content check off for this connection.");
        }
        String base = cfg.baseUrl() == null || cfg.baseUrl().isBlank() ? "https://api.openai.com/v1" : cfg.baseUrl().replaceAll("/+$", "");
        HttpJson.Req req = provider.equals("azure_openai") ? HttpJson.req(P, "POST", base + "/openai/moderations?api-version=2024-06-01") : HttpJson.req(P, "POST", base + "/moderations");
        if (cfg.apiKey() instanceof SecureString k) { if (provider.equals("azure_openai")) req.header("api-key", k.reveal()); else req.bearer(k); }
        Map<String, Object> r = req.json(Map.of("input", text)).timeout(30).send(ctx).map();
        if (r.get("results") instanceof List<?> l && !l.isEmpty() && l.get(0) instanceof Map<?, ?> first && Boolean.TRUE.equals(first.get("flagged"))) {
            List<String> why = new ArrayList<>();
            if (first.get("categories") instanceof Map<?, ?> cats) for (var e : cats.entrySet()) if (Boolean.TRUE.equals(e.getValue())) why.add(String.valueOf(e.getKey()));
            ctx.warn("The model's answer was flagged by the content check: " + why);
            if (!block) return;
            throw new ActionException("AI.CONTENT_FLAGGED", "The model's answer was flagged by the content check" + (why.isEmpty() ? "" : ": " + String.join(", ", why)),
                "Rephrase the prompt, or have a person review this case.");
        }
    }

    static String unmask(String text, Map<String, String> mapping) {
        if (text == null) return null;
        String out = text;
        for (var e : mapping.entrySet()) out = out.replace(e.getKey(), e.getValue());
        return out;
    }

    @SuppressWarnings("unchecked")
    static Object unmaskDeep(Object v, Map<String, String> mapping) {
        if (v instanceof String s) return unmask(s, mapping);
        if (v instanceof Map<?, ?> m) { Map<String, Object> o = new LinkedHashMap<>(); m.forEach((k, x) -> o.put(String.valueOf(k), unmaskDeep(x, mapping))); return o; }
        if (v instanceof List<?> l) { List<Object> o = new ArrayList<>(); for (Object x : l) o.add(unmaskDeep(x, mapping)); return o; }
        return v;
    }

    // ---------- chat ----------
    /**
     * messages: [{role: system|user|assistant|tool, content, tool_calls?, tool_call_id?, name?}] (neutral format).
     * tools: [{name, description, input_schema}].
     * 4.8 (Q12-Q14): a connection past its retirement date, over its budget or outside the folder's data regions starts
     * on its fallback, and a call that fails for a reason worth retrying elsewhere (AiBridge.FALL_BACK) is made again on
     * the next fallback; each switch is a log line, the governance record names the connection that answered, and the
     * rest of the step stays on the fallback.
     */
    static Reply chat(ActionContext ctx, Config cfg, List<Map<String, Object>> messages, List<Map<String, Object>> tools, boolean jsonMode, String purpose) {
        ModelConnections.Route route = new ModelConnections.Route(ctx, cfg);
        Config use;
        try { use = route.first(); }
        catch (ActionException e) { governFailure(ctx, cfg, purpose, 1, e, 0, null); throw e; }   // monitor review AG7: a blocked call is recorded too
        int attempt = 1;
        while (true) {
            try { return chatOnce(ctx, use, messages, tools, jsonMode, purpose, attempt); }
            catch (ActionException e) {
                Config next = route.after(use, e);
                if (next == null) throw e;
                use = next;
                attempt++;
            }
        }
    }

    /** Monitor review AG7: codes that mean a guardrail, limit or budget stopped the call (the rest are failures). */
    static final Set<String> BLOCKED = Set.of("AI.BUDGET_REACHED", "AI.CALL_LIMIT", "AI.CONTENT_FLAGGED", "AI.TOXIC_PROMPT", "AI.TOXIC_ANSWER", "AI.REGION_NOT_ALLOWED",
            "AI.MODEL_NOT_ALLOWED", "AI.DISABLED");

    /** One call through one connection; a call that fails or is stopped is recorded (outcome, error code, attempt) and the error passed on. */
    private static Reply chatOnce(ActionContext ctx, Config cfg, List<Map<String, Object>> messages, List<Map<String, Object>> tools, boolean jsonMode, String purpose, int attempt) {
        long t0 = System.currentTimeMillis();
        Reply[] raw = new Reply[1];
        try { return chatOnce(ctx, cfg, messages, tools, jsonMode, purpose, attempt, raw); }
        catch (ActionException e) { governFailure(ctx, cfg, purpose, attempt, e, System.currentTimeMillis() - t0, raw[0]); throw e; }
    }

    @SuppressWarnings("unchecked")
    private static Reply chatOnce(ActionContext ctx, Config cfg, List<Map<String, Object>> messages, List<Map<String, Object>> tools, boolean jsonMode, String purpose, int attempt, Reply[] raw) {
        ModelConnections.beforeCall(ctx, cfg);
        Toxicity.Setting toxic = Toxicity.policy(ctx);
        if (toxic != null) for (int i = messages.size() - 1; i >= 0; i--)  // the latest prompt, before it reaches the model
            if ("user".equals(messages.get(i).get("role"))) { Toxicity.check(ctx, toxic, String.valueOf(messages.get(i).get("content")), "prompt", "AI.TOXIC_PROMPT", false); break; }
        Map<String, String> mapping = new LinkedHashMap<>();
        Map<String, Integer> counts = new LinkedHashMap<>();
        Set<String> kinds = ModelConnections.maskKinds(ctx);   // the guardrails' chosen kinds; null: all
        String analyzer = kinds != null && !kinds.contains("names") ? null : ModelConnections.option(cfg, "pii_analyzer_url");
        List<Map<String, Object>> msgs = new ArrayList<>();
        for (Map<String, Object> m : messages) {
            Map<String, Object> c = new LinkedHashMap<>(m);
            if (cfg.maskPii() && !"system".equals(m.get("role")) && m.get("content") instanceof String s) c.put("content", presidio(ctx, analyzer, mask(s, mapping, counts, kinds), mapping, counts));
            if (cfg.maskPii() && m.get("content") instanceof List<?> parts) {
                List<Object> masked = new ArrayList<>();
                for (Object p : parts) {
                    Map<String, Object> part = new LinkedHashMap<>((Map<String, Object>) p);
                    if ("text".equals(part.get("type")) && part.get("text") instanceof String s) part.put("text", presidio(ctx, analyzer, mask(s, mapping, counts, kinds), mapping, counts));
                    masked.add(part);
                }
                c.put("content", masked);
            }
            if (cfg.maskPii() && m.get("tool_calls") instanceof List<?> tcs) {
                List<Object> masked = new ArrayList<>();
                for (Object t : tcs) {
                    Map<String, Object> tc = new LinkedHashMap<>((Map<String, Object>) t);
                    tc.put("args", JsonLite.parse(mask(JsonLite.write(tc.get("args")), mapping, counts, kinds)));
                    masked.add(tc);
                }
                c.put("tool_calls", masked);
            }
            msgs.add(c);
        }
        String provider = cfg.provider() == null ? "openai" : cfg.provider();
        long t0 = System.currentTimeMillis();
        Reply r = switch (provider) {
            case "anthropic" -> anthropic(ctx, cfg, msgs, tools, jsonMode);
            case "aws_bedrock_sagemaker" -> sagemaker(ctx, cfg, msgs, tools, jsonMode);
            case "aws_bedrock" -> bedrock(ctx, cfg, msgs, tools, jsonMode);
            case "google_vertex" -> vertex(ctx, cfg, msgs, tools, jsonMode);
            default -> openai(ctx, cfg, provider, msgs, tools, jsonMode);
        };
        raw[0] = new Reply(null, List.of(), r.inTokens(), r.outTokens(), counts);
        List<ToolCall> calls = new ArrayList<>();
        for (ToolCall tc : r.toolCalls()) calls.add(new ToolCall(tc.id(), tc.name(), (Map<String, Object>) unmaskDeep(tc.args(), mapping)));
        List<String> choices = null;
        if (r.choices() != null) { choices = new ArrayList<>(); for (String c : r.choices()) choices.add(unmask(c, mapping)); }
        Reply out = new Reply(unmask(r.text(), mapping), calls, r.inTokens(), r.outTokens(), counts, choices);
        // the connection's content check: the answer goes to the provider's moderation endpoint before anyone uses it
        String check = ModelConnections.contentCheck(ctx, cfg);
        if (check != null && out.text() != null && !out.text().isBlank()) moderate(ctx, cfg, provider, out.text(), check.equals("block"));
        // the AI guardrails policy's toxicity check, for every provider
        Toxicity.check(ctx, Toxicity.policy(ctx), out.text(), "model's answer", "AI.TOXIC_ANSWER", false);
        govern(ctx, cfg, provider, purpose, out, System.currentTimeMillis() - t0, msgs, r.text(), attempt);
        return out;
    }

    /** Monitor review AG7: the record of a call that failed or was stopped: no content, the tokens when the model had answered. */
    static void governFailure(ActionContext ctx, Config cfg, String purpose, int attempt, ActionException e, long ms, Reply answered) {
        try {
            Map<String, Object> rec = new LinkedHashMap<>();
            rec.put("ts", Instant.now().toString());
            rec.put("run_id", ctx.runId());
            rec.put("step_id", ctx.stepId());
            rec.put("purpose", purpose);
            rec.put("provider", cfg.provider() == null ? "openai" : cfg.provider());
            rec.put("model", cfg.model());
            String connection = ModelConnections.connectionOf(cfg);
            if (connection != null) rec.put("connection", connection);
            rec.put("input_tokens", answered == null ? 0 : answered.inTokens());
            rec.put("output_tokens", answered == null ? 0 : answered.outTokens());
            rec.put("latency_ms", ms);
            if (answered != null && !answered.masked().isEmpty()) rec.put("masked", answered.masked());
            rec.put("outcome", BLOCKED.contains(e.code()) || e.code().startsWith("POLICY.") ? "blocked" : "failed");
            rec.put("error_code", e.code());
            rec.put("attempt", attempt);
            Files.writeString(ctx.workDir().resolve("ai-governance.jsonl"), JsonLite.write(rec) + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception ignored) { /* governance logging must never break a run */ }
    }

    static void govern(ActionContext ctx, Config cfg, String provider, String purpose, Reply r, long ms, List<Map<String, Object>> sent) {
        govern(ctx, cfg, provider, purpose, r, ms, sent, null);
    }

    /**
     * The call's governance record. Only what was asked of which model and what it cost, plus a hash of the prompt; the
     * prompt and the answer themselves only when an administrator turned on full AI logging (Settings, item 4n), and then
     * as the provider saw them: with personal data masked.
     */
    static void govern(ActionContext ctx, Config cfg, String provider, String purpose, Reply r, long ms, List<Map<String, Object>> sent, String maskedAnswer) {
        govern(ctx, cfg, provider, purpose, r, ms, sent, maskedAnswer, 1);
    }

    static void govern(ActionContext ctx, Config cfg, String provider, String purpose, Reply r, long ms, List<Map<String, Object>> sent, String maskedAnswer, int attempt) {
        try {
            Map<String, Object> rec = new LinkedHashMap<>();
            rec.put("ts", Instant.now().toString());
            rec.put("run_id", ctx.runId());
            rec.put("step_id", ctx.stepId());
            rec.put("purpose", purpose);
            rec.put("provider", provider);
            rec.put("model", cfg.model());
            String connection = ModelConnections.connectionOf(cfg);
            if (connection != null) rec.put("connection", connection);
            rec.put("input_tokens", r.inTokens());
            rec.put("output_tokens", r.outTokens());
            rec.put("latency_ms", ms);
            rec.put("masked", r.masked());
            rec.put("tool_calls", r.toolCalls().stream().map(ToolCall::name).toList());
            rec.put("outcome", "success");
            rec.put("attempt", attempt);
            rec.put("prompt_sha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JsonLite.canonical(sent).getBytes(StandardCharsets.UTF_8))));
            if (Boolean.TRUE.equals(ModelConnections.guardrails(ctx).get("log_content"))) {
                String p = JsonLite.write(sent);
                Map<String, Object> content = new LinkedHashMap<>();
                content.put("prompt", p.length() > 50_000 ? p.substring(0, 50_000) : p);
                if (maskedAnswer != null) content.put("answer", maskedAnswer.length() > 50_000 ? maskedAnswer.substring(0, 50_000) : maskedAnswer);
                rec.put("content", content);
            }
            Files.writeString(ctx.workDir().resolve("ai-governance.jsonl"), JsonLite.write(rec) + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception ignored) { /* governance logging must never break a run */ }
        ctx.info("AI call: " + provider + "/" + cfg.model() + ", " + r.inTokens() + "+" + r.outTokens() + " tokens" + (r.masked().isEmpty() ? "" : ", masked " + r.masked()));
    }

    private static int num(Object v) { return v instanceof BigDecimal d ? d.intValue() : 0; }

    /** Chat-completions request body (OpenAI format, also used by Hugging Face TGI and SageMaker's messages API). */
    @SuppressWarnings("unchecked")
    static Map<String, Object> openAiBody(Config cfg, String model, List<Map<String, Object>> msgs, List<Map<String, Object>> tools, boolean json) {
        List<Object> out = new ArrayList<>();
        for (Map<String, Object> m : msgs) {
            Map<String, Object> o = new LinkedHashMap<>();
            String role = String.valueOf(m.get("role"));
            o.put("role", role);
            if (role.equals("tool")) { o.put("tool_call_id", m.get("tool_call_id")); o.put("content", m.get("content")); }
            else {
                o.put("content", openAiContent(m.get("content"), cfg.opts().imageDetail()));
                if (m.get("tool_calls") instanceof List<?> tcs && !tcs.isEmpty()) {
                    List<Object> l = new ArrayList<>();
                    for (Object t : tcs) { Map<String, Object> tc = (Map<String, Object>) t;
                        l.add(Map.of("id", tc.get("id"), "type", "function", "function", Map.of("name", tc.get("name"), "arguments", JsonLite.write(tc.get("args"))))); }
                    o.put("tool_calls", l);
                }
            }
            out.add(o);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        if (model != null) body.put("model", model);
        body.put("messages", out);
        body.put("temperature", BigDecimal.valueOf(cfg.temperature()));
        body.put("max_tokens", cfg.maxTokens());
        Options o = cfg.opts();
        if (o.topP() != null) body.put("top_p", BigDecimal.valueOf(o.topP()));
        if (o.stop() != null) body.put("stop", o.stop());
        if (o.presencePenalty() != null) body.put("presence_penalty", BigDecimal.valueOf(o.presencePenalty()));
        if (o.frequencyPenalty() != null) body.put("frequency_penalty", BigDecimal.valueOf(o.frequencyPenalty()));
        if (o.seed() != null) body.put("seed", o.seed());
        if (o.user() != null) body.put("user", o.user());
        if (o.n() != null) body.put("n", o.n());
        if (o.logitBias() != null) body.put("logit_bias", o.logitBias());
        if (tools != null && !tools.isEmpty()) {
            List<Object> l = new ArrayList<>();
            for (Map<String, Object> t : tools) l.add(Map.of("type", "function", "function", Map.of("name", t.get("name"), "description", t.get("description"), "parameters", t.get("input_schema"))));
            body.put("tools", l);
        } else if (json) body.put("response_format", Map.of("type", "json_object"));
        return mergeProviderOptions(body, o);
    }

    /**
     * G6: provider_options merged into a request body; a dictionary merges into the dictionary of the same name (so
     * {"generationConfig": {"candidateCount": 2}} adds to Gemini's settings), anything else replaces the value.
     */
    static Map<String, Object> mergeProviderOptions(Map<String, Object> body, Options o) {
        if (o.providerOptions() != null) deepMerge(body, o.providerOptions());
        return body;
    }

    @SuppressWarnings("unchecked")
    private static void deepMerge(Map<String, Object> into, Map<String, Object> from) {
        for (var e : from.entrySet()) {
            Object have = into.get(e.getKey());
            if (have instanceof Map<?, ?> h && e.getValue() instanceof Map<?, ?> v) {
                Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) h);
                deepMerge(copy, (Map<String, Object>) v);
                into.put(e.getKey(), copy);
            } else into.put(e.getKey(), e.getValue());
        }
    }

    private static Reply openai(ActionContext ctx, Config cfg, String provider, List<Map<String, Object>> msgs, List<Map<String, Object>> tools, boolean json) {
        Map<String, Object> body = openAiBody(cfg, provider.equals("azure_openai") ? null : cfg.model(), msgs, tools, json);
        String url;
        HttpJson.Req req;
        if (provider.equals("azure_openai")) {
            if (cfg.baseUrl() == null || cfg.baseUrl().isBlank()) throw new ActionException(P + ".NO_ENDPOINT", "Azure OpenAI needs base_url (your resource endpoint)", "Example: https://myresource.openai.azure.com");
            url = cfg.baseUrl().replaceAll("/+$", "") + "/openai/deployments/" + HttpJson.enc(cfg.model()) + "/chat/completions?api-version=" + HttpJson.enc(cfg.opts().azureVersion());
            if (!(cfg.apiKey() instanceof SecureString k)) throw new ActionException(P + ".NO_KEY", "An API key from the vault is required", "Choose the API key's credential in the step's connection (Manage > Credentials holds it).");
            req = HttpJson.req(P, "POST", url).header("api-key", k.reveal());
        } else {
            String dflt = provider.equals("huggingface") ? HUGGINGFACE_URL : "https://api.openai.com/v1";
            String base = cfg.baseUrl() == null || cfg.baseUrl().isBlank() ? dflt : cfg.baseUrl().replaceAll("/+$", "");
            req = HttpJson.req(P, "POST", base + "/chat/completions");
            if (cfg.apiKey() instanceof SecureString) req.bearer(cfg.apiKey());
            else if (provider.equals("openai")) throw new ActionException(P + ".NO_KEY", "An API key from the vault is required", "Map api_key to a Credential variable.");
            else if (provider.equals("huggingface") && (cfg.baseUrl() == null || cfg.baseUrl().isBlank()))
                throw new ActionException(P + ".NO_KEY", "A Hugging Face access token from the vault is required", "Map api_key to a Credential holding your hf_... token.");
        }
        return openAiReply(req.json(body).timeout(cfg.opts().timeout()).send(ctx).map());
    }

    @SuppressWarnings("unchecked")
    static Reply openAiReply(Map<String, Object> r) {
        List<?> all = (List<?>) r.getOrDefault("choices", List.of(Map.of()));
        Map<String, Object> msg = (Map<String, Object>) ((Map<String, Object>) all.get(0)).getOrDefault("message", Map.of());
        List<String> choices = null;
        if (all.size() > 1) {
            choices = new ArrayList<>();
            for (Object c : all) if (c instanceof Map<?, ?> cm && cm.get("message") instanceof Map<?, ?> mm && mm.get("content") instanceof String s) choices.add(s);
        }
        List<ToolCall> calls = new ArrayList<>();
        if (msg.get("tool_calls") instanceof List<?> tcs) for (Object t : tcs) {
            Map<String, Object> tc = (Map<String, Object>) t, fn = (Map<String, Object>) tc.get("function");
            Object args;
            try { args = JsonLite.parse(String.valueOf(fn.getOrDefault("arguments", "{}"))); } catch (IllegalArgumentException e) { args = Map.of(); }
            calls.add(new ToolCall(String.valueOf(tc.get("id")), String.valueOf(fn.get("name")), args instanceof Map ? (Map<String, Object>) args : Map.of()));
        }
        Map<String, Object> u = r.get("usage") instanceof Map ? (Map<String, Object>) r.get("usage") : Map.of();
        return new Reply((String) msg.get("content"), calls, num(u.get("prompt_tokens")), num(u.get("completion_tokens")), Map.of(), choices);
    }

    /**
     * A model on an Amazon SageMaker real-time endpoint (for example a Hugging Face TGI or LMI container), called through
     * InvokeEndpoint with the messages API body and signed with AWS Signature V4. Answers in chat-completions form, or the
     * older [{"generated_text": ...}] form, are both understood.
     */
    @SuppressWarnings("unchecked")
    private static Reply sagemaker(ActionContext ctx, Config cfg, List<Map<String, Object>> msgs, List<Map<String, Object>> tools, boolean json) {
        String[] keys = awsKeys(cfg);
        String region = awsRegion(cfg);
        if (!region.matches("^[a-z0-9-]{4,30}$")) throw new ActionException(P + ".BAD_REGION", "'" + region + "' is not an AWS region name", "For example eu-west-1.");
        String base = cfg.baseUrl() == null || cfg.baseUrl().isBlank() ? "https://runtime.sagemaker." + region + ".amazonaws.com" : cfg.baseUrl().replaceAll("/+$", "");
        String url = base + "/endpoints/" + HttpJson.enc(cfg.model()) + "/invocations";
        byte[] payload = JsonLite.write(Values.toJsonable(openAiBody(cfg, null, msgs, tools, json))).getBytes(StandardCharsets.UTF_8);
        java.net.URI uri;
        try { uri = java.net.URI.create(url); }
        catch (IllegalArgumentException e) { throw new ActionException(P + ".BAD_URL", "Invalid SageMaker URL: " + url, "Check the region, endpoint name and base_url."); }
        Map<String, String> signed = new LinkedHashMap<>();
        signed.put("content-type", "application/json");
        signed.put("accept", "application/json");
        HttpJson.Req req = HttpJson.req(P, "POST", url).bytes(payload, "application/json").header("Accept", "application/json");
        awsSign(req, uri, signed, payload, cfg, keys, region, "sagemaker");
        Object j = req.timeout(cfg.opts().timeout()).send(ctx).json();
        if (j instanceof Map<?, ?> m && m.get("choices") instanceof List) return openAiReply((Map<String, Object>) m);
        Object first = j instanceof List<?> l && !l.isEmpty() ? l.get(0) : j;
        if (first instanceof Map<?, ?> m && m.get("generated_text") != null) return new Reply(String.valueOf(m.get("generated_text")), List.of(), 0, 0, Map.of());
        throw new ActionException(P + ".BAD_RESPONSE", "The SageMaker endpoint answered in a format this client does not understand",
                "Use a container with the messages API (TGI 1.4+ or LMI), or one that returns generated_text.");
    }

    /** [access key id, secret key]. The secret may also hold "ACCESS_KEY_ID:SECRET" when no separate access key id is given. */
    static String[] awsKeys(Config cfg) {
        if (!(cfg.apiKey() instanceof SecureString secret))
            throw new ActionException(P + ".NO_KEY", "The AWS secret access key from the vault is required", "Map api_key to a Credential holding the secret access key.");
        String s = secret.reveal();
        if (cfg.accessKeyId() instanceof SecureString id) return new String[]{id.reveal().strip(), s.strip()};
        int i = s.indexOf(':');
        if (i > 0) return new String[]{s.substring(0, i).strip(), s.substring(i + 1).strip()};
        throw new ActionException(P + ".NO_ACCESS_KEY", "The AWS access key id from the vault is required",
                "Map aws_access_key_id to a Credential, or store the key as ACCESS_KEY_ID:SECRET in one Credential.");
    }

    /** G6: the AWS session token of temporary credentials (from the vault), or null when the keys are long-lived. */
    static String awsSessionToken(Config cfg) {
        if (cfg.sessionToken() == null) return null;
        if (!(cfg.sessionToken() instanceof SecureString t))
            throw new ActionException(P + ".NO_KEY", "The AWS session token must come from the vault", "Map aws_session_token to a Credential holding the session token.");
        String s = t.reveal().strip();
        return s.isEmpty() ? null : s;
    }

    /**
     * Signs a request with Signature V4 and adds the headers; with temporary credentials the session token is sent as
     * X-Amz-Security-Token and is part of the signature (G6).
     */
    static void awsSign(HttpJson.Req req, java.net.URI uri, Map<String, String> signed, byte[] payload, Config cfg, String[] keys, String region, String service) {
        String token = awsSessionToken(cfg);
        if (token != null) { signed.put("x-amz-security-token", token); req.header("X-Amz-Security-Token", token); }
        AwsSigV4.sign("POST", uri, signed, payload, keys[0], keys[1], region, service, Instant.now()).forEach(req::header);
    }

    /** Region from the action, else from a runtime.sagemaker.REGION or bedrock-runtime.REGION base_url, else the AWS_REGION variable. */
    static String awsRegion(Config cfg) {
        if (cfg.region() != null && !cfg.region().isBlank()) return cfg.region().strip();
        if (cfg.baseUrl() != null) {
            Matcher m = Pattern.compile("(?:runtime\\.sagemaker|bedrock-runtime)\\.([a-z0-9-]+)\\.amazonaws\\.com").matcher(cfg.baseUrl());
            if (m.find()) return m.group(1);
        }
        String env = System.getenv("AWS_REGION");
        if (env != null && !env.isBlank()) return env.strip();
        throw new ActionException(P + ".NO_REGION", "The AWS region is required", "Set aws_region, for example eu-west-1.");
    }

    @SuppressWarnings("unchecked")
    private static Reply anthropic(ActionContext ctx, Config cfg, List<Map<String, Object>> msgs, List<Map<String, Object>> tools, boolean json) {
        StringBuilder system = new StringBuilder();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> m : msgs) {
            String role = String.valueOf(m.get("role"));
            if (role.equals("system")) { system.append(textOf(m.get("content"))).append("\n\n"); continue; }
            if (role.equals("tool")) {
                Map<String, Object> block = Map.of("type", "tool_result", "tool_use_id", m.get("tool_call_id"), "content", String.valueOf(m.get("content")));
                Map<String, Object> last = out.isEmpty() ? null : out.get(out.size() - 1);
                if (last != null && "user".equals(last.get("role")) && last.get("content") instanceof List<?> l && !l.isEmpty() && ((Map<String, Object>) l.get(0)).get("type").equals("tool_result"))
                    ((List<Object>) l).add(block);
                else out.add(new LinkedHashMap<>(Map.of("role", "user", "content", new ArrayList<>(List.of(block)))));
            } else if (role.equals("assistant")) {
                List<Object> blocks = new ArrayList<>();
                if (m.get("content") instanceof String s && !s.isEmpty()) blocks.add(Map.of("type", "text", "text", s));
                if (m.get("tool_calls") instanceof List<?> tcs) for (Object t : tcs) { Map<String, Object> tc = (Map<String, Object>) t;
                    blocks.add(Map.of("type", "tool_use", "id", tc.get("id"), "name", tc.get("name"), "input", tc.get("args"))); }
                out.add(Map.of("role", "assistant", "content", blocks));
            } else out.add(Map.of("role", "user", "content", anthropicContent(m.get("content"))));
        }
        if (json && (tools == null || tools.isEmpty())) system.append("Respond with a single JSON object only, no other text.");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", cfg.model());
        body.put("max_tokens", cfg.maxTokens());
        // no temperature, top_p or top_k: current Claude models refuse them (HTTP 400 "temperature is deprecated")
        if (system.length() > 0) body.put("system", system.toString().strip());
        body.put("messages", out);
        if (tools != null && !tools.isEmpty()) body.put("tools", tools);
        Options opt = cfg.opts();
        if (opt.topP() != null || opt.topK() != null) ctx.warn("top_p and top_k are not sent to Anthropic: current Claude models do not take them");
        if (opt.stop() != null) body.put("stop_sequences", opt.stop());
        mergeProviderOptions(body, opt);
        if (!(cfg.apiKey() instanceof SecureString k)) throw new ActionException(P + ".NO_KEY", "An API key from the vault is required", "Map api_key to a Credential variable.");
        String base = cfg.baseUrl() == null || cfg.baseUrl().isBlank() ? "https://api.anthropic.com" : cfg.baseUrl().replaceAll("/+$", "");
        Map<String, Object> r = HttpJson.req(P, "POST", base + "/v1/messages").header("x-api-key", k.reveal()).header("anthropic-version", "2023-06-01")
                .json(body).timeout(opt.timeout()).send(ctx).map();
        StringBuilder text = new StringBuilder();
        List<ToolCall> calls = new ArrayList<>();
        for (Object o : (List<?>) r.getOrDefault("content", List.of())) {
            Map<String, Object> b = (Map<String, Object>) o;
            if ("text".equals(b.get("type"))) text.append(b.get("text"));
            if ("tool_use".equals(b.get("type"))) calls.add(new ToolCall(String.valueOf(b.get("id")), String.valueOf(b.get("name")), b.get("input") instanceof Map ? (Map<String, Object>) b.get("input") : Map.of()));
        }
        Map<String, Object> u = r.get("usage") instanceof Map ? (Map<String, Object>) r.get("usage") : Map.of();
        return new Reply(text.length() == 0 ? null : text.toString(), calls, num(u.get("input_tokens")), num(u.get("output_tokens")), Map.of());
    }

    /** A Claude model id, also as Bedrock names it (anthropic.claude-..., us.anthropic.claude-...). */
    static boolean claudeModel(String model) {
        String m = model == null ? "" : model.toLowerCase(java.util.Locale.ROOT);
        return m.contains("anthropic.") || m.startsWith("claude");
    }

    /** Parses a model's JSON answer, tolerating ```json fences. */
    static Object parseJson(String text) {
        String t = text == null ? "" : text.strip();
        if (t.startsWith("```")) t = t.replaceFirst("^```[a-zA-Z]*\\s*", "").replaceFirst("\\s*```$", "");
        int a = t.indexOf('{'), b = t.lastIndexOf('}');
        if (a >= 0 && b > a) t = t.substring(a, b + 1);
        try { return JsonLite.parse(t); }
        catch (IllegalArgumentException e) { throw new ActionException(P + ".BAD_JSON", "The model did not return valid JSON", "Retry, lower the temperature or use a stronger model.", true); }
    }

    /** A placeholder in a prompt: $name$ (as Studio writes variables) or the older ${name}; both are filled the same way. */
    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)\\}|\\$([A-Za-z_][A-Za-z0-9_]*)\\$");

    /** The template with each placeholder replaced by its value as text; one without a value becomes empty. */
    static String interpolate(String template, Map<String, Object> values) {
        Matcher m = PLACEHOLDER.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String name = m.group(1) != null ? m.group(1) : m.group(2);
            Object v = values == null ? null : values.get(name);
            if (v instanceof SecureString) throw new ActionException(P + ".SECRET_IN_PROMPT", "A Credential cannot be put into a prompt", "Pass non-secret values only.");
            m.appendReplacement(sb, Matcher.quoteReplacement(v == null ? "" : Values.text(Values.toJsonable(v))));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    static Path skillsDir(ActionContext ctx) { return ctx.workDir().resolve("ai-skills"); }

    // ---------- content with pictures ----------

    /** The text of a message content: the text itself, or the text parts of a list joined. */
    static String textOf(Object content) {
        if (content instanceof List<?> parts) {
            StringBuilder sb = new StringBuilder();
            for (Object p : parts) if (p instanceof Map<?, ?> m && "text".equals(m.get("type"))) sb.append(sb.length() == 0 ? "" : "\n").append(m.get("text"));
            return sb.toString();
        }
        return content == null ? "" : String.valueOf(content);
    }

    /** Content as parts: text becomes one text part. */
    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> parts(Object content) {
        if (content instanceof List<?> l) { List<Map<String, Object>> out = new ArrayList<>(); for (Object o : l) out.add((Map<String, Object>) o); return out; }
        return List.of(Map.of("type", "text", "text", content == null ? "" : String.valueOf(content)));
    }

    static Object openAiContent(Object content) { return openAiContent(content, null); }

    /** OpenAI-style parts; a picture file goes as a data URL, a web link as it is, each with the picture detail when one is set (G6). */
    static Object openAiContent(Object content, String detail) {
        if (!(content instanceof List)) return content;
        List<Object> out = new ArrayList<>();
        for (Map<String, Object> p : parts(content)) {
            String url = "image".equals(p.get("type")) ? "data:" + p.get("media_type") + ";base64," + p.get("data") : "image_url".equals(p.get("type")) ? String.valueOf(p.get("url")) : null;
            if ("video".equals(p.get("type"))) throw notForVideo("this provider");
            if (url != null) {
                Map<String, Object> iu = new LinkedHashMap<>();
                iu.put("url", url);
                if (detail != null) iu.put("detail", detail);
                out.add(Map.of("type", "image_url", "image_url", iu));
            } else out.add(Map.of("type", "text", "text", String.valueOf(p.get("text"))));
        }
        return out;
    }

    static Object anthropicContent(Object content) {
        if (!(content instanceof List)) return String.valueOf(content);
        List<Object> out = new ArrayList<>();
        for (Map<String, Object> p : parts(content))
            if ("image".equals(p.get("type"))) out.add(Map.of("type", "image", "source", Map.of("type", "base64", "media_type", p.get("media_type"), "data", p.get("data"))));
            else if ("image_url".equals(p.get("type"))) out.add(Map.of("type", "image", "source", Map.of("type", "url", "url", p.get("url"))));
            else if ("video".equals(p.get("type"))) throw notForVideo("anthropic");
            else out.add(Map.of("type", "text", "text", String.valueOf(p.get("text"))));
        return out;
    }

    static ActionException notForVideo(String provider) {
        return new ActionException(P + ".NOT_SUPPORTED", "Videos can be sent to Gemini models only, not to " + provider, "Choose the google_vertex provider and a Gemini model, or leave videos empty.");
    }

    /** G6: a picture on the web, sent as a link (the model's provider fetches it). */
    static Map<String, Object> imageUrlPart(String url) {
        String u = url.strip();
        java.net.URI uri;
        try { uri = java.net.URI.create(u); } catch (IllegalArgumentException e) { uri = null; }
        if (uri == null || uri.getHost() == null || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme())))
            throw new ActionException(P + ".BAD_IMAGE", "Not a valid picture link: " + u, "Give a full http:// or https:// address, or a picture file.");
        return Map.of("type", "image_url", "url", u);
    }

    /** The picture type a link's file name suggests; JPEG when it does not say. */
    static String urlMediaType(String url) {
        String n = url.toLowerCase(Locale.ROOT).replaceAll("[?#].*$", "");
        return n.endsWith(".png") ? "image/png" : n.endsWith(".gif") ? "image/gif" : n.endsWith(".webp") ? "image/webp" : "image/jpeg";
    }

    static final Map<String, String> VIDEO_TYPES = Map.of(".mp4", "video/mp4", ".mov", "video/quicktime", ".mpeg", "video/mpeg", ".mpg", "video/mpeg",
            ".avi", "video/x-msvideo", ".wmv", "video/x-ms-wmv", ".webm", "video/webm", ".flv", "video/x-flv", ".3gp", "video/3gpp");

    /** G6: a video file as a part for Gemini models; up to 20 MB, as Vertex AI takes it inline. */
    static Map<String, Object> videoPart(Path file) {
        String n = file.getFileName().toString().toLowerCase(Locale.ROOT);
        int dot = n.lastIndexOf('.');
        String type = dot < 0 ? null : VIDEO_TYPES.get(n.substring(dot));
        if (type == null) throw new ActionException(P + ".BAD_VIDEO", "Videos must be .mp4, .mov, .mpeg, .mpg, .avi, .wmv, .webm, .flv or .3gp: " + file.getFileName(), "Use a video in one of those formats.");
        try {
            if (!Files.isRegularFile(file)) throw new ActionException(P + ".VIDEO_NOT_FOUND", "Video not found: " + file, "Check the path; the file may have been moved or renamed.");
            if (Files.size(file) > 20L * 1024 * 1024) throw new ActionException(P + ".VIDEO_TOO_LARGE", "Videos are at most 20 MB: " + file.getFileName(), "Shorten the video or lower its quality to under 20 MB.");
            return Map.of("type", "video", "media_type", type, "data", Base64.getEncoder().encodeToString(Files.readAllBytes(file)));
        } catch (java.io.IOException e) { throw new ActionException("FILE.IO_ERROR", e.getMessage(), "Check that the file or folder exists, is not open in another program, and that the runner's account may read and write it.", true); }
    }

    /** A picture file as an image part; png, jpeg, gif and webp up to 20 MB. */
    static Map<String, Object> imagePart(Path file) {
        String n = file.getFileName().toString().toLowerCase(Locale.ROOT);
        String type = n.endsWith(".png") ? "image/png" : n.endsWith(".jpg") || n.endsWith(".jpeg") ? "image/jpeg" : n.endsWith(".gif") ? "image/gif" : n.endsWith(".webp") ? "image/webp" : null;
        if (type == null) throw new ActionException(P + ".BAD_IMAGE", "Pictures must be .png, .jpg, .gif or .webp: " + file.getFileName(), "Use a .png, .jpg, .gif or .webp picture.");
        try {
            if (!Files.isRegularFile(file)) throw new ActionException(P + ".IMAGE_NOT_FOUND", "Picture not found: " + file, "Check the path; the file may have been moved or renamed.");
            if (Files.size(file) > 20L * 1024 * 1024) throw new ActionException(P + ".IMAGE_TOO_LARGE", "Pictures are at most 20 MB: " + file.getFileName(), "Make the picture smaller than 20 MB.");
            return Map.of("type", "image", "media_type", type, "data", Base64.getEncoder().encodeToString(Files.readAllBytes(file)));
        } catch (java.io.IOException e) { throw new ActionException("FILE.IO_ERROR", e.getMessage(), "Check that the file or folder exists, is not open in another program, and that the runner's account may read and write it.", true); }
    }

    // ---------- Amazon Bedrock (Converse API) ----------

    /**
     * A model on Amazon Bedrock through the Converse API (the same request for every model family), signed with AWS
     * Signature V4 for the "bedrock" service. The model is a model id or an inference profile id.
     */
    @SuppressWarnings("unchecked")
    private static Reply bedrock(ActionContext ctx, Config cfg, List<Map<String, Object>> msgs, List<Map<String, Object>> tools, boolean json) {
        StringBuilder system = new StringBuilder();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> m : msgs) {
            String role = String.valueOf(m.get("role"));
            if (role.equals("system")) { system.append(textOf(m.get("content"))).append("\n\n"); continue; }
            if (role.equals("tool")) {
                Map<String, Object> block = Map.of("toolResult", Map.of("toolUseId", m.get("tool_call_id"), "content", List.of(Map.of("text", String.valueOf(m.get("content"))))));
                Map<String, Object> last = out.isEmpty() ? null : out.get(out.size() - 1);
                if (last != null && "user".equals(last.get("role")) && ((List<Map<String, Object>>) last.get("content")).get(0).containsKey("toolResult")) ((List<Object>) last.get("content")).add(block);
                else out.add(new LinkedHashMap<>(Map.of("role", "user", "content", new ArrayList<>(List.of(block)))));
            } else if (role.equals("assistant")) {
                List<Object> blocks = new ArrayList<>();
                if (m.get("content") instanceof String s && !s.isEmpty()) blocks.add(Map.of("text", s));
                if (m.get("tool_calls") instanceof List<?> tcs) for (Object t : tcs) { Map<String, Object> tc = (Map<String, Object>) t;
                    blocks.add(Map.of("toolUse", Map.of("toolUseId", tc.get("id"), "name", tc.get("name"), "input", tc.get("args")))); }
                out.add(Map.of("role", "assistant", "content", blocks));
            } else {
                List<Object> blocks = new ArrayList<>();
                for (Map<String, Object> p : parts(m.get("content")))
                    if ("image".equals(p.get("type"))) blocks.add(Map.of("image", Map.of("format", String.valueOf(p.get("media_type")).replace("image/", ""), "source", Map.of("bytes", p.get("data")))));
                    else if ("image_url".equals(p.get("type"))) throw new ActionException(P + ".NOT_SUPPORTED", "Amazon Bedrock takes pictures as files, not web links", "Download the picture first and give its file.");
                    else if ("video".equals(p.get("type"))) throw notForVideo("aws_bedrock");
                    else blocks.add(Map.of("text", String.valueOf(p.get("text"))));
                out.add(new LinkedHashMap<>(Map.of("role", "user", "content", blocks)));
            }
        }
        if (json && (tools == null || tools.isEmpty())) system.append("Respond with a single JSON object only, no other text.");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("messages", out);
        if (system.length() > 0) body.put("system", List.of(Map.of("text", system.toString().strip())));
        Map<String, Object> inf = new LinkedHashMap<>();
        inf.put("maxTokens", cfg.maxTokens());
        Options opt = cfg.opts();
        // Claude models on Bedrock refuse sampling settings like the Anthropic API does; other Bedrock models take them
        if (!claudeModel(cfg.model())) {
            inf.put("temperature", BigDecimal.valueOf(cfg.temperature()));
            if (opt.topP() != null) inf.put("topP", BigDecimal.valueOf(opt.topP()));
        } else if (opt.topP() != null) ctx.warn("top_p is not sent to Claude models: they do not take it");
        if (opt.stop() != null) inf.put("stopSequences", opt.stop());
        body.put("inferenceConfig", inf);
        if (tools != null && !tools.isEmpty()) {
            List<Object> l = new ArrayList<>();
            for (Map<String, Object> t : tools) l.add(Map.of("toolSpec", Map.of("name", t.get("name"), "description", t.get("description"), "inputSchema", Map.of("json", t.get("input_schema")))));
            body.put("toolConfig", Map.of("tools", l));
        }
        mergeProviderOptions(body, opt);
        Map<String, Object> r = awsPost(ctx, cfg, "bedrock-runtime", "bedrock", "/model/" + HttpJson.enc(cfg.model()) + "/converse", body).map();
        StringBuilder text = new StringBuilder();
        List<ToolCall> calls = new ArrayList<>();
        Map<String, Object> msg = r.get("output") instanceof Map<?, ?> o && o.get("message") instanceof Map<?, ?> mm ? (Map<String, Object>) mm : Map.of();
        for (Object o : (List<?>) msg.getOrDefault("content", List.of())) {
            Map<String, Object> b = (Map<String, Object>) o;
            if (b.get("text") instanceof String s) text.append(s);
            if (b.get("toolUse") instanceof Map<?, ?> tu)
                calls.add(new ToolCall(String.valueOf(tu.get("toolUseId")), String.valueOf(tu.get("name")), tu.get("input") instanceof Map ? (Map<String, Object>) tu.get("input") : Map.of()));
        }
        Map<String, Object> u = r.get("usage") instanceof Map ? (Map<String, Object>) r.get("usage") : Map.of();
        return new Reply(text.length() == 0 ? null : text.toString(), calls, num(u.get("inputTokens")), num(u.get("outputTokens")), Map.of());
    }

    /** A signed JSON POST to an AWS runtime endpoint (https://HOST.REGION.amazonaws.com, or base_url). */
    static HttpJson.Response awsPost(ActionContext ctx, Config cfg, String host, String service, String path, Object body) {
        String[] keys = awsKeys(cfg);
        String region = awsRegion(cfg);
        if (!region.matches("^[a-z0-9-]{4,30}$")) throw new ActionException(P + ".BAD_REGION", "'" + region + "' is not an AWS region name", "For example eu-west-1.");
        String base = cfg.baseUrl() == null || cfg.baseUrl().isBlank() ? "https://" + host + "." + region + ".amazonaws.com" : cfg.baseUrl().replaceAll("/+$", "");
        String url = base + path;
        byte[] payload = JsonLite.write(Values.toJsonable(body)).getBytes(StandardCharsets.UTF_8);
        java.net.URI uri;
        try { uri = java.net.URI.create(url); }
        catch (IllegalArgumentException e) { throw new ActionException(P + ".BAD_URL", "Invalid AWS URL: " + url, "Check the region, model and base_url."); }
        Map<String, String> signed = new LinkedHashMap<>();
        signed.put("content-type", "application/json");
        signed.put("accept", "application/json");
        HttpJson.Req req = HttpJson.req(P, "POST", url).bytes(payload, "application/json").header("Accept", "application/json");
        awsSign(req, uri, signed, payload, cfg, keys, region, service);
        return req.timeout(cfg.opts().timeout()).send(ctx);
    }

    /**
     * G6: any Amazon SageMaker endpoint called with a body as it is (JSON, JSON lines, CSV, protobuf, a picture) and the
     * optional InvokeEndpoint headers; signed with Signature V4. The answer comes back as the service sent it.
     */
    static HttpJson.Response sagemakerInvoke(ActionContext ctx, Config cfg, byte[] body, String contentType, String accept, Map<String, String> extraHeaders) {
        ModelConnections.beforeCall(ctx, cfg);
        String[] keys = awsKeys(cfg);
        String region = awsRegion(cfg);
        if (!region.matches("^[a-z0-9-]{4,30}$")) throw new ActionException(P + ".BAD_REGION", "'" + region + "' is not an AWS region name", "For example eu-west-1.");
        String base = cfg.baseUrl() == null || cfg.baseUrl().isBlank() ? "https://runtime.sagemaker." + region + ".amazonaws.com" : cfg.baseUrl().replaceAll("/+$", "");
        String url = base + "/endpoints/" + HttpJson.enc(cfg.model()) + "/invocations";
        java.net.URI uri;
        try { uri = java.net.URI.create(url); }
        catch (IllegalArgumentException e) { throw new ActionException(P + ".BAD_URL", "Invalid SageMaker URL: " + url, "Check the region, endpoint name and base_url."); }
        Map<String, String> signed = new LinkedHashMap<>();
        signed.put("content-type", contentType);
        signed.put("accept", accept);
        HttpJson.Req req = HttpJson.req(P, "POST", url).bytes(body, contentType).header("Accept", accept).binaryResponse();
        for (var e : extraHeaders.entrySet()) { signed.put(e.getKey().toLowerCase(Locale.ROOT), e.getValue()); req.header(e.getKey(), e.getValue()); }
        awsSign(req, uri, signed, body, cfg, keys, region, "sagemaker");
        long t0 = System.currentTimeMillis();
        HttpJson.Response r = req.timeout(cfg.opts().timeout()).send(ctx);
        govern(ctx, cfg, "aws_bedrock_sagemaker", "invoke_endpoint", new Reply(null, List.of(), 0, 0, Map.of()), System.currentTimeMillis() - t0,
                List.of(Map.of("role", "user", "content", "sha256:" + AwsSigV4.hex(AwsSigV4.sha256(body)))));
        return r;
    }

    static final String HUGGINGFACE_INFERENCE_URL = "https://router.huggingface.co/hf-inference/models";

    /**
     * G6: a Hugging Face model called directly (any task, not only chat): a JSON payload, or a file's bytes for tasks
     * that read pictures or sound. The answer comes back as the service sent it.
     */
    static HttpJson.Response huggingFaceInvoke(ActionContext ctx, Config cfg, byte[] body, String contentType) {
        ModelConnections.beforeCall(ctx, cfg);
        String base = cfg.baseUrl() == null || cfg.baseUrl().isBlank() ? HUGGINGFACE_INFERENCE_URL : cfg.baseUrl().replaceAll("/+$", "");
        HttpJson.Req req = HttpJson.req(P, "POST", base + "/" + HttpJson.encPath(cfg.model())).bytes(body, contentType).header("Accept", "*/*").binaryResponse();
        if (cfg.apiKey() instanceof SecureString) req.bearer(cfg.apiKey());
        else if (cfg.baseUrl() == null || cfg.baseUrl().isBlank())
            throw new ActionException(P + ".NO_KEY", "A Hugging Face access token from the vault is required", "Map api_key to a Credential holding your hf_... token.");
        long t0 = System.currentTimeMillis();
        HttpJson.Response r = req.timeout(cfg.opts().timeout()).send(ctx);
        govern(ctx, cfg, "huggingface", "huggingface_inference", new Reply(null, List.of(), 0, 0, Map.of()), System.currentTimeMillis() - t0,
                List.of(Map.of("role", "user", "content", "sha256:" + AwsSigV4.hex(AwsSigV4.sha256(body)))));
        return r;
    }

    // ---------- Google Vertex AI (Gemini) ----------

    /**
     * A Gemini model on Vertex AI. base_url is the location's API root,
     * https://REGION-aiplatform.googleapis.com/v1/projects/PROJECT/locations/REGION; the key is a service-account JSON
     * key (exchanged for an access token, kept for 50 minutes) or an access token.
     */
    @SuppressWarnings("unchecked")
    private static Reply vertex(ActionContext ctx, Config cfg, List<Map<String, Object>> msgs, List<Map<String, Object>> tools, boolean json) {
        StringBuilder system = new StringBuilder();
        List<Map<String, Object>> contents = new ArrayList<>();
        Map<String, String> toolNames = new HashMap<>();
        for (Map<String, Object> m : msgs) {
            String role = String.valueOf(m.get("role"));
            if (role.equals("system")) { system.append(textOf(m.get("content"))).append("\n\n"); continue; }
            if (role.equals("tool")) {
                String name = toolNames.getOrDefault(String.valueOf(m.get("tool_call_id")), String.valueOf(m.get("name")));
                Map<String, Object> part = Map.of("functionResponse", Map.of("name", name, "response", Map.of("content", String.valueOf(m.get("content")))));
                Map<String, Object> last = contents.isEmpty() ? null : contents.get(contents.size() - 1);
                if (last != null && "user".equals(last.get("role")) && ((List<Map<String, Object>>) last.get("parts")).get(0).containsKey("functionResponse")) ((List<Object>) last.get("parts")).add(part);
                else contents.add(new LinkedHashMap<>(Map.of("role", "user", "parts", new ArrayList<>(List.of(part)))));
            } else if (role.equals("assistant")) {
                List<Object> ps = new ArrayList<>();
                if (m.get("content") instanceof String s && !s.isEmpty()) ps.add(Map.of("text", s));
                if (m.get("tool_calls") instanceof List<?> tcs) for (Object t : tcs) { Map<String, Object> tc = (Map<String, Object>) t;
                    toolNames.put(String.valueOf(tc.get("id")), String.valueOf(tc.get("name")));
                    ps.add(Map.of("functionCall", Map.of("name", tc.get("name"), "args", tc.get("args")))); }
                contents.add(Map.of("role", "model", "parts", ps));
            } else {
                List<Object> ps = new ArrayList<>();
                for (Map<String, Object> p : parts(m.get("content")))
                    if ("image".equals(p.get("type")) || "video".equals(p.get("type"))) ps.add(Map.of("inlineData", Map.of("mimeType", p.get("media_type"), "data", p.get("data"))));
                    else if ("image_url".equals(p.get("type"))) ps.add(Map.of("fileData", Map.of("mimeType", urlMediaType(String.valueOf(p.get("url"))), "fileUri", p.get("url"))));
                    else ps.add(Map.of("text", String.valueOf(p.get("text"))));
                contents.add(Map.of("role", "user", "parts", ps));
            }
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("contents", contents);
        if (system.length() > 0) body.put("systemInstruction", Map.of("parts", List.of(Map.of("text", system.toString().strip()))));
        Map<String, Object> gen = new LinkedHashMap<>();
        gen.put("temperature", BigDecimal.valueOf(cfg.temperature()));
        gen.put("maxOutputTokens", cfg.maxTokens());
        Options opt = cfg.opts();
        if (opt.topP() != null) gen.put("topP", BigDecimal.valueOf(opt.topP()));
        if (opt.topK() != null) gen.put("topK", opt.topK());
        if (opt.stop() != null) gen.put("stopSequences", opt.stop());
        if (opt.seed() != null) gen.put("seed", opt.seed());
        if (opt.n() != null) gen.put("candidateCount", opt.n());
        if (json && (tools == null || tools.isEmpty())) gen.put("responseMimeType", "application/json");
        body.put("generationConfig", gen);
        if (tools != null && !tools.isEmpty()) {
            List<Object> decl = new ArrayList<>();
            for (Map<String, Object> t : tools) decl.add(Map.of("name", t.get("name"), "description", t.get("description"), "parameters", vertexSchema(t.get("input_schema"))));
            body.put("tools", List.of(Map.of("functionDeclarations", decl)));
        }
        mergeProviderOptions(body, opt);
        Map<String, Object> r = HttpJson.req(P, "POST", vertexBase(cfg) + "/publishers/google/models/" + HttpJson.enc(cfg.model()) + ":generateContent")
                .header("Authorization", "Bearer " + vertexToken(ctx, cfg)).json(body).timeout(opt.timeout()).send(ctx).map();
        List<?> cands = r.get("candidates") instanceof List<?> l ? l : List.of();
        List<String> choices = new ArrayList<>();
        List<ToolCall> calls = new ArrayList<>();
        for (int c = 0; c < cands.size(); c++) {
            StringBuilder text = new StringBuilder();
            Map<String, Object> content = ((Map<String, Object>) cands.get(c)).get("content") instanceof Map<?, ?> cm ? (Map<String, Object>) cm : Map.of();
            for (Object o : (List<?>) content.getOrDefault("parts", List.of())) {
                Map<String, Object> p = (Map<String, Object>) o;
                if (p.get("text") instanceof String s) text.append(s);
                if (c == 0 && p.get("functionCall") instanceof Map<?, ?> fc)
                    calls.add(new ToolCall("call_" + (calls.size() + 1), String.valueOf(fc.get("name")), fc.get("args") instanceof Map ? (Map<String, Object>) fc.get("args") : Map.of()));
            }
            choices.add(text.toString());
        }
        Map<String, Object> u = r.get("usageMetadata") instanceof Map ? (Map<String, Object>) r.get("usageMetadata") : Map.of();
        String first = choices.isEmpty() || choices.get(0).isEmpty() ? null : choices.get(0);
        return new Reply(first, calls, num(u.get("promptTokenCount")), num(u.get("candidatesTokenCount")), Map.of(), choices.size() > 1 ? choices : null);
    }

    static String vertexBase(Config cfg) {
        if (cfg.baseUrl() == null || cfg.baseUrl().isBlank())
            throw new ActionException(P + ".NO_ENDPOINT", "Vertex AI needs base_url: the location's API root",
                    "For example https://europe-west4-aiplatform.googleapis.com/v1/projects/my-project/locations/europe-west4");
        return cfg.baseUrl().replaceAll("/+$", "");
    }

    /** Vertex does not accept every JSON Schema keyword in function parameters; the ones it rejects are dropped. */
    @SuppressWarnings("unchecked")
    static Object vertexSchema(Object s) {
        if (s instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            m.forEach((k, v) -> { if (!"additionalProperties".equals(k) && !"$schema".equals(k)) out.put(String.valueOf(k), vertexSchema(v)); });
            return out;
        }
        if (s instanceof List<?> l) { List<Object> out = new ArrayList<>(); for (Object v : l) out.add(vertexSchema(v)); return out; }
        return s;
    }

    private static final Map<String, Object[]> GOOGLE_TOKENS = new java.util.concurrent.ConcurrentHashMap<>();

    /** An access token: the key itself, or one obtained with a service-account key (signed JWT, OAuth 2.0 JWT bearer grant). */
    static String vertexToken(ActionContext ctx, Config cfg) {
        if (!(cfg.apiKey() instanceof SecureString k))
            throw new ActionException(P + ".NO_KEY", "A Google service-account key or access token from the vault is required", "Map api_key to a Credential holding the service-account JSON key.");
        String key = k.reveal().strip();
        if (!key.startsWith("{")) return key;
        Map<?, ?> sa;
        try { sa = (Map<?, ?>) JsonLite.parse(key); }
        catch (RuntimeException e) { throw new ActionException(P + ".BAD_KEY", "The service-account key is not valid JSON", "Use the service account's JSON key file as Google Cloud downloads it."); }
        String email = String.valueOf(sa.get("client_email")), pem = String.valueOf(sa.get("private_key"));
        String tokenUri = sa.get("token_uri") instanceof String t ? t : "https://oauth2.googleapis.com/token";
        String cacheKey;
        try { cacheKey = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
        Object[] cached = GOOGLE_TOKENS.get(cacheKey);
        long now = Instant.now().getEpochSecond();
        if (cached != null && (long) cached[1] > now + 60) return (String) cached[0];
        String jwt = signedJwt(email, pem, tokenUri, now);
        String form = "grant_type=" + HttpJson.enc("urn:ietf:params:oauth:grant-type:jwt-bearer") + "&assertion=" + HttpJson.enc(jwt);
        Map<String, Object> r = HttpJson.req(P, "POST", tokenUri).bytes(form.getBytes(StandardCharsets.UTF_8), "application/x-www-form-urlencoded").timeout(30).send(ctx).map();
        if (!(r.get("access_token") instanceof String token)) throw new ActionException(P + ".AUTH_FAILED", "Google did not return an access token", "Check that the service account is enabled and may use Vertex AI.");
        long expires = now + (r.get("expires_in") instanceof BigDecimal e ? e.longValue() : 3600);
        GOOGLE_TOKENS.put(cacheKey, new Object[]{token, Math.min(expires, now + 3000)});
        return token;
    }

    static String signedJwt(String email, String pem, String audience, long now) {
        Base64.Encoder b64 = Base64.getUrlEncoder().withoutPadding();
        String header = b64.encodeToString("{\"alg\":\"RS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", email);
        claims.put("scope", "https://www.googleapis.com/auth/cloud-platform");
        claims.put("aud", audience);
        claims.put("iat", now);
        claims.put("exp", now + 3600);
        String body = b64.encodeToString(JsonLite.write(claims).getBytes(StandardCharsets.UTF_8));
        try {
            byte[] der = Base64.getMimeDecoder().decode(pem.replaceAll("-----(BEGIN|END) PRIVATE KEY-----", "").replace("\\n", "\n"));
            java.security.PrivateKey pk = java.security.KeyFactory.getInstance("RSA").generatePrivate(new java.security.spec.PKCS8EncodedKeySpec(der));
            java.security.Signature sig = java.security.Signature.getInstance("SHA256withRSA");
            sig.initSign(pk);
            sig.update((header + "." + body).getBytes(StandardCharsets.UTF_8));
            return header + "." + body + "." + b64.encodeToString(sig.sign());
        } catch (Exception e) {
            throw new ActionException(P + ".BAD_KEY", "The service-account private key cannot be used: " + e.getMessage(), "Use the JSON key file Google created for the service account.");
        }
    }

    // ---------- image generation ----------

    /**
     * Pictures from a text description: OpenAI and OpenAI-compatible (images API), Azure OpenAI, Vertex AI (Imagen)
     * and Amazon Bedrock (Titan Image Generator, Nova Canvas, Stability models). Returns the pictures' bytes.
     */
    static List<byte[]> generateImages(ActionContext ctx, Config cfg, String prompt, int n, int width, int height) {
        return generateImages(ctx, cfg, prompt, n, width, height, ImageOptions.NONE);
    }

    /**
     * G6: picture settings sent where the model takes them. promptStrength: how closely the picture follows the
     * description (Titan and Nova cfgScale, Stable Diffusion XL cfg_scale); steps: Stable Diffusion XL only; seed: Titan,
     * Nova and Stability models. Others ignore them with a warning.
     */
    record ImageOptions(Double promptStrength, Integer steps, Integer seed) {
        static final ImageOptions NONE = new ImageOptions(null, null, null);
        boolean any() { return promptStrength != null || steps != null || seed != null; }
    }

    @SuppressWarnings("unchecked")
    static List<byte[]> generateImages(ActionContext ctx, Config cfg, String prompt, int n, int width, int height, ImageOptions io) {
        if (io == null) io = ImageOptions.NONE;
        String provider = cfg.provider() == null ? "openai" : cfg.provider();
        Map<String, String> mapping = new LinkedHashMap<>();
        Map<String, Integer> counts = new LinkedHashMap<>();
        String text = cfg.maskPii() ? mask(prompt, mapping, counts) : prompt;
        long t0 = System.currentTimeMillis();
        List<String> b64 = new ArrayList<>();
        Base64.Decoder dec = Base64.getDecoder();
        int timeout = cfg.opts().timeout();
        switch (provider) {
            case "openai", "openai_compatible", "azure_openai" -> {
                if (io.any()) ctx.warn("prompt_strength, steps and seed are not sent to " + provider + ": its picture models do not take them");
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("prompt", text);
                body.put("n", n);
                body.put("size", width + "x" + height);
                HttpJson.Req req;
                if (provider.equals("azure_openai")) {
                    if (cfg.baseUrl() == null || cfg.baseUrl().isBlank()) throw new ActionException(P + ".NO_ENDPOINT", "Azure OpenAI needs base_url (your resource endpoint)", "Fill in base_url with your Azure OpenAI resource's endpoint, for example https://NAME.openai.azure.com.");
                    if (!(cfg.apiKey() instanceof SecureString k)) throw new ActionException(P + ".NO_KEY", "An API key from the vault is required", "Choose the API key's credential in the step's connection (Manage > Credentials holds it).");
                    req = HttpJson.req(P, "POST", cfg.baseUrl().replaceAll("/+$", "") + "/openai/deployments/" + HttpJson.enc(cfg.model()) + "/images/generations?api-version=2024-10-21").header("api-key", k.reveal());
                } else {
                    body.put("model", cfg.model());
                    if (String.valueOf(cfg.model()).startsWith("dall-e")) body.put("response_format", "b64_json");
                    String base = cfg.baseUrl() == null || cfg.baseUrl().isBlank() ? "https://api.openai.com/v1" : cfg.baseUrl().replaceAll("/+$", "");
                    req = HttpJson.req(P, "POST", base + "/images/generations");
                    if (cfg.apiKey() instanceof SecureString) req.bearer(cfg.apiKey());
                    else if (provider.equals("openai")) throw new ActionException(P + ".NO_KEY", "An API key from the vault is required", "Choose the API key's credential in the step's connection (Manage > Credentials holds it).");
                }
                Map<String, Object> r = req.json(body).timeout(timeout).send(ctx).map();
                for (Object o : (List<?>) r.getOrDefault("data", List.of())) {
                    Map<String, Object> d = (Map<String, Object>) o;
                    if (d.get("b64_json") instanceof String s) b64.add(s);
                    else if (d.get("url") instanceof String u) b64.add(Base64.getEncoder().encodeToString(HttpJson.req(P, "GET", u).binaryResponse().timeout(timeout).send(ctx).bytes()));
                }
            }
            case "google_vertex" -> {
                if (io.any()) ctx.warn("prompt_strength, steps and seed are not sent to Imagen models");
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("sampleCount", n);
                params.put("aspectRatio", aspect(width, height));
                Map<String, Object> r = HttpJson.req(P, "POST", vertexBase(cfg) + "/publishers/google/models/" + HttpJson.enc(cfg.model()) + ":predict")
                        .header("Authorization", "Bearer " + vertexToken(ctx, cfg)).json(Map.of("instances", List.of(Map.of("prompt", text)), "parameters", params)).timeout(timeout).send(ctx).map();
                for (Object o : (List<?>) r.getOrDefault("predictions", List.of()))
                    if (o instanceof Map<?, ?> p && p.get("bytesBase64Encoded") instanceof String s) b64.add(s);
            }
            case "aws_bedrock" -> {
                Map<String, Object> body = new LinkedHashMap<>();
                String m = String.valueOf(cfg.model());
                if (m.contains("stable-diffusion-xl")) {
                    // the older Stable Diffusion XL request: weighted prompts, guidance scale and steps
                    body.put("text_prompts", List.of(Map.of("text", text, "weight", 1)));
                    body.put("width", width);
                    body.put("height", height);
                    body.put("samples", 1);
                    if (io.promptStrength() != null) body.put("cfg_scale", BigDecimal.valueOf(io.promptStrength()));
                    if (io.steps() != null) body.put("steps", io.steps());
                    if (io.seed() != null) body.put("seed", io.seed());
                } else if (m.startsWith("stability.")) {
                    body.put("prompt", text); body.put("aspect_ratio", aspect(width, height)); body.put("output_format", "png");
                    if (io.seed() != null) body.put("seed", io.seed());
                    if (io.promptStrength() != null || io.steps() != null) ctx.warn("prompt_strength and steps are not sent to " + m + ": it does not take them");
                } else {
                    body.put("taskType", "TEXT_IMAGE");
                    body.put("textToImageParams", Map.of("text", text));
                    Map<String, Object> gen = new LinkedHashMap<>(Map.of("numberOfImages", n, "width", width, "height", height));
                    if (io.promptStrength() != null) gen.put("cfgScale", BigDecimal.valueOf(io.promptStrength()));
                    if (io.seed() != null) gen.put("seed", io.seed());
                    if (io.steps() != null) ctx.warn("steps is not sent to " + m + ": it does not take it");
                    body.put("imageGenerationConfig", gen);
                }
                Map<String, Object> r = awsPost(ctx, cfg, "bedrock-runtime", "bedrock", "/model/" + HttpJson.enc(cfg.model()) + "/invoke", body).map();
                for (Object o : (List<?>) r.getOrDefault("images", List.of())) if (o instanceof String s) b64.add(s);
                for (Object o : (List<?>) r.getOrDefault("artifacts", List.of())) if (o instanceof Map<?, ?> a && a.get("base64") instanceof String s) b64.add(s);
            }
            default -> throw new ActionException(P + ".NOT_SUPPORTED", "Picture generation is not available for " + provider,
                    "Use openai, azure_openai, openai_compatible, google_vertex or aws_bedrock.");
        }
        if (b64.isEmpty()) throw new ActionException(P + ".NO_IMAGE", "The model returned no picture", "The provider may have refused the description; change it and retry.");
        List<byte[]> out = new ArrayList<>();
        for (String s : b64) out.add(dec.decode(s));
        govern(ctx, cfg, provider, "generate_image", new Reply(null, List.of(), 0, 0, counts), System.currentTimeMillis() - t0, List.of(Map.of("role", "user", "content", text)));
        return out;
    }

    /**
     * Embeddings (A5): one vector per text, for knowledge search. OpenAI, Azure OpenAI and OpenAI-compatible servers
     * (Ollama, vLLM, LiteLLM) take a batch per call; Vertex AI and Bedrock (Titan or Cohere) as their APIs allow. Texts
     * are masked first when the connection masks, so names and numbers are not sent.
     */
    @SuppressWarnings("unchecked")
    static List<float[]> embed(ActionContext ctx, Config cfg, List<String> texts) {
        ModelConnections.beforeCall(ctx, cfg);
        String provider = cfg.provider() == null ? "openai" : cfg.provider();
        Map<String, String> mapping = new LinkedHashMap<>();
        Map<String, Integer> counts = new LinkedHashMap<>();
        List<String> in = new ArrayList<>();
        for (String t : texts) in.add(cfg.maskPii() ? mask(t, mapping, counts) : t);
        long t0 = System.currentTimeMillis();
        int timeout = cfg.opts().timeout(), tokens = 0;
        List<float[]> out = new ArrayList<>();
        switch (provider) {
            case "openai", "openai_compatible", "azure_openai" -> {
                HttpJson.Req req;
                Map<String, Object> body = new LinkedHashMap<>(Map.of("input", in));
                if (provider.equals("azure_openai")) {
                    if (cfg.baseUrl() == null || cfg.baseUrl().isBlank()) throw new ActionException(P + ".NO_ENDPOINT", "Azure OpenAI needs base_url (your resource endpoint)", "Fill in base_url with your Azure OpenAI resource's endpoint, for example https://NAME.openai.azure.com.");
                    if (!(cfg.apiKey() instanceof SecureString k)) throw new ActionException(P + ".NO_KEY", "An API key from the vault is required", "Choose the API key's credential in the step's connection (Manage > Credentials holds it).");
                    req = HttpJson.req(P, "POST", cfg.baseUrl().replaceAll("/+$", "") + "/openai/deployments/" + HttpJson.enc(cfg.model()) + "/embeddings?api-version=2024-10-21").header("api-key", k.reveal());
                } else {
                    body.put("model", cfg.model() == null || cfg.model().isBlank() ? "text-embedding-3-small" : cfg.model());
                    String base = cfg.baseUrl() == null || cfg.baseUrl().isBlank() ? "https://api.openai.com/v1" : cfg.baseUrl().replaceAll("/+$", "");
                    req = HttpJson.req(P, "POST", base + "/embeddings");
                    if (cfg.apiKey() instanceof SecureString) req.bearer(cfg.apiKey());
                    else if (provider.equals("openai")) throw new ActionException(P + ".NO_KEY", "An API key from the vault is required", "Choose the API key's credential in the step's connection (Manage > Credentials holds it).");
                }
                Map<String, Object> r = req.json(body).timeout(timeout).send(ctx).map();
                List<Object> data = new ArrayList<>((List<Object>) r.getOrDefault("data", List.of()));
                data.sort(Comparator.comparingInt(o -> num(((Map<String, Object>) o).get("index"))));
                for (Object o : data) out.add(vector(((Map<String, Object>) o).get("embedding")));
                if (r.get("usage") instanceof Map<?, ?> u) tokens = num(u.get("prompt_tokens"));
            }
            case "google_vertex" -> {
                List<Object> inst = new ArrayList<>();
                for (String t : in) inst.add(Map.of("content", t));
                Map<String, Object> r = HttpJson.req(P, "POST", vertexBase(cfg) + "/publishers/google/models/" + HttpJson.enc(cfg.model()) + ":predict")
                        .header("Authorization", "Bearer " + vertexToken(ctx, cfg)).json(Map.of("instances", inst)).timeout(timeout).send(ctx).map();
                for (Object o : (List<?>) r.getOrDefault("predictions", List.of()))
                    out.add(vector(((Map<String, Object>) ((Map<String, Object>) o).get("embeddings")).get("values")));
            }
            case "aws_bedrock" -> {
                boolean cohere = String.valueOf(cfg.model()).startsWith("cohere.");
                if (cohere) {
                    Map<String, Object> r = awsPost(ctx, cfg, "bedrock-runtime", "bedrock", "/model/" + HttpJson.enc(cfg.model()) + "/invoke", Map.of("texts", in, "input_type", "search_document")).map();
                    for (Object v : (List<?>) r.getOrDefault("embeddings", List.of())) out.add(vector(v));
                } else for (String t : in) {
                    Map<String, Object> r = awsPost(ctx, cfg, "bedrock-runtime", "bedrock", "/model/" + HttpJson.enc(cfg.model()) + "/invoke", Map.of("inputText", t)).map();
                    out.add(vector(r.get("embedding")));
                    tokens += num(r.get("inputTextTokenCount"));
                }
            }
            default -> throw new ActionException(P + ".NOT_SUPPORTED", "Embeddings are not available for " + provider,
                    "Use openai, azure_openai, openai_compatible (Ollama and similar), google_vertex or aws_bedrock.");
        }
        if (out.size() != texts.size()) throw new ActionException(P + ".BAD_RESPONSE", "The model returned " + out.size() + " vectors for " + texts.size() + " texts", "Try again; if it keeps happening, check the model's name and that it supports this request.", true);
        govern(ctx, cfg, provider, "embed", new Reply(null, List.of(), tokens, 0, counts), System.currentTimeMillis() - t0, List.of(Map.of("role", "user", "content", String.join("\n", in))));
        return out;
    }

    private static float[] vector(Object v) {
        if (!(v instanceof List<?> l) || l.isEmpty()) throw new ActionException(P + ".BAD_RESPONSE", "The model returned no vector", "Try again; if it keeps happening, check the model's name and that it supports this request.", true);
        float[] f = new float[l.size()];
        for (int i = 0; i < f.length; i++) f[i] = ((Number) l.get(i)).floatValue();
        return f;
    }

    static String aspect(int w, int h) {
        double r = (double) w / h;
        String[] names = {"1:1", "3:4", "4:3", "9:16", "16:9"};
        double[] vals = {1, 0.75, 4.0 / 3, 9.0 / 16, 16.0 / 9};
        int best = 0;
        for (int i = 1; i < vals.length; i++) if (Math.abs(vals[i] - r) < Math.abs(vals[best] - r)) best = i;
        return names[best];
    }

}
