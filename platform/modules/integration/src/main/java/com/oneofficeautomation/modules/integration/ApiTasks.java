package com.oneofficeautomation.modules.integration;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import static com.oneofficeautomation.controlroom.module.ModuleContext.*;

/**
 * Agent APIs: an agent behind its own address and token, for other systems to call like a web service. A call runs the
 * agent's live version on its runner (or the least busy runner of its pool) as the API's owner, waits for the result up
 * to the task's time limit and answers with the outputs. When the limit passes, many calls are already waiting, or the
 * caller asks for it (async), the answer is 202 with the run id and a poll address, and the caller asks again with the
 * same token. The token is shown once, stored as a hash, can be replaced (the old one may keep working for a while)
 * and works only for its own task.
 *
 * Run review part 2 (21 Dec 2026): every action needs Run on the agent's folder and the list shows only what the person
 * may see (A1); New token and Delete are asked first with a reason, a new token may overlap the old one (A2); a token
 * may expire, calls may be limited to caller addresses and to calls per minute (A3); an Idempotency-Key returns the
 * run an earlier call started (A4); name, runner, wait and owner change in place (A5, A7); every call, refused ones
 * with their reason, is kept for the History tab (A6); waiting calls wake when their run ends (A8); audit with names,
 * bulk on/off/delete (A9).
 */
public final class ApiTasks {
    public static final int MAX_WAIT_SECONDS = 300;
    /** How long an Idempotency-Key returns the run of the first call with it. */
    public static final Duration KEY_KEPT = Duration.ofHours(24);
    /** How long the call history is kept. */
    public static final Duration HISTORY_KEPT = Duration.ofDays(90);
    /** The longest overlap in which the old token keeps working after a new one is made (7 days). */
    public static final int MAX_OVERLAP_MINUTES = 7 * 24 * 60;
    /** Calls that wait for their result at the same time; more get 202 at once (the HTTP server has 16 threads). */
    private final Semaphore waiting = new Semaphore(8);
    /** Run id -> the wake-up of the calls waiting for it; the run's end counts it down (A8: no tight polling). */
    private final Map<String, CountDownLatch> ends = new ConcurrentHashMap<>();
    /** One call at a time looks up and records an Idempotency-Key, so two retries cannot both start a run. */
    private final Object keys = new Object();
    private final ModuleContext ctx;
    private final Db db;

    public ApiTasks(ModuleContext ctx) { this.ctx = ctx; this.db = ctx.db(); }

    // ------------------------------------------------------------------ the console's side

    /** The Agent APIs of folders the person may see (A1). */
    public List<Map<String, Object>> list(User by) {
        ctx.require(by, "apitasks.manage", "manage Agent APIs");
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Boolean> active = new HashMap<>();
        for (Map<String, Object> t : db.query("SELECT * FROM api_tasks ORDER BY name")) {
            if (!ctx.mayView(by, (String) t.get("bot_path"))) continue;
            out.add(view(t, active));
        }
        return out;
    }

