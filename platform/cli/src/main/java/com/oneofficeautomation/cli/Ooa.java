package com.oneofficeautomation.cli;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.runner.*;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import com.oneofficeautomation.sdk.PackageRegistry;

import java.math.BigDecimal;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

/**
 * OOA CLI (Java): {@code ooa COMMAND [OPTIONS]}. The commands and their options are declared in {@link CoreCommands}
 * and {@link FullCommands} and read by picocli ({@link OoaCli}); {@code ooa --help} lists them, and
 * {@code ooa COMMAND --help} shows a command's options. The native executable ({@code OoaNative}) has the core ones.
 */
public final class Ooa {
    private Ooa() {}

    static JsonCodec codec() {
        try { return (JsonCodec) Class.forName("com.oneofficeautomation.adapters.jackson.JacksonJsonCodec").getDeclaredConstructor().newInstance(); }
        catch (ReflectiveOperationException | LinkageError e) { return JsonCodec.LITE; }
    }

    static FlowSchemaValidator schemaValidator() {
        try {
            return (FlowSchemaValidator) Class.forName("com.oneofficeautomation.adapters.jackson.NetworkntFlowSchemaValidator")
                    .getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException | LinkageError e) {
            System.err.println("warning: JSON Schema adapter not on classpath; running semantic validation only");
            return FlowSchemaValidator.NONE;
        }
    }

    public static void main(String[] args) {
        plainOutput(System.console() != null);
        System.exit(OoaCli.full().execute(args));
    }

