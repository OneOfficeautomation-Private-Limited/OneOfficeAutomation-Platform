package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.modules.feedback.FeedbackModule;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Send feedback (G3): without the server's key the form is not offered; with it, a request is filed on the support
 * portal with the version and page, at most 5 a person an hour, and a portal that fails says so.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class FeedbackTest {
    Path data; Db db; ControlRoom cr;
    ControlRoom.User admin, carl;
    FeedbackModule f;
    HttpServer portal;
    final List<Map<String, Object>> filed = new CopyOnWriteArrayList<>();
    final List<String> auths = new CopyOnWriteArrayList<>();
    volatile int answer = 201;

    @BeforeAll void start() throws Exception {
        data = Files.createTempDirectory("ooa-feedback");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        carl = RepositoryLifecycleTest.person(cr, admin, "carl", "bot_creator");
        f = cr.modules.service(FeedbackModule.class);
        portal = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        portal.createContext("/api/v1/tickets", ex -> {
            auths.add(ex.getRequestHeaders().getFirst("Authorization"));
            @SuppressWarnings("unchecked") Map<String, Object> t = (Map<String, Object>) JsonLite.parse(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] out;
            if (answer / 100 == 2) { filed.add(t); out = JsonLite.write(Map.of("ticket", Map.of("number", "SUP-" + filed.size(), "url", "https://support.example.org/tickets/" + filed.size()))).getBytes(StandardCharsets.UTF_8); }
            else out = "{\"error\":\"no\"}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(answer, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        portal.start();
    }

    @AfterAll void stop() {
        portal.stop(0);
        System.clearProperty("ooa.feedback.key"); System.clearProperty("ooa.feedback.org"); System.clearProperty("ooa.feedback.api");
        cr.triggerPollers.stop(); db.close();
    }

    void setUp() {
        System.setProperty("ooa.feedback.key", "ooa_test_key");
        System.setProperty("ooa.feedback.org", "7");
        System.setProperty("ooa.feedback.api", "http://127.0.0.1:" + portal.getAddress().getPort() + "/api/v1/");
    }

    @Test @Order(1)
    void withoutTheKeyTheFormIsNotOffered() {
        assertEquals("not_set_up", f.why());
        OoaException e = assertThrows(OoaException.class, () -> f.send(carl, Map.of("kind", "idea", "text", "Make it faster"), null));
        assertEquals("FEEDBACK.NOT_SET_UP", e.code());
        System.setProperty("ooa.feedback.key", "ooa_test_key");
        System.setProperty("ooa.feedback.org", "not a number");
        assertEquals("not_set_up", f.why());
    }

    @Test @Order(2)
    void aRequestIsFiledWithTheVersionAndPage() {
        setUp();
        assertNull(f.why());
        Map<String, Object> r = f.send(carl, Map.of("kind", "problem", "text", "The schedule list is empty after a restart", "page", "#/schedules"), "10.0.0.1");
        assertEquals(true, r.get("sent"));
        assertEquals("SUP-1", r.get("ticket"));
        assertEquals("https://support.example.org/tickets/1", r.get("url"));
        Map<String, Object> t = filed.get(0);
        assertEquals("Something to fix: The schedule list is empty after a restart", t.get("subject"));
        assertEquals(7, ((Number) t.get("organisation_id")).intValue());
        assertEquals(ControlRoom.VERSION, t.get("product_version"));
        String body = (String) t.get("body");
        assertTrue(body.contains("Page: #/schedules"), body);
        assertTrue(body.contains("Version: " + ControlRoom.VERSION), body);
        assertTrue(body.contains("By: carl"), body);
        assertEquals("Bearer ooa_test_key", auths.get(0));
        assertEquals(1L, ((Number) db.one("SELECT COUNT(*) AS n FROM audit WHERE action = 'feedback.send' AND result = 'ok'").get("n")).longValue());
    }

    @Test @Order(3)
    void wrongInputIsRefused() {
        setUp();
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> f.send(carl, Map.of("kind", "rant", "text", "Hello there"), null)).code());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> f.send(carl, Map.of("kind", "idea", "text", " hi "), null)).code());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> f.send(carl, Map.of("kind", "idea", "text", "x".repeat(4001)), null)).code());
    }

    @Test @Order(4)
    void aFailingPortalSaysSoAndIsCountedAsFailed() {
        setUp();
        answer = 500;
        OoaException e = assertThrows(OoaException.class, () -> f.send(admin, Map.of("kind", "idea", "text", "Dark mode please"), null));
        assertEquals("FEEDBACK.UNREACHABLE", e.code());
        assertEquals(1L, ((Number) db.one("SELECT COUNT(*) AS n FROM feedback_sent WHERE status = 'failed'").get("n")).longValue());
        answer = 201;
    }

    @Test @Order(5)
    void atMostFiveAnHourAPerson() {
        setUp();
        for (int i = 0; i < 4; i++) f.send(carl, Map.of("kind", "other", "text", "Note number " + i), null);   // 1 already sent
        OoaException e = assertThrows(OoaException.class, () -> f.send(carl, Map.of("kind", "other", "text", "One too many"), null));
        assertEquals("CR.RATE_LIMITED", e.code());
        f.send(admin, Map.of("kind", "other", "text", "Someone else may still send"), null);
    }

    @Test @Order(6)
    void switchedOffTheFormIsNotOffered() {
        setUp();
        cr.platform.updateSettings(admin, Map.of("feedback_form_on", 0), null);
        assertEquals("off", f.why());
        cr.platform.updateSettings(admin, Map.of("feedback_form_on", 1), null);
        assertNull(f.why());
    }
}
