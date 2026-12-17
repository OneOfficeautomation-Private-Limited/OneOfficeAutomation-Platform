package com.oneofficeautomation.cli;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Studio's server, as the Studio page uses it: the seeded workspace, folders and agents, the trash, names and paths that
 * try to leave the workspace, items, the shared clipboard, search and dependencies, triggers with their webhook secrets,
 * and the pages it serves. These are the server checks Classic Studio's page test made (cli/src/test/ui, removed with
 * Classic Studio), kept whatever the screen.
 */
class StudioServerRoutesTest {
    @SuppressWarnings("unchecked")
    @Test void workspaceAgentsAndPaths() throws Exception {
        Path root = Files.createTempDirectory("ooa-routes");
        int port = StudioControlRoomTest.freePort();
        new StudioServer(root, port, Path.of("../../examples/refund")).start();
        String base = "http://127.0.0.1:" + port;

        // an empty workspace starts with the examples, and an example in a sub-folder runs (its data paths still work)
        String tree = String.valueOf(call(base, "GET", "/api/tree", null).get("tree"));
        assertTrue(tree.contains("Examples") && tree.contains("My Agents") && tree.contains("data"), tree);
        Map<String, Object> lookup = (Map<String, Object>) call(base, "GET", "/api/bot?path=" + enc("Examples/Refunds/lookup_order.flow.json"), null).get("flow");
        assertEquals(3, ((List<?>) lookup.get("steps")).size());
        assertNotNull(StudioFilesTest.runOutputs(base, Map.of("flow", lookup, "inputs", Map.of("order_id", "ORD-10042"))));

        // folders, sub-folders and a new agent, saved and read back
        assertEquals("My Agents/Invoices", call(base, "POST", "/api/files/folder", Map.of("parent", "My Agents", "name", "Invoices")).get("path"));
        assertEquals("My Agents/Invoices/2026", call(base, "POST", "/api/files/folder", Map.of("parent", "My Agents/Invoices", "name", "2026")).get("path"));
        String bot = String.valueOf(call(base, "POST", "/api/files/bot", Map.of("parent", "My Agents/Invoices/2026", "name", "Monthly report")).get("path"));
        assertEquals("My Agents/Invoices/2026/Monthly report.flow.json", bot);
        Map<String, Object> flow = new LinkedHashMap<>((Map<String, Object>) call(base, "GET", "/api/bot?path=" + enc(bot), null).get("flow"));
        flow.put("steps", List.of(Map.of("id", "s1", "action", "core/log", "args", Map.of("message", "hello"))));
        assertEquals(200, call(base, "PUT", "/api/bot?path=" + enc(bot), flow).get("_status"));
        assertTrue(Files.readString(root.resolve(bot)).contains("hello"));

        // rename and move keep the item's type; delete goes to the workspace trash, which the tree does not show
        assertEquals("My Agents/Invoices/2026/Report.flow.json", call(base, "POST", "/api/files/rename", Map.of("path", bot, "name", "Report")).get("path"));
        assertEquals("My Agents/Report.flow.json", call(base, "POST", "/api/files/move", Map.of("path", "My Agents/Invoices/2026/Report.flow.json", "to", "My Agents")).get("path"));
        String trashed = String.valueOf(call(base, "POST", "/api/files/delete", Map.of("path", "My Agents/Invoices")).get("path"));
        assertTrue(trashed.startsWith(".trash/") && trashed.endsWith("_Invoices"), trashed);
        assertFalse(Files.exists(root.resolve("My Agents/Invoices")));
        assertTrue(Files.isDirectory(root.resolve(trashed)));
        assertFalse(String.valueOf(call(base, "GET", "/api/tree", null).get("tree")).contains(".trash"), "the trash is hidden");

        // names and paths that try to leave the workspace, or reach hidden files, are refused
        assertEquals("WORKSPACE.BAD_NAME", code(call(base, "POST", "/api/files/folder", Map.of("parent", "My Agents", "name", "../escape"))));
        assertFalse(Files.exists(root.resolve("escape")));
        assertEquals("WORKSPACE.OUTSIDE", code(call(base, "GET", "/api/bot?path=" + enc("../../outside.flow.json"), null)));
        assertEquals("WORKSPACE.HIDDEN", code(call(base, "GET", "/api/bot?path=" + enc(".trash/x.flow.json"), null)));
        assertEquals("WORKSPACE.OUTSIDE", code(call(base, "POST", "/api/files/copy", Map.of("path", "My Agents", "to", "../.."))));

        // items (here a form) as text, checked on save
        String form = String.valueOf(call(base, "POST", "/api/files/item", Map.of("parent", "My Agents", "name", "Invoice", "type", "form")).get("path"));
        assertTrue(form.endsWith(".form.json"), form);
        String text = String.valueOf(call(base, "GET", "/api/item?path=" + enc(form), null).get("text"));
        assertEquals(200, call(base, "PUT", "/api/item?path=" + enc(form), Map.of("text", text)).get("_status"));
        assertEquals(400, call(base, "PUT", "/api/item?path=" + enc(form), Map.of("text", "{ not json")).get("_status"), "a form that does not parse is refused");

        // the shared clipboard, search and dependencies
        assertEquals(200, call(base, "PUT", "/api/clipboard", Map.of("steps", List.of(Map.of("id", "c1", "action", "core/log")), "variables", List.of())).get("_status"));
        assertEquals("c1", ((Map<String, Object>) ((List<?>) call(base, "GET", "/api/clipboard", null).get("steps")).get(0)).get("id"));
        assertEquals("STUDIO.BAD_CLIPBOARD", code(call(base, "PUT", "/api/clipboard", Map.of("nothing", 1))));
        List<Map<String, Object>> found = (List<Map<String, Object>>) call(base, "GET", "/api/search?q=core%2Flog", null).get("results");
        assertTrue(found.stream().anyMatch(r -> "My Agents/Report.flow.json".equals(r.get("path"))), String.valueOf(found));
        assertEquals(200, call(base, "GET", "/api/deps?path=" + enc("My Agents/Report.flow.json"), null).get("_status"));
    }