    /**
     * What goes to a file or another program (ooa manifest > commands.json, ooa run from a script) is written as UTF-8:
     * Windows' own character set loses letters and breaks JSON. A person's console window keeps its own.
     */
    static void plainOutput(boolean console) {
        if (console) return;
        System.setOut(new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true, java.nio.charset.StandardCharsets.UTF_8));
        System.setErr(new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.err), true, java.nio.charset.StandardCharsets.UTF_8));
    }

    static int studio(Map<String, String> o) throws Exception {
        Path workspace = Path.of(o.getOrDefault("workspace", Path.of(System.getProperty("user.home"), "OOA Workspace").toString()));
        int port = Integer.parseInt(o.getOrDefault("port", "8710"));
        boolean open = o.containsKey("open");
        // --open (the Start menu's OneAgentStudio): a Studio already on this port is simply shown again
        if (open && StudioOpen.running(port)) {
            System.out.println("OneAgentStudio is already running: opening " + StudioOpen.address(port));
            StudioOpen.browser.accept(StudioOpen.address(port));
            return 0;
        }
        StudioServer studio = new StudioServer(workspace, port, Path.of("../examples/refund")).agentsMd(!o.containsKey("no-agents-md"), null);
        if (o.containsKey("url")) studio.offerUrl(o.get("url"));
        Path home = StudioLock.installHome();
        if (home != null) studio.installedAt(home);
        studio.start();
        // the lock tells this installation's runner to hold an update until Studio is closed (see StudioLock)
        if (home != null) {
            try { StudioLock.write(home, port); }
            catch (java.io.IOException e) { System.out.println("  (Could not write " + home.resolve(StudioLock.FILE) + ": " + e.getMessage() + ")"); }
        }
        if (open) StudioOpen.browser.accept(StudioOpen.address(port));
        Thread.currentThread().join();
        return 0;
    }

    /** Options of a command line this program wrote itself (the Windows service's): --name value, or a switch. */
    static Map<String, String> options(String[] a) {
        Map<String, String> o = new HashMap<>();
        for (int i = 0; i < a.length; i++) if (a[i].startsWith("--")) o.put(a[i].substring(2), i + 1 < a.length && !a[i + 1].startsWith("--") ? a[++i] : "true");
        return o;
    }

    /** Control Room's database and services, opened from the command-line options shared by `control-room` and `server`. */
    record ControlRoomSetup(com.oneofficeautomation.controlroom.ControlRoom cr, com.oneofficeautomation.controlroom.Db db, Path data, String firstPassword, String dbLabel) {}

    /** One CommandCenter data folder: --data, else the folder of earlier versions when it holds a database, else ~/OOA Command Center. */
    static Path dataDir(Map<String, String> o) {
        // Keep using the folder of earlier versions ("OOA Control Room") when it holds a database, so an upgrade never starts empty.
        Path legacy = Path.of(System.getProperty("user.home"), "OOA Control Room");
        Path defaultData = Files.exists(legacy.resolve("controlroom.mv.db")) ? legacy : Path.of(System.getProperty("user.home"), "OOA Command Center");
        return Path.of(o.getOrDefault("data", defaultData.toString()));
    }

    static ControlRoomSetup openControlRoom(Map<String, String> o) throws Exception {
        Path data = dataDir(o);
        Files.createDirectories(data);
        com.oneofficeautomation.controlroom.Db db;
        String label;
        Path dbConfig = o.containsKey("db-config") ? Path.of(o.get("db-config")) : com.oneofficeautomation.controlroom.DbConfig.defaultFile(data);
        if (o.containsKey("db-url")) {
            String pw = o.containsKey("db-password-env") ? System.getenv(o.get("db-password-env")) : "";
            db = new com.oneofficeautomation.controlroom.Db(o.get("db-url"), o.getOrDefault("db-user", ""), pw == null ? "" : pw);
            label = o.get("db-url");
        } else if (Files.exists(dbConfig)) {
            var cfg = com.oneofficeautomation.controlroom.DbConfig.load(dbConfig);
            db = com.oneofficeautomation.controlroom.Db.open(cfg, data, new com.oneofficeautomation.controlroom.Vault(data), false);
            label = cfg.label() + " as " + db.user();
        } else {
            db = com.oneofficeautomation.controlroom.Db.embedded(data);
            label = "embedded H2 in " + data;
        }
        var cr = new com.oneofficeautomation.controlroom.ControlRoom(db, data, FirstPartyPackages.registry(), schemaValidator());
        return new ControlRoomSetup(cr, db, data, cr.bootstrap(), label);
    }

    static void printFirstStart(ControlRoomSetup s) {
        if (s.firstPassword() == null) return;
        System.out.println();
        System.out.println("  First start: sign in as  admin  with the one-time password  " + s.firstPassword());
        System.out.println("  You will be asked to choose a new password. This password is shown only once.");
    }

    /** Forgotten password: prints a new one-time password for the user (default admin). The server must be stopped first. */
    static int resetAdmin(Map<String, String> o) throws Exception {
        String user = o.getOrDefault("user", "admin");
        ControlRoomSetup s;
        try { s = openControlRoom(o); }
        catch (Exception e) {
            System.err.println("Cannot open One CommandCenter database. Stop ONEOFFICEAUTOMATION first (Ctrl+C in its window), then run this again.");
            System.err.println("  (" + e.getMessage() + ")");
            return 2;
        }
        try {
            if (s.firstPassword() != null) {
                printFirstStart(s);
                return 0;
            }
            String temp;
            try { temp = s.cr().recoverUser(user); }
            catch (OoaException e) {
                System.err.println(e.getMessage() + ". Users in " + s.dbLabel() + ":");
                for (Map<String, Object> u : s.cr().userNames()) System.err.println("  " + u.get("username") + "  (" + u.get("role") + (Boolean.TRUE.equals(u.get("enabled")) ? "" : ", disabled") + ")");
                return 1;
            }
            System.out.println("Password reset for '" + user + "' in " + s.dbLabel() + ".");
            System.out.println();
            System.out.println("  Sign in as  " + user + "  with the one-time password  " + temp);
            System.out.println("  You will be asked to choose a new password. This password is shown only once.");
            return 0;
        } finally { s.db().close(); }
    }

    /**
     * ooa vault rekey: with One CommandCenter stopped, re-encrypts every stored secret with a new master key taken
     * from an environment variable, for a key kept outside the data folder (OOA_MASTER_KEY or a key store), which the
     * console's Rotate cannot change. The new key is never printed.
     */
    static int vaultRekey(Map<String, String> o) throws Exception {
        String var = o.get("new-key-env");
        String value = var == null ? null : System.getenv(var);
        if (value == null || value.isBlank()) {
            System.err.println("Put the new key (32 random bytes, Base64) in the environment variable " + var + " first, e.g. in PowerShell:");
            System.err.println("  $b = New-Object byte[] 32; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); $env:" + var + " = [Convert]::ToBase64String($b)");
            return 1;
        }
        byte[] key;
        try { key = java.util.Base64.getDecoder().decode(value.trim()); }
        catch (IllegalArgumentException e) { System.err.println("The new key in " + var + " is not Base64."); return 1; }
        if (key.length != 32) { System.err.println("The new key must be 32 bytes (44 Base64 characters); it is " + key.length + "."); return 1; }
        ControlRoomSetup s;
        try { s = openControlRoom(o); }
        catch (Exception e) {
            System.err.println("Cannot open One CommandCenter database. Stop One CommandCenter first, then run this again.");
            System.err.println("  (" + e.getMessage() + ")");
            return 2;
        }
        try {
            String source = s.cr().vault.keySource;
            Map<String, Object> r = s.cr().vaultAdmin.rekey(key);
            System.out.println("Re-encrypted " + r.get("re_encrypted") + " stored values with the new key (fingerprint " + r.get("key_fingerprint") + ").");
            if (Boolean.TRUE.equals(r.get("key_file"))) System.out.println("The key file holds the new key; the old one is kept next to it as master.key.old-<time>.");
            else {
                System.out.println("Now replace the old key where it is kept (" + source + ") with the new one from " + var + ",");
                System.out.println("then start One CommandCenter. Until then it cannot read its secrets.");
            }
            return 0;
        } catch (OoaException e) {
            System.err.println(e.getMessage());
            return 1;
        } finally { s.db().close(); }
    }

    static int controlRoom(Map<String, String> o) throws Exception {
        System.setProperty("ooa.process", "server");   // a real server: modules may start their services (DocFlow, item 9 of 13 Nov 2026)
        int port = Integer.parseInt(o.getOrDefault("port", "8720"));
        String host = o.getOrDefault("host", "127.0.0.1");
        ControlRoomSetup s = openControlRoom(o);
        var server = new com.oneofficeautomation.controlroom.ControlRoomServer(s.cr(), host, port);
        String tls = useTls(server, s);
        server.start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> { server.stop(); s.db().close(); }));
        System.out.println("ONEOFFICEAUTOMATION One CommandCenter is running.");
        System.out.println("  Open:     " + (server.https() ? "https://" : "http://") + (host.equals("0.0.0.0") ? "localhost" : host) + ":" + port);
        System.out.println("  Database: " + s.dbLabel());
        System.out.println("  Vault key: " + s.cr().vault.keySource);
        if (tls != null) System.out.println("  HTTPS:    " + tls);
        if (!host.equals("127.0.0.1") && !host.equals("localhost") && !server.https())
            System.out.println("  WARNING: listening on " + host + " without TLS; set up HTTPS (ooa tls) or a reverse proxy before other machines use it.");
        printFirstStart(s);
        System.out.println("  Press Ctrl+C to stop.");
        Thread.currentThread().join();
        return 0;
    }

    /**
     * One-step start for a developer machine: Control Room at /, Studio at /studio/ (this computer only) and a Bot Agent
     * for this computer, all in one process on one port. The local agent registers itself on first start.
     */
    static int server(Map<String, String> o) throws Exception {
        System.setProperty("ooa.process", "server");   // a real server: modules may start their services (DocFlow, item 9 of 13 Nov 2026)
        int port = Integer.parseInt(o.getOrDefault("port", "8720"));
        String host = o.getOrDefault("host", "127.0.0.1");
        Path workspace = Path.of(o.getOrDefault("workspace", Path.of(System.getProperty("user.home"), "OOA Workspace").toString()));
        ControlRoomSetup s = openControlRoom(o);
        var server = new com.oneofficeautomation.controlroom.ControlRoomServer(s.cr(), host, port);
        String tls = useTls(server, s);
        String localUrl = server.internalUrl();   // with HTTPS: a 127.0.0.1-only listener for this machine's runner and Studio
        var studio = new StudioServer(workspace, port, Path.of("../examples/refund"));
        // AGENTS.md for coding assistants (Phase 1.8): One CommandCenter is in this process, so its setting is known now
        studio.agentsMd(true, s.cr().platform.intSetting("studio_agents_md") == 1);
        server.mount("/studio", studio.mountedAt("/studio", localUrl));
        server.start();
        Path agentConfig = o.containsKey("agent-config") ? Path.of(o.get("agent-config")) : localAgentConfig(s.data());
        Path agentWorkspace = Path.of(o.getOrDefault("agent-workspace", Path.of(System.getProperty("user.home"), "OOA Agent Workspace").toString()));
        com.oneofficeautomation.agent.Agent agent = o.containsKey("no-agent") ? null : startLocalAgent(s.cr(), localUrl, agentConfig, agentWorkspace);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> { if (agent != null) agent.stop(); server.stop(); s.db().close(); }));
        String open = (server.https() ? "https" : "http") + "://localhost:" + port;
        System.out.println("ONEOFFICEAUTOMATION is running.");
        System.out.println("  Open:              " + open);
        System.out.println("  One CommandCenter: " + open + "/");
        System.out.println("  Private workspace: " + open + "/studio/   (Automation > Private; this computer only)");
        System.out.println("  OneRunner:        " + (agent == null ? "not started (--no-agent)" : "this computer, connected"));
        System.out.println("  My Workspace:      " + studio.workspaceRoot());
        System.out.println("  Database:          " + s.dbLabel());
        if (tls != null) System.out.println("  HTTPS:             " + tls);
        if (!host.equals("127.0.0.1") && !host.equals("localhost") && !server.https())
            System.out.println("  WARNING: One CommandCenter listens on " + host + " without TLS; set up HTTPS (ooa tls) or a reverse proxy before other machines use it.");
        printFirstStart(s);
        System.out.println("  Press Ctrl+C (or close this window) to stop everything.");
        if (!o.containsKey("no-browser")) openBrowser(open);
        Thread.currentThread().join();
        return 0;
    }

    /** Turns HTTPS on when config/ooa-tls.properties exists in the data folder; returns a one-line description, or null. */
    static String useTls(com.oneofficeautomation.controlroom.ControlRoomServer server, ControlRoomSetup s) {
        Path f = com.oneofficeautomation.controlroom.TlsConfig.defaultFile(s.data());
        if (!Files.exists(f)) return null;
        var cfg = com.oneofficeautomation.controlroom.TlsConfig.load(f);
        server.tls(cfg.sslContext(s.cr().vault));
        Map<String, Object> d = cfg.describe(s.cr().vault);
        return "on (" + d.get("subject") + ", valid until " + String.valueOf(d.get("valid_until")).substring(0, 10) + (Boolean.TRUE.equals(d.get("self_signed")) ? ", self-signed" : "") + ")";
    }

    /**
     * The registration of this computer's runner with One CommandCenter of a data folder: one file per data folder, so
     * One CommandCenter installations on other data folders (tests, a second install) never overwrite it and make it register again.
     * The file of earlier versions (local-agent.json, shared by all) is taken over by the data folder whose Command
     * Center it belongs to (startLocalAgent checks that).
     */
    static Path localAgentConfig(Path data) {
        Path dir = Path.of(System.getProperty("user.home"), ".ooa-agent");
        String id = sha12(data.toAbsolutePath().normalize().toString().toLowerCase(Locale.ROOT));
        return dir.resolve("local-agent-" + id + ".json");
    }

    private static String sha12(String s) {
        try { return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8))).substring(0, 12); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    /**
     * Registers this computer once (its own config file, so a separately registered agent is never touched) and runs the
     * agent. A registration this One CommandCenter still knows is kept even when its address changed (another port): only
     * the address in the file is updated, so restarting on another port does not add a runner.
     */
    @SuppressWarnings("unchecked")
    static com.oneofficeautomation.agent.Agent startLocalAgent(com.oneofficeautomation.controlroom.ControlRoom cr, String url, Path config, Path workspace) throws Exception {
        // the shared file of earlier versions: kept when it is this One CommandCenter's runner
        Path legacy = config.resolveSibling("local-agent.json");
        if (!Files.exists(config) && !config.equals(legacy) && Files.exists(legacy) && knownTo(cr, legacy)) Files.copy(legacy, config);
        boolean registered = Files.exists(config) && knownTo(cr, config);
        if (registered) {
            Map<String, Object> c = new LinkedHashMap<>((Map<String, Object>) JsonLite.parse(Files.readString(config)));
            if (!url.equals(c.get("url"))) { c.put("url", url); Files.writeString(config, JsonLite.write(c)); }
        }
        if (!registered) com.oneofficeautomation.agent.Agent.register(url, cr.localRegistrationKey(), com.oneofficeautomation.agent.Agent.hostname() + " (this computer)", config);
        var agent = new com.oneofficeautomation.agent.Agent(config, workspace);
        Thread t = new Thread(agent::run, "ooa-local-agent");
        t.setDaemon(true);
        t.start();
        return agent;
    }

    /** Whether a runner registration file is one this One CommandCenter knows (its device and secret). */
    @SuppressWarnings("unchecked")
    static boolean knownTo(com.oneofficeautomation.controlroom.ControlRoom cr, Path config) {
        try {
            Map<String, Object> c = (Map<String, Object>) JsonLite.parse(Files.readString(config));
            return cr.device((String) c.get("device_id"), (String) c.get("secret")) != null;
        } catch (Exception e) { return false; }
    }

    static void openBrowser(String url) {
        try {
            if (java.awt.Desktop.isDesktopSupported() && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.BROWSE))
                java.awt.Desktop.getDesktop().browse(java.net.URI.create(url));
            else if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win"))
                new ProcessBuilder(com.oneofficeautomation.sdk.WindowsTools.path("rundll32"), "url.dll,FileProtocolHandler", url).start();
        } catch (Exception | LinkageError e) { System.out.println("  (Open " + url + " in your browser.)"); }
    }

    /** A runner command (register, start, network, move, diagnose, install-task, uninstall-task). */
    static int agent(String verb, Map<String, String> o) throws Exception {
        Path config = Path.of(o.getOrDefault("config", com.oneofficeautomation.agent.Agent.defaultConfig().toString()));
        switch (verb) {
            case "register" -> {
                if (o.containsKey("keep-existing")) {
                    Map<String, Object> kept = com.oneofficeautomation.agent.Agent.existingRegistration(o.get("url"), config);
                    if (kept != null) {
                        System.out.println("Already registered as runner '" + kept.get("name") + "' (" + kept.get("device_id") + "); the registration is kept.");
                        return 0;
                    }
                }
                if (o.get("key") == null || o.get("key").isBlank())
                    throw new OoaException("CLI.BAD_INPUT", "A registration key is needed: this computer has no registration One CommandCenter accepts", "Create one in One CommandCenter > Runners > Register a runner, and pass it with --key.");
                Map<String, Object> r = com.oneofficeautomation.agent.Agent.register(o.get("url"), o.get("key"), o.get("name"), config, o.containsKey("ca") ? Path.of(o.get("ca")) : null,
                    o.get("proxy"), o.get("proxy-user"), proxyPassword(o));
                System.out.println("Registered runner '" + r.get("name") + "' (" + r.get("device_id") + "). Credentials saved to " + r.get("config"));
                System.out.println("Start the agent with:  ooa agent start");
                return 0;
            }
            case "start" -> {
                Path ws = Path.of(o.getOrDefault("workspace", Path.of(System.getProperty("user.home"), "OOA Agent Workspace").toString()));
                var agent = new com.oneofficeautomation.agent.Agent(config, ws);
                Runtime.getRuntime().addShutdownHook(new Thread(agent::stop));
                com.oneofficeautomation.agent.Supervisor.endWithSupervisor(agent::stop);
                agent.run();
                return 0;
            }
            case "supervise" -> {
                // RU-057: the sign-in task starts this; it starts the runner, logs what it prints and starts it again when it stops
                List<String> cmd = new ArrayList<>();
                cmd.add(ProcessHandle.current().info().command().orElse(Path.of(System.getProperty("java.home"), "bin", "java").toString()));
                for (String arg : java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments())
                    if (!arg.startsWith("-D" + com.oneofficeautomation.agent.Supervisor.PID_PROPERTY + "=")) cmd.add(arg);
                cmd.addAll(List.of("-cp", System.getProperty("java.class.path"), Ooa.class.getName(), "agent", "start", "--config", config.toString()));
                if (o.containsKey("workspace")) cmd.addAll(List.of("--workspace", o.get("workspace")));
                var s = new com.oneofficeautomation.agent.Supervisor(cmd, config.toAbsolutePath().getParent());
                System.out.println("Runner log: " + s.logFile());
                return s.run();
            }
            case "network" -> {
                // proxy and trusted certificate of a registered runner; with no option, shows them
                Map<String, Object> r = com.oneofficeautomation.agent.Agent.network(config, o.get("proxy"), o.get("proxy-user"), proxyPassword(o), o.containsKey("ca") ? Path.of(o.get("ca")) : null);
                System.out.println("Proxy:       " + r.get("proxy") + (String.valueOf(r.get("proxy_user")).isEmpty() ? "" : " (signs in as " + r.get("proxy_user") + ")"));
                System.out.println("Trusted CA:  " + (String.valueOf(r.get("ca")).isEmpty() ? "Java's and Windows' certificate authorities" : r.get("ca") + ", plus Java's and Windows' authorities"));
                System.out.println("Restart the runner for a change to take effect.");
                return 0;
            }
            case "move" -> {
                // One CommandCenter moved (new server, cloud) with its data: keep this runner's registration
                String old = com.oneofficeautomation.agent.Agent.moveTo(config, o.get("url"), o.containsKey("ca") ? Path.of(o.get("ca")) : null);
                System.out.println("This runner now uses " + o.get("url") + " (was " + old + "). Restart the runner for it to take effect.");
                return 0;
            }
            case "diagnose" -> {
                // why this runner cannot reach or work with its One CommandCenter
                int fails = 0;
                for (var l : com.oneofficeautomation.agent.Diagnose.run(config, Path.of(o.getOrDefault("workspace", Path.of(System.getProperty("user.home"), "OOA Agent Workspace").toString())))) {
                    System.out.printf("%-5s %-18s %s%n", l.level(), l.what(), l.detail());
                    if (l.level().equals("FAIL")) fails++;
                }
                System.out.println(fails == 0 ? "No problems found." : fails + " problem(s) found.");
                return fails;
            }
            case "install-task" -> { return WindowsService.installTask(o); }
            case "uninstall-task" -> { return WindowsService.uninstallTask(); }
            case "autologon" -> { return com.oneofficeautomation.agent.AutoLogon.run(o, System.out); }   // G49
            case "sessions" -> { return com.oneofficeautomation.agent.ServerSessions.run(o, System.out); }   // G50
            default -> throw new IllegalArgumentException("Unknown runner command " + verb);
        }
    }

    /** The proxy password from --proxy-password-env VAR (never on the command line itself). */
    static String proxyPassword(Map<String, String> o) {
        if (!o.containsKey("proxy-password-env")) return null;
        String v = System.getenv(o.get("proxy-password-env"));
        if (v == null) throw new OoaException("AGENT.PROXY_PASSWORD", "The environment variable " + o.get("proxy-password-env") + " is not set", "Set the environment variable that holds the proxy password, then start again.");
        return v;
    }

    static int manifest(boolean summary) {
        List<Map<String, Object>> ms = FirstPartyPackages.registry().allManifests();
        if (summary) for (Map<String, Object> m : ms) {
            List<Object> ids = new ArrayList<>();
            for (Object a : (List<?>) m.get("actions")) ids.add(((Map<?, ?>) a).get("id"));
            System.out.println(m.get("id") + "@" + m.get("version") + ": " + ids);
        }
        else System.out.println(codec().write(ms, true));
        return 0;
    }

    /** The action catalog (ActionCatalog, contract section 17): printed, or written to a file with "
" line ends. */
    static int catalog(String out) throws java.io.IOException {
        String text = com.oneofficeautomation.sdk.ActionCatalog.jsonl(FirstPartyPackages.registry().allManifests());
        if (out == null) printUtf8(System.out, text);
        else {
            Files.writeString(CliFiles.path(out), text, java.nio.charset.StandardCharsets.UTF_8);
            System.out.println("Wrote " + out + ": " + text.lines().count() + " lines.");
        }
        return 0;
    }

    /** RU-007: the catalog is UTF-8 JSON Lines even when redirected to a file on Windows, whose console code page is not UTF-8. */
    static void printUtf8(java.io.PrintStream out, String text) {
        byte[] b = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        out.write(b, 0, b.length);
        out.flush();
    }

    static int validate(String[] files) throws Exception { return validate(files, false); }

    /**
     * Checks automation files; with json (Phase 4.1c, for scripts and coding agents) prints one JSON object
     * {ok, files: [{file, ok, problems: [{stepId, path, message, suggestedFix, ...}]}]}. A file that cannot be read or is
     * not JSON is reported as a problem of that file. Exit code 1 when any file has problems.
     */
    @SuppressWarnings("unchecked")
    static int validate(String[] files, boolean json) throws Exception {
        FlowValidator v = new FlowValidator(FirstPartyPackages.registry(), schemaValidator());
        int bad = 0;
        List<Object> report = new ArrayList<>();
        for (String f : files) {
            List<Map<String, Object>> problems;
            if (json) {
                try { problems = validateOne(v, f); }
                catch (java.io.IOException | RuntimeException e) {
                    problems = List.of(Map.of("path", "$", "message", "Cannot read the file as JSON: " + e.getMessage(), "suggestedFix", "Check that the file exists and is a whole JSON document."));
                }
            } else problems = validateOne(v, f);
            bad += problems.size();
            if (json) {
                Map<String, Object> one = new LinkedHashMap<>();
                one.put("file", f); one.put("ok", problems.isEmpty()); one.put("problems", problems);
                report.add(one);
                continue;
            }
            System.out.println(f + ": " + (problems.isEmpty() ? "OK" : problems.size() + " problem(s)"));
            for (Map<String, Object> p : problems) {
                Object loc = p.get("stepId") != null ? p.get("stepId") : p.get("path");
                System.out.println("  [" + loc + "] " + p.get("message") + (p.get("suggestedFix") != null ? "  -> " + p.get("suggestedFix") : ""));
            }
        }
        if (json) System.out.println(JsonLite.write(Map.of("ok", bad == 0, "files", report)));
        return bad == 0 ? 0 : 1;
    }

    /** One file's problems; RU-021: a form, workflow, document type, object repository or skill is named as such, not read as an agent. */
    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> validateOne(FlowValidator v, String f) throws java.io.IOException {
        String text = CliFiles.read(f);
        Object content = f.toLowerCase(java.util.Locale.ROOT).endsWith(".json") ? codec().parse(text) : null;
        String kind = CliFiles.notAnAgent(f, content);
        if (kind != null)
            return List.of(Map.of("path", "$", "message", "This file is " + kind + ", not an agent; ooa validate checks agent files (*.flow.json) only",
                    "suggestedFix", "Give agent files (*.flow.json); other items are checked by OneAgentStudio when they are opened and saved."));
        if (!(content instanceof Map<?, ?>))
            return List.of(Map.of("path", "$", "message", "The file is not a JSON object, so it is not an agent", "suggestedFix", "Give agent files (*.flow.json)."));
        return v.validate((Map<String, Object>) content);
    }

    @SuppressWarnings("unchecked")
    static int run(String file, List<String> inputValues) throws Exception {
        JsonCodec json = codec();
        Map<String, Object> flow = (Map<String, Object>) json.parse(CliFiles.read(file));   // RU-020: /c/... paths and a clear message
        Map<String, Object> inputs = new LinkedHashMap<>();
        for (String kv : inputValues) {
            int eq = kv.indexOf('=');
            if (eq < 0) throw new OoaException("CLI.BAD_INPUT", "--input expects key=value, got '" + kv + "'", "Write each input as --input name=value.");
            String raw = kv.substring(eq + 1);
            Object val;
            try { val = json.parse(raw); } catch (RuntimeException e) { val = raw; }
            inputs.put(kv.substring(0, eq), val);
        }
        // Credential inputs ({"$credential": "folder/credential/attribute"}) are read from OOA_SECRET_... variables, as in OneAgentStudio.
        Runner runner = Runner.builder(FirstPartyPackages.registry()).sink(new EventSink.ConsoleSink(false)).service("vault", new EnvVault())
                .schemaValidator(schemaValidator()).workDir(Path.of(".")).build();
        RunResult r = runner.run(flow, inputs);
        System.out.println(json.write(r.toMap(), true));
        return r.ok() ? 0 : 2;
    }

    @SuppressWarnings("unchecked")
    static int conformance(Path dir) throws Exception {
        PackageRegistry reg = FirstPartyPackages.registry();
        CredentialVault vault = new CredentialVault.InMemory().put("test", "app", "password", "s3cr3t");
        List<Path> cases;
        try (Stream<Path> s = Files.list(dir)) { cases = s.filter(p -> p.toString().endsWith(".json")).sorted().toList(); }
        int passed = 0;
        List<String> failures = new ArrayList<>();
        for (Path c : cases) {
            Map<String, Object> tc = (Map<String, Object>) JsonLite.parse(Files.readString(c));
            Path work = Files.createTempDirectory("ooa-conf");
            Runner.Builder rb = Runner.builder(reg).service("vault", vault).workDir(work).schemaValidator(schemaValidator());
            // shared values ($global) a case gives its run
            if (tc.get("globals") instanceof Map<?, ?> g) rb.service("global_values", (java.util.function.Supplier<Object>) () -> g);
            Runner runner = rb.build();
            RunResult r = runner.run((Map<String, Object>) tc.get("flow"), (Map<String, Object>) tc.get("inputs"));
            Map<String, Object> exp = (Map<String, Object>) tc.get("expect");
            List<String> why = new ArrayList<>();
            if (!Objects.equals(exp.get("status"), r.status())) why.add("status " + r.status() + " != " + exp.get("status") + " " + r.error());
            if (exp.containsKey("outputs")) {
                Object got = norm(JsonLite.parse(JsonLite.write(r.toMap().get("outputs"))));
                if (!Objects.equals(got, norm(exp.get("outputs")))) why.add("outputs " + JsonLite.write(got) + " != " + JsonLite.write(exp.get("outputs")));
            }
            if (exp.containsKey("errorCode") && (r.error() == null || !exp.get("errorCode").equals(r.error().get("code"))))
                why.add("errorCode " + (r.error() == null ? null : r.error().get("code")) + " != " + exp.get("errorCode"));
            if (exp.containsKey("errorStepId") && (r.error() == null || !exp.get("errorStepId").equals(r.error().get("stepId"))))
                why.add("errorStepId " + (r.error() == null ? null : r.error().get("stepId")) + " != " + exp.get("errorStepId"));
            String name = c.getFileName().toString().replace(".json", "");
            if (why.isEmpty()) { passed++; System.out.println("PASS " + name); }
            else { failures.add(name); System.out.println("FAIL " + name + ": " + String.join("; ", why)); }
        }
        System.out.println(passed + "/" + cases.size() + " conformance cases passed");
        return failures.isEmpty() ? 0 : 1;
    }

    /** Numbers compare by value (2.20 == 2.2). */
    static Object norm(Object v) {
        if (v instanceof BigDecimal d) return d.signum() == 0 ? BigDecimal.ZERO : d.stripTrailingZeros();
        if (v instanceof Map<?, ?> m) { Map<Object, Object> o = new LinkedHashMap<>(); m.forEach((k, x) -> o.put(k, norm(x))); return o; }
        if (v instanceof List<?> l) { List<Object> o = new ArrayList<>(); for (Object x : l) o.add(norm(x)); return o; }
        return v;
    }
}
