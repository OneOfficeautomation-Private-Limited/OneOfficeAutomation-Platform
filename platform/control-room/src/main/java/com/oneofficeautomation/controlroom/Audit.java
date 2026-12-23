package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.sdk.JsonLite;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;
import java.util.zip.GZIPOutputStream;

/**
 * Append-only audit log with a hash chain: each record stores the hash of the previous one, so any change, deletion
 * or reordering of past records is detected by verify().
 * <p>Tamper evidence beyond the database: entries are chained with HMAC-SHA256 under a key kept encrypted with the
 * vault key (alg "h1"; older entries keep plain SHA-256), so someone with database access alone cannot rebuild a valid
 * chain. Every hour a checkpoint (the last sequence number and hash) is written to {@code audit-checkpoints.log} in the
 * data folder and, as an audit entry, to the SIEM when syslog forwarding is on; verify() compares the chain with those
 * checkpoints, which also catches a chain rebuilt by someone who has the key.
 * <p>Retention ({@code audit_retention_days}): older entries are first written to {@code audit-archive/*.jsonl.gz}, then
 * removed; an "audit.purged" entry records where the chain was cut, so the rest still verifies.
 */
public final class Audit {
    private final Db db;
    /** Told about every entry after it is written (the syslog forwarder); never allowed to fail the action. */
    private volatile java.util.function.Consumer<Map<String, Object>> listener;
    /** The chain key (raw bytes), or null to chain with plain SHA-256 (tests, older callers). */
    private volatile Supplier<byte[]> key;
    /** Where checkpoints and archives go; null keeps them in the database only. */
    private volatile Path dataDir;

    public Audit(Db db) { this.db = db; }

    void onRecord(java.util.function.Consumer<Map<String, Object>> l) { this.listener = l; }

    /** Turns on the keyed chain and the files beside the database (One CommandCenter does this at start). */
    void protect(Supplier<byte[]> key, Path dataDir) { this.key = key; this.dataDir = dataDir; }

    static final String ZERO = "0".repeat(64);

    private static String line(String prev, long seq, String ts, Object actor, Object action, Object objectType, Object objectId, Object det, Object result) {
        return prev + "|" + seq + "|" + ts + "|" + actor + "|" + action + "|" + objectType + "|" + objectId + "|" + (det == null ? "" : det) + "|" + result;
    }

    /**
     * Chain version 2 (alg h2 keyed, s2 plain): every column, the From address included, as a JSON list, so no value can
     * run into the next one. Version 1 entries (alg empty or h1) keep the line above and are verified that way.
     */
    static String lineV2(String prev, long seq, String ts, Object actor, Object action, Object objectType, Object objectId, Object det, Object result, Object ip) {
        List<Object> l = new ArrayList<>();
        for (Object v : new Object[] { prev, String.valueOf(seq), ts, actor, action, objectType, objectId, det, result, ip }) l.add(v == null ? "" : String.valueOf(v));
        return "v2" + JsonLite.write(l);
    }

