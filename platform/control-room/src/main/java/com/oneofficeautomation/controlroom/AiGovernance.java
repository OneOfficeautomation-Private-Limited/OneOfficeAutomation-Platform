package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.util.*;

import static com.oneofficeautomation.controlroom.ControlRoom.*;

/**
 * Monitor > AI governance (monitor review, 22 Dec 2026, AG1-AG12), moved out of Platform: the AI call records (what
 * each call cost, in the currency of that day, and how it ended), the figures over a period, the paged calls list, the
 * CSV export and the prompt and answer kept by full logging.
 *
 * <ul>
 * <li>AG1: every figure and list keeps to the folders the person may view; calls made outside a run (the AI gateway,
 * One Chat, the Studio assistant) are shown only to people who may see every folder.</li>
 * <li>AG2: the CSV export is made here, needs audit.export, covers the whole period and is audited.</li>
 * <li>AG3: the prompt and answer kept by full logging need ai_prompts.view; they are removed after
 * ai_content_retention_days and with their run; the page says whether full logging is on.</li>
 * <li>AG4: nothing masked is stored as no value; masking is counted only where something was masked.</li>
 * <li>AG5: each call keeps the currency of its cost; amounts are added up per currency, "" for an unknown one.</li>
 * <li>AG7: each call says how it ended (success, failed, blocked), its error code and which attempt it was.</li>
 * <li>AG9: this month's budget per connection: used, forecast to the month's end, money and retiring models.</li>
 * <li>AG12: a few grouped queries per page load (indexes on agent, connection and person with the time).</li>
 * </ul>
 */
public final class AiGovernance {
    static final Set<String> OUTCOMES = Set.of("success", "failed", "blocked");
    /** Error codes of steps an AI guardrail stopped (as Policies.STOPS in the governance module, which the kernel cannot read). */
    static final List<String> STOP_CODES = List.of("AI.MODEL_NOT_ALLOWED", "AI.CONTENT_FLAGGED", "AI.TOXIC_PROMPT", "AI.TOXIC_ANSWER", "AI.PROMPT_INJECTION", "AI.TOOL_BLOCKED",
            "AI.REGION_NOT_ALLOWED");
    static final int TOP = 20, FIRST_PAGE = 50, PAGE_MAX = 500, CSV_MAX = 100_000, FACETS = 200;
    static final String BUDGET_ZONE = "UTC";
    private static final Map<String, String> SORTS = Map.of("ts", "ts", "agent", "bot_path", "user", "requested_by", "model", "model", "purpose", "purpose",
            "tokens", "COALESCE(input_tokens, 0) + COALESCE(output_tokens, 0)", "cost", "cost", "latency", "latency_ms", "outcome", "outcome");
    private static final String CALL_COLUMNS = "id, run_id, bot_path, requested_by, ts, purpose, provider, model, connection, input_tokens, output_tokens, latency_ms, masked, "
            + "tool_calls, prompt_sha256, cost, currency, step_id, outcome, error_code, attempt, caller";

    private final ControlRoom cr;

    AiGovernance(ControlRoom cr) { this.cr = cr; }

    // ===================== recording =====================