    @SuppressWarnings("unchecked")
    @Test void triggersAndWebhooks() throws Exception {
        Path root = Files.createTempDirectory("ooa-routes-trig");
        int port = StudioControlRoomTest.freePort();
        new StudioServer(root, port, Path.of("/nonexistent")).start();
        String base = "http://127.0.0.1:" + port;
        Files.createDirectories(root.resolve("inbox"));
        Files.createDirectories(root.resolve("My Agents"));
        Files.writeString(root.resolve("My Agents/on_file.flow.json"), "{\"kind\":\"TaskBot\",\"id\":\"on_file\",\"name\":\"on file\",\"description\":\"\","
                + "\"variables\":[{\"name\":\"trigger_file\",\"type\":\"String\",\"direction\":\"input\"}],"
                + "\"steps\":[{\"id\":\"w\",\"action\":\"ooa.file/write_text\",\"args\":{\"path\":\"trigger-out.txt\",\"text\":\"got ${trigger_file}\",\"append\":true}}]}");

        Map<String, Object> bad = call(base, "PUT", "/api/triggers", List.of(Map.of("id", "t1", "name", "x", "bot", "../../evil.flow.json", "type", "file", "folder", "inbox")));
        assertTrue(code(bad).startsWith("WORKSPACE") || code(bad).startsWith("TRIGGER"), String.valueOf(bad));
        assertEquals("TRIGGER.WEAK_SECRET", code(call(base, "PUT", "/api/triggers", List.of(Map.of("id", "h1", "bot", "My Agents/on_file.flow.json", "type", "webhook", "secret", "short")))));
        String secret = "s3cret-webhook-0123456789";
        Map<String, Object> ok = call(base, "PUT", "/api/triggers", List.of(
                Map.of("id", "files", "name", "New files", "bot", "My Agents/on_file.flow.json", "type", "file", "folder", "inbox", "pattern", "*.pdf"),
                Map.of("id", "sched", "name", "Every minute", "bot", "My Agents/on_file.flow.json", "type", "schedule", "every_minutes", 1),
                Map.of("id", "hook", "name", "Hook", "bot", "My Agents/on_file.flow.json", "type", "webhook", "secret", secret)));
        assertEquals(3, ((List<?>) ok.get("triggers")).size(), String.valueOf(ok));

        // a file trigger runs the agent with the arriving file; files that do not match its pattern are ignored
        Thread.sleep(500);
        Files.writeString(root.resolve("inbox/INV-77.pdf"), "%PDF");
        Files.writeString(root.resolve("inbox/notes.txt"), "ignored");
        Path out = root.resolve("trigger-out.txt");
        assertTrue(waitFor(() -> Files.exists(out) && read(out).contains("INV-77.pdf"), 15000), "the file trigger ran");
        assertFalse(read(out).contains("notes.txt"));

        // a webhook needs its secret
        HttpClient http = HttpClient.newHttpClient();
        assertEquals(403, http.send(HttpRequest.newBuilder(URI.create(base + "/api/hooks/hook")).header("X-OOA-Secret", "wrong")
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(202, http.send(HttpRequest.newBuilder(URI.create(base + "/api/hooks/hook")).header("X-OOA-Secret", secret).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"invoice\":\"INV-9\"}")).build(), HttpResponse.BodyHandlers.ofString()).statusCode());

        // a schedule fires on its own, and the log says so
        assertTrue(waitFor(() -> ((List<Map<String, Object>>) call(base, "GET", "/api/triggers", null).get("log")).stream()
                .anyMatch(e -> "sched".equals(e.get("trigger")) && "success".equals(e.get("status"))), 20000),
                String.valueOf(call(base, "GET", "/api/triggers", null).get("log")));
        assertEquals(List.of(), call(base, "PUT", "/api/triggers", List.of()).get("triggers"));
    }

