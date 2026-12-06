package com.oneofficeautomation.modules.chat;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import static com.oneofficeautomation.controlroom.module.ModuleContext.*;

import com.oneofficeautomation.packages.AiBridge;
import com.oneofficeautomation.runner.CredentialVault;
import com.oneofficeautomation.sdk.ActionContext;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import com.oneofficeautomation.sdk.SecureString;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Model calls the Command Center makes itself (One Chat), through the same AI Gateway as agents. The person's roles
 * decide which One Model Connections may be used, as for their runs; the connection's masking, budget and call limits
 * apply; each call is kept in AI governance (model, tokens, masking, tools; a fingerprint of the prompt, never the
 * prompt). A connection's key is read from the vault for that call only.
 */
public final class ChatModel {
    private final ModuleContext ctx;
    private final Path dataDir;

    public ChatModel(ModuleContext ctx, Path dataDir) { this.ctx = ctx; this.dataDir = dataDir; }

    /**
     * One call with messages [{role, content}] and tools [{name, description, input_schema}] on the named connection
     * (blank: the first one the person may use). Returns {text, tool_calls: [{id, name, args}], input_tokens, output_tokens}.
     */
    Map<String, Object> call(User u, String connection, List<Map<String, Object>> messages, List<Map<String, Object>> tools, String purpose) {
        return call(u, connection, messages, tools, purpose, 0.2, 2048, true, 90, "One Chat");
    }

    /**
     * As above, with the assistant's settings (AssistantSettings): creativity, the longest answer, whether personal data
     * is masked, how long to wait, and the name the call is recorded under in AI governance ("One Chat", "Studio assistant").
     */
    Map<String, Object> call(User u, String connection, List<Map<String, Object>> messages, List<Map<String, Object>> tools, String purpose,
                             double temperature, int maxTokens, boolean maskPii, int timeoutSeconds, String recordedAs) {
        return call(u, connection, null, messages, tools, purpose, temperature, maxTokens, maskPii, timeoutSeconds, recordedAs);
    }

    /** As above, with another model name on the same connection (S6: OneChat's mode, such as ooa-flow-assistant-smart); null keeps the connection's. */
    Map<String, Object> call(User u, String connection, String modelName, List<Map<String, Object>> messages, List<Map<String, Object>> tools, String purpose,
                             double temperature, int maxTokens, boolean maskPii, int timeoutSeconds, String recordedAs) {
        // Phase 4 G-c: Settings > AI "switched off" stops One Chat and the Studio assistant too, as it stops agents and the gateway
        if (ctx.intSetting("ai_enabled") != 1)
            throw new OoaException("AI.DISABLED", "AI is switched off in One CommandCenter", "Ask an administrator to switch it on (Manage > Settings > AI).");
        Map<String, Object> connections = ctx.modelConnectionsFor(ctx.rolesOf(u.username(), u.role()));
        @SuppressWarnings("unchecked") List<Map<String, Object>> list = (List<Map<String, Object>>) connections.get("connections");
        if (list.isEmpty()) throw new OoaException("AI.NO_CONNECTION", "No One Model Connection is available to you", "An administrator adds one in One Model Connections, or allows your role on one.");
        String name = connection == null || connection.isBlank() ? String.valueOf(connections.get("default")) : connection;
        Map<String, Object> chosen = list.stream().filter(c -> name.equals(c.get("name"))).findFirst()
                .orElseThrow(() -> new OoaException("AI.NO_CONNECTION", "The model connection " + name + " is not available to you", "Ask an administrator to allow your role on it."));
        // 4.8e: the connection's fallbacks the person may use come with it, so One Chat and the Studio assistant move to
        // them as agents do (the model client follows the chain; one the person's roles do not allow ends it)
        List<Map<String, Object>> offered = new ArrayList<>(List.of(chosen));
        Map<String, Object> at = chosen;
        for (int i = 0; i < AiBridge.FALLBACK_STEPS && at.get("fallback") instanceof String f && offered.stream().noneMatch(c -> f.equals(c.get("name"))); i++) {
            Map<String, Object> next = list.stream().filter(c -> f.equals(c.get("name"))).findFirst().orElse(null);
            if (next == null) break;
            offered.add(next);
            at = next;
        }
        // only these connections' keys may be read, and only for this call
        Set<String> keyRefs = new HashSet<>();
        for (Map<String, Object> c : offered) if (c.get("api_key") instanceof Map<?, ?> k && k.get("$credential") instanceof String ref) keyRefs.add(ref);
        CredentialVault vault = (ref, principal) -> {
            if (!keyRefs.contains(ref)) throw new OoaException("AI.KEY_REFUSED", "Only the model connection's own key can be read here", "Nothing to do; only the model connection reads its own key.");
            return new SecureString(ctx.systemCredential(ref), ref, false);
        };
        Path work;
        try { work = Files.createDirectories(dataDir.resolve("chat-ai")).resolve(id("call")); Files.createDirectories(work); }
        catch (IOException e) { throw new OoaException("AI.WORKDIR", "Cannot prepare the AI call: " + e.getMessage(), "Check that the server's data folder has space and that the service account may read and write there."); }
        Map<String, Object> services = new HashMap<>();
        services.put("model_connections", (Supplier<Object>) () -> Map.of("default", name, "connections", offered));
        services.put("vault", vault);
        // the install's own guardrail settings, as the gateway gives its calls (Settings > AI: keep prompts in AI governance)
        Map<String, Object> guard = new HashMap<>();
        if (this.ctx.intSetting("ai_log_content") == 1) guard.put("log_content", true);
        services.put("ai_guardrails", (Supplier<Object>) () -> guard);
        ActionContext ctx = new ActionContext(null, "chat", null, work, new HashMap<>(), services, new AtomicBoolean(), List::of, null);
        try {
            return AiBridge.call(ctx, new AiBridge.Settings(name, null, modelName, null, null, temperature, maxTokens, maskPii, null, null, timeoutSeconds), messages, tools, purpose);
        } finally {
            recordGovernance(u, work.resolve("ai-governance.jsonl"), recordedAs);
            try (var files = Files.walk(work)) { files.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); } catch (IOException ignored) { }
        }
    }

    private void recordGovernance(User u, Path log, String recordedAs) {
        if (!Files.exists(log)) return;
        try {
            List<Object> calls = new ArrayList<>();
            for (String line : Files.readAllLines(log, StandardCharsets.UTF_8)) if (!line.isBlank()) calls.add(JsonLite.parse(line));
            Map<String, Object> run = new HashMap<>();
            run.put("id", null);
            run.put("bot_path", recordedAs);
            run.put("requested_by", u.username());
            ctx.recordAiCalls(run, calls);
        } catch (IOException | RuntimeException ignored) { /* governance logging never breaks the chat */ }
    }
}