    /** One Agent API as the console shows it: never its token hashes. */
    Map<String, Object> view(Map<String, Object> t, Map<String, Boolean> active) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (String k : List.of("id", "name", "bot_path", "device_id", "pool_id", "timeout_seconds", "enabled", "created", "updated", "updated_by", "last_used", "per_minute"))
            m.put(k, t.get(k));
        String owner = (String) t.get("created_by");
        m.put("calls", t.get("calls") == null ? 0 : t.get("calls"));
        m.put("refused", t.get("refused") == null ? 0 : t.get("refused"));
        m.put("owner", owner);
        m.put("created_by", t.get("made_by") != null ? t.get("made_by") : owner);
        m.put("owner_enabled", active.computeIfAbsent(owner, o -> ctx.activeUser(o) != null));
        m.put("folder", ModuleContext.folderOf((String) t.get("bot_path")));
        m.put("url", "/api/apitasks/" + t.get("id") + "/run");
        m.put("serverless", ModuleContext.SERVERLESS_DEVICE.equals(t.get("device_id")));
        Instant exp = instantOf(t.get("token_expires")), old = instantOf(t.get("old_token_until"));
        m.put("token_expires", exp == null ? null : exp.toString());
        m.put("token_expired", exp != null && !exp.isAfter(now()));
        m.put("old_token_until", old != null && old.isAfter(now()) ? old.toString() : null);
        m.put("allow_from", addresses(t.get("allow_from")));
        return m;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> create(User by, Map<String, Object> b, String ip) {
        ctx.require(by, "apitasks.manage", "manage Agent APIs");
        ctx.require(by, "runs.start", "start runs");
        String name = name(b.get("name"));
        String path = (String) b.get("bot_path");
        if (path == null || !path.endsWith(".flow.json")) throw new OoaException("CR.BAD_INPUT", "Choose an agent");
        ctx.agentContent(path, "production");
        ctx.requirePathAccess(by, path, "run", "make Agent APIs for agents");
        String[] where = where(b, path);
        int timeout = timeout(b.get("timeout_seconds"), 60);
        Instant expires = b.get("token_expires") == null ? null : future(b.get("token_expires"));
        String allow = allowText(b.get("allow_from"));
        int perMinute = perMinute(b.get("per_minute"));
        String id = id("task"), token = newTokenText();
        db.update("INSERT INTO api_tasks (id, name, bot_path, device_id, pool_id, token_hash, timeout_seconds, enabled, created_by, created, calls, made_by, token_expires, allow_from, per_minute, refused) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id, name, path, where[0], where[1], ModuleContext.sha256(token), timeout, true, by.username(), now(), 0, by.username(), expires, allow, perMinute, 0);
        ctx.audit(by.username(), "apitask.create", "apitask", id, Map.of("name", name, "bot", path), "ok", ip);
        return Map.of("id", id, "name", name, "url", "/api/apitasks/" + id + "/run", "token", token);
    }

    public Map<String, Object> task(String id) {
        Map<String, Object> t = db.one("SELECT * FROM api_tasks WHERE id = ?", id);
        if (t == null) throw notFound("API task");
        return t;
    }

    /** One Agent API for the console, when the person may see its folder. */
    public Map<String, Object> get(User by, String id) {
        ctx.require(by, "apitasks.manage", "manage Agent APIs");
        Map<String, Object> t = task(id);
        if (!ctx.mayView(by, (String) t.get("bot_path"))) throw notFound("API task");
        return view(t, new HashMap<>());
    }

    /**
     * A1: an action on one Agent API needs Manage Agent APIs and Run on its agent's folder; a refusal is audited with the
     * API's name. An API in a folder the person may not even see is "not found".
     */
    private Map<String, Object> reach(User by, String id, String what, String ip) {
        ctx.require(by, "apitasks.manage", "manage Agent APIs");
        Map<String, Object> t = task(id);
        String path = (String) t.get("bot_path");
        if (!ctx.mayView(by, path)) {
            ctx.audit(by.username(), "apitask." + what, "apitask", id, Map.of("name", t.get("name"), "reason", "no access to the folder"), "denied", ip);
            throw notFound("API task");
        }
        try { ctx.requirePathAccess(by, path, "run", "change Agent APIs of agents in " + ModuleContext.folderOf(path)); }
        catch (OoaException e) {
            ctx.audit(by.username(), "apitask." + what, "apitask", id, Map.of("name", t.get("name"), "reason", "no Run on the folder"), "denied", ip);
            throw e;
        }
        return t;
    }

    /**
     * A new token (A2). overlap_minutes (0, the default: at once) keeps the old token working that long, so the caller
     * can switch without a break; expires (a date or time, optional) ends the new token; reason goes to the audit.
     */
    public Map<String, Object> newToken(User by, String id, String ip) { return newToken(by, id, Map.of(), ip); }

    public Map<String, Object> newToken(User by, String id, Map<String, Object> b, String ip) {
        Map<String, Object> t = reach(by, id, "new_token", ip);
        int overlap = b.get("overlap_minutes") instanceof Number n ? n.intValue() : 0;
        if (overlap < 0 || overlap > MAX_OVERLAP_MINUTES) throw new OoaException("CR.BAD_INPUT", "The old token keeps working for 0 to " + MAX_OVERLAP_MINUTES + " minutes (7 days)");
        Instant expires = b.get("expires") == null || "".equals(b.get("expires")) ? null : future(b.get("expires"));
        String reason = reason(b.get("reason"));
        String token = newTokenText();
        Instant until = overlap == 0 ? null : now().plus(Duration.ofMinutes(overlap));
        db.update("UPDATE api_tasks SET token_hash = ?, old_token_hash = ?, old_token_until = ?, token_expires = ?, updated = ?, updated_by = ? WHERE id = ?",
                ModuleContext.sha256(token), overlap == 0 ? null : t.get("token_hash"), until, expires, now(), by.username(), id);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("name", t.get("name"));
        d.put("old_token", overlap == 0 ? "stopped at once" : "works until " + until);
        if (expires != null) d.put("expires", expires.toString());
        if (reason != null) d.put("reason", reason);
        ctx.audit(by.username(), "apitask.new_token", "apitask", id, d, "ok", ip);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("token", token);
        out.put("old_token_until", until == null ? null : until.toString());
        out.put("token_expires", expires == null ? null : expires.toString());
        return out;
    }

    public void setEnabled(User by, String id, boolean on, String ip) { setEnabled(by, id, on, null, ip); }

    public void setEnabled(User by, String id, boolean on, String reason, String ip) {
        Map<String, Object> t = reach(by, id, on ? "enable" : "disable", ip);
        db.update("UPDATE api_tasks SET enabled = ?, updated = ?, updated_by = ? WHERE id = ?", on, now(), by.username(), id);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("name", t.get("name"));
        String r = reason(reason);
        if (r != null) d.put("reason", r);
        ctx.audit(by.username(), on ? "apitask.enable" : "apitask.disable", "apitask", id, d, "ok", ip);
    }

    public void delete(User by, String id, String ip) { delete(by, id, null, ip); }

    /** Deletes an Agent API and its call history (A2: the console asks first, with a reason kept in the audit). */
    public void delete(User by, String id, String reason, String ip) {
        Map<String, Object> t = reach(by, id, "delete", ip);
        db.tx(() -> {
            db.update("DELETE FROM api_task_calls WHERE task_id = ?", id);
            db.update("DELETE FROM api_tasks WHERE id = ?", id);
            return null;
        });
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("name", t.get("name"));
        d.put("bot", t.get("bot_path"));
        String r = reason(reason);
        if (r != null) d.put("reason", r);
        ctx.audit(by.username(), "apitask.delete", "apitask", id, d, "ok", ip);
    }

    /** A9: switch on, switch off or delete many; each gets its own result (a refusal does not stop the others). */
    public Map<String, Object> bulk(User by, Map<String, Object> b, String ip) {
        ctx.require(by, "apitasks.manage", "manage Agent APIs");
        String action = String.valueOf(b.get("action"));
        if (!Set.of("on", "off", "delete").contains(action)) throw new OoaException("CR.BAD_INPUT", "The action is on, off or delete");
        List<String> ids = ModuleContext.csv(b.get("ids"));
        if (ids.isEmpty() || ids.size() > 500) throw new OoaException("CR.BAD_INPUT", "Choose 1 to 500 Agent APIs");
        String reason = b.get("reason") instanceof String s ? s : null;
        List<Map<String, Object>> results = new ArrayList<>();
        int changed = 0;
        for (String id : ids) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", id);
            Map<String, Object> t = db.one("SELECT name FROM api_tasks WHERE id = ?", id);
            if (t != null) r.put("name", t.get("name"));
            try {
                if (action.equals("delete")) delete(by, id, reason, ip); else setEnabled(by, id, action.equals("on"), reason, ip);
                r.put("ok", true);
                changed++;
            } catch (OoaException e) { r.put("ok", false); r.put("error", e.getMessage()); }
            results.add(r);
        }
        return Map.of("changed", changed, "results", results);
    }