    /** Help > What's new (Phase 1.9): the list bundled with Studio, each entry with a date, a title, one line and a doc link. */
    @SuppressWarnings("unchecked")
    @Test void whatsNewIsServed() throws Exception {
        int port = StudioControlRoomTest.freePort();
        new StudioServer(Files.createTempDirectory("ooa-routes-news"), port, Path.of("/nonexistent")).start();
        Map<String, Object> r = call("http://127.0.0.1:" + port, "GET", "/api/whats-new", null);
        assertEquals(200, r.get("_status"));
        List<Map<String, Object>> entries = (List<Map<String, Object>>) r.get("entries");
        assertTrue(entries.size() >= 14, String.valueOf(entries.size()));
        for (Map<String, Object> e : entries) {
            assertTrue(String.valueOf(e.get("date")).matches("\\d{4}-\\d{2}-\\d{2}"), String.valueOf(e));
            for (String k : List.of("title", "text", "doc")) assertFalse(String.valueOf(e.getOrDefault(k, "")).isBlank(), k + " in " + e);
        }
    }

    /** Phase 2.11: an agent's input renamed; its callers' Run agent steps are listed, and only the ticked ones change. */
    @SuppressWarnings("unchecked")
    @Test void renamingAnInputUpdatesTheTickedCallers() throws Exception {
        Path root = Files.createTempDirectory("ooa-rename-io");
        Files.createDirectories(root.resolve("A"));
        Files.writeString(root.resolve("A/Child.flow.json"), "{\"kind\":\"TaskBot\",\"id\":\"child\",\"name\":\"Child\",\"variables\":[{\"name\":\"amount\",\"type\":\"Number\",\"direction\":\"input\"},"
                + "{\"name\":\"total\",\"type\":\"Number\",\"direction\":\"output\"}],\"steps\":[]}");
        String caller = "{\"kind\":\"TaskBot\",\"id\":\"%s\",\"name\":\"%s\",\"variables\":[],\"steps\":[{\"id\":\"s1\",\"action\":\"core/log\",\"args\":{\"message\":\"x\"}},"
                + "{\"id\":\"r1\",\"action\":\"core/run_bot\",\"args\":{\"automation\":\"child\",\"inputs\":{\"amount\":5,\"note\":\"n\"},\"output_map\":{\"total\":\"sum\"}}}]}";
        Files.writeString(root.resolve("A/One.flow.json"), caller.formatted("one", "One"));
        Files.writeString(root.resolve("A/Two.flow.json"), caller.formatted("two", "Two"));
        Files.writeString(root.resolve("A/Other.flow.json"), caller.formatted("other", "Other").replace("\"automation\":\"child\"", "\"automation\":\"someone_else\""));
        int port = StudioControlRoomTest.freePort();
        new StudioServer(root, port, Path.of("/nonexistent")).start();
        String base = "http://127.0.0.1:" + port;

        Map<String, Object> preview = call(base, "POST", "/api/refactor/rename-io", Map.of("path", "A/Child.flow.json", "from", "amount", "to", "value"));
        List<Map<String, Object>> callers = (List<Map<String, Object>>) preview.get("callers");
        assertEquals(List.of("A/One.flow.json", "A/Two.flow.json"), callers.stream().map(c -> c.get("path")).toList(), String.valueOf(preview));
        Map<String, Object> st = ((List<Map<String, Object>>) callers.get(0).get("steps")).get(0);
        assertEquals("r1", st.get("step"));
        assertEquals(2, ((Number) st.get("line")).intValue());
        assertEquals("inputs", ((List<Map<String, Object>>) st.get("keys")).get(0).get("where"));
        assertEquals(List.of(), preview.get("repositoryOnly"), "not signed in: no repository callers");
        assertFalse(read(root.resolve("A/One.flow.json")).contains("\"value\""), "a preview changes nothing");

        Map<String, Object> done = call(base, "POST", "/api/refactor/rename-io", Map.of("path", "A/Child.flow.json", "from", "amount", "to", "value", "apply", true, "only", List.of("A/One.flow.json")));
        assertEquals("[{path=A/One.flow.json, keys=1}]", String.valueOf(done.get("changed")));
        String one = read(root.resolve("A/One.flow.json"));
        assertTrue(one.matches("(?s).*\"inputs\"\\s*:\\s*\\{\\s*\"value\"\\s*:\\s*5,\\s*\"note\".*"), "renamed in place, in the same order: " + one);
        assertTrue(read(root.resolve("A/Two.flow.json")).contains("\"amount\""), "an unticked caller is left as it was");

        // an output: output_map's key follows; a caller that already gives the new name is not overwritten
        Files.writeString(root.resolve("A/Two.flow.json"), read(root.resolve("A/Two.flow.json")).replace("{\"total\":\"sum\"}", "{\"total\":\"sum\",\"grand\":\"g\"}"));
        Map<String, Object> out = call(base, "POST", "/api/refactor/rename-io", Map.of("path", "A/Child.flow.json", "from", "total", "to", "grand", "apply", true,
                "only", List.of("A/One.flow.json", "A/Two.flow.json")));
        assertEquals("[{path=A/One.flow.json, keys=1}]", String.valueOf(out.get("changed")), String.valueOf(out));
        assertTrue(String.valueOf(out.get("skipped")).contains("A/Two.flow.json"), String.valueOf(out));
        assertTrue(read(root.resolve("A/One.flow.json")).contains("\"grand\""));
        assertEquals("STUDIO.BAD_REQUEST", code(call(base, "POST", "/api/refactor/rename-io", Map.of("path", "A/Child.flow.json", "from", "x", "to", "bad name"))));
        assertEquals("WORKSPACE.OUTSIDE", code(call(base, "POST", "/api/refactor/rename-io", Map.of("path", "../x.flow.json", "from", "a", "to", "b"))));
    }

