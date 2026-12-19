package com.oneofficeautomation.cli;

import java.nio.file.Path;

/**
 * The commands of the full install (bin\ooa.bat): the servers, runners, database, HTTPS, backups, services and
 * toolkits. The vendor build adds making licenses and signing releases.
 */
final class FullCommands {
    private FullCommands() { }

    static final String DATA = "One CommandCenter data folder (default: ~/OOA Command Center).";

    static void add(OoaCli c) {
        database(c.command("server", "Start everything on this computer: One CommandCenter, OneAgentStudio (/studio) and a runner.", a -> Ooa.server(a.o()))
            .number("--port", "N", "The port (default 8720).")
            .opt("--host", "HOST", "The address to listen on (default 127.0.0.1, this computer only).")
            .opt("--workspace", "DIR", "OneAgentStudio's workspace (default: ~/OOA Workspace).")
            .flag("--no-agent", "Do not start the runner for this computer.")
            .flag("--no-browser", "Do not open the browser.")
            .opt("--agent-config", "FILE", "The local runner's registration (default: one file per data folder in ~/.ooa-agent).")
            .opt("--agent-workspace", "DIR", "The local runner's workspace (default: ~/OOA Agent Workspace)."));
        c.command("studio", "Start OneAgentStudio on its own (http://localhost:8710).", a -> Ooa.studio(a.o()))
            .opt("--workspace", "DIR", "The workspace (default: ~/OOA Workspace).")
            .number("--port", "N", "The port (default 8710).")
            .flag("--open", "Open the browser at OneAgentStudio; when it is running already, only open the browser.")
            .opt("--url", "URL", "The One CommandCenter address to offer when connecting (default: the last one used, else this computer's runner's).")
            .flag("--no-agents-md", "Do not write AGENTS.md and CLAUDE.md for coding assistants into the workspace.");
        database(c.command("control-room", "Start One CommandCenter (http://localhost:8720).", a -> Ooa.controlRoom(a.o()))
            .number("--port", "N", "The port (default 8720).")
            .opt("--host", "HOST", "The address to listen on (default 127.0.0.1; 0.0.0.0 for other machines, with HTTPS)."));
        database(c.command("reset-admin", "Print a new one-time password for a user who forgot theirs. Stop the server first.", a -> Ooa.resetAdmin(a.o()))
            .opt("--user", "NAME", "The user (default admin)."));

        c.group("agent", "Register and run a runner (OneRunner) on this computer.");
        network(c.command("agent register", "Register this computer as a runner with One CommandCenter.", a -> Ooa.agent("register", a.o()))
            .required("--url", "URL", "One CommandCenter, such as https://commandcenter:8720.")
            .opt("--key", "KEY", "A registration key (Runners > Register a runner); not needed with --keep-existing when the registration is kept.")
            .opt("--name", "NAME", "The runner's name (default: this computer's name).")
            .flag("--keep-existing", "Keep this computer's registration with the same One CommandCenter when it still works (setup run again).")
            .opt("--config", "FILE", "Where the registration is saved (default: ~/.ooa-agent/agent.json)."));
        c.command("agent start", "Run the registered runner until stopped.", a -> Ooa.agent("start", a.o())).opt("--config", "FILE", "The registration.")
            .opt("--workspace", "DIR", "The runner's workspace (default: ~/OOA Agent Workspace).");
        // the sign-in task runs this (RU-057); without it here the command line refused it and the task stopped at once
        c.command("agent supervise", "Run the runner and start it again when it stops; what it prints goes to logs\\runner.log beside its registration.",
                a -> Ooa.agent("supervise", a.o())).opt("--config", "FILE", "The registration.")
            .opt("--workspace", "DIR", "The runner's workspace (default: ~/OOA Agent Workspace).");
        network(c.command("agent network", "Show or change the runner's proxy and trusted certificate.", a -> Ooa.agent("network", a.o()))
            .opt("--config", "FILE", "The registration."));
        c.command("agent move", "Point the runner at One CommandCenter's new address, keeping its registration.", a -> Ooa.agent("move", a.o()))
            .required("--url", "URL", "The new address.").opt("--ca", "FILE", "The certificate to trust for it.").opt("--config", "FILE", "The registration.");
        c.command("agent diagnose", "Find why the runner cannot reach or work with its One CommandCenter.", a -> Ooa.agent("diagnose", a.o()))
            .opt("--config", "FILE", "The registration.").opt("--workspace", "DIR", "The runner's workspace.");
        c.command("agent install-task", "Start the runner when you sign in to Windows (for runners that need a desktop).", a -> Ooa.agent("install-task", a.o()))
            .opt("--config", "FILE", "The registration.").opt("--workspace", "DIR", "The runner's workspace.");
        c.command("agent uninstall-task", "Stop starting the runner at sign-in.", a -> Ooa.agent("uninstall-task", a.o()));
        c.command("agent autologon", "Let Windows sign the runner's user in by itself after a restart (as administrator; the password stays a protected Windows secret).",
                a -> Ooa.agent("autologon", a.o()))
            .opt("--user", "NAME", "The Windows account, NAME or DOMAIN\\NAME.").opt("--domain", "DOMAIN", "Its domain, when not in --user.")
            .opt("--password-env", "VAR", "An environment variable holding the password (never typed on the command line).")
            .flag("--off", "Stop signing in by itself and remove the stored password.").flag("--status", "Show whether it is on, and for whom.");
        c.command("agent sessions", "Windows Server: open a session for each robot account, each with its own runner, so the server takes several screen runs at once.",
                a -> Ooa.agent("sessions", a.o()))
            .required("--users", "LIST", "The robot accounts, separated by commas.")
            .opt("--password-env-prefix", "PREFIX", "Environment variables holding the passwords: PREFIX + account name in capitals (default OOA_SESSION_PW_).")
            .opt("--width", "PIXELS", "Screen width of each session (default 1920).").opt("--height", "PIXELS", "Screen height (default 1080).")
            .flag("--check", "Only show which accounts are signed in.").flag("--watch", "Keep checking every minute and open a session again when one is gone.");

        c.group("db", "Set up and look after One CommandCenter database (docs/infrastructure/05-databases.md).");
        db(c, "configure", "Save the database settings: SQL Server or PostgreSQL, the server and the accounts.")
            .opt("--engine", "ENGINE", "sqlserver (default) or postgresql.")
            .opt("--host", "HOST", "The database server.")
            .number("--port", "N", "Its port (default 1433, or 5432 for PostgreSQL).")
            .opt("--instance", "NAME", "A named SQL Server instance.")
            .opt("--database", "NAME", "The database (default ooa_command_center).")
            .opt("--user", "NAME", "The runtime account the server signs in with.")
            .opt("--setup-user", "NAME", "The account that creates and upgrades the schema.")
            .flag("--windows-auth", "Sign in to SQL Server with Windows (the service account, or a gMSA).")
            .opt("--windows-login", "DOMAIN\\NAME", "The Windows account, for the rights script.")
            .opt("--tls", "MODE", "Encrypted connection: required (default) or off.")
            .opt("--tls-ca", "FILE", "The certificate to trust for the database server.")
            .flag("--trust-any-certificate", "Accept any server certificate (tests only).")
            .number("--pool-max", "N", "Connections at most (default 20).")
            .number("--timeout-seconds", "N", "How long to wait for a connection (default 30).");
        db(c, "set-password", "Store a database password, encrypted with the vault key.")
            .flag("--setup", "The setup account's password, not the runtime account's.")
            .opt("--from-env", "VAR", "Read it from this environment variable instead of asking.");
        db(c, "test", "Connect with the runtime account and report the version, encryption and rights.");
        db(c, "init", "Create the database and schema, and give the runtime account its rights.");
        db(c, "migrate", "Upgrade the schema after an update.");
        db(c, "script", "Print the schema SQL for a database administrator.").opt("--engine", "ENGINE", "sqlserver, postgresql or h2.");
        db(c, "copy", "Copy the data of a built-in (H2) One CommandCenter into the configured database.")
            .required("--from", "DIR", "The data folder of the built-in One CommandCenter.")
            .flag("--replace", "Delete the rows already there first.");

        if (LicenseCommand.vendorBuild()) {
            c.command("license ui", "Open the license tool (vendor build).", a -> LicenseCommand.vendor("ui", a.pos())).passThrough("ARGS", "--key FILE");
            c.command("license keygen", "Make the vendor key pair (vendor build).", a -> LicenseCommand.vendor("keygen", a.pos())).passThrough("ARGS", "--out DIR");
            c.command("license issue", "Make a signed license file (vendor build).", a -> LicenseCommand.vendor("issue", a.pos()))
                .passThrough("ARGS", "--key FILE --customer NAME --expires YYYY-MM-DD [seats] --out FILE");
            c.command("license sync", "Sign the licenses portal's approved requests on this PC and upload the files (vendor build).", a -> LicenseCommand.vendor("sync", a.pos()))
                .passThrough("ARGS", "--register [--device FILE] | --portal URL [--key FILE] [--device FILE] [--yes] [--dry-run]");
            c.command("release sign", "Sign a release folder's manifest (vendor build).", a -> ReleaseCommand.sign(a.o()))
                .required("--dir", "DIR", "The release folder.").required("--version", "V", "The release version.")
                .required("--key", "FILE", "The vendor private key.").opt("--out", "FILE", "The manifest to write.")
                .opt("--requires", "RULES", "Who may download each file: PATTERN=RULE pairs separated by ; (rules: public, any-licence, edition:NAME, feature:CODE; default any-licence).");
            c.command("release templates", "Make the signed template catalogue from a folder of templates (vendor build).", a -> ReleaseCommand.templates(a.o()))
                .required("--dir", "DIR", "The folder with one folder per template (template.json and its agents).")
                .required("--key", "FILE", "The vendor private key.").required("--out", "FILE", "The catalogue to write (templates.json).");
        }

        c.command("release page", "Write the public releases page from a repository's GitHub releases.", a -> ReleasePage.run(a.o()))
            .required("--repo", "OWNER/NAME", "The release repository on GitHub (OWNER/NAME; ours is the organisation's OneOfficeAutomation-Customer-Build).")
            .required("--out", "DIR", "Where to write index.html and releases.json.")
            .opt("--token-env", "VAR", "The environment variable with a GitHub token (for a private repository).")
            .opt("--api", "URL", "The GitHub API address (default https://api.github.com).");

        c.group("region", "Run the SaaS service: a region with its tenants (docs/infrastructure/09-saas-and-multi-region-operations.md).");
        c.command("region start", "Start a region: every tenant on one port, the host name picking the tenant.", a -> RegionCommand.start(a.o()))
            .opt("--data", "DIR", "The region's data folder, with config/ooa-region.properties.")
            .opt("--host", "HOST", "The address to listen on (default 0.0.0.0; TLS ends at the load balancer).")
            .number("--port", "N", "The port (default 8720).");
        c.command("region token", "Make an operator or directory token, and the SHA-256 for the settings file.", a -> RegionCommand.token());
        c.group("region tenant", "The region's tenants, through its operator API.");
        for (String verb : new String[] {"list", "create", "seats", "suspend", "resume", "delete"}) {
            OoaCli.Cmd t = c.command("region tenant " + verb, switch (verb) {
                    case "list" -> "List the region's tenants.";
                    case "create" -> "Make a tenant and print its first administrator's one-time password.";
                    case "seats" -> "Change a tenant's seats (none: no limit).";
                    case "suspend" -> "Stop a tenant: its people and runners are refused, its data stays.";
                    case "resume" -> "Start a suspended tenant again.";
                    default -> "Delete a suspended tenant with all its data, for good.";
                }, a -> RegionCommand.tenant(verb, a.o(), a.pos()))
                .required("--url", "URL", "The region's own address, such as https://in.example.com.")
                .required("--token-env", "VAR", "The environment variable with the operator token.");
            if (verb.equals("create")) t.required("--slug", "NAME", "The address name: NAME.REGION-DOMAIN.").required("--name", "COMPANY", "The customer's name.")
                .opt("--admin-email", "ADDRESS", "The customer administrator's e-mail address.").opt("--seats", "KIND=N,...", "Seats, such as developer=2,unattended_runner=5.");
            else if (verb.equals("seats")) t.param("NAME", "The tenant's address name.", "1").opt("--seats", "KIND=N,...", "Seats, such as developer=2,unattended_runner=5; leave out for no limit.");
            else if (!verb.equals("list")) t.param("NAME", "The tenant's address name.", "1");
        }
        c.command("region tenant import", "Move an on-premises One CommandCenter into a tenant, from the file ooa tenant export wrote.",
                a -> TenantCommand.importInto(a.o(), a.pos()))
            .param("NAME", "The tenant's address name (made when there is none; one that exists must still be empty).", "1")
            .required("--file", "FILE", "The move file.")
            .required("--password-env", "VAR", "The environment variable with the move file's passphrase.")
            .required("--url", "URL", "The region's own address, such as https://in.example.com.")
            .required("--token-env", "VAR", "The environment variable with the operator token.")
            .opt("--name", "COMPANY", "The customer's name, for a new tenant.")
            .opt("--admin-email", "ADDRESS", "The customer administrator's e-mail address, for a new tenant.")
            .opt("--seats", "KIND=N,...", "Seats for a new tenant, such as developer=2,unattended_runner=5.");
        c.group("tenant", "Move this One CommandCenter into a SaaS tenant (docs/infrastructure/09-saas-and-multi-region-operations.md section 12).");
        database(c.command("tenant export", "Write one encrypted file with this One CommandCenter's data, files and secrets, for ooa region tenant import. Stop the server first.",
                a -> TenantCommand.export(a.o()))
            .required("--out", "FILE", "The move file to write, such as acme.ooamove.")
            .required("--password-env", "VAR", "The environment variable with the passphrase that encrypts the file (12 characters or more).")
            .flag("--with-history", "Also move the run history (runs, their events, AI calls, test runs, alerts)."));
        c.group("region template", "The region's shared agent templates: approve them before tenants see them.");
        for (String verb : new String[] {"list", "approve", "reject"}) {
            OoaCli.Cmd t = c.command("region template " + verb, switch (verb) {
                    case "list" -> "List shared templates (waiting for approval, unless --status says otherwise).";
                    case "approve" -> "Let every tenant of the region install a shared template.";
                    default -> "Refuse a shared template (or take back an approval).";
                }, a -> RegionCommand.template(verb, a.o(), a.pos()))
                .required("--url", "URL", "The region's own address, such as https://in.example.com.")
                .required("--token-env", "VAR", "The environment variable with the operator token.");
            if (verb.equals("list")) t.opt("--status", "STATUS", "pending (default), approved, rejected or all.");
            else t.param("ID", "The template's id (tpl_...).", "1");
        }
        c.group("directory", "The global directory of a SaaS service with several regions.");
        c.command("directory start", "Start the directory (config/ooa-directory.properties lists the regions).", a -> RegionCommand.directory(a.o()))
            .opt("--data", "DIR", "Its data folder.").opt("--host", "HOST", "The address to listen on (default 0.0.0.0).").number("--port", "N", "The port (default 8720).");

        // bot migration (G74): bots exported from other automation tools to OOA agents, with what is left to do by hand
        c.command("migrate", "Turn bots exported from another automation tool (JSON bots or .xaml workflows) into OOA agents, with a report.",
                a -> Migrate.run(a.pos(0), a.pos(1), a.pos(2)))
            .param("FROM", "json or xaml: the kind of export.", "1").param("SOURCE", "A bot file, or a folder of them.", "1")
            .param("OUT", "The folder for the agents and migration-report.json.", "1");

        // Phase 4.1: the agent repository from a build pipeline or a coding agent, with an API key from the environment
        RepoCommand.add(c);
        // Phase 4.2: guidance for AI coding agents that build agents in a workspace folder
        CodingSkills.add(c);

        c.command("check", "Check whether this computer is ready for One CommandCenter.", a -> CheckCommand.run(a.o()))
            .opt("--data", "DIR", DATA).number("--port", "N", "The port it will use (default 8720).");

        c.group("docflow", "Document Automation's DocFlow service.");
        c.command("docflow configure", "Record where DocFlow is and its service token (encrypted with the vault key); the Windows installer runs it.",
                a -> DocFlowCommand.configure(a.o()))
            .opt("--url", "URL", "DocFlow's address (default http://127.0.0.1:8085).")
            .required("--token-env", "VAR", "The environment variable with DocFlow's service token (its DOCAUTO_API_TOKEN).")
            .opt("--data", "DIR", DATA);

        c.group("vault", "Look after the vault's master key.");
        database(c.command("vault rekey", "Re-encrypt every stored secret with a new master key. Stop the server first.", a -> Ooa.vaultRekey(a.o()))
            .required("--new-key-env", "VAR", "The environment variable with the new key (32 random bytes, Base64)."));

        c.group("dr", "Disaster recovery: check a second site and make it the active one (docs/infrastructure/07-backup-restore-and-disaster-recovery.md).");
        dr(c, "status", "This site's database, leader, nodes, repository files, last backup and address.");
        dr(c, "check", "The same as checks with what to do; exit code 1 when one fails.");
        dr(c, "promote", "After the DBA failed the database over here: end the old leader lease, set the address, write a record.")
            .opt("--public-url", "URL", "The address people and runners use at this site.").flag("--yes", "Go ahead (without it, only the checks are shown).");

        c.group("backup", "Back up and restore One CommandCenter.");
        database(c.command("backup now", "Make a backup into the backup folder.", a -> BackupCommand.run("now", a.o(), null)));
        database(c.command("backup list", "List the backups, newest first.", a -> BackupCommand.run("list", a.o(), null)));
        database(c.command("backup restore", "Put a backup back. Stop the server first.", a -> BackupCommand.run("restore", a.o(), a.pos(0)))
            .param("FILE", "The backup file.", "1").flag("--replace", "Delete the rows already there first."));

        c.group("tls", "HTTPS for One CommandCenter. Stop the server first; it uses the settings at its next start.");
        tls(c, "configure", "Use the company's certificate (a .pfx or .p12 with its private key); then set-password.")
            .required("--pfx", "FILE", "The certificate file.");
        tls(c, "set-password", "Store the certificate file's password, encrypted with the vault key.")
            .opt("--from-env", "VAR", "Read it from this environment variable instead of asking.");
        tls(c, "self-signed", "Make a certificate for tests (browsers warn; runners need --ca).")
            .opt("--host", "NAME", "The server's name (default: this computer's).").number("--days", "N", "How long it is valid (default 825).");
        tls(c, "show", "Show the certificate in use: its names and validity.");
        tls(c, "export-cert", "Save the certificate without its key, for runners (agent register --ca) and browsers.")
            .required("--out", "FILE", "The .cer file to write.");
        tls(c, "off", "Back to plain HTTP (the settings file is renamed, not deleted).");

        c.group("toolkit", "Make and check signed custom toolkits.");
        c.command("toolkit keygen", "Make a publisher key pair.", a -> ToolkitCommand.run("keygen", a.o()))
            .required("--publisher", "NAME", "The publisher's name (letters, digits, . _ -).").opt("--out", "DIR", "Where to write the keys (default: here).");
        c.command("toolkit sign", "Sign a toolkit jar.", a -> ToolkitCommand.run("sign", a.o()))
            .required("--jar", "FILE", "The toolkit jar.").required("--class", "NAME", "Its toolkit class.")
            .required("--key", "FILE", "The publisher's private key.").opt("--out", "FILE", "The signed jar (default: the same file).");
        c.command("toolkit inspect", "Show a toolkit jar's id, publisher, actions and whether its signature matches.", a -> ToolkitCommand.run("inspect", a.o()))
            .required("--jar", "FILE", "The toolkit jar.");

        c.group("service", "Run One CommandCenter or a runner as a Windows service.");
        service(c, "install", "Install the service (an administrator prompt appears).")
            .number("--port", "N", "The port (default 8720).")
            .opt("--host", "HOST", "The address to listen on.")
            .opt("--data", "DIR", DATA)
            .opt("--workspace", "DIR", "The workspace.")
            .opt("--agent-config", "FILE", "The runner's registration (agent mode).")
            .opt("--account", "USER", "The account the service runs as (default LocalSystem).")
            .opt("--password-env", "VAR", "The environment variable with that account's password.")
            .flag("--no-start", "Install without starting it.");
        service(c, "uninstall", "Remove the service.");
        service(c, "start", "Start the service.");
        service(c, "stop", "Stop the service.");
        service(c, "status", "Show whether the service is installed and running.");
        c.command("service-run", "Started by the Windows service manager.", a -> WindowsService.serviceRun(a.pos().toArray(String[]::new)))
            .passThrough("MODE ARGS", "server, control-room or agent, and its options.");

        c.command("browser-connector", "The browser extension's link to this computer (shows its status).", a -> BrowserConnector.run("status", null));
        for (String verb : new String[] {"install", "status", "uninstall"})
            c.command("browser-connector " + verb, switch (verb) {
                case "install" -> "Register the connector with Edge and Chrome for this Windows user.";
                case "status" -> "Show whether Edge and Chrome can reach the connector.";
                default -> "Remove the connector's registration.";
            }, a -> BrowserConnector.run(verb, a.get("home") == null ? null : Path.of(a.get("home"))))
                .opt("--home", "DIR", "The install folder (default: this program's).");
        c.command("native-host", "Started by the browser for the extension.", a -> NativeHost.main(a.pos().toArray(String[]::new)))
            .passThrough("ARGS", "What the browser passes.");
    }

