package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Manage review 22 Dec 2026, audit trail: AU1 (the From address is in the hash; older entries still verify the old
 * way), AU2 (two writers never take the same number), AU3 (an export from a fixed top, no duplicates or gaps while
 * records are written, and it says when it was cut) and AU4 (export permission, checks in chunks and from the last
 * checkpoint, the Who filter's list of people).
 */
class ManageReviewAuditTest {
    Path data; Db db; ControlRoom cr; ControlRoom.User admin;

    @BeforeEach void start() throws Exception {
        data = Files.createTempDirectory("ooa-mr-audit");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
    }
    @AfterEach void stop() { cr.triggerPollers.stop(); db.close(); }

    long last() { return ((Number) db.one("SELECT seq FROM audit ORDER BY seq DESC LIMIT 1").get("seq")).longValue(); }

    /** A version-1 line, as entries before the manage review were hashed (no From address). */
    static String v1(String prev, Map<String, Object> r) {
        return prev + "|" + r.get("seq") + "|" + Instant.parse(String.valueOf(r.get("ts"))) + "|" + r.get("actor") + "|" + r.get("action") + "|" + r.get("object_type") + "|"
            + r.get("object_id") + "|" + (r.get("details") == null ? "" : r.get("details")) + "|" + r.get("result");
    }

    // ---------------------------------------------------------------- AU1

    @Test void theFromAddressIsInTheHashSoChangingItIsCaught() {
        cr.audit.record("admin", "test.event", "thing", "t1", Map.of("n", 1), "ok", "10.0.0.1");
        long seq = last();
        cr.audit.record("admin", "test.event", "thing", "t2", null, "ok", "10.0.0.2");
        assertEquals("h2", db.one("SELECT alg FROM audit WHERE seq = ?", seq).get("alg"));
        assertEquals(true, cr.audit.verify().get("valid"));
        db.update("UPDATE audit SET ip = ? WHERE seq = ?", "203.0.113.9", seq);
        Map<String, Object> bad = cr.audit.verify();
        assertEquals(false, bad.get("valid"), String.valueOf(bad));
        assertEquals(seq, ((Number) bad.get("broken_at")).longValue());
    }

    @Test void olderEntriesVerifyTheOldWayAndCannotBeWrittenBackInTheOldForm() {
        // entries made before the change: version 1 (keyed), without the address in the hash
        long before = last();
        String prev = (String) db.one("SELECT hash FROM audit WHERE seq = ?", before).get("hash");
        for (int i = 1; i <= 3; i++) {
            long seq = before + i;
            Map<String, Object> r = new HashMap<>(Map.of("seq", seq, "ts", Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString(), "actor", "old",
                "action", "test.old", "object_type", "thing", "object_id", "o" + i, "details", "", "result", "ok"));
            String h = Audit.hmac(cr.auditKey(), v1(prev, r));
            db.update("INSERT INTO audit (seq, ts, actor, action, object_type, object_id, details, result, ip, prev_hash, hash, alg) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                seq, Instant.parse((String) r.get("ts")), "old", "test.old", "thing", "o" + i, "", "ok", "10.1.1.1", prev, h, "h1");
            prev = h;
        }
        // the entries written at start were version 2 already, so an h1 entry after them is refused
        Map<String, Object> mixed = cr.audit.verify();
        assertEquals(false, mixed.get("valid"));
        assertTrue(String.valueOf(mixed.get("reason")).contains("older form"), String.valueOf(mixed));
        // a trail that starts with version-1 entries (an upgraded install) verifies, and new entries chain on in version 2
        db.update("DELETE FROM audit WHERE seq <= ?", before);
        rechainFromStart();
        cr.audit.record("admin", "test.new", "thing", "n1", null, "ok", "10.0.0.5");
        Map<String, Object> v = cr.audit.verify();
        assertEquals(true, v.get("valid"), String.valueOf(v));
        assertEquals(4L, ((Number) v.get("records")).longValue());
        assertEquals("h2", db.one("SELECT alg FROM audit WHERE object_id = 'n1'").get("alg"));
    }

    /** Renumbers the remaining (version-1) entries from 1 with fresh version-1 hashes, as an install before the change had them. */
    void rechainFromStart() {
        String prev = Audit.ZERO;
        long seq = 1;
        for (Map<String, Object> r : db.query("SELECT * FROM audit ORDER BY seq")) {
            db.update("UPDATE audit SET seq = ? WHERE seq = ?", seq, r.get("seq"));
            r.put("seq", seq);
            String h = Audit.hmac(cr.auditKey(), v1(prev, r));
            db.update("UPDATE audit SET prev_hash = ?, hash = ? WHERE seq = ?", prev, h, seq);
            prev = h; seq++;
        }
    }

    // ---------------------------------------------------------------- AU2

    @Test void twoServerNodesWritingAtOnceNeverTakeTheSameNumber() throws Exception {
        Audit other = new Audit(db);   // a second node: its own writer, the same database
        other.protect(cr::auditKey, data);
        long start = last();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<?>> done = new ArrayList<>();
        for (int t = 0; t < 4; t++) {
            Audit a = t % 2 == 0 ? cr.audit : other;
            int node = t;
            done.add(pool.submit(() -> { for (int i = 0; i < 40; i++) a.record("node" + node, "test.parallel", "thing", node + "-" + i, null, "ok", null); return null; }));
        }
        for (Future<?> f : done) f.get(60, TimeUnit.SECONDS);
        pool.shutdown();
        assertEquals(160, cr.count("SELECT COUNT(*) AS n FROM audit WHERE action = 'test.parallel'"), "no action lost its audit record");
        assertEquals(start + 160, last());
        assertEquals(true, cr.audit.verify().get("valid"));
        assertEquals(last(), ((Number) db.one("SELECT last_seq FROM audit_lock WHERE id = 1").get("last_seq")).longValue());
    }

    @Test void aMissingLockRowIsMadeAgain() {
        db.update("DELETE FROM audit_lock");
        cr.audit.record("admin", "test.event", "thing", "x", null, "ok", null);   // written without the lock, then it is made again
        cr.audit.record("admin", "test.event", "thing", "y", null, "ok", null);
        assertNotNull(db.one("SELECT last_seq FROM audit_lock WHERE id = 1"));
        assertEquals(true, cr.audit.verify().get("valid"));
    }

    // ---------------------------------------------------------------- AU3

    /** An export target that writes new records (same action) while the export runs, as a busy server would. */
    final class Busy implements Appendable {
        final StringBuilder sb = new StringBuilder();
        int lines;
        public Appendable append(CharSequence s) { sb.append(s); if (++lines % 50 == 0) cr.audit.record("admin", "test.export", "thing", "during", null, "ok", null); return this; }
        public Appendable append(CharSequence s, int a, int b) { return append(s.subSequence(a, b)); }
        public Appendable append(char c) { return append(String.valueOf(c)); }
    }

    List<Long> seqs(String csv) {
        List<Long> out = new ArrayList<>();
        for (String l : csv.split("\r\n")) if (!l.isEmpty() && Character.isDigit(l.charAt(0))) out.add(Long.parseLong(l.substring(0, l.indexOf(','))));
        return out;
    }

    @Test void anExportGivesNoDuplicatesOrGapsWhileRecordsAreWritten() throws IOException {
        for (int i = 0; i < 2300; i++) cr.audit.record("admin", "test.export", "thing", "e" + i, null, "ok", null);
        Map<String, String> f = Map.of("action", "test.export");
        AuditExport.Plan plan = AuditExport.plan(cr, admin, f);
        assertEquals(2300, plan.matching());
        assertFalse(plan.cut());
        Busy out = new Busy();
        assertEquals(2300, AuditExport.write(cr, admin, f, plan, out, null));
        List<Long> got = seqs(out.sb.toString());
        assertEquals(2300, got.size());
        assertEquals(2300, new HashSet<>(got).size(), "no record twice");
        assertTrue(got.stream().allMatch(s -> s <= plan.top()), "nothing written after the export started");
        for (int i = 1; i < got.size(); i++) assertTrue(got.get(i) < got.get(i - 1), "newest first, in order");
        assertTrue(cr.count("SELECT COUNT(*) AS n FROM audit WHERE action = 'test.export'") > 2300, "records were written meanwhile");
        // oldest first pages upwards the same way
        Busy up = new Busy();
        AuditExport.write(cr, admin, Map.of("action", "test.export", "sort", "oldest"), AuditExport.plan(cr, admin, Map.of("action", "test.export", "sort", "oldest")), up, null);
        List<Long> asc = seqs(up.sb.toString());
        assertEquals(new HashSet<>(asc).size(), asc.size());
        for (int i = 1; i < asc.size(); i++) assertTrue(asc.get(i) > asc.get(i - 1));
    }

    @Test @SuppressWarnings("unchecked")
    void anExportSaysWhenItWasCut() throws IOException {
        for (int i = 0; i < 30; i++) cr.audit.record("admin", "test.cut", "thing", "c" + i, null, "ok", null);
        AuditExport.Plan plan = AuditExport.plan(cr, admin, Map.of("action", "test.cut"), 10);
        assertTrue(plan.cut());
        assertEquals(30, plan.matching());
        assertEquals(10, plan.records());
        StringBuilder sb = new StringBuilder();
        assertEquals(10, AuditExport.write(cr, admin, Map.of("action", "test.cut"), plan, sb, null));
        Map<String, Object> rec = ((List<Map<String, Object>>) cr.auditSearch(admin, Map.of("action", "audit.export", "limit", "1")).get("records")).get(0);
        assertTrue(String.valueOf(rec.get("details")).contains("\"cut_at\":10"), String.valueOf(rec.get("details")));
    }

    // ---------------------------------------------------------------- AU4

    @Test void exportingNeedsItsOwnPermission() {
        cr.platform.saveRole(admin, "auditor", "Reads the audit trail", List.of("audit.view"), null);
        cr.platform.saveRole(admin, "exporter", "Exports the audit trail", List.of("audit.view", "audit.export"), null);
        ControlRoom.User reader = RepositoryLifecycleTest.person(cr, admin, "rita", "auditor");
        ControlRoom.User exporter = RepositoryLifecycleTest.person(cr, admin, "eric", "exporter");
        assertNotNull(cr.auditSearch(reader, Map.of()).get("records"), "seeing stays with audit.view");
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> cr.auditCsv(reader, Map.of(), null)).code());
        assertTrue(cr.auditCsv(exporter, Map.of(), null).startsWith("seq,time,actor"));
        assertTrue(Rbac.ADMIN_ONLY.contains("audit.export"));
        assertTrue(cr.can(admin, "audit.export"));
    }

    @Test void theWhoFilterAsksTheServerForEveryone() {
        RepositoryLifecycleTest.person(cr, admin, "dana", "viewer");
        cr.audit.record("dana", "test.event", "thing", "d", null, "ok", null);
        List<String> all = AuditExport.actors(cr, admin, "", 200);
        assertTrue(all.contains("admin") && all.contains("dana"), String.valueOf(all));
        assertEquals(List.of("dana"), AuditExport.actors(cr, admin, "DAN", 200));
        ControlRoom.User viewer = new ControlRoom.User("dana", "dana", "viewer", "dana", false);
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> AuditExport.actors(cr, viewer, "", 10)).code());
    }

    @Test void checksReadInChunksAndCanStartFromTheLastCheckpoint() {
        for (int i = 0; i < Audit.VERIFY_CHUNK + 150; i++) cr.audit.record("admin", "test.chunk", "thing", "k" + i, null, "ok", null);
        Map<String, Object> full = cr.audit.verify();
        assertEquals(true, full.get("valid"), String.valueOf(full));
        assertEquals(last(), ((Number) full.get("records")).longValue(), "every record across chunks");
        cr.audit.checkpointIfDue();
        long cp = last() - 1;   // the checkpoint entry seals the record before it
        for (int i = 0; i < 5; i++) cr.audit.record("admin", "test.after", "thing", "a" + i, null, "ok", null);
        Map<String, Object> quick = cr.audit.verify(true);
        assertEquals(true, quick.get("valid"), String.valueOf(quick));
        assertEquals(cp, ((Number) quick.get("from_seq")).longValue());
        assertEquals(6L, ((Number) quick.get("records")).longValue(), "the checkpoint entry and the five after it");
        assertEquals(true, quick.get("keyed"));
        // an edit after the checkpoint is caught by the quick check; one before it needs the full check (or the checkpoint)
        db.update("UPDATE audit SET details = ? WHERE object_id = 'a2'", "{\"x\":1}");
        assertEquals(false, cr.audit.verify(true).get("valid"));
        db.update("UPDATE audit SET details = ? WHERE object_id = 'a2'", "");
        assertEquals(true, cr.audit.verify(true).get("valid"));
        db.update("UPDATE audit SET details = ? WHERE object_id = 'k5'", "{\"x\":1}");
        assertEquals(true, cr.audit.verify(true).get("valid"), "the quick check starts after it");
        assertEquals(false, cr.audit.verify().get("valid"));
    }
}
