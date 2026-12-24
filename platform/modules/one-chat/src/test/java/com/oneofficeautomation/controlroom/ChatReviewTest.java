package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.conversation.ChatEngine.ChatBot;
import com.oneofficeautomation.conversation.ChatPlatform;
import com.oneofficeautomation.conversation.Conversation;
import com.oneofficeautomation.modules.chat.Chat;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Run review part 2, One Chat (C1-C11): approvals refused for disabled people, expired or changed requests; a yes bound
 * to its card; one fallback chat per service chat; history that always fits; who may chat; delete and audit; the cached
 * catalogue; Your chats paged and searched; one message limit and a per-person rate.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ChatReviewTest {
    static final HttpClient HTTP = HttpClient.newHttpClient();
    Db db; ControlRoom cr; ControlRoomServer server; Chat chat; ControlRoom.User admin; String base, adminToken, device;

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-chat-review");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        adminToken = (String) cr.login("admin", "Admin-Passw0rd-2026", null).get("token");
        cr.checkin(admin, ChatTest.INVOICES, ChatTest.flow("process_invoices", "Process vendor invoices", "Posts a vendor's open invoices.",
                "[{\"name\":\"vendor\",\"type\":\"String\",\"direction\":\"input\",\"required\":true,\"enum\":[\"Acme\",\"Globex\"]}]",
                "{\"examples\":[\"post today's invoices for acme\"],\"risk\":\"R2\"}"), "v1", true, null);
        cr.checkin(admin, ChatTest.AGING, ChatTest.flow("aging", "AP aging report", "Read-only payables aging.", "[]", "{\"examples\":[\"show payables aging\"],\"risk\":\"R0\"}"), "v1", true, null);
        cr.checkin(admin, ChatTest.PAYMENT, ChatTest.flow("payment", "Vendor payment run", "Pays due invoices.", "[]", "{\"examples\":[\"start the payment run\"],\"risk\":\"R3\"}"), "v1", true, null);
        device = (String) cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "PC-1", "pc-1", "Windows 11", "0.2.0", null).get("device_id");
        cr.platform.updateSettings(admin, Map.of("chat_runner", device), null);
        server = new ControlRoomServer(cr, "127.0.0.1", 0);
        server.start();
        base = "http://127.0.0.1:" + server.port();
        chat = cr.modules.service(Chat.class);
    }

    @AfterAll void stop() { server.stop(); cr.triggerPollers.stop(); db.close(); }

    String tokenOf(String name, String role) {
        String temp = (String) cr.createUser(admin, name, name, role, null).get("temporary_password");
        String t0 = (String) cr.login(name, temp, null).get("token");
        cr.changePassword(cr.session(t0), temp, "Passw0rd-" + name + "-2026", t0, null);
        return (String) cr.login(name, "Passw0rd-" + name + "-2026", null).get("token");
    }

    HttpResponse<String> call(String method, String path, Object body, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).header("Authorization", "Bearer " + token).header("X-OOA-Request", "1")
                .header("Content-Type", "application/json").method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(JsonLite.write(body)));
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> json(HttpResponse<String> r) { return (Map<String, Object>) JsonLite.parse(r.body()); }

    long runs(String user) { return ((Number) db.one("SELECT COUNT(*) AS n FROM runs WHERE requested_by = ?", user).get("n")).longValue(); }

    String status(String taskId) { return String.valueOf(db.one("SELECT status FROM human_tasks WHERE id = ?", taskId).get("status")); }

    /** An R3 request from chat, waiting in the Task inbox: its task id. */
    String askForPayment(ControlRoom.User u) {
        Map<String, Object> c = chat.message(u, null, "start the payment run", null);
        assertEquals("confirm", c.get("kind"), String.valueOf(c));
        Map<String, Object> a = chat.message(u, (String) c.get("session_id"), "yes", null);
        assertEquals("awaiting_approval", a.get("kind"), String.valueOf(a));
        return (String) a.get("task_id");
    }

    @SuppressWarnings("unchecked")
    void changeRequest(String taskId, String key, Object value) {
        Map<String, Object> d = new LinkedHashMap<>((Map<String, Object>) JsonLite.parse((String) db.one("SELECT data FROM human_tasks WHERE id = ?", taskId).get("data")));
        d.put(key, value);
        db.update("UPDATE human_tasks SET data = ? WHERE id = ?", JsonLite.write(d), taskId);
    }

    // ---- C1, C2: approvals ----

    @Test void approvingARequestOfADisabledPersonIsRefusedAndClosesIt() {
        ControlRoom.User ann = RepositoryLifecycleTest.person(cr, admin, "ann", "bot_runner");
        String task = askForPayment(ann);
        db.update("UPDATE users SET enabled = ? WHERE username = ?", false, "ann");
        try {
            OoaException e = assertThrows(OoaException.class, () -> cr.tasks.complete(admin, task, "approved", Map.of(), null, null));
            assertEquals("CHAT.REQUESTER_DISABLED", e.code());
            assertTrue(e.getMessage().contains("ann's account is disabled"), e.getMessage());
            assertNotNull(e.suggestedFix());
            assertEquals("cancelled", status(task), "closed, so it leaves the inbox");
            assertEquals(0, runs("ann"));
            assertNotNull(db.one("SELECT seq FROM audit WHERE action = ? AND object_id = ?", "chat.approval_closed", task));
        } finally { db.update("UPDATE users SET enabled = ? WHERE username = ?", true, "ann"); }
    }

    @Test void anApprovalStillStartsTheRunAsThePersonWhoAsked() {
        ControlRoom.User ben = RepositoryLifecycleTest.person(cr, admin, "ben", "bot_runner");
        String task = askForPayment(ben);
        String expires = String.valueOf(((Map<?, ?>) JsonLite.parse((String) db.one("SELECT data FROM human_tasks WHERE id = ?", task).get("data"))).get("expires"));
        assertTrue(Instant.parse(expires).isAfter(Instant.now().plusSeconds(23 * 3600)), "requests end after 24 hours by default: " + expires);
        Map<String, Object> done = cr.tasks.complete(admin, task, "approved", Map.of(), null, null);
        assertNotNull(done.get("run_id"), String.valueOf(done));
        assertEquals(1, runs("ben"));
    }

    @Test void expiredRequestsAreRefusedAndClosedByTheClock() {
        ControlRoom.User cid = RepositoryLifecycleTest.person(cr, admin, "cid", "bot_runner");
        String late = askForPayment(cid), waiting = askForPayment(cid);
        changeRequest(late, "expires", Instant.now().minusSeconds(60).toString());
        OoaException e = assertThrows(OoaException.class, () -> cr.tasks.complete(admin, late, "approved", Map.of(), null, null));
        assertEquals("CHAT.APPROVAL_EXPIRED", e.code());
        assertEquals("cancelled", status(late));

        changeRequest(waiting, "expires", Instant.now().minusSeconds(60).toString());
        assertTrue(chat.closeExpired() >= 1);
        assertEquals("cancelled", status(waiting));
        assertNotNull(db.one("SELECT id FROM human_tasks WHERE kind = ? AND assignee = ? AND description LIKE ?", "notification", "user:cid", "%closed without running%"),
                "the person who asked is told");
        assertEquals(0, runs("cid"));
        assertThrows(OoaException.class, () -> cr.platform.updateSettings(admin, Map.of("chat_approval_hours", 0), null));
    }

    @Test void changedInputsAreRefusedAtTheDecision() {
        ControlRoom.User dot = RepositoryLifecycleTest.person(cr, admin, "dot", "bot_runner");
        String task = askForPayment(dot);
        changeRequest(task, "inputs", Map.of("amount", "9999999"));
        OoaException e = assertThrows(OoaException.class, () -> cr.tasks.complete(admin, task, "approved", Map.of(), null, null));
        assertEquals("CHAT.APPROVAL_CHANGED", e.code());
        assertEquals(0, runs("dot"));
    }

    // ---- C3: the yes answers its own card ----

    @Test @SuppressWarnings("unchecked")
    void aYesConfirmsOnlyTheCardItWasGivenFor() {
        ControlRoom.User eve = RepositoryLifecycleTest.person(cr, admin, "eve", "bot_runner");
        Map<String, Object> c = chat.message(eve, null, "post today's invoices for acme", null);
        String sid = (String) c.get("session_id");
        Map<String, Object> card = (Map<String, Object>) c.get("confirmation");
        String id = (String) card.get("id"), hash = (String) card.get("input_hash");
        assertNotNull(hash, "the card carries its input hash");

        Map<String, Object> other = chat.message(eve, sid, "yes", null, new Conversation.Answer("cnf_from_another_tab", hash, null), null);
        assertEquals("refused", other.get("kind"));
        assertTrue(String.valueOf(other.get("reply")).contains("no longer the question"), String.valueOf(other));
        assertEquals("refused", chat.message(eve, sid, "yes", null, new Conversation.Answer(id, "0".repeat(64), null), null).get("kind"), "other inputs");
        Map<String, Object> typed = chat.message(eve, sid, "ok", null, new Conversation.Answer(null, null, "cnf_from_another_tab"), null);
        assertEquals("refused", typed.get("kind"), "a typed yes from a page that showed another card");
        assertEquals(0, runs("eve"), "nothing ran");

        Map<String, Object> started = chat.message(eve, sid, "yes", null, new Conversation.Answer(id, hash, null), null);
        assertEquals("started", started.get("kind"), String.valueOf(started));
        Map<String, Object> again = chat.message(eve, sid, "yes", null, new Conversation.Answer(id, hash, null), null);
        assertEquals("refused", again.get("kind"));
        assertTrue(String.valueOf(again.get("reply")).contains("has ended"), String.valueOf(again));
        assertEquals(1, runs("eve"));
        assertNotNull(db.one("SELECT seq FROM audit WHERE action = ? AND actor = ?", "chat.confirm_refused", "eve"));
    }

    // ---- C4: one fallback chat per service chat ----

    @Test @SuppressWarnings("unchecked")
    void whileTheServiceIsDownOneBuiltInChatStandsInForEachServiceChat() throws Exception {
        String fay = tokenOf("fay", "bot_runner");
        cr.platform.updateSettings(admin, Map.of("chat_engine", "service", "onechat_url", "http://127.0.0.1:1", "onechat_fallback", "builtin"), null);
        try {
            Map<String, Object> r1 = json(call("POST", "/api/chat", Map.of("session_id", "svc_1", "message", "hello"), fay));
            assertEquals("builtin", r1.get("engine"), String.valueOf(r1));
            assertEquals("svc_1", r1.get("session_id"), "the page keeps the chat it is in");
            assertTrue(String.valueOf(r1.get("notice")).contains("not carried over"), "says what was dropped: " + r1);
            Map<String, Object> r2 = json(call("POST", "/api/chat", Map.of("session_id", "svc_1", "message", "hello again"), fay));
            assertFalse(String.valueOf(r2.get("notice")).contains("not carried over"), "said once");
            List<Object> messages = (List<Object>) json(call("GET", "/api/chat/svc_1", null, fay)).get("messages");
            assertEquals(4, messages.size(), "one chat, not a new one per message: " + messages);
            assertEquals(1L, ((Number) db.one("SELECT COUNT(*) AS n FROM chat_sessions WHERE username = ?", "fay").get("n")).longValue());
        } finally { cr.platform.updateSettings(admin, Map.of("chat_engine", "builtin"), null); }
    }

    // ---- C5: history that always fits ----

    @Test @SuppressWarnings("unchecked")
    void aLongChatRollsAndAnOversizedOneStillSaves() {
        List<Object> h = new ArrayList<>();
        for (int i = 0; i < 50; i++)
            h.add(new LinkedHashMap<>(Map.of("role", i % 2 == 0 ? "user" : "assistant", "text", "x".repeat(1500), "rows", List.of(Map.of("cell", "y".repeat(2000))))));
        Map<String, Object> data = new LinkedHashMap<>(Map.of("id", "chat_big", "username", "admin", "history", h, "last_used", Instant.now().toString(), "lang", "en"));
        Map<String, Object> fitted = Chat.fit(data, Chat.MAX_STORED);
        assertTrue(JsonLite.write(fitted).length() <= Chat.MAX_STORED);
        List<Map<String, Object>> kept = (List<Map<String, Object>>) fitted.get("history");
        assertEquals(h.get(49), kept.get(kept.size() - 1), "the latest message is kept whole");

        ControlRoom.User gus = RepositoryLifecycleTest.person(cr, admin, "gus", "bot_runner");
        String sid = null;
        for (int i = 0; i < 30; i++) sid = (String) chat.message(gus, sid, "hello " + i + " " + "z".repeat(3900), null).get("session_id");
        List<Map<String, Object>> stored = chat.history(gus, sid);
        assertEquals("trimmed", stored.get(0).get("kind"), "a marker where older messages were");
        assertTrue(String.valueOf(stored.get(stored.size() - 2).get("text")).startsWith("hello 29"));
    }

    // ---- C6: who may chat ----

    @Test void chattingNeedsThePermissionAndTheModuleSwitchedOn() throws Exception {
        cr.platform.saveRole(admin, "runs_only", "Sees runs, no chat", List.of("runs.view"), null);
        String hal = tokenOf("hal", "runs_only"), ivy = tokenOf("ivy", "viewer");
        HttpResponse<String> refused = call("POST", "/api/chat", Map.of("message", "what are my runs"), hal);
        assertEquals(403, refused.statusCode());
        assertTrue(refused.body().contains("Use One Chat"), refused.body());
        assertEquals(200, call("POST", "/api/chat", Map.of("message", "what are my runs"), ivy).statusCode(), "built-in roles keep chat");
        cr.platform.updateSettings(admin, Map.of("chat_enabled", 0), null);
        try {
            HttpResponse<String> off = call("GET", "/api/chat", null, adminToken);
            assertEquals(403, off.statusCode());
            assertTrue(off.body().contains("switched off"), off.body());
        } finally { cr.platform.updateSettings(admin, Map.of("chat_enabled", 1), null); }
    }

    // ---- C7: retention, audit, delete ----

    @Test @SuppressWarnings("unchecked")
    void actionRequestsAreAuditedAndPeopleDeleteTheirOwnChats() throws Exception {
        String jo = tokenOf("joan", "bot_runner"), kim = tokenOf("kim", "bot_runner");
        Map<String, Object> c = json(call("POST", "/api/chat", Map.of("message", "post today's invoices for acme"), jo));
        String sid = (String) c.get("session_id");
        Map<String, Object> a = db.one("SELECT details FROM audit WHERE action = ? AND actor = ? ORDER BY seq DESC LIMIT 1", "chat.propose", "joan");
        String details = String.valueOf(a.get("details"));
        assertTrue(details.contains("post today's invoices for acme") && details.contains("Acme"), "the prompt and the resolved inputs: " + details);

        assertEquals(404, call("DELETE", "/api/chat/" + sid, null, kim).statusCode(), "someone else's chat stays invisible");
        assertEquals(200, call("DELETE", "/api/chat/" + sid, null, jo).statusCode());
        assertEquals(404, call("GET", "/api/chat/" + sid, null, jo).statusCode());
        assertNotNull(db.one("SELECT seq FROM audit WHERE action = ? AND object_id = ?", "chat.delete", sid));

        cr.platform.updateSettings(admin, Map.of("chat_keep_hours", 8760), null);
        assertThrows(OoaException.class, () -> cr.platform.updateSettings(admin, Map.of("chat_keep_hours", 9000), null));
        cr.platform.updateSettings(admin, Map.of("chat_keep_hours", 8), null);

        ChatBot bot = new ChatBot("a.flow.json", "A", "", "R2", List.of(), List.of(), List.of(),
                List.of(Map.of("name", "pin_code", "type", "String"), Map.of("name", "note", "type", "Secret")), Map.of());
        assertEquals(Map.of("pin_code", "****", "note", "****", "vendor", "Acme"), Conversation.masked(bot, Map.of("pin_code", "1234", "note", "s3cr3t", "vendor", "Acme")));
    }

    // ---- C8: the catalogue is cached, and a deploy clears it ----

    @Test void theCatalogueIsCachedUntilSomethingChanges() {
        ChatPlatform.Person p = new ChatPlatform.Person("admin", "admin", null);
        List<ChatBot> first = chat.agents(p);
        assertSame(first, chat.agents(p), "read once, then from the cache");
        assertNotSame(first, chat.agents(p, true), "a fresh read when asked");
        assertTrue(Chat.changesCatalogue("repo.checkin") && Chat.changesCatalogue("role.save") && !Chat.changesCatalogue("run.start"));
        cr.checkin(admin, "Finance/New report.flow.json", ChatTest.flow("new_report", "New report", "x", "[]", "{\"examples\":[\"new report\"],\"risk\":\"R0\"}"), "v1", true, null);
        assertTrue(chat.agents(p).stream().anyMatch(b -> b.path().equals("Finance/New report.flow.json")), "the deploy cleared the cache");
    }

    // ---- C9: Your chats paged and searched on the server ----

    @Test @SuppressWarnings("unchecked")
    void yourChatsArePagedAndSearched() throws Exception {
        String lu = tokenOf("lulu", "bot_runner");
        for (String m : List.of("alpha one", "beta two", "alpha three")) assertEquals(200, call("POST", "/api/chat", Map.of("message", m), lu).statusCode());
        Map<String, Object> page = json(call("GET", "/api/chat?offset=0&limit=2", null, lu));
        assertEquals(3, ((Number) page.get("total")).intValue());
        assertEquals(2, ((List<Object>) page.get("chats")).size());
        assertEquals(1, ((List<Object>) json(call("GET", "/api/chat?offset=2&limit=2", null, lu)).get("chats")).size());
        assertEquals(2, ((Number) json(call("GET", "/api/chat?q=alpha", null, lu)).get("total")).intValue());
        assertEquals(0, ((Number) json(call("GET", "/api/chat?q=%25", null, lu)).get("total")).intValue(), "a literal search");
    }

    // ---- C10: one message limit, a per-person rate ----

    @Test void oneMessageLimitAndAPerPersonRate() throws Exception {
        String mo = tokenOf("moe", "bot_runner");
        HttpResponse<String> tooLong = call("POST", "/api/chat", Map.of("message", "a".repeat(Conversation.MAX_MESSAGE + 1)), mo);
        assertEquals(400, tooLong.statusCode());
        assertTrue(tooLong.body().contains("4,000"), tooLong.body());
        assertThrows(OoaException.class, () -> chat.message(admin, null, "a".repeat(Conversation.MAX_MESSAGE + 1), null));

        ControlRoom.User ned = RepositoryLifecycleTest.person(cr, admin, "ned", "bot_runner");
        cr.platform.updateSettings(admin, Map.of("chat_actions_per_hour", 1), null);
        try {
            assertEquals("started", chat.message(ned, null, "show payables aging", null).get("kind"));
            Map<String, Object> second = chat.message(ned, null, "show payables aging", null);
            assertEquals("refused", second.get("kind"), String.valueOf(second));
            assertTrue(String.valueOf(second.get("reply")).contains("the most allowed is 1"), String.valueOf(second));
            assertEquals(1, runs("ned"));
        } finally { cr.platform.updateSettings(admin, Map.of("chat_actions_per_hour", 30), null); }
    }
}
