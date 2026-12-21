package com.oneofficeautomation.modules.ai;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.*;

/**
 * The AI building blocks overview (upgrade review B17, B34, B35, B40; 21 Dec 2026): the strip at the top of the
 * Prompt skills page. It shows the model connections ready for this person and how much of each connection's monthly
 * token budget is used (a warning from 80%), the skills and knowledge bases there are, this month's AI calls, tokens
 * and cost, the data rules in force (how long AI calls are kept, masking), and the month's use by person and by
 * folder. People who may read the Audit Trail (audit.view) see everyone's use; others see their own.
 * Read only: it reads the kernel's ai_calls and model_connections tables and this module's own tables.
 */
public final class AiOverview {
    static final int WARN_AT = 80;
    private final ModuleContext ctx;
    private final Db db;
    private final TryBoxes tries;
    private final KnowledgeBases knowledge;

    AiOverview(ModuleContext ctx, TryBoxes tries, KnowledgeBases knowledge) { this.ctx = ctx; this.db = ctx.db(); this.tries = tries; this.knowledge = knowledge; }

    @SuppressWarnings("unchecked")
    public Map<String, Object> overview(User u) {
        ctx.require(u, "skills.view", "view Prompt Skills");
        Map<String, Object> out = new LinkedHashMap<>();
        List<String> mine = (List<String>) tries.connections(u).get("connections");
        Instant from = YearMonth.now(ZoneOffset.UTC).atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);
        boolean everyone = ctx.can(u, "audit.view");

        // B34: each connection's monthly token budget, used so far
        List<Map<String, Object>> conns = new ArrayList<>();
        for (Map<String, Object> c : db.query("SELECT name, monthly_tokens FROM model_connections ORDER BY name")) {
            String name = String.valueOf(c.get("name"));
            if (!mine.contains(name) && !ctx.can(u, "connections.manage")) continue;
            long budget = c.get("monthly_tokens") instanceof Number n ? n.longValue() : 0;
            long used = ctx.tokensThisMonth(name);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", name); m.put("used_tokens", used); m.put("budget_tokens", budget);
            m.put("percent", budget > 0 ? Math.round(100.0 * used / budget) : null);
            m.put("warn", budget > 0 && 100.0 * used / budget >= WARN_AT);
            m.put("yours", mine.contains(name));
            conns.add(m);
        }
        out.put("connections", conns);
        out.put("connections_ready", mine.size());
        out.put("skills", count("SELECT COUNT(*) AS n FROM prompt_skills"));
        out.put("knowledge_bases", ctx.can(u, "repo.view") ? knowledge.list(u).size() : 0);

        // this month's calls; B40 by person and by folder
        long calls = 0, tokens = 0;
        BigDecimal cost = BigDecimal.ZERO;
        Map<String, long[]> byPerson = new TreeMap<>(), byFolder = new TreeMap<>();
        Map<String, BigDecimal> costPerson = new HashMap<>(), costFolder = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT requested_by, bot_path, input_tokens, output_tokens, cost FROM ai_calls WHERE ts >= ?", from)) {
            String who = r.get("requested_by") == null ? "" : String.valueOf(r.get("requested_by"));
            if (!everyone && !u.username().equals(who)) continue;
            long t = num(r.get("input_tokens")) + num(r.get("output_tokens"));
            BigDecimal c = r.get("cost") instanceof BigDecimal b ? b : r.get("cost") instanceof Number n ? BigDecimal.valueOf(n.doubleValue()) : BigDecimal.ZERO;
            calls++; tokens += t; cost = cost.add(c);
            String path = r.get("bot_path") == null ? "" : String.valueOf(r.get("bot_path"));
            String folder = path.contains("/") ? path.substring(0, path.indexOf('/')) : path.isEmpty() || !path.endsWith(".bot") && !path.contains(".") ? "(not from an agent)" : "(top folder)";
            add(byPerson, costPerson, who.isEmpty() ? "(system)" : who, t, c);
            add(byFolder, costFolder, folder, t, c);
        }
        out.put("month", Map.of("from", from.toString(), "calls", calls, "tokens", tokens, "cost", cost));
        out.put("by_person", rows(byPerson, costPerson, "person"));
        out.put("by_folder", rows(byFolder, costFolder, "folder"));
        out.put("everyone", everyone);

        // B35: the data rules in force
        Map<String, Object> rules = new LinkedHashMap<>();
        Object keep = ctx.setting("ai_call_retention_days");
        rules.put("ai_calls_kept_days", keep instanceof Number n ? n.intValue() : keep == null ? 0 : parse(keep));
        rules.put("skills_masking", count("SELECT COUNT(*) AS n FROM prompt_skills WHERE definition LIKE '%\"mask_pii\":true%'"));
        out.put("data_rules", rules);
        out.put("may_manage", ctx.can(u, "connections.manage"));
        return out;
    }

    private static void add(Map<String, long[]> m, Map<String, BigDecimal> c, String key, long tokens, BigDecimal cost) {
        long[] a = m.computeIfAbsent(key, k -> new long[2]);
        a[0]++; a[1] += tokens;
        c.merge(key, cost, BigDecimal::add);
    }

    private static List<Map<String, Object>> rows(Map<String, long[]> m, Map<String, BigDecimal> c, String key) {
        List<Map<String, Object>> out = new ArrayList<>();
        m.forEach((k, a) -> out.add(Map.of(key, k, "calls", a[0], "tokens", a[1], "cost", c.getOrDefault(k, BigDecimal.ZERO))));
        out.sort(Comparator.comparingLong((Map<String, Object> x) -> -((Number) x.get("tokens")).longValue()));
        return out.size() > 50 ? out.subList(0, 50) : out;
    }

    private long count(String sql) {
        try { Map<String, Object> r = db.one(sql); return r == null ? 0 : num(r.get("n")); }
        catch (RuntimeException e) { return 0; }   // a table of a part not in this database yet
    }

    private static long num(Object o) { return o instanceof Number n ? n.longValue() : 0; }

    private static int parse(Object o) { try { return Integer.parseInt(String.valueOf(o).strip()); } catch (NumberFormatException e) { return 0; } }
}
