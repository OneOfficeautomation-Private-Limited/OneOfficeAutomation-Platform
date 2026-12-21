package com.oneofficeautomation.modules.ai;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.JsonLite;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Where a Prompt Skill is used (upgrade review 20 Dec 2026, B13 and B21): the agents whose live or newest version runs
 * it (a Run Prompt Skill step naming it), and the runs of the last 30 days that called it, from AI governance (each model
 * call of a skill is recorded with purpose "skill:NAME", "skill:NAME@VERSION" for a pinned version). Tries from the page
 * are not runs and are left out. Only agents the person may see are named.
 */
final class SkillUsage {
    static final int DAYS = 30;
    private final ModuleContext ctx;
    private final Db db;

    SkillUsage(ModuleContext ctx) { this.ctx = ctx; this.db = ctx.db(); }

    /** The skill a recorded purpose names ("skill:route@3" is route), or null. */
    static String skillOf(Object purpose) {
        String p = purpose == null ? "" : String.valueOf(purpose);
        if (!p.startsWith("skill:")) return null;
        String s = p.substring(6);
        int at = s.indexOf('@');
        return at >= 0 ? s.substring(0, at) : s;
    }

    private Instant since() { return ModuleContext.now().minus(Duration.ofDays(DAYS)); }

    /** For every skill: {runs, agents} in the last 30 days. */
    Map<String, int[]> recent() {
        Map<String, Set<String>> runs = new HashMap<>(), agents = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT purpose, bot_path, run_id FROM ai_calls WHERE ts >= ? AND purpose LIKE 'skill:%'", since())) {
            String s = skillOf(r.get("purpose"));
            if (s == null || r.get("run_id") == null || TryBoxes.SKILL_TRY.equals(r.get("bot_path"))) continue;
            runs.computeIfAbsent(s, k -> new HashSet<>()).add(String.valueOf(r.get("run_id")));
            if (r.get("bot_path") != null) agents.computeIfAbsent(s, k -> new HashSet<>()).add(String.valueOf(r.get("bot_path")));
        }
        Map<String, int[]> out = new HashMap<>();
        for (String s : runs.keySet()) out.put(s, new int[]{runs.get(s).size(), agents.getOrDefault(s, Set.of()).size()});
        return out;
    }

    /** One skill: {agents: [{path, version_kind, pinned}], runs: [{bot_path, runs, last}], runs_total, days}. */
    @SuppressWarnings("unchecked")
    Map<String, Object> usedBy(User by, String skill) {
        List<Map<String, Object>> agents = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Map<String, Object> r : db.query("SELECT b.path, v.version, b.latest_version, b.production_version, v.content FROM bots b JOIN bot_versions v ON v.path = b.path "
                + "WHERE b.deleted_at IS NULL AND (v.version = b.latest_version OR v.version = b.production_version) AND v.content LIKE ?", "%" + skill + "%")) {
            String path = String.valueOf(r.get("path"));
            if (!ctx.mayView(by, path)) continue;
            Set<String> named = new TreeSet<>();
            try { names(JsonLite.parse(String.valueOf(r.get("content"))), named); } catch (RuntimeException e) { continue; }
            String pin = null;
            boolean uses = false;
            for (String n : named) {
                String base = n.contains("@") ? n.substring(0, n.indexOf('@')) : n;
                if (base.equals(skill)) { uses = true; if (n.contains("@")) pin = n.substring(n.indexOf('@') + 1); }
            }
            if (!uses) continue;
            boolean live = Objects.equals(r.get("version"), r.get("production_version"));
            String key = path + (live ? "#live" : "#latest");
            if (!seen.add(key)) continue;
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("path", path); a.put("version", r.get("version")); a.put("which", live ? "live" : "newest");
            a.put("pinned_version", pin != null && pin.matches("\\d{1,6}") ? Integer.valueOf(pin) : null);
            agents.add(a);
        }
        Map<String, Map<String, Object>> byAgent = new TreeMap<>();
        int total = 0;
        Set<String> allRuns = new HashSet<>();
        for (Map<String, Object> r : db.query("SELECT purpose, bot_path, run_id, ts FROM ai_calls WHERE ts >= ? AND purpose LIKE 'skill:%'", since())) {
            if (!skill.equals(skillOf(r.get("purpose"))) || r.get("run_id") == null || TryBoxes.SKILL_TRY.equals(r.get("bot_path"))) continue;
            String path = String.valueOf(r.get("bot_path"));
            if (!ctx.mayView(by, path)) continue;
            Map<String, Object> m = byAgent.computeIfAbsent(path, k -> { Map<String, Object> x = new LinkedHashMap<>(); x.put("bot_path", k); x.put("runs", new HashSet<String>()); x.put("last", null); return x; });
            ((Set<String>) m.get("runs")).add(String.valueOf(r.get("run_id")));
            allRuns.add(String.valueOf(r.get("run_id")));
            Object ts = r.get("ts");
            if (m.get("last") == null || String.valueOf(ts).compareTo(String.valueOf(m.get("last"))) > 0) m.put("last", ts);
        }
        List<Map<String, Object>> runs = new ArrayList<>();
        for (Map<String, Object> m : byAgent.values()) {
            Map<String, Object> x = new LinkedHashMap<>(m);
            x.put("runs", ((Set<?>) m.get("runs")).size());
            runs.add(x);
        }
        total = allRuns.size();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("skill", skill); out.put("days", DAYS); out.put("agents", agents); out.put("runs", runs); out.put("runs_total", total);
        return out;
    }

    static final int MAX_CALLS = 100;

    /**
     * B32: the skill's model calls of the last 30 days, newest first (up to 100), each with when, which agent and run
     * (or a try or test from the page), version, connection, model, tokens, time taken and cost, as AI governance
     * keeps them. The prompts and answers are never kept, so never shown. Agents the person may not see are left out.
     */
    List<Map<String, Object>> calls(User by, String skill) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT ts, purpose, bot_path, run_id, requested_by, connection, alias, provider, model, input_tokens, output_tokens, latency_ms, cost "
                + "FROM ai_calls WHERE ts >= ? AND purpose LIKE 'skill:%'", since())) {
            if (!skill.equals(skillOf(r.get("purpose")))) continue;
            String path = r.get("bot_path") == null ? "" : String.valueOf(r.get("bot_path"));
            boolean fromPage = path.equals(TryBoxes.SKILL_TRY) || path.isEmpty();
            if (!fromPage && !ctx.mayView(by, path)) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            String p = String.valueOf(r.get("purpose"));
            m.put("ts", r.get("ts"));
            m.put("agent", fromPage ? "" : path);
            m.put("run_id", fromPage ? null : r.get("run_id"));
            m.put("from_page", fromPage);
            m.put("by", r.get("requested_by"));
            m.put("pinned_version", p.contains("@") ? p.substring(p.indexOf('@') + 1) : null);
            m.put("connection", r.get("connection")); m.put("model_name", r.get("alias"));
            m.put("provider", r.get("provider")); m.put("model", r.get("model"));
            m.put("input_tokens", r.get("input_tokens")); m.put("output_tokens", r.get("output_tokens"));
            m.put("ms", r.get("latency_ms")); m.put("cost", r.get("cost"));
            out.add(m);
        }
        out.sort((a, b) -> String.valueOf(b.get("ts")).compareTo(String.valueOf(a.get("ts"))));
        return out.size() > MAX_CALLS ? new ArrayList<>(out.subList(0, MAX_CALLS)) : out;
    }

    /** The skill names Run Prompt Skill steps of a flow give (name or name@version). */
    static void names(Object o, Set<String> out) {
        if (o instanceof Map<?, ?> m) {
            if ("ooa.ai_skills/run".equals(m.get("action"))) {
                Object skill = m.get("args") instanceof Map<?, ?> in ? in.get("skill") : m.get("inputs") instanceof Map<?, ?> in2 ? in2.get("skill") : null;
                if (skill instanceof String s) out.add(s.strip());
            }
            for (Object v : m.values()) names(v, out);
        } else if (o instanceof List<?> l) for (Object v : l) names(v, out);
    }
}
