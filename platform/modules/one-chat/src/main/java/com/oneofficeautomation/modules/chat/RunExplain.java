package com.oneofficeautomation.modules.chat;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.packages.AiBridge;
import com.oneofficeautomation.sdk.CommandFixes;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * "Why did this fail?" (Phase 4.12, Q20): POST /api/runs/{id}/explain, which the kernel hands to this module's route
 * run-explain. Everyone who may see the run (runs.view and View on the agent's folder) gets the plain answer from the
 * error catalogue: what the code means, what to do, the step and its action, and a child agent's error. People with an
 * allowed model, while AI is switched on, also get a short explanation from it, marked as AI-written; the model is sent
 * the error, the step, the child's error, the catalogue's fix and the run's last 20 log lines with personal data
 * masked (the run log already has its secrets as ****), never variable values or inputs. The call is kept in AI
 * governance with purpose run_explain, under "Run explanation".
 */
public final class RunExplain {
    /** Log lines sent to the model at most, and the longest line. */
    static final int LOG_LINES = 20, LINE_MAX = 300;
    private static volatile Map<String, List<String>> catalogue;

    private final ModuleContext ctx;
    private final ChatModel models;
    private final AssistantSettings settings;

    public RunExplain(ModuleContext ctx, ChatModel models, AssistantSettings settings) { this.ctx = ctx; this.models = models; this.settings = settings; }

    /** The explanation of a run's error, in the person's language (lang: en, de, fr, es, ja; null: their assistant's or English). */
    @SuppressWarnings("unchecked")
    public Map<String, Object> explain(User u, String runId, String lang) {
        ctx.require(u, "runs.view", "view runs");
        Map<String, Object> run = ctx.db().one("SELECT id, bot_path, status, error FROM runs WHERE id = ?", runId);
        if (run == null) throw ModuleContext.notFound("The run " + runId);
        String path = String.valueOf(run.get("bot_path"));
        ctx.requirePathAccess(u, path, "view", "view this agent's runs");
        Map<String, Object> error;
        try { error = run.get("error") instanceof String s && !s.isBlank() && JsonLite.parse(s) instanceof Map<?, ?> m ? (Map<String, Object>) m : null; }
        catch (RuntimeException e) { error = null; }
        if (error == null || error.get("code") == null)
            throw new OoaException("CR.BAD_INPUT", "This run has no error to explain", "Open a run that failed, then ask why it failed.");
        String code = String.valueOf(error.get("code"));
        String stepId = error.get("stepId") == null ? null : String.valueOf(error.get("stepId"));
        Map<String, Object> details = error.get("details") instanceof Map<?, ?> d ? (Map<String, Object>) d : Map.of();

        // the run's own events: the failing step's action, and its last log lines
        String action = null;
        List<String> lines = new ArrayList<>();
        for (Map<String, Object> row : ctx.db().query("SELECT event FROM run_events WHERE run_id = ? ORDER BY seq DESC LIMIT 400", runId)) {
            Map<String, Object> e;
            try { e = JsonLite.parse(String.valueOf(row.get("event"))) instanceof Map<?, ?> m ? (Map<String, Object>) m : null; } catch (RuntimeException x) { e = null; }
            if (e == null) continue;
            Map<String, Object> data = e.get("data") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
            boolean own = e.get("runId") == null || runId.equals(e.get("runId"));
            if (action == null && own && stepId != null && stepId.equals(String.valueOf(e.get("stepId"))) && data.get("action") != null) action = String.valueOf(data.get("action"));
            if ("log".equals(e.get("type")) && lines.size() < LOG_LINES) {
                String text = String.valueOf(data.getOrDefault("message", ""));
                if (text.length() > LINE_MAX) text = text.substring(0, LINE_MAX) + "...";
                lines.add((e.get("stepId") == null ? "" : "[" + e.get("stepId") + "] ") + data.getOrDefault("level", "info") + ": " + AiBridge.maskPersonalData(text));
            }
        }
        Collections.reverse(lines);

        // the plain answer, from the error catalogue
        List<String> known = catalogue().get(code);
        if (known == null && code.matches(".*_\\d+$")) known = catalogue().get(code.replaceAll("\\d+$", ""));   // AGENT.HTTP_404 is listed as AGENT.HTTP_
        String own = error.get("suggestedFix") == null ? null : String.valueOf(error.get("suggestedFix"));
        String listedFix = known == null || known.get(1).isEmpty() ? null : known.get(1);
        Map<String, Object> plain = new LinkedHashMap<>();
        plain.put("code", code);
        plain.put("message", String.valueOf(error.getOrDefault("message", "")));
        plain.put("meaning", known != null && !known.get(0).isEmpty() ? known.get(0) : String.valueOf(error.getOrDefault("message", "")));
        plain.put("fix", own != null && !own.isBlank() ? own : listedFix != null ? listedFix : CommandFixes.forCode(code));
        if (listedFix != null && !listedFix.equals(plain.get("fix"))) plain.put("catalogue_fix", listedFix);
        plain.put("in_catalogue", known != null);
        if (error.get("retryable") instanceof Boolean b) plain.put("retryable", b);
        if (stepId != null) { Map<String, Object> st = new LinkedHashMap<>(); st.put("id", stepId); if (action != null) st.put("action", action); plain.put("step", st); }
        Object childRun = details.get("childRunId") != null ? details.get("childRunId") : error.get("childRunId");
        if (childRun != null) {
            Map<String, Object> child = new LinkedHashMap<>();
            child.put("run_id", String.valueOf(childRun));
            if (details.get("childStepId") != null) child.put("step_id", String.valueOf(details.get("childStepId")));
            plain.put("child", child);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("run_id", runId);
        out.put("bot_path", path);
        out.put("status", run.get("status"));
        out.put("plain", plain);
        out.put("log_lines_sent", 0);

        // the AI part: only with AI switched on and a model the person may use
        String language = lang != null && AssistantSettings.LANGUAGES.containsKey(lang) ? lang : null;
        AssistantSettings.Effective eff = settings.effective(u, "chat");
        if (language == null) language = eff.language() != null ? eff.language() : "en";
        if (ctx.intSetting("ai_enabled") != 1) { out.put("ai", null); out.put("ai_note", "AI is switched off in One CommandCenter, so only the catalogue's answer is given."); return out; }
        List<Map<String, Object>> messages = List.of(
                Map.of("role", "system", "content", "You explain to the person who runs an automation why one run of it failed. Use only the facts given; do not "
                        + "invent values, steps or causes that the facts do not support. In at most 120 words of plain language, say what went wrong, the "
                        + "likely cause, and what to try first. Do not repeat the facts word for word. Answer in " + AssistantSettings.LANGUAGES.get(language) + "."),
                Map.of("role", "user", "content", JsonLite.write(facts(path, plain, lines))));
        try {
            Map<String, Object> r = models.call(u, eff.connection(), messages, List.of(), "run_explain", 0.2, 600, true, eff.timeoutSeconds(), "Run explanation");
            String text = String.valueOf(r.getOrDefault("text", "")).trim();
            if (text.isEmpty()) { out.put("ai", null); out.put("ai_note", "The model gave no answer."); return out; }
            Map<String, Object> ai = new LinkedHashMap<>();
            ai.put("text", text);
            ai.put("ai_written", true);
            ai.put("connection", eff.connection() == null || eff.connection().isBlank() ? null : eff.connection());
            ai.put("language", language);
            out.put("ai", ai);
            out.put("log_lines_sent", lines.size());
        } catch (OoaException e) {
            out.put("ai", null);
            out.put("ai_note", switch (e.code()) {
                case "AI.DISABLED" -> "AI is switched off in One CommandCenter, so only the catalogue's answer is given.";
                case "AI.NO_CONNECTION" -> "No AI model is allowed for you, so only the catalogue's answer is given.";
                default -> "The AI explanation could not be made (" + e.code() + "); the catalogue's answer is above.";
            });
        }
        return out;
    }

    /** What the model is told: the agent, the step, the error, the catalogue's words, the child's run and the masked log lines. */
    static Map<String, Object> facts(String path, Map<String, Object> plain, List<String> lines) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("agent", path);
        f.put("error_code", plain.get("code"));
        f.put("error_message", AiBridge.maskPersonalData(String.valueOf(plain.get("message"))));
        f.put("what_the_code_means", plain.get("meaning"));
        f.put("suggested_fix", plain.get("fix"));
        if (plain.get("step") != null) f.put("failing_step", plain.get("step"));
        if (plain.get("child") != null) f.put("child_agent_run", plain.get("child"));
        if (plain.get("retryable") != null) f.put("retryable", plain.get("retryable"));
        f.put("last_log_lines", lines);
        return f;
    }

    /** The error catalogue (generated with docs/reference/error-codes.md): code to [what it means, what to do]. */
    @SuppressWarnings("unchecked")
    static Map<String, List<String>> catalogue() {
        Map<String, List<String>> c = catalogue;
        if (c != null) return c;
        Map<String, List<String>> m = new HashMap<>();
        try (InputStream in = RunExplain.class.getResourceAsStream("error-catalogue.json")) {
            if (in != null && JsonLite.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)) instanceof Map<?, ?> all)
                for (var e : all.entrySet()) if (e.getValue() instanceof List<?> l && l.size() == 2) m.put(String.valueOf(e.getKey()), List.of(String.valueOf(l.get(0)), String.valueOf(l.get(1))));
        } catch (java.io.IOException | RuntimeException ignored) { /* the error's own words still answer */ }
        catalogue = Map.copyOf(m);
        return catalogue;
    }
}
