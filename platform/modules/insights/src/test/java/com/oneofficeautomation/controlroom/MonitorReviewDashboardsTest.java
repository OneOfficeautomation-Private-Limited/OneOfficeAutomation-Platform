package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.modules.insights.Dashboards;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Monitor review, Business (22 Dec 2026): dashboard e-mails worked out per recipient and outside domains (BU1), hidden
 * widgets about agents the viewer may not see (BU1), savings only by people who may change the agent (BU2), deleting
 * with its schedules and restoring (BU7), and stale saves refused (BU8).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MonitorReviewDashboardsTest {
    Path data; Db db; ControlRoom cr; Dashboards dash;
    ControlRoom.User admin, fay;

    interface Executable { void run() throws Exception; }
    static String code(Executable e) { return assertThrows(OoaException.class, e::run).code(); }

    @BeforeAll void start() throws Exception {
        data = Files.createTempDirectory("ooa-mr-dash");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        cr.platform.createRole(admin, "designer", "Makes dashboards", List.of("analytics.view", "insights.design", "repo.view", "repo.production"), null);
        fay = RepositoryLifecycleTest.person(cr, admin, "fay", "designer");
        cr.checkin(admin, "Secret/Pay.flow.json", KernelTestKit.flow("pay"), "v1", true, null);
        cr.checkin(admin, "Open/Report.flow.json", KernelTestKit.flow("report"), "v1", true, null);
        db.update("INSERT INTO folder_permissions (folder, principal, access, updated, updated_by) VALUES (?,?,?,?,?)", "Secret", "role:admin", "manage", ControlRoom.now(), "admin");
        db.update("INSERT INTO folder_permissions (folder, principal, access, updated, updated_by) VALUES (?,?,?,?,?)", "Open", "role:designer", "view", ControlRoom.now(), "admin");
        dash = cr.modules.service(Dashboards.class);
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    @Test @SuppressWarnings("unchecked")
    void hiddenWidgetsStaleSavesAndRestore() {
        Map<String, Object> saved = dash.save(admin, null, Map.of("name", "Ops", "shared_with", List.of("*"), "widgets", List.of(
                Map.of("title", "Runs", "type", "number", "source", "runs", "metric", "runs"),
                Map.of("title", "Pay runs", "type", "number", "source", "runs", "metric", "runs", "bot", "Secret/Pay.flow.json"))), null);
        String id = (String) saved.get("id");
        // BU1: fay may not see Pay: its widget is a placeholder in the list and in the figures
        Map<String, Object> mine = dash.list(fay).stream().filter(d -> id.equals(d.get("id"))).findFirst().orElseThrow();
        List<Map<String, Object>> ws = (List<Map<String, Object>>) mine.get("widgets");
        assertEquals(true, ws.get(1).get("hidden"));
        assertFalse(JsonLite.write(mine).contains("Secret/Pay"), JsonLite.write(mine));
        List<Map<String, Object>> figures = (List<Map<String, Object>>) dash.data(fay, id, "UTC").get("widgets");
        assertEquals("This widget is about an agent you may not see", figures.get(1).get("error"));
        assertFalse(figures.get(1).containsKey("value"));
        // fay may not put an agent she cannot see into a widget
        assertEquals("CR.FORBIDDEN", code(() -> dash.save(fay, null, Map.of("name", "Mine", "widgets", List.of(
                Map.of("title", "x", "type", "number", "source", "runs", "metric", "runs", "bot", "Secret/Pay.flow.json"))), null)));
        // BU8: an administrator's save names the version; the placeholder keeps the widget as it was
        Map<String, Object> adminView = dash.list(admin).stream().filter(d -> id.equals(d.get("id"))).findFirst().orElseThrow();
        String v1 = String.valueOf(adminView.get("updated"));
        Map<String, Object> again = dash.save(admin, id, Map.of("name", "Ops 2", "shared_with", List.of("*"), "widgets", List.of(
                Map.of("title", "Runs", "type", "number", "source", "runs", "metric", "runs"),
                Map.of("title", "Hidden widget", "type", "number", "hidden", true, "ref", 1)), "updated", v1), null);
        assertNotEquals(v1, again.get("updated"));
        assertTrue(String.valueOf(db.one("SELECT widgets FROM dashboards WHERE id = ?", id).get("widgets")).contains("Secret/Pay.flow.json"));
        assertEquals("DASHBOARD.CHANGED", code(() -> dash.save(admin, id, Map.of("name", "Ops 3", "widgets", List.of(
                Map.of("title", "Runs", "type", "number", "source", "runs", "metric", "runs")), "updated", v1), null)));
        assertEquals("CR.BAD_INPUT", code(() -> dash.save(admin, id, Map.of("name", "Ops 3", "widgets", List.of(Map.of("hidden", true, "ref", 7))), null)));

        // BU7: deleting takes its e-mail schedules with it, both come back on restore
        cr.platform.updateSettings(admin, Map.of("dashboard_mail_domains", "example.com"), null);
        String schedule = (String) dash.mailSave(admin, id, Map.of("recipients", "user:fay, ops@example.com", "every", "day", "at_time", "08:00", "time_zone", "UTC"), null).get("id");
        assertEquals("DASHBOARD.MAIL_DOMAIN", code(() -> dash.mailSave(admin, id, Map.of("recipients", "x@other.test", "every", "day", "at_time", "08:00", "time_zone", "UTC"), null)));
        dash.delete(admin, id, null);
        assertTrue(dash.list(admin).stream().noneMatch(d -> id.equals(d.get("id"))));
        assertNotNull(db.one("SELECT deleted FROM dashboard_mail WHERE id = ?", schedule).get("deleted"));
        assertEquals("CR.NOT_FOUND", code(() -> dash.data(admin, id, "UTC")));
        assertEquals(1, dash.deleted(admin).size());
        assertEquals(1, dash.restore(admin, id, null).get("schedules"));
        assertEquals(1, dash.mailList(admin, id).size());
        assertTrue(Instant.parse(String.valueOf(db.one("SELECT next_send FROM dashboard_mail WHERE id = ?", schedule).get("next_send"))).isAfter(Instant.now()));
        dash.mailDelete(admin, schedule, null);
        dash.delete(admin, id, null);
    }

    /** BU2: setting an agent's savings needs edit access to its folder; the audit says what it was and what it is now. */
    @Test @SuppressWarnings("unchecked")
    void savingsNeedFolderEditAndAuditWasAndNow() {
        assertEquals("CR.FORBIDDEN", code(() -> cr.platform.setAgentSavings(fay, Map.of("path", "Open/Report.flow.json", "minutes_saved", 10), null)));
        assertEquals("CR.FORBIDDEN", code(() -> cr.platform.setMinutesSaved(fay, "Open/Report.flow.json", 10, null)));
        cr.platform.setAgentSavings(admin, Map.of("path", "Open/Report.flow.json", "minutes_saved", 10, "hourly_cost", 40), null);
        cr.platform.setAgentSavings(admin, Map.of("path", "Open/Report.flow.json", "minutes_saved", 15, "hourly_cost", 40), null);
        Map<String, Object> d = (Map<String, Object>) JsonLite.parse((String) db.one("SELECT details FROM audit WHERE action = 'bot.savings' ORDER BY seq DESC LIMIT 1").get("details"));
        assertEquals("10", String.valueOf(((Map<String, Object>) d.get("was")).get("minutes_saved")));
        assertEquals("15", String.valueOf(((Map<String, Object>) d.get("now")).get("minutes_saved")));
    }
}