    static String hmac(byte[] key, String s) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(key, "HmacSHA256"));
            return HexFormat.of().formatHex(m.doFinal(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    /** The longest details an entry keeps (the column holds 4,000 characters). */
    static final int MAX_DETAILS = 3900;

    /**
     * Details too long to keep whole: every key stays (so the entry still says what changed), and long values are cut
     * with "…", shorter and shorter until the whole fits. Numbers, true/false and empty values are kept as they are.
     */
    static String shorten(Map<?, ?> details) {
        for (int max : new int[] { 1000, 400, 160, 60, 20 }) {
            String det = JsonLite.write(shortened(details, max));
            if (det.length() <= MAX_DETAILS) return det;
        }
        return JsonLite.write(shortened(details, 0));
    }

    private static Object shortened(Object v, int max) {
        if (v == null || v instanceof Number || v instanceof Boolean) return v;
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (var e : m.entrySet()) out.put(String.valueOf(e.getKey()), shortened(e.getValue(), max));
            return out;
        }
        String s = v instanceof String str ? str : JsonLite.write(v);
        if (!(v instanceof String) && s.length() <= max) return v;   // a short list stays a list
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    /**
     * Writes one entry. The sequence number is taken under a database row lock (audit_lock), so two server nodes never
     * take the same number (manage review AU2); should two still clash (a database without the lock row), the entry is
     * written again with the next number, unless the caller's own transaction holds it (then the caller's action fails
     * as a whole, as before).
     */
    public synchronized void record(String actor, String action, String objectType, String objectId, Object details, String result, String ip) {
        if (db.afterSave(() -> record(actor, action, objectType, objectId, details, result, ip))) return;
        boolean outer = db.inTransaction();
        if (!lockRowReady && !outer) ensureLockRow();
        for (int attempt = 1; ; attempt++) {
            try { write(actor, action, objectType, objectId, details, result, ip); return; }
            catch (com.oneofficeautomation.sdk.OoaException e) {
                if (outer || attempt >= MAX_ATTEMPTS || !"CR.CONFLICT".equals(e.code())) throw e;
                try { Thread.sleep(5L * attempt); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); throw e; }
            }
        }
    }

    /** How often an entry is written again after a sequence clash. */
    static final int MAX_ATTEMPTS = 5;

    /** Whether the audit_lock row is known to be there (it is made by the first entry written outside a transaction). */
    private volatile boolean lockRowReady;

    /**
     * Makes the audit_lock row when it is missing, in a statement of its own: a failed insert inside the entry's
     * transaction would spoil it (PostgreSQL). Another node making it at the same moment is fine.
     */
    private void ensureLockRow() {
        try {
            if (db.one("SELECT id FROM audit_lock WHERE id = 1") == null) {
                Map<String, Object> last = db.one("SELECT seq FROM audit ORDER BY seq DESC LIMIT 1");
                db.update("INSERT INTO audit_lock (id, last_seq) VALUES (1, ?)", last == null ? 0L : ((Number) last.get("seq")).longValue());
            }
        } catch (RuntimeException e) { /* made by another node meanwhile, or not there yet: the clash retry covers the entry */ }
        lockRowReady = true;
    }

    /** Locks the one audit_lock row for this transaction (every node's writer waits here); false when the row is missing. */
    private boolean lockSequence() {
        if (db.update("UPDATE audit_lock SET last_seq = last_seq WHERE id = 1") > 0) return true;
        lockRowReady = false;   // made again before the next entry written outside a transaction
        return false;
    }

    /**
     * Who did it, in at most max characters: a runner's or an agent's long name loses its beginning ("agent:… invoices
     * for ann"), never the kind before the colon nor the person after it. What was done is not refused for a long name.
     */
    public static String fitActor(String actor, int max) {
        if (actor == null || actor.length() <= max) return actor;
        int colon = actor.indexOf(':');
        String kind = colon > 0 && colon < 20 ? actor.substring(0, colon + 1) : "";
        int from = actor.length() - (max - kind.length() - 1);
        if (Character.isLowSurrogate(actor.charAt(from))) from++;
        return kind + "\u2026" + actor.substring(from);
    }

    private void write(String who, String action, String objectType, String objectId, Object details, String result, String ip) {
        String actor = fitActor(who, 120);
        db.tx(() -> {
            boolean locked = lockSequence();
            Map<String, Object> last = db.one("SELECT seq, hash FROM audit ORDER BY seq DESC LIMIT 1");
            long seq = last == null ? 1 : ((Number) last.get("seq")).longValue() + 1;
            String prev = last == null ? ZERO : (String) last.get("hash");
            String ts = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString();
            String det = details == null ? "" : details instanceof String s ? s : JsonLite.write(details);
            if (det.length() > MAX_DETAILS && details instanceof Map<?, ?> m) det = shorten(m);
            if (det.length() > MAX_DETAILS) det = det.substring(0, MAX_DETAILS) + "...";
            // chain version 2 (manage review AU1): every column, the From address included, is in the hash
            String text = lineV2(prev, seq, ts, actor, action, objectType, objectId, det, result, ip);
            Supplier<byte[]> k = key;
            byte[] kb = k == null ? null : k.get();
            String hash = kb == null ? Security.sha256(text) : hmac(kb, text);
            db.update("INSERT INTO audit (seq, ts, actor, action, object_type, object_id, details, result, ip, prev_hash, hash, alg) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                    seq, Instant.parse(ts), actor, action, objectType, objectId, det, result, ip, prev, hash, kb == null ? "s2" : "h2");
            if (locked) db.update("UPDATE audit_lock SET last_seq = ? WHERE id = 1", seq);
            var l = listener;
            if (l != null) {
                Map<String, Object> e = new HashMap<>();
                e.put("seq", seq); e.put("ts", ts); e.put("actor", actor); e.put("action", action); e.put("object_type", objectType);
                e.put("object_id", objectId); e.put("details", det); e.put("result", result); e.put("ip", ip);
                try { l.accept(e); } catch (RuntimeException ignored) { /* forwarding never fails the action */ }
            }
            return null;
        });
    }

    /** How many entries a check reads at a time (it never holds the whole trail in memory). */
    static final int VERIFY_CHUNK = 2000;

    /** Re-computes the whole chain (see {@link #verify(boolean)}). */
    public Map<String, Object> verify() { return verify(false); }

    /**
     * Re-computes the chain and compares it with the checkpoints, reading the entries in chunks. From the last
     * checkpoint: starts at the newest checkpoint kept beside the database whose entry still has the checkpoint's hash,
     * and checks only what came after it (the quick check); otherwise from the first kept entry. Returns {valid,
     * records, keyed, checkpoints, archived_through?, from_seq?, broken_at?, reason?}.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> verify(boolean fromLastCheckpoint) {
        Map<String, Object> head = db.one("SELECT seq, prev_hash FROM audit ORDER BY seq LIMIT 1");
        Map<String, Object> out = new LinkedHashMap<>();
        if (head == null) return Map.of("valid", true, "records", 0);
        long first = ((Number) head.get("seq")).longValue();
        String prev = ZERO;
        if (first > 1) {
            // the start was archived: an audit.purged entry must vouch for exactly where the chain was cut
            String start = (String) head.get("prev_hash");
            boolean vouched = false;
            for (Map<String, Object> r : db.query("SELECT details FROM audit WHERE action = 'audit.purged'")) {
                try {
                    Map<String, Object> d = (Map<String, Object>) JsonLite.parse((String) r.get("details"));
                    if (((Number) d.get("through_seq")).longValue() == first - 1 && start.equals(d.get("through_hash"))) vouched = true;
                } catch (RuntimeException ignored) { }
            }
            if (!vouched) return Map.of("valid", false, "records", 0, "broken_at", first, "reason", "entries before " + first + " are missing and no archive record vouches for them");
            prev = start;
            out.put("archived_through", first - 1);
        }
        // checkpoints kept outside the database (seq -> [when, hash]); they must match what the database holds now
        TreeMap<Long, String[]> cps = new TreeMap<>();
        Path cp = dataDir == null ? null : dataDir.resolve("audit-checkpoints.log");
        if (cp != null && Files.exists(cp)) {
            try {
                for (String l : Files.readAllLines(cp, StandardCharsets.UTF_8)) {
                    String[] p = l.trim().split("\\s+");
                    if (p.length < 3) continue;
                    long seq = Long.parseLong(p[1]);
                    if (seq >= first) cps.put(seq, new String[] { p[0], p[2] });   // older ones were archived since
                }
            } catch (Exception e) { return Map.of("valid", false, "records", 0, "reason", "the checkpoint file cannot be read: " + e.getMessage()); }
        }
        Supplier<byte[]> k = key;
        byte[] kb = k == null ? null : k.get();
        long expected = first, count = 0;
        boolean keyed = false, v2 = false;
        int checked = 0;
        if (fromLastCheckpoint) {
            for (Long s : cps.descendingKeySet()) {
                Map<String, Object> r = db.one("SELECT seq, hash, alg FROM audit WHERE seq = ?", s);
                if (r == null) continue;   // written after the newest entry? then the chain end is checked below
                String[] c = cps.get(s);
                if (!c[1].equals(r.get("hash"))) return Map.of("valid", false, "records", 0, "broken_at", s, "reason", "the database does not match the checkpoint of " + c[0]);
                prev = c[1]; expected = s + 1; checked = 1;
                keyed = isKeyed(r.get("alg")); v2 = isV2(r.get("alg"));
                out.put("from_seq", s);
                break;
            }
        }
        while (true) {
            List<Map<String, Object>> rows = db.query("SELECT seq, ts, actor, action, object_type, object_id, details, result, ip, prev_hash, hash, alg FROM audit WHERE seq >= ? ORDER BY seq LIMIT "
                    + VERIFY_CHUNK, expected);
            for (Map<String, Object> r : rows) {
                long seq = ((Number) r.get("seq")).longValue();
                Object alg = r.get("alg");
                if (alg != null && !isKeyed(alg) && !isV2(alg)) return broken(count, seq, "the entry names an unknown chain version");
                boolean rowKeyed = isKeyed(alg), rowV2 = isV2(alg);
                if (rowKeyed && kb == null) return broken(count, seq, "the audit key is not available");
                // once the chain is keyed, an unkeyed entry after it means someone rewrote it without the key
                if (keyed && !rowKeyed) return broken(count, seq, "an entry was rewritten without the audit key");
                // once entries hash every column, an older-form entry after them means someone rewrote it the old way
                if (v2 && !rowV2) return broken(count, seq, "an entry was rewritten in the older form, which leaves the From address out");
                String ts = Instant.parse(String.valueOf(r.get("ts"))).toString();
                String text = rowV2 ? lineV2(prev, seq, ts, r.get("actor"), r.get("action"), r.get("object_type"), r.get("object_id"), r.get("details"), r.get("result"), r.get("ip"))
                        : line(prev, seq, ts, r.get("actor"), r.get("action"), r.get("object_type"), r.get("object_id"), r.get("details"), r.get("result"));
                String hash = rowKeyed ? hmac(kb, text) : Security.sha256(text);
                if (seq != expected || !prev.equals(r.get("prev_hash")) || !hash.equals(r.get("hash"))) return Map.of("valid", false, "records", count, "broken_at", seq);
                String[] c = cps.get(seq);
                if (c != null) {
                    if (!c[1].equals(hash)) return broken(count, seq, "the database does not match the checkpoint of " + c[0]);
                    checked++;
                }
                keyed |= rowKeyed; v2 |= rowV2;
                prev = hash; expected++; count++;
            }
            if (rows.size() < VERIFY_CHUNK) break;
        }
        // a checkpoint past the last entry: entries at the end were removed
        Map.Entry<Long, String[]> lastCp = cps.lastEntry();
        if (lastCp != null && lastCp.getKey() >= expected) return broken(count, lastCp.getKey(), "the database does not match the checkpoint of " + lastCp.getValue()[0]);
        out.put("valid", true); out.put("records", count); out.put("keyed", keyed); out.put("checkpoints", checked);
        return out;
    }

    private static boolean isKeyed(Object alg) { return "h1".equals(alg) || "h2".equals(alg); }
    private static boolean isV2(Object alg) { return "h2".equals(alg) || "s2".equals(alg); }

    private static Map<String, Object> broken(long count, long seq, String reason) {
        return Map.of("valid", false, "records", count, "broken_at", seq, "reason", reason);
    }

    /** Hourly: the last sequence number and hash, to a file beside the database and (as an entry) to the SIEM. */
    synchronized void checkpointIfDue() {
        Path dir = dataDir;
        if (dir == null) return;
        Map<String, Object> last = db.one("SELECT seq, hash, ts, action FROM audit ORDER BY seq DESC LIMIT 1");
        if (last == null || "audit.checkpoint".equals(last.get("action"))) return;   // nothing new since the last one
        Map<String, Object> lastCp = db.one("SELECT ts FROM audit WHERE action = 'audit.checkpoint' ORDER BY seq DESC LIMIT 1");
        if (lastCp != null && Instant.parse(String.valueOf(lastCp.get("ts"))).isAfter(Instant.now().minus(Duration.ofHours(1)))) return;
        long seq = ((Number) last.get("seq")).longValue();
        String hash = (String) last.get("hash");
        try {
            Files.writeString(dir.resolve("audit-checkpoints.log"), Instant.now() + " " + seq + " " + hash + System.lineSeparator(), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception e) { return; }
        record("system", "audit.checkpoint", "audit", String.valueOf(seq), Map.of("upto_seq", seq, "upto_hash", hash), "ok", null);
    }

    /**
     * Retention: writes entries older than {@code days} to audit-archive/audit-through-SEQ.jsonl.gz, then removes them and
     * records where the chain was cut. Returns the number removed. Keeps the newest checkpoint period at least.
     */
    synchronized int purgeOlderThan(int days) {
        Path dir = dataDir;
        if (days <= 0 || dir == null) return 0;
        Instant cutoff = Instant.now().minus(Duration.ofDays(days));
        Map<String, Object> lastOld = db.one("SELECT seq, hash FROM audit WHERE ts < ? ORDER BY seq DESC LIMIT 1", cutoff);
        if (lastOld == null) return 0;
        long through = ((Number) lastOld.get("seq")).longValue();
        if (db.one("SELECT seq FROM audit WHERE seq > ?", through) == null) return 0;   // never remove the newest entry
        List<Map<String, Object>> old = db.query("SELECT * FROM audit WHERE seq <= ? ORDER BY seq", through);
        Path archive = dir.resolve("audit-archive").resolve("audit-through-" + through + ".jsonl.gz");
        try {
            Files.createDirectories(archive.getParent());
            try (Writer w = new OutputStreamWriter(new GZIPOutputStream(Files.newOutputStream(archive)), StandardCharsets.UTF_8)) {
                for (Map<String, Object> r : old) {
                    Map<String, Object> m = new LinkedHashMap<>(r);
                    m.replaceAll((k, v) -> v instanceof java.util.Date || v instanceof java.time.temporal.Temporal ? String.valueOf(v) : v);
                    w.write(JsonLite.write(m)); w.write('\n');
                }
            }
        } catch (Exception e) { return 0; }   // without the archive nothing is removed
        db.update("DELETE FROM audit WHERE seq <= ?", through);
        record("system", "audit.purged", "audit", archive.getFileName().toString(),
            Map.of("through_seq", through, "through_hash", lastOld.get("hash"), "entries", old.size(), "days", days, "archive", archive.toString()), "ok", null);
        return old.size();
    }
}
