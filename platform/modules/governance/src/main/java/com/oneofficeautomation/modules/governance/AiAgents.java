package com.oneofficeautomation.modules.governance;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.runner.Steps;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Monitor > AI agents (Phase 4.13, without evaluation scores): every live agent with AI agent steps, with its folder,
 * steps, model connections, runs and success rate over a period (30 days unless chosen), AI calls, tokens, cost per
 * currency, people's feedback (up and down), its last run and its code analysis findings; and per agent, the same
 * figures per AI agent step with the latest feedback comments.
 *
 * <p>The page never reads agent files: the AI agent steps of each version are kept in ai_agent_steps (path, version,
 * step, connection, provider, model, number of tools, limits), written at check-in, and for live versions that have
 * none yet (versions checked in before this release, or made live without a check-in since) once at start and then
 * every hour. ai_agent_versions records which versions were looked at, with or without AI agent steps.
 */
public final class AiAgents {
    static final String ACTION = "ooa.ai_agent/run";
    static final int DEFAULT_DAYS = 30, MAX_DAYS = 365, COMMENTS = 20;
    private final ModuleContext ctx;

    AiAgents(ModuleContext ctx) { this.ctx = ctx; }

    /** The module's tables (its schema version 1). */
    static List<String> schema() {
        return List.of(
                "CREATE TABLE ai_agent_steps (path VARCHAR(400) NOT NULL, version INT NOT NULL, step_id VARCHAR(200) NOT NULL, connection VARCHAR(60), "
                        + "provider VARCHAR(40), model VARCHAR(120), tools INT NOT NULL, sensitive_tools INT NOT NULL, max_steps INT, max_tokens_total INT, "
                        + "max_duration_seconds INT, PRIMARY KEY (path, version, step_id))",
                "CREATE TABLE ai_agent_versions (path VARCHAR(400) NOT NULL, version INT NOT NULL, ai_steps INT NOT NULL, indexed TIMESTAMP NOT NULL, "
                        + "PRIMARY KEY (path, version))");
    }

