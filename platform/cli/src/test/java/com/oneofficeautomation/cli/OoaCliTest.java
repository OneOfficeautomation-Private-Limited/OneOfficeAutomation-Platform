package com.oneofficeautomation.cli;

import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Q13: the command line read by picocli. The command lines that the installer, the container, the Windows service,
 * the browser and CI write must still be understood exactly; wrong ones are refused before anything runs.
 */
class OoaCliTest {
    final OoaCli cli = OoaCli.full();

    @Test void installerAndContainerCommandLines() {
        OoaCli.Args a = cli.parse("db", "configure", "--engine", "sqlserver", "--host", "sql01", "--database", "ooa", "--user", "ooa_app",
            "--setup-user", "ooa_setup", "--data", "D:\\OOA Data");
        assertEquals("db configure", a.command());
        assertEquals(Map.of("engine", "sqlserver", "host", "sql01", "database", "ooa", "user", "ooa_app", "setup-user", "ooa_setup", "data", "D:\\OOA Data"), a.o());
        assertEquals(Map.of("setup", "true", "from-env", "SETUP_PW"), cli.parse("db", "set-password", "--setup", "--from-env", "SETUP_PW").o());
        assertEquals(Map.of("port", "8720", "data", "D:\\cc"), cli.parse("check", "--port", "8720", "--data", "D:\\cc").o());
        assertEquals(Map.of("mode", "agent", "no-start", "true"), cli.parse("service", "install", "--mode", "agent", "--no-start").o());
        assertEquals(Map.of("url", "https://cc:8720", "key", "ooareg_x", "name", "PC 7", "ca", "C:\\ooa.cer", "proxy", "none"),
            cli.parse("agent", "register", "--url", "https://cc:8720", "--key", "ooareg_x", "--name", "PC 7", "--ca", "C:\\ooa.cer", "--proxy", "none").o());
        assertEquals("agent uninstall-task", cli.parse("agent", "uninstall-task").command());
        // docker-entrypoint.sh: an empty --db-user is a value, not a missing one
        OoaCli.Args cr = cli.parse("control-room", "--host", "0.0.0.0", "--port", "8720", "--data", "/data", "--db-url", "jdbc:postgresql://pg/ooa",
            "--db-user", "", "--db-password-env", "OOA_DB_PASSWORD");
        assertEquals("", cr.get("db-user"));
        assertEquals("0.0.0.0", cr.get("host"));
        OoaCli.Args restore = cli.parse("backup", "restore", "/backups/b.zip", "--replace", "--data", "/data");
        assertEquals(List.of("/backups/b.zip"), restore.pos());
        assertEquals("true", restore.get("replace"));
    }

    @Test void serviceBrowserAndRunCommandLinesPassThrough() {
        List<String> service = WindowsService.serviceArgs("server", Map.of("data", "D:\\OOA Data", "port", "8443"));
        OoaCli.Args s = cli.parse(service.toArray(String[]::new));
        assertEquals("service-run", s.command());
        assertEquals(service.subList(1, service.size()), s.pos());
        // Chrome passes the extension's origin and, on Windows, its window
        assertEquals(List.of("chrome-extension://abcdef/", "--parent-window=0"), cli.parse("native-host", "chrome-extension://abcdef/", "--parent-window=0").pos());
        OoaCli.Args run = cli.parse("run", "flow.json", "-i", "amount=12.5", "--input", "name=@Acme");
        assertEquals(List.of("flow.json"), run.pos());
        assertEquals(List.of("amount=12.5", "name=@Acme"), run.all("input"));
        assertEquals(List.of("a.flow.json", "b.flow.json"), cli.parse("validate", "a.flow.json", "b.flow.json").pos());
        assertEquals("8811", cli.parse("server", "--port", "8720", "--port", "8811").get("port"), "the last one counts");
        // Phase 1.8: a Studio that writes no AGENTS.md; without the switch the option is absent (Ooa.studio checks containsKey)
        assertTrue(cli.parse("studio", "--no-agents-md").o().containsKey("no-agents-md"));
        assertFalse(cli.parse("studio", "--port", "8711").o().containsKey("no-agents-md"));
    }

    /** Real-user re-test (19 Dec): the sign-in task runs "agent supervise"; the command line must accept it. */
    @Test void theSignInTasksCommandLineIsAccepted() {
        OoaCli.Args a = cli.parse("agent", "supervise", "--config", "C:\\Users\\me\\.ooa-agent\\agent.json", "--workspace", "C:\\Users\\me\\OOA Agent Workspace");
        assertEquals("agent supervise", a.command());
        assertEquals(Map.of("config", "C:\\Users\\me\\.ooa-agent\\agent.json", "workspace", "C:\\Users\\me\\OOA Agent Workspace"), a.o());
    }

