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
            "rules_score", 5, "structured_score", 4, "stable_score", 4, "complexity", "medium", "hourly_cost", 40, "reason", "Clear case"));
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
            assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> ideas().act(vic, id, "assessing", null, null)).code());
            assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> ideas().act(admin, id, "nowhere", null, null)).code());
            ideas().act(admin, id, "assessing", "Looks promising", null);
            assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> ideas().act(admin, id, "approved", null, null)).code(), "it needs a score first");
            ideas().save(admin, id, new HashMap<>(Map.of("title", "Approve me", "rules_score", 4, "structured_score", 4, "stable_score", 4)), null);
            Map<String, Object> waiting = ideas().act(admin, id, "approved", "Worth 1,200 hours", null);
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

            // a move the workflow does not list: only a manager, and only with a reason
            assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> ideas().act(admin, id, "live", null, null)).code());
            Map<String, Object> moved = ideas().act(ada, id, "live", "Built outside the workflow", null);
            assertEquals("live", moved.get("status"));
            assertEquals("move", ((List<Map<String, Object>>) ideas().detail(admin, id).get("history")).get(3).get("action"));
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
        assertTrue(cr.can(vic, "ideas.view"));
        assertFalse(cr.can(vic, "ideas.test"));
        assertTrue(cr.can(rita, "ideas.test"));
        assertFalse(cr.can(rita, "ideas.build"));
        assertFalse(cr.can(rita, "ideas.assess"));
    }

    @Test void theDefaultWorkflowHasTestingAndClosedStages() {
        List<String> keys = ideas().stages.list().stream().map(s -> String.valueOf(s.get("key"))).toList();
        assertEquals(List.of("submitted", "assessing", "approved", "building", "sit", "uat", "live", "rejected", "on_hold", "withdrawn", "decommissioned"), keys);
        assertEquals("testing", ideas().stages.kindOf("sit"));
        assertEquals("decommission", ideas().stages.moveOf("live", "decommissioned").get("action"));
        assertNull(ideas().stages.moveOf("submitted", "live"));
        // a move to a stage not on the list, and a closed first stage, are refused
        List<Map<String, Object>> bad = new ArrayList<>();
        for (Map<String, Object> s : ideas().stages.list()) bad.add(new LinkedHashMap<>(s));
        bad.get(0).put("moves", List.of(Map.of("to", "nowhere", "action", "forward")));
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> ideas().config.save(admin, Map.of("stages", bad), null)).code());
    }

    @Test @SuppressWarnings("unchecked")
    void anIdeaGoesThroughBuildingSitAndUatToLiveAndIsDecommissioned() {
        cr.createUser(admin, "bob", "Bob Builder", "bot_creator", null);
        cr.createUser(admin, "olga", "Olga Owner", "viewer", null);
        ControlRoom.User bob = new ControlRoom.User("bob", "bob", "bot_creator", "Bob Builder", false);
        ControlRoom.User olga = new ControlRoom.User("olga", "olga", "viewer", "Olga Owner", false);
        cr.checkin(admin, "Ideas/Vendors.flow.json", LicensingAndChecksTest.agent("vendors"), "v1", true, null);
        String id = (String) ideas().save(vic, null, new HashMap<>(Map.of("title", "Vendor master updates", "volume_month", 200, "minutes_each", 9)), null).get("id");
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> ideas().act(rita, id, "assessing", null, null)).code(), "runners do not assess");
        ideas().act(admin, id, "assessing", null, null);
        ideas().save(admin, id, new HashMap<>(Map.of("title", "Vendor master updates", "volume_month", 200, "minutes_each", 9,
            "rules_score", 5, "structured_score", 5, "stable_score", 4, "owner", "olga", "builder", "bob")), null);
        ideas().act(admin, id, "approved", null, null);
        Map<String, Object> d = ideas().detail(admin, id);
        assertEquals(Set.of("approved", "building", "sit", "uat", "live"), ((Map<String, Object>) d.get("plan")).keySet(), "the stage dates are planned on approval");

        // building: given to the builder; it needs the agent before it goes to SIT
        assertEquals("user:bob", ideas().act(admin, id, "building", null, null).get("assignee"));
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> ideas().act(bob, id, "sit", null, null)).code());
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> ideas().act(rita, id, "sit", null, null)).code(), "not with her");
        ideas().save(bob, id, new HashMap<>(Map.of("bot_path", "Ideas/Vendors.flow.json")), null);
        ideas().act(bob, id, "sit", null, null);

        // SIT: a failed round sends it back with a reason; it needs a passed round from when it came back
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> ideas().recordTest(rita, id, Map.of("result", "failed"), null)).code(), "say what failed");
        ideas().recordTest(rita, id, Map.of("result", "failed", "passed", 14, "failed", 4, "notes", "Duplicate vendors not caught"), null);
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> ideas().act(rita, id, "uat", null, null)).code());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> ideas().act(rita, id, "building", " ", null)).code(), "a reason to send it back");
        assertEquals("user:bob", ideas().act(rita, id, "building", "Duplicate vendors not caught", null).get("assignee"));
        ideas().act(bob, id, "sit", null, null);
        ideas().recordTest(rita, id, Map.of("result", "passed", "passed", 18, "failed", 0), null);
        assertEquals("user:olga", ideas().act(rita, id, "uat", null, null).get("assignee"), "UAT goes to the business owner");

        // UAT: the business owner signs off, never the builder
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> ideas().recordTest(bob, id, Map.of("result", "passed"), null)).code());
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> ideas().recordTest(rita, id, Map.of("result", "passed"), null)).code());
        ideas().recordTest(olga, id, Map.of("result", "passed", "notes", "Checked 20 vendors"), null);
        assertEquals("live", ideas().act(olga, id, "live", null, null).get("status"));

        d = ideas().detail(admin, id);
        List<Map<String, Object>> h = (List<Map<String, Object>>) d.get("history");
        assertTrue(h.stream().anyMatch(r -> "back".equals(r.get("action")) && "sit".equals(r.get("from_stage"))));
        assertEquals(3, ((List<?>) d.get("tests")).size());
        List<Map<String, Object>> tl = (List<Map<String, Object>>) d.get("timeline");
        assertEquals(List.of("submitted", "assessing", "approved", "building", "sit", "uat", "live"), tl.stream().map(r -> r.get("key")).toList());
        assertNotNull(tl.get(4).get("actual_out"));
        assertEquals(true, tl.get(6).get("current"));
        Map<String, Object> sit = ((List<Map<String, Object>>) ideas().report(admin).get("stages")).stream().filter(s -> "sit".equals(s.get("key"))).findFirst().orElseThrow();
        assertEquals(1L, sit.get("sent_back"));
        assertEquals(50L, sit.get("test_pass_percent"));

        // retiring it: a reason, and only by those who manage ideas
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> ideas().act(bob, id, "decommissioned", "Replaced", null)).code());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> ideas().act(admin, id, "decommissioned", null, null)).code());
        assertEquals("decommissioned", ideas().act(admin, id, "decommissioned", "Replaced by the new vendor portal", null).get("status"));
        ideas().delete(admin, id, null);
    }

    @Test @SuppressWarnings("unchecked")
    void holdResumeReassignWithdrawAndPlannedDates() {
        String id = (String) ideas().save(vic, null, new HashMap<>(Map.of("title", "Hold me")), null).get("id");
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> ideas().act(rita, id, "withdrawn", "Not mine", null)).code());
        assertEquals("withdrawn", ideas().act(vic, id, "withdrawn", "Done another way", null).get("status"), "the submitter withdraws their own idea");
        assertEquals("submitted", ideas().act(admin, id, "submitted", "Needed after all", null).get("status"));

        ideas().act(admin, id, "assessing", null, null);
        Map<String, Object> held = ideas().act(admin, id, "on_hold", "Waiting for the new ERP", null);
        assertEquals("assessing", held.get("hold_from"));
        assertTrue(((List<Map<String, Object>>) held.get("actions")).stream().anyMatch(a -> "resume".equals(a.get("action")) && "assessing".equals(a.get("to"))));
        assertEquals("assessing", ideas().act(admin, id, "assessing", null, null).get("status"), "resumed where it was");

        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> ideas().reassign(admin, id, "user:nobody", null, null)).code());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> ideas().reassign(admin, id, "user:vic,user:rita", null, null)).code());
        assertEquals("user:rita", ideas().reassign(admin, id, "user:rita", "Knows the process", null).get("assignee"));
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> ideas().reassign(vic, id, "user:vic", null, null)).code());

        // planned dates: the first time freely, a change with a reason
        ideas().plan(admin, id, Map.of("plan", Map.of("assessing", Map.of("start", "2027-01-04", "end", "2027-01-08"))), null);
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> ideas().plan(admin, id, Map.of("plan", Map.of("assessing", Map.of("start", "2027-01-04", "end", "2027-01-15"))), null)).code());
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> ideas().plan(admin, id, Map.of("plan", Map.of("assessing", Map.of("start", "2027-01-04", "end", "2027-01-01")), "reason", "x"), null)).code());
        Map<String, Object> d = ideas().plan(admin, id, Map.of("plan", Map.of("assessing", Map.of("start", "2027-01-04", "end", "2027-01-15")), "reason", "Owner away"), null);
        assertEquals("2027-01-15", ((Map<String, Map<String, Object>>) d.get("plan")).get("assessing").get("end"));
        assertEquals("2027-01-15", d.get("due"));
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> ideas().plan(vic, id, Map.of("plan", Map.of()), null)).code());
        List<Map<String, Object>> h = (List<Map<String, Object>>) d.get("history");
        assertTrue(h.stream().anyMatch(r -> "reassign".equals(r.get("action"))));
        assertTrue(h.stream().anyMatch(r -> "plan".equals(r.get("action")) && String.valueOf(r.get("reason")).contains("Owner away")));
        ideas().delete(admin, id, null);
    }

    @Test @SuppressWarnings("unchecked")
    void ideasCanBeLimitedToThePersonsTeams() {
        String ritas = (String) ideas().save(rita, null, new HashMap<>(Map.of("title", "Rita's team idea")), null).get("id");
        String vics = (String) ideas().save(vic, null, new HashMap<>(Map.of("title", "Vic's own idea")), null).get("id");
        ideas().config.save(admin, Map.of("access", Map.of("visibility", "teams")), null);
        try {
            List<String> seen = ((List<Map<String, Object>>) ideas().list(vic).get("ideas")).stream().map(i -> String.valueOf(i.get("id"))).toList();
            assertTrue(seen.contains(vics));
            assertFalse(seen.contains(ritas), "not in the same team");
            assertEquals("CR.NOT_FOUND", assertThrows(OoaException.class, () -> ideas().detail(vic, ritas)).code());
            assertTrue(((List<Map<String, Object>>) ideas().list(admin).get("ideas")).stream().anyMatch(i -> ritas.equals(i.get("id"))));
        } finally { ideas().config.save(admin, new HashMap<>(Collections.singletonMap("access", null)), null); }
        ideas().delete(admin, ritas, null);
        ideas().delete(admin, vics, null);
    }

    @Test void aSavedViewCanBeSavedAgainAtTheLimit() {
        for (int i = 0; i < 30; i++) ideas().views.save(ada, Map.of("name", "View " + i, "query", "q=" + i));
        ideas().views.save(ada, Map.of("name", "View 3", "query", "q=changed"));
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> ideas().views.save(ada, Map.of("name", "View 31", "query", ""))).code());
    }
}