    /** Stores the AI calls a run (or a service) reported: model, tokens, masking, tool calls, outcome and a hash of the prompt; never the prompt itself. */
    void record(Map<String, Object> run, List<?> calls) {
        String runId = run.get("id") == null ? null : String.valueOf(run.get("id"));
        Map<String, Map<String, Object>> prices = null;   // the connections' prices and currency, read once for the run's calls
        boolean keepContent = cr.platform.intSetting("ai_log_content") == 1;
        for (Object o : calls) {
            if (!(o instanceof Map<?, ?> c)) continue;
            Instant ts;
            try { ts = Instant.parse(String.valueOf(c.get("ts"))); } catch (RuntimeException e) { ts = now(); }
            String callId = id("ai");
            // full logging (item 4n, off at first): the masked prompt and answer, kept beside the record, removed with it
            if (c.get("content") instanceof Map<?, ?> content && keepContent) {
                try {
                    Path dir = contentDir();
                    Files.createDirectories(dir);
                    Files.writeString(dir.resolve(callId + ".json"), JsonLite.write(content), StandardCharsets.UTF_8);
                } catch (IOException ignored) { /* the record itself is still kept */ }
            }
            // Phase 4.11c (Q18): the cost is worked out here from the connection's prices, which runners never get; a
            // figure a runner sends is not taken. AG5: the currency it is in is kept with it.
            String connection = cut(c.get("connection"), 60), currency = null;
            Double cost = null;
            if (connection != null) {
                if (prices == null) {
                    prices = new HashMap<>();
                    for (Map<String, Object> p : cr.db.query("SELECT name, price_in_per_1k, price_out_per_1k, currency FROM model_connections")) prices.put(String.valueOf(p.get("name")), p);
                }
                Map<String, Object> p = prices.get(connection);
                if (p != null) {
                    cost = AiGateway.cost(p, c.get("input_tokens"), c.get("output_tokens"));
                    currency = p.get("currency") instanceof String cur && !cur.isBlank() ? cur : null;
                }
            }
            // the step the call came from, and the sub-run (a child agent or an AI agent's tool run) when it is not the run itself
            String subRun = c.get("run_id") instanceof String rid && !rid.isBlank() && !rid.equals(runId) ? cut(rid, 200) : null;
            String outcome = c.get("outcome") instanceof String oc && OUTCOMES.contains(oc) ? oc : "success";
            cr.db.update("INSERT INTO ai_calls (id, run_id, bot_path, requested_by, ts, purpose, provider, model, input_tokens, output_tokens, latency_ms, masked, tool_calls, prompt_sha256, connection, "
                            + "caller, document_id, process_id, pages, cost, alias, step_id, sub_run_id, currency, outcome, error_code, attempt) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)", callId, runId, run.get("bot_path"), run.get("requested_by"), ts,
                    cut(c.get("purpose"), 80), cut(c.get("provider"), 40), cut(c.get("model"), 200), num(c.get("input_tokens")), num(c.get("output_tokens")),
                    c.get("latency_ms") instanceof Number n ? n.longValue() : null, maskedText(c.get("masked")),
                    c.get("tool_calls") == null ? null : cut(JsonLite.write(c.get("tool_calls")), 2000), cut(c.get("prompt_sha256"), 64),
                    connection, cut(c.get("caller"), 60), cut(c.get("document_id"), 80), cut(c.get("process_id"), 80), num(c.get("pages")),
                    cost == null ? null : java.math.BigDecimal.valueOf(cost), cut(c.get("alias"), 60), cut(c.get("step_id"), 200), subRun,
                    currency, outcome, outcome.equals("success") ? null : cut(c.get("error_code"), 60), num(c.get("attempt")));
        }
    }

    /** AG4: what was masked as JSON ({"email": 2}), or null when nothing was. */
    static String maskedText(Object masked) {
        if (masked == null) return null;
        if (masked instanceof Map<?, ?> m) {
            if (m.isEmpty()) return null;
            return cut(JsonLite.write(m), 1000);
        }
        if (masked instanceof List<?> l) return l.isEmpty() ? null : cut(JsonLite.write(l), 1000);
        String s = String.valueOf(masked).trim();
        return s.isEmpty() || s.equals("{}") || s.equals("[]") ? null : cut(s, 1000);
    }

    // ===================== who sees what =====================

    /** The period: from and to (ISO times or dates), or the last days (30, at most 365) up to now. */
    static Instant[] period(Map<String, String> q) {
        int days = Math.max(1, Math.min(365, intOr(q.get("days"), 30)));
        Instant until = q.get("to") == null || q.get("to").isBlank() ? now() : instant(q.get("to"), true);
        Instant since = q.get("from") == null || q.get("from").isBlank() ? until.minus(Duration.ofDays(days)) : instant(q.get("from"), false);
        if (since.isAfter(until)) throw new OoaException("CR.BAD_INPUT", "The start of the period is after its end", "Choose a start before the end of the period.");
        return new Instant[] { since, until };
    }

    /**
     * AG1: the condition on ai_calls for this person and period (params added in order): only calls of agents in folders
     * they may view; calls outside a run only for people who may see every folder. Null scope: everything.
     */
    private String scope(User by, List<Object> p) {
        String folders = cr.folders.scopeClause(by, "view", "bot_path", p);
        return folders == null ? null : "run_id IS NOT NULL AND " + folders;
    }

    /** True when nothing is hidden from the person (every folder, and calls outside runs). */
    boolean seesAll(User by) { return cr.folders.scopeClause(by, "view", "bot_path", new ArrayList<>()) == null; }

