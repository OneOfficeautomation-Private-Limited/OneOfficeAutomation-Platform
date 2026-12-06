package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.*;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Feedback on AI answers (Phase 4.13): kept with a snapshot of the question and the answer, personal data masked and
 * cut; the same answer rated again by the same person changes the one record; a run's answers need View on the run and
 * take the agent from the run; audited without the texts; purged after ai_feedback_retention_days.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AiFeedbackTest {
    Db db; ControlRoom cr; ControlRoom.User admin, bob; ControlRoomServer server;

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-ai-feedback");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        bob = RepositoryLifecycleTest.person(cr, admin, "bob", "bot_runner");
        db.update("INSERT INTO runs (id, bot_path, version, device_id, status, requested_by, source, created, cancel_requested, pause_requested) VALUES (?,?,?,?,?,?,?,?,?,?)",
                "run_fb", "Fin/Reply.flow.json", 1, "dev", "success", "admin", "manual", Instant.now(), false, false);
        server = new ControlRoomServer(cr, "127.0.0.1", 0);
        server.start();
    }

    @AfterAll void stop() { server.stop(); cr.triggerPollers.stop(); db.close(); }

    @Test void feedbackIsKeptMaskedAndARatingAgainChangesIt() {
        String longAnswer = "Write to jane.doe@example.com about it. " + "x".repeat(3000);
        Map<String, Object> r = new AiFeedback(cr).save(bob, Map.of("kind", "agent_step", "rating", -1, "ref", "agent_step:run_fb:s2", "run_id", "run_fb", "step_id", "s2",
                "bot_path", "Somewhere/Else.flow.json", "question", "Reply to +44 20 7946 0958", "answer", longAnswer, "comment", "It promised a refund to jane.doe@example.com"), null);
        Map<String, Object> row = db.one("SELECT * FROM ai_feedback WHERE id = ?", r.get("id"));
        assertEquals("bob", row.get("username"));
        assertEquals(-1, ((Number) row.get("rating")).intValue());
        assertEquals("Fin/Reply.flow.json", row.get("bot_path"), "the agent comes from the run, not from the caller");
        assertEquals("s2", row.get("step_id"));
        assertFalse(String.valueOf(row.get("answer")).contains("jane.doe@example.com"), "personal data masked: " + row.get("answer"));
        assertEquals(2000, String.valueOf(row.get("answer")).length(), "cut at 2,000 characters");
        assertFalse(String.valueOf(row.get("comment_text")).contains("jane.doe@example.com"));
        assertFalse(String.valueOf(row.get("question")).contains("7946 0958"), String.valueOf(row.get("question")));

        Map<String, Object> again = new AiFeedback(cr).save(bob, Map.of("kind", "agent_step", "rating", "up", "ref", "agent_step:run_fb:s2", "run_id", "run_fb", "step_id", "s2"), null);
        assertEquals(r.get("id"), again.get("id"));
        assertEquals(true, again.get("changed"));
        Map<String, Object> after = db.one("SELECT rating, comment_text, answer FROM ai_feedback WHERE id = ?", r.get("id"));
        assertEquals(1, ((Number) after.get("rating")).intValue());
        assertNotNull(after.get("comment_text"), "a new thumbs keeps the comment");
        assertNotNull(after.get("answer"), "and the snapshot");
        assertEquals(1L, ((Number) db.one("SELECT COUNT(*) AS n FROM ai_feedback WHERE ref = ?", "agent_step:run_fb:s2").get("n")).longValue());
        Map<String, Object> audit = db.one("SELECT action, details FROM audit WHERE action = ? ORDER BY seq DESC LIMIT 1", "ai.feedback");
        assertNotNull(audit);
        assertFalse(String.valueOf(audit.get("details")).contains("refund"), "the audit keeps no texts");
    }

    @Test void itIsChecked() {
        AiFeedback f = new AiFeedback(cr);
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> f.save(bob, Map.of("kind", "poem", "rating", 1, "ref", "x"), null)).code());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> f.save(bob, Map.of("kind", "chat", "rating", 5, "ref", "x"), null)).code());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> f.save(bob, Map.of("kind", "run_explain", "rating", 1, "ref", "x"), null)).code(), "needs the run");
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> f.save(bob, Map.of("kind", "agent_step", "rating", 1, "ref", "x", "run_id", "run_fb"), null)).code(), "needs the step");
        assertEquals("CR.NOT_FOUND", assertThrows(OoaException.class, () -> f.save(bob, Map.of("kind", "run_explain", "rating", 1, "ref", "x", "run_id", "run_none"), null)).code());
        cr.folders.setPermissions(admin, "Fin", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
        try { assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> f.save(bob, Map.of("kind", "run_explain", "rating", 1, "ref", "x", "run_id", "run_fb"), null)).code()); }
        finally { cr.folders.setPermissions(admin, "Fin", List.of(), null); }
        // a chat answer needs no run
        assertEquals("chat", f.save(bob, Map.of("kind", "chat", "rating", 1, "ref", "chat:s1:3", "question", "what are my runs", "answer", "You have no runs yet."), null).get("kind"));
    }

    @Test void oldFeedbackIsPurgedWithTheOtherHistory() throws Exception {
        assertEquals(365, ((Number) cr.platform.setting("ai_feedback_retention_days")).intValue(), "kept a year unless changed");
        db.update("INSERT INTO ai_feedback (id, ts, username, kind, rating) VALUES (?,?,?,?,?)", "fb_old", Instant.now().minus(Duration.ofDays(400)), "bob", "chat", 1);
        db.update("INSERT INTO ai_feedback (id, ts, username, kind, rating) VALUES (?,?,?,?,?)", "fb_new", Instant.now().minus(Duration.ofDays(10)), "bob", "chat", 1);
        java.lang.reflect.Field last = Platform.class.getDeclaredField("lastPurge");
        last.setAccessible(true);
        last.set(cr.platform, Instant.EPOCH);
        cr.platform.purgeIfDue();
        assertNull(db.one("SELECT id FROM ai_feedback WHERE id = ?", "fb_old"));
        assertNotNull(db.one("SELECT id FROM ai_feedback WHERE id = ?", "fb_new"));
        assertNotNull(db.one("SELECT seq FROM audit WHERE action = ?", "ai.feedback_purged"));
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> cr.platform.updateSettings(admin, Map.of("ai_feedback_retention_days", -1), null)).code());
        assertTrue(TenantMove.HISTORY.contains("ai_feedback"), "moved with the run history in tenant moves");
    }

    @SuppressWarnings("unchecked")
    @Test void theRouteTakesIt() throws Exception {
        String token = (String) cr.login("admin", "Admin-Passw0rd-2026", null).get("token");
        HttpResponse<String> res = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/api/ai/feedback"))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"kind\":\"run_explain\",\"rating\":1,\"ref\":\"run_explain:run_fb\",\"run_id\":\"run_fb\",\"answer\":\"The portal was slow.\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, res.statusCode(), res.body());
        assertEquals("run_explain", ((Map<String, Object>) JsonLite.parse(res.body())).get("kind"));
    }
}
