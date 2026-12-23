package com.oneofficeautomation.controlroom.runs;

import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.sdk.OoaException;

import java.time.Instant;
import java.util.*;

import static com.oneofficeautomation.controlroom.ControlRoom.*;

/**
 * Environment locks (gap G33): a named lock that only one run holds at a time, so
 * two runners never use the same single-user system together (one SAP login, one shared mailbox session). Agents take,
 * check and give back locks with the Environment locks toolkit; the runner asks One CommandCenter through the Bot Agent.
 * <ul>
 * <li>A lock belongs to a run. When the run ends (succeeded, failed, stopped, or its runner is lost) every lock it held
 * is given back; the server clock also gives back any lock whose run is no longer running.</li>
 * <li>Each lock has a lease (an hour unless the step says otherwise). A lock held past its lease may be taken by
 * another run; the audit trail says whose it was. Taking it again from the run that holds it renews the lease.</li>
 * <li>Taking a lock is atomic on every engine: one INSERT that fails on the primary key when the lock is held, then one
 * conditional UPDATE that changes the holder only when the lock is free to take. Nothing is read first and then
 * written, so two runs (on any node of a cluster) never both get it.</li>
 * <li>A run gives back only its own locks. Giving back a lock it does not hold changes nothing and says so
 * (released false), since another run may have taken it after the lease ran out.</li>
 * <li>Administrators (permission locks.manage) can give back any lock from the console; that is audited.</li>
 * </ul>
 */
public final class EnvironmentLocks {
    /** Lease limits, in seconds: at least 5 seconds, at most a week. */
    static final int MIN_LEASE = 5, MAX_LEASE = 7 * 24 * 3600, DEFAULT_LEASE = 3600;
    static final int MAX_NAME = 200;

    private final ControlRoom cr;
    private final Db db;

    public EnvironmentLocks(ControlRoom cr) { this.cr = cr; this.db = cr.db; }

    /** A lock's name as typed (trimmed), checked. */
    static String name(Object raw) {
        String n = raw == null ? "" : String.valueOf(raw).trim();
        if (n.isEmpty()) throw new OoaException("LOCK.BAD_NAME", "Give the lock a name", "Use the name of the system it guards, e.g. SAP production login.");
        if (n.length() > MAX_NAME) throw new OoaException("LOCK.BAD_NAME", "A lock's name has at most " + MAX_NAME + " characters", "Shorten the lock's name.");
        return n;
    }

    /** The key a lock is stored under: names are compared without case, the same on every database engine. */
    static String key(String name) { return name.toLowerCase(Locale.ROOT); }