    /** Keeps the AI agent steps of one checked-in version (replacing what was kept for it); disabled steps are left out. */
    @SuppressWarnings("unchecked")
    public void index(String path, int version, Map<String, Object> flow) {
        List<Map<String, Object>> steps = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Map<String, Object> s : Steps.walkFlow(flow == null ? Map.of() : flow))
            if (ACTION.equals(s.get("action")) && !Boolean.TRUE.equals(s.get("disabled")) && s.get("id") != null && seen.add(cut(s.get("id"), 200))) steps.add(s);
        ctx.db().update("DELETE FROM ai_agent_steps WHERE path = ? AND version = ?", path, version);
        for (Map<String, Object> s : steps) {
            Map<String, Object> a = s.get("args") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
            ctx.db().update("INSERT INTO ai_agent_steps (path, version, step_id, connection, provider, model, tools, sensitive_tools, max_steps, max_tokens_total, max_duration_seconds) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?)", path, version, cut(s.get("id"), 200), cut(a.get("connection"), 60), cut(a.get("provider"), 40), cut(a.get("model"), 120),
                    count(a.get("tools")) + count(a.get("outside_tools")), count(a.get("sensitive_tools")), num(a.get("max_steps")), num(a.get("max_tokens_total")), num(a.get("max_duration_seconds")));
        }
        ctx.db().update("DELETE FROM ai_agent_versions WHERE path = ? AND version = ?", path, version);
        ctx.db().update("INSERT INTO ai_agent_versions (path, version, ai_steps, indexed) VALUES (?,?,?,?)", path, version, steps.size(), Instant.now());
    }

    /** Looks at every live agent version not looked at yet; answers how many it indexed. */
    @SuppressWarnings("unchecked")
    public int fillLive() {
        int n = 0;
        for (Map<String, Object> b : ctx.db().query("SELECT b.path, b.production_version FROM bots b WHERE b.production_version IS NOT NULL AND b.deleted_at IS NULL "
                + "AND b.path LIKE ? AND NOT EXISTS (SELECT 1 FROM ai_agent_versions v WHERE v.path = b.path AND v.version = b.production_version)", "%.flow.json")) {
            String path = String.valueOf(b.get("path"));
            int version = ((Number) b.get("production_version")).intValue();
            try {
                Map<String, Object> c = ctx.agentContent(path, version);
                index(path, version, c.get("flow") instanceof Map<?, ?> f ? (Map<String, Object>) f : Map.of());
                n++;
            } catch (RuntimeException e) { /* a version that cannot be read (changed after check-in): tried again next time */ }
        }
        return n;
    }

    /** Every live agent with AI agent steps the person may see, with its figures over the period. */
    public Map<String, Object> overview(User u, Map<String, String> q) {
        ctx.require(u, "audit.view", "see the AI agents overview");
        int days = days(q);
        Instant since = Instant.now().minus(Duration.ofDays(days));
        Map<String, String> currencies = currencies();
        Map<String, Map<String, Object>> agents = new LinkedHashMap<>();
        for (Map<String, Object> b : ctx.db().query("SELECT b.path, b.name, b.production_version FROM bots b JOIN ai_agent_versions v ON v.path = b.path AND v.version = b.production_version "
                + "WHERE b.deleted_at IS NULL AND v.ai_steps > 0 ORDER BY b.path")) {
            String path = String.valueOf(b.get("path"));
            if (!ctx.mayView(u, path)) continue;
            agents.put(path, agentRow(path, b.get("name"), ((Number) b.get("production_version")).intValue()));
        }
        if (!agents.isEmpty()) {
            for (Map<String, Object> s : ctx.db().query("SELECT s.path, s.step_id, s.connection FROM ai_agent_steps s JOIN bots b ON b.path = s.path AND b.production_version = s.version "
                    + "WHERE b.deleted_at IS NULL ORDER BY s.path, s.step_id")) {
                Map<String, Object> a = agents.get(String.valueOf(s.get("path")));
                if (a == null) continue;
                list(a, "steps").add(String.valueOf(s.get("step_id")));
                String conn = s.get("connection") == null || String.valueOf(s.get("connection")).isBlank() ? "" : String.valueOf(s.get("connection"));
                if (!list(a, "connections").contains(conn)) list(a, "connections").add(conn);
            }
            for (Map<String, Object> r : ctx.db().query("SELECT bot_path, status, COUNT(*) AS n FROM runs WHERE created >= ? GROUP BY bot_path, status", since))
                if (agents.get(String.valueOf(r.get("bot_path"))) instanceof Map<String, Object> a) addRuns(a, String.valueOf(r.get("status")), ((Number) r.get("n")).longValue());
            for (Map<String, Object> c : ctx.db().query("SELECT bot_path, connection, COUNT(*) AS n, SUM(input_tokens) AS tin, SUM(output_tokens) AS tout, SUM(cost) AS cost "
                    + "FROM ai_calls WHERE ts >= ? GROUP BY bot_path, connection", since))
                if (agents.get(String.valueOf(c.get("bot_path"))) instanceof Map<String, Object> a) addCalls(a, c, currencies);
            for (Map<String, Object> f : ctx.db().query("SELECT bot_path, rating, COUNT(*) AS n FROM ai_feedback WHERE ts >= ? AND bot_path IS NOT NULL GROUP BY bot_path, rating", since))
                if (agents.get(String.valueOf(f.get("bot_path"))) instanceof Map<String, Object> a) addFeedback(a, ((Number) f.get("rating")).intValue(), ((Number) f.get("n")).longValue());
            for (Map<String, Object> a : agents.values()) finish(a);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("days", days);
        out.put("agents", new ArrayList<>(agents.values()));
        return out;
    }

    /** One agent's figures and each AI agent step's (its own calls, runs it took part in, failures there, feedback), with the latest comments. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> agent(User u, String path, Map<String, String> q) {
        ctx.require(u, "audit.view", "see the AI agents overview");
        if (path == null || path.isBlank()) throw new OoaException("CR.BAD_INPUT", "Say which agent (path)", "Open an agent from the AI agents list.");
        ctx.requirePathAccess(u, path, "view", "see this agent");
        int days = days(q);
        Instant since = Instant.now().minus(Duration.ofDays(days));
        Map<String, Object> b = ctx.db().one("SELECT b.path, b.name, b.production_version FROM bots b JOIN ai_agent_versions v ON v.path = b.path AND v.version = b.production_version "
                + "WHERE b.path = ? AND b.deleted_at IS NULL AND v.ai_steps > 0", path);
        if (b == null) throw ModuleContext.notFound("The live AI agent " + path);
        int version = ((Number) b.get("production_version")).intValue();
        Map<String, String> currencies = currencies();
        Map<String, Object> a = agentRow(path, b.get("name"), version);
        Map<String, Map<String, Object>> steps = new LinkedHashMap<>();
        for (Map<String, Object> s : ctx.db().query("SELECT step_id, connection, provider, model, tools, sensitive_tools, max_steps, max_tokens_total, max_duration_seconds "
                + "FROM ai_agent_steps WHERE path = ? AND version = ? ORDER BY step_id", path, version)) {
            Map<String, Object> st = new LinkedHashMap<>();
            for (String k : List.of("step_id", "connection", "provider", "model", "tools", "sensitive_tools", "max_steps", "max_tokens_total", "max_duration_seconds")) st.put(k, s.get(k));
            st.put("runs", 0L); st.put("failed", 0L); st.put("ai_calls", 0L); st.put("input_tokens", 0L); st.put("output_tokens", 0L); st.put("cost", new LinkedHashMap<String, Double>());
            st.put("feedback", new LinkedHashMap<>(Map.of("up", 0L, "down", 0L)));
            steps.put(String.valueOf(s.get("step_id")), st);
            list(a, "steps").add(String.valueOf(s.get("step_id")));
            String conn = s.get("connection") == null ? "" : String.valueOf(s.get("connection"));
            if (!list(a, "connections").contains(conn)) list(a, "connections").add(conn);
        }
        for (Map<String, Object> r : ctx.db().query("SELECT status, COUNT(*) AS n FROM runs WHERE bot_path = ? AND created >= ? GROUP BY status", path, since))
            addRuns(a, String.valueOf(r.get("status")), ((Number) r.get("n")).longValue());
        // the agent's calls (its tool runs' too), and per step only the step's own calls (no sub-run)
        for (Map<String, Object> c : ctx.db().query("SELECT connection, COUNT(*) AS n, SUM(input_tokens) AS tin, SUM(output_tokens) AS tout, SUM(cost) AS cost FROM ai_calls "
                + "WHERE bot_path = ? AND ts >= ? GROUP BY connection", path, since)) addCalls(a, c, currencies);
        for (Map<String, Object> c : ctx.db().query("SELECT step_id, connection, COUNT(*) AS n, COUNT(DISTINCT run_id) AS runs, SUM(input_tokens) AS tin, SUM(output_tokens) AS tout, SUM(cost) AS cost "
                + "FROM ai_calls WHERE bot_path = ? AND ts >= ? AND step_id IS NOT NULL AND sub_run_id IS NULL GROUP BY step_id, connection", path, since))
            if (steps.get(String.valueOf(c.get("step_id"))) instanceof Map<String, Object> st) {
                addCalls(st, c, currencies);
                st.put("runs", ((Number) st.get("runs")).longValue() + ((Number) c.get("runs")).longValue());
            }
        // failures at a step: failed runs whose error names it
        for (Map<String, Object> r : ctx.db().query("SELECT error FROM runs WHERE bot_path = ? AND created >= ? AND status = ?", path, since, "failed")) {
            Object stepId = null;
            try { if (r.get("error") instanceof String e && JsonLite.parse(e) instanceof Map<?, ?> m) stepId = m.get("stepId"); } catch (RuntimeException ignored) { }
            if (stepId != null && steps.get(String.valueOf(stepId)) instanceof Map<String, Object> st) st.put("failed", ((Number) st.get("failed")).longValue() + 1);
        }
        for (Map<String, Object> f : ctx.db().query("SELECT step_id, rating, COUNT(*) AS n FROM ai_feedback WHERE bot_path = ? AND ts >= ? GROUP BY step_id, rating", path, since)) {
            int rating = ((Number) f.get("rating")).intValue();
            long n = ((Number) f.get("n")).longValue();
            addFeedback(a, rating, n);
            if (f.get("step_id") != null && steps.get(String.valueOf(f.get("step_id"))) instanceof Map<String, Object> st) addFeedback(st, rating, n);
        }
        for (Map<String, Object> st : steps.values()) {
            long runs = ((Number) st.get("runs")).longValue(), failed = Math.min(runs, ((Number) st.get("failed")).longValue());
            st.put("success_rate", runs == 0 ? null : Math.round((runs - failed) * 1000.0 / runs) / 1000.0);
        }
        finish(a);
        List<Map<String, Object>> comments = new ArrayList<>();
        for (Map<String, Object> f : ctx.db().query("SELECT ts, username, kind, rating, comment_text, step_id, run_id FROM ai_feedback WHERE bot_path = ? AND comment_text IS NOT NULL "
                + "ORDER BY ts DESC LIMIT " + COMMENTS, path)) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("ts", String.valueOf(f.get("ts")));
            c.put("username", f.get("username"));
            c.put("kind", f.get("kind"));
            c.put("rating", ((Number) f.get("rating")).intValue());
            c.put("comment", f.get("comment_text"));
            c.put("step_id", f.get("step_id"));
            c.put("run_id", f.get("run_id"));
            comments.add(c);
        }
        a.put("step_details", new ArrayList<>(steps.values()));
        a.put("comments", comments);
        a.put("days", days);
        return a;
    }

    // ---- the figures of one row ----

    private Map<String, Object> agentRow(String path, Object name, int version) {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("path", path);
        a.put("name", name == null ? path.replaceAll("^.*/", "").replaceAll("\\.flow\\.json$", "") : String.valueOf(name));
        a.put("folder", path.contains("/") ? path.substring(0, path.lastIndexOf('/')) : "");
        a.put("version", version);
        a.put("steps", new ArrayList<String>());
        a.put("connections", new ArrayList<String>());
        a.put("runs", 0L); a.put("succeeded", 0L); a.put("failed", 0L);
        a.put("ai_calls", 0L); a.put("input_tokens", 0L); a.put("output_tokens", 0L); a.put("cost", new LinkedHashMap<String, Double>());
        a.put("feedback", new LinkedHashMap<>(Map.of("up", 0L, "down", 0L)));
        return a;
    }

    private static void addRuns(Map<String, Object> a, String status, long n) {
        a.put("runs", ((Number) a.get("runs")).longValue() + n);
        if (status.equals("success")) a.put("succeeded", ((Number) a.get("succeeded")).longValue() + n);
        if (status.equals("failed")) a.put("failed", ((Number) a.get("failed")).longValue() + n);
    }

    @SuppressWarnings("unchecked")
    private static void addCalls(Map<String, Object> a, Map<String, Object> c, Map<String, String> currencies) {
        a.put("ai_calls", ((Number) a.get("ai_calls")).longValue() + ((Number) c.get("n")).longValue());
        a.put("input_tokens", ((Number) a.get("input_tokens")).longValue() + (c.get("tin") instanceof Number t ? t.longValue() : 0));
        a.put("output_tokens", ((Number) a.get("output_tokens")).longValue() + (c.get("tout") instanceof Number t ? t.longValue() : 0));
        if (c.get("cost") instanceof Number amount) {
            String cur = c.get("connection") == null ? "" : currencies.getOrDefault(String.valueOf(c.get("connection")), "");
            ((Map<String, Double>) a.get("cost")).merge(cur, amount.doubleValue(), (x, y) -> Math.round((x + y) * 1_000_000) / 1_000_000.0);
        }
    }

    @SuppressWarnings("unchecked")
    private static void addFeedback(Map<String, Object> a, int rating, long n) {
        Map<String, Object> f = (Map<String, Object>) a.get("feedback");
        String k = rating > 0 ? "up" : "down";
        f.put(k, ((Number) f.get(k)).longValue() + n);
    }

    /** The success rate (of runs that ended), the last run and the code analysis findings of the live version. */
    private void finish(Map<String, Object> a) {
        long ok = ((Number) a.get("succeeded")).longValue(), failed = ((Number) a.get("failed")).longValue();
        a.put("success_rate", ok + failed == 0 ? null : Math.round(ok * 1000.0 / (ok + failed)) / 1000.0);
        String path = String.valueOf(a.get("path"));
        Map<String, Object> last = ctx.db().one("SELECT id, status, created FROM runs WHERE bot_path = ? ORDER BY created DESC LIMIT 1", path);
        a.put("last_run", last == null ? null : Map.of("id", last.get("id"), "status", last.get("status"), "created", String.valueOf(last.get("created"))));
        Map<String, Object> f = ctx.db().one("SELECT errors, warnings FROM code_analysis WHERE path = ? AND version = ?", path, a.get("version"));
        a.put("findings", f == null ? null : Map.of("errors", ((Number) f.get("errors")).intValue(), "warnings", ((Number) f.get("warnings")).intValue()));
    }

    private Map<String, String> currencies() {
        Map<String, String> m = new HashMap<>();
        for (Map<String, Object> r : ctx.db().query("SELECT name, currency FROM model_connections"))
            m.put(String.valueOf(r.get("name")), r.get("currency") == null ? "" : String.valueOf(r.get("currency")));
        return m;
    }

    private static int days(Map<String, String> q) {
        String d = q == null ? null : q.get("days");
        if (d == null || d.isBlank()) return DEFAULT_DAYS;
        try { int n = Integer.parseInt(d.trim()); if (n >= 1 && n <= MAX_DAYS) return n; } catch (NumberFormatException ignored) { }
        throw new OoaException("CR.BAD_INPUT", "days is a whole number from 1 to " + MAX_DAYS, "For example days=30.");
    }

    @SuppressWarnings("unchecked")
    private static List<String> list(Map<String, Object> a, String key) { return (List<String>) a.get(key); }
    private static String cut(Object v, int max) { if (v == null) return null; String s = String.valueOf(v); return s.length() > max ? s.substring(0, max) : s; }
    private static Integer num(Object v) { return v instanceof Number n ? n.intValue() : null; }
    private static int count(Object v) { return v instanceof List<?> l ? l.size() : 0; }
}