    /**
     * Changes an Agent API in place (A5, A7): name, where it runs (runner, pool or serverless), how long a caller waits,
     * its owner (calls run as them: an active user who may start runs and run the agent), token expiry, caller
     * addresses and calls per minute. Only the fields sent change; the address and token stay.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> update(User by, String id, Map<String, Object> b, String ip) {
        Map<String, Object> t = reach(by, id, "change", ip);
        String path = (String) t.get("bot_path");
        List<String> sets = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        Map<String, Object> changes = new LinkedHashMap<>();
        if (b.containsKey("name")) {
            String name = name(b.get("name"));
            if (!name.equals(t.get("name"))) { sets.add("name = ?"); params.add(name); changes.put("name", name); }
        }
        if (b.containsKey("device_id") || b.containsKey("pool_id") || b.containsKey("serverless")) {
            String[] w = where(b, path);
            sets.add("device_id = ?"); params.add(w[0]);
            sets.add("pool_id = ?"); params.add(w[1]);
            changes.put("runs_on", w[1] != null ? "pool " + w[1] : ModuleContext.SERVERLESS_DEVICE.equals(w[0]) ? "serverless" : "runner " + w[0]);
        }
        if (b.containsKey("timeout_seconds")) {
            int timeout = timeout(b.get("timeout_seconds"), 60);
            sets.add("timeout_seconds = ?"); params.add(timeout); changes.put("waits_up_to", timeout + " s");
        }
        if (b.containsKey("owner")) {
            String owner = String.valueOf(b.get("owner")).trim();
            if (!owner.equals(t.get("created_by"))) {
                checkOwner(owner, path);
                ctx.requireRunAs(by, owner);   // calls get the owner's permissions: giving them away needs the right to run as them
                sets.add("created_by = ?"); params.add(owner);
                if (t.get("made_by") == null) { sets.add("made_by = ?"); params.add(t.get("created_by")); }
                changes.put("owner", owner);
            }
        }
        if (b.containsKey("token_expires")) {
            Object v = b.get("token_expires");
            Instant exp = v == null || "".equals(v) ? null : future(v);
            sets.add("token_expires = ?"); params.add(exp); changes.put("token_expires", exp == null ? "never" : exp.toString());
        }
        if (b.containsKey("allow_from")) {
            String allow = allowText(b.get("allow_from"));
            sets.add("allow_from = ?"); params.add(allow); changes.put("allow_from", allow == null ? "any address" : allow);
        }
        if (b.containsKey("per_minute")) {
            int pm = perMinute(b.get("per_minute"));
            sets.add("per_minute = ?"); params.add(pm); changes.put("per_minute", pm == 0 ? "no limit" : pm);
        }
        if (!changes.isEmpty()) {
            sets.add("updated = ?"); params.add(now());
            sets.add("updated_by = ?"); params.add(by.username());
            params.add(id);
            db.update("UPDATE api_tasks SET " + String.join(", ", sets) + " WHERE id = ?", params.toArray());
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("name", t.get("name"));
            d.putAll(changes);
            ctx.audit(by.username(), "apitask.change", "apitask", id, d, "ok", ip);
        }
        return view(task(id), new HashMap<>());
    }

    /** A7: the owner's runs use their permissions: an active user who may start runs and run this agent. */
    void checkOwner(String owner, String path) {
        if (owner.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Choose the owner the calls run as");
        User u = ctx.activeUser(owner);
        if (u == null) throw new OoaException("CR.FORBIDDEN", owner + " is not an active user, so calls could not run as them", "Choose an active user as the owner, or switch " + owner + " on in Manage > Users first.");
        if (!ctx.can(u, "runs.start")) throw new OoaException("CR.FORBIDDEN", owner + " may not start runs, so the calls could not run as them", "Choose an owner whose role may start runs.");
        if (!ctx.atLeast(ctx.pathAccess(u.username(), u.role(), path), "run"))
            throw new OoaException("CR.FORBIDDEN", owner + " may not run " + path, "Choose an owner with Run on the agent's folder, or change the folder's permissions.");
    }

    /**
     * A6: the calls of one Agent API, newest first: the run each started (its status and duration), the caller's address
     * and the refused ones with their reason; counts by outcome and refusals by reason. outcome filters (ok, refused,
     * repeated); offset/limit page.
     */
    public Map<String, Object> history(User by, String id, Map<String, String> q) {
        ctx.require(by, "apitasks.manage", "manage Agent APIs");
        Map<String, Object> t = task(id);
        if (!ctx.mayView(by, (String) t.get("bot_path"))) throw notFound("API task");
        int offset = Math.max(0, ModuleContext.intOr(q.get("offset"), 0)), limit = Math.max(1, Math.min(200, ModuleContext.intOr(q.get("limit"), 50)));
        List<Object> p = new ArrayList<>(List.of(id));
        String where = " WHERE c.task_id = ?";
        List<String> outcomes = ModuleContext.listParam(q.get("outcome"));
        if (!outcomes.isEmpty()) where += " AND " + ModuleContext.sqlIn("c.outcome", outcomes, p);
        List<Map<String, Object>> all = db.query("SELECT c.id, c.called, c.ip, c.outcome, c.reason, c.run_id, c.idem_key, r.status, r.duration_ms FROM api_task_calls c "
                + "LEFT JOIN runs r ON r.id = c.run_id" + where + " ORDER BY c.called DESC LIMIT 5000", p.toArray());
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> c : all.subList(Math.min(offset, all.size()), Math.min(offset + limit, all.size()))) {
            Map<String, Object> m = new LinkedHashMap<>(c);
            m.put("idem_key", c.get("idem_key") == null ? null : "set");   // the key itself may hold the caller's data
            items.add(m);
        }
        Map<String, Object> counts = new LinkedHashMap<>();
        for (Map<String, Object> r : db.query("SELECT outcome, COUNT(*) AS n FROM api_task_calls WHERE task_id = ? GROUP BY outcome", id)) counts.put((String) r.get("outcome"), r.get("n"));
        List<Map<String, Object>> reasons = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT reason, COUNT(*) AS n FROM api_task_calls WHERE task_id = ? AND outcome = 'refused' GROUP BY reason ORDER BY n DESC", id))
            reasons.add(Map.of("reason", String.valueOf(r.get("reason")), "n", r.get("n")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("total", all.size());
        out.put("counts", counts);
        out.put("refused_by_reason", reasons);
        out.put("source", "api_task:" + id);
        return out;
    }

    /** Takes out call history older than 90 days and Idempotency-Keys older than 24 hours (an hourly job). */
    public void cleanUp() {
        db.update("DELETE FROM api_task_calls WHERE called < ?", now().minus(HISTORY_KEPT));
        db.update("UPDATE api_task_calls SET idem_key = NULL WHERE idem_key IS NOT NULL AND called < ?", now().minus(KEY_KEPT));
    }

    // ------------------------------------------------------------------ the caller's side

    /**
     * Checks the task's token (constant time; a wrong token and an unknown task look the same), then that the task is
     * on, the token has not expired, the caller's address is allowed and the per-minute limit is not reached. Every
     * refusal of a known task is kept in its history with the reason (A6).
     */
    public Map<String, Object> authorise(String id, String token, String ip) {
        Map<String, Object> t = db.one("SELECT * FROM api_tasks WHERE id = ?", id);
        String h = token == null ? "" : ModuleContext.sha256(token);
        boolean current = t != null && ModuleContext.constantEquals(h, (String) t.get("token_hash"));
        Instant oldUntil = t == null ? null : instantOf(t.get("old_token_until"));
        boolean old = t != null && !current && t.get("old_token_hash") instanceof String oh && oldUntil != null && oldUntil.isAfter(now()) && ModuleContext.constantEquals(h, oh);
        if (!current && !old) {
            ctx.audit("api task", "apitask.call", "apitask", id, t == null ? null : Map.of("name", t.get("name"), "reason", "wrong token"), "denied", ip);
            if (t != null) refuse(id, ip, "wrong token");
            throw new OoaException("CR.UNAUTHENTICATED", "Unknown API task or wrong token", "Check the API task's address and token in Run > Start agents > Agent APIs.");
        }
        if (!Boolean.TRUE.equals(t.get("enabled"))) {
            refuse(id, ip, "switched off");
            throw new OoaException("CR.FORBIDDEN", "This API task is switched off", "Switch the API task on in Run > Start agents > Agent APIs.");
        }
        Instant exp = instantOf(t.get("token_expires"));
        if (current && exp != null && !exp.isAfter(now())) {
            refuse(id, ip, "token expired");
            throw new OoaException("CR.UNAUTHENTICATED", "The token of this API task expired on " + exp, "Make a new token for the API task in Run > Start agents > Agent APIs, or change its expiry.");
        }
        List<String> allow = addresses(t.get("allow_from"));
        if (!allow.isEmpty() && !allowed(allow, ip)) {
            refuse(id, ip, "address not allowed");
            throw new OoaException("CR.FORBIDDEN", "Calls from " + (ip == null ? "this address" : ip) + " are not allowed for this API task", "Add the caller's address to the API task's allowed addresses in Run > Start agents > Agent APIs.");
        }
        return t;
    }

    /** The per-minute limit (A3), counted from the calls that started a run in the last minute. */
    private void checkLimit(Map<String, Object> t, String ip) {
        int pm = t.get("per_minute") instanceof Number n ? n.intValue() : 0;
        if (pm <= 0) return;
        String id = (String) t.get("id");
        if (ctx.count("SELECT COUNT(*) AS n FROM api_task_calls WHERE task_id = ? AND outcome = 'ok' AND called > ?", id, now().minusSeconds(60)) >= pm) {
            refuse(id, ip, "over the limit per minute");
            throw new OoaException("CR.RATE_LIMITED", "This API task takes at most " + pm + " calls a minute", "Wait a minute and call again, or raise the limit of the API task in Run > Start agents > Agent APIs.", true, null);
        }
    }

    public Map.Entry<Boolean, Map<String, Object>> run(String id, String token, Map<String, Object> inputs, String ip) { return run(id, token, inputs, ip, null, false); }

    /**
     * Runs the task's agent with the inputs and waits for the result. Answers {status, run_id, outputs, error}; the
     * second value tells whether the run had finished (false: 202 with poll_url, ask again with poll()). An
     * Idempotency-Key seen in the last 24 hours returns the run of the first call with it (repeated: true) instead of
     * starting another (A4). async answers 202 at once (A8).
     */
    public Map.Entry<Boolean, Map<String, Object>> run(String id, String token, Map<String, Object> inputs, String ip, String idemKey, boolean async) {
        Map<String, Object> t = authorise(id, token, ip);
        String key = idemKey == null || idemKey.isBlank() ? null : idemKey.trim();
        if (key != null && key.length() > 200) throw new OoaException("CR.BAD_INPUT", "The Idempotency-Key has at most 200 characters");
        String runId;
        boolean repeated = false;
        if (key == null) runId = start(t, inputs, ip, null);
        else synchronized (keys) {
            Map<String, Object> earlier = db.one("SELECT run_id FROM api_task_calls WHERE task_id = ? AND idem_key = ? AND run_id IS NOT NULL AND called > ? ORDER BY called",
                    id, ModuleContext.sha256(key), now().minus(KEY_KEPT));
            if (earlier != null) {
                runId = (String) earlier.get("run_id");
                repeated = true;
                log(id, ip, "repeated", null, runId, null);
            } else runId = start(t, inputs, ip, key);
        }
        Map.Entry<Boolean, Map<String, Object>> r = wait(id, runId, ((Number) t.get("timeout_seconds")).intValue(), async);
        if (repeated) r.getValue().put("repeated", true);
        return r;
    }

    /** Starts the run as the owner, counts the call and keeps it in the history. */
    private String start(Map<String, Object> t, Map<String, Object> inputs, String ip, String key) {
        String id = (String) t.get("id");
        Map<String, Object> owner = db.one("SELECT role FROM users WHERE username = ? AND enabled = TRUE", t.get("created_by"));
        if (owner == null) {
            refuse(id, ip, "owner disabled");
            throw new OoaException("CR.FORBIDDEN", "The owner of this API task (" + t.get("created_by") + ") is disabled", "Give the API task an active owner in Run > Start agents > Agent APIs (open it, Change).");
        }
        checkLimit(t, ip);
        Map<String, Object> r;
        try {
            r = ctx.startRun((String) t.get("created_by"), (String) owner.get("role"), (String) t.get("bot_path"), (String) t.get("device_id"), (String) t.get("pool_id"),
                    inputs == null ? Map.of() : inputs, "api_task:" + id, ip, 5, null, null, null);
        } catch (OoaException e) {
            refuse(id, ip, "could not start: " + e.getMessage());
            throw e;
        }
        String runId = (String) r.get("run_id");
        db.update("UPDATE api_tasks SET last_used = ?, calls = calls + 1 WHERE id = ?", now(), id);
        log(id, ip, "ok", null, runId, key == null ? null : ModuleContext.sha256(key));
        return runId;
    }

    /**
     * Waits for the run's end (A8): the run's end wakes the call at once; between wake-ups the database is read at
     * growing gaps up to 2 seconds (for a run that suspends, or ends on another server).
     */
    Map.Entry<Boolean, Map<String, Object>> wait(String id, String runId, int seconds, boolean async) {
        if (async || !waiting.tryAcquire()) return Map.entry(false, pending(id, result(runId)));
        CountDownLatch end = ends.computeIfAbsent(runId, k -> new CountDownLatch(1));
        try {
            long until = System.currentTimeMillis() + 1000L * seconds, gap = 250;
            while (true) {
                Map<String, Object> res = result(runId);
                if (!Set.of("queued", "running").contains(String.valueOf(res.get("status")))) return Map.entry(true, res);
                long left = until - System.currentTimeMillis();
                if (left <= 0) return Map.entry(false, pending(id, res));
                try { end.await(Math.min(gap, left), TimeUnit.MILLISECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); return Map.entry(false, pending(id, result(runId))); }
                gap = Math.min(gap * 2, 2000);
            }
        } finally {
            ends.remove(runId, end);
            waiting.release();
        }
    }

    /** A run ended (the kernel tells the module): the calls waiting for it read its result now. */
    public void runEnded(String runId) {
        CountDownLatch l = runId == null ? null : ends.get(runId);
        if (l != null) l.countDown();
    }

    private Map<String, Object> pending(String id, Map<String, Object> res) {
        res.put("poll_url", "/api/apitasks/" + id + "/runs/" + res.get("run_id"));
        return res;
    }

    /** The state of a run this task started (the same token). */
    public Map<String, Object> poll(String id, String token, String runId, String ip) {
        authorise(id, token, ip);
        Map<String, Object> r = db.one("SELECT source FROM runs WHERE id = ?", runId);
        if (r == null || !("api_task:" + id).equals(r.get("source"))) throw notFound("Run");
        return result(runId);
    }

    public Map<String, Object> result(String runId) {
        Map<String, Object> r = db.one("SELECT id, status, outputs, error, duration_ms FROM runs WHERE id = ?", runId);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("run_id", runId);
        m.put("status", r.get("status"));
        m.put("outputs", r.get("outputs") == null ? null : JsonLite.parse((String) r.get("outputs")));
        m.put("error", r.get("error") == null ? null : JsonLite.parse((String) r.get("error")));
        m.put("duration_ms", r.get("duration_ms"));
        return m;
    }

    // ------------------------------------------------------------------ helpers

    private void refuse(String id, String ip, String reason) {
        try {
            log(id, ip, "refused", reason, null, null);
            db.update("UPDATE api_tasks SET refused = COALESCE(refused, 0) + 1 WHERE id = ?", id);
        } catch (RuntimeException ignored) { /* the refusal itself is what the caller gets */ }
    }

    private void log(String id, String ip, String outcome, String reason, String runId, String keyHash) {
        db.update("INSERT INTO api_task_calls (id, task_id, called, ip, outcome, reason, run_id, idem_key) VALUES (?,?,?,?,?,?,?,?)",
                ModuleContext.id("call"), id, now(), ip == null ? null : ip.length() > 64 ? ip.substring(0, 64) : ip, outcome,
                reason == null ? null : reason.length() > 300 ? reason.substring(0, 300) : reason, runId, keyHash);
    }

    private static String newTokenText() { return "ooat_" + ModuleContext.secureToken(32); }

    private static String name(Object v) {
        String name = String.valueOf(v == null ? "" : v).trim();
        if (name.isEmpty() || name.length() > 120) throw new OoaException("CR.BAD_INPUT", "API task names have 1 to 120 characters");
        return name;
    }

    private static String reason(Object v) {
        if (!(v instanceof String s) || s.isBlank()) return null;
        if (s.length() > 500) throw new OoaException("CR.BAD_INPUT", "The reason has at most 500 characters");
        return s.trim();
    }

    private static int timeout(Object v, int dflt) {
        int timeout = v instanceof Number n ? n.intValue() : v instanceof String s && !s.isBlank() ? ModuleContext.intOr(s.trim(), -1) : dflt;
        if (timeout < 1 || timeout > MAX_WAIT_SECONDS) throw new OoaException("CR.BAD_INPUT", "The time limit is 1 to " + MAX_WAIT_SECONDS + " seconds");
        return timeout;
    }

    private static int perMinute(Object v) {
        int n = v == null || "".equals(v) ? 0 : v instanceof Number x ? x.intValue() : ModuleContext.intOr(String.valueOf(v).trim(), -1);
        if (n < 0 || n > 100000) throw new OoaException("CR.BAD_INPUT", "Calls a minute is 0 (no limit) to 100000");
        return n;
    }

    /** The runner (device) and pool from {device_id, pool_id, serverless}, checked; [device, pool]. */
    @SuppressWarnings("unchecked")
    private String[] where(Map<String, Object> b, String path) {
        String device = b.get("device_id") instanceof String d && !d.isBlank() ? d : null, pool = b.get("pool_id") instanceof String p && !p.isBlank() ? p : null;
        if (Boolean.TRUE.equals(b.get("serverless")) || ModuleContext.SERVERLESS_DEVICE.equals(device)) {
            // run inside One CommandCenter: only agents that keep to web services and data toolkits
            ctx.checkServerless((Map<String, Object>) ctx.agentContent(path, "production").get("flow"));
            return new String[] { ctx.serverlessDevice(), null };
        }
        if (device == null && pool == null) throw new OoaException("CR.BAD_INPUT", "Choose the runner or runner pool that runs the calls");
        if (device != null && pool != null) throw new OoaException("CR.BAD_INPUT", "Choose a runner or a runner pool, not both");
        if (device != null && db.one("SELECT id FROM devices WHERE id = ?", device) == null) throw notFound("Runner");
        if (pool != null && db.one("SELECT id FROM device_pools WHERE id = ?", pool) == null) throw notFound("Runner pool");
        return new String[] { device, pool };
    }

    /** A date (end of that day) or time in the future. */
    private static Instant future(Object v) {
        Instant at;
        try { at = ModuleContext.instant(String.valueOf(v).trim(), true); }
        catch (RuntimeException e) { at = null; }
        if (at == null) throw new OoaException("CR.BAD_INPUT", "The expiry is a date (2027-03-31) or a date and time");
        if (!at.isAfter(now())) throw new OoaException("CR.BAD_INPUT", "The expiry is in the future");
        return at;
    }

    static Instant instantOf(Object v) {
        if (v == null) return null;
        if (v instanceof Instant i) return i;
        if (v instanceof java.sql.Timestamp ts) return ts.toInstant();
        if (v instanceof java.time.OffsetDateTime o) return o.toInstant();
        if (v instanceof java.time.LocalDateTime l) return java.sql.Timestamp.valueOf(l).toInstant();
        try { return Instant.parse(String.valueOf(v)); } catch (RuntimeException e) { return null; }
    }

    // ------------------------------------------------------------------ caller addresses (A3)

    /** The allowed addresses as stored (comma-separated), as a list. */
    static List<String> addresses(Object stored) {
        if (!(stored instanceof String s) || s.isBlank()) return List.of();
        List<String> out = new ArrayList<>();
        for (String x : s.split(",")) if (!x.isBlank()) out.add(x.trim());
        return out;
    }

    /** Allowed addresses from text (one per line, or separated by commas or spaces) or a list: checked and normalised; null for none. */
    static String allowText(Object v) {
        List<String> parts = new ArrayList<>();
        if (v instanceof List<?> l) for (Object o : l) parts.add(String.valueOf(o));
        else if (v instanceof String s) parts.addAll(Arrays.asList(s.split("[,;\\s]+")));
        List<String> out = new ArrayList<>();
        for (String p : parts) {
            if (p.isBlank()) continue;
            String n = normalise(p.trim());
            if (n == null) throw new OoaException("CR.BAD_INPUT", "\"" + p.trim() + "\" is not an address or range: write 203.0.113.7, 203.0.113.0/24, 2001:db8::1 or 2001:db8::/32");
            if (!out.contains(n)) out.add(n);
        }
        if (out.size() > 100) throw new OoaException("CR.BAD_INPUT", "At most 100 allowed addresses or ranges");
        String text = String.join(",", out);
        if (text.length() > 2000) throw new OoaException("CR.BAD_INPUT", "The allowed addresses are too long (2000 characters at most)");
        return text.isEmpty() ? null : text;
    }

    /** An address or CIDR range in its usual form ("10.1.0.0/16", "2001:db8::/32"); null when it is not one. */
    static String normalise(String rule) {
        String a = rule, bits = null;
        int slash = rule.indexOf('/');
        if (slash >= 0) { a = rule.substring(0, slash); bits = rule.substring(slash + 1); }
        byte[] b = literal(a);
        if (b == null) return null;
        int max = b.length * 8, n = max;
        if (bits != null) {
            if (!bits.matches("\\d{1,3}")) return null;
            n = Integer.parseInt(bits);
            if (n > max) return null;
        }
        // keep only the network part, so 10.1.2.3/16 reads 10.1.0.0/16
        for (int i = 0; i < b.length; i++) {
            int keep = Math.max(0, Math.min(8, n - i * 8));
            b[i] &= (byte) (keep == 0 ? 0 : 0xFF << (8 - keep));
        }
        try {
            String host = InetAddress.getByAddress(b).getHostAddress();
            return n == max ? host : host + "/" + n;
        } catch (UnknownHostException e) { return null; }
    }

    /** Whether the caller's address is in one of the allowed addresses or ranges. */
    static boolean allowed(List<String> rules, String ip) {
        byte[] a = ip == null ? null : literal(ip);
        if (a == null) return false;
        for (String r : rules) {
            int slash = r.indexOf('/');
            byte[] net = literal(slash < 0 ? r : r.substring(0, slash));
            if (net == null || net.length != a.length) continue;
            int n = slash < 0 ? net.length * 8 : Integer.parseInt(r.substring(slash + 1));
            boolean in = true;
            for (int i = 0; i < net.length && in; i++) {
                int keep = Math.max(0, Math.min(8, n - i * 8));
                int mask = keep == 0 ? 0 : (0xFF << (8 - keep)) & 0xFF;
                in = (a[i] & mask) == (net[i] & mask);
            }
            if (in) return true;
        }
        return false;
    }

    /** The bytes of a literal IPv4 or IPv6 address (never a name lookup); IPv4-mapped IPv6 reads as IPv4. */
    static byte[] literal(String s) {
        String x = s.trim();
        if (x.startsWith("[") && x.endsWith("]")) x = x.substring(1, x.length() - 1);
        int zone = x.indexOf('%');
        if (zone >= 0) x = x.substring(0, zone);
        if (x.isEmpty() || !x.matches("[0-9a-fA-F:.]+")) return null;
        if (!x.contains(":") && !x.matches("\\d{1,3}(\\.\\d{1,3}){3}")) return null;
        if (!x.contains(":")) for (String part : x.split("\\.")) if (Integer.parseInt(part) > 255) return null;
        try { return InetAddress.getByName(x).getAddress(); } catch (UnknownHostException e) { return null; }
    }
}