    /** Phase 2.10: snippets kept in the workspace's .ooa/snippets, never outside it or over another, and Studio's own valid. */
    @SuppressWarnings("unchecked")
    @Test void snippetsAreKeptInTheWorkspace() throws Exception {
        Path root = Files.createTempDirectory("ooa-snippets");
        int port = StudioControlRoomTest.freePort();
        new StudioServer(root, port, Path.of("/nonexistent")).start();
        String base = "http://127.0.0.1:" + port;
        List<Map<String, Object>> builtIn = (List<Map<String, Object>>) call(base, "GET", "/api/snippets", null).get("snippets");
        assertEquals(List.of("Try and log the error", "Loop over Excel rows", "Try again with a wait", "Send a mail on failure"), builtIn.stream().map(s -> s.get("name")).toList());
        for (Map<String, Object> s : builtIn) {   // each ships as steps that pass the agent check
            assertEquals(true, s.get("builtIn"));
            Map<String, Object> flow = Map.of("kind", "TaskBot", "id", "t", "name", "T", "variables", s.get("variables"), "steps", s.get("steps"));
            assertEquals(List.of(), call(base, "POST", "/api/validate", flow).get("problems"), String.valueOf(s.get("name")));
        }

        Map<String, Object> snip = Map.of("name", "Log in", "description", "Signs in", "steps", List.of(Map.of("id", "s1", "action", "core/log", "args", Map.of("message", "$who"))),
                "variables", List.of(Map.of("name", "who", "type", "String")));
        assertEquals("Log in", call(base, "PUT", "/api/snippets", snip).get("saved"));
        assertTrue(Files.isRegularFile(root.resolve(".ooa/snippets/Log in.json")));
        Map<String, Object> again = call(base, "PUT", "/api/snippets", snip);
        assertEquals(409, again.get("_status"), "an existing snippet is not overwritten without asking");
        assertEquals("STUDIO.SNIPPET_EXISTS", code(again));
        Map<String, Object> replaced = new LinkedHashMap<>(snip);
        replaced.put("description", "Signs in again");
        replaced.put("replace", true);
        assertEquals(200, call(base, "PUT", "/api/snippets", replaced).get("_status"));
        Map<String, Object> mine = ((List<Map<String, Object>>) call(base, "GET", "/api/snippets", null).get("snippets")).get(4);
        assertEquals("Log in", mine.get("name"));
        assertEquals("Signs in again", mine.get("description"));
        assertNull(mine.get("builtIn"));
        for (String bad : List.of("../evil", "a/b", "..", "x.json", ""))
            assertEquals("STUDIO.BAD_NAME", code(call(base, "PUT", "/api/snippets", Map.of("name", bad, "steps", snip.get("steps")))), bad);
        assertEquals("STUDIO.BAD_REQUEST", code(call(base, "PUT", "/api/snippets", Map.of("name", "Empty", "steps", List.of()))));
        assertFalse(String.valueOf(call(base, "GET", "/api/tree", null).get("tree")).contains("snippets"), "kept out of the workspace tree");
        assertEquals("Log in", call(base, "DELETE", "/api/snippets?name=" + enc("Log in"), null).get("deleted"));
        assertFalse(Files.exists(root.resolve(".ooa/snippets/Log in.json")));
        assertEquals("STUDIO.NOT_FOUND", code(call(base, "DELETE", "/api/snippets?name=" + enc("Log in"), null)));
    }