    static int lease(Object raw) {
        if (raw == null || String.valueOf(raw).isBlank()) return DEFAULT_LEASE;
        long s;
        try { s = raw instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(raw).trim()); }
        catch (NumberFormatException e) { throw new OoaException("LOCK.BAD_LEASE", "The lease is a number of seconds, not " + raw, "Give the lease as a number of seconds."); }
        if (s < MIN_LEASE || s > MAX_LEASE) throw new OoaException("LOCK.BAD_LEASE", "The lease is between " + MIN_LEASE + " seconds and 7 days (" + MAX_LEASE + " seconds)", "Give a lease within the limits the message names.");
        return (int) s;
    }

    // ===================== for runs (through the Bot Agent) =====================

    /**
     * A running run asks about a lock: {op: acquire | release | check, name, lease_seconds, comment}. The run must be
     * on this runner and running; the lock's holder is always the run itself, never what the runner says.
     */
    public Map<String, Object> forRun(Map<String, Object> d, String runId, Map<String, Object> body) {
        Map<String, Object> run = cr.runOnDevice(d, runId);
        if (!"running".equals(run.get("status"))) throw new OoaException("LOCK.RUN_NOT_RUNNING", "Locks are only for running agents; run " + runId + " is " + run.get("status"), "Take locks only from a step of a running agent.");
        String op = String.valueOf(body.get("op"));
        String name = name(body.get("name"));
        Map<String, Object> def = definition(name);
        // run review R29: a defined lock gives its lease when the step gives none
        Object leaseAsked = body.get("lease_seconds") == null && def != null && def.get("default_lease") instanceof Number dl ? dl : body.get("lease_seconds");
        return switch (op) {
            case "acquire" -> waited(run, d, name, def, acquire(run, d, name, lease(leaseAsked), body.get("comment") == null ? null : String.valueOf(body.get("comment"))));
            case "release" -> release(run, d, name);
            case "check" -> check(name, runId);
            default -> throw new OoaException("CR.BAD_INPUT", "Unknown lock operation " + op);
        };
    }

    /**
     * Run review R29: the keys a lock is held under: the name's key, or for a counted lock (capacity N) one key per place,
     * key#1 to key#N, so up to N runs hold it at once and each place is still taken atomically.
     */
    List<String> places(String name) {
        Map<String, Object> def = definition(name);
        int cap = def != null && def.get("capacity") instanceof Number c ? c.intValue() : 1;
        if (cap <= 1) return List.of(key(name));
        List<String> out = new ArrayList<>();
        for (int i = 1; i <= cap; i++) out.add(key(name) + "#" + i);
        return out;
    }

    Map<String, Object> definition(String name) { return db.one("SELECT * FROM lock_definitions WHERE lock_key = ? AND defined = TRUE", key(name)); }

    /** Takes a place of the lock for the run (renews the one it holds); never waits. */
    Map<String, Object> acquire(Map<String, Object> run, Map<String, Object> d, String name, int leaseSeconds, String comment) {
        List<String> keys = places(name);
        if (keys.size() == 1) return acquireKey(run, d, name, keys.get(0), leaseSeconds, comment);
        String runId = (String) run.get("id");
        for (String k : keys) if (db.one("SELECT run_id FROM environment_locks WHERE lock_key = ? AND run_id = ?", k, runId) != null) return acquireKey(run, d, name, k, leaseSeconds, comment);
        Map<String, Object> last = null;
        for (String k : keys) {
            last = acquireKey(run, d, name, k, leaseSeconds, comment);
            if (Boolean.TRUE.equals(last.get("acquired"))) return last;
        }
        return last;
    }

    /** Run review R26: a run that did not get the lock is recorded as waiting (until it gets it, gives up or ends). */
    private Map<String, Object> waited(Map<String, Object> run, Map<String, Object> d, String name, Map<String, Object> def, Map<String, Object> out) {
        String runId = (String) run.get("id"), key = key(name);
        if (Boolean.TRUE.equals(out.get("acquired"))) { db.update("DELETE FROM lock_waiters WHERE lock_key = ? AND run_id = ?", key, runId); return out; }
        Instant now = now();
        if (db.update("UPDATE lock_waiters SET last_seen = ? WHERE lock_key = ? AND run_id = ?", now, key, runId) == 0)
            try { db.update("INSERT INTO lock_waiters (lock_key, run_id, bot_path, device_name, since, last_seen) VALUES (?,?,?,?,?,?)", key, runId, run.get("bot_path"), d.get("name"), now, now); }
            catch (OoaException raced) { /* the same run asked twice at once */ }
        Map<String, Object> w = db.one("SELECT since FROM lock_waiters WHERE lock_key = ? AND run_id = ?", key, runId);
        out.put("waiting_since", w == null ? null : w.get("since"));
        // run review R29: past the defined wait limit, the run is told to stop waiting
        if (def != null && def.get("wait_limit") instanceof Number wl && w != null && Instant.parse(String.valueOf(w.get("since"))).plusSeconds(wl.longValue()).isBefore(now)) {
            out.put("wait_over", true);
            db.update("DELETE FROM lock_waiters WHERE lock_key = ? AND run_id = ?", key, runId);
        }
        return out;
    }

    Map<String, Object> acquireKey(Map<String, Object> run, Map<String, Object> d, String name, String key, int leaseSeconds, String comment) {
        String runId = (String) run.get("id");
        String note = comment == null || comment.isBlank() ? null : comment.length() > 1000 ? comment.substring(0, 1000) : comment;
        Object heldBy = run.get("run_as") != null ? run.get("run_as") : run.get("requested_by");
        String actor = "agent:" + d.get("name");
        for (int attempt = 0; attempt < 3; attempt++) {
            Instant now = now(), expires = now.plusSeconds(leaseSeconds);
            // 1) nobody holds it: the INSERT succeeds; somebody does: it fails on the primary key, and nothing changed
            try {
                db.update("INSERT INTO environment_locks (lock_key, name, run_id, device_id, device_name, bot_path, held_by, acquired, expires, note) VALUES (?,?,?,?,?,?,?,?,?,?)",
                        key, name, runId, d.get("id"), d.get("name"), run.get("bot_path"), heldBy, now, expires, note);
                cr.audit.record(actor, "lock.acquire", "lock", name, Map.of("run", runId, "lease_seconds", leaseSeconds), "ok", null);
                return held(true, db.one("SELECT * FROM environment_locks WHERE lock_key = ?", key), runId);
            } catch (OoaException e) {
                if (!"CR.CONFLICT".equals(e.code())) throw e;
            }
            // 2) held: take it over only when this run holds it (a renewal), its lease ran out, or its run is over. The
            // condition is part of the UPDATE, so whichever run's UPDATE the database applies first wins.
            Map<String, Object> before = db.one("SELECT run_id, expires FROM environment_locks WHERE lock_key = ?", key);   // for the audit note only
            int n = db.update("UPDATE environment_locks SET acquired = CASE WHEN run_id = ? THEN acquired ELSE ? END, name = ?, run_id = ?, device_id = ?, device_name = ?, "
                    + "bot_path = ?, held_by = ?, expires = ?, note = ? WHERE lock_key = ? AND (run_id = ? OR expires < ? "
                    + "OR NOT EXISTS (SELECT 1 FROM runs r WHERE r.id = environment_locks.run_id AND r.status = 'running'))",
                    runId, now, name, runId, d.get("id"), d.get("name"), run.get("bot_path"), heldBy, expires, note, key, runId, now);
            if (n == 1) {
                Map<String, Object> row = db.one("SELECT * FROM environment_locks WHERE lock_key = ?", key);
                if (before != null && !runId.equals(before.get("run_id"))) {
                    boolean expired = before.get("expires") != null && Instant.parse(before.get("expires").toString()).isBefore(now);
                    cr.audit.record(actor, "lock.take_over", "lock", name, Map.of("run", runId, "from_run", String.valueOf(before.get("run_id")),
                            "why", expired ? "its lease ran out" : "its run had ended"), "ok", null);
                } else if (before != null) cr.audit.record(actor, "lock.renew", "lock", name, Map.of("run", runId, "lease_seconds", leaseSeconds), "ok", null);
                else cr.audit.record(actor, "lock.acquire", "lock", name, Map.of("run", runId, "lease_seconds", leaseSeconds), "ok", null);
                return held(true, row, runId);
            }
            Map<String, Object> holder = db.one("SELECT * FROM environment_locks WHERE lock_key = ?", key);
            if (holder != null) return held(true, holder, runId);   // held by another run: not acquired
            // given back between the INSERT and the UPDATE: try again
        }
        Map<String, Object> last = db.one("SELECT * FROM environment_locks WHERE lock_key = ?", key);
        return held(last != null, last, runId);
    }

    /** Gives back the run's own lock; a lock it does not hold is left alone (released false). */
    Map<String, Object> release(Map<String, Object> run, Map<String, Object> d, String name) {
        String runId = (String) run.get("id");
        int n = 0;
        for (String k : places(name)) {
            Map<String, Object> row = db.one("SELECT name, bot_path, note FROM environment_locks WHERE lock_key = ? AND run_id = ?", k, runId);
            if (db.update("DELETE FROM environment_locks WHERE lock_key = ? AND run_id = ?", k, runId) > 0) { n++; remember(name, runId, row); }
        }
        db.update("DELETE FROM lock_waiters WHERE lock_key = ? AND run_id = ?", key(name), runId);
        if (n > 0) cr.audit.record("agent:" + d.get("name"), "lock.release", "lock", name, Map.of("run", runId), "ok", null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("released", n > 0);
        if (n == 0) {
            Map<String, Object> other = db.one("SELECT run_id FROM environment_locks WHERE lock_key = ? OR lock_key LIKE ? ESCAPE '!'", key(name), Db.likeText(key(name)) + "#%");
            out.put("message", other == null ? "The lock " + name + " was not held" : "The lock " + name + " is held by another run (" + other.get("run_id") + "), so it was left alone");
        }
        return out;
    }

    /** Whether the lock is held now, by whom and since when; a lock past its lease or whose run ended counts as free. */
    public Map<String, Object> check(String name, String askingRun) {
        List<String> keys = places(name);
        Map<String, Object> mine = null, any = null;
        int live = 0;
        for (String k : keys) {
            Map<String, Object> row = db.one("SELECT l.*, r.status AS run_status FROM environment_locks l LEFT JOIN runs r ON r.id = l.run_id WHERE l.lock_key = ?", k);
            boolean on = row != null && "running".equals(row.get("run_status")) && Instant.parse(row.get("expires").toString()).isAfter(now());
            if (!on) continue;
            live++;
            if (askingRun.equals(row.get("run_id"))) mine = row;
            if (any == null) any = row;
        }
        // a counted lock is held (for others) when every place is taken; the asking run's own place counts as held by it
        boolean full = live >= keys.size();
        Map<String, Object> out = held(mine != null || full, mine != null ? mine : full ? any : null, askingRun);
        if (keys.size() > 1) { out.put("capacity", keys.size()); out.put("in_use", live); }
        return out;
    }

    /** Run review R28: the last holder of a lock, kept for the catalogue. */
    private void remember(String name, String runId, Map<String, Object> row) {
        String key = key(name);
        Object bot = row == null ? null : row.get("bot_path"), note = row == null ? null : row.get("note");
        if (db.update("UPDATE lock_definitions SET last_run = ?, last_bot = ?, last_released = ?, last_comment = ? WHERE lock_key = ?", runId, bot, now(), note, key) == 0)
            try {
                db.update("INSERT INTO lock_definitions (lock_key, name, defined, last_run, last_bot, last_released, last_comment, created) VALUES (?,?,?,?,?,?,?,?)",
                        key, row != null && row.get("name") != null ? row.get("name") : name, false, runId, bot, now(), note, now());
            } catch (OoaException raced) { /* written by another release */ }
    }

    /** The answer to a run: held or acquired, and the holder's details. */
    private static Map<String, Object> held(boolean flag, Map<String, Object> row, String askingRun) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("held", flag);
        out.put("acquired", flag && row != null && askingRun.equals(row.get("run_id")));
        out.put("mine", row != null && askingRun.equals(row.get("run_id")));
        if (row != null) {
            out.put("name", row.get("name"));
            out.put("run_id", row.get("run_id"));
            out.put("runner", row.get("device_name"));
            out.put("held_by", row.get("held_by"));
            out.put("bot_path", row.get("bot_path"));
            out.put("since", row.get("acquired"));
            out.put("expires", row.get("expires"));
            out.put("comment", row.get("note"));
        }
        return out;
    }

    // ===================== run end =====================

    /** Gives back every lock the run held (called when it ends, whatever the reason). */
    public int releaseForRun(String runId, String why) {
        int n = 0;
        for (Map<String, Object> l : db.query("SELECT lock_key, name, bot_path, note FROM environment_locks WHERE run_id = ?", runId))
            if (db.update("DELETE FROM environment_locks WHERE lock_key = ? AND run_id = ?", l.get("lock_key"), runId) > 0) {
                n++;
                remember((String) l.get("name"), runId, l);
                cr.audit.record("system", "lock.release", "lock", (String) l.get("name"), Map.of("run", runId, "why", why), "ok", null);
            }
        db.update("DELETE FROM lock_waiters WHERE run_id = ?", runId);
        return n;
    }

    /** The server clock: gives back locks whose run is no longer running (or no longer there), whatever ended it. */
    public int sweep() {
        int n = 0;
        for (Map<String, Object> l : db.query("SELECT l.run_id, r.status FROM environment_locks l LEFT JOIN runs r ON r.id = l.run_id WHERE r.id IS NULL OR r.status <> 'running'"))
            n += releaseForRun((String) l.get("run_id"), l.get("status") == null ? "its run is gone" : "its run ended (" + l.get("status") + ")");
        // run review R26: waiters whose run ended, or that stopped asking (5 minutes)
        db.update("DELETE FROM lock_waiters WHERE last_seen < ? OR NOT EXISTS (SELECT 1 FROM runs r WHERE r.id = lock_waiters.run_id AND r.status = 'running')", now().minusSeconds(300));
        return n;
    }

    // ===================== console =====================

    /** Every lock held, oldest first, with whether its lease ran out. */
    public List<Map<String, Object>> list(User by) {
        cr.require(by, "locks.view", "see environment locks");   // run review R31
        Instant now = now();
        Map<String, List<Map<String, Object>>> waiting = new HashMap<>();
        for (Map<String, Object> w : db.query("SELECT lock_key, run_id, bot_path, device_name, since FROM lock_waiters ORDER BY since")) waiting.computeIfAbsent((String) w.get("lock_key"), k -> new ArrayList<>()).add(w);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> l : db.query("SELECT l.lock_key, l.name, l.run_id, l.device_id, l.device_name, l.bot_path, l.held_by, l.acquired, l.expires, l.note, r.status AS run_status "
                + "FROM environment_locks l LEFT JOIN runs r ON r.id = l.run_id ORDER BY l.acquired")) {
            Map<String, Object> m = new LinkedHashMap<>(l);
            String key = String.valueOf(m.remove("lock_key"));
            int hash = key.lastIndexOf('#');
            if (hash > 0 && key.substring(hash + 1).matches("\\d+")) { m.put("place", Integer.parseInt(key.substring(hash + 1))); key = key.substring(0, hash); }
            m.put("comment", m.remove("note"));
            boolean expired = Instant.parse(l.get("expires").toString()).isBefore(now);
            m.put("expired", expired);
            // run review R27: likely left behind: its run is no longer running, or its lease ran out
            m.put("orphaned", expired || !"running".equals(l.get("run_status")));
            List<Map<String, Object>> w = waiting.getOrDefault(key, List.of());
            m.put("waiting", w.size());
            m.put("waiters", w);
            out.add(m);
        }
        return out;
    }

    /**
     * Run review R28: the lock catalogue: every lock defined or used before, held or free, with its definition, its
     * holders now, who waits, and its last holder. Filters: q (name), state (held | free | waiting).
     */
    public List<Map<String, Object>> catalogue(User by, Map<String, String> f) {
        cr.require(by, "locks.view", "see environment locks");   // run review R31
        Map<String, Map<String, Object>> byKey = new TreeMap<>();
        for (Map<String, Object> d : db.query("SELECT * FROM lock_definitions ORDER BY name")) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", d.get("name")); m.put("description", d.get("description")); m.put("defined", Boolean.TRUE.equals(d.get("defined")));
            m.put("capacity", d.get("capacity") == null ? 1 : d.get("capacity")); m.put("default_lease", d.get("default_lease")); m.put("wait_limit", d.get("wait_limit"));
            m.put("last_run", d.get("last_run")); m.put("last_bot", d.get("last_bot")); m.put("last_released", d.get("last_released")); m.put("last_comment", d.get("last_comment"));
            m.put("held", 0); m.put("waiting", 0);
            byKey.put(String.valueOf(d.get("lock_key")), m);
        }
        for (Map<String, Object> h : list(by)) {
            String k = key(String.valueOf(h.get("name")));
            Map<String, Object> m = byKey.computeIfAbsent(k, x -> new LinkedHashMap<>(Map.of("name", h.get("name"), "defined", false, "capacity", 1, "held", 0, "waiting", 0)));
            m.put("held", ((Number) m.get("held")).intValue() + 1);
            m.put("waiting", Math.max(((Number) m.get("waiting")).intValue(), ((Number) h.get("waiting")).intValue()));
        }
        String q = f.getOrDefault("q", "").toLowerCase(Locale.ROOT).strip(), state = f.getOrDefault("state", "");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> m : byKey.values()) {
            if (!q.isEmpty() && !String.valueOf(m.get("name")).toLowerCase(Locale.ROOT).contains(q)) continue;
            int held = ((Number) m.get("held")).intValue();
            if (state.equals("held") && held == 0 || state.equals("free") && held > 0 || state.equals("waiting") && ((Number) m.get("waiting")).intValue() == 0) continue;
            out.add(m);
        }
        return out;
    }

    /** A whole number from 1 to max; null when not given. */
    private static Integer whole(Object v, long max, String what) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        long n;
        try { n = Long.parseLong(String.valueOf(v).trim().replaceAll("\\.0$", "")); } catch (NumberFormatException e) { n = -1; }
        if (n < 1 || n > max) throw new OoaException("CR.BAD_INPUT", what + ": a whole number from 1 to " + max);
        return (int) n;
    }

    /** Run review R29: defines a lock: how many runs hold it at once (1 to 100), its default lease and how long a run waits for it. */
    public Map<String, Object> define(User by, Map<String, Object> b, String ip) {
        cr.require(by, "locks.manage", "define environment locks");
        String name = name(b.get("name"));
        Integer cap = whole(b.get("capacity"), 100, "Runs that hold the lock at once");
        Integer lease = b.get("default_lease") == null || String.valueOf(b.get("default_lease")).isBlank() ? null : lease(b.get("default_lease"));
        Integer wait = whole(b.get("wait_limit"), MAX_LEASE, "Seconds a run waits for the lock");
        String desc = b.get("description") instanceof String s && !s.isBlank() ? (s.length() > 500 ? s.substring(0, 500) : s) : null;
        // a lock in use keeps its places: changing how many runs hold it waits until no run holds it
        int heldNow = (int) cr.count("SELECT COUNT(*) AS n FROM environment_locks WHERE lock_key = ? OR lock_key LIKE ? ESCAPE '!'", key(name), Db.likeText(key(name)) + "#%");
        Map<String, Object> was = definition(name);
        int capWas = was != null && was.get("capacity") instanceof Number c ? c.intValue() : 1;
        if (heldNow > 0 && (cap == null ? 1 : cap) != capWas) throw new OoaException("CR.CONFLICT", "The lock is held now", "Change how many runs hold it once it is free.");
        if (db.update("UPDATE lock_definitions SET name = ?, description = ?, capacity = ?, default_lease = ?, wait_limit = ?, defined = TRUE WHERE lock_key = ?", name, desc, cap, lease, wait, key(name)) == 0)
            db.update("INSERT INTO lock_definitions (lock_key, name, description, capacity, default_lease, wait_limit, defined, created_by, created) VALUES (?,?,?,?,?,?,?,?,?)",
                    key(name), name, desc, cap, lease, wait, true, by.username(), now());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("capacity", cap == null ? 1 : cap);
        if (lease != null) detail.put("default_lease", lease);
        if (wait != null) detail.put("wait_limit", wait);
        cr.audit.record(by.username(), "lock.define", "lock", name, detail, "ok", ip);
        return Map.of("ok", true);
    }

    /** Removes a lock's definition (it works as an ordinary lock again); refused while it is held. */
    public void undefine(User by, String name, String ip) {
        cr.require(by, "locks.manage", "define environment locks");
        String n = name(name);
        if (cr.count("SELECT COUNT(*) AS n FROM environment_locks WHERE lock_key LIKE ? ESCAPE '!'", Db.likeText(key(n)) + "#%") > 0) throw new OoaException("CR.CONFLICT", "The lock is held now", "Remove its definition once it is free.");
        db.update("UPDATE lock_definitions SET defined = FALSE, capacity = NULL, default_lease = NULL, wait_limit = NULL WHERE lock_key = ?", key(n));
        cr.audit.record(by.username(), "lock.undefine", "lock", n, null, "ok", ip);
    }

    /** Run review R28: an administrator gives back several locks at once, with one reason for the audit trail. */
    public Map<String, Object> adminReleaseMany(User by, List<Object> names, String reason, String ip) {
        cr.require(by, "locks.manage", "release environment locks");
        if (names == null || names.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Choose at least one lock");
        if (reason == null || reason.isBlank()) throw new OoaException("CR.BAD_INPUT", "Say why the locks are given back");
        int released = 0;
        for (Object o : names) {
            String n = name(o);
            for (Map<String, Object> row : db.query("SELECT lock_key, run_id, name, bot_path, note FROM environment_locks WHERE lock_key = ? OR lock_key LIKE ? ESCAPE '!'", key(n), Db.likeText(key(n)) + "#%"))
                if (db.update("DELETE FROM environment_locks WHERE lock_key = ? AND run_id = ?", row.get("lock_key"), row.get("run_id")) > 0) {
                    released++;
                    remember(n, (String) row.get("run_id"), row);
                    cr.audit.record(by.username(), "lock.release", "lock", (String) row.get("name"), Map.of("run", String.valueOf(row.get("run_id")), "by_person", true, "reason", reason.strip()), "ok", ip);
                }
        }
        return Map.of("released", released);
    }

    /** An administrator gives back a lock, whoever holds it (audited with the run that held it). */
    public Map<String, Object> adminRelease(User by, String name, String ip) { return adminRelease(by, name, null, ip); }

    /** Run review R30: with the reason the person gave, kept in the audit trail. */
    public Map<String, Object> adminRelease(User by, String name, String reason, String ip) {
        cr.require(by, "locks.manage", "release environment locks");
        String n = name(name);
        Map<String, Object> row = db.one("SELECT run_id, name, bot_path, note FROM environment_locks WHERE lock_key = ?", key(n));
        if (row == null) throw notFound("Lock " + n);
        int done = db.update("DELETE FROM environment_locks WHERE lock_key = ? AND run_id = ?", key(n), row.get("run_id"));
        if (done > 0) remember(n, (String) row.get("run_id"), row);
        Map<String, Object> detail = new LinkedHashMap<>(Map.of("run", String.valueOf(row.get("run_id")), "by_person", true));
        if (reason != null && !reason.isBlank()) detail.put("reason", reason.strip());
        cr.audit.record(by.username(), "lock.release", "lock", (String) row.get("name"), detail, done > 0 ? "ok" : "not_found", ip);
        return Map.of("released", done > 0);
    }
}
