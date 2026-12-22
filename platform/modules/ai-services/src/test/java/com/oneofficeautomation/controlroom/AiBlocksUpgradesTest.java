package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.modules.ai.GuardrailSets;
import com.oneofficeautomation.modules.ai.KnowledgeBases;
import com.oneofficeautomation.modules.ai.KnowledgeSources;
import com.oneofficeautomation.modules.ai.PromptSkills;
import com.oneofficeautomation.modules.ai.TryBoxes;
import com.oneofficeautomation.modules.ai.SkillAssistant;
import com.oneofficeautomation.modules.ai.SkillFiles;
import com.oneofficeautomation.modules.ai.McpSkills;
import com.oneofficeautomation.modules.ai.AiOverview;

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
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * AI building blocks upgrades (review of 20 Dec 2026, B1-B23): live and pinned skill versions for runs, sharing with
 * roles, drafts tried without a version, tests kept with versions, declared outputs checked, the Safety section,
 * guardrails, duplicate/export/import, and knowledge bases with sources, settings, documents and real similarity.
 * Against a stand-in model server whose answer each test sets.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AiBlocksUpgradesTest {
    Db db; ControlRoom cr; ControlRoom.User admin, jane, bob, carl; HttpServer model; Path data; String device;
    final List<Map<String, Object>> requests = new CopyOnWriteArrayList<>();
    final AtomicReference<String> reply = new AtomicReference<>("Category: orders");

    ControlRoom.User real(String name) { return ControlRoom.user(db.one("SELECT * FROM users WHERE username = ?", name)); }

    @BeforeAll void start() throws Exception {
        data = Files.createTempDirectory("ooa-ai-blocks");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        RepositoryLifecycleTest.person(cr, admin, "jane", "bot_creator");
        RepositoryLifecycleTest.person(cr, admin, "bob", "viewer");
        RepositoryLifecycleTest.person(cr, admin, "carl", "bot_runner");
        jane = real("jane"); bob = real("bob"); carl = real("carl");
        model = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        model.createContext("/v1/chat/completions", ex -> {
            @SuppressWarnings("unchecked") Map<String, Object> body = (Map<String, Object>) JsonLite.parse(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            requests.add(body);
            byte[] out = JsonLite.write(Map.of("choices", List.of(Map.of("message", Map.of("role", "assistant", "content", reply.get()))),
                "usage", Map.of("prompt_tokens", 40, "completion_tokens", 4))).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        model.start();
        cr.platform.saveModelConnection(admin, Map.of("name", "local", "provider", "openai_compatible", "model", "stub-model",
            "base_url", "http://127.0.0.1:" + model.getAddress().getPort() + "/v1"), null);
        Map<String, Object> reg = cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "PC-1", "pc-1", "Windows 11", "0.2.0", null);
        device = (String) reg.get("device_id");
    }

    @AfterAll void stop() { model.stop(0); cr.triggerPollers.stop(); db.close(); }

    PromptSkills skills() { return cr.modules.service(PromptSkills.class); }
    TryBoxes tries() { return cr.modules.service(TryBoxes.class); }
    GuardrailSets guardrails() { return cr.modules.service(GuardrailSets.class); }
    KnowledgeBases kbs() { return cr.modules.service(KnowledgeBases.class); }

    static String code(Runnable r) { return assertThrows(OoaException.class, r::run).code(); }

    @SuppressWarnings("unchecked")
    static Map<String, Object> json(String s) { return (Map<String, Object>) JsonLite.parse(s); }

    static Map<String, Object> def(String prompt) { return new HashMap<>(Map.of("prompt", prompt, "output", "text", "temperature", 0)); }

    @SuppressWarnings("unchecked")
    Map<String, Object> claim() { return cr.claimNext(db.one("SELECT * FROM devices WHERE id = ?", device)); }

    void finishAll() { db.update("UPDATE runs SET status = 'completed', finished = CURRENT_TIMESTAMP WHERE status IN ('queued', 'running')"); }

    @Test @SuppressWarnings("unchecked")
    void runsGetTheLiveVersionOrThePinnedOneAndDisplayNamesAndSharingWork() {
        skills().save(jane, "greet", Map.of("description", "Greets", "display_name", "Greet a customer", "definition", def("Hello v1 $name$"), "shared", true), null);
        skills().save(jane, "greet", Map.of("description", "Greets", "definition", def("Hello v2 $name$"), "shared", true), null);
        Map<String, Object> listed = skills().list(bob).stream().filter(s -> s.get("name").equals("greet")).findFirst().orElseThrow();
        assertEquals("Greet a customer", listed.get("display_name"));
        assertEquals(2, ((Number) skills().get(jane, "greet", null).get("live")).intValue(), "the live version follows the newest by default");

        skills().setLive(jane, "greet", 1, null);
        assertEquals("CR.FORBIDDEN", code(() -> skills().setLive(bob, "greet", 2, null)));
        cr.checkin(jane, "Sales/Greet.flow.json", json("{\"kind\":\"TaskBot\",\"id\":\"g\",\"name\":\"g\",\"variables\":[],\"steps\":["
            + "{\"id\":\"1\",\"action\":\"ooa.ai_skills/run\",\"args\":{\"skill\":\"greet\",\"values\":{}}},"
            + "{\"id\":\"2\",\"action\":\"ooa.ai_skills/run\",\"args\":{\"skill\":\"greet@2\",\"values\":{}}}]}"), "v1", true, null);
        cr.startRun("jane", "bot_creator", "Sales/Greet.flow.json", device, Map.of(), "manual", null);
        Map<String, Object> sent = (Map<String, Object>) claim().get("skills");
        assertEquals("Hello v1 $name$", ((Map<String, Object>) sent.get("greet")).get("prompt"), "the live version");
        assertEquals("Hello v2 $name$", ((Map<String, Object>) sent.get("greet@2")).get("prompt"), "the pinned version");
        finishAll();
        assertEquals(1, ((List<?>) skills().usedBy(jane, "greet").get("agents")).size(), "used by the agent that names it");

        // restore: an earlier version saved again as the newest
        assertEquals(3, skills().restore(jane, "greet", 1, null).get("version"));
        assertEquals("Hello v1 $name$", ((Map<String, Object>) skills().get(jane, "greet", 3).get("definition")).get("prompt"));

        // sharing with a role: private to jane, then shared with bot_runner people
        skills().save(jane, "private_one", Map.of("definition", def("Hi")), null);
        assertTrue(skills().list(carl).stream().noneMatch(s -> s.get("name").equals("private_one")));
        skills().setSharing(jane, "private_one", Map.of("shared", false, "share", List.of("role:bot_runner")), null);
        assertTrue(skills().list(carl).stream().anyMatch(s -> s.get("name").equals("private_one")), "shared with carl's role");
        assertTrue(skills().list(bob).stream().noneMatch(s -> s.get("name").equals("private_one")), "not with bob's");
        assertEquals("CR.BAD_INPUT", code(() -> skills().setSharing(jane, "private_one", Map.of("share", List.of("nobody")), null)));
    }

    @Test @SuppressWarnings("unchecked")
    void modelNamesAiChecksAndTheSkillsCalls() {
        // B27: a skill asks for a model name; the administrator maps the name to a connection
        Map<String, Object> d = def("Sort: $message$");
        d.put("model_task", "careful");
        assertEquals("AI.NO_MODEL_TASK", code(() -> skills().save(jane, "tasked", Map.of("definition", d), null)), "the name must exist");
        cr.aiGateway.saveAlias(admin, "careful", Map.of("connection", "local", "fallbacks", List.of(), "description", "Careful extraction"), null);
        skills().save(jane, "tasked", Map.of("definition", d), null);
        Map<String, Object> listed = tries().connections(jane);
        assertEquals("careful", ((List<Map<String, Object>>) listed.get("tasks")).get(0).get("name"));
        reply.set("Category: orders");
        Map<String, Object> r = tries().trySkill(jane, "tasked", new HashMap<>(Map.of("values", Map.of("message", "Where?"), "connection", "")), null);
        assertEquals("local", r.get("connection"), "the model name's connection is used");
        assertEquals("careful", skills().list(jane).stream().filter(x -> x.get("name").equals("tasked")).findFirst().orElseThrow().get("model_task"));

        // B31: an AI check, where a second call marks the answer
        assertEquals("CR.BAD_INPUT", code(() -> skills().saveTests(jane, "tasked", Map.of("tests", List.of(Map.of("name", "a", "check", "ai_check", "expected", " "))), null)));
        skills().saveTests(jane, "tasked", Map.of("tests", List.of(Map.of("name", "names it", "inputs", Map.of("message", "Where?"), "check", "ai_check", "expected", "Names the category"))), null);
        reply.set("{\"pass\": false, \"reason\": \"no category named\"}");
        int before = requests.size();
        Map<String, Object> failed = tries().runTests(jane, "tasked", new HashMap<>(Map.of("connection", "local")), null);
        assertEquals(0, ((Number) failed.get("passed")).intValue());
        Map<String, Object> res = ((List<Map<String, Object>>) failed.get("results")).get(0);
        assertEquals("AI check: no category named", res.get("reason"));
        assertEquals(before + 2, requests.size(), "the answer, then its marking");
        assertTrue(String.valueOf(requests.get(before + 1)).contains("Names the category"));
        reply.set("{\"pass\": true, \"reason\": \"fine\"}");
        assertEquals(1, ((Number) tries().runTests(jane, "tasked", new HashMap<>(Map.of("connection", "local")), null).get("passed")).intValue());

        // B32: the skill's calls, newest first, without prompts or answers
        List<Map<String, Object>> calls = skills().calls(jane, "tasked");
        assertFalse(calls.isEmpty());
        assertEquals("local", calls.get(0).get("connection"));
        assertEquals(true, calls.get(0).get("from_page"));
        assertFalse(String.valueOf(calls).contains("Where?"), "never the values or the prompt");
        assertEquals("CR.NOT_FOUND", code(() -> skills().calls(bob, "tasked")), "only people who may see the skill");
    }

    @Test @SuppressWarnings("unchecked")
    void aDraftIsTriedTestsAreKeptWithTheVersionAndOutputsAreChecked() {
        reply.set("{\"category\": \"orders\"}");
        Map<String, Object> d = def("Sort: $message$");
        d.put("output", "json");
        d.put("outputs", List.of(Map.of("name", "category", "type", "text", "required", true), Map.of("name", "reason", "type", "text", "required", true)));
        d.put("inputs", List.of(Map.of("name", "message", "type", "text", "required", true, "example", "Where is my order?", "description", "The message")));
        skills().save(jane, "route", Map.of("definition", d), null);
        // B6: a draft is run without saving a version
        Map<String, Object> draft = new HashMap<>(d);
        draft.put("prompt", "Draft sort: $message$");
        int before = requests.size();
        Map<String, Object> r = tries().trySkill(jane, "route", new HashMap<>(Map.of("values", Map.of("message", "Where?"), "connection", "local", "definition", draft)), null);
        assertEquals("draft", r.get("version"));
        assertTrue(String.valueOf(requests.get(before)).contains("Draft sort: Where?"));
        assertEquals(1, ((Number) skills().get(jane, "route", null).get("version")).intValue(), "no new version");
        // B8: the answer misses a required field
        assertEquals(List.of("The field reason is missing"), r.get("problems"));
        // a skill not saved yet is tried as "draft"
        assertEquals("draft", tries().trySkill(jane, "draft", new HashMap<>(Map.of("values", Map.of("message", "x"), "connection", "local", "definition", d)), null).get("version"));

        // B7: tests, run on a draft, then given the version it is saved as
        skills().saveTests(jane, "route", Map.of("tests", List.of(
            Map.of("name", "orders", "inputs", Map.of("message", "Where is my order?"), "check", "json_field", "field", "category", "expected", "orders"),
            Map.of("name", "pattern", "inputs", Map.of("message", "x"), "check", "matches", "expected", "categ.ry"))), null);
        Map<String, Object> drafted = new HashMap<>(d);
        drafted.put("outputs", List.of(Map.of("name", "category", "type", "text", "required", true)));
        Map<String, Object> run = tries().runTests(jane, "route", new HashMap<>(Map.of("connection", "local", "definition", drafted)), null);
        assertEquals(2, run.get("passed"), String.valueOf(run));
        assertNull(run.get("version"));
        skills().save(jane, "route", Map.of("definition", drafted, "test_run", run.get("id")), null);
        Map<String, Object> v2 = ((List<Map<String, Object>>) skills().get(jane, "route", null).get("versions")).get(0);
        assertEquals(2, ((Number) ((Map<String, Object>) v2.get("test")).get("passed")).intValue(), "the draft's run is kept with version 2");
        // with the saved version, a failing check fails the test with its reason
        skills().saveTests(jane, "route", Map.of("tests", List.of(Map.of("name", "eq", "inputs", Map.of("message", "x"), "check", "equals", "expected", "nope"))), null);
        Map<String, Object> failing = tries().runTests(jane, "route", new HashMap<>(Map.of("connection", "local")), null);
        assertEquals(1, failing.get("failed"));
        assertEquals(2, failing.get("version"));
        assertEquals("CR.BAD_INPUT", code(() -> skills().saveTests(jane, "route", Map.of("tests", List.of(Map.of("check", "matches", "expected", "(unclosed"))), null)));
        assertEquals("CR.BAD_INPUT", code(() -> skills().save(jane, "route", Map.of("definition", Map.of("prompt", "x", "output", "text", "outputs", List.of(Map.of("name", "a")))), null)),
            "output fields need a JSON answer");
        reply.set("Category: orders");
    }

    @Test @SuppressWarnings("unchecked")
    void guardrailsAndSafetyAreAppliedWhenTheSkillRuns() {
        assertEquals("CR.FORBIDDEN", code(() -> guardrails().save(jane, null, Map.of("name", "Polite", "rules", Map.of()), null)), "administrators manage guardrails");
        guardrails().save(admin, null, Map.of("name", "Polite", "rules", Map.of("blocked_topics", List.of("salaries"), "blocked_words", List.of("darn"),
            "answer_rules", "Answer in two sentences.", "mask_pii", true)), null);
        Map<String, Object> d = def("Answer: $question$");
        d.put("guardrail", "Polite");
        skills().save(jane, "helpdesk", Map.of("definition", d), null);
        int before = requests.size();
        tries().trySkill(jane, "helpdesk", new HashMap<>(Map.of("values", Map.of("question", "Where is the office?"), "connection", "local")), null);
        String sent = String.valueOf(requests.get(before));
        assertTrue(sent.contains("Answer in two sentences.") && sent.contains("salaries"), "the rules go to the model: " + sent);
        int calls = requests.size();
        assertEquals("AI.BLOCKED", code(() -> tries().trySkill(jane, "helpdesk", new HashMap<>(Map.of("values", Map.of("question", "What are the salaries?"), "connection", "local")), null)));
        assertEquals(calls, requests.size(), "a blocked question never reaches the model");
        reply.set("Oh darn, I do not know.");
        assertEquals("AI.BLOCKED", code(() -> tries().trySkill(jane, "helpdesk", new HashMap<>(Map.of("values", Map.of("question", "Office?"), "connection", "local")), null)));
        reply.set("Category: orders");
        String id = (String) guardrails().list(jane).get(0).get("id");
        assertEquals("CR.CONFLICT", code(() -> guardrails().delete(admin, id, null)), "in use by a skill");
        assertEquals(List.of("helpdesk"), guardrails().list(jane).get(0).get("used_by"));
        assertEquals("CR.NOT_FOUND", code(() -> skills().save(jane, "nogo", Map.of("definition", Map.of("prompt", "x", "guardrail", "Missing")), null)));

        // Safety: allowed connections and a monthly cost cap (from AI governance)
        Map<String, Object> capped = def("Cap: $x$");
        capped.put("allowed_connections", List.of("other"));
        skills().save(jane, "capped", Map.of("definition", capped), null);
        assertEquals("AI.MODEL_NOT_ALLOWED", code(() -> tries().trySkill(jane, "capped", new HashMap<>(Map.of("values", Map.of("x", "1"), "connection", "local")), null)));
        capped.put("allowed_connections", List.of("local"));
        capped.put("monthly_cost_cap", 1);
        capped.put("max_tokens", 50);
        skills().save(jane, "capped", Map.of("definition", capped), null);
        tries().trySkill(jane, "capped", new HashMap<>(Map.of("values", Map.of("x", "1"), "connection", "local")), null);
        db.update("INSERT INTO ai_calls (id, run_id, bot_path, requested_by, ts, purpose, connection, cost) VALUES (?,?,?,?,?,?,?,?)", "ai_test_cost", "run_x", "Sales/x.flow.json", "jane",
            ModuleContextNow.now(), "skill:capped", "local", new java.math.BigDecimal("2.5"));
        assertEquals("AI.SKILL_COST_CAP", code(() -> tries().trySkill(jane, "capped", new HashMap<>(Map.of("values", Map.of("x", "1"), "connection", "local")), null)));
        assertEquals("CR.BAD_INPUT", code(() -> skills().save(jane, "bad_safety", Map.of("definition", Map.of("prompt", "x", "max_tokens", 0)), null)));
    }

    @Test @SuppressWarnings("unchecked")
    void skillsAreDuplicatedExportedAndImported() {
        skills().save(jane, "sum", Map.of("description", "Summary", "display_name", "Summarise", "definition", def("Sum: $t$")), null);
        skills().saveTests(jane, "sum", Map.of("tests", List.of(Map.of("name", "a", "inputs", Map.of("t", "x"), "check", "contains", "expected", "x"))), null);
        skills().duplicate(jane, "sum", Map.of("name", "sum_copy"), null);
        assertEquals("Copy of Summarise", skills().get(jane, "sum_copy", null).get("display_name"));
        assertEquals(1, skills().tests(jane, "sum_copy").size(), "the tests come along");
        assertEquals("CR.CONFLICT", code(() -> skills().duplicate(jane, "sum", Map.of("name", "sum_copy"), null)));
        Map<String, Object> file = skills().export(jane, "sum", null);
        assertEquals("ooa-prompt-skill", file.get("format"));
        Map<String, Object> made = skills().importSkill(jane, Map.of("file", JsonLite.parse(JsonLite.write(file)), "name", "sum_imported"), null);
        assertEquals(true, made.get("created"));
        assertEquals("Sum: $t$", ((Map<String, Object>) skills().get(jane, "sum_imported", null).get("definition")).get("prompt"));
        assertEquals(false, skills().importSkill(jane, Map.of("file", file, "name", "sum_imported"), null).get("created"), "a new version of the same skill");
        assertEquals("CR.BAD_INPUT", code(() -> skills().importSkill(jane, Map.of("file", Map.of("format", "other")), null)));
        assertTrue(skills().templates(jane).stream().allMatch(t -> t.get("category") != null), "every template has a category");
    }

    @Test @SuppressWarnings("unchecked")
    void assistantSkillFilesToolsAndTheOverview() throws Exception {
        // B36: a model drafts a skill from a description; nothing is saved
        reply.set("{\"display_name\": \"Sort e-mails\", \"description\": \"Sorts an e-mail.\", \"system\": \"You sort e-mails.\", "
            + "\"prompt\": \"Sort into $categories$: $mail$\", \"output\": \"json\", \"temperature\": 0, "
            + "\"inputs\": [{\"name\": \"mail\", \"type\": \"text\", \"required\": true}, {\"name\": \"categories\", \"type\": \"text\", \"required\": true}], "
            + "\"outputs\": [{\"name\": \"category\", \"type\": \"text\", \"required\": true}], "
            + "\"tests\": [{\"name\": \"An order\", \"inputs\": {\"mail\": \"Where is my parcel?\"}, \"check\": \"contains\", \"expected\": \"orders\"}], \"notes\": \"Assumed JSON.\"}");
        SkillAssistant assistant = cr.modules.service(SkillAssistant.class);
        Map<String, Object> drafted = assistant.draft(jane, Map.of("task", "Sort a customer e-mail into orders, returns or complaints", "connection", "local"), null);
        Map<String, Object> d = (Map<String, Object>) ((Map<String, Object>) drafted.get("draft")).get("definition");
        assertEquals("Sort into $categories$: $mail$", d.get("prompt"));
        assertEquals(1, ((List<?>) drafted.get("tests")).size());
        assertEquals("Sort e-mails", ((Map<String, Object>) drafted.get("draft")).get("display_name"));
        assertEquals("CR.FORBIDDEN", code(() -> assistant.draft(bob, Map.of("task", "x"), null)));
        assertEquals("CR.BAD_INPUT", code(() -> assistant.draft(jane, Map.of("task", " "), null)));
        reply.set("Sorry, I cannot.");
        assertEquals("AI.BAD_JSON", code(() -> assistant.draft(jane, Map.of("task", "Sort e-mails", "connection", "local"), null)));
        reply.set("{\"prompt\": \"\"}");
        assertEquals("AI.BAD_ANSWER", code(() -> assistant.draft(jane, Map.of("task", "Sort e-mails", "connection", "local"), null)), "an empty prompt is no skill");

        // B37: SKILL.md out and back in, and one made elsewhere
        Map<String, Object> def = new HashMap<>(d);
        def.put("as_tool", true); def.put("connection", "local");
        skills().save(jane, "sort_mail", new HashMap<>(Map.of("description", "Sorts an e-mail.", "definition", def, "display_name", "Sort e-mails")), null);
        String md = SkillFiles.toMarkdown(skills().export(jane, "sort_mail", null));
        assertTrue(md.startsWith("---\nname: \"sort-mail\"\ndescription: \"Sorts an e-mail.\""), md);
        assertTrue(md.contains("## Prompt\n\nSort into $categories$: $mail$"));
        Map<String, Object> back = skills().importSkill(jane, Map.of("file", md, "name", "sort_mail_copy"), null);
        assertEquals(true, back.get("created"));
        assertEquals("Sort into $categories$: $mail$", skills().get(jane, "sort_mail_copy", null).get("definition") instanceof Map<?, ?> m2 ? m2.get("prompt") : "?");
        String other = "---\nname: pdf-tips\ndescription: 'How to read PDF forms'\n---\n\n# PDF tips\n\nAlways read every page first.\n";
        Map<String, Object> made = skills().importSkill(jane, Map.of("file", other), null);
        assertEquals("pdf_tips", made.get("name"));
        Map<String, Object> madeDef = (Map<String, Object>) skills().get(jane, "pdf_tips", null).get("definition");
        assertEquals("$task$", madeDef.get("prompt"));
        assertTrue(String.valueOf(madeDef.get("system")).contains("Always read every page first."));
        assertEquals("CR.BAD_INPUT", code(() -> skills().importSkill(jane, Map.of("file", "just text"), null)));

        // B38: a skill ticked "Offer to AI assistants" is an MCP tool, with its inputs as arguments
        McpSkills mcp = cr.modules.service(McpSkills.class);
        Map<String, Object> tool = mcp.tools(jane).stream().filter(t -> t.get("name").equals("skill_sort_mail")).findFirst().orElseThrow();
        assertEquals(List.of("categories", "mail"), List.copyOf(((Map<String, Object>) ((Map<String, Object>) tool.get("inputSchema")).get("properties")).keySet()));
        assertTrue(mcp.tools(jane).stream().noneMatch(t -> t.get("name").equals("skill_pdf_tips")), "not offered: not a tool");
        assertTrue(mcp.names().contains("skill_sort_mail"));
        reply.set("{\"category\": \"orders\"}");
        Map<String, Object> called = mcp.call(jane, "skill_sort_mail", Map.of("mail", "Where is my parcel?", "categories", "orders, returns"), null);
        assertEquals(Map.of("category", "orders"), called.get("answer"));
        assertEquals("CR.NOT_FOUND", code(() -> mcp.call(jane, "skill_pdf_tips", Map.of("task", "x"), null)));
        assertEquals("CR.NOT_FOUND", code(() -> mcp.call(bob, "skill_sort_mail", Map.of(), null)), "bob may not see jane's skill");

        // B28/B30: what each connection's model can do, from the catalogue kept as data; a local address stays on the own network
        Map<String, Object> about = (Map<String, Object>) ((Map<String, Object>) tries().connections(jane).get("about")).get("local");
        assertEquals(false, about.get("known"), "stub-model is in no catalogue: " + about);
        assertEquals(true, about.get("own_network"));
        cr.platform.updateSettings(admin, Map.of("ai_model_catalogue", "[{\"match\": \"stub\", \"vision\": true, \"json\": true, \"context\": 8000}]"), null);
        try {
            about = (Map<String, Object>) ((Map<String, Object>) tries().connections(jane).get("about")).get("local");
            assertEquals(true, about.get("vision"));
            assertEquals(8000, ((Number) about.get("context")).intValue());
        } finally { cr.platform.updateSettings(admin, Map.of("ai_model_catalogue", ""), null); }
        assertEquals("CR.BAD_INPUT", code(() -> cr.platform.updateSettings(admin, Map.of("ai_model_catalogue", "[{\"vision\": true}]"), null)), "each entry needs a match");
        // B29: a picture input is sent from a runner's step; the server never reads its own files for a Try
        Map<String, Object> pic = new HashMap<>(def("Describe: $photo$"));
        pic.put("inputs", List.of(Map.of("name", "photo", "type", "image")));
        assertEquals("CR.BAD_INPUT", code(() -> tries().trySkill(jane, "draft", new HashMap<>(Map.of("definition", pic, "values", Map.of("photo", "C:/Windows/win.ini"), "connection", "local")), null)));

        // B17/B40: the overview: connections, this month's use, by person
        Map<String, Object> o = cr.modules.service(AiOverview.class).overview(admin);
        assertTrue(((Number) o.get("skills")).intValue() >= 3);
        assertTrue(((Number) ((Map<String, Object>) o.get("month")).get("calls")).longValue() >= 2);
        assertTrue(((List<Map<String, Object>>) o.get("by_person")).stream().anyMatch(r -> r.get("person").equals("jane")));
        Map<String, Object> own = cr.modules.service(AiOverview.class).overview(jane);
        assertTrue(((List<Map<String, Object>>) own.get("by_person")).stream().allMatch(r -> r.get("person").equals("jane")), "others' use is hidden");
        assertTrue(((List<?>) own.get("connections")).size() >= 1);
    }

    /** The overview counts only folders the person may see, and never adds amounts in different currencies. */
    @Test @SuppressWarnings("unchecked")
    void theOverviewKeepsToThePersonsFoldersAndEachCurrency() {
        cr.platform.saveRole(admin, "ai_reader", "Reads AI use", List.of("skills.view", "audit.view"), null);
        RepositoryLifecycleTest.person(cr, admin, "olga", "ai_reader");
        ControlRoom.User olga = real("olga");
        String in = "INSERT INTO ai_calls (id, run_id, bot_path, requested_by, ts, input_tokens, output_tokens, cost, currency) VALUES (?,?,?,?,?,?,?,?,?)";
        db.update(in, "ov1", "r1", "OvFin/Pay.flow.json", "jane", ModuleContextNow.now(), 10, 5, new java.math.BigDecimal("1.25"), "EUR");
        db.update(in, "ov2", "r2", "OvOps/Move.flow.json", "jane", ModuleContextNow.now(), 10, 5, new java.math.BigDecimal("2.00"), "USD");
        db.update(in, "ov3", "r3", "OvOps/Move.flow.json", "jane", ModuleContextNow.now(), 10, 5, new java.math.BigDecimal("0.50"), "EUR");
        cr.folders.setPermissions(admin, "OvFin", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
        try {
            List<Map<String, Object>> folders = (List<Map<String, Object>>) cr.modules.service(AiOverview.class).overview(olga).get("by_folder");
            assertTrue(folders.stream().noneMatch(f -> f.get("folder").equals("OvFin")), folders.toString());
            Map<String, Object> ops = folders.stream().filter(f -> f.get("folder").equals("OvOps")).findFirst().orElseThrow();
            assertEquals(2L, ops.get("calls"));
            assertEquals(30L, ops.get("tokens"));
            Map<String, java.math.BigDecimal> cost = (Map<String, java.math.BigDecimal>) ops.get("cost");
            assertEquals(java.util.Set.of("EUR", "USD"), cost.keySet());
            assertEquals(0.5, cost.get("EUR").doubleValue());
            List<Map<String, Object>> all = (List<Map<String, Object>>) cr.modules.service(AiOverview.class).overview(admin).get("by_folder");
            assertTrue(all.stream().anyMatch(f -> f.get("folder").equals("OvFin")), "administrators see every folder");
        } finally { cr.folders.setPermissions(admin, "OvFin", List.of(), null); db.update("DELETE FROM ai_calls WHERE id IN ('ov1', 'ov2', 'ov3')"); }
    }

    @SuppressWarnings("unchecked")
    void provide(Class<?> type, Object service) throws Exception {
        java.lang.reflect.Field f = Modules.class.getDeclaredField("services");
        f.setAccessible(true);
        Map<Class<?>, Object> m = (Map<Class<?>, Object>) f.get(cr.modules);
        if (service == null) m.remove(type); else m.put(type, service);
    }

    @Test @SuppressWarnings("unchecked")
    void recordsSourcesFoldersPerDocumentAndReRanking() throws Exception {
        // B24: an entity's records as a source, through the kernel's RecordSource contract
        Map<String, Object> kb = kbs().save(admin, null, Map.of("name", "Orders KB", "description", "Orders"), null);
        String id = (String) kb.get("id");
        var sources = sourcesOf();
        assertEquals("CR.UNAVAILABLE", code(() -> sources.addRecords(admin, id, Map.of("entity", "Orders"), null)), "no data store: said so");
        provide(com.oneofficeautomation.controlroom.module.RecordSource.class, new com.oneofficeautomation.controlroom.module.RecordSource() {
            public List<Map<String, Object>> entities(ControlRoom.User by) { return List.of(Map.of("name", "Orders")); }
            public List<Map<String, Object>> records(ControlRoom.User by, String entity, int max) {
                return List.of(Map.of("id", "o1", "customer", "Acme", "status", "Shipped on 3 March"), Map.of("id", "o2", "customer", "Globex", "status", "Waiting for stock"));
            }
        });
        try {
            assertEquals("CR.NOT_FOUND", code(() -> sources.addRecords(admin, id, Map.of("entity", "Nope"), null)));
            Map<String, Object> s = sources.addRecords(admin, id, Map.of("entity", "Orders", "max", 100), null);
            assertEquals(List.of("Orders"), s.get("entities"));
            String text = "Returns: goods may be returned within 30 days of the order, in their box, with the receipt, to any of our shops or by post to the warehouse.\n\n"
                + "Stock: an order waiting for stock is shipped as soon as the goods arrive, usually within five working days, and the customer is told by e-mail.\n\n"
                + "Orders: an order placed before noon on a working day leaves the warehouse the same day, unless it is waiting for stock from a supplier.";
            sources.addFile(admin, id, Map.of("name", "returns.md", "content", Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8))), null);
            Map<String, Object> after = sources.refresh(admin, id, null);
            assertEquals(true, ((Map<String, Object>) after.get("last_refresh")).get("ok"), String.valueOf(after.get("last_refresh")));
            List<Map<String, Object>> docs = (List<Map<String, Object>>) after.get("documents");
            assertTrue(docs.stream().anyMatch(d -> "Orders records.md".equals(d.get("source"))), String.valueOf(docs));
            assertTrue(String.valueOf(sources.passages(admin, id, "Orders records.md")).contains("Waiting for stock"));

            // B25: a document limited to a folder: people who may not see it get the base without it
            sources.setDocumentFolder(admin, id, Map.of("source", "Orders records.md", "folder", "Finance"), null);
            cr.folders.setPermissions(admin, "Finance", List.of(Map.of("principal", "user:admin", "access", "manage")), null);
            Map<String, Object> shown;
            try { shown = tries().ask(jane, id, new HashMap<>(Map.of("question", "Which order is waiting for stock?")), null); }
            finally { cr.folders.setPermissions(admin, "Finance", List.of(), null); }
            assertFalse(String.valueOf(shown.get("results")).contains("Waiting for stock"), "jane may not see Finance: " + shown);
            Map<String, Object> all = tries().ask(admin, id, new HashMap<>(Map.of("question", "Which order is waiting for stock?")), null);
            assertTrue(String.valueOf(all.get("results")).contains("Waiting for stock"));
            assertEquals("Finance", ((List<Map<String, Object>>) sources.sources(admin, id).get("documents")).stream()
                .filter(d -> d.get("source").equals("Orders records.md")).findFirst().orElseThrow().get("folder"));
            // and a run: an agent outside the folder gets the index without it
            Map<String, Object> outside = kbs().fetch(kbs().byName(id), null, f -> "Sales/Bot".startsWith(f + "/"));
            Map<String, Object> inside = kbs().fetch(kbs().byName(id), null, f -> "Finance/Bot".startsWith(f + "/"));
            assertNotEquals(outside.get("sha256"), inside.get("sha256"));
            sources.setDocumentFolder(admin, id, Map.of("source", "Orders records.md", "folder", ""), null);
            assertEquals(inside.get("sha256"), kbs().fetch(kbs().byName(id), null, f -> false).get("sha256"), "open again: the whole index");

            // B26: re-ranking asks the model to pick the passages before it answers
            kbs().saveSettings(admin, id, Map.of("rerank", true, "min_similarity", 0, "passage_size", 200, "overlap", 0), null);
            sources.refresh(admin, id, null);
            reply.set("{\"best\": [1]}");
            int before = requests.size();
            Map<String, Object> answered = tries().ask(admin, id, new HashMap<>(Map.of("question", "Which order is waiting for stock?", "connection", "local", "top_k", 1)), null);
            assertTrue(String.valueOf(requests.subList(before, requests.size())).contains("You choose the passages"), "a re-ranking call first");
            assertEquals(1, ((List<?>) answered.get("results")).size());
            assertEquals("CR.BAD_INPUT", code(() -> kbs().saveSettings(admin, id, Map.of("rerank", "yes"), null)));
        } finally { provide(com.oneofficeautomation.controlroom.module.RecordSource.class, null); }
    }

    @Test @SuppressWarnings("unchecked")
    void knowledgeBasesHaveSourcesSettingsDocumentsAndRealSimilarity() throws Exception {
        Map<String, Object> kb = kbs().save(admin, null, Map.of("name", "Handbook", "description", "Staff handbook"), null);
        String id = (String) kb.get("id");
        // B16: today's values are the defaults
        Map<String, Object> listed = kbs().list(admin).stream().filter(k -> k.get("id").equals(id)).findFirst().orElseThrow();
        assertEquals(1000, ((Map<String, Object>) listed.get("settings")).get("passage_size"));
        // B15: a file uploaded, a refresh builds the index from it with the base's settings
        var sources = sourcesOf();
        String text = "Leave: staff get 24 days of paid leave a year.\n\nExpenses: claims are paid within 10 days.";
        sources.addFile(admin, id, Map.of("name", "handbook.md", "content", Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8))), null);
        assertEquals("CR.BAD_INPUT", code(() -> sources.addFile(admin, id, Map.of("name", "tool.exe", "content", "AA=="), null)), "only the base's file types");
        assertEquals("CR.BAD_INPUT", code(() -> sources.addFile(admin, id, Map.of("name", "../x.md", "content", "AA=="), null)));
        assertEquals("CR.FORBIDDEN", code(() -> sources.addFile(bob, id, Map.of("name", "a.md", "content", "AA=="), null)));
        kbs().saveSettings(admin, id, Map.of("passage_size", 200, "overlap", 0, "min_similarity", 0.5, "refresh", "daily"), null);
        Map<String, Object> after = sources.refresh(admin, id, null);
        Map<String, Object> last = (Map<String, Object>) after.get("last_refresh");
        assertEquals(true, last.get("ok"), String.valueOf(last));
        List<Map<String, Object>> docs = (List<Map<String, Object>>) after.get("documents");
        assertEquals("handbook.md", docs.get(0).get("source"));
        assertFalse(sources.passages(admin, id, "handbook.md").isEmpty());

        // B4: the real similarity, weak passages marked, and no model asked under the cut-off
        Map<String, Object> asked = tries().ask(admin, id, new HashMap<>(Map.of("question", "How many days of paid leave?")), null);
        List<Map<String, Object>> results = (List<Map<String, Object>>) asked.get("results");
        assertTrue(((Number) results.get(0).get("similarity")).doubleValue() >= 0.5, String.valueOf(results));
        assertEquals(false, asked.get("no_good_match"));
        int before = requests.size();
        Map<String, Object> unrelated = tries().ask(admin, id, new HashMap<>(Map.of("question", "What is the refund policy for returned goods?", "connection", "local")), null);
        assertEquals(true, unrelated.get("no_good_match"), String.valueOf(unrelated));
        assertNull(unrelated.get("answer"));
        assertEquals(before, requests.size(), "the model is not asked without a good match");

        // a document removed from the index and its sources
        Map<String, Object> removed = sources.removeDocument(admin, id, Map.of("source", "handbook.md"), null);
        assertTrue(((List<?>) removed.get("documents")).isEmpty());
        assertTrue(((List<?>) removed.get("files")).isEmpty());
        // X5: the settings exported and imported
        Map<String, Object> file = kbs().export(admin, id, null);
        Map<String, Object> copy = kbs().importSettings(admin, Map.of("file", file, "name", "Handbook copy"), null);
        assertEquals(200, ((Number) ((Map<String, Object>) copy.get("settings")).get("passage_size")).intValue());
        // a refresh without sources says so
        assertEquals("KNOWLEDGE.NO_SOURCES", code(() -> sources.refresh(admin, (String) copy.get("id"), null)));
        // an embedding connection the person may not use is said clearly
        kbs().saveSettings(admin, id, Map.of("embedding_connection", "nope"), null);
        sources.addFile(admin, id, Map.of("name", "b.md", "content", Base64.getEncoder().encodeToString("Some text here.".getBytes(StandardCharsets.UTF_8))), null);
        OoaException e = assertThrows(OoaException.class, () -> sources.refresh(admin, id, null));
        assertEquals("AI.NO_CONNECTION", e.code());
        assertTrue(e.getMessage().contains("embedding connection nope"), e.getMessage());
    }

    KnowledgeSources sourcesOf() { return cr.modules.service(KnowledgeSources.class); }

    /** The server's clock, as the module reads it. */
    static final class ModuleContextNow { static java.time.Instant now() { return com.oneofficeautomation.controlroom.module.ModuleContext.now(); } }

}