    /** Phase 2.8: not signed in, Check now's code analysis runs here with the built-in rules, and says so. */
    @SuppressWarnings("unchecked")
    @Test void codeAnalysisWithoutSigningIn() throws Exception {
        int port = StudioControlRoomTest.freePort();
        new StudioServer(Files.createTempDirectory("ooa-routes-analyze"), port, Path.of("/nonexistent")).start();
        String base = "http://127.0.0.1:" + port;
        Map<String, Object> flow = Map.of("kind", "TaskBot", "id", "a", "name", "A", "steps", List.of(Map.of("id", "s1", "action", "core/comment", "args", Map.of(), "disabled", true)));
        Map<String, Object> r = call(base, "POST", "/api/cr/analyze", Map.of("flow", flow, "path", "Finance/A.flow.json"));
        assertEquals(200, r.get("_status"), String.valueOf(r));
        assertEquals(false, r.get("signed_in"));
        assertEquals(Boolean.TRUE, r.get("defaults"));
        List<Map<String, Object>> v = (List<Map<String, Object>>) r.get("violations");
        assertTrue(v.stream().anyMatch(x -> "require_description".equals(x.get("rule")) && "warning".equals(x.get("severity"))), String.valueOf(v));
        assertTrue(v.stream().anyMatch(x -> "disabled_steps".equals(x.get("rule")) && "s1".equals(x.get("step"))), String.valueOf(v));
        assertEquals("STUDIO.BAD_INPUT", code(call(base, "POST", "/api/cr/analyze", Map.of("path", "x"))));
    }

