package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.repository.Lifecycle;
import com.oneofficeautomation.modules.coe.Ideas;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** G65: automation ideas suggested and voted by anyone, assessed and scored by the team, with the linked agent's savings. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class IdeasTest {
    Db db; ControlRoom cr; ControlRoom.User admin, vic, rita, ada;

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-ideas");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        cr.createUser(admin, "vic", "Vic Viewer", "viewer", null);
        cr.createUser(admin, "rita", "Rita Runner", "bot_runner", null);
        vic = new ControlRoom.User("vic", "vic", "viewer", "Vic Viewer", false);
        rita = new ControlRoom.User("rita", "rita", "bot_runner", "Rita Runner", false);
        cr.createUser(admin, "ada", "Ada Approver", "admin", null);
        ada = new ControlRoom.User("ada", "ada", "admin", "Ada Approver", false);
    }

    Ideas ideas() { return cr.modules.service(Ideas.class); }
    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    @Test void scoreIsWorkedOutFromTheAssessment() {
        assertNull(Ideas.score(5, 5, null, "low", 1000), "no score until the three marks are given");
        assertEquals(100, Ideas.score(5, 5, 5, "low", 9999));
        assertEquals(1200.0, Ideas.hoursYear(400, 15));
        int easy = Ideas.score(4, 4, 4, "low", 1200), hard = Ideas.score(4, 4, 4, "high", 1200), small = Ideas.score(4, 4, 4, "low", 10);
        assertTrue(easy > hard && easy > small, easy + " " + hard + " " + small);
    }

    @Test @SuppressWarnings("unchecked")
    void anyoneSuggestsAndVotesTheTeamAssesses() {
        Map<String, Object> idea = cr.modules.service(Ideas.class).save(vic, null, new HashMap<>(Map.of("title", "Post supplier invoices", "department", "Finance",
            "volume_month", 400, "minutes_each", 15, "status", "live", "rules_score", 5)), null);
        String id = (String) idea.get("id");
        assertEquals("submitted", idea.get("status"), "people who do not assess cannot set the status");
        assertNull(idea.get("rules_score"));
        assertEquals(1200L, idea.get("hours_year"));
        assertNull(idea.get("score"));
        assertEquals(true, idea.get("mine"));

        // the person who suggested it may change it while it is submitted; others may not
        cr.modules.service(Ideas.class).save(vic, id, new HashMap<>(Map.of("title", "Post supplier invoices from the mailbox", "volume_month", 400, "minutes_each", 15)), null);
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> cr.modules.service(Ideas.class).save(rita, id, new HashMap<>(Map.of("title", "x")), null)).code());
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> cr.modules.service(Ideas.class).delete(rita, id, null)).code());

        assertEquals(1, cr.modules.service(Ideas.class).vote(rita, id).get("votes"));
        assertEquals(true, cr.modules.service(Ideas.class).vote(vic, id).get("voted"));
        assertEquals(1, cr.modules.service(Ideas.class).vote(vic, id).get("votes"), "voting again takes the vote back");

        Map<String, Object> b = new HashMap<>(Map.of("title", "Post supplier invoices from the mailbox", "volume_month", 400, "minutes_each", 15, "status", "approved",
            "rules_score", 5, "structured_score", 4, "stable_score", 4, "complexity", "medium", "hourly_cost", 40));
        Map<String, Object> assessed = cr.modules.service(Ideas.class).save(admin, id, b, "127.0.0.1");
        assertEquals("approved", assessed.get("status"));
        assertEquals(Ideas.score(5, 4, 4, "medium", 1200), assessed.get("score"));
        assertEquals(48000L, assessed.get("value_year"));
        assertEquals(1L, ((Number) db.one("SELECT COUNT(*) AS n FROM audit WHERE action = 'idea.update' AND object_id = ? AND details LIKE '%from_status%'", id).get("n")).longValue());

        // once it is past submitted, its author can no longer change it
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> cr.modules.service(Ideas.class).save(vic, id, new HashMap<>(Map.of("title", "y")), null)).code());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> cr.modules.service(Ideas.class).save(admin, id, new HashMap<>(Map.of("title", "y", "status", "done")), null)).code());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> cr.modules.service(Ideas.class).save(admin, id, new HashMap<>(Map.of("title", "y", "rules_score", 9)), null)).code());

        Map<String, Object> l = cr.modules.service(Ideas.class).list(vic);
        assertEquals(false, l.get("can_manage"));
        assertEquals(true, cr.modules.service(Ideas.class).list(admin).get("can_manage"));
        Map<String, Object> seen = ((List<Map<String, Object>>) l.get("ideas")).stream().filter(i -> id.equals(i.get("id"))).findFirst().orElseThrow();
        assertEquals(false, seen.get("voted"));
        assertFalse(seen.containsKey("voters"), "who voted is not shown");
        cr.modules.service(Ideas.class).delete(admin, id, null);
        assertEquals("CR.NOT_FOUND", assertThrows(OoaException.class, () -> cr.modules.service(Ideas.class).vote(vic, id)).code());
    }

    @Test void aLinkedAgentShowsTheHoursItSaved() {
        cr.checkin(admin, "Ideas/Post.flow.json", LicensingAndChecksTest.agent("post"), "v1", true, null);
        Map<String, Object> idea = cr.modules.service(Ideas.class).save(admin, null, new HashMap<>(Map.of("title", "Post", "volume_month", 100, "minutes_each", 12, "bot_path", "Ideas/Post.flow.json")), null);
        for (int i = 0; i < 5; i++)
            db.update("INSERT INTO runs (id, bot_path, version, device_id, status, requested_by, source, created, cancel_requested, pause_requested) VALUES (?, ?, 1, 'd', 'success', 'admin', 'manual', ?, FALSE, FALSE)",
                "run_idea_" + i, "Ideas/Post.flow.json", ControlRoom.now());
        Map<String, Object> again = cr.modules.service(Ideas.class).get(admin, (String) idea.get("id"));
        assertEquals(5L, again.get("runs_30_days"));
        assertEquals(1.0, again.get("hours_saved_30_days"), "5 runs of 12 minutes");
    }

    @Test void theAgentBuiltMustBeInTheRepository() {
        // RU-081: a path to an agent that does not exist is refused, not saved quietly
        OoaException e = assertThrows(OoaException.class, () -> cr.modules.service(Ideas.class).save(admin, null,
            new HashMap<>(Map.of("title", "Ghost", "bot_path", "Ideas/Nowhere.flow.json")), null));
        assertEquals("CR.BAD_INPUT", e.code());
        assertTrue(e.getMessage().contains("Ideas/Nowhere.flow.json"), e.getMessage());
        cr.checkin(admin, "Ideas/Real.flow.json", LicensingAndChecksTest.agent("real"), "v1", true, null);
        Map<String, Object> idea = cr.modules.service(Ideas.class).save(admin, null, new HashMap<>(Map.of("title", "Real", "bot_path", "Ideas/Real.flow.json")), null);
        assertEquals("Ideas/Real.flow.json", idea.get("bot_path"));
    }


    @Test void theDefaultScoringGivesEveryIdeaTheScoreItHadBefore() {
        // C5: the configurable rules' default is the old formula, for every mark, complexity and size
        for (Integer r : Arrays.asList(null, 1, 2, 3, 4, 5)) for (int s = 1; s <= 5; s++) for (int t = 1; t <= 5; t++)
            for (String c : Arrays.asList(null, "low", "medium", "high", "other"))
                for (double h : new double[] {0, 1, 9.5, 120, 1200, 4321.7, 9999, 10000, 250000})
                    assertEquals(Ideas.legacyScore(r, s, t, c, h), Ideas.score(r, s, t, c, h), r + " " + s + " " + t + " " + c + " " + h);
        // and the explanation adds up to it
        Map<String, Object> why = ideas().scoring.explain(Map.of("rules", 5, "structured", 4, "stable", 4), "medium", 1200);
        assertEquals(Ideas.legacyScore(5, 4, 4, "medium", 1200), why.get("score"));
        assertEquals(3, ((List<?>) why.get("parts")).size());
    }

    @Test @SuppressWarnings("unchecked")
    void scoringStagesAndDepartmentsComeFromSettings() {
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> ideas().config.save(vic, Map.of("departments", List.of("Finance")), null)).code());
        Map<String, Object> rules = new LinkedHashMap<>(ideas().scoring.rules());
        List<Map<String, Object>> qs = new ArrayList<>((List<Map<String, Object>>) rules.get("questions"));
        qs.add(new LinkedHashMap<>(Map.of("key", "customer_impact", "name", "Customer impact", "weight", 2, "part", "benefit")));
        rules.put("questions", qs);
        ideas().config.save(admin, new LinkedHashMap<>(Map.of("scoring", rules, "departments", List.of(Map.of("name", "Finance", "hourly_cost", 50), Map.of("name", "HR")),
            "money", Map.of("hourly_cost", 30, "currency", "eur", "flag_below_percent", 40))), "127.0.0.1");
        Map<String, Object> idea = ideas().save(admin, null, new HashMap<>(Map.of("title", "Score me", "department", "Finance", "volume_month", 100, "minutes_each", 6,
            "rules_score", 5, "structured_score", 5, "stable_score", 5, "customer_impact", 5)), null);
        assertEquals(6000L, idea.get("value_year"), "Finance's own cost of an hour: 120 hours x 50");
        assertEquals("EUR", idea.get("currency"));
        Map<String, Object> other = ideas().save(admin, null, new HashMap<>(Map.of("title", "Other dept", "department", "Legal", "volume_month", 100, "minutes_each", 6)), null);
        assertEquals(3600L, other.get("value_year"), "the Ideas default: 120 x 30");
        Integer withImpact = (Integer) idea.get("score");
        assertNotEquals(Ideas.score(5, 5, 5, null, 120), withImpact, "the benefit question counts");
        assertTrue(((Number) db.one("SELECT COUNT(*) AS n FROM audit WHERE action = 'idea.settings'").get("n")).longValue() >= 1);
        // put the defaults back for the other tests
        Map<String, Object> reset = new HashMap<>();
        reset.put("scoring", null); reset.put("departments", null); reset.put("money", null);
        ideas().config.save(admin, reset, null);
        ideas().delete(admin, (String) idea.get("id"), null);
        ideas().delete(admin, (String) other.get("id"), null);
    }

    @Test @SuppressWarnings("unchecked")
    void stagesDecideWhoMovesAndApprovalsGoThroughTheTaskInbox() {
        List<Map<String, Object>> stages = new ArrayList<>();
        for (Map<String, Object> s : ideas().stages.list()) stages.add(new LinkedHashMap<>(s));
        stages.get(2).put("approval", true);
        stages.get(2).put("approvers", "role:admin");
        ideas().config.save(admin, Map.of("stages", stages), null);
        try {
            String id = (String) ideas().save(vic, null, new HashMap<>(Map.of("title", "Approve me")), null).get("id");
            assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> ideas().move(vic, id, "assessing", null, null)).code());
            assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> ideas().move(admin, id, "nowhere", null, null)).code());
            ideas().move(admin, id, "assessing", "Looks promising", null);
            Map<String, Object> waiting = ideas().move(admin, id, "approved", "Worth 1,200 hours", null);
            assertEquals("assessing", waiting.get("status"), "it waits for the approver");
            assertEquals("approved", waiting.get("pending_stage"));
            String task = (String) waiting.get("approval_task");
            assertEquals("idea_approval", db.one("SELECT stage FROM human_tasks WHERE id = ?", task).get("stage"));
            assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> cr.tasks.complete(admin, task, "approved", null, "mine", null)).code(), "never your own request");
            cr.tasks.complete(ada, task, "approved", null, "Go ahead", null);
            Map<String, Object> done = ideas().detail(admin, id);
            assertEquals("approved", done.get("status"));
            assertEquals("approved", done.get("approval_state"));
            assertEquals("ada", done.get("approval_by"));
            List<Map<String, Object>> h = (List<Map<String, Object>>) done.get("history");
            assertEquals(List.of("submitted", "assessing", "approved"), h.stream().map(r -> r.get("to_stage")).toList());
            assertEquals("Looks promising", h.get(1).get("reason"));
            assertTrue(String.valueOf(h.get(2).get("reason")).contains("Go ahead"));

            // a stage that names who may move ideas into it
            stages.get(4).put("movers", "user:ada");
            ideas().config.save(admin, Map.of("stages", stages), null);
            assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> ideas().move(admin, id, "live", null, null)).code());
            Map<String, Object> moved = ideas().move(ada, id, "live", null, null);
            assertEquals("live", moved.get("status"));
            ideas().delete(admin, id, null);
        } finally { ideas().config.save(admin, new HashMap<>(Collections.singletonMap("stages", null)), null); }
    }

    @Test @SuppressWarnings("unchecked")
    void commentsMentionPeopleAndFilesAreKeptWithTheIdea() {
        String id = (String) ideas().save(vic, null, new HashMap<>(Map.of("title", "Discuss me")), null).get("id");
        Map<String, Object> d = ideas().comment(rita, id, Map.of("text", "Same in my team, @vic and @nobody."), null);
        assertEquals(List.of("vic"), d.get("mentioned"));
        assertEquals(1, ((List<?>) d.get("comment_list")).size());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> ideas().comment(rita, id, Map.of("text", " "), null)).code());
        String cid = (String) ((List<Map<String, Object>>) d.get("comment_list")).get(0).get("id");
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> ideas().comments.delete(vic, id, cid, null)).code());

        Map<String, Object> f = ideas().addFile(vic, id, "steps.pdf", "application/pdf", "%PDF-1.4 test".getBytes(), null);
        String fid = (String) ((List<Map<String, Object>>) f.get("file_list")).get(0).get("id");
        assertArrayEquals("%PDF-1.4 test".getBytes(), ideas().files.read(id, fid));
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> ideas().addFile(vic, id, "run.exe", null, new byte[] {1}, null)).code());
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> ideas().addFile(rita, id, "x.png", null, new byte[] {1}, null)).code());
        ideas().files.delete(vic, id, fid, null);
        assertTrue(ideas().files.list(id).isEmpty());
        ideas().delete(admin, id, null);
        assertEquals(0L, ((Number) db.one("SELECT COUNT(*) AS n FROM idea_comments WHERE idea_id = ?", id).get("n")).longValue());
    }

    @Test @SuppressWarnings("unchecked")
    void startBuildingMakesTheAgentAndLinksIt() {
        String id = (String) ideas().save(admin, null, new HashMap<>(Map.of("title", "Close the month: ledgers", "description", "Post the journals",
            "inputs", "period, company code", "status", "approved")), null).get("id");
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> ideas().startBuilding(vic, id, null)).code());
        Map<String, Object> d = ideas().startBuilding(admin, id, null);
        assertEquals("Ideas/Close the month ledgers.flow.json", d.get("bot_path"));
        assertEquals("building", d.get("status"));
        Map<String, Object> agent = (Map<String, Object>) cr.content("Ideas/Close the month ledgers.flow.json", "latest").get("flow");
        assertEquals(Set.of("period", "company_code"), ControlRoom.declaredInputs(agent));
        assertTrue(String.valueOf(agent.get("description")).contains("Post the journals"));
        assertEquals("CR.CONFLICT", assertThrows(OoaException.class, () -> ideas().startBuilding(admin, id, null)).code());
        ideas().delete(admin, id, null);
    }

    @Test @SuppressWarnings("unchecked")
    void suggestWarnsOfLookAlikesAndTheListExportsReportsAndMoves() {
        String a = (String) ideas().save(vic, null, new HashMap<>(Map.of("title", "Approve supplier invoices from email", "volume_month", 100, "minutes_each", 6)), null).get("id");
        List<Map<String, Object>> like = (List<Map<String, Object>>) ideas().similar(rita, "Supplier invoices approve").get("ideas");
        assertEquals(a, like.get(0).get("id"));
        assertTrue(((List<?>) ideas().similar(rita, "Reconcile bank statements").get("ideas")).isEmpty());

        String csv = new String(ideas().transfer.csv(vic, List.of(a), null), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(csv.contains("Approve supplier invoices from email"), csv);
        assertEquals(2, csv.trim().split("\r\n").length);

        Map<String, Object> rep = ideas().report(vic);
        Map<String, Object> first = ((List<Map<String, Object>>) rep.get("stages")).get(0);
        assertTrue(((Number) first.get("count")).longValue() >= 1);

        // saved views and hidden columns, per person
        ideas().views.save(vic, Map.of("name", "Finance", "query", "department=Finance"));
        assertEquals(1, ((List<?>) ideas().views.mine(vic).get("views")).size());
        assertEquals(0, ((List<?>) ideas().views.mine(rita).get("views")).size());
        assertEquals(List.of("votes"), ideas().views.columns(vic, List.of("votes")).get("hidden_columns"));

        // X5: settings and ideas to another environment
        Map<String, Object> bundle = ideas().transfer.bundle(admin, null);
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> ideas().transfer.bundle(vic, null)).code());
        ideas().delete(admin, a, null);
        assertEquals(1, ideas().transfer.load(admin, bundle, null).get("added"));
        assertEquals("Approve supplier invoices from email", ideas().get(admin, a).get("title"));
        assertEquals(0, ideas().transfer.load(admin, bundle, null).get("added"), "an idea already here is kept");
        ideas().delete(admin, a, null);
    }

    @Test void viewersMaySuggestButNotAssess() {
        assertTrue(cr.can(vic, "ideas.suggest"));
        assertFalse(cr.can(vic, "ideas.manage"));
        assertFalse(cr.can(vic, "ideas.configure"));
    }
}