    /** The WHERE part for the period, the person's folders and the list's filters (AG8): agent, folder, model, connection, user, purpose, outcome, text. */
    private String filters(User by, Map<String, String> q, Instant since, Instant until, List<Object> p) {
        StringBuilder w = new StringBuilder("ts >= ? AND ts < ?");
        p.add(since); p.add(until);
        String scope = scope(by, p);
        if (scope != null) w.append(" AND ").append(scope);
        for (String[] f : new String[][] { { "agent", "bot_path" }, { "model", "model" }, { "connection", "connection" }, { "user", "requested_by" }, { "purpose", "purpose" } }) {
            String v = q.get(f[0]);
            if (v != null && !v.isBlank()) { w.append(" AND ").append(f[1]).append(" = ?"); p.add(v.strip()); }
        }
        String folder = q.get("folder");
        if (folder != null && !folder.isBlank()) {
            String f = folder.strip().replaceAll("^/+|/+$", "");
            w.append(" AND bot_path LIKE ? ESCAPE '!'");
            p.add(f.replace("!", "!!").replace("%", "!%").replace("_", "!_").replace("[", "![") + "/%");
        }
        String outcome = q.get("outcome");
        if (outcome != null && !outcome.isBlank()) {
            List<String> marks = new ArrayList<>();
            for (String o : outcome.split(",")) {
                String t = o.strip();
                if (!OUTCOMES.contains(t)) throw new OoaException("CR.BAD_INPUT", "An outcome is success, failed or blocked, not '" + t + "'", "Choose success, failed or blocked.");
                marks.add("?"); p.add(t);
            }
            w.append(" AND COALESCE(outcome, 'success') IN (").append(String.join(", ", marks)).append(")");
        }
        String text = q.get("q");
        if (text != null && !text.isBlank()) {
            String like = Platform.likeAny(text);
            w.append(" AND (LOWER(bot_path) LIKE ? ESCAPE '!' OR LOWER(requested_by) LIKE ? ESCAPE '!' OR LOWER(purpose) LIKE ? ESCAPE '!' OR LOWER(model) LIKE ? ESCAPE '!' "
                    + "OR LOWER(error_code) LIKE ? ESCAPE '!')");
            for (int i = 0; i < 5; i++) p.add(like);
        }
        return w.toString();
    }

    // ===================== the page =====================

    /** Totals, by model (with outcomes), by agent and by person (top 20 and the rest), guardrails, budget, the logging state and the first calls. */
    public Map<String, Object> overview(User by, Map<String, String> q) {
        cr.require(by, "audit.view", "view AI governance");
        Instant[] per = period(q);
        Instant since = per[0], until = per[1];
        List<Object> p = new ArrayList<>();
        String where = filters(by, q, since, until, p);
        Map<String, Object> totals = newRow();
        totals.put("masked_calls", 0L); totals.put("tool_calls", 0L);
        long latSum = 0, latN = 0;
        Map<String, Map<String, Object>> models = new LinkedHashMap<>();
        // one grouped read gives the totals and the models (AG12)
        for (Map<String, Object> r : cr.db.query("SELECT provider, model, outcome, currency, COUNT(*) AS n, SUM(input_tokens) AS tin, SUM(output_tokens) AS tout, SUM(latency_ms) AS lat, "
                + "COUNT(latency_ms) AS latn, SUM(cost) AS c, SUM(CASE WHEN masked IS NOT NULL AND masked NOT IN ('{}', '[]', '') THEN 1 ELSE 0 END) AS masked, "
                + "SUM(CASE WHEN tool_calls IS NOT NULL AND tool_calls <> '[]' THEN 1 ELSE 0 END) AS tools FROM ai_calls WHERE " + where
                + " GROUP BY provider, model, outcome, currency", p.toArray())) {
            Map<String, Object> m = models.computeIfAbsent(r.get("provider") + "\u0000" + r.get("model"), k -> {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("provider", r.get("provider")); row.put("model", r.get("model"));
                row.putAll(newRow()); row.put("lat", 0L); row.put("latn", 0L);
                return row;
            });
            add(totals, r); add(m, r);
            totals.put("masked_calls", (Long) totals.get("masked_calls") + lng(r.get("masked")));
            totals.put("tool_calls", (Long) totals.get("tool_calls") + lng(r.get("tools")));
            latSum += lng(r.get("lat")); latN += lng(r.get("latn"));
            m.put("lat", (Long) m.get("lat") + lng(r.get("lat"))); m.put("latn", (Long) m.get("latn") + lng(r.get("latn")));
        }
        totals.put("avg_latency_ms", latN == 0 ? null : Math.round((double) latSum / latN));
        rate(totals);
        List<Map<String, Object>> byModel = new ArrayList<>(models.values());
        for (Map<String, Object> m : byModel) {
            long n = (Long) m.remove("latn"), lat = (Long) m.remove("lat");
            m.put("avg_latency_ms", n == 0 ? null : Math.round((double) lat / n));
            rate(m);
        }
        byModel.sort((a, b) -> Long.compare((Long) b.get("calls"), (Long) a.get("calls")));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totals", totals);
        out.put("by_model", byModel);
        out.put("by_agent", grouped(where, p, "bot_path", "Other agents"));
        out.put("by_user", grouped(where, p, "requested_by", "Other people"));
        out.put("guardrails", guardrails(by, where, p, since, until));
        out.put("facets", facets(by, since, until));
        out.put("budget", seesAll(by) ? budget() : null);
        Map<String, Object> logging = new LinkedHashMap<>();
        logging.put("full", cr.platform.intSetting("ai_log_content") == 1);
        logging.put("content_days", cr.platform.intSetting("ai_content_retention_days"));
        logging.put("calls_days", cr.platform.intSetting("ai_call_retention_days"));
        logging.put("may_see_content", cr.can(by, "ai_prompts.view"));
        out.put("logging", logging);
        out.put("all_folders", seesAll(by));
        Map<String, String> first = new HashMap<>(q);
        first.put("limit", String.valueOf(FIRST_PAGE)); first.put("offset", "0"); first.remove("sort");
        Map<String, Object> calls = calls(by, first);
        out.put("recent", calls.get("calls"));
        out.put("calls_total", calls.get("total"));
        out.put("days", Math.max(1, Math.min(365, intOr(q.get("days"), 30))));
        out.put("from", since.toString());
        out.put("to", until.toString());
        return out;
    }