    @Test void classicStudioIsGone() throws Exception {
        int port = StudioControlRoomTest.freePort();
        new StudioServer(Files.createTempDirectory("ooa-routes-pages"), port, Path.of("/nonexistent")).start();
        HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        String base = "http://127.0.0.1:" + port;
        for (String p : List.of("/classic/", "/classic", "/classic/studio.js", "/studio.js", "/logo-mark.png"))
            assertEquals(404, http.send(HttpRequest.newBuilder(URI.create(base + p)).build(), HttpResponse.BodyHandlers.ofString()).statusCode(), p);
        HttpResponse<String> next = http.send(HttpRequest.newBuilder(URI.create(base + "/next/")).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(302, next.statusCode(), "the preview's old address goes to the Studio");
        assertEquals("/", next.headers().firstValue("Location").orElse(""));
    }

    interface Check { boolean ok() throws Exception; }

    static boolean waitFor(Check c, long ms) throws Exception {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) { if (c.ok()) return true; Thread.sleep(250); }
        return false;
    }

    static String read(Path p) { try { return Files.readString(p); } catch (java.io.IOException e) { return ""; } }

    @SuppressWarnings("unchecked")
    static String code(Map<String, Object> r) { return r.get("error") instanceof Map<?, ?> e ? String.valueOf(((Map<String, Object>) e).get("code")) : "none: " + r; }

    /**
     * Browse… in a step's file or folder field (docs/research/input-help-check.md, items 4 and 5): the places to start
     * from, a folder's contents with folders first, a file's own folder, and no hidden files; and a Credential field's
     * vault list, empty when Studio is not connected to One CommandCenter (item 6).
     */
    /** Calculate and Set Yes/No (16 Nov 2026): a formula's result with the variables' values, or what it still needs. */
    @SuppressWarnings("unchecked")
    @Test void formulaPreviewWorksOutAFormulaWithTheVariablesValues() throws Exception {
        Path root = Files.createTempDirectory("ooa-formula");
        int port = StudioControlRoomTest.freePort();
        new StudioServer(root, port, Path.of("../../examples/refund")).start();
        String base = "http://127.0.0.1:" + port;

        Map<String, Object> ok = call(base, "POST", "/api/formula/preview", Map.of("expr", "($price$ * $qty$) * (1 + $tax$ / 100)", "variables", Map.of("price", 12.5, "qty", 3, "tax", 18)));
        assertEquals("44.25", ok.get("text"), "shown without trailing zeros");
        assertEquals("Number", ok.get("type"));
        assertEquals(List.of(), ok.get("missing"));
        Map<String, Object> yes = call(base, "POST", "/api/formula/preview", Map.of("expr", "$total$ > 1000 and $country$ == 'IN'", "variables", Map.of("total", 1500, "country", "IN")));
        assertEquals("true", yes.get("text"));
        Map<String, Object> needs = call(base, "POST", "/api/formula/preview", Map.of("expr", "$price$ * $qty$", "variables", Map.of("price", 2)));
        assertEquals(List.of("qty"), needs.get("missing"));
        assertNull(needs.get("text"), "nothing is worked out while a variable has no value");
        Map<String, Object> bad = call(base, "POST", "/api/formula/preview", Map.of("expr", "(1 +", "variables", Map.of()));
        assertEquals("EXPR.INVALID", ((Map<String, Object>) bad.get("error")).get("code"));
    }