    @Test void wrongCommandLinesAreRefusedBeforeRunning() {
        assertThrows(CommandLine.UnmatchedArgumentException.class, () -> cli.parse("server", "--prot", "8720"));
        assertThrows(CommandLine.MissingParameterException.class, () -> cli.parse("agent", "register", "--key", "ooareg_x"));
        assertThrows(CommandLine.ParameterException.class, () -> cli.parse("control-room", "--port", "eighty"));
        assertThrows(CommandLine.MissingParameterException.class, () -> cli.parse("run"));
        String[] noKey = new String[1];
        java.nio.file.Path conf = java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "ooa-cli-nokey-" + System.nanoTime(), "agent.json");
        assertEquals(2, capture(() -> cli.execute("agent", "register", "--url", "http://127.0.0.1:1", "--keep-existing", "--config", conf.toString()), noKey));
        assertTrue(noKey[0].contains("CLI.BAD_INPUT") && noKey[0].contains("registration key"), noKey[0]);
        String[] err = new String[1];
        assertEquals(1, capture(() -> cli.execute("tls", "configure"), err));
        assertTrue(err[0].contains("--pfx"), err[0]);
    }

    @Test void helpVersionAndCompletion() {
        String[] out = new String[1];
        assertEquals(1, capture(() -> cli.execute(), out), "no command: the help, as wrong use");
        for (String cmd : List.of("validate", "run", "server", "control-room", "agent", "db", "backup", "tls", "service", "completion"))
            assertTrue(out[0].contains("  " + cmd + " "), cmd + " missing from:\n" + out[0]);
        assertEquals(0, capture(() -> cli.execute("db", "configure", "--help"), out));
        assertTrue(out[0].contains("--setup-user=NAME") && out[0].contains("--windows-auth"), out[0]);
        assertEquals(0, capture(() -> cli.execute("--version"), out));
        // a runner another test left running may log a warning into the same console, so look for the version's own line
        assertTrue(out[0].lines().anyMatch(l -> l.startsWith("ONEOFFICEAUTOMATION ")), out[0]);
        assertEquals(0, capture(() -> cli.execute("completion"), out));
        assertTrue(out[0].contains("complete -F") && out[0].contains("set-password"), "a bash completion script");
    }

    /** ooa run reads Credential inputs from OOA_SECRET_... variables (none is set here), as OneAgentStudio does. */
    @Test void runReadsCredentialsFromTheEnvironment() throws Exception {
        java.nio.file.Path flow = java.nio.file.Files.createTempFile("ooa-cred", ".flow.json");
        java.nio.file.Files.writeString(flow, """
                {"kind": "TaskBot", "id": "cred_check", "name": "Credential check",
                 "variables": [{"name": "password", "type": "Credential", "direction": "input", "required": true}],
                 "steps": [{"id": "s1", "action": "core/comment", "args": {"text": "nothing"}}]}
                """);
        String[] out = new String[1];
        assertEquals(2, capture(() -> cli.execute("run", flow.toString(), "-i", "password={\"$credential\": \"ooa-cli-test/none/password\"}"), out));
        assertTrue(out[0].contains("VAULT.NOT_FOUND") && out[0].contains("OOA_SECRET_OOA_CLI_TEST_NONE_PASSWORD"), out[0]);
    }

    /** Phase 4.1c: ooa validate --json prints the problems as one JSON object, for scripts and coding agents. */
    @SuppressWarnings("unchecked")
    @Test void validatePrintsProblemsAsJson() throws Exception {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("ooa-validate-json");
        java.nio.file.Path good = dir.resolve("good.flow.json"), bad = dir.resolve("bad.flow.json"), notJson = dir.resolve("broken.flow.json");
        java.nio.file.Files.writeString(good, "{\"kind\": \"TaskBot\", \"id\": \"good\", \"name\": \"Good\", \"steps\": [{\"id\": \"s1\", \"action\": \"core/log\", \"args\": {\"message\": \"hi\"}}]}");
        java.nio.file.Files.writeString(bad, "{\"kind\": \"TaskBot\", \"id\": \"bad\", \"name\": \"Bad\", \"steps\": [{\"id\": \"s1\", \"action\": \"core/no_such_command\"}]}");
        java.nio.file.Files.writeString(notJson, "{\"kind\": ");
        String[] out = new String[1];
        assertEquals(0, capture(() -> cli.execute("validate", good.toString(), "--json"), out));
        Map<String, Object> ok = (Map<String, Object>) com.oneofficeautomation.sdk.JsonLite.parse(out[0].lines().filter(l -> l.startsWith("{")).reduce((a, b) -> b).orElseThrow());
        assertEquals(true, ok.get("ok"));
        assertEquals(1, capture(() -> cli.execute("validate", good.toString(), bad.toString(), notJson.toString(), "--json"), out));
        Map<String, Object> r = (Map<String, Object>) com.oneofficeautomation.sdk.JsonLite.parse(out[0].lines().filter(l -> l.startsWith("{")).reduce((a, b) -> b).orElseThrow());
        assertEquals(false, r.get("ok"));
        List<Map<String, Object>> files = (List<Map<String, Object>>) r.get("files");
        assertEquals(List.of(true, false, false), files.stream().map(f -> f.get("ok")).toList());
        Map<String, Object> problem = ((List<Map<String, Object>>) files.get(1).get("problems")).get(0);
        assertEquals("s1", problem.get("stepId"));
        assertTrue(String.valueOf(problem.get("message")).contains("no_such_command"), String.valueOf(problem));
        assertTrue(String.valueOf(files.get(2).get("problems")).contains("Cannot read the file as JSON"), String.valueOf(files.get(2)));
    }

    /** Colours in the help, when the test runs where picocli thinks there is a terminal. */
    static final String ANSI = "\u001B\\[[0-9;]*m";

    /** Runs with System.out and System.err captured together; returns the exit code. */
    static int capture(Supplier<Integer> run, String[] text) {
        PrintStream out = System.out, err = System.err;
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        PrintStream p = new PrintStream(buf, true, StandardCharsets.UTF_8);
        System.setOut(p);
        System.setErr(p);
        try { return run.get(); }
        finally { System.setOut(out); System.setErr(err); text[0] = buf.toString(StandardCharsets.UTF_8).replaceAll(ANSI, ""); }
    }
}