    /** One CommandCenter's data folder and database, for the commands that open it. */
    static OoaCli.Cmd database(OoaCli.Cmd c) {
        return c.opt("--data", "DIR", DATA)
            .opt("--db-url", "URL", "A JDBC address instead of the configured database.")
            .opt("--db-user", "NAME", "Its account.")
            .opt("--db-password-env", "VAR", "The environment variable with that account's password.")
            .opt("--db-config", "FILE", "Database settings other than DIR/config/ooa-db.properties.");
    }

    static OoaCli.Cmd network(OoaCli.Cmd c) {
        return c.opt("--ca", "FILE", "A certificate to trust for One CommandCenter (its own, or the company's CA).")
            .opt("--proxy", "PROXY", "system (default), none, http://host:port, or windows[:http://host:port] for a proxy that wants Windows sign-in (NTLM, Kerberos).")
            .opt("--proxy-user", "NAME", "The proxy account.")
            .opt("--proxy-password-env", "VAR", "The environment variable with the proxy password.");
    }

    static OoaCli.Cmd db(OoaCli c, String verb, String description) {
        return c.command("db " + verb, description, a -> DbCommand.run(verb, a.o()))
            .opt("--data", "DIR", DATA).opt("--config", "FILE", "The settings file (default DIR/config/ooa-db.properties).");
    }

    static OoaCli.Cmd dr(OoaCli c, String verb, String description) {
        return c.command("dr " + verb, description, a -> DrCommand.run(verb, a.o()))
            .opt("--data", "DIR", DATA).opt("--config", "FILE", "The settings file (default DIR/config/ooa-db.properties).");
    }

    static OoaCli.Cmd tls(OoaCli c, String verb, String description) {
        return c.command("tls " + verb, description, a -> TlsCommand.run(verb, a.o())).opt("--data", "DIR", DATA);
    }

    static OoaCli.Cmd service(OoaCli c, String verb, String description) {
        return c.command("service " + verb, description, a -> WindowsService.run(verb, a.o()))
            .opt("--mode", "MODE", "server (default), control-room or agent.")
            .opt("--name", "NAME", "The service name (default 'OOA Command Center', or 'OOA Runner').");
    }
}