    @SuppressWarnings("unchecked")
    @Test void browseThisComputerAndTheVaultList() throws Exception {
        Path root = Files.createTempDirectory("ooa-browse");
        int port = StudioControlRoomTest.freePort();
        new StudioServer(root, port, Path.of("../../examples/refund")).start();
        String base = "http://127.0.0.1:" + port;

        Map<String, Object> places = call(base, "GET", "/api/fs/list?path=", null);
        List<Map<String, Object>> start = (List<Map<String, Object>>) places.get("places");
        assertEquals("Workspace", start.get(0).get("name"));
        assertEquals(root.toAbsolutePath().normalize().toString(), start.get(0).get("path"));
        assertTrue(start.stream().anyMatch(p -> "Home".equals(p.get("name"))));

        Path dir = Files.createDirectories(root.resolve("Browse test"));
        Files.createDirectories(dir.resolve("b folder"));
        Files.writeString(dir.resolve("a.txt"), "x");
        Files.writeString(dir.resolve("c.csv"), "x");
        Map<String, Object> listed = call(base, "GET", "/api/fs/list?path=" + enc(dir.toString()), null);
        assertEquals(dir.toAbsolutePath().normalize().toString(), listed.get("path"));
        assertEquals(dir.getParent().toAbsolutePath().normalize().toString(), listed.get("parent"));
        List<Map<String, Object>> entries = (List<Map<String, Object>>) listed.get("entries");
        assertEquals(List.of("b folder", "a.txt", "c.csv"), entries.stream().map(e -> e.get("name")).toList(), "folders first, then files by name");
        assertEquals(true, entries.get(0).get("dir"));

        // a file's path opens its folder; a path that is not there is refused
        assertEquals(dir.toAbsolutePath().normalize().toString(), call(base, "GET", "/api/fs/list?path=" + enc(dir.resolve("a.txt").toString()), null).get("path"));
        assertEquals("STUDIO.NOT_A_FOLDER", code(call(base, "GET", "/api/fs/list?path=" + enc(root.resolve("nowhere/at/all").toString()), null)));

        Map<String, Object> vault = call(base, "GET", "/api/cr/credentials", null);
        assertEquals(false, vault.get("connected"));
        assertEquals(List.of(), vault.get("credentials"));
    }

    @Test void checkNowNotesA3270ConnectWhenThisComputerHasNoEngine() {
        Map<String, Object> flow = Map.of("steps", List.of(
                Map.of("id", "s1", "action", "ooa.terminal/connect", "args", Map.of("host", "mf")),
                Map.of("id", "s2", "action", "core/try", "children", List.of(
                        Map.of("id", "s3", "action", "ooa.terminal/connect", "args", Map.of("host", "as400", "terminal_type", "tn5250")),
                        Map.of("id", "s4", "action", "ooa.terminal/connect", "args", Map.of("host", "mf", "terminal_type", "tn3270"))))));
        List<Map<String, Object>> notes = StudioServer.onThisComputer(flow);
        if (com.oneofficeautomation.packages.TerminalPackage.engine3270Present()) { assertTrue(notes.isEmpty()); return; }
        // the default type (tn3270e) and a nested tn3270 step are noted; 5250 needs no engine
        assertEquals(List.of("s1", "s4"), notes.stream().map(n -> n.get("stepId")).toList());
        assertTrue(String.valueOf(notes.get(0).get("suggestedFix")).contains("wc3270"));
    }

    static String enc(String s) { return java.net.URLEncoder.encode(s, java.nio.charset.StandardCharsets.UTF_8); }

    static Map<String, Object> call(String base, String method, String path, Object body) throws Exception { return StudioControlRoomTest.call(base, method, path, body, null); }
}