    /** One page of calls (AG6): newest first unless sorted, with the total matching. */
    public Map<String, Object> calls(User by, Map<String, String> q) {
        cr.require(by, "audit.view", "view AI governance");
        Instant[] per = period(q);
        List<Object> p = new ArrayList<>();
        String where = filters(by, q, per[0], per[1], p);
        long total = lng(cr.db.one("SELECT COUNT(*) AS n FROM ai_calls WHERE " + where, p.toArray()).get("n"));
        int limit = Math.max(1, Math.min(PAGE_MAX, intOr(q.get("limit"), FIRST_PAGE))), offset = Math.max(0, intOr(q.get("offset"), 0));
        List<Object> page = new ArrayList<>(p);
        page.add(limit); page.add(offset);
        where = where + " ORDER BY " + order(q.get("sort")) + " LIMIT ? OFFSET ?";
        boolean content = cr.can(by, "ai_prompts.view");
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> r : cr.db.query("SELECT " + CALL_COLUMNS + " FROM ai_calls WHERE " + where, page.toArray())) rows.add(callRow(r, content));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("calls", rows);
        out.put("total", total);
        return out;
    }

    /** AG2: the calls the filters find over the whole period as CSV (at most 100,000, newest first); needs audit.export and is audited. */
    public String csv(User by, Map<String, String> q, String ip) {
        cr.require(by, "audit.export", "export AI calls");
        Instant[] per = period(q);
        List<Object> p = new ArrayList<>();
        String where = filters(by, q, per[0], per[1], p);
        long matching = lng(cr.db.one("SELECT COUNT(*) AS n FROM ai_calls WHERE " + where, p.toArray()).get("n"));
        StringBuilder sb = new StringBuilder(Platform.Csv.row(List.of("time", "agent", "user", "purpose", "provider", "model", "connection", "outcome", "error_code", "attempt",
                "input_tokens", "output_tokens", "latency_ms", "cost", "currency", "masked", "tools_used", "prompt_sha256", "run_id", "step_id")));
        List<Object> page = new ArrayList<>(p);
        page.add(CSV_MAX);
        where = where + " ORDER BY ts DESC, id DESC LIMIT ?";
        int n = 0;
        for (Map<String, Object> r : cr.db.query("SELECT " + CALL_COLUMNS + " FROM ai_calls WHERE " + where, page.toArray())) {
            Map<String, Object> c = callRow(r, false);
            sb.append(Platform.Csv.row(List.of(text(c.get("ts")), text(c.get("bot_path")), text(c.get("requested_by")), text(c.get("purpose")), text(c.get("provider")),
                    text(c.get("model")), text(c.get("connection")), text(c.get("outcome")), text(c.get("error_code")), text(c.get("attempt")), text(c.get("input_tokens")),
                    text(c.get("output_tokens")), text(c.get("latency_ms")), text(c.get("cost")), text(c.get("currency")), maskedWords(c.get("masked")),
                    c.get("tool_calls") instanceof List<?> l ? String.join(" ", l.stream().map(String::valueOf).toList()) : text(c.get("tool_calls")),
                    text(c.get("prompt_sha256")), text(c.get("run_id")), text(c.get("step_id")))));
            n++;
        }
        Map<String, Object> det = new LinkedHashMap<>();
        det.put("records", n); det.put("from", per[0].toString()); det.put("to", per[1].toString());
        Map<String, String> f = new TreeMap<>(q);
        f.keySet().removeAll(List.of("limit", "offset", "from", "to"));
        det.put("filters", f);
        if (matching > n) { det.put("cut_at", CSV_MAX); det.put("matching", matching); }
        cr.audit.record(by.username(), "ai.calls_export", "ai", null, det, "ok", ip);
        return sb.toString();
    }

    /** AG3: the prompt and answer full logging kept for one call; needs ai_prompts.view and the call's folder; audited. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> content(User by, String callId, String ip) {
        cr.require(by, "ai_prompts.view", "see the prompts and answers of AI calls");
        if (callId == null || !callId.matches("^ai_[0-9a-f]{16}$")) throw notFound("The AI call");
        Map<String, Object> c = cr.db.one("SELECT id, run_id, bot_path FROM ai_calls WHERE id = ?", callId);
        if (c == null) throw notFound("The AI call");
        if (c.get("run_id") == null ? !seesAll(by) : !cr.folders.mayView(by, String.valueOf(c.get("bot_path")))) throw notFound("The AI call");
        Path f = contentDir().resolve(callId + ".json");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", callId);
        if (Files.isRegularFile(f)) {
            try { out.put("content", JsonLite.parse(Files.readString(f, StandardCharsets.UTF_8))); }
            catch (IOException | RuntimeException e) { out.put("content", null); }
        } else out.put("content", null);
        cr.audit.record(by.username(), "ai.content_view", "ai_call", callId, Map.of("found", out.get("content") != null), "ok", ip);
        return out;
    }

    // ===================== keeping =====================

    Path contentDir() { return cr.dataDir.resolve("ai-content"); }

    /** AG3: prompt and answer files older than ai_content_retention_days are removed (0: kept as long as the call). Answers how many. */
    int purgeContent() {
        int days = cr.platform.intSetting("ai_content_retention_days");
        Path dir = contentDir();
        if (days <= 0 || !Files.isDirectory(dir)) return 0;
        long before = now().minus(Duration.ofDays(days)).toEpochMilli();
        int n = 0;
        try (var files = Files.list(dir)) {
            for (Path f : files.toList())
                try { if (f.getFileName().toString().endsWith(".json") && Files.getLastModifiedTime(f).toMillis() < before && Files.deleteIfExists(f)) n++; } catch (IOException ignored) { }
        } catch (IOException ignored) { }
        if (n > 0) cr.audit.record("system", "ai.content_purged", "ai", null, Map.of("removed", n, "days", days), "ok", null);
        return n;
    }

    /** AG3: the prompt and answer files of the runs a run purge is about to remove (finished before cut). */
    void purgeContentOfRuns(Instant cut) {
        Path dir = contentDir();
        if (!Files.isDirectory(dir)) return;
        for (Map<String, Object> r : cr.db.query("SELECT c.id FROM ai_calls c JOIN runs r ON r.id = c.run_id WHERE r.finished < ? AND r.status IN ('success', 'failed', 'stopped')", cut))
            try { Files.deleteIfExists(dir.resolve(r.get("id") + ".json")); } catch (IOException ignored) { }
    }

    // ===================== parts of the page =====================

    /** Calls, tokens, outcomes and cost per currency grouped by one column: the top 20 by calls, then one row for the rest (AG6). */
    private List<Map<String, Object>> grouped(String where, List<Object> p, String column, String others) {
        Map<String, Map<String, Object>> rows = new LinkedHashMap<>();
        String sql = "bot_path".equals(column)
                ? "SELECT bot_path AS k, outcome, currency, COUNT(*) AS n, SUM(input_tokens) AS tin, SUM(output_tokens) AS tout, SUM(cost) AS c FROM ai_calls WHERE " + where + " GROUP BY bot_path, outcome, currency"
                : "SELECT requested_by AS k, outcome, currency, COUNT(*) AS n, SUM(input_tokens) AS tin, SUM(output_tokens) AS tout, SUM(cost) AS c FROM ai_calls WHERE " + where + " GROUP BY requested_by, outcome, currency";
        for (Map<String, Object> r : cr.db.query(sql, p.toArray())) {
            Map<String, Object> row = rows.computeIfAbsent(String.valueOf(r.get("k")), k -> { Map<String, Object> x = new LinkedHashMap<>(); x.put(column, r.get("k")); x.putAll(newRow()); return x; });
            add(row, r);
        }
        List<Map<String, Object>> all = new ArrayList<>(rows.values());
        all.sort((a, b) -> Long.compare((Long) b.get("calls"), (Long) a.get("calls")));
        List<Map<String, Object>> out = new ArrayList<>(all.subList(0, Math.min(TOP, all.size())));
        if (all.size() > TOP) {
            Map<String, Object> rest = new LinkedHashMap<>();
            rest.put(column, null); rest.put("other", true); rest.put("label", others); rest.put("count", all.size() - TOP);
            rest.putAll(newRow());
            for (Map<String, Object> r : all.subList(TOP, all.size())) merge(rest, r);
            out.add(rest);
        }
        for (Map<String, Object> r : out) { r.put("tokens", (Long) r.get("input_tokens") + (Long) r.get("output_tokens")); rate(r); }
        return out;
    }

    /** AG10: what the guardrails did in the period: calls blocked, calls with personal data masked (by kind), steps stopped and approvals asked or refused. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> guardrails(User by, String where, List<Object> p, Instant since, Instant until) {
        Map<String, Long> kinds = new TreeMap<>();
        long maskedCalls = 0;
        // grouped by the masked text: few distinct values, not one row per call
        for (Map<String, Object> r : cr.db.query("SELECT masked, COUNT(*) AS n FROM ai_calls WHERE " + where + " AND masked IS NOT NULL GROUP BY masked", p.toArray())) {
            Object m;
            try { m = JsonLite.parse(String.valueOf(r.get("masked"))); } catch (RuntimeException e) { continue; }
            long n = lng(r.get("n"));
            if (m instanceof Map<?, ?> mm && !mm.isEmpty()) {
                maskedCalls += n;
                for (var e : ((Map<String, Object>) mm).entrySet()) if (e.getValue() instanceof Number k) kinds.merge(e.getKey(), k.longValue() * n, Long::sum);
            } else if (m instanceof List<?> l && !l.isEmpty()) {   // the older form: a list of kinds
                maskedCalls += n;
                for (Object k : l) kinds.merge(String.valueOf(k), n, Long::sum);
            }
        }
        long blocked = 0;
        Map<String, Long> blockedBy = new TreeMap<>();
        for (Map<String, Object> r : cr.db.query("SELECT error_code, COUNT(*) AS n FROM ai_calls WHERE " + where + " AND outcome = 'blocked' GROUP BY error_code", p.toArray())) {
            blocked += lng(r.get("n"));
            blockedBy.merge(r.get("error_code") == null ? "" : String.valueOf(r.get("error_code")), lng(r.get("n")), Long::sum);
        }
        long stopped = stoppedSteps(by, since, until);
        Map<String, Object> g = new LinkedHashMap<>();
        g.put("blocked_calls", blocked);
        g.put("blocked_by_code", blockedBy);
        g.put("masked_calls", maskedCalls);
        g.put("masked_by_kind", kinds);
        g.put("steps_stopped", stopped);
        g.put("approvals", approvals(by, since, until));
        return g;
    }

    /** The title an AI agent step gives the approval it asks for (AiAgentPackage.approve): "AI agent: allow TOOL?". */
    static final String APPROVAL_TITLE = "AI agent: allow ";

    /**
     * AG10: approvals AI agent steps asked for in the period, in the person's folders: asked, approved, refused and
     * not answered (waiting, expired or cancelled). A task is an AI step's approval when it is an approval titled
     * "AI agent: allow ..." whose data names the tool; the agent is the one the task's data names (_agent).
     * tasks_link: the person sees every task in the Task inbox (users.manage), so the counts can link to it.
     */
    private Map<String, Object> approvals(User by, Instant since, Instant until) {
        boolean all = seesAll(by);
        long asked = 0, approved = 0, refused = 0;
        for (Map<String, Object> r : cr.db.query("SELECT status, outcome, data FROM human_tasks WHERE kind = 'approval' AND created >= ? AND created < ? AND title LIKE ?",
                since, until, APPROVAL_TITLE + "%")) {
            Object d;
            try { d = r.get("data") == null ? null : JsonLite.parse(String.valueOf(r.get("data"))); } catch (RuntimeException e) { continue; }
            if (!(d instanceof Map<?, ?> m) || m.get("tool") == null) continue;
            String agent = m.get("_agent") instanceof String s ? s : null;
            if (!all && (agent == null || !cr.folders.mayView(by, agent))) continue;
            asked++;
            if ("completed".equals(r.get("status"))) {
                if ("approved".equals(r.get("outcome"))) approved++;
                else if ("rejected".equals(r.get("outcome"))) refused++;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("asked", asked);
        out.put("approved", approved);
        out.put("refused", refused);
        out.put("unanswered", asked - approved - refused);
        out.put("tasks_link", cr.can(by, "users.manage"));
        return out;
    }

    /** Steps a guardrail stopped: failed runs in the person's folders, in the period, whose error is a stop code. */
    private long stoppedSteps(User by, Instant since, Instant until) {
        List<Object> p = new ArrayList<>(List.of(since, until));
        StringBuilder codes = new StringBuilder();
        for (String c : STOP_CODES) { codes.append(codes.length() == 0 ? "" : " OR ").append("error LIKE ?"); p.add("%\"" + c + "\"%"); }
        String scope = cr.folders.scopeClause(by, "view", "bot_path", p);
        String where = "status = 'failed' AND created >= ? AND created < ? AND error IS NOT NULL AND (" + codes + ")" + (scope == null ? "" : " AND " + scope);
        return lng(cr.db.one("SELECT COUNT(*) AS n FROM runs WHERE " + where, p.toArray()).get("n"));
    }

    /** The values the list can be filtered by in the period (in the person's folders), most used first. */
    private Map<String, Object> facets(User by, Instant since, Instant until) {
        Map<String, Object> f = new LinkedHashMap<>();
        for (String[] k : new String[][] { { "models", "model" }, { "connections", "connection" }, { "users", "requested_by" }, { "purposes", "purpose" }, { "agents", "bot_path" } }) {
            List<Object> p = new ArrayList<>(List.of(since, until));
            String scope = scope(by, p);
            String where = "ts >= ? AND ts < ?" + (scope == null ? "" : " AND " + scope);
            String sql = switch (k[1]) {
                case "model" -> "SELECT model AS v, COUNT(*) AS n FROM ai_calls WHERE " + where + " AND model IS NOT NULL GROUP BY model ORDER BY n DESC";
                case "connection" -> "SELECT connection AS v, COUNT(*) AS n FROM ai_calls WHERE " + where + " AND connection IS NOT NULL GROUP BY connection ORDER BY n DESC";
                case "requested_by" -> "SELECT requested_by AS v, COUNT(*) AS n FROM ai_calls WHERE " + where + " AND requested_by IS NOT NULL GROUP BY requested_by ORDER BY n DESC";
                case "purpose" -> "SELECT purpose AS v, COUNT(*) AS n FROM ai_calls WHERE " + where + " AND purpose IS NOT NULL GROUP BY purpose ORDER BY n DESC";
                default -> "SELECT bot_path AS v, COUNT(*) AS n FROM ai_calls WHERE " + where + " AND bot_path IS NOT NULL GROUP BY bot_path ORDER BY n DESC";
            };
            List<String> vals = new ArrayList<>();
            for (Map<String, Object> r : cr.db.query(sql, p.toArray())) { if (vals.size() >= FACETS) break; vals.add(String.valueOf(r.get("v"))); }
            f.put(k[0], vals);
        }
        return f;
    }

    /**
     * AG9: this month's use of each model connection with a budget, money or a retirement date: tokens used and the
     * share of the budget, the forecast to the month's end at this month's pace, money per currency, and whether the
     * model retires soon. Budget months run in UTC (the zone is in the answer).
     */
    Map<String, Object> budget() {
        ZonedDateTime nowZ = ZonedDateTime.now(ZoneOffset.UTC);
        ZonedDateTime start = nowZ.toLocalDate().withDayOfMonth(1).atStartOfDay(ZoneOffset.UTC);
        ZonedDateTime next = start.plusMonths(1);
        double elapsed = Math.max(1e-6, (double) Duration.between(start, nowZ).toMillis() / Duration.between(start, next).toMillis());
        Map<String, Long> used = new HashMap<>();
        Map<String, Map<String, Double>> money = new HashMap<>();
        for (Map<String, Object> r : cr.db.query("SELECT connection, currency, SUM(COALESCE(input_tokens, 0) + COALESCE(output_tokens, 0)) AS t, SUM(cost) AS c FROM ai_calls "
                + "WHERE ts >= ? AND connection IS NOT NULL GROUP BY connection, currency", start.toInstant())) {
            String name = String.valueOf(r.get("connection"));
            used.merge(name, lng(r.get("t")), Long::sum);
            if (r.get("c") instanceof Number c)
                money.computeIfAbsent(name, k -> new LinkedHashMap<>()).merge(r.get("currency") == null ? "" : String.valueOf(r.get("currency")), c.doubleValue(), (a, b) -> round6(a + b));
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> c : cr.db.query("SELECT name, provider, model, monthly_tokens, retires_on FROM model_connections ORDER BY name")) {
            String name = String.valueOf(c.get("name"));
            long budget = c.get("monthly_tokens") instanceof Number n ? n.longValue() : 0, u = used.getOrDefault(name, 0L);
            String retires = c.get("retires_on") instanceof String s && !s.isBlank() ? s : null;
            boolean retiring = cr.aiGateway.retiring(retires);
            if (budget <= 0 && u == 0 && !retiring) continue;
            long forecast = Math.round(u / elapsed);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("connection", name); row.put("provider", c.get("provider")); row.put("model", c.get("model"));
            row.put("monthly_tokens", budget > 0 ? budget : null);
            row.put("used_tokens", u);
            row.put("used_pct", budget > 0 ? Math.round(u * 1000.0 / budget) / 10.0 : null);
            row.put("forecast_tokens", forecast);
            row.put("forecast_pct", budget > 0 ? Math.round(forecast * 1000.0 / budget) / 10.0 : null);
            row.put("cost", money.getOrDefault(name, Map.of()));
            row.put("retires_on", retires);
            row.put("retiring", retiring);
            rows.add(row);
        }
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("zone", BUDGET_ZONE);
        b.put("month", start.toLocalDate().toString().substring(0, 7));
        b.put("month_start", start.toInstant().toString());
        b.put("month_end", next.toInstant().toString());
        b.put("connections", rows);
        return b;
    }

    // ===================== helpers =====================

    private static String order(String sort) {
        if (sort == null || sort.isBlank()) return "ts DESC, id DESC";
        boolean desc = sort.startsWith("-");
        String col = SORTS.get(desc ? sort.substring(1) : sort);
        if (col == null) throw new OoaException("CR.BAD_INPUT", "Calls sort by " + String.join(", ", new TreeSet<>(SORTS.keySet())) + ", not " + sort, "Choose one of the column names, with - for the other way round.");
        return col + (desc ? " DESC" : " ASC") + (col.equals("ts") ? ", id DESC" : ", ts DESC, id DESC");   // a column is named once: SQL Server refuses it twice
    }

    /** A call as the page shows it: masked and tools as lists or maps, cost as a number, outcome named. */
    private Map<String, Object> callRow(Map<String, Object> r, boolean content) {
        Map<String, Object> row = new LinkedHashMap<>(r);
        if (r.get("cost") instanceof Number c) row.put("cost", c.doubleValue());
        if (r.get("cost") != null) row.put("currency", r.get("currency") == null ? "" : r.get("currency"));
        row.put("outcome", r.get("outcome") == null ? "success" : r.get("outcome"));
        for (String k : List.of("masked", "tool_calls"))
            if (r.get(k) instanceof String s && !s.isBlank()) { try { row.put(k, JsonLite.parse(s)); } catch (RuntimeException ignored) { } }
        Object m = row.get("masked");
        if (m instanceof Map<?, ?> mm && mm.isEmpty() || m instanceof List<?> l && l.isEmpty() || "{}".equals(m) || "[]".equals(m)) row.put("masked", null);
        if (content && r.get("id") != null) row.put("has_content", Files.isRegularFile(contentDir().resolve(r.get("id") + ".json")));
        return row;
    }

    /** "Email 2, Name 1" from {"email": 2, "name": 1} (or a list of kinds). */
    @SuppressWarnings("unchecked")
    static String maskedWords(Object masked) {
        if (masked instanceof Map<?, ?> m) {
            List<String> parts = new ArrayList<>();
            for (var e : ((Map<String, Object>) m).entrySet()) parts.add(kindName(e.getKey()) + " " + e.getValue());
            return String.join(", ", parts);
        }
        if (masked instanceof List<?> l) return String.join(", ", l.stream().map(k -> kindName(String.valueOf(k))).toList());
        return masked == null ? "" : String.valueOf(masked);
    }

    static String kindName(String k) {
        String s = k.replace('_', ' ').toLowerCase(Locale.ROOT).strip();
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static Map<String, Object> newRow() {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("calls", 0L); r.put("success", 0L); r.put("failed", 0L); r.put("blocked", 0L);
        r.put("input_tokens", 0L); r.put("output_tokens", 0L); r.put("cost", new LinkedHashMap<String, Double>());
        return r;
    }

    /** Adds one grouped row (n, tin, tout, c, outcome, currency) to a figures row. */
    @SuppressWarnings("unchecked")
    private static void add(Map<String, Object> row, Map<String, Object> r) {
        long n = lng(r.get("n"));
        row.put("calls", (Long) row.get("calls") + n);
        String outcome = r.get("outcome") instanceof String o && OUTCOMES.contains(o) ? o : "success";
        row.put(outcome, (Long) row.get(outcome) + n);
        row.put("input_tokens", (Long) row.get("input_tokens") + lng(r.get("tin")));
        row.put("output_tokens", (Long) row.get("output_tokens") + lng(r.get("tout")));
        if (r.get("c") instanceof Number c)
            ((Map<String, Double>) row.get("cost")).merge(r.get("currency") == null ? "" : String.valueOf(r.get("currency")), c.doubleValue(), (a, b) -> round6(a + b));
    }

    @SuppressWarnings("unchecked")
    private static void merge(Map<String, Object> into, Map<String, Object> from) {
        for (String k : List.of("calls", "success", "failed", "blocked", "input_tokens", "output_tokens")) into.put(k, (Long) into.get(k) + (Long) from.get(k));
        for (var e : ((Map<String, Double>) from.get("cost")).entrySet()) ((Map<String, Double>) into.get("cost")).merge(e.getKey(), e.getValue(), (a, b) -> round6(a + b));
    }

    /** The share of calls that failed (blocked calls are counted apart). */
    private static void rate(Map<String, Object> row) {
        long calls = (Long) row.get("calls");
        row.put("error_rate", calls == 0 ? null : Math.round((Long) row.get("failed") * 1000.0 / calls) / 1000.0);
    }

    private static double round6(double v) { return Math.round(v * 1_000_000) / 1_000_000.0; }
    private static long lng(Object v) { return v instanceof Number n ? n.longValue() : 0; }
    private static String text(Object v) { return v == null ? "" : String.valueOf(v); }
    private static String cut(Object v, int max) { if (v == null) return null; String s = String.valueOf(v); return s.length() > max ? s.substring(0, max) : s; }
    private static Integer num(Object v) { return v instanceof Number n ? n.intValue() : null; }
}
