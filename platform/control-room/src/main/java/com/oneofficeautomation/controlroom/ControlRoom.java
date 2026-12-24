package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.module.Times;
import com.oneofficeautomation.controlroom.auth.Sso;
import com.oneofficeautomation.controlroom.auth.Directory;
import com.oneofficeautomation.controlroom.auth.Mfa;
import com.oneofficeautomation.controlroom.auth.Saml;
import com.oneofficeautomation.controlroom.auth.Scim;
import com.oneofficeautomation.controlroom.repository.AgentWrites;
import com.oneofficeautomation.controlroom.repository.CustomToolkits;
import com.oneofficeautomation.controlroom.repository.FlowFiles;
import com.oneofficeautomation.controlroom.repository.Folders;
import com.oneofficeautomation.controlroom.repository.Lifecycle;
import com.oneofficeautomation.controlroom.repository.RepoFiles;
import com.oneofficeautomation.controlroom.repository.Templates;
import com.oneofficeautomation.controlroom.runs.EnvironmentLocks;
import com.oneofficeautomation.controlroom.runs.RunWaits;
import com.oneofficeautomation.controlroom.runs.RunnerCare;
import com.oneofficeautomation.controlroom.runs.RunnerUpdates;
import com.oneofficeautomation.controlroom.runs.ScheduleRules;
import com.oneofficeautomation.controlroom.runs.ServerlessRuns;
import com.oneofficeautomation.controlroom.runs.TriggerKinds;
import com.oneofficeautomation.controlroom.runs.TriggerPollers;
import com.oneofficeautomation.controlroom.vault.ExternalVaults;
import com.oneofficeautomation.controlroom.vault.VaultAdmin;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import com.oneofficeautomation.runner.FlowSchemaValidator;
import com.oneofficeautomation.runner.FlowValidator;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import com.oneofficeautomation.sdk.PackageRegistry;

import java.nio.file.Path;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Control Room services: users and sessions, public repository with check-in/check-out and versions, devices and
 * agents, runs, schedules, triggers, credential lockers and global values. Every change is written to the audit log.
 */
public final class ControlRoom {
    /** A signed-in person. mfaEnabled: two-step sign-in is on; sso: the account signs in through the identity provider. */
    public record User(String id, String username, String role, String displayName, boolean mustChange, boolean mfaEnabled, boolean sso) {
        public User(String id, String username, String role, String displayName, boolean mustChange) { this(id, username, role, displayName, mustChange, false, false); }
    }

    public final Db db;
    /** The feature modules running here and what they registered. */
    public final Modules modules;
    public final Audit audit;
    public final Vault vault;
    public final Platform platform;
    final ExternalVaults externalVaults = new ExternalVaults(this);
    public final TaskInbox tasks;
    /** Approving from e-mail, Teams and a phone (G43). */
    final ApprovalChannels taskChannels;
    public final CustomToolkits customToolkits;
    /** Toolkits in the store (Get from Store). */
    public final com.oneofficeautomation.controlroom.repository.StoreToolkits storeToolkits;
    public final ServerlessRuns serverless;
    /** Repository folders and folder permissions. */
    public final Folders folders;
    /** Export, import and promotion of agents between One CommandCenter installations. */
    public final Lifecycle lifecycle;
    public final Templates templates;
    /** Teams of people, named team:x in access rules. */
    public final Teams teams;
    /** Vault folder members, credential owners, people's own values and the master key. */
    public final VaultAdmin vaultAdmin;
    /** Files in the repository that are not agents. */
    public final RepoFiles repoFiles;
    /** Server-side triggers (email, Outlook, ServiceNow, universal poller); the server clock calls tick(). */
    public final TriggerPollers triggerPollers = new TriggerPollers(this);
    /** "Sign in with Microsoft" for Microsoft 365 mailboxes (email inboxes, Outlook triggers); tests point it at a fake Microsoft. */
    public MicrosoftSignIn microsoft = new MicrosoftSignIn(this);
    /** Mail accounts: mailboxes set up once and chosen by name (Manage > Connections). */
    public final com.oneofficeautomation.controlroom.mail.MailAccounts mailAccounts = new com.oneofficeautomation.controlroom.mail.MailAccounts(this);
    /** One reader per mail account and its rules: where each email goes. */
    public final com.oneofficeautomation.controlroom.mail.MailRouter mailRouter = new com.oneofficeautomation.controlroom.mail.MailRouter(this);
    /** Shared values and credentials a running agent changes, checked as the run's user (gap G30). */
    public final AgentWrites agentWrites = new AgentWrites(this);
    /** Monitor review X1/X3: run figures (counts, success rate, hours saved) from the quarter-hour rollup, one rule for every page. */
    public final com.oneofficeautomation.controlroom.module.figures.RunFigures figures = new com.oneofficeautomation.controlroom.module.figures.RunFigures(this);
    private final FlowValidator validator;
    private final PackageRegistry registry;
    static final Duration ONLINE = Duration.ofSeconds(60);
    static final Pattern PATH = Pattern.compile("^[" + com.oneofficeautomation.controlroom.repository.RepoNames.NAME_CHARS + "]+(/[" + com.oneofficeautomation.controlroom.repository.RepoNames.NAME_CHARS + "]+){0,8}\\.(flow|process|form)\\.json$");
    public static final Pattern NAME = Pattern.compile("^[A-Za-z0-9_.-]{1,80}$");

    public final Path dataDir;
    final SyslogForwarder syslog;
    final Directory directory = new Directory(this);
    final Scim scim;
    public final Licensing licensing;
    /** Setup > Install and set up: the install guide's live checks (26 Nov 2026). */
    public final Mfa mfa;
    public final Cluster cluster;
    public final RunnerUpdates runnerUpdates;
    public final RunnerCare runnerCare;
    /** A person's own profile, sessions and runners (round 3, item 9). */
    final MyAccount myAccount;
    /** Environment locks (gap G33): named locks one run holds at a time. */
    public final EnvironmentLocks locks;
    /** The AI gateway (/api/ai/v1, ADR-002, 4.0): model calls from other services, through Model connections and aliases. */
    public final AiGateway aiGateway;
    /** Manage review (CN1, CN2, CN6, CN7): the rules of model connections and model names. */
    public final ConnectionRules connectionRules;
    /** Manage review (CN4, CN5, CN10, SD2-SD5, SD7, SD9): app connections and shared values. */
    public final SharedData sharedData;
    /** Long-running agents (G36): suspended runs, what they wait for, callback URLs. */
    public final RunWaits runWaits;
    /** Run review X2: who may start runs as another person. */
    public final com.oneofficeautomation.controlroom.runs.RunAsGrants runAsGrants = new com.oneofficeautomation.controlroom.runs.RunAsGrants(this);
    /** Manage review, People (22 Dec 2026): who may act on whom, the last administrator, the Users list, import and bulk changes. */
    public final People people = new People(this);
    /** Auto-scaling runner pools (G52). */
    /** Event subscriptions (gap G38): events posted to receivers as they happen. */
    public final EventSubscriptions events;
    /** The Prometheus metrics (gap G38). */
    public final Metrics metrics;
    final Saml saml;
    public final Backups backups;
    public final Mailer mailer;

    /**
     * Readiness for load balancers and monitoring: the database answers and holds the schema this release needs, the
     * vault key encrypts and decrypts, the data folder has room, and how many runners are online. Only ok/warn/fail per
     * check is returned, never paths, names or secrets.
     */
    public Map<String, Object> readiness() {
        Map<String, Object> checks = new LinkedHashMap<>();
        boolean ok = true;
        try {
            int v = db.schemaVersion();
            checks.put("database", "ok");
            checks.put("schema", v == Db.LATEST ? "ok" : "fail");
            ok &= v == Db.LATEST;
        } catch (RuntimeException e) { checks.put("database", "fail"); ok = false; }
        try { checks.put("vault", "ready".equals(vault.decrypt(vault.encrypt("ready", "health"), "health")) ? "ok" : "fail"); }
        catch (RuntimeException e) { checks.put("vault", "fail"); }
        ok &= "ok".equals(checks.get("vault"));
        long free = dataDir.toFile().getUsableSpace();
        checks.put("disk", free < 200L * 1024 * 1024 ? "fail" : free < 2L * 1024 * 1024 * 1024 ? "warn" : "ok");
        ok &= !"fail".equals(checks.get("disk"));
        try { checks.put("runners_online", count("SELECT COUNT(*) AS n FROM devices WHERE enabled = TRUE AND last_seen > ?", now().minus(ONLINE))); }
        catch (RuntimeException e) { checks.put("runners_online", null); }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", ok ? "ready" : "not_ready");
        m.put("checks", checks);
        return m;
    }

    /** The SaaS tenant this One CommandCenter serves (its id in the region's catalog), or null for an on-premises install. */
    public final String tenant;

    /**
     * Whether serverless Agent APIs may run in this One CommandCenter. Always on premises; for a SaaS tenant only when the
     * region allows them (its network then limits where the server may connect, docs/infrastructure/09-saas-and-multi-region-operations.md).
     */
    public volatile boolean serverlessAllowed = true;

    /** A SaaS tenant's seats from the region's catalog (license type -> count; empty: no limit). */
    public volatile Map<String, Integer> tenantSeats = Map.of();

    public static OoaException notInSaas(String what) {
        return new OoaException("SAAS.NOT_AVAILABLE", what + " is not available in the SaaS service", "Use a runner in your own network for it.");
    }

    public ControlRoom(Db db, Path dataDir, PackageRegistry registry, FlowSchemaValidator schema) {
        this(db, dataDir, registry, schema, new Vault(dataDir), null);
    }

    /** One tenant of a SaaS region: its own schema, data folder and vault key (Tenants). */
    public ControlRoom(Db db, Path dataDir, PackageRegistry registry, FlowSchemaValidator schema, Vault vault, String tenant) {
        this.tenant = tenant;
        this.dataDir = dataDir;
        this.db = db;
        this.audit = new Audit(db);
        this.vault = vault;
        this.validator = new FlowValidator(registry, schema);
        this.registry = registry;
        db.migrate();
        this.platform = new Platform(this, registry);
        this.syslog = new SyslogForwarder(platform);
        this.scim = new Scim(this);
        this.licensing = new Licensing(this);
        this.cluster = new Cluster(db);
        this.mfa = new Mfa(this);
        this.runnerUpdates = new RunnerUpdates(this);
        this.runnerCare = new RunnerCare(this);
        this.myAccount = new MyAccount(this);
        this.locks = new EnvironmentLocks(this);
        this.aiGateway = new AiGateway(this);
        this.connectionRules = new ConnectionRules(this);
        this.sharedData = new SharedData(this);
        this.runWaits = new RunWaits(this);
        this.events = new EventSubscriptions(this);
        this.metrics = new Metrics(this);
        this.saml = new Saml(this);
        this.backups = new Backups(this);
        this.mailer = new Mailer(this);
        audit.onRecord(e -> {
            syslog.forward(e);
            try { metrics.onAudit(e); } catch (RuntimeException ignored) { }
            events.onAudit(e);
        });
        audit.protect(this::auditKey, dataDir);
        this.tasks = new TaskInbox(this);
        this.taskChannels = new ApprovalChannels(this);
        this.teams = new Teams(this);
        this.folders = new Folders(this);
        this.lifecycle = new Lifecycle(this);
        this.templates = new Templates(this);
        this.vaultAdmin = new VaultAdmin(this);
        this.repoFiles = new RepoFiles(this, dataDir);
        this.customToolkits = new CustomToolkits(this, registry);
        this.storeToolkits = new com.oneofficeautomation.controlroom.repository.StoreToolkits(this);
        customToolkits.loadAll();
        this.serverless = new ServerlessRuns(this, registry, dataDir);
        loadRoles();
        loadUserRoles();
        // feature modules last: they use the kernel through their ModuleContext (docs/architecture/13-modules.md)
        this.modules = new Modules(this);
        // Apps A10b: what the kernel offers modules through SharedServices (modules offer theirs in their start)
        modules.kernelService(com.oneofficeautomation.controlroom.module.SharedServices.TaskAnswers.class, tasks::complete);
        modules.start();
    }

    /** Something in the repository changed (a check-in, a version made live): Git sync and the modules that follow changes hear of it. */
    void repositoryChanged(String by, String message) {
        if (modules != null) modules.repositoryChanged(by, message);   // the integration module's Git sync follows it
    }

    /** The kernel's conventions, published to feature modules through ModuleContext (id, now, denied, notFound). */
    public static String newId(String prefix) { return id(prefix); }
    public static Instant nowMillis() { return now(); }
    public static OoaException deniedTo(String what) { return denied(what); }
    public static OoaException notFoundError(String what) { return notFound(what); }
    public static String normalizedFolder(String path) { return Folders.normalize(path); }
    public static String folderOfPath(String path) { return Folders.folderOf(path == null ? "" : path); }
    public static String csvLine(List<String> cells) { return Platform.Csv.row(cells); }
    public static String mailAddressChecked(String address) { return Mailer.address(address); }
    public static List<String> csvList(Object value) { return csv(value); }
    public static int intOrDefault(String value, int dflt) { return intOr(value, dflt); }
    /** The values of a filter that may name several, as a comma list ("failed,stopped"); empty when none is given. */
    public static List<String> listParam(String value) {
        if (value == null || value.isBlank()) return List.of();
        return Arrays.stream(value.split(",")).map(String::trim).filter(s -> !s.isEmpty()).distinct().toList();
    }
    /** "column = ?" for one value, "column IN (?, ?)" for several, adding the values to the parameters. */
    public static String sqlIn(String column, List<String> values, List<Object> params) {
        params.addAll(values);
        return values.size() == 1 ? column + " = ?" : column + " IN (" + String.join(", ", Collections.nCopies(values.size(), "?")) + ")";
    }
    public static final java.time.Duration ONLINE_WINDOW = ONLINE;
    public static final String SERVERLESS_DEVICE_ID = ServerlessRuns.DEVICE;
    public static byte[] textPdfOf(String title, List<String> lines) { return TextPdf.of(title, lines); }
    public static Instant instantOf(String value, boolean endOfDay) { return instant(value, endOfDay); }
    public static User userFromRow(Map<String, Object> row) { return user(row); }

    public static String id(String prefix) { return prefix + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16); }
    public static Instant now() { return Instant.now().truncatedTo(ChronoUnit.MILLIS); }
    public static OoaException denied(String what) { return new OoaException("CR.FORBIDDEN", "You do not have permission to " + what, "Ask a One CommandCenter administrator for the right role."); }
    public static OoaException notFound(String what) { return new OoaException("CR.NOT_FOUND", what + " not found", "Reload the page and choose it again; it may have been renamed, moved or deleted."); }

    public void require(User u, String permission, String what) { if (!can(u, permission)) throw denied(what); }

    /** Whether any of the person's roles (their main role and any further roles) grants the permission. */
    public boolean can(User u, String permission) {
        for (String r : rolesOf(u.username(), u.role())) if (allowed(r, permission)) return true;
        return false;
    }

    /** Further roles of people beyond their main role (user name -> roles), loaded from the database. */
    final Map<String, List<String>> extraRoles = new java.util.concurrent.ConcurrentHashMap<>();

    /** The main role first, then the further roles. */
    public List<String> rolesOf(String username, String role) {
        List<String> out = new ArrayList<>();
        if (role != null) out.add(role);
        for (String r : extraRoles.getOrDefault(username, List.of())) if (!out.contains(r)) out.add(r);
        return out;
    }

    void loadUserRoles() {
        Map<String, List<String>> m = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT username, role FROM user_roles ORDER BY role")) m.computeIfAbsent((String) r.get("username"), k -> new ArrayList<>()).add((String) r.get("role"));
        extraRoles.clear();
        extraRoles.putAll(m);
    }

    /** Custom roles (name -> permissions), loaded from the database; built-in roles live in Rbac. */
    final Map<String, Set<String>> customRoles = new java.util.concurrent.ConcurrentHashMap<>();

    public boolean allowed(String role, String permission) {
        if (roleSwitchedOff(role)) return false;
        Set<String> custom = customRoles.get(role);
        if (custom != null ? custom.contains(permission) : Rbac.allowed(role, permission)) return true;
        // manage review P11: "Manage users" still gives each of the permissions it was split into
        return People.PARTS.contains(permission) && (custom != null ? custom.contains(People.UMBRELLA) : Rbac.allowed(role, People.UMBRELLA));
    }

    /** Every permission any of the person's roles grants. */
    public List<String> permissionsOf(User u) {
        Set<String> all = new TreeSet<>();
        for (String r : rolesOf(u.username(), u.role())) all.addAll(permissionsOf(r));
        return new ArrayList<>(all);
    }

    public List<String> permissionsOf(String role) {
        Set<String> custom = customRoles.get(role);
        return custom != null ? new ArrayList<>(People.expand(custom)) : Rbac.permissions(role);
    }

    public boolean roleExists(String role) { return Rbac.ROLES.contains(role) || customRoles.containsKey(role); }

    /** A built-in role switched off in Settings (switched_off_roles): it grants nothing and cannot be given to anyone (S11). */
    public boolean roleSwitchedOff(String role) { return role != null && !role.equals("admin") && Rbac.ROLES.contains(role) && platform.switchedOffRoles().contains(role); }

    /** Refuses a role that does not exist or is switched off, for giving it to someone. */
    void requireAssignable(String role) {
        if (!roleExists(role)) throw new OoaException("CR.BAD_INPUT", "Unknown role '" + role + "'", "Use a built-in role or create the role first.");
        if (roleSwitchedOff(role)) throw new OoaException("CR.BAD_INPUT", "The built-in role '" + role + "' is switched off", "Choose another role, or switch it on again in Manage > Settings > Security.");
    }

    void loadRoles() {
        customRoles.clear();
        for (Map<String, Object> r : db.query("SELECT name, permissions FROM roles"))
            customRoles.put((String) r.get("name"), new HashSet<>(csv(r.get("permissions"))));
    }

    // ===================== users and sessions =====================

    /** Creates the first administrator on an empty database; returns its one-time password, or null if users exist. */
    public String bootstrap() {
        if (db.one("SELECT id FROM users LIMIT 1") != null) return null;
        String pw = Security.token(12);
        db.update("INSERT INTO users (id, username, display_name, password_hash, role, enabled, must_change, failed, created) VALUES (?,?,?,?,?,?,?,?,?)",
                id("usr"), "admin", "Administrator", Security.hashPassword(pw.toCharArray()), "admin", true, true, 0, now());
        audit.record("system", "user.bootstrap", "user", "admin", null, "ok", null);
        return pw;
    }

    public static User user(Map<String, Object> r) {
        return new User((String) r.get("id"), (String) r.get("username"), (String) r.get("role"), (String) r.get("display_name"), Boolean.TRUE.equals(r.get("must_change")),
                Boolean.TRUE.equals(r.get("mfa_enabled")), r.get("sso_subject") != null);
    }

    public Map<String, Object> login(String username, String password, String ip) { return login(username, password, null, ip); }

    /**
     * Signs in with a password. With two-step sign-in on, the answer is {mfa_required, mfa_token} and the session comes
     * from {@link #loginMfa} with a code; a code sent along here (Studio, scripts) completes the sign-in in one step.
     */
    public Map<String, Object> login(String username, String password, String code, String ip) {
        Map<String, Object> r = db.one("SELECT * FROM users WHERE username = ?", username == null ? "" : username.trim());
        // no local account by that name, or an account from the directory: the directory checks the password
        if (directory.enabled() && (r == null || "ldap".equals(r.get("directory")))) return ldapLogin(username, password, code, ip);
        OoaException bad = new OoaException("CR.LOGIN_FAILED", "Wrong user name or password", "Check the user name and password; after several tries the account is locked for a while.");
        if (r == null) { Security.hashPassword("timing".toCharArray()); audit.record(String.valueOf(username), "auth.login", "user", String.valueOf(username), null, "failed", ip); throw bad; }
        if (!Boolean.TRUE.equals(r.get("enabled"))) { audit.record(username, "auth.login", "user", username, "disabled", "failed", ip); throw new OoaException("CR.USER_DISABLED", "This account is disabled", "Contact your administrator."); }
        Object lu = r.get("locked_until");
        if (lu != null && Instant.parse(lu.toString()).isAfter(now()))
            throw new OoaException("CR.LOCKED_OUT", "Too many failed sign-ins; try again after " + lu,
                    "Wait " + platform.intSetting("lockout_minutes") + " minutes, or ask an administrator to unlock your account.");
        if (!Security.verifyPassword(password == null ? new char[0] : password.toCharArray(), (String) r.get("password_hash"))) {
            countFailedSignIn(r, ip);
            throw bad;
        }
        int maxDays = platform.intSetting("password_max_days");
        if (maxDays > 0 && r.get("sso_subject") == null && r.get("directory") == null && !Boolean.TRUE.equals(r.get("must_change"))) {
            Object changed = r.get("password_changed") != null ? r.get("password_changed") : r.get("created");
            if (changed != null && Instant.parse(changed.toString()).isBefore(now().minus(Duration.ofDays(maxDays)))) {
                db.update("UPDATE users SET must_change = TRUE WHERE id = ?", r.get("id"));
                r = db.one("SELECT * FROM users WHERE id = ?", r.get("id"));
                audit.record(username, "user.password_expired", "user", username, Map.of("days", maxDays), "ok", ip);
            }
        }
        return passwordAccepted(r, code, ip, null);
    }

    /** After the password: two-step sign-in when the account has it, then the session. */
    private Map<String, Object> passwordAccepted(Map<String, Object> r, String code, String ip, Map<String, Object> how) {
        String username = (String) r.get("username");
        String challenge = mfa.challenge(r);
        if (challenge != null) {
            if (code != null && !code.isBlank()) {
                r = mfa.complete(challenge, code, ip);
                Map<String, Object> d = new LinkedHashMap<>(how == null ? Map.of() : how); d.put("mfa", true);
                audit.record(username, "auth.login", "user", username, d, "ok", ip);
                return newSession(r, ip);
            }
            audit.record(username, "auth.password", "user", username, Map.of("next", "code"), "ok", ip);
            return Map.of("mfa_required", true, "mfa_token", challenge);
        }
        audit.record(username, "auth.login", "user", username, how, "ok", ip);
        return newSession(r, ip);
    }

    /**
     * Sign-in with Active Directory or LDAP (on premises): the directory checks the password. The
     * first time, a person in a group the groups-to-roles list maps gets an account with that role; others are refused.
     * At every sign-in the groups decide the role again, and someone no longer in a mapped group is refused. Their name
     * and e-mail come from the directory. An account switched off here stays off; lockout counts wrong passwords too.
     */
    private Map<String, Object> ldapLogin(String typed, String password, String code, String ip) {
        String who = typed == null ? "" : typed.trim();
        Map<String, Object> known = db.one("SELECT * FROM users WHERE LOWER(username) = ? AND directory = 'ldap'", who.toLowerCase(Locale.ROOT));
        if (known != null && known.get("locked_until") != null && Instant.parse(known.get("locked_until").toString()).isAfter(now()))
            throw new OoaException("CR.LOCKED_OUT", "Too many failed sign-ins; try again after " + known.get("locked_until"),
                    "Wait " + platform.intSetting("lockout_minutes") + " minutes, or ask an administrator to unlock your account.");
        Directory.Person p;
        try { p = directory.authenticate(who, password); }
        catch (OoaException e) {
            if (!e.code().equals("CR.LOGIN_FAILED")) { audit.record(who, "auth.login", "user", who, Map.of("via", "ldap", "error", e.getMessage()), "failed", ip); throw e; }
            if (known != null) countFailedSignIn(known, ip); else audit.record(who, "auth.login", "user", who, Map.of("via", "ldap"), "failed", ip);
            throw e;
        }
        Map<String, Object> r = db.one("SELECT * FROM users WHERE directory = 'ldap' AND (external_id = ? OR LOWER(username) = ?)", p.dn(), p.username());
        if (r == null) r = db.one("SELECT * FROM users WHERE LOWER(username) = ? AND directory IS NULL AND sso_subject IS NULL", p.username());
        String role = roleFromGroups(p.groups());
        if (role == null) {
            audit.record(p.username(), "auth.login", "user", p.username(), Map.of("via", "ldap", "why", "in no group that gives a role"), "failed", ip);
            throw new OoaException("LDAP.NO_ROLE", "Your directory account is in no group that gives access to One CommandCenter", "Ask an administrator to add you to a group in the groups-to-roles list.");
        }
        String display = p.displayName() != null ? p.displayName() : p.username();
        if (r == null) {
            if (db.one("SELECT id FROM users WHERE LOWER(username) = ?", p.username()) != null)
                throw new OoaException("LDAP.NAME_TAKEN", "An account named " + p.username() + " exists already and is not from the directory", "Ask an administrator to rename or remove it.");
            db.update("INSERT INTO users (id, username, display_name, password_hash, role, enabled, must_change, failed, created) VALUES (?,?,?,?,?,?,?,?,?)",
                    id("usr"), p.username(), display, Security.hashPassword(Security.token(24).toCharArray()), role, true, false, 0, now());
            audit.record(p.username(), "user.create", "user", p.username(), Map.of("role", role, "via", "ldap"), "ok", ip);
            r = db.one("SELECT * FROM users WHERE username = ?", p.username());
        }
        if (!Boolean.TRUE.equals(r.get("enabled"))) { audit.record((String) r.get("username"), "auth.login", "user", (String) r.get("username"), Map.of("via", "ldap", "why", "disabled"), "failed", ip);
            throw new OoaException("CR.USER_DISABLED", "This account is disabled", "Contact your One CommandCenter administrator."); }
        Map<String, Object> known0 = r;
        String role0 = role;
        db.tx(() -> {   // manage review P3: the directory's groups never take the role from the last enabled administrator
            String give = role0;
            if ("admin".equals(known0.get("role")) && !role0.equals("admin") && people.lastAdmin((String) known0.get("id"))) {
                give = "admin";
                audit.record((String) known0.get("username"), "user.role", "user", (String) known0.get("username"), Map.of("to", role0, "via", "ldap groups", "why", "kept: the last enabled administrator"), "refused", ip);
            } else if (!role0.equals(known0.get("role"))) audit.record((String) known0.get("username"), "user.role", "user", (String) known0.get("username"), Map.of("from", String.valueOf(known0.get("role")), "to", role0, "via", "ldap groups"), "ok", ip);
            db.update("UPDATE users SET directory = 'ldap', external_id = ?, role = ?, display_name = ?, email = ?, first_name = ?, last_name = ?, must_change = FALSE WHERE id = ?",
                    p.dn(), give, display, p.email(), p.firstName(), p.lastName(), known0.get("id"));
            return null;
        });
        return passwordAccepted(db.one("SELECT * FROM users WHERE id = ?", r.get("id")), code, ip, Map.of("via", "ldap"));
    }

    /** The second step: the code for a sign-in that passed the password. */
    public Map<String, Object> loginMfa(String mfaToken, String code, String ip) {
        Map<String, Object> r = mfa.complete(mfaToken, code, ip);
        audit.record((String) r.get("username"), "auth.login", "user", (String) r.get("username"), Map.of("mfa", true), "ok", ip);
        return newSession(r, ip);
    }

    /**
     * A wrong password or too many wrong codes: after lockout_attempts of them (5 by default; 0: never) the account is
     * locked for lockout_minutes (15 by default).
     */
    public void countFailedSignIn(Map<String, Object> r, String ip) {
        int attempts = platform.intSetting("lockout_attempts"), minutes = Math.max(1, platform.intSetting("lockout_minutes"));
        int failed = ((Number) db.one("SELECT failed FROM users WHERE id = ?", r.get("id")).get("failed")).intValue() + 1;
        boolean lock = attempts > 0 && failed >= attempts;
        db.update("UPDATE users SET failed = ?, locked_until = ? WHERE id = ?", lock ? 0 : failed, lock ? now().plus(Duration.ofMinutes(minutes)) : null, r.get("id"));
        audit.record((String) r.get("username"), "auth.login", "user", (String) r.get("username"), lock ? "account locked for " + minutes + " minutes" : null, "failed", ip);
    }

    private Map<String, Object> newSession(Map<String, Object> r, String ip) {
        licensing.checkSignIn(user(r));   // after the license's grace period only administrators sign in
        String token = Security.token(32);
        Instant expires = now().plus(platform.sessionLength());
        db.update("UPDATE users SET failed = 0, locked_until = NULL, last_login = ? WHERE id = ?", now(), r.get("id"));
        db.update("DELETE FROM sessions WHERE expires < ?", now());
        db.update("INSERT INTO sessions (token_hash, user_id, created, expires, ip) VALUES (?,?,?,?,?)", Security.sha256(token), r.get("id"), now(), expires, ip);
        // at most max_sessions_per_user sign-ins at once: the oldest ones end
        int keep = Math.max(1, platform.intSetting("max_sessions_per_user"));
        List<Map<String, Object>> open = db.query("SELECT token_hash FROM sessions WHERE user_id = ? ORDER BY created DESC", r.get("id"));
        for (int i = keep; i < open.size(); i++) db.update("DELETE FROM sessions WHERE token_hash = ?", open.get(i).get("token_hash"));
        return Map.of("token", token, "user", me(user(r)), "expires", expires.toString());
    }

    /**
     * Exchanges an API key for a session token (8 hours, extended while used), so systems that sign in once and then
     * send a token can use the key. The key itself keeps working as a Bearer token. A Repository-only key (Phase 4.1) is
     * not exchanged: a session token would reach everything its owner may do.
     */
    public Map<String, Object> tokenFromApiKey(String apiKey, String ip) {
        Platform.ApiKeyUse key = apiKey == null || !apiKey.startsWith("ooak_") ? null : platform.apiKey(apiKey);
        User u = key == null ? null : key.user();
        if (u == null) { audit.record("api key", "auth.token", "user", null, null, "failed", ip); throw new OoaException("CR.LOGIN_FAILED", "Unknown, expired or revoked API key", "Make a new API key in My account > Your API keys (the menu under your name) and use it in place of the old one."); }
        if (key.repositoryOnly()) {
            audit.record(u.username(), "auth.token", "user", u.username(), Map.of("via", "api key", "scope", key.scope()), "failed", ip);
            throw new OoaException("CR.FORBIDDEN", "This API key may only use the repository", "Send it as a Bearer token to the /api/repo routes (ooa repo does this); a Repository-only key is not exchanged for a session token.");
        }
        Map<String, Object> r = db.one("SELECT * FROM users WHERE username = ?", u.username());
        audit.record(u.username(), "auth.token", "user", u.username(), Map.of("via", "api key"), "ok", ip);
        return newSession(r, ip);
    }

    /** A new session token for the current one, which stops working. */
    public Map<String, Object> refreshToken(String token, User u, String ip) {
        if (token == null || token.startsWith("ooak_")) throw new OoaException("CR.BAD_INPUT", "Refresh a session token (an API key does not expire this way)");
        Map<String, Object> r = db.one("SELECT u.* FROM sessions s JOIN users u ON u.id = s.user_id WHERE s.token_hash = ?", Security.sha256(token));
        if (r == null) throw new OoaException("CR.UNAUTHENTICATED", "Please sign in", "Sign in again; your session may have ended.");
        db.update("DELETE FROM sessions WHERE token_hash = ?", Security.sha256(token));
        audit.record(u.username(), "auth.refresh", "user", u.username(), null, "ok", ip);
        return newSession(r, ip);
    }

    /** Whether a token is valid now, for whom and until when, without extending it. */
    public Map<String, Object> verifyToken(String token) {
        if (token != null && token.startsWith("ooak_")) {
            Platform.ApiKeyUse k = platform.apiKey(token);
            return k == null ? Map.of("valid", false) : Map.of("valid", true, "username", k.user().username(), "kind", "api_key", "scope", k.scope());
        }
        Map<String, Object> r = token == null || token.isBlank() ? null
                : db.one("SELECT u.username, u.enabled, s.expires FROM sessions s JOIN users u ON u.id = s.user_id WHERE s.token_hash = ?", Security.sha256(token));
        if (r == null || !Boolean.TRUE.equals(r.get("enabled")) || Instant.parse(r.get("expires").toString()).isBefore(now())) return Map.of("valid", false);
        return Map.of("valid", true, "username", r.get("username"), "kind", "session", "expires", r.get("expires"));
    }

    /**
     * Signs in a person the identity provider vouched for. Accounts are linked by the provider's subject; on the first
     * sign-in an existing account with the same (verified) e-mail or user name is linked, or a new one is created with the
     * default role. Without a default role only existing accounts may sign in.
     */
    /**
     * Where to go after a single sign-on: a page of this One CommandCenter (a path starting with one "/", no scheme, host
     * or backslash), else its start page, so a sign-in link can never send people to another site.
     */
    public static String safeReturn(String to) {
        if (to == null || to.isBlank() || to.length() > 200 || !to.startsWith("/") || to.startsWith("//") || to.contains("\\") || to.contains(":")
                || !to.matches("[A-Za-z0-9/._#?=&-]*")) return "/";
        return to;
    }

    /**
     * The role an identity provider's groups give (setting sso_group_roles, one "group = role" a line, first match
     * wins; group names compared without case), or null when no group matches or nothing is set. The
     * mapping decides the role at every sign-in, so a change of group in the identity provider
     * reaches One CommandCenter the next time the person signs in.
     */
    public String roleFromGroups(Object groups) {
        String rules = String.valueOf(platform.setting("sso_group_roles")).trim();
        if (rules.isEmpty() || groups == null) return null;
        Set<String> have = new HashSet<>();
        if (groups instanceof Collection<?> c) for (Object g : c) have.add(String.valueOf(g).trim().toLowerCase(Locale.ROOT));
        else for (String g : String.valueOf(groups).split(",")) have.add(g.trim().toLowerCase(Locale.ROOT));
        for (Map.Entry<String, String> e : parseGroupRoles(rules).entrySet())
            if (have.contains(e.getKey()) && roleExists(e.getValue()) && !roleSwitchedOff(e.getValue())) return e.getValue();
        return null;
    }

    /** "group = role" lines, in order, groups in lower case; anything else is refused. */
    static LinkedHashMap<String, String> parseGroupRoles(String text) {
        LinkedHashMap<String, String> m = new LinkedHashMap<>();
        for (String line : text.split("\\R")) {
            if (line.isBlank() || line.trim().startsWith("#")) continue;
            int i = line.lastIndexOf('=');
            if (i <= 0 || i == line.length() - 1) throw new OoaException("CR.BAD_INPUT", "Each line of the groups-to-roles list is: group = role (got '" + line.trim() + "')",
                    "Example: Finance Automation = bot_runner");
            m.putIfAbsent(line.substring(0, i).trim().toLowerCase(Locale.ROOT), line.substring(i + 1).trim());
        }
        return m;
    }

    public Map<String, Object> ssoLogin(Map<String, Object> claims, String defaultRole, String ip) {
        String subject = claims.get("iss") + "|" + claims.get("sub");
        String mapped = roleFromGroups(claims.get("groups") != null ? claims.get("groups") : claims.get("roles"));
        String email = claims.get("email") instanceof String e && !Boolean.FALSE.equals(claims.get("email_verified")) ? e.trim().toLowerCase(Locale.ROOT) : null;
        String preferred = claims.get("preferred_username") instanceof String pu ? pu.trim().toLowerCase(Locale.ROOT) : null;
        Map<String, Object> r = db.one("SELECT * FROM users WHERE sso_subject = ?", subject);
        if (r == null) {
            for (String candidate : new String[]{email, preferred}) {
                if (candidate == null || r != null) continue;
                r = db.one("SELECT * FROM users WHERE LOWER(username) = ? AND sso_subject IS NULL", candidate);
            }
            if (r == null) {
                if (mapped != null) defaultRole = mapped;
                if (defaultRole.isEmpty() || !roleExists(defaultRole) || roleSwitchedOff(defaultRole)) {
                    audit.record(String.valueOf(email != null ? email : preferred), "auth.sso", "user", null, "no account", "failed", ip);
                    throw new OoaException("SSO.NO_ACCOUNT", "There is no One CommandCenter account for " + (email != null ? email : preferred), "Ask an administrator to create your account.");
                }
                String username = (email != null ? email : preferred != null ? preferred : String.valueOf(claims.get("sub"))).replaceAll("[^A-Za-z0-9_.@-]", "_");
                if (username.length() < 3) username = "sso_" + username;
                if (username.length() > 80) username = username.substring(0, 80);
                String display = claims.get("name") instanceof String n && !n.isBlank() ? n : username;
                db.update("INSERT INTO users (id, username, display_name, password_hash, role, enabled, must_change, failed, created) VALUES (?,?,?,?,?,?,?,?,?)",
                        id("usr"), username, display, Security.hashPassword(Security.token(24).toCharArray()), defaultRole, true, false, 0, now());
                audit.record(username, "user.create", "user", username, Map.of("role", defaultRole, "via", "sso"), "ok", ip);
                r = db.one("SELECT * FROM users WHERE username = ?", username);
            }
            db.update("UPDATE users SET sso_subject = ? WHERE id = ?", subject, r.get("id"));
            r = db.one("SELECT * FROM users WHERE id = ?", r.get("id"));
        }
        if (!Boolean.TRUE.equals(r.get("enabled"))) { audit.record((String) r.get("username"), "auth.sso", "user", (String) r.get("username"), "disabled", "failed", ip); throw new OoaException("CR.USER_DISABLED", "This account is disabled", "Contact your administrator."); }
        // the identity provider's groups decide the role (when the mapping gives one)
        if (mapped != null && !mapped.equals(r.get("role"))) {
            Map<String, Object> was = r;
            db.tx(() -> {   // manage review P3: never the last enabled administrator's role
                if ("admin".equals(was.get("role")) && people.lastAdmin((String) was.get("id"))) {
                    audit.record((String) was.get("username"), "user.role", "user", (String) was.get("username"), Map.of("to", mapped, "via", "sso groups", "why", "kept: the last enabled administrator"), "refused", ip);
                    return null;
                }
                db.update("UPDATE users SET role = ? WHERE id = ?", mapped, was.get("id"));
                audit.record((String) was.get("username"), "user.role", "user", (String) was.get("username"), Map.of("from", String.valueOf(was.get("role")), "to", mapped, "via", "sso groups"), "ok", ip);
                return null;
            });
        }
        // A person signing in through the identity provider never needs the local first-time password change.
        db.update("UPDATE users SET must_change = FALSE WHERE id = ?", r.get("id"));
        r = db.one("SELECT * FROM users WHERE id = ?", r.get("id"));
        audit.record((String) r.get("username"), "auth.login", "user", (String) r.get("username"), Map.of("via", "sso"), "ok", ip);
        return newSession(r, ip);
    }

    /**
     * MCP over OAuth (S10): the person an access token from the company's identity provider stands for. The token must
     * be signed by the single sign-on issuer, meant for this One CommandCenter (Settings mcp_oauth_audience), unexpired and,
     * when mcp_oauth_scope is set, carry that scope. Only existing accounts are used (linked by single sign-on, or with
     * the same e-mail or user name); none is created or changed here.
     */
    User oauthUser(Sso sso, String jwt, String ip) {
        String audience = String.valueOf(platform.setting("mcp_oauth_audience")).trim();
        if (audience.isEmpty()) throw new OoaException("CR.UNAUTHENTICATED", "MCP sign-in with OAuth is not set up", "An administrator sets the MCP audience in Settings > AI assistants.");
        Map<String, Object> claims;
        try { claims = sso.verify(jwt, audience, null); }
        catch (OoaException e) { audit.record("mcp", "auth.mcp_oauth", "user", null, e.getMessage(), "failed", ip); throw new OoaException("CR.UNAUTHENTICATED", "The access token was refused: " + e.getMessage(), "Get a new access token from your identity provider and use it in place of the old one."); }
        String scope = String.valueOf(platform.setting("mcp_oauth_scope")).trim();
        if (!scope.isEmpty()) {
            String granted = claims.get("scp") instanceof String sc ? sc : claims.get("scope") instanceof String sc2 ? sc2 : "";
            if (!Arrays.asList(granted.split("\\s+")).contains(scope)) throw new OoaException("CR.FORBIDDEN", "The access token lacks the scope " + scope, "Make a token with the scope the message names, or ask an administrator to.");
        }
        Map<String, Object> r = db.one("SELECT * FROM users WHERE sso_subject = ?", claims.get("iss") + "|" + claims.get("sub"));
        for (String k : new String[] { "email", "preferred_username", "upn" }) {
            if (r != null) break;
            if (claims.get(k) instanceof String v && !v.isBlank()) r = db.one("SELECT * FROM users WHERE LOWER(username) = ?", v.trim().toLowerCase(Locale.ROOT));
        }
        if (r == null) throw new OoaException("CR.UNAUTHENTICATED", "No One CommandCenter account belongs to this access token", "Sign in to One CommandCenter once with single sign-on, or ask an administrator for an account.");
        if (!Boolean.TRUE.equals(r.get("enabled"))) throw new OoaException("CR.UNAUTHENTICATED", "This account is disabled", "Ask an administrator to enable your account in Manage > Users.");
        User u = user(r);
        licensing.checkSignIn(u);
        // signed in through the identity provider: the local first-time password change does not apply (as for SSO sign-in)
        return new User(u.id(), u.username(), u.role(), u.displayName(), false, u.mfaEnabled(), true);
    }

    /** A credential One CommandCenter itself needs (for example the SSO client secret), from a vault folder or its external vault. */
    public String systemCredential(String ref) {
        String[] p = ref.split("/");
        if (p.length != 3) throw new OoaException("CR.BAD_INPUT", "Use a vault reference: vault folder/credential/attribute");
        Map<String, Object> l = db.one("SELECT * FROM lockers WHERE name = ?", p[0]);
        if (l == null) throw new OoaException("VAULT.NOT_FOUND", "Vault folder " + p[0] + " not found", "Check the credential's name and folder in Manage > Credentials, and that the agent's user may use it.");
        if (l.get("external") != null) return readExternal(l, p[1], p[2]);
        Map<String, Object> c = db.one("SELECT ciphertext FROM credentials WHERE locker = ? AND name = ? AND attribute = ?", p[0], p[1], p[2]);
        if (c == null) throw new OoaException("VAULT.NOT_FOUND", "Credential '" + ref + "' not found", "Check the credential's name and folder in Manage > Credentials, and that the agent's user may use it.");
        audit.record("system", "credential.read", "credential", ref, Map.of("for", "command center"), "ok", null);
        return vault.decrypt((String) c.get("ciphertext"), ref);
    }

    /**
     * Local recovery for a forgotten password, run from the console of One CommandCenter machine (`ooa reset-admin`):
     * gives the user a new one-time password, re-enables and unlocks the account, ends its sessions and records it in
     * the Audit trail. Only someone who can open the data folder can run it.
     */
    public String recoverUser(String username) {
        Map<String, Object> r = db.one("SELECT id, role FROM users WHERE username = ?", username);
        if (r == null) throw new OoaException("CR.NOT_FOUND", "There is no user called " + username, "Check the user name in Manage > Users.");
        String temp = Security.token(12);
        db.update("UPDATE users SET password_hash = ?, must_change = TRUE, enabled = TRUE, failed = 0, locked_until = NULL WHERE id = ?",
                Security.hashPassword(temp.toCharArray()), r.get("id"));
        mfa.clear((String) r.get("id"));   // a lost authenticator is a common reason for recovery; it is set up again
        db.update("DELETE FROM sessions WHERE user_id = ?", r.get("id"));
        audit.record("system (local console)", "user.recover", "user", username, Map.of("role", r.get("role")), "ok", null);
        return temp;
    }

    /** User names with their roles, for the recovery command. */
    public List<Map<String, Object>> userNames() { return db.query("SELECT username, role, enabled FROM users ORDER BY username"); }

    public static Map<String, Object> publicUser(User u) {
        return Map.of("id", u.id(), "username", u.username(), "role", u.role(), "display_name", u.displayName() == null ? u.username() : u.displayName(),
                "must_change", u.mustChange(), "permissions", Rbac.permissions(u.role()), "mfa_enabled", u.mfaEnabled());
    }

    /** The signed-in user with permissions from custom roles too. */
    public Map<String, Object> me(User u) {
        Map<String, Object> m = new LinkedHashMap<>(publicUser(u));
        // the console signs out after idle_minutes without activity, and warns password_expiry_warn_days before a password must change
        int idle = platform.intSetting("idle_minutes");
        if (idle > 0) m.put("idle_minutes", idle);
        int maxDays = platform.intSetting("password_max_days"), warn = platform.intSetting("password_expiry_warn_days");
        if (maxDays > 0 && warn > 0) {
            Map<String, Object> r = db.one("SELECT password_changed, created, sso_subject FROM users WHERE id = ?", u.id());
            Object changed = r == null ? null : r.get("password_changed") != null ? r.get("password_changed") : r.get("created");
            if (changed != null && r.get("sso_subject") == null) {
                long left = Duration.between(now(), Instant.parse(changed.toString()).plus(Duration.ofDays(maxDays))).toDays();
                if (left >= 0 && left <= warn) m.put("password_expires_in_days", left);
            }
        }
        m.put("permissions", permissionsOf(u));
        m.put("may_replace_live", approvalOn() || can(u, "repo.production"));   // Studio offers "Make this the live version" by it
        m.put("roles", rolesOf(u.username(), u.role()));
        if (tenant != null) {
            m.put("tenant", tenant);
            // G4: on the cloud, My account links to the person's account on the company website (their workspaces, sign-in)
            String account = System.getProperty("ooa.account.url", System.getenv("OOA_ACCOUNT_URL"));
            m.put("account_url", account == null || account.isBlank() ? "https://www.oneofficeautomation.com/account" : account.trim());
        }
        // team leads change their own team's members; the console shows them the Teams page for it
        m.put("leads_team", count("SELECT COUNT(*) AS n FROM team_members WHERE username = ? AND team_role = 'lead'", u.username()) > 0);
        // Setup > Install and set up in the menu: administrators, unless an administrator switched it off for everyone
        // Studio, once signed in, writes AGENTS.md for coding assistants only while this is on (Phase 1.8)
        m.put("studio_agents_md", platform.intSetting("studio_agents_md") == 1);
        m.put("studio_draft_seconds", platform.intSetting("studio_draft_seconds"));   // how often Studio keeps a draft of unsaved changes
        if (mfa.setupNeeded(u)) m.put("mfa_setup_required", true);
        Object note = platform.setting("announcement");
        if (note instanceof String n && !n.isBlank()) m.put("announcement", n);
        Map<String, Object> env = platform.environment();
        if (env != null) m.put("environment", env);
        String zone = String.valueOf(platform.setting("default_time_zone")).trim();
        if (!zone.isEmpty()) m.put("default_time_zone", zone);
        Map<String, Object> lic = licensing.status(u);
        if (lic.get("banner") != null) m.put("license_banner", lic.get("banner"));
        return m;
    }

    /** Resolves a session token (sliding expiry); null when missing, expired or the user is disabled. */
    public User session(String token) {
        if (token == null || token.isBlank()) return null;
        Map<String, Object> r = db.one("SELECT u.*, s.expires AS s_expires FROM sessions s JOIN users u ON u.id = s.user_id WHERE s.token_hash = ?", Security.sha256(token));
        if (r == null || !Boolean.TRUE.equals(r.get("enabled")) || Instant.parse(r.get("s_expires").toString()).isBefore(now())) return null;
        db.update("UPDATE sessions SET expires = ? WHERE token_hash = ?", now().plus(platform.sessionLength()), Security.sha256(token));
        User u = user(r);
        licensing.checkSignIn(u);
        return u;
    }

    public void logout(String token, User u, String ip) {
        db.update("DELETE FROM sessions WHERE token_hash = ?", Security.sha256(token));
        audit.record(u.username(), "auth.logout", "user", u.username(), null, "ok", ip);
    }

    public void changePassword(User u, String current, String next, String token, String ip) {
        Map<String, Object> r = db.one("SELECT password_hash, password_history FROM users WHERE id = ?", u.id());
        if (!Security.verifyPassword(current == null ? new char[0] : current.toCharArray(), (String) r.get("password_hash"))) {
            audit.record(u.username(), "user.change_password", "user", u.username(), null, "failed", ip);
            throw new OoaException("CR.LOGIN_FAILED", "The current password is wrong", "Type your current password again; Forgot password on the sign-in page resets it if you no longer know it.");
        }
        String problem = Security.passwordProblem(next, u.username(), platform.intSetting("password_min_length"),
                platform.intSetting("password_needs_mixed_case") == 1, platform.intSetting("password_needs_symbol") == 1);
        if (problem != null) throw new OoaException("CR.WEAK_PASSWORD", problem, "Choose a password that meets the rule the message names (Manage > Policies shows the password rules).");
        // a new password stays for at least password_min_days, unless it must be changed (a reset or an expired one)
        int minDays = platform.intSetting("password_min_days");
        Map<String, Object> when = db.one("SELECT password_changed, must_change FROM users WHERE id = ?", u.id());
        if (minDays > 0 && !Boolean.TRUE.equals(when.get("must_change")) && when.get("password_changed") != null
                && Instant.parse(when.get("password_changed").toString()).isAfter(now().minus(Duration.ofDays(minDays))))
            throw new OoaException("CR.WEAK_PASSWORD", "A new password can be changed again after " + minDays + " day" + (minDays == 1 ? "" : "s") + ".",
                    "Ask an administrator to reset it if you must change it now.");
        if (current.equals(next)) throw new OoaException("CR.WEAK_PASSWORD", "Choose a different password from the current one.", "Choose a new password that differs from the current one.");
        // password history: none of the last N passwords again
        int keep = platform.intSetting("password_history");
        List<String> history = new ArrayList<>(r.get("password_history") == null || ((String) r.get("password_history")).isBlank() ? List.of() : List.of(((String) r.get("password_history")).split(",")));
        if (keep > 0) for (String old : history.subList(0, Math.min(keep, history.size())))
            if (Security.verifyPassword(next.toCharArray(), old)) throw new OoaException("CR.WEAK_PASSWORD", "Choose a password you have not used for your last " + keep + " passwords.", "Choose a password you have not used recently.");
        history.add(0, (String) r.get("password_hash"));
        String kept = keep > 0 ? String.join(",", history.subList(0, Math.min(keep, history.size()))) : null;
        db.tx(() -> {
            db.update("UPDATE users SET password_hash = ?, must_change = FALSE, password_history = ?, password_changed = ? WHERE id = ?", Security.hashPassword(next.toCharArray()), kept, now(), u.id());
            db.update("DELETE FROM sessions WHERE user_id = ? AND token_hash <> ?", u.id(), Security.sha256(token));
            return null;
        });
        audit.record(u.username(), "user.change_password", "user", u.username(), null, "ok", ip);
    }

    public List<Map<String, Object>> users(User by) {
        people.requireListPeople(by);
        return db.query("SELECT id, username, display_name, first_name, last_name, description, email, role, enabled, must_change, last_login, created, locked_until, mfa_enabled FROM users ORDER BY username");
    }

    /** One user with their teams and default runner (by id or user name); manage review P6/P1: where the account comes from, and whether the caller may act on them. */
    public Map<String, Object> userDetail(User by, String idOrName) {
        people.requireListPeople(by);
        Map<String, Object> u = db.one("SELECT id, username, display_name, first_name, last_name, description, email, role, enabled, must_change, last_login, created, locked_until, mfa_enabled, directory, sso_subject FROM users WHERE id = ? OR username = ?", idOrName, idOrName);
        if (u == null) throw notFound("User");
        Map<String, Object> m = new LinkedHashMap<>(u);
        m.remove("sso_subject");
        m.put("source", People.source(u));
        boolean mayAct = true;
        try { people.requireMayActOn(by, u, "change them"); } catch (OoaException e) { mayAct = false; }
        m.put("may_act", mayAct);
        boolean mayUnlock = can(by, People.RESET);
        if (mayUnlock) try { people.requireMayUnlock(by, u); } catch (OoaException e) { mayUnlock = false; }
        m.put("may_unlock", mayUnlock);
        m.put("roles", rolesOf((String) u.get("username"), (String) u.get("role")));
        m.put("further_roles", extraRoles.getOrDefault((String) u.get("username"), List.of()));
        m.put("teams", teams.teamsOf((String) u.get("username")));
        Map<String, Object> d = db.one("SELECT device_id FROM user_devices WHERE username = ?", u.get("username"));
        m.put("default_device", d == null ? null : d.get("device_id"));
        return m;
    }

    /**
     * Deletes a user: their sign-ins, API keys, default runner, team places, personal vault values and every rule that
     * names them go. Refused while they own schedules, triggers, Agent APIs, vault folders or running queues, so nothing
     * stops working unseen. The audit trail keeps their name.
     */
    /**
     * What runs as this person or depends on them: schedules and triggers they own or that run as them, Agent APIs
     * whose calls run as them, work queues processed as them, vault folders they alone own, and live apps whose buttons
     * use their rights (run review part 2, A7 and M7). Deleting is refused while the list is not empty; disabling is
     * allowed, but the Users page shows the list first, because each of these stops working.
     */
    List<String> ownedBy(String name) {
        List<String> owned = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT name FROM schedules WHERE created_by = ? OR run_as = ?", name, name)) owned.add("schedule " + r.get("name"));
        for (Map<String, Object> r : db.query("SELECT name FROM triggers WHERE created_by = ? OR run_as = ?", name, name)) owned.add("trigger " + r.get("name"));
        for (Map<String, Object> r : db.query("SELECT name FROM api_tasks WHERE created_by = ?", name)) owned.add("Agent API " + r.get("name"));
        for (Map<String, Object> r : db.query("SELECT name FROM queues WHERE processing = TRUE AND run_as = ?", name)) owned.add("work queue " + r.get("name"));
        for (Map<String, Object> l : db.query("SELECT name, owners FROM lockers")) if (csv(l.get("owners")).equals(List.of(name))) owned.add("vault folder " + l.get("name") + " (only owner)");
        try {   // apps: their named owner, or the publisher when none is named (the owner column comes with the apps module)
            for (Map<String, Object> r : db.query("SELECT name FROM apps WHERE owner = ? OR (owner IS NULL AND published_by = ?)", name, name)) owned.add("app " + r.get("name"));
        } catch (RuntimeException noAppsModule) {
            for (Map<String, Object> r : db.query("SELECT name FROM apps WHERE published_by = ?", name)) owned.add("app " + r.get("name"));
        }
        return owned;
    }

    /** Run review part 2 (A7, M7): what stops working if this person is disabled, for the Users page to show first. */
    public Map<String, Object> userOwns(User by, String idOrName) {
        people.requireListPeople(by);
        Map<String, Object> u = db.one("SELECT username FROM users WHERE id = ? OR username = ?", idOrName, idOrName);
        if (u == null) throw notFound("User");
        return Map.of("owns", ownedBy((String) u.get("username")));
    }

    public void deleteUser(User by, String idOrName, String ip) {
        require(by, People.DELETE, "delete users");
        Map<String, Object> u = db.one("SELECT id, username, role FROM users WHERE id = ? OR username = ?", idOrName, idOrName);
        if (u == null) throw notFound("User");
        String name = (String) u.get("username");
        if (name.equals(by.username())) throw new OoaException("CR.BAD_INPUT", "You cannot delete yourself", "Ask another administrator to delete your account.");
        people.requireMayActOn(by, u, "delete them");   // manage review P1
        List<String> owned = ownedBy(name);
        if (!owned.isEmpty()) throw new OoaException("CR.IN_USE", name + " still owns " + String.join(", ", owned), "Hand those to someone else first, or disable the user instead.", false, Map.of("owns", owned));
        String p = "user:" + name;
        db.tx(() -> {
            people.keepAnAdmin((String) u.get("id"));   // manage review P3: never the last enabled administrator
            // manage review P4: who may run as them, and whom they may run as, go with them (a new account of the same name gets none of it)
            db.update("DELETE FROM run_as_grants WHERE run_as = ? OR principal = ?", name, p);
            db.update("DELETE FROM license_assignments WHERE principal_type = 'user' AND principal = ?", name);
            db.update("DELETE FROM sessions WHERE user_id = ?", u.get("id"));
            db.update("DELETE FROM api_keys WHERE user_id = ?", u.get("id"));
            db.update("DELETE FROM user_devices WHERE username = ?", name);
            db.update("DELETE FROM team_members WHERE username = ?", name);
            db.update("DELETE FROM credential_user_values WHERE username = ?", name);
            db.update("DELETE FROM user_global_values WHERE username = ?", name);
            db.update("DELETE FROM user_roles WHERE username = ?", name);
            db.update("DELETE FROM folder_permissions WHERE principal = ?", p);
            db.update("DELETE FROM queue_members WHERE principal = ?", p);
            for (Map<String, Object> l : db.query("SELECT name, owners, managers, participants, consumers FROM lockers")) {
                List<String> o = new ArrayList<>(csv(l.get("owners"))), m = new ArrayList<>(csv(l.get("managers"))), pa = new ArrayList<>(csv(l.get("participants"))), c = new ArrayList<>(csv(l.get("consumers")));
                if (o.remove(name) | m.remove(p) | pa.remove(p) | c.remove(p))
                    db.update("UPDATE lockers SET owners = ?, managers = ?, participants = ?, consumers = ? WHERE name = ?", String.join(",", o), String.join(",", m), String.join(",", pa), String.join(",", c), l.get("name"));
            }
            db.update("UPDATE credential_meta SET owner = NULL WHERE owner = ?", name);
            db.update("DELETE FROM users WHERE id = ?", u.get("id"));
            return null;
        });
        loadUserRoles();
        audit.record(by.username(), "user.delete", "user", name, null, "ok", ip);
    }

    /** Users searched, filtered, sorted and paged on the server, with the total (manage review P9: People.usersPage). */
    public Map<String, Object> usersPage(User by, Map<String, String> q) { return people.usersPage(by, q); }

    static Map<String, Object> page(String key, List<Map<String, Object>> rows, Map<String, String> q) {
        int offset = Math.max(0, intOr(q.get("offset"), 0)), limit = Math.max(1, Math.min(1000, intOr(q.get("limit"), 1000)));
        return Map.of(key, rows.subList(Math.min(offset, rows.size()), Math.min(rows.size(), offset + limit)), "total", rows.size());
    }

    /** Refuses a new name that is taken, in any case ("Finance" and "finance" would be read as one). The query finds LOWER(name). */
    void nameFree(String sql, String what, String name) {
        Map<String, Object> taken = db.one(sql, name.toLowerCase(Locale.ROOT));
        if (taken != null) throw new OoaException("CR.CONFLICT", "A " + what + " called '" + taken.values().iterator().next() + "' already exists", "Choose another name, or open the one that has it.");
    }

    public Map<String, Object> createUser(User by, String username, String display, String role, String ip) {
        require(by, People.CREATE, "create users");
        if (username == null || !username.matches("^[A-Za-z0-9_.@-]{3,80}$")) throw new OoaException("CR.BAD_INPUT", "User names use 3-80 letters, digits, . _ @ -");
        if (role == null || role.isBlank()) throw new OoaException("CR.BAD_INPUT", "The user needs a role", "Give a built-in role, such as viewer, or one of your own roles.");
        requireAssignable(role);
        people.requireMayAssign(by, role);   // manage review P1: admin only by administrators; other roles within your own permissions
        nameFree("SELECT username FROM users WHERE LOWER(username) = ?", "user", username);
        String temp = Security.token(12);
        db.update("INSERT INTO users (id, username, display_name, password_hash, role, enabled, must_change, failed, created) VALUES (?,?,?,?,?,?,?,?,?)",
                id("usr"), username, display == null || display.isBlank() ? username : display, Security.hashPassword(temp.toCharArray()), role, true, true, 0, now());
        audit.record(by.username(), "user.create", "user", username, Map.of("role", role), "ok", ip);
        return Map.of("username", username, "temporary_password", temp);
    }

    public void updateUser(User by, String userId, Map<String, Object> changes, String ip) {
        require(by, People.EDIT, "change users");
        Map<String, Object> r = db.one("SELECT * FROM users WHERE id = ?", userId);
        if (r == null) throw notFound("User");
        boolean self = userId.equals(by.id());
        if (changes.containsKey("enabled") && !(changes.get("enabled") instanceof Boolean))
            throw new OoaException("CR.BAD_INPUT", "Whether the account is enabled is true or false", "Send enabled as true or false.");
        people.requireMayActOn(by, r, "change them");   // manage review P1
        boolean roleChange = changes.containsKey("role") && !String.valueOf(changes.get("role")).equals(r.get("role"));
        boolean enabledChange = changes.containsKey("enabled") && Boolean.TRUE.equals(changes.get("enabled")) != Boolean.TRUE.equals(r.get("enabled"));
        people.requireConsoleOwns(r, roleChange, enabledChange);   // manage review P6: the directory owns these for the people it provides
        db.tx(() -> {
            if (changes.containsKey("role")) {
                String role = String.valueOf(changes.get("role"));
                requireAssignable(role);
                if (self && !role.equals("admin") && "admin".equals(r.get("role"))) throw new OoaException("CR.BAD_INPUT", "You cannot remove your own administrator role", "Ask another administrator to change it.");
                if (roleChange) {
                    people.requireNotOwnRoles(by, (String) r.get("username"));
                    people.requireMayAssign(by, role);
                    if ("admin".equals(r.get("role"))) people.requireMayAssign(by, "admin");   // taking the administrator role away
                    if (!role.equals("admin")) people.keepAnAdmin(userId);
                }
                db.update("UPDATE users SET role = ? WHERE id = ?", role, userId);
            }
            if (changes.containsKey("enabled")) {
                boolean en = Boolean.TRUE.equals(changes.get("enabled"));
                if (self && !en) throw new OoaException("CR.BAD_INPUT", "You cannot disable your own account", "Ask another administrator to disable it.");
                if (!en) people.keepAnAdmin(userId);   // manage review P3: checked with every administrator's row locked
                db.update("UPDATE users SET enabled = ? WHERE id = ?", en, userId);
                if (!en) db.update("DELETE FROM sessions WHERE user_id = ?", userId);
            }
            if (changes.get("display_name") instanceof String d) db.update("UPDATE users SET display_name = ? WHERE id = ?", d, userId);
            if (changes.containsKey("email")) {
                // used to link single sign-on accounts, so one address belongs to one person
                String e = changes.get("email") == null ? "" : String.valueOf(changes.get("email")).strip().toLowerCase(Locale.ROOT);
                if (!e.isEmpty() && (e.length() > 200 || !e.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$"))) throw new OoaException("CR.BAD_INPUT", "Not an e-mail address: " + e);
                if (!e.isEmpty() && db.one("SELECT id FROM users WHERE LOWER(email) = ? AND id <> ?", e, userId) != null)
                    throw new OoaException("CR.CONFLICT", "Another user has the e-mail address " + e, "Use another e-mail address, or change the other user's address first.");
                db.update("UPDATE users SET email = ? WHERE id = ?", e.isEmpty() ? null : e, userId);
            }
            for (String f : List.of("first_name", "last_name", "description")) {
                if (!changes.containsKey(f)) continue;
                String v = changes.get(f) == null ? null : String.valueOf(changes.get(f)).strip();
                if (v != null && v.length() > (f.equals("description") ? 500 : 100)) throw new OoaException("CR.BAD_INPUT", f.replace('_', ' ') + " is too long");
                switch (f) {
                    case "first_name" -> db.update("UPDATE users SET first_name = ? WHERE id = ?", v, userId);
                    case "last_name" -> db.update("UPDATE users SET last_name = ? WHERE id = ?", v, userId);
                    default -> db.update("UPDATE users SET description = ? WHERE id = ?", v, userId);
                }
            }
            if (changes.containsKey("further_roles")) {
                // roles beyond the main one; administrator stays a main role, so admin counts stay exact
                List<String> extra = new ArrayList<>(), had = extraRoles.getOrDefault((String) r.get("username"), List.of());
                for (String x : csv(changes.get("further_roles"))) {
                    requireAssignable(x);
                    if (x.equals("admin")) throw new OoaException("CR.BAD_INPUT", "Administrator can only be a main role", "Make it their main role instead.");
                    if (!extra.contains(x)) extra.add(x);
                }
                // manage review P1: not your own; only roles within your own permissions, given or taken away
                if (!new HashSet<>(extra).equals(new HashSet<>(had))) people.requireNotOwnRoles(by, (String) r.get("username"));
                for (String x : extra) if (!had.contains(x)) people.requireMayAssign(by, x);
                for (String x : had) if (!extra.contains(x)) people.requireMayAssign(by, x);
                db.update("DELETE FROM user_roles WHERE username = ?", r.get("username"));
                for (String x : extra) db.update("INSERT INTO user_roles (username, role) VALUES (?,?)", r.get("username"), x);
            }
            return null;
        });
        loadUserRoles();
        audit.record(by.username(), "user.update", "user", (String) r.get("username"), changes, "ok", ip);
    }

    /** Unlocks an account locked after failed sign-ins ; the password stays as it is. */
    public void unlockUser(User by, String userId, String ip) { people.unlock(by, userId, ip); }

    /** Manage review P2: a reason is required, the person is told by e-mail, and someone with more rights than you needs an administrator. */
    public Map<String, Object> resetPassword(User by, String userId, String reason, String ip) { return people.resetPassword(by, userId, reason, ip); }

    // ===================== repository =====================

    public List<Map<String, Object>> repoList(User by, String q) { return repoList(by, q, null, false); }

    /**
     * Agents the caller may see (folder permissions), optionally in one folder and below, with the caller's access and
     * the version labels. deleted lists deleted agents instead, for recovery. Each also says, for its latest version, where
     * it can run (platform), its size and the code analysis found (errors and warnings), as the Public list shows them.
     */
    public List<Map<String, Object>> repoList(User by, String q, String folder, boolean deleted) {
        require(by, "repo.view", "view the agent repository");
        if (deleted) require(by, "repo.delete", "see deleted agents");
        String like = "%" + (q == null ? "" : q.toLowerCase(Locale.ROOT)) + "%";
        String in = folder == null || folder.isBlank() ? null : Folders.normalize(folder) + "/";
        Map<String, Map<String, String>> perms = folders.entries();
        List<String> mine = teams.principalsOf(by.username(), by.role());
        Map<String, List<Object>> labels = new HashMap<>();
        for (Map<String, Object> l : db.query("SELECT path, label, version FROM bot_labels ORDER BY label"))
            labels.computeIfAbsent((String) l.get("path"), k -> new ArrayList<>()).add(Map.of("label", l.get("label"), "version", l.get("version")));
        Map<String, String> latest = new HashMap<>();
        for (Map<String, Object> v : db.query("SELECT b.path, v.content FROM bots b JOIN bot_versions v ON v.path = b.path AND v.version = b.latest_version"))
            latest.put((String) v.get("path"), (String) v.get("content"));
        Map<String, Map<String, Object>> analysis = new HashMap<>();
        for (Map<String, Object> a : db.query("SELECT path, version, violations FROM code_analysis")) {
            @SuppressWarnings("unchecked") List<Map<String, Object>> v = (List<Map<String, Object>>) JsonLite.parse(String.valueOf(a.get("violations")));
            long errors = v.stream().filter(x -> "error".equals(x.get("severity"))).count();
            analysis.put(a.get("path") + "#" + a.get("version"), Map.of("errors", errors, "warnings", v.size() - errors));
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> b : db.query("SELECT path, bot_id, name, description, latest_version, production_version, locked_by, locked_at, updated, updated_by, minutes_saved, " +
                "deleted_at, deleted_by FROM bots WHERE (LOWER(path) LIKE ? OR LOWER(COALESCE(description, '')) LIKE ? OR LOWER(bot_id) LIKE ?) AND deleted_at IS " + (deleted ? "NOT NULL" : "NULL") +
                " ORDER BY path", like, like, like)) {
            String path = (String) b.get("path");
            if (in != null && !path.startsWith(in)) continue;
            String access = folders.accessToFolder(mine, by.role(), Folders.folderOf(path), perms);
            if (access.equals("none")) continue;
            Map<String, Object> m = new LinkedHashMap<>(b);
            if (!deleted) { m.remove("deleted_at"); m.remove("deleted_by"); }
            m.put("folder", Folders.folderOf(path));
            m.put("access", access);
            m.put("labels", labels.getOrDefault(path, List.of()));
            String content = latest.get(path);
            if (content != null) {
                m.put("platform", com.oneofficeautomation.runner.Platforms.of(content));
                m.put("size", content.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
            }
            Map<String, Object> found = analysis.get(path + "#" + b.get("latest_version"));
            if (found != null) m.put("analysis", found);
            out.add(m);
        }
        return out;
    }

    public List<Map<String, Object>> versions(User by, String path) {
        require(by, "repo.view", "view the agent repository");
        folders.require(by, path, "view", "view agents");
        Map<String, List<String>> byVersion = new HashMap<>();
        for (Map<String, Object> l : db.query("SELECT label, version FROM bot_labels WHERE path = ?", path))
            byVersion.computeIfAbsent(String.valueOf(l.get("version")), k -> new ArrayList<>()).add((String) l.get("label"));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> v : db.query("SELECT version, sha256, comment, author, created FROM bot_versions WHERE path = ? ORDER BY version DESC", path)) {
            Map<String, Object> m = new LinkedHashMap<>(v);
            m.put("labels", byVersion.getOrDefault(String.valueOf(v.get("version")), List.of()));
            out.add(m);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> content(String path, Object version) {
        Map<String, Object> b = db.one("SELECT latest_version, production_version, deleted_at FROM bots WHERE path = ?", path);
        if (b == null) throw notFound("Agent " + path);
        if (b.get("deleted_at") != null) throw new OoaException("CR.DELETED", "Agent " + path + " was deleted", "Recover it in the agent repository (Deleted agents) to use it again.");
        Object v = version == null || "latest".equals(version) ? b.get("latest_version") : "production".equals(version) ? b.get("production_version") : version;
        if (v instanceof String label && !label.matches("^\\d+$")) {
            // a version label (for example UAT), set in the agent repository
            Map<String, Object> l = db.one("SELECT version FROM bot_labels WHERE path = ? AND label = ?", path, label);
            if (l == null) throw new OoaException("CR.NOT_FOUND", "Agent " + path + " has no version labelled '" + label + "'", "Check the version labels on the agent's Versions tab, or use production or latest.");
            v = l.get("version");
        }
        if (v == null) throw new OoaException("CR.NO_PRODUCTION", "Agent " + path + " has no live production version", "Set a live production version in the agent repository.");
        Map<String, Object> row = db.one("SELECT content, version, sha256 FROM bot_versions WHERE path = ? AND version = ?", path, Integer.parseInt(String.valueOf(v)));
        if (row == null) throw notFound("Version " + v + " of " + path);
        // the checksum taken at check-in must still match: a version changed in the database is never sent to a runner or editor
        if (row.get("sha256") != null && !Security.sha256((String) row.get("content")).equals(row.get("sha256")))
            throw new OoaException("CR.AGENT_TAMPERED", "Version " + v + " of " + path + " was changed after check-in (checksum mismatch)", "Check the audit trail, then check the agent in again from OneAgentStudio.");
        return Map.of("version", row.get("version"), "flow", JsonLite.parse((String) row.get("content")));
    }

    public Map<String, Object> getBot(User by, String path, Object version) {
        require(by, "repo.view", "view the agent repository");
        folders.require(by, path, "view", "view agents");
        return content(path, version);
    }

    public Map<String, Object> checkout(User by, String path, String ip) { return checkout(by, path, null, ip); }

    /** Checks an agent out: locks it for the person and gives its latest version, or the version asked for. */
    public Map<String, Object> checkout(User by, String path, Object version, String ip) {
        require(by, "repo.checkin", "check out agents");
        folders.require(by, path, "edit", "check out agents");
        return db.tx(() -> {
            Map<String, Object> b = db.one("SELECT locked_by, locked_at FROM bots WHERE path = ?", path);
            if (b == null) throw notFound("Agent " + path);
            if (b.get("locked_by") != null && !by.username().equals(b.get("locked_by")))
                throw new OoaException("CR.LOCKED", "Checked out by " + b.get("locked_by") + " since " + b.get("locked_at"), "Ask them to check it in, or an administrator to undo the check-out.");
            db.update("UPDATE bots SET locked_by = ?, locked_at = ? WHERE path = ?", by.username(), now(), path);
            Map<String, Object> got = content(path, version == null || "".equals(version) ? "latest" : version);
            audit.record(by.username(), "repo.checkout", "bot", path, Map.of("version", got.get("version")), "ok", ip);
            return got;
        });
    }

    public void undoCheckout(User by, String path, String ip) {
        require(by, "repo.checkin", "check out agents");
        folders.require(by, path, "edit", "undo check-outs");
        Map<String, Object> b = db.one("SELECT locked_by FROM bots WHERE path = ?", path);
        if (b == null) throw notFound("Agent " + path);
        if (b.get("locked_by") == null) return;
        if (!by.username().equals(b.get("locked_by")) && !can(by, "repo.production"))
            throw new OoaException("CR.LOCKED", "Only " + b.get("locked_by") + " or an administrator can undo this check-out", "Ask the person who checked it out to check it in, or ask an administrator to undo the check-out.");
        db.update("UPDATE bots SET locked_by = NULL, locked_at = NULL WHERE path = ?", path);
        audit.record(by.username(), "repo.undo_checkout", "bot", path, Map.of("was_locked_by", b.get("locked_by")), "ok", ip);
    }

    /** Validates and stores a new version. Existing bots must be checked out by the same user. */
    public Map<String, Object> checkin(User by, String path, Map<String, Object> flow, String comment, boolean makeProduction, String ip) {
        return checkin(by, path, flow, comment, makeProduction, null, ip);
    }

    /**
     * As above; with {@code baseVersion} (RU-061) the new version must follow that one: a newer version checked in by
     * someone else meanwhile refuses it (CR.CONFLICT) instead of being overwritten. Without it, as before.
     */
    public Map<String, Object> checkin(User by, String path, Map<String, Object> flow, String comment, boolean makeProduction, Integer baseVersion, String ip) {
        requireMayBuild(by, flow);
        return storeVersion(by, path, flow, comment, makeProduction, true, baseVersion, ip);
    }

    /** What the licence asks of whoever adds a version, at check-in and import: a builder's seat, and only toolkits the seat includes. */
    public void requireMayBuild(User by, Map<String, Object> flow) {
        licensing.requireDeveloper(by);
        licensing.checkCitizen(by, flow);
    }

    /** The toolkits' manifests, what Studio shows for each command (S5: the Studio area of AI assistants). */
    public List<Map<String, Object>> toolkitManifests() { return registry.allManifests(); }

    /** Validates a flow for the path as check-in does (toolkits, schema, workflow or form rules); returns the problems. */
    public List<Map<String, Object>> problemsOf(String path, Map<String, Object> flow) {
        if (!FlowFiles.isDefinition(path)) { platform.checkToolkits(flow); return validator.validate(flow); }
        // workflows and forms: the module that runs them checks them (orchestration); without it they are kept as they are
        if (modules != null) for (Map.Entry<String, ModuleContext.DefinitionCheck> c : modules.definitionChecks.entrySet())
            if (path.endsWith(c.getKey())) return c.getValue().problems(flow);
        return List.of();
    }

    /**
     * Stores a new version. With checkedOut, an existing agent must be checked out by the same user (check-in); without
     * it (import), the agent must not be checked out by someone else.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> storeVersion(User by, String path, Map<String, Object> flow, String comment, boolean asProduction, boolean checkedOut, String ip) {
        return storeVersion(by, path, flow, comment, asProduction, checkedOut, null, ip);
    }

    /** Whether a version goes live only after someone else approves it (governance's Approval before production). */
    boolean approvalOn() { return modules != null && modules.productionGate != null && modules.productionGate.required(); }

    /**
     * Replacing a live version needs the go-live right, at check-in and import as under Versions. An agent without a
     * live version may get its first one from whoever may check it in, or nothing could run it. With approval on, the
     * version waits for a decision instead, so nothing is asked here.
     */
    public void requireReplaceLive(User by, String path) {
        if (approvalOn() || can(by, "repo.production")) return;
        Map<String, Object> b = db.one("SELECT production_version FROM bots WHERE path = ?", path);
        if (b != null && b.get("production_version") != null)
            throw new OoaException("CR.FORBIDDEN", "You do not have permission to replace the live version of " + path,
                    "Add the version without making it live. Someone with the right to put versions in production can then make it live under Versions.");
    }

    /** As above; a base version, when given, must still be the latest (RU-061). */
    public Map<String, Object> storeVersion(User by, String givenPath, Map<String, Object> flow, String comment, boolean asProduction, boolean checkedOut, Integer baseVersion, String ip) {
        String path = com.oneofficeautomation.controlroom.repository.RepoNames.composed(givenPath);
        // with approval before production, "as production" becomes a request that someone else approves
        ModuleContext.ProductionGate gate = modules == null ? null : modules.productionGate;
        boolean askApproval = asProduction && approvalOn(), makeProduction = asProduction && !askApproval;
        Map<String, Object> stored = storeVersionNow(by, path, flow, comment, makeProduction, checkedOut, baseVersion, ip);
        if (!askApproval) return stored;
        Map<String, Object> out = new LinkedHashMap<>(stored);
        out.put("production_request", gate.request(by, path, ((Number) stored.get("version")).intValue(), comment, ip));
        return out;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> storeVersionNow(User by, String path, Map<String, Object> flow, String comment, boolean makeProduction, boolean checkedOut, Integer baseVersion, String ip) {
        require(by, "repo.checkin", "check in agents");
        if (path == null || !PATH.matcher(path).matches() || path.contains(".."))
            // RU-080: the message names what is wrong (an apostrophe, a comma ...), not only that the path is invalid
            throw new OoaException("CR.BAD_PATH", "Invalid agent repository path '" + path + "'" + reasonOf(path),
                    "Rename it in OneAgentStudio: use letters, digits, spaces and . _ ( ) -, folders separated by /, and a name ending in .flow.json, e.g. Finance/Invoice approval.flow.json");
        folders.require(by, path, "edit", "check in agents");
        if (makeProduction) folders.require(by, path, "manage", "set live production versions");
        folders.requireNewName(path);
        if (makeProduction) requireReplaceLive(by, path);
        // Workflows and forms are checked in like agents (versions, check-out, live production version) but validated differently.
        boolean workflow = FlowFiles.isWorkflow(path), form = FlowFiles.isForm(path);
        List<Map<String, Object>> problems = problemsOf(path, flow);
        if (!problems.isEmpty()) throw new OoaException("CR.INVALID_BOT", problems.size() + " validation problem(s): " + problems.get(0).get("message"),
                "Fix the problems in OneAgentStudio (Check now lists them) before checking in.", false, Map.of("problems", problems));
        // feature modules may refuse it first (governance: code analysis rules that block check-in)
        if (modules != null) for (ModuleContext.CheckinListener l : modules.checkins) l.before(path, flow);
        boolean definition = workflow || form;
        String ownId = definition ? FlowFiles.definitionId(path) : String.valueOf(flow.get("id"));
        return db.tx(() -> {
            Map<String, Object> other = db.one("SELECT path FROM bots WHERE bot_id = ? AND path <> ?", ownId, path);
            // a workflow or form that was moved keeps its id: another one made where it was gets its own, nobody chose either
            Map<String, Object> self = definition ? db.one("SELECT bot_id FROM bots WHERE path = ?", path) : null;
            String botId = self != null ? (String) self.get("bot_id") : other != null && definition ? FlowFiles.definitionId(path + " " + java.util.UUID.randomUUID()) : ownId;
            if (other != null && !definition) throw new OoaException("CR.DUPLICATE_ID", "Agent id '" + botId + "' is already used by " + (folders.mayView(by, (String) other.get("path")) ? other.get("path") : "an agent in a folder you cannot see"), "Give this agent its own id: in OneAgentStudio, select no step and change Agent id under Properties. Copy and Duplicate give a copy its own id.");
            Map<String, Object> b = db.one("SELECT latest_version, locked_by, production_version, deleted_at FROM bots WHERE path = ?", path);
            if (b != null && b.get("deleted_at") != null)
                throw new OoaException("CR.DELETED", "A deleted agent is at " + path, "Recover it first (Deleted agents), or use another name.");
            String json = JsonLite.write(flow);
            int version;
            if (b == null) {
                if (checkedOut) folders.makeForCheckIn(by, path, ip);   // a new folder in the repository, made and recorded
                version = 1;
                db.update("INSERT INTO bots (path, bot_id, name, description, latest_version, production_version, created, updated, updated_by) VALUES (?,?,?,?,?,?,?,?,?)",
                        path, botId, String.valueOf(flow.getOrDefault("name", botId)), String.valueOf(flow.getOrDefault("description", "")), 1, makeProduction ? 1 : null, now(), now(), by.username());
            } else {
                // RU-061: checked in from an older version than the latest: someone checked in meanwhile, so nothing is overwritten
                if (baseVersion != null && baseVersion != ((Number) b.get("latest_version")).intValue())
                    throw new OoaException("CR.CONFLICT", path + " has a newer version (v" + b.get("latest_version") + ") than v" + baseVersion + ", the one this copy was made from",
                            "Check it out again (your changes are kept), compare it with the latest version under Versions, then check it in.");
                if (checkedOut && !by.username().equals(b.get("locked_by")))
                    throw new OoaException("CR.NOT_CHECKED_OUT", b.get("locked_by") == null ? "Check the agent out before checking in a new version" : "Checked out by " + b.get("locked_by"),
                            "Use Agent check-out first, so two people never overwrite each other's work.");
                if (!checkedOut && b.get("locked_by") != null && !by.username().equals(b.get("locked_by")))
                    throw new OoaException("CR.LOCKED", "Checked out by " + b.get("locked_by"), "Ask them to check it in first.");
                version = ((Number) b.get("latest_version")).intValue() + 1;
                db.update("UPDATE bots SET bot_id = ?, name = ?, description = ?, latest_version = ?, production_version = ?, locked_by = NULL, locked_at = NULL, updated = ?, updated_by = ? WHERE path = ?",
                        botId, String.valueOf(flow.getOrDefault("name", botId)), String.valueOf(flow.getOrDefault("description", "")), version,
                        makeProduction ? version : b.get("production_version"), now(), by.username(), path);
            }
            db.update("INSERT INTO bot_versions (path, version, content, sha256, comment, author, created) VALUES (?,?,?,?,?,?,?)",
                    path, version, json, Security.sha256(json), comment == null ? "" : comment, by.username(), now());
            audit.record(by.username(), checkedOut ? "repo.checkin" : "repo.import", "bot", path, Map.of("version", version, "production", makeProduction, "comment", comment == null ? "" : comment), "ok", ip);
            repositoryChanged(by.username(), path + " v" + version + (comment == null || comment.isBlank() ? "" : ": " + comment.strip()));
            // feature modules hear of the new version (governance: the code analysis report against today's policy)
            if (modules != null) for (ModuleContext.CheckinListener l : modules.checkins) l.checkedIn(by, path, version, flow, comment);
            return Map.of("path", path, "version", version, "created", b == null);
        });
    }

    private static String reasonOf(String path) {
        String why = com.oneofficeautomation.controlroom.repository.RepoNames.problem(path);
        return why == null ? "" : ": " + why;
    }

    /** Makes a version live, or with approval before production asks for it; returns {ok} or {production_request}. */
    public Map<String, Object> setOrRequestProduction(User by, String path, int version, String comment, String ip) {
        ModuleContext.ProductionGate gate = modules == null ? null : modules.productionGate;
        if (gate != null && gate.required()) return Map.of("production_request", gate.request(by, path, version, comment, ip));
        setProduction(by, path, version, ip);
        return Map.of("ok", true);
    }

    public void setProduction(User by, String path, int version, String ip) {
        if (modules != null && modules.productionGate != null && modules.productionGate.required()) throw new OoaException("CR.APPROVAL_REQUIRED", "Production versions need approval", "Ask for approval; another person with the approval right decides.");
        require(by, "repo.production", "set live production versions");
        folders.require(by, path, "manage", "set live production versions");
        if (db.one("SELECT version FROM bot_versions WHERE path = ? AND version = ?", path, version) == null) throw notFound("Version " + version + " of " + path);
        db.update("UPDATE bots SET production_version = ?, updated = ?, updated_by = ? WHERE path = ?", version, now(), by.username(), path);
        audit.record(by.username(), "repo.set_production", "bot", path, Map.of("version", version), "ok", ip);
        repositoryChanged(by.username(), path + ": v" + version + " is live in production");
    }

    /**
     * Deletes an agent: it disappears from the repository and can no longer run, but its versions are kept and it can be
     * recovered. Agents still used by schedules, triggers or work queues are not deleted (those are listed).
     */
    public Map<String, Object> deleteBot(User by, String path, String ip) { return deleteBot(by, path, null, ip); }

    /**
     * Deletes an agent (it can be recovered). Refused while it is checked out by someone else, or while a schedule,
     * trigger, work queue, API task or another agent uses it (remove the references first). The reason, when
     * given, goes into the audit trail.
     */
    public Map<String, Object> deleteBot(User by, String typedPath, String reason, String ip) {
        String path = folders.stored(typedPath);   // who uses it is looked up by this very name
        require(by, "repo.delete", "delete agents");
        folders.require(by, path, "edit", "delete agents");
        Map<String, Object> b = db.one("SELECT locked_by, deleted_at, bot_id FROM bots WHERE path = ?", path);
        if (b == null || b.get("deleted_at") != null) throw notFound("Agent " + path);
        if (b.get("locked_by") != null && !by.username().equals(b.get("locked_by"))) throw new OoaException("CR.LOCKED", "Checked out by " + b.get("locked_by"), "Ask the person who checked it out to check it in, or ask an administrator to undo the check-out.");
        List<String> users = usersOf(by, path, (String) b.get("bot_id"));
        if (!users.isEmpty()) throw new OoaException("CR.IN_USE", "The agent is used by " + String.join(", ", users), "Delete or change those first.", false, Map.of("used_by", users));
        db.update("UPDATE bots SET deleted_at = ?, deleted_by = ?, locked_by = NULL, locked_at = NULL WHERE path = ?", now(), by.username(), path);
        audit.record(by.username(), "repo.delete", "bot", path, reason == null || reason.isBlank() ? null : Map.of("reason", reason.strip()), "ok", ip);
        repositoryChanged(by.username(), path + " deleted");
        return Map.of("deleted", path, "called_by", List.of());   // refused above while another agent calls it
    }

    /** What uses an agent, as the person may see it: things they may not see are counted, not named. */
    private List<String> usersOf(User by, String path, String botId) {
        List<String> out = new ArrayList<>();
        // schedules and triggers of an agent are seen by whoever sees the agent, with the right to the list itself
        addUsers(out, db.query("SELECT id, name FROM schedules WHERE bot_path = ?", path), can(by, "schedules.view") ? null : Set.of(), "schedule", "schedules");
        addUsers(out, db.query("SELECT id, name FROM triggers WHERE bot_path = ?", path), can(by, "triggers.view") ? null : Set.of(), "trigger", "triggers");
        List<Map<String, Object>> queues = db.query("SELECT id, name FROM queues WHERE bot_path = ?", path);
        Set<Object> seenQueues = new HashSet<>();
        if (!queues.isEmpty() && can(by, "queues.view")) for (Map<String, Object> q : platform.queues(by)) seenQueues.add(q.get("id"));
        addUsers(out, queues, seenQueues, "work queue", "work queues");
        addUsers(out, db.query("SELECT id, name FROM api_tasks WHERE bot_path = ?", path), can(by, "apitasks.manage") ? null : Set.of(), "API task", "API tasks");
        out.addAll(AgentRefs.lines(AgentRefs.seen(this, by, parentsOf(botId)), "agent ", "agent", "agents"));
        return out;
    }

    /** Adds "kind name" per row the person may see (null: all of them), then a count of the others. */
    private static void addUsers(List<String> out, List<Map<String, Object>> rows, Set<Object> visible, String one, String many) {
        int hidden = 0;
        for (Map<String, Object> r : rows) if (visible == null || visible.contains(r.get("id"))) out.add(one + " " + r.get("name")); else hidden++;
        if (hidden > 0) out.add(hidden + " " + (hidden == 1 ? one : many) + " you cannot see");
    }

    /**
     * Moves an agent to another folder (keeping its name), with its versions, labels, reports, run history and what
     * runs it. Refused while someone else has it checked out, or a workflow names it by path.
     */
    public Map<String, Object> moveBot(User by, String typedPath, String toFolder, String ip) {
        String path = folders.stored(typedPath);
        // builders move agents in their Private workspace before check-in; in the repository only an administrator does
        require(by, "repo.production", "move agents in the repository");
        Map<String, Object> b = db.one("SELECT locked_by FROM bots WHERE path = ?", path);
        if (b == null) throw notFound("Agent " + path);
        String name = path.substring(path.lastIndexOf('/') + 1);
        String to = (toFolder == null || toFolder.isBlank() ? "" : Folders.normalize(toFolder) + "/") + name;
        if (to.equals(path)) return Map.of("path", to);
        folders.require(by, path, "edit", "move this agent");
        folders.require(by, to, "edit", "move agents into that folder");
        if (b.get("locked_by") != null && !by.username().equals(b.get("locked_by"))) throw new OoaException("CR.LOCKED", "Checked out by " + b.get("locked_by"), "Ask the person who checked it out to check it in, or ask an administrator to undo the check-out.");
        if (db.one("SELECT path FROM bots WHERE path = ?", to) != null) throw new OoaException("CR.CONFLICT", "There is already an agent at " + to, "Choose another name or folder, or delete the agent that is there first.");
        folders.requireNewName(to);
        List<String> refs = new ArrayList<>();
        for (Map<String, Object> w : db.query("SELECT b.path, v.content FROM bots b JOIN bot_versions v ON v.path = b.path AND v.version = b.latest_version WHERE b.path LIKE ? AND b.deleted_at IS NULL", "%.process.json"))
            if (String.valueOf(w.get("content")).contains("\"" + path + "\"")) refs.add((String) w.get("path"));
        if (!refs.isEmpty()) {
            List<String> seen = AgentRefs.lines(AgentRefs.seen(this, by, refs), "", "workflow", "workflows");
            throw new OoaException("CR.IN_USE", "Workflows name this agent by path: " + String.join(", ", seen), "Change those workflows after moving.", false, Map.of("used_by", seen));
        }
        db.tx(() -> {
            db.update("UPDATE bots SET path = ? WHERE path = ?", to, path);
            db.update("UPDATE bot_versions SET path = ? WHERE path = ?", to, path);
            db.update("UPDATE bot_labels SET path = ? WHERE path = ?", to, path);
            db.update("UPDATE code_analysis SET path = ? WHERE path = ?", to, path);
            db.update("UPDATE schedules SET bot_path = ? WHERE bot_path = ?", to, path);
            db.update("UPDATE triggers SET bot_path = ? WHERE bot_path = ?", to, path);
            db.update("UPDATE queues SET bot_path = ? WHERE bot_path = ?", to, path);
            db.update("UPDATE api_tasks SET bot_path = ? WHERE bot_path = ?", to, path);
            db.update("UPDATE runs SET bot_path = ? WHERE bot_path = ?", to, path);
            db.update("UPDATE workflow_runs SET path = ? WHERE path = ?", to, path);
            figures.rollup.agentMoved(path, to);   // monitor review: figures, output names, rate history, KPIs, AI calls, alerts
            folders.renameHooks.agentMoved(path, to);   // what modules keep by agent path (alert rules, dashboards, notices, AI agent steps)
            return null;
        });
        audit.record(by.username(), "repo.move", "bot", path, Map.of("to", to), "ok", ip);
        return Map.of("path", to);
    }

    /**
     * Copies an agent's latest version to a new agent (version 1, not live), with a new agent id. The copy is the
     * caller's to change; its schedules and history are not copied.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> copyBot(User by, String path, String toPath, String ip) {
        // a copy is made in the person's Private workspace (OneAgentStudio's Copy to Private); a copy straight into
        // the repository is for administrators only (for example while reorganising)
        if (!can(by, "repo.production"))
            throw new OoaException("CR.COPY_TO_PRIVATE", "Copies are made in your Private workspace",
                    "Use Copy to Private on the agent in OneAgentStudio's Public tab, change it there, then check it in.");
        Map<String, Object> flow = new LinkedHashMap<>((Map<String, Object>) getBot(by, path, "latest").get("flow"));
        String to = toPath == null || toPath.isBlank() ? path.replaceAll("\\.(flow|process|form)\\.json$", "") + " (copy)" + path.substring(path.lastIndexOf(".", path.length() - 6)) : toPath.trim();
        if (!to.matches(".*\\.(flow|process|form)\\.json$") || !to.substring(to.indexOf('.', to.lastIndexOf('/') + 1)).equals(path.substring(path.indexOf('.', path.lastIndexOf('/') + 1))))
            throw new OoaException("CR.BAD_PATH", "The copy keeps the kind of file: " + path.substring(path.indexOf('.', path.lastIndexOf('/') + 1)), "Keep the same ending in the copy's name (.flow.json for an agent, .form.json for a form).");
        if (db.one("SELECT path FROM bots WHERE path = ?", to) != null) throw new OoaException("CR.CONFLICT", "There is already an agent at " + to, "Choose another name or folder, or delete the agent that is there first.");
        if (!FlowFiles.isDefinition(path)) {
            String base = String.valueOf(flow.get("id")) + "_copy", id = base;
            for (int k = 2; db.one("SELECT path FROM bots WHERE bot_id = ?", id) != null; k++) id = base + k;
            flow.put("id", id);
            flow.put("name", "Copy of " + flow.getOrDefault("name", flow.get("id")));
        }
        Map<String, Object> r = storeVersion(by, to, flow, "Copied from " + path, false, false, ip);
        audit.record(by.username(), "repo.copy", "bot", path, Map.of("to", to), "ok", ip);
        return r;
    }

    public void recoverBot(User by, String path, String ip) {
        require(by, "repo.delete", "recover agents");
        folders.require(by, path, "edit", "recover agents");
        if (db.update("UPDATE bots SET deleted_at = NULL, deleted_by = NULL WHERE path = ? AND deleted_at IS NOT NULL", path) == 0) throw notFound("Deleted agent " + path);
        audit.record(by.username(), "repo.recover", "bot", path, null, "ok", ip);
    }

    static final Pattern LABEL = Pattern.compile("^[A-Za-z0-9_.-]{1,40}$");

    /** Puts a label (for example UAT or Release-3) on a version; a label is on one version of an agent at a time. */
    public void setLabel(User by, String path, String label, int version, String ip) {
        require(by, "repo.checkin", "label versions");
        if (path == null || path.isBlank()) throw new OoaException("CR.BAD_INPUT", "Give the agent whose version gets the label");
        folders.require(by, path, "manage", "label versions");
        if (label == null || !LABEL.matcher(label).matches() || Set.of("latest", "production").contains(label.toLowerCase(Locale.ROOT)))
            throw new OoaException("CR.BAD_INPUT", "Labels use letters, digits, . _ - (up to 40); latest and production are reserved");
        if (db.one("SELECT version FROM bot_versions WHERE path = ? AND version = ?", path, version) == null) throw notFound("Version " + version + " of " + path);
        db.tx(() -> {
            db.update("DELETE FROM bot_labels WHERE path = ? AND label = ?", path, label);
            db.update("INSERT INTO bot_labels (path, label, version, created, created_by) VALUES (?,?,?,?,?)", path, label, version, now(), by.username());
            return null;
        });
        audit.record(by.username(), "repo.label", "bot", path, Map.of("label", label, "version", version), "ok", ip);
    }

    public void removeLabel(User by, String path, String label, String ip) {
        require(by, "repo.checkin", "label versions");
        folders.require(by, path, "manage", "label versions");
        if (db.update("DELETE FROM bot_labels WHERE path = ? AND label = ?", path, label) == 0) throw notFound("Label " + label);
        audit.record(by.username(), "repo.unlabel", "bot", path, Map.of("label", label), "ok", ip);
    }

    /**
     * Agent ids an agent calls: Run Agent steps, Child agent succeeded conditions and the tools of AI agent steps.
     * Outside tools named in sensitive_tools (mcp:NAME, a2a:NAME; Phase 4.9d) are not agents and are left out.
     */
    @SuppressWarnings("unchecked")
    public static List<String> childBotIds(Map<String, Object> flow) {
        List<String> ids = new ArrayList<>();
        for (Map<String, Object> s : com.oneofficeautomation.runner.Steps.walkFlow(flow)) {
            Map<String, Object> a = s.get("args") instanceof Map ? (Map<String, Object>) s.get("args") : Map.of();
            // RU-059: a Child agent succeeded condition runs an agent too, so it goes with the run as Run Agent's children do
            Map<String, Object> own = new LinkedHashMap<>(s);
            own.remove("children");
            agentConditions(own, ids, 0);
            if ("core/run_bot".equals(s.get("action")) && a.get("automation") instanceof String b && !ids.contains(b)) ids.add(b);
            if ("core/run_bot".equals(s.get("action")) && a.get("bot") instanceof String b && !ids.contains(b)) ids.add(b);
            if ("ooa.ai_agent/run".equals(s.get("action")))
                for (String k : List.of("tools", "sensitive_tools")) if (a.get(k) instanceof List<?> l) for (Object x : l)
                    if (x instanceof String xs && !xs.startsWith("mcp:") && !xs.startsWith("a2a:") && !ids.contains(xs)) ids.add(xs);
        }
        return ids;
    }

    /**
     * The agents named by core/agent_succeeded conditions anywhere in a step's fields (If, Else if, While, Wait, a state
     * machine's or a handler's "when"), all/any/not included; the steps inside it are walked as steps of their own.
     */
    @SuppressWarnings("unchecked")
    static void agentConditions(Object v, List<String> ids, int depth) {
        if (depth > 40) return;
        if (v instanceof Map<?, ?> m) {
            if ("core/agent_succeeded".equals(m.get("condition")) && m.get("args") instanceof Map<?, ?> ca
                    && ca.get("automation") instanceof String b && !b.isBlank() && !b.contains("$") && !ids.contains(b.strip())) ids.add(b.strip());
            for (Object x : m.values()) agentConditions(x, ids, depth + 1);
        } else if (v instanceof List<?> l) for (Object x : l) agentConditions(x, ids, depth + 1);
    }

    /** Toolkits (packages) an agent's steps use. */
    @SuppressWarnings("unchecked")
    public static List<String> toolkitsOf(Map<String, Object> flow) {
        TreeSet<String> ids = new TreeSet<>();
        for (Map<String, Object> s : com.oneofficeautomation.runner.Steps.walkFlow(flow)) {
            String a = String.valueOf(s.get("action"));
            int i = a.indexOf('/');
            if (i > 0 && !a.startsWith("core/")) ids.add(a.substring(0, i));
        }
        return new ArrayList<>(ids);
    }

    /**
     * RU-066: a checked-in agent, workflow or form read by a running agent (Get file from One CommandCenter), never
     * changed: its JSON text, as the run's user may view it (the folder's View access), recorded in the Audit trail.
     * The version is the latest unless the step names one (production, a number or a label); the live production
     * version is given too, so an agent can check another is deployed.
     */
    private Map<String, Object> checkedInItem(User as, String actor, String runId, String path, Object version) {
        Object v = version == null || String.valueOf(version).isBlank() ? "latest" : String.valueOf(version).strip();
        Map<String, Object> c = getBot(as, path, v);
        byte[] b = JsonLite.write(c.get("flow")).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (b.length > RepoFiles.MAX_PER_RUN)
            throw new OoaException("CR.TOO_LARGE", "The file is larger than " + (RepoFiles.MAX_PER_RUN >> 20) + " MB", "Keep large files on a file share the runner can read.");
        Map<String, Object> bot = db.one("SELECT production_version FROM bots WHERE path = ?", path);
        audit.record(actor, "agent.repo_file", "bot", path, Map.of("from_run", runId, "size", b.length, "version", c.get("version")), "ok", null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("path", path);
        out.put("content", Base64.getEncoder().encodeToString(b));
        out.put("content_type", "application/json");
        out.put("version", c.get("version"));
        out.put("production_version", bot == null ? null : bot.get("production_version"));
        return out;
    }

    /** Agents whose latest version calls this agent id. */
    List<String> parentsOf(String botId) {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT b.path, v.content FROM bots b JOIN bot_versions v ON v.path = b.path AND v.version = b.latest_version " +
                "WHERE b.deleted_at IS NULL AND v.content LIKE ? ESCAPE '!'", "%\"" + Db.likeText(botId) + "\"%")) {
            @SuppressWarnings("unchecked") Map<String, Object> f = (Map<String, Object>) JsonLite.parse((String) r.get("content"));
            if (childBotIds(f).contains(botId)) out.add((String) r.get("path"));
        }
        return out;
    }

    /** What an agent depends on (child agents, toolkits) and which agents call it; agents in folders the person may not see are counted, not named. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> dependencies(User by, String path, Object version) {
        Map<String, Object> flow = (Map<String, Object>) getBot(by, path, version == null ? "latest" : version).get("flow");
        List<Object> children = new ArrayList<>();
        for (String id : childBotIds(flow)) {
            Map<String, Object> b = db.one("SELECT path, production_version FROM bots WHERE bot_id = ? AND deleted_at IS NULL", id);
            Map<String, Object> m = new LinkedHashMap<>();
            // the id is in the agent itself; where the other one is kept is told only to those who may see that folder
            boolean hidden = b != null && AgentRefs.seen(this, by, List.of((String) b.get("path"))).hidden() > 0;
            m.put("bot_id", id); m.put("path", b == null || hidden ? null : b.get("path")); m.put("found", b != null); m.put("hidden", hidden);
            m.put("production_version", b == null || hidden ? null : b.get("production_version"));
            children.add(m);
        }
        Map<String, Object> self = db.one("SELECT bot_id FROM bots WHERE path = ?", path);
        AgentRefs.Seen callers = AgentRefs.seen(this, by, self == null ? List.of() : parentsOf((String) self.get("bot_id")));
        return Map.of("path", path, "agents", children, "toolkits", toolkitsOf(flow), "called_by", callers.agents(), "called_by_hidden", callers.hidden());
    }

    // ===================== devices and agents =====================

    public Map<String, Object> createRegistrationKey(User by, int hours, String ip) { return createRegistrationKey(by, hours, false, ip); }

    /**
     * A one-time registration key. {@code temporary}: runners registered with it (VDI, pooled desktops) are removed by
     * themselves after {@code temporary_runner_hours} without contact, freeing their license seat.
     */
    public Map<String, Object> createRegistrationKey(User by, int hours, boolean temporary, String ip) {
        require(by, "devices.manage", "register runners");
        if (hours < 1 || hours > 168) throw new OoaException("CR.BAD_INPUT", "A registration key works for 1 to 168 hours", "Give a whole number of hours, such as 24.");
        String key = "ooareg_" + Security.token(24);
        db.update("INSERT INTO registration_keys (key_hash, created_by, created, expires, temporary) VALUES (?,?,?,?,?)", Security.sha256(key), by.username(), now(),
            now().plus(Duration.ofHours(hours)), temporary);
        audit.record(by.username(), "device.registration_key", "device", null, Map.of("hours", hours, "temporary", temporary), "ok", ip);
        return Map.of("key", key, "expires_in_hours", hours, "temporary", temporary);
    }

    /** One-hour key for the Bot Agent that `ooa server` starts on this machine; no signed-in user is involved. */
    public String localRegistrationKey() {
        String key = "ooareg_" + Security.token(24);
        db.update("INSERT INTO registration_keys (key_hash, created_by, created, expires) VALUES (?,?,?,?)", Security.sha256(key), "system", now(), now().plus(Duration.ofHours(1)));
        audit.record("system", "device.registration_key", "device", null, Map.of("local_agent", true), "ok", null);
        return key;
    }

    public Map<String, Object> registerDevice(String key, String name, String hostname, String os, String agentVersion, String ip) {
        if (platform.intSetting("runner_registration_open") == 0) {
            audit.record("agent:" + hostname, "device.register", "device", name, "registrations are closed in Settings", "failed", ip);
            throw new OoaException("CR.REGISTRATION_CLOSED", "New runners cannot register now", "An administrator opens registrations in Settings > Runner machines.");
        }
        return db.tx(() -> {
            Map<String, Object> k = key == null ? null : db.one("SELECT * FROM registration_keys WHERE key_hash = ?", Security.sha256(key));
            if (k == null || k.get("used_by") != null || Instant.parse(k.get("expires").toString()).isBefore(now())) {
                audit.record("agent:" + hostname, "device.register", "device", name, null, "failed", ip);
                throw new OoaException("CR.BAD_REGISTRATION_KEY", "The registration key is wrong, expired or already used", "Create a new key in One CommandCenter > Runner machines.");
            }
            String deviceId = id("dev"), secret = Security.token(32);
            String nm = name == null || name.isBlank() ? hostname : name;
            // a key from My devices > Connect to my computer (round 3, item 9 B3) is made by self:<user>, and so the runner is
            // registered by self:<user>: that person's own (their local runner) and, when they have none, their default runner
            String by = String.valueOf(k.get("created_by")), own = by.startsWith(MyAccount.SELF) ? by.substring(MyAccount.SELF.length()) : null;
            db.update("INSERT INTO devices (id, name, hostname, os, agent_version, secret_hash, enabled, last_seen, registered, registered_by, lifespan, secret_set) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                    deviceId, nm, hostname, os, agentVersion, Security.sha256(secret), true, now(), now(), by, Boolean.TRUE.equals(k.get("temporary")) ? "temporary" : "persistent", now());
            if (own != null && db.one("SELECT device_id FROM user_devices WHERE username = ?", own) == null)
                db.update("INSERT INTO user_devices (username, device_id, updated, updated_by) VALUES (?,?,?,?)", own, deviceId, now(), own);
            db.update("UPDATE registration_keys SET used_by = ? WHERE key_hash = ?", deviceId, k.get("key_hash"));
            audit.record("agent:" + hostname, "device.register", "device", deviceId, Map.of("name", nm), "ok", ip);
            return Map.of("device_id", deviceId, "secret", secret, "name", nm);
        });
    }

    public Map<String, Object> device(String deviceId, String secret) {
        if (deviceId == null || secret == null) return null;
        Map<String, Object> d = db.one("SELECT * FROM devices WHERE id = ?", deviceId);
        if (d == null || !Boolean.TRUE.equals(d.get("enabled"))) return null;
        String h = Security.sha256(secret);
        if (Security.constantEquals(h, (String) d.get("secret_hash"))) return d;
        // just after a rotation the previous secret still works for a few minutes (requests already on their way)
        boolean previous = d.get("secret_prev_hash") != null && d.get("secret_prev_until") != null && Instant.parse(d.get("secret_prev_until").toString()).isAfter(now())
            && Security.constantEquals(h, (String) d.get("secret_prev_hash"));
        return previous ? d : null;
    }

    /**
     * Gives a runner a new secret (it asked, after its heartbeat said rotate); the old one keeps working for 10 minutes.
     * Returns the new secret once; only its hash is stored.
     */
    public Map<String, Object> rotateSecret(Map<String, Object> d, String ip) {
        String secret = Security.token(32);
        db.update("UPDATE devices SET secret_prev_hash = secret_hash, secret_prev_until = ?, secret_hash = ?, secret_set = ? WHERE id = ?",
            now().plus(Duration.ofMinutes(10)), Security.sha256(secret), now(), d.get("id"));
        audit.record("agent:" + d.get("name"), "device.rotate_secret", "device", (String) d.get("id"), null, "ok", ip);
        return Map.of("secret", secret);
    }

    /** True when the runner's secret is older than runner_secret_days (0: never). */
    boolean secretDue(Map<String, Object> d) {
        int days = platform.intSetting("runner_secret_days");
        if (days <= 0) return false;
        Object set = d.get("secret_set") != null ? d.get("secret_set") : d.get("registered");
        return set != null && Instant.parse(set.toString()).isBefore(now().minus(Duration.ofDays(days)));
    }

    public List<Map<String, Object>> devices(User by) {
        require(by, "devices.view", "view runners");
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, List<String>> defaults = new HashMap<>();
        for (Map<String, Object> u : db.query("SELECT username, device_id FROM user_devices ORDER BY username")) defaults.computeIfAbsent((String) u.get("device_id"), k -> new ArrayList<>()).add((String) u.get("username"));
        // run review R17: per runner, the runs waiting (and the oldest one) and the last 24 hours' results, read in two queries
        Map<String, Map<String, Object>> waiting = new HashMap<>(), day = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT device_id, COUNT(*) AS n, MIN(created) AS oldest FROM runs WHERE status = 'queued' AND device_id IS NOT NULL GROUP BY device_id"))
            waiting.put((String) r.get("device_id"), r);
        Map<String, Integer> runningNow = new HashMap<>();   // run review R22: one query for all runners (it was one per runner)
        for (Map<String, Object> r : db.query("SELECT device_id, COUNT(*) AS n FROM runs WHERE status = 'running' AND device_id IS NOT NULL GROUP BY device_id"))
            runningNow.put((String) r.get("device_id"), ((Number) r.get("n")).intValue());
        for (Map<String, Object> r : db.query("SELECT device_id, SUM(CASE WHEN status = 'success' THEN 1 ELSE 0 END) AS ok, SUM(CASE WHEN status = 'failed' THEN 1 ELSE 0 END) AS bad "
                + "FROM runs WHERE finished > ? AND device_id IS NOT NULL GROUP BY device_id", now().minus(Duration.ofHours(24))))
            day.put((String) r.get("device_id"), r);
        for (Map<String, Object> d : db.query("SELECT id, name, hostname, os, agent_version, enabled, last_seen, registered, registered_by, log_level, device_type, session_state, after_run, build, "
                + "update_requested, lifespan, toolkits, nickname, description, maintenance, maintenance_since, maintenance_by, cpu_pct, mem_pct, cpu_max, mem_max FROM devices ORDER BY name")) {
            Map<String, Object> m = new LinkedHashMap<>(d);
            String why = runnerCare.whyNoWork(d);
            if (why != null && d.get("maintenance") == null) m.put("over_limit", why);
            m.put("cpu_limit", runnerCare.limit(d.get("cpu_max"), "runner_cpu_max"));
            m.put("mem_limit", runnerCare.limit(d.get("mem_max"), "runner_mem_max"));
            if (m.get("log_level") == null) m.put("log_level", "info");
            if (m.get("after_run") == null) m.put("after_run", "nothing");
            Map<String, Object> mf = runnerUpdates.manifest();
            if (mf != null && m.get("build") != null) m.put("up_to_date", mf.get("build").equals(m.get("build")));
            if (m.get("device_type") == null) m.put("device_type", "multi_user");
            m.put("default_users", defaults.getOrDefault((String) d.get("id"), List.of()));
            boolean online = d.get("last_seen") != null && Instant.parse(d.get("last_seen").toString()).isAfter(now().minus(ONLINE));
            m.put("status", !Boolean.TRUE.equals(d.get("enabled")) ? "disabled" : online ? "online" : "offline");
            m.put("version_status", versionStatus(d.get("agent_version")));
            m.put("running", runningNow.getOrDefault((String) d.get("id"), 0));
            Map<String, Object> w = waiting.get(d.get("id")), dd = day.get(d.get("id"));
            m.put("queued", w == null ? 0 : ((Number) w.get("n")).intValue());
            if (w != null && w.get("oldest") != null) m.put("oldest_queued", String.valueOf(w.get("oldest")));
            m.put("succeeded_24h", dd == null || dd.get("ok") == null ? 0 : ((Number) dd.get("ok")).intValue());
            m.put("failed_24h", dd == null || dd.get("bad") == null ? 0 : ((Number) dd.get("bad")).intValue());
            out.add(m);
        }
        return out;
    }

    /** The state a runner's row shows: disabled, maintenance, offline, busy (over a CPU or memory limit) or online. */
    static String runnerState(Map<String, Object> d) {
        return "disabled".equals(d.get("status")) ? "disabled" : d.get("maintenance") != null ? "maintenance" : "offline".equals(d.get("status")) ? "offline" : d.get("over_limit") != null ? "busy" : "online";
    }

    static final Map<String, java.util.function.Function<Map<String, Object>, Comparable<?>>> RUNNER_SORT = Map.of(
            "name", d -> String.valueOf(d.get("name")).toLowerCase(Locale.ROOT), "status", ControlRoom::runnerState,
            "running", d -> ((Number) d.getOrDefault("running", 0)).intValue(), "queued", d -> ((Number) d.getOrDefault("queued", 0)).intValue(),
            "failed", d -> ((Number) d.getOrDefault("failed_24h", 0)).intValue(), "seen", d -> String.valueOf(d.getOrDefault("last_seen", "")),
            "version", d -> String.valueOf(d.getOrDefault("agent_version", "")), "cpu", d -> d.get("cpu_pct") instanceof Number n ? n.doubleValue() : -1.0);

    /**
     * Runners filtered, sorted and paged on the server (run review R22): q in a field (searchIn: name, nickname, os,
     * users, type, lifespan, pools; name also matches the host name), status (states, comma-separated), pool (pool ids),
     * sort (a RUNNER_SORT key, "-" first for the other way). Returns the page, the total and the count per state of all.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public Map<String, Object> devicesPage(User by, Map<String, String> q) {
        List<Map<String, Object>> all = devices(by);
        String text = q.getOrDefault("q", "").strip().toLowerCase(Locale.ROOT), in = q.getOrDefault("searchIn", "name");
        Set<String> st = new HashSet<>(csv(q.get("status"))), poolIds = new HashSet<>(csv(q.get("pool")));
        Map<String, List<String>> poolsOf = new HashMap<>();
        Set<String> inPools = new HashSet<>();
        for (Map<String, Object> p : db.query("SELECT id, name, devices FROM device_pools"))
            for (String d : csv(p.get("devices"))) {
                poolsOf.computeIfAbsent(d, k -> new ArrayList<>()).add(String.valueOf(p.get("name")));
                if (poolIds.contains((String) p.get("id"))) inPools.add(d);
            }
        Map<String, Object> counts = new TreeMap<>();
        for (Map<String, Object> d : all) counts.merge(runnerState(d), 1, (a, b) -> (Integer) a + (Integer) b);
        List<Map<String, Object>> f = new ArrayList<>();
        for (Map<String, Object> d : all) {
            if (!st.isEmpty() && !st.contains(runnerState(d))) continue;
            if (!poolIds.isEmpty() && !inPools.contains((String) d.get("id"))) continue;
            if (!text.isEmpty()) {
                String hay = switch (in) {
                    case "nickname" -> String.valueOf(d.getOrDefault("nickname", ""));
                    case "os" -> String.valueOf(d.getOrDefault("os", ""));
                    case "users" -> String.join(" ", (List<String>) d.getOrDefault("default_users", List.of()));
                    case "type" -> String.valueOf(d.get("device_type")).replace('_', ' ');
                    case "lifespan" -> "temporary".equals(d.get("lifespan")) ? "temporary" : "persistent";
                    case "pools" -> String.join(" ", poolsOf.getOrDefault((String) d.get("id"), List.of()));
                    default -> d.get("name") + " " + d.getOrDefault("hostname", "");
                };
                if (!hay.toLowerCase(Locale.ROOT).contains(text)) continue;
            }
            f.add(d);
        }
        String sort = q.getOrDefault("sort", "");
        boolean desc = sort.startsWith("-");
        var key = RUNNER_SORT.get(desc ? sort.substring(1) : sort);
        if (key != null) {
            Comparator<Map<String, Object>> c = Comparator.comparing(d -> (Comparable) key.apply(d));
            f.sort((desc ? c.reversed() : c).thenComparing(d -> String.valueOf(d.get("name"))));
        }
        Map<String, Object> out = new LinkedHashMap<>(page("devices", f, q));
        out.put("counts", counts);
        out.put("all", all.size());
        return out;
    }

    /**
     * Run review R23: several runners enabled or disabled in one call, each with its own result; disabling a runner
     * with runs waiting says how many (they wait until it is enabled again, or a pool sends them elsewhere).
     */
    public Map<String, Object> setDevicesEnabled(User by, List<String> ids, boolean enabled, String ip) {
        require(by, "devices.manage", "manage runners");
        if (ids == null || ids.isEmpty() || ids.size() > 500) throw new OoaException("CR.BAD_INPUT", "Choose 1 to 500 runners");
        List<Map<String, Object>> results = new ArrayList<>();
        int n = 0;
        for (String id : ids) {
            Map<String, Object> r = new LinkedHashMap<>(Map.of("id", id));
            Map<String, Object> d = db.one("SELECT name FROM devices WHERE id = ?", id);
            if (d == null) { r.put("ok", false); r.put("error", "Runner not found"); results.add(r); continue; }
            r.put("name", d.get("name"));
            db.update("UPDATE devices SET enabled = ? WHERE id = ?", enabled, id);
            if (!enabled) r.put("queued", count("SELECT COUNT(*) AS n FROM runs WHERE device_id = ? AND status = 'queued'", id));
            r.put("ok", true); n++;
            results.add(r);
        }
        audit.record(by.username(), enabled ? "device.enable" : "device.disable", "device", String.join(",", ids), Map.of("count", n), "ok", ip);
        return Map.of("changed", n, "results", results);
    }

    public Map<String, Object> deviceDetail(User by, String deviceId) {
        return devices(by).stream().filter(d -> deviceId.equals(d.get("id"))).findFirst().orElseThrow(() -> notFound("Runner"));
    }

    public void renameDevice(User by, String deviceId, String name, String ip) {
        require(by, "devices.manage", "manage runners");
        String n = name == null ? "" : name.trim();
        if (n.isEmpty() || n.length() > 120) throw new OoaException("CR.BAD_INPUT", "Runner names have 1 to 120 characters");
        if (db.update("UPDATE devices SET name = ? WHERE id = ?", n, deviceId) == 0) throw notFound("Runner");
        audit.record(by.username(), "device.rename", "device", deviceId, Map.of("name", n), "ok", ip);
    }

    static final List<String> LOG_LEVELS = List.of("error", "warning", "info", "debug");
    /** What a runner reports about its screen: unlocked (a signed-in, usable desktop), locked, or no_desktop (a service). */
    static final List<String> SESSION_STATES = List.of("unlocked", "locked", "no_desktop");
    /** What a runner does after an unattended run: nothing, lock the screen, or sign the user out. */
    static final List<String> AFTER_RUN = List.of("nothing", "lock", "sign_out");

    /**
     * Sets runner settings for one or more runners (Update checked runners): log_level (error, warning, info, debug; the
     * runner picks it up with its next heartbeat) and device_type (single_user: one person's default runner;
     * multi_user, the default for runners nobody set: the default runner of several people) and after_run (nothing,
     * lock or sign_out: what the runner does with its screen after an unattended run).
     */
    public Map<String, Object> updateDevices(User by, List<String> ids, Map<String, Object> b, String ip) {
        require(by, "devices.manage", "manage runners");
        if (ids == null || ids.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Choose at least one runner");
        String level = b.get("log_level") == null ? null : String.valueOf(b.get("log_level"));
        String type = b.get("device_type") == null ? null : String.valueOf(b.get("device_type"));
        if (level != null && !LOG_LEVELS.contains(level)) throw new OoaException("CR.BAD_INPUT", "The log level is one of " + LOG_LEVELS);
        if (type != null && !type.equals("single_user") && !type.equals("multi_user")) throw new OoaException("CR.BAD_INPUT", "The runner type is single_user or multi_user");
        String after = b.get("after_run") == null ? null : String.valueOf(b.get("after_run"));
        if (after != null && !AFTER_RUN.contains(after)) throw new OoaException("CR.BAD_INPUT", "After a run the runner does one of " + AFTER_RUN);
        // CPU and memory limits in %: 1-100, or 0 for One CommandCenter's setting
        Integer cpuMax = limitIn(b, "cpu_max"), memMax = limitIn(b, "mem_max");
        int n = db.tx(() -> {
            int k = 0;
            for (String id : ids) {
                if (db.one("SELECT id FROM devices WHERE id = ?", id) == null) throw notFound("Runner " + id);
                if ("single_user".equals(type) && count("SELECT COUNT(*) AS n FROM user_devices WHERE device_id = ?", id) > 1)
                    throw new OoaException("CR.CONFLICT", "Runner " + id + " is the default runner of several people", "Give them other default runners first, or keep it multi-user.");
                if (level != null) k += db.update("UPDATE devices SET log_level = ? WHERE id = ?", level, id);
                if (type != null) k += db.update("UPDATE devices SET device_type = ? WHERE id = ?", type, id);
                if (after != null) k += db.update("UPDATE devices SET after_run = ? WHERE id = ?", after, id);
                if (cpuMax != null) k += db.update("UPDATE devices SET cpu_max = ? WHERE id = ?", cpuMax == 0 ? null : cpuMax, id);
                if (memMax != null) k += db.update("UPDATE devices SET mem_max = ? WHERE id = ?", memMax == 0 ? null : memMax, id);
            }
            return k;
        });
        Map<String, Object> changes = new LinkedHashMap<>();
        if (level != null) changes.put("log_level", level);
        if (type != null) changes.put("device_type", type);
        if (after != null) changes.put("after_run", after);
        if (cpuMax != null) changes.put("cpu_max", cpuMax);
        if (memMax != null) changes.put("mem_max", memMax);
        audit.record(by.username(), "device.update", "device", String.join(",", ids), changes, "ok", ip);
        return Map.of("updated", ids.size(), "changes", n);
    }

    private static Integer limitIn(Map<String, Object> b, String key) {
        if (b.get(key) == null) return null;
        if (!(b.get(key) instanceof Number n) || n.intValue() < 0 || n.intValue() > 100) throw new OoaException("CR.BAD_INPUT", "A limit is 1 to 100 %, or 0 for One CommandCenter's setting");
        return n.intValue();
    }

    public void setDeviceEnabled(User by, String deviceId, boolean enabled, String ip) {
        require(by, "devices.manage", "manage runners");
        if (db.update("UPDATE devices SET enabled = ? WHERE id = ?", enabled, deviceId) == 0) throw notFound("Runner");
        audit.record(by.username(), enabled ? "device.enable" : "device.disable", "device", deviceId, null, "ok", ip);
    }

    public Map<String, Object> heartbeat(Map<String, Object> d, Map<String, Object> info) {
        String did = (String) d.get("id");
        String session = SESSION_STATES.contains(String.valueOf(info.get("session"))) ? (String) info.get("session") : null;
        String build = info.get("build") instanceof String b && b.matches("[0-9a-f]{16}") ? b : null;
        if (info.get("toolkits") instanceof List<?> tk) {
            String list = String.join(",", tk.stream().map(String::valueOf).filter(x -> x.matches("[A-Za-z0-9._-]{1,80}@[A-Za-z0-9._-]{1,40}")).sorted().toList());
            if (list.length() <= 20000) db.update("UPDATE devices SET toolkits = ? WHERE id = ?", list, did);
        }
        // RU-057: a runner started again by its supervisor says why the one before stopped; kept in the audit trail and sent as an event
        if (info.get("last_stop") instanceof String why && !why.isBlank()) {
            String reason = why.length() > 400 ? why.substring(0, 400) : why;
            audit.record("runner:" + did, "runner.restarted", "device", did, Map.of("name", String.valueOf(d.get("name")), "reason", reason), "ok", null);
            events.emit("runner.restarted", Map.of("runner_id", did, "name", String.valueOf(d.get("name")), "reason", reason));
        }
        // runner.online (G38): its first report, or the first after a minute without one (offline comes from the leader's clock)
        if (d.get("last_seen") == null || Instant.parse(d.get("last_seen").toString()).isBefore(now().minus(ONLINE)))
            events.emit("runner.online", Map.of("runner_id", did, "name", String.valueOf(d.get("name")), "hostname", String.valueOf(info.getOrDefault("hostname", d.get("hostname")))));
        db.update("UPDATE devices SET last_seen = ?, agent_version = ?, hostname = COALESCE(?, hostname), os = COALESCE(?, os), session_state = COALESCE(?, session_state), build = COALESCE(?, build) WHERE id = ?",
                now(), String.valueOf(info.getOrDefault("agent_version", d.get("agent_version"))), (String) info.get("hostname"), (String) info.get("os"), session, build, did);
        List<Object> cancel = new ArrayList<>(matchRuns(did, info)), pause = new ArrayList<>(), resume = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT id, cancel_requested, pause_requested FROM runs WHERE device_id = ? AND status = 'running'", did)) {
            if (Boolean.TRUE.equals(r.get("cancel_requested"))) cancel.add(r.get("id"));
            else if (Boolean.TRUE.equals(r.get("pause_requested"))) pause.add(r.get("id")); else resume.add(r.get("id"));
        }
        List<Object> triggers = new ArrayList<>(), local = new ArrayList<>();
        for (Map<String, Object> t : db.query("SELECT id, kind, folder, pattern, config FROM triggers WHERE device_id = ? AND enabled = TRUE", did)) {
            TriggerKinds.Kind k = TriggerKinds.KINDS.get(String.valueOf(t.get("kind")));
            if (k == null || k.where() != TriggerKinds.Where.RUNNER) continue;
            if ("file".equals(t.get("kind"))) triggers.add(Map.of("id", t.get("id"), "folder", t.get("folder"), "pattern", t.get("pattern")));   // older runners
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", t.get("id")); m.put("kind", t.get("kind")); m.put("folder", t.get("folder")); m.put("pattern", t.get("pattern"));
            m.put("config", TriggerKinds.publicConfig(TriggerPollers.config(t)));
            local.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>(Map.of("cancel", cancel, "pause", pause, "resume", resume, "file_triggers", triggers, "local_triggers", local,
                "log_level", d.get("log_level") == null ? "info" : d.get("log_level"), "after_run", d.get("after_run") == null ? "nothing" : d.get("after_run")));
        Map<String, Object> update = runnerUpdates.forHeartbeat(d, build, !cancel.isEmpty() || !pause.isEmpty() || !resume.isEmpty());
        if (update != null) out.put("update", update);
        if (secretDue(d)) out.put("rotate", true);
        runnerCare.heartbeat(d, info, out);
        if (d.get("toolkits") == null && !(info.get("toolkits") instanceof List)) out.put("send_toolkits", true);   // runners send their toolkit list when asked
        return out;
    }

    // ===================== runs =====================

    public Map<String, Object> startRun(String requestedBy, String role, String path, String deviceId, Map<String, Object> inputs, String source, String ip) {
        return startRun(requestedBy, role, path, deviceId, null, inputs, source, ip, 0, null);
    }

    /** Starts a run on a runner, or on the least busy online runner of a pool; priority orders the runner's queue; the callback URL gets the result. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> startRun(String requestedBy, String role, String path, String deviceId, String poolId, Map<String, Object> inputs, String source, String ip,
                                        int priority, String callbackUrl) {
        return startRun(requestedBy, role, path, deviceId, poolId, inputs, source, ip, priority, callbackUrl, null, null);
    }

    /** The priority a person gives a run: 0 (normal) to 10; above 5 needs pools.manage, as for a schedule. */
    int runPriority(User by, Object v) {
        int p = v == null || String.valueOf(v).isBlank() ? 0 : v instanceof Number n ? n.intValue() : intOr(String.valueOf(v), -1);
        if (p < 0 || p > 10) throw new OoaException("CR.BAD_INPUT", "Priority is 0 (normal) to 10");
        if (p > 5) require(by, "pools.manage", "give runs a high priority (above 5)");
        return p;
    }

    static final Set<String> RUN_MODES = Set.of("unattended", "attended", "headless");

    /**
     * As above, as a run-as user: the run goes to that user's default runner (unless a runner or pool is given), and the
     * agent's credentials are checked against that user. The mode is unattended (default), attended (someone is at the
     * runner) or headless (no desktop: the agent must not need one).
     */
    public Map<String, Object> startRun(String requestedBy, String role, String path, String deviceId, String poolId, Map<String, Object> inputs, String source, String ip,
                                        int priority, String callbackUrl, String runAs, String mode) {
        return startRun(requestedBy, role, path, deviceId, poolId, inputs, source, ip, priority, callbackUrl, runAs, mode, (String) null);
    }

    /** As above, with the run window the person chose in Run now ("hidden", "small", "medium", "large"; null: Settings). */
    public Map<String, Object> startRun(String requestedBy, String role, String path, String deviceId, String poolId, Map<String, Object> inputs, String source, String ip,
                                        int priority, String callbackUrl, String runAs, String mode, Object runWindow) {
        return startRun(requestedBy, role, path, deviceId, poolId, inputs, source, ip, priority, callbackUrl, runAs, mode, null, runWindowChoice(runWindow));
    }

    /** The run window choices of Run now; anything else (or "default") leaves it to Settings. */
    static final Set<String> RUN_WINDOWS = Set.of("hidden", "small", "medium", "large");
    static String runWindowChoice(Object v) {
        String s = v == null ? "" : String.valueOf(v).trim().toLowerCase(java.util.Locale.ROOT);
        if (s.isEmpty() || s.equals("default")) return null;
        if (!RUN_WINDOWS.contains(s)) throw new OoaException("CR.BAD_INPUT", "The run window is default, hidden, small, medium or large");
        return s;
    }

    /**
     * The run window a runner shows for a run (item 1, 21 Nov 2026): null when none (headless runs, Settings say hidden,
     * or the person chose hidden where Settings let them choose); else its size, whether it starts minimised and whether
     * Pause and Stop are on it.
     */
    Map<String, Object> runWindowForJob(String mode, Object chosen) {
        if ("headless".equals(mode)) return null;
        String choice = platform.intSetting("run_window_per_run") == 1 && chosen != null ? String.valueOf(chosen) : null;
        if ("hidden".equals(choice)) return null;
        if (choice == null && platform.intSetting("run_window_show") == 0) return null;
        String size = choice != null ? choice : switch (platform.intSetting("run_window_size")) { case 0 -> "small"; case 2 -> "large"; default -> "medium"; };
        return Map.of("size", size, "minimised", platform.intSetting("run_window_minimised") == 1, "controls", platform.intSetting("run_window_controls") == 1);
    }

    /**
     * As above, for the work item the run processes. Everything a runner reads about the run (run-as user, mode, work
     * item) is written with it: a runner may claim and even finish a run the moment it exists.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> startRun(String requestedBy, String role, String path, String deviceId, String poolId, Map<String, Object> inputs, String source, String ip,
                                        int priority, String callbackUrl, String runAs, String mode, String queueItemId) {
        return startRun(requestedBy, role, path, deviceId, poolId, inputs, source, ip, priority, callbackUrl, runAs, mode, queueItemId, null);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> startRun(String requestedBy, String role, String typedPath, String deviceId, String poolId, Map<String, Object> inputs, String source, String ip,
                                         int priority, String callbackUrl, String runAs, String mode, String queueItemId, String runWindow) {
        if (rolesOf(requestedBy, role).stream().noneMatch(r -> allowed(r, "runs.start"))) throw denied("start runs");
        String path = folders.stored(typedPath);
        if (path == null || path.isBlank()) throw new OoaException("CR.BAD_INPUT", "Choose the agent to run");
        if (!path.endsWith(".flow.json")) throw new OoaException("CR.NOT_AN_AGENT", path + " is not an agent", "Start workflows from Workflow; forms run inside workflows.");
        try { folders.require(requestedBy, role, path, "run", "run agents"); }
        catch (OoaException e) { audit.record(requestedBy, "run.start", "bot", path, Map.of("reason", "no Run right on the agent's folder", "source", String.valueOf(source)), "denied", ip); throw e; }
        String runMode = mode == null || mode.isBlank() ? "unattended" : mode;
        if (!RUN_MODES.contains(runMode)) throw new OoaException("CR.BAD_INPUT", "The run mode is unattended, attended or headless");
        if (runAs != null && !runAs.isBlank()) {
            if (db.one("SELECT id FROM users WHERE username = ? AND enabled = TRUE", runAs) == null) throw notFound("Run-as user " + runAs);
            runAsGrants.require(requestedBy, role, runAs);   // run review X2/S1: checked at every start, schedules and triggers included
            if ((deviceId == null || deviceId.isBlank()) && (poolId == null || poolId.isBlank())) {
                Map<String, Object> ud = db.one("SELECT device_id FROM user_devices WHERE username = ?", runAs);
                if (ud == null) throw new OoaException("CR.NO_DEFAULT_RUNNER", runAs + " has no default runner", "Set one in Users (Default runner), or choose a runner.");
                deviceId = (String) ud.get("device_id");
            }
        }
        if ((deviceId == null || deviceId.isBlank()) && poolId != null && !poolId.isBlank()) {
            platform.requirePoolUse(requestedBy, role, poolId);
            // only a runner whose version meets the agent's requires.runtime
            deviceId = platform.pickDevice(poolId, runtimeRange((Map<String, Object>) content(path, "production").get("flow")));
            if (deviceId == null) {
                if (modules != null) modules.noRunner(poolId);   // demand for an auto-scaling pool (G52, runner-management)
                // run review R19: unless the pool says fail, the run waits on the pool and the first free runner of it takes it
                if (!platform.poolWaits(poolId))
                    throw new OoaException("CR.NO_RUNNER", "No runner of the pool is online", "Start a runner of the pool, or pick another pool.", true, null);
            }
        }
        boolean onPool = (deviceId == null || deviceId.isBlank()) && poolId != null && !poolId.isBlank();
        if ((deviceId == null || deviceId.isBlank()) && !onPool) throw new OoaException("CR.BAD_INPUT", "Choose a runner or a runner pool");
        boolean serverlessRun = ServerlessRuns.DEVICE.equals(deviceId);
        if (serverlessRun && (source == null || !source.startsWith("api_task:")))
            throw new OoaException("CR.BAD_INPUT", "Only serverless Agent APIs run on " + ServerlessRuns.NAME, "Choose a runner.");
        if (callbackUrl != null && !callbackUrl.isBlank() && !callbackUrl.matches("^https?://\\S+$")) throw new OoaException("CR.BAD_INPUT", "The callback must be an http(s) URL");
        Map<String, Object> c = content(path, "production");
        Map<String, Object> flow = (Map<String, Object>) c.get("flow");
        platform.checkToolkits(flow);
        if (serverlessRun) serverless.check(flow);
        if (runMode.equals("headless") && flow.get("requires") instanceof Map<?, ?> req && req.get("capabilities") instanceof List<?> caps && caps.contains("desktop"))
            throw new OoaException("CR.BAD_INPUT", "This agent needs a desktop, so it cannot run headless", "Run it unattended or attended.");
        Map<String, Object> dev = onPool ? Map.of("enabled", true, "last_seen", now().toString(), "name", "pool") : db.one("SELECT enabled, last_seen, name FROM devices WHERE id = ?", deviceId);
        if (dev == null) throw notFound("Runner " + deviceId);
        if (!Boolean.TRUE.equals(dev.get("enabled"))) throw new OoaException("CR.DEVICE_DISABLED", "That runner is disabled", "Enable the runner in Run > Runners, or choose another runner.");
        // Settings: a run for a runner that is offline is refused, rather than waiting for it
        if (!serverlessRun && platform.intSetting("runs_refuse_offline_runner") == 1
                && (dev.get("last_seen") == null || Instant.parse(dev.get("last_seen").toString()).isBefore(now().minus(Duration.ofMinutes(2)))))
            throw new OoaException("CR.RUNNER_OFFLINE", "The runner " + dev.get("name") + " is offline, so the run was not started", "Start the runner, or choose another runner or a pool.", true, null);
        if (!onPool) licensing.requireRunnable(deviceId, runAs != null && !runAs.isBlank() ? runAs : requestedBy, source);   // a pool run is checked when a runner takes it
        Map<String, Object> clean = new LinkedHashMap<>();
        Map<String, Map<String, Object>> declared = new HashMap<>();
        for (Object v : (List<Object>) flow.getOrDefault("variables", List.of())) {
            Map<String, Object> m = (Map<String, Object>) v;
            if (java.util.Arrays.asList("input", "in_out").contains(m.get("direction"))) declared.put(String.valueOf(m.get("name")), m);
        }
        for (var e : (inputs == null ? Map.<String, Object>of() : inputs).entrySet()) {
            Map<String, Object> var = declared.get(e.getKey());
            if (var == null) throw new OoaException("CR.BAD_INPUT", "The agent has no input named '" + e.getKey() + "'", "Inputs: " + declared.keySet());
            if ("Credential".equals(var.get("type")) && !(e.getValue() instanceof Map<?, ?> m && m.get("$credential") instanceof String))
                throw new OoaException("CR.BAD_INPUT", "Input '" + e.getKey() + "' is a Credential: give a vault reference {\"$credential\": \"locker/credential/attribute\"}, never the secret itself");
            // Phase 2.12: a private input is kept encrypted in run history; the runner gets the real value with its job
            if (Boolean.TRUE.equals(var.get("private")) && e.getValue() != null) { clean.put(e.getKey(), privateInput(path, e.getKey(), e.getValue())); continue; }
            clean.put(e.getKey(), e.getValue());
        }
        String runId = id("run");
        String asUser = runAs == null || runAs.isBlank() ? null : runAs;
        db.update("INSERT INTO runs (id, bot_path, version, device_id, status, inputs, requested_by, source, created, cancel_requested, pause_requested, priority, callback_url, run_as, run_mode, queue_item_id, run_window) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                runId, path, c.get("version"), deviceId, "queued", JsonLite.write(clean), requestedBy, source, now(), false, false, priority,
                callbackUrl == null || callbackUrl.isBlank() ? null : callbackUrl, asUser, runMode.equals("unattended") && asUser == null ? null : runMode, queueItemId, runWindow);
        if (poolId != null && !poolId.isBlank()) db.update("UPDATE runs SET pool_id = ? WHERE id = ?", poolId, runId);   // run review R3: Run again uses the pool
        Map<String, Object> details = new LinkedHashMap<>(Map.of("bot", path, "version", c.get("version"), "source", source, "mode", runMode));
        if (deviceId != null) details.put("device", deviceId); else details.put("waiting_for_pool", poolId);
        if (asUser != null) details.put("run_as", asUser);
        audit.record(requestedBy, "run.start", "run", runId, details, "ok", ip);
        Map<String, Object> out = new LinkedHashMap<>(Map.of("run_id", runId, "version", c.get("version")));
        if (deviceId != null) out.put("device_id", deviceId); else out.put("waiting_for_pool", poolId);
        if (asUser != null) out.put("run_as", asUser);
        if (serverlessRun) serverless.kick();
        else if (deviceId != null) wake(deviceId, false);
        return out;
    }

    /**
     * Deploy to several targets at once: each run-as user (on their default runner) and each runner. Every target gets
     * its own run; a target that cannot run is reported with its error and the others still start.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> deploy(User by, Map<String, Object> b, String ip) {
        require(by, "runs.start", "start runs");
        String path = (String) b.get("bot_path");
        Map<String, Object> inputs = (Map<String, Object>) b.getOrDefault("inputs", Map.of());
        String mode = (String) b.get("mode"), callback = (String) b.get("callback_url");
        int priority = b.get("priority") instanceof Number pr ? pr.intValue() : 0;
        String source = b.get("source") instanceof String src && src.equals("api") ? "api" : "manual";
        List<Object> runs = new ArrayList<>();
        int started = 0;
        for (Object u : b.get("run_as_users") instanceof List<?> l ? l : List.of()) {
            try { runs.add(startRun(by.username(), by.role(), path, null, null, inputs, source, ip, priority, callback, String.valueOf(u), mode, b.get("run_window"))); started++; }
            catch (OoaException e) { runs.add(Map.of("run_as", String.valueOf(u), "error", e.toMap())); }
        }
        for (Object d : b.get("device_ids") instanceof List<?> l ? l : List.of()) {
            try { runs.add(startRun(by.username(), by.role(), path, String.valueOf(d), null, inputs, source, ip, priority, callback, null, mode, b.get("run_window"))); started++; }
            catch (OoaException e) { runs.add(Map.of("device_id", String.valueOf(d), "error", e.toMap())); }
        }
        if (runs.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Give run_as_users or device_ids");
        return Map.of("runs", runs, "started", started, "failed", runs.size() - started);
    }

    /** Users who can be run-as users, with their default runner. */
    public List<Map<String, Object>> runAsUsers(User by) {
        require(by, "devices.view", "view runners");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT u.username, u.display_name, u.role, ud.device_id, d.name AS device_name, d.last_seen, d.enabled AS device_enabled " +
                "FROM users u LEFT JOIN user_devices ud ON ud.username = u.username LEFT JOIN devices d ON d.id = ud.device_id WHERE u.enabled = TRUE ORDER BY u.username")) {
            Map<String, Object> m = new LinkedHashMap<>(r);
            boolean online = r.get("last_seen") != null && Instant.parse(r.get("last_seen").toString()).isAfter(now().minus(ONLINE));
            m.remove("last_seen"); m.remove("device_enabled");
            m.put("device_status", r.get("device_id") == null ? null : !Boolean.TRUE.equals(r.get("device_enabled")) ? "disabled" : online ? "online" : "offline");
            out.add(m);
        }
        return out;
    }

    /** Sets (or with null clears) the runner a user's runs go to by default. */
    public void setDefaultDevice(User by, String userId, String deviceId, String ip) {
        require(by, People.EDIT, "change users");
        Map<String, Object> u = db.one("SELECT username FROM users WHERE id = ? OR username = ?", userId, userId);
        if (u == null) throw notFound("User");
        String name = (String) u.get("username");
        if (deviceId == null || deviceId.isBlank()) db.update("DELETE FROM user_devices WHERE username = ?", name);
        else {
            Map<String, Object> dv = db.one("SELECT id, device_type FROM devices WHERE id = ?", deviceId);
            if (dv == null) throw notFound("Runner");
            if ("single_user".equals(dv.get("device_type")) && count("SELECT COUNT(*) AS n FROM user_devices WHERE device_id = ? AND username <> ?", deviceId, name) > 0)
                throw new OoaException("CR.CONFLICT", "This runner is single-user and already someone's default runner", "Make it a multi-user runner first, or choose another runner.");
            db.tx(() -> {
                db.update("DELETE FROM user_devices WHERE username = ?", name);
                db.update("INSERT INTO user_devices (username, device_id, updated, updated_by) VALUES (?,?,?,?)", name, deviceId, now(), by.username());
                return null;
            });
        }
        audit.record(by.username(), "user.default_runner", "user", name, Map.of("device", deviceId == null ? "" : deviceId), "ok", ip);
    }

    /** Removes a runner: it must not be running anything and is taken off pools, schedules, triggers and default runners. */
    public void deleteDevice(User by, String deviceId, String ip) {
        require(by, "devices.manage", "manage runners");
        if (db.one("SELECT id FROM devices WHERE id = ?", deviceId) == null) throw notFound("Runner");
        if (count("SELECT COUNT(*) AS n FROM runs WHERE device_id = ? AND status IN ('queued', 'running')", deviceId) > 0)
            throw new OoaException("CR.CONFLICT", "The runner has queued or running work", "Stop it or wait for it to finish.");
        List<String> used = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT name FROM schedules WHERE device_id = ?", deviceId)) used.add("schedule " + r.get("name"));
        for (Map<String, Object> r : db.query("SELECT name FROM triggers WHERE device_id = ?", deviceId)) used.add("trigger " + r.get("name"));
        if (!used.isEmpty()) throw new OoaException("CR.IN_USE", "The runner is used by " + String.join(", ", used), "Change those first.", false, Map.of("used_by", used));
        db.tx(() -> {
            db.update("DELETE FROM user_devices WHERE device_id = ?", deviceId);
            for (Map<String, Object> p : db.query("SELECT id, devices FROM device_pools")) {
                List<String> devs = new ArrayList<>(csv(p.get("devices")));
                if (devs.remove(deviceId)) db.update("UPDATE device_pools SET devices = ? WHERE id = ?", String.join(",", devs), p.get("id"));
            }
            db.update("DELETE FROM license_assignments WHERE principal_type = 'device' AND principal = ?", deviceId);   // its seat is free again
            db.update("DELETE FROM runner_files WHERE device_id = ?", deviceId);
            db.update("DELETE FROM runner_samples WHERE device_id = ?", deviceId);
            db.update("DELETE FROM devices WHERE id = ?", deviceId);
            return null;
        });
        audit.record(by.username(), "device.delete", "device", deviceId, null, "ok", ip);
    }

    /**
     * Removes temporary runners (VDI) not heard from for temporary_runner_hours, with their seat and default-runner and
     * pool entries. One with queued or running work, or used by a schedule or trigger, stays (and is retried later).
     */
    void expireTemporaryRunners() {
        Instant cutoff = now().minus(Duration.ofHours(Math.max(1, platform.intSetting("temporary_runner_hours"))));
        for (Map<String, Object> d : db.query("SELECT id, name FROM devices WHERE lifespan = 'temporary' AND last_seen < ?", cutoff)) {
            String id = (String) d.get("id");
            if (count("SELECT COUNT(*) AS n FROM runs WHERE device_id = ? AND status IN ('queued', 'running')", id) > 0) continue;
            if (count("SELECT COUNT(*) AS n FROM schedules WHERE device_id = ?", id) > 0 || count("SELECT COUNT(*) AS n FROM triggers WHERE device_id = ?", id) > 0) continue;
            db.tx(() -> {
                db.update("DELETE FROM user_devices WHERE device_id = ?", id);
                for (Map<String, Object> p : db.query("SELECT id, devices FROM device_pools")) {
                    List<String> devs = new ArrayList<>(csv(p.get("devices")));
                    if (devs.remove(id)) db.update("UPDATE device_pools SET devices = ? WHERE id = ?", String.join(",", devs), p.get("id"));
                }
                db.update("DELETE FROM license_assignments WHERE principal_type = 'device' AND principal = ?", id);
                db.update("DELETE FROM runner_files WHERE device_id = ?", id);
                db.update("DELETE FROM devices WHERE id = ?", id);
                return null;
            });
            audit.record("system", "device.expired", "device", id, Map.of("name", d.get("name"), "offline_since_before", cutoff.toString()), "ok", null);
        }
    }

    /** Atomically assigns the oldest queued run of this device and returns its job (bot bundle, inputs, global values). */
    @SuppressWarnings("unchecked")
    /** The release of this One CommandCenter; runners may be this release or older, never newer (they may use what it does not know). */
    public static final String VERSION = com.oneofficeautomation.sdk.BuildInfo.VERSION;

    /** Compares dotted versions numerically (0.10.0 is newer than 0.9.2); missing parts count as 0. */
    public static int compareVersions(String a, String b) {
        String[] x = String.valueOf(a).split("[.-]"), y = String.valueOf(b).split("[.-]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length && x[i].matches("\\d+") ? Integer.parseInt(x[i]) : 0, q = i < y.length && y[i].matches("\\d+") ? Integer.parseInt(y[i]) : 0;
            if (p != q) return Integer.compare(p, q);
        }
        return 0;
    }

    /** "ok", or why the runner's version may not take work (a runner newer than One CommandCenter). */
    static String versionStatus(Object runnerVersion) {
        if (runnerVersion == null || String.valueOf(runnerVersion).isBlank() || "null".equals(String.valueOf(runnerVersion))) return "ok";
        return compareVersions(String.valueOf(runnerVersion), VERSION) > 0 ? "newer_than_command_center" : "ok";
    }

    // ---------- waiting for work (the runner's long poll) ----------
    private final Object wakeUp = new Object();
    /** Runners told to send a heartbeat now (a run of theirs was stopped, paused or resumed). */
    private final Set<String> checkNow = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private volatile byte[] auditKey;

    /** The audit chain key: 32 random bytes made once, kept in settings encrypted with the vault key. */
    byte[] auditKey() {
        byte[] k = auditKey;
        if (k != null) return k;
        Map<String, Object> r = db.one("SELECT json_value FROM settings WHERE name = 'audit_chain_key'");
        if (r == null) {
            byte[] fresh = new byte[32];
            Security.RANDOM.nextBytes(fresh);
            try {
                db.update("INSERT INTO settings (name, json_value, updated, updated_by) VALUES (?,?,?,?)", "audit_chain_key",
                    JsonLite.write(vault.encrypt(Base64.getEncoder().encodeToString(fresh), "audit-chain")), now(), "system");
            } catch (OoaException e) { return auditKey(); }   // made by another request at the same moment
            return auditKey = fresh;
        }
        return auditKey = Base64.getDecoder().decode(vault.decrypt(String.valueOf(JsonLite.parse((String) r.get("json_value"))), "audit-chain"));
    }

    /** Wakes runners waiting for work: a run was queued, or a run of theirs needs controlling (deviceId null: all). */
    /** With a runner's heartbeat: a person's device credentials to check or apply, if asked (DeviceLogin, round 3 item 9 B4). */
    public void deviceLoginHeartbeat(Map<String, Object> d, Map<String, Object> out) { DeviceLogin.heartbeat(this, d, out); }

    public void wake(String deviceId, boolean control) {
        if (control && deviceId != null) checkNow.add(deviceId);
        synchronized (wakeUp) { wakeUp.notifyAll(); }
    }

    /**
     * The next job for a runner, waiting up to {@code waitMs} for one (a long poll: the runner gets work the moment it is
     * queued, without asking every few seconds). Answers {job}, {job: false}, or {job: false, check: true} when the runner
     * should send a heartbeat at once (a run of its own was stopped or paused). Checks again every 2 seconds in any case,
     * for work queued without a wake-up (runner pools, other One CommandCenter nodes).
     */
    public Map<String, Object> nextJob(Map<String, Object> d, long waitMs) {
        String did = (String) d.get("id");
        long end = System.currentTimeMillis() + Math.max(0, Math.min(waitMs, 25_000));
        while (true) {
            Map<String, Object> job = claimNext(d);
            if (job != null) return Map.of("job", job);
            if (checkNow.remove(did)) return Map.of("job", false, "check", true);
            long left = end - System.currentTimeMillis();
            if (left <= 0) return Map.of("job", false);
            synchronized (wakeUp) {
                try { wakeUp.wait(Math.min(left, 2000)); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return Map.of("job", false); }
            }
        }
    }

    /**
     * The toolkits an agent and the agents it calls use (from their steps), and which of them a runner lacks. A runner
     * that has not reported its toolkits yet (an older one) is not checked.
     */
    @SuppressWarnings("unchecked")
    static Set<String> missingToolkits(Object runnerToolkits, Map<String, Object> main, Map<String, Object> bundle) {
        if (runnerToolkits == null || String.valueOf(runnerToolkits).isBlank()) return Set.of();
        Set<String> has = new HashSet<>();
        for (String t : String.valueOf(runnerToolkits).split(",")) has.add(t.substring(0, Math.max(0, t.indexOf('@'))));
        Set<String> missing = new TreeSet<>();
        List<Map<String, Object>> flows = new ArrayList<>(List.of(main));
        for (Object b : bundle.values()) if (b instanceof Map<?, ?> m) flows.add((Map<String, Object>) m);
        for (Map<String, Object> f : flows)
            for (Map<String, Object> s : com.oneofficeautomation.runner.Steps.walkFlow(f)) {
                String a = String.valueOf(s.get("action"));
                if (!a.contains("/")) continue;
                String pid = a.substring(0, a.indexOf('/'));
                if (!has.contains(pid)) missing.add(pid);
            }
        return missing;
    }

    /** The runner versions an agent needs (its requires.runtime), or null when it names none. */
    public static String runtimeRange(Map<String, Object> flow) {
        return flow != null && flow.get("requires") instanceof Map<?, ?> req && req.get("runtime") instanceof String r && !r.isBlank() ? r.trim() : null;
    }

    /**
     * Whether a runner's version meets an agent's requires.runtime (PackageRegistry.satisfies; a build suffix such as
     * -SNAPSHOT is ignored). A runner whose version is unknown, or a range that cannot be read, does not.
     */
    public static boolean runtimeMet(Object runnerVersion, String range) {
        if (range == null || range.isBlank()) return true;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(\\d+\\.\\d+\\.\\d+)").matcher(runnerVersion == null ? "" : String.valueOf(runnerVersion).trim());
        if (!m.find()) return false;
        try { return com.oneofficeautomation.sdk.PackageRegistry.satisfies(m.group(1), range); }
        catch (RuntimeException e) { return false; }
    }

    private void requireToolkits(Map<String, Object> d, Map<String, Object> main, Map<String, Object> bundle) {
        String range = runtimeRange(main);
        if (!runtimeMet(d.get("agent_version"), range)) {
            String has = d.get("agent_version") == null || String.valueOf(d.get("agent_version")).isBlank() ? "an unknown version" : String.valueOf(d.get("agent_version"));
            throw new OoaException("RUN.RUNTIME_MISMATCH", "The agent needs runner version " + range + ", and the runner " + d.get("name") + " has " + has,
                "Update the runner (Runners > Update), or send the run to a runner that has a version in that range.", false,
                Map.of("needs", range, "runner_version", String.valueOf(d.get("agent_version"))));
        }
        Set<String> missing = new TreeSet<>(missingToolkits(d.get("toolkits"), main, bundle));
        missing.removeIf(customToolkits::isCustom);   // custom toolkits go with the run
        if (!missing.isEmpty()) throw new OoaException("RUN.TOOLKIT_MISSING", "The runner " + d.get("name") + " does not have the toolkit(s) " + String.join(", ", missing),
            "Update the runner (Runners > Update), or send the run to a runner that has them.", false, Map.of("missing", new ArrayList<>(missing)));
    }

    /**
     * Run review R19: a free runner (nothing queued or running) takes the oldest, most urgent run waiting on one of its
     * pools, if its version meets the agent's. One at a time, so the work stays spread over the pool's runners.
     */
    @SuppressWarnings("unchecked")
    void bindPoolRun(String did, Object version) {
        if (count("SELECT COUNT(*) AS n FROM runs WHERE device_id = ? AND status IN ('queued', 'running')", did) > 0) return;
        List<String> pools = new ArrayList<>();
        for (Map<String, Object> p : db.query("SELECT id, devices FROM device_pools")) if (csvList(p.get("devices")).contains(did)) pools.add((String) p.get("id"));
        if (pools.isEmpty()) return;
        List<Object> args = new ArrayList<>(pools);
        for (Map<String, Object> r : db.query("SELECT id, bot_path, version FROM runs WHERE status = 'queued' AND device_id IS NULL AND pool_id IN ("
                + String.join(",", Collections.nCopies(pools.size(), "?")) + ") ORDER BY COALESCE(priority, 0) DESC, created LIMIT 10", args.toArray())) {
            try {
                Map<String, Object> flow = (Map<String, Object>) content((String) r.get("bot_path"), r.get("version")).get("flow");
                if (!runtimeMet(version, runtimeRange(flow))) continue;
            } catch (RuntimeException unreadable) { continue; }
            if (db.update("UPDATE runs SET device_id = ? WHERE id = ? AND device_id IS NULL AND status = 'queued'", did, r.get("id")) == 1) {
                audit.record("scheduler", "run.bind", "run", (String) r.get("id"), Map.of("device", did), "ok", null);
                return;
            }
        }
    }

    public Map<String, Object> claimNext(Map<String, Object> d) {
        String did = (String) d.get("id");
        // a runner newer than this One CommandCenter gets no work until One CommandCenter is updated
        Map<String, Object> ver = db.one("SELECT agent_version FROM devices WHERE id = ?", did);
        if (ver != null && !"ok".equals(versionStatus(ver.get("agent_version")))) return null;
        if (!runnerCare.takesWork(did)) return null;   // in maintenance, or above its CPU or memory limit
        bindPoolRun(did, ver == null ? null : ver.get("agent_version"));   // run review R19
        for (Map<String, Object> r : db.query("SELECT id FROM runs WHERE device_id = ? AND status = 'queued' ORDER BY COALESCE(priority, 0) DESC, created LIMIT 5", did)) {
            if (db.update("UPDATE runs SET status = 'running', started = ? WHERE id = ? AND status = 'queued'", now(), r.get("id")) != 1) continue;
            Map<String, Object> run = db.one("SELECT * FROM runs WHERE id = ?", r.get("id"));
            // the license may have changed since the run was queued (expired, or the runner's seat taken back)
            String licenseProblem = licensing.runProblem(did, String.valueOf(run.get("run_as") != null ? run.get("run_as") : run.get("requested_by")), String.valueOf(run.get("source")));
            if (licenseProblem != null) {
                db.update("UPDATE runs SET status = 'failed', finished = ?, error = ? WHERE id = ?", now(),
                    JsonLite.write(new OoaException(licensing.expired() ? "CR.LICENSE_EXPIRED" : "CR.LICENSE_REQUIRED", licenseProblem, "An administrator adds or renews the license in Manage > Licenses.").toMap()), run.get("id"));
                audit.record("agent:" + d.get("name"), "run.finish", "run", (String) run.get("id"), Map.of("status", "failed", "code", "CR.LICENSE_REQUIRED"), "failed", null);
                continue;
            }
            Map<String, Object> main = (Map<String, Object>) content((String) run.get("bot_path"), run.get("version")).get("flow");
            Map<String, Object> bundle = new LinkedHashMap<>();
            // 4.9f: tool agents of AI agent steps come along only from folders the run's user may run
            Object runUser = run.get("run_as") != null ? run.get("run_as") : run.get("requested_by");
            Map<String, Object> runUserRow = runUser == null ? null : db.one("SELECT username, role FROM users WHERE username = ?", runUser);
            try { collect(main, bundle, 0, runUserRow == null ? null : (String) runUserRow.get("username"), runUserRow == null ? null : (String) runUserRow.get("role")); }
            catch (OoaException refused) {
                db.update("UPDATE runs SET status = 'failed', finished = ?, error = ? WHERE id = ?", now(), JsonLite.write(refused.toMap()), run.get("id"));
                audit.record("agent:" + d.get("name"), "run.finish", "run", (String) run.get("id"), Map.of("status", "failed", "code", refused.code()), "failed", null);
                continue;
            }
            Map<String, Object> globals = new LinkedHashMap<>();
            for (Map<String, Object> g : db.query("SELECT name, json_value FROM global_values")) globals.put((String) g.get("name"), JsonLite.parse((String) g.get("json_value")));
            // a run-as user's runs use that user's identity (credentials, audit of the agent's own actions)
            Object principal = run.get("run_as") != null ? run.get("run_as") : run.get("requested_by");
            // values set for a team the person belongs to (the first team by name when several set one)
            Set<String> byTeam = new HashSet<>();
            for (Map<String, Object> g : db.query("SELECT v.name, v.json_value FROM team_global_values v JOIN team_members m ON m.team_id = v.team_id JOIN teams t ON t.id = v.team_id "
                    + "WHERE m.username = ? ORDER BY t.name", principal))
                if (byTeam.add((String) g.get("name"))) globals.put((String) g.get("name"), JsonLite.parse((String) g.get("json_value")));
            // shared values a person may change for themselves: theirs when they set one
            for (Map<String, Object> g : db.query("SELECT u.name, u.json_value FROM user_global_values u JOIN global_values g ON g.name = u.name WHERE g.changeable = TRUE AND u.username = ?", principal))
                globals.put((String) g.get("name"), JsonLite.parse((String) g.get("json_value")));
            Map<String, Object> user = db.one("SELECT role FROM users WHERE username = ?", principal);
            String role = user == null ? "viewer" : (String) user.get("role");
            Map<String, Object> files;
            Map<String, Map<String, Object>> moduleParts = new LinkedHashMap<>();
            List<Map<String, Object>> custom;
            Map<String, Object> jobInputs;
            try {
                jobInputs = inputsForJob(String.valueOf(run.get("bot_path")), (String) run.get("inputs"));
                requireToolkits(d, main, bundle);
                custom = customToolkits.forJob(main, bundle);
                files = repoFiles.forJob(main, bundle, String.valueOf(principal), role);
                // what feature modules add to the job (Prompt skills: the skills the agent names)
                for (Map.Entry<String, ModuleContext.JobPart> p : modules.jobParts.entrySet()) moduleParts.put(p.getKey(), p.getValue().forJob(main, bundle, String.valueOf(principal)));
            } catch (OoaException e) {
                // a missing or forbidden file or skill fails the run before it starts, with the reason
                db.update("UPDATE runs SET status = 'failed', finished = ?, error = ? WHERE id = ?", now(), JsonLite.write(e.toMap()), run.get("id"));
                audit.record("agent:" + d.get("name"), "run.finish", "run", (String) run.get("id"), Map.of("status", "failed", "code", e.code()), "failed", null);
                continue;
            }
            Map<String, Object> job = new LinkedHashMap<>(Map.of("run_id", run.get("id"), "bot_path", run.get("bot_path"), "version", run.get("version"), "flow", main, "bots", bundle,
                    "inputs", jobInputs, "principal", principal, "global_values", globals));
            job.put("mode", run.get("run_mode") == null ? "unattended" : run.get("run_mode"));
            job.put("model_connections", platform.connectionsForJob(rolesOf(String.valueOf(principal), role)));
            Map<String, Object> saved = new LinkedHashMap<>(mailAccounts.forJob());   // mail accounts, as the Email toolkit's connections (MA-4)
            sharedData.markUsed(main, bundle);   // manage review CN10: when a run last used each app connection
        saved.putAll(connectionsForJob());                                     // a saved connection of the same name wins
            if (!saved.isEmpty()) job.put("connections", saved);
            if (!files.isEmpty()) job.put("files", files);
            moduleParts.forEach((k, v) -> { if (v != null && !v.isEmpty()) job.put(k, v); });
            Map<String, Object> guardrails = modules == null ? null : modules.guardrailsFor(String.valueOf(run.get("bot_path")));   // the folder's AI guardrails (governance)
            // Settings > AI (item 4n): AI switched off for everyone, and full logging of prompts and answers (off at first)
            if (platform.intSetting("ai_enabled") == 0 || platform.intSetting("ai_log_content") == 1) {
                guardrails = new LinkedHashMap<>(guardrails == null ? Map.of() : guardrails);
                if (platform.intSetting("ai_enabled") == 0) guardrails.put("disabled", true);
                if (platform.intSetting("ai_log_content") == 1) guardrails.put("log_content", true);
            }
            if (guardrails != null) job.put("guardrails", guardrails);
            // Settings: the run time limit; runners older than this release ignore it and keep 24 hours
            job.put("max_run_seconds", platform.intSetting("run_max_hours") * 3600L);
            if (platform.intSetting("runner_error_screenshots") == 0) job.put("error_screenshots", false);   // Settings: no pictures of the screen
            Map<String, Object> window = runWindowForJob(String.valueOf(job.get("mode")), run.get("run_window"));   // the run window on the runner's screen
            if (window != null) job.put("run_window", window);
            if (!custom.isEmpty()) job.put("custom_toolkits", custom);
            Map<String, Object> resume = runWaits.forJob((String) run.get("id"));   // a resumed run (G36): where it starts, with what
            if (resume != null) job.put("resume", resume);
            events.emit("run.started", Map.of("run_id", run.get("id"), "runner_id", did, "runner", String.valueOf(d.get("name"))));
            return job;
        }
        return null;
    }

    /** Adds production versions of child bots (Run bot) and AI agent tools, transitively. */
    public void collect(Map<String, Object> flow, Map<String, Object> bundle, int depth) { collect(flow, bundle, depth, null, null); }

    /**
     * The same for a run of this user (4.9f): a tool agent of an AI agent step in a folder the user may not run is
     * refused (CR.FORBIDDEN, with the agent and the folder). No user (a run by no known person): not checked, as before.
     */
    @SuppressWarnings("unchecked")
    public void collect(Map<String, Object> flow, Map<String, Object> bundle, int depth, String username, String role) {
        if (depth > 10 || bundle.size() > 100) return;
        Set<String> toolAgents = username == null ? Set.of() : new HashSet<>(toolBotIds(flow));
        for (String botId : childBotIds(flow)) {
            if (bundle.containsKey(botId)) continue;
            Map<String, Object> b = db.one("SELECT path FROM bots WHERE bot_id = ? AND deleted_at IS NULL", botId);
            if (b == null) continue;  // the Runner reports a clear error if the bot is really needed
            String path = (String) b.get("path");
            if (toolAgents.contains(botId) && !Folders.atLeast(folders.access(username, role, path), "run")) {
                String f = Folders.folderOf(path);
                throw new OoaException("CR.FORBIDDEN", "The run's user " + username + " may not run " + path.replaceAll("\\.flow\\.json$", "") + ", a tool agent of an AI agent step (folder '" + (f.isEmpty() ? "(root)" : f) + "')",
                        "Ask someone who manages the folder's permissions for Run access for the run's user, or take the agent out of the AI agent step's tools.");
            }
            Map<String, Object> child;
            try { child = (Map<String, Object>) content(path, "production").get("flow"); }
            catch (OoaException ignored) { continue; }
            bundle.put(botId, child);
            collect(child, bundle, depth + 1, username, role);
        }
    }

    /** The tool agents (ids) of a flow's AI agent steps, without outside tools (mcp:NAME, a2a:NAME). */
    @SuppressWarnings("unchecked")
    static List<String> toolBotIds(Map<String, Object> flow) {
        List<String> ids = new ArrayList<>();
        for (Map<String, Object> s : com.oneofficeautomation.runner.Steps.walkFlow(flow)) {
            if (!"ooa.ai_agent/run".equals(s.get("action")) || !(s.get("args") instanceof Map<?, ?> a)) continue;
            for (String k : List.of("tools", "sensitive_tools")) if (a.get(k) instanceof List<?> l) for (Object x : l)
                if (x instanceof String xs && !xs.startsWith("mcp:") && !xs.startsWith("a2a:") && !ids.contains(xs)) ids.add(xs);
        }
        return ids;
    }

    public Map<String, Object> runOnDevice(Map<String, Object> d, String runId) {
        Map<String, Object> r = db.one("SELECT * FROM runs WHERE id = ?", runId);
        if (r == null || !d.get("id").equals(r.get("device_id"))) throw notFound("Run");
        return r;
    }

    @SuppressWarnings("unchecked")
    public void appendEvents(Map<String, Object> d, String runId, List<Object> events) {
        Map<String, Object> r = runOnDevice(d, runId);
        if (!"running".equals(r.get("status"))) return;
        List<Object> fresh = new ArrayList<>();   // the entries not stored before (a runner may send a batch again)
        db.tx(() -> {
            fresh.clear();
            int healed = 0;
            // the numbers already kept in this batch's range, read once (a runner may send a batch again)
            long low = Long.MAX_VALUE, high = Long.MIN_VALUE;
            for (Object o : events) if (o instanceof Map<?, ?> m && m.get("seq") instanceof Number n) { low = Math.min(low, n.longValue()); high = Math.max(high, n.longValue()); }
            Set<Long> kept = new HashSet<>();
            if (low <= high) for (Map<String, Object> k : db.query("SELECT seq FROM run_events WHERE run_id = ? AND seq >= ? AND seq <= ?", runId, low, high)) kept.add(((Number) k.get("seq")).longValue());
            for (Object o : events) {
                Map<String, Object> e = (Map<String, Object>) o;
                Object seq = e.get("seq");
                if (!(seq instanceof Number)) continue;
                if (!kept.add(((Number) seq).longValue())) continue;
                db.update("INSERT INTO run_events (run_id, seq, event) VALUES (?,?,?)", runId, ((Number) seq).longValue(), fittedEvent(e, EVENT_MAX));
                fresh.add(e);
                if ("step.healed".equals(e.get("type"))) healed++;
            }
            // Phase 3.7: steps a fallback locator found (self-healing), counted once, as the events above are stored once
            if (healed > 0) db.update("UPDATE runs SET healed_steps = COALESCE(healed_steps, 0) + ? WHERE id = ?", healed, runId);
            keepProgress(runId, fresh);
            return null;
        });
        // run log streaming (G38): the new entries as one run.log event, when a subscription takes them
        if (!fresh.isEmpty() && this.events.wanted("run.log"))
            this.events.emit("run.log", Map.of("run_id", runId, "bot_path", String.valueOf(r.get("bot_path")), "runner_id", String.valueOf(d.get("id")), "lines", fresh));
    }

    /** The longest event the run_events column takes, with room to spare (it holds 20,000 characters). */
    static final int EVENT_MAX = 19000;

    /**
     * An event as it is stored: its JSON, with long texts and lists shortened until it fits the column, so it is always
     * valid JSON (Phase 4 G-b; cutting the JSON itself made the event unreadable). When even short values do not fit,
     * only what places the event is kept (run, number, type, time, step) and its data says it was cut.
     */
    static String fittedEvent(Map<String, Object> e, int max) {
        String json = JsonLite.write(e);
        for (int limit : new int[] { 4000, 1000, 200, 40 }) {
            if (json.length() <= max) return json;
            json = JsonLite.write(shortened(e, limit));
        }
        if (json.length() <= max) return json;
        Map<String, Object> m = new LinkedHashMap<>();
        for (String k : List.of("runId", "seq", "type", "ts", "stepId")) if (e.containsKey(k)) m.put(k, e.get(k));
        m.put("data", Map.of("cut", true));
        return JsonLite.write(m);
    }

    /** A value with each text longer than limit cut (saying how much was left out), and long lists cut the same way. */
    static Object shortened(Object v, int limit) {
        if (v instanceof String s) {
            if (s.length() <= limit) return s;
            int end = Character.isHighSurrogate(s.charAt(limit - 1)) ? limit - 1 : limit;
            return s.substring(0, end) + "... (" + (s.length() - end) + " more characters)";
        }
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> en : m.entrySet()) out.put(String.valueOf(en.getKey()), en.getKey().equals("seq") ? en.getValue() : shortened(en.getValue(), limit));
            return out;
        }
        if (v instanceof List<?> l) {
            int keep = Math.max(3, limit / 20);
            List<Object> out = new ArrayList<>();
            for (int i = 0; i < Math.min(keep, l.size()); i++) out.add(shortened(l.get(i), limit));
            if (l.size() > keep) out.add("... (" + (l.size() - keep) + " more)");
            return out;
        }
        return v;
    }

    @SuppressWarnings("unchecked")
    public void finish(Map<String, Object> d, String runId, Map<String, Object> result) {
        Map<String, Object> r = runOnDevice(d, runId);
        if (!"running".equals(r.get("status"))) return;
        String status = String.valueOf(result.getOrDefault("status", "failed"));
        if (!Set.of("success", "failed", "stopped", "suspended").contains(status)) status = "failed";
        // a suspended run (G36) must have told One CommandCenter what it waits for; other ends cancel its waits
        String ended = runWaits.onRunEnd(runId, status);
        if (!ended.equals(status)) {
            result = new LinkedHashMap<>(result);
            result.put("error", new OoaException("LONGRUN.NOT_REGISTERED", "The run ended as suspended, but One CommandCenter has no wait for it", "Run the agent again; if it keeps happening, report it with the run id.").toMap());
            status = ended;
        }
        Instant started = r.get("started") == null ? now() : Instant.parse(r.get("started").toString());
        // the run's AI calls are recorded before it shows as finished, so whoever waits for the status sees them
        if (result.get("ai_calls") instanceof List<?> calls) platform.recordAiCalls(r, calls);
        db.update("UPDATE runs SET status = ?, finished = ?, duration_ms = ?, error = ?, outputs = ?, steps = ? WHERE id = ?",
                status, now(), Duration.between(started, now()).toMillis(), result.get("error") == null ? null : JsonLite.write(result.get("error")),
                JsonLite.write(result.getOrDefault("outputs", Map.of())), result.get("stepsExecuted") instanceof Number n ? n.intValue() : null, runId);
        try { metrics.runFinished(status, Duration.between(started, now()).toMillis()); } catch (RuntimeException ignored) { }
        figures.rollup.runEnded(runId);   // monitor review X1/BU5: counted in the figures now, its minutes saved fixed on the run
        audit.record("agent:" + d.get("name"), "run.finish", "run", runId, Map.of("status", status), "ok", null);
        try { locks.releaseForRun(runId, "its run ended (" + status + ")"); } catch (RuntimeException e) { /* the server clock gives them back */ }
        if (status.equals("suspended")) return;   // the chain goes on: its work item, workflow, test and callback wait for the run that ends it
        afterRunEnded(r, status, result);
    }

    /**
     * What follows the end of a run, or of a chain of suspended and resumed runs (G36): its work item, KPIs, test case,
     * workflow, failing trigger, failure mail and callback. A workflow and a test know the chain by its first run.
     */
    public void afterRunEnded(Map<String, Object> r, String status, Map<String, Object> result) {
        String runId = (String) r.get("id");
        String root = runWaits.rootRun(runId);
        Map<String, Object> first = r;
        if (!root.equals(runId)) { first = new LinkedHashMap<>(r); first.put("id", root); }
        platform.itemFinished(runId, status, result.get("error"), result.get("outputs"));
        // a queue's runner is free again: give it the next item now rather than at the next clock tick (the leader only)
        if (r.get("queue_item_id") != null && cluster.isLeader()) Thread.ofVirtual().start(() -> { try { platform.dispatch(); } catch (RuntimeException ignored) { } });
        // B1: every kind of trigger, not only polling ones (webhook, file, mail rule, document, runner events)
        if (status.equals("failed") && r.get("source") instanceof String src && triggerOfSource(src) instanceof String tid) switchOffFailingTrigger(tid);
        if (status.equals("failed") && platform.intSetting("notify_run_failed") == 1) runFailedMail(r, result.get("error"));
        // feature modules, with the chain's first run as the kernel's own follow-up gets it (test sets, KPIs, One Chat)
        if (modules != null) modules.runEnded(first, status, result);
        if (r.get("callback_url") != null) callback((String) r.get("callback_url"), runId, status, result);
    }

    /** The time zone for a new schedule that names none: Settings' default, otherwise UTC. */
    String defaultTimeZone() {
        String z = String.valueOf(platform.setting("default_time_zone")).trim();
        return z.isEmpty() ? "UTC" : z;
    }

    /** Settings: e-mails the person who started a run that failed. */
    List<String> runFailedMail(Map<String, Object> run, Object error) {
        String bot = String.valueOf(run.get("bot_path")).replaceAll("\\.(flow|process)\\.json$", "");
        String why = error instanceof Map<?, ?> e ? String.valueOf(e.get("message")) : error == null ? "No reason was given" : String.valueOf(error);
        String link = String.valueOf(platform.setting("public_url")).trim().replaceAll("/+$", "");
        return mailPeople(List.of(String.valueOf(run.get("requested_by"))), "Run failed: " + bot,
                "The run " + run.get("id") + " of " + bot + " failed.\n\n" + why + "\n\n"
                + (link.isEmpty() ? "Open One CommandCenter to see it (Activity > Historical)." : "See it: " + link + "/next/#/history"), "run", (String) run.get("id"));
    }

    /**
     * Settings: e-mails people about their own work, in the background, so a slow mail server never holds up a run or a
     * workflow. people are user names, or user:name / role:name as a workflow assigns tasks; disabled accounts and
     * people with no e-mail address are left out. Returns the addresses written to (empty when e-mail is not set up).
     */
    public List<String> mailPeople(Collection<String> people, String subject, String body, String objectType, String objectId) {
        if (!mailer.configured()) return List.of();
        List<String> to = addressesOf(people);
        if (to.isEmpty()) return to;
        Thread.ofVirtual().start(() -> {
            try { mailer.send(to, subject, body); audit.record("system", "mail.notify", objectType, objectId, Map.of("to", to.size()), "ok", null); }
            catch (RuntimeException e) { audit.record("system", "mail.notify", objectType, objectId, String.valueOf(e.getMessage()), "failed", null); }
        });
        return to;
    }

    /** The e-mail addresses of people named as user names, user:NAME or role:NAME (at most 50; not role:*, disabled accounts or people without one). */
    List<String> addressesOf(Collection<String> people) {
        Set<String> names = new LinkedHashSet<>();
        for (String p : people) {
            String t = p == null ? "" : p.trim();
            if (t.startsWith("role:")) {
                String role = t.substring(5);
                if (role.equals("*")) continue;   // everyone: too many for an e-mail; the task inbox shows it
                for (Map<String, Object> u : db.query("SELECT username FROM users WHERE role = ? UNION SELECT username FROM user_roles WHERE role = ?", role, role))
                    names.add((String) u.get("username"));
            } else if (!t.isEmpty()) names.add(t.startsWith("user:") ? t.substring(5) : t);
        }
        List<String> to = new ArrayList<>();
        for (String n : names) {
            Map<String, Object> u = db.one("SELECT email FROM users WHERE username = ? AND enabled = TRUE", n);
            if (u != null && u.get("email") instanceof String e && !e.isBlank() && !to.contains(e.trim())) to.add(e.trim());
            if (to.size() == 50) break;
        }
        return to;
    }

    /**
     * Settings: a trigger whose last trigger_max_failures runs all failed is switched off (paused) with the reason,
     * so a broken agent does not run again and again.
     */
    void switchOffFailingTrigger(String triggerId) {
        int most = platform.intSetting("trigger_max_failures");
        if (most <= 0) return;
        List<Map<String, Object>> last = db.query("SELECT status FROM runs WHERE " + TRIGGER_RUNS + " AND status IN ('success', 'failed', 'stopped') ORDER BY created DESC LIMIT " + Math.min(most, 100),
                triggerRunParams(triggerId));
        if (last.size() < most || last.stream().anyMatch(x -> !"failed".equals(x.get("status")))) return;
        // a grace period (Settings): only when the run of failures began at least that many days ago, by runs.created
        int grace = platform.intSetting("trigger_failure_grace_days");
        if (grace > 0) {
            Map<String, Object> ok = db.one("SELECT MAX(created) AS t FROM runs WHERE " + TRIGGER_RUNS + " AND status IN ('success', 'stopped')", triggerRunParams(triggerId));
            Map<String, Object> first = ok == null || ok.get("t") == null
                    ? db.one("SELECT MIN(created) AS t FROM runs WHERE " + TRIGGER_RUNS + " AND status = 'failed'", triggerRunParams(triggerId))
                    : db.one("SELECT MIN(created) AS t FROM runs WHERE " + TRIGGER_RUNS + " AND status = 'failed' AND created > ?", triggerRunParams(triggerId, Instant.parse(String.valueOf(ok.get("t")))));
            if (first == null || first.get("t") == null || Instant.parse(String.valueOf(first.get("t"))).isAfter(now().minus(Duration.ofDays(grace)))) return;
        }
        if (db.update("UPDATE triggers SET enabled = FALSE, last_error = ? WHERE id = ? AND enabled = TRUE",
                "Switched off after " + most + " failed runs in a row" + (grace > 0 ? " over at least " + grace + " day" + (grace == 1 ? "" : "s") : "") + " (Settings)", triggerId) > 0)
            audit.record("system", "trigger.switched_off", "trigger", triggerId, Map.of("failed_runs", most, "grace_days", grace), "ok", null);
    }

    /**
     * B1: the runs a trigger started, of every kind: by the run's source (trigger:, webhook: and file: carry the trigger's
     * id, so runs from before the trigger history count too) or by the trigger's history (Phase 3.9), which also holds the
     * runs a mail rule started for it (their source names the rule). Placeholders: triggerRunParams.
     */
    static final String TRIGGER_RUNS = "(source IN (?, ?, ?) OR id IN (SELECT run_id FROM trigger_firings WHERE trigger_id = ? AND run_id IS NOT NULL))";

    static Object[] triggerRunParams(String triggerId, Object... more) {
        List<Object> p = new ArrayList<>(List.of("trigger:" + triggerId, "webhook:" + triggerId, "file:" + triggerId, triggerId));
        p.addAll(java.util.Arrays.asList(more));
        return p.toArray();
    }

    /** B1: the trigger that started a run with this source, or null when no trigger did (manual, schedule, API, ...). */
    String triggerOfSource(String source) {
        for (String kind : List.of("trigger:", "webhook:", "file:")) if (source.startsWith(kind)) return source.substring(kind.length());
        if (!source.startsWith("mail-rule:")) return null;
        Map<String, Object> rule = db.one("SELECT target FROM mail_rules WHERE id = ? AND target_kind = 'trigger'", source.substring("mail-rule:".length()));
        return rule == null ? null : (String) rule.get("target");
    }

    /** Settings: work items in progress longer than queue_abandon_hours are marked failed as abandoned. */
    void abandonStaleItems() {
        int hours = platform.intSetting("queue_abandon_hours");
        if (hours <= 0) return;
        Instant cutoff = now().minus(Duration.ofHours(hours));
        String error = JsonLite.write(Map.of("code", "QUEUE.ABANDONED", "message", "In progress for more than " + hours + " hours without an answer",
                "suggestedFix", "Check the runner and the agent, then retry the item."));
        for (Map<String, Object> i : db.query("SELECT id, queue_id FROM queue_items WHERE status = 'in_progress' AND updated < ?", cutoff))
            if (db.update("UPDATE queue_items SET status = 'failed', error = ?, updated = ?, finished = ? WHERE id = ? AND status = 'in_progress'", error, now(), now(), i.get("id")) > 0) {
                audit.record("system", "queue.item_abandoned", "queue_item", (String) i.get("id"), Map.of("hours", hours), "ok", null);
                events.emit("queue.item_abandoned", Map.of("item_id", i.get("id"), "queue_id", String.valueOf(i.get("queue_id")), "status", "failed"));
            }
    }

    /** Posts the run result to the caller's callback URL in the background (3 attempts); failures are audited, never raised. */
    void callback(String url, String runId, String status, Map<String, Object> result) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("run_id", runId); body.put("status", status);
        body.put("outputs", result.getOrDefault("outputs", Map.of())); body.put("error", result.get("error"));
        Thread t = new Thread(() -> {
            try { NetGuard.check(this, url, "The callback address"); }
            catch (OoaException e) { audit.record("system", "run.callback", "run", runId, Map.of("error", e.getMessage()), "failed", null); return; }
            java.net.http.HttpClient http = java.net.http.HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
            for (int attempt = 1; attempt <= 3; attempt++) {
                try {
                    var res = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(url)).timeout(Duration.ofSeconds(20))
                            .header("Content-Type", "application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString(JsonLite.write(body))).build(),
                            java.net.http.HttpResponse.BodyHandlers.discarding());
                    if (res.statusCode() < 300) { audit.record("system", "run.callback", "run", runId, Map.of("status", res.statusCode()), "ok", null); return; }
                } catch (Exception ignored) { /* retry */ }
                try { Thread.sleep(1000L * attempt); } catch (InterruptedException e) { return; }
            }
            audit.record("system", "run.callback", "run", runId, Map.of("url", url), "failed", null);
        }, "ooa-callback");
        t.setDaemon(true);
        t.start();
    }

    /**
     * A running agent's request to One CommandCenter (the Jobs and alerts toolkit, gap G32), sent by its runner. The run
     * must be running on that runner; it acts as the run's user (the run-as user, else who started it), with that
     * person's permissions, and every call is audited as the agent for that user.
     */
    public Map<String, Object> runRequest(Map<String, Object> d, String runId, String call, Map<String, Object> args) {
        Map<String, Object> run = runOnDevice(d, runId);
        if (!"running".equals(run.get("status"))) throw new OoaException("JOBS.NOT_RUNNING", "Only a running agent can ask One CommandCenter", "Use this only from a step of a running agent.");
        String name = (String) (run.get("run_as") != null ? run.get("run_as") : run.get("requested_by"));
        Map<String, Object> row = name == null ? null : db.one("SELECT * FROM users WHERE username = ? AND enabled = ?", name, true);
        if (row == null) throw new OoaException("JOBS.NO_USER", "The run's user '" + name + "' is not an active user of One CommandCenter", "Run the agent as an active user.");
        User as = user(row);
        String actor = "agent:" + d.get("name") + " for " + as.username();
        String job = args.get("job_id") instanceof String s ? s.strip() : null;
        Map<String, Object> out;
        switch (call) {
            case "get_job" -> {
                require(as, "runs.view", "see other runs");
                Map<String, Object> r = db.one("SELECT r.id, r.bot_path, r.status, r.requested_by, r.run_as, r.created, r.started, r.finished, r.duration_ms, r.error, d.name AS device_name "
                        + "FROM runs r LEFT JOIN devices d ON d.id = r.device_id WHERE r.id = ?", job);
                if (r == null || !folders.mayView(as, (String) r.get("bot_path"))) throw new OoaException("JOBS.NOT_FOUND", "There is no run '" + job + "' that " + as.username() + " may see", "Check the run id in Agent activity; you see only runs you started or may manage.");
                out = jobRecord(r);
            }
            case "list_jobs" -> {
                require(as, "runs.view", "see other runs");
                String status = args.get("status") instanceof String s && !s.isBlank() ? s : "active";
                String agent = args.get("agent") instanceof String s && !s.isBlank() ? s.strip() : null;
                int limit = args.get("limit") instanceof Number n ? Math.max(1, Math.min(200, n.intValue())) : 50;
                List<Object> rows = new ArrayList<>();
                for (Map<String, Object> r : runs(as, status.equals("all") ? "" : status, 500)) {
                    if (agent != null && !agent.equals(r.get("bot_path"))) continue;
                    if (!folders.mayView(as, (String) r.get("bot_path"))) continue;
                    rows.add(jobRecord(r));
                    if (rows.size() >= limit) break;
                }
                out = Map.of("jobs", rows);
            }
            case "stop_job" -> {
                if (runId.equals(job)) throw new OoaException("JOBS.SELF", "An agent cannot stop its own run this way", "Use the Stop agent step.");
                Map<String, Object> r = db.one("SELECT bot_path, status FROM runs WHERE id = ?", job);
                if (r == null || !folders.mayView(as, (String) r.get("bot_path"))) throw new OoaException("JOBS.NOT_FOUND", "There is no run '" + job + "' that " + as.username() + " may see", "Check the run id in Agent activity; you see only runs you started or may manage.");
                if (!Set.of("queued", "running").contains(String.valueOf(r.get("status")))) out = Map.of("stopped", false, "status", r.get("status"));
                else { control(as, job, "stop", null); out = Map.of("stopped", true, "status", "stopping"); }
            }
            case "calendar" -> {   // gap G34: a holiday calendar for ooa.datetime's working-day actions, read as the run's user
                String cal = args.get("name") instanceof String s ? s.strip() : "";
                out = platform.calendarFor(as, cal);
                if (out == null) throw new OoaException("CALENDAR.NOT_FOUND", "There is no holiday calendar '" + cal + "' in One CommandCenter",
                        "Check the name under Run > Schedules > Holiday calendars, or give the holidays and weekend on the step.");
                audit.record(actor, "agent.calendar", "calendar", cal, Map.of("from_run", runId), "ok", null);
                return out;
            }
            case "repo_file" -> {   // G2: a file kept in One CommandCenter, named while the agent runs, read as the run's user
                String path = args.get("path") instanceof String s ? s.strip() : "";
                // RU-066: a checked-in agent, workflow or form at this path is read as one; any other path is a file, as before
                String itemPath = path.replace('\\', '/');
                if (itemPath.matches(".*\\.(flow|process|form)\\.json$") && db.one("SELECT path FROM bots WHERE path = ?", itemPath) != null)
                    return checkedInItem(as, actor, runId, itemPath, args.get("version"));
                Map<String, Object> f = repoFiles.get(as, path);
                byte[] b = (byte[]) f.get("content");
                if (b.length > RepoFiles.MAX_PER_RUN)
                    throw new OoaException("CR.TOO_LARGE", "The file is larger than " + (RepoFiles.MAX_PER_RUN >> 20) + " MB", "Keep large files on a file share the runner can read.");
                audit.record(actor, "agent.repo_file", "file", path, Map.of("from_run", runId, "size", b.length), "ok", null);
                return Map.of("path", path, "content", Base64.getEncoder().encodeToString(b), "content_type", String.valueOf(f.get("content_type")));
            }
            // long-running agents (G36); each audits itself
            case "create_callback" -> out = runWaits.createCallback(run, actor);
            case "suspend" -> out = runWaits.suspend(run, as, args, actor);
            case "create_task" -> out = runWaits.createTask(run, args, actor);
            case "task_status" -> out = runWaits.taskStatus(run, args);   // G44: an AI agent waiting for an approval it asked for
            default -> {
                // a request a feature module answers (insights: raise_alert); it audits it itself
                ModuleContext.RunRequest h = modules == null ? null : modules.runRequests.get(call);
                if (h == null) throw new OoaException("JOBS.BAD_CALL", "Unknown request '" + call + "'", "Use one of the requests the agent toolkit offers; update the runner if it is older than One CommandCenter.");
                return h.handle(run, as, args, actor);
            }
        }
        if (!Set.of("raise_alert", "create_callback", "suspend", "create_task", "task_status").contains(call)) audit.record(actor, "agent." + call, "run", job == null ? runId : job, Map.of("from_run", runId), "ok", null);
        return out;
    }

    /** A run as an agent sees it: no events, no inputs or outputs. */
    private static Map<String, Object> jobRecord(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (String k : List.of("id", "bot_path", "status", "requested_by", "run_as", "device_name", "created", "started", "finished", "duration_ms"))
            m.put(k, r.get(k) == null ? null : String.valueOf(r.get(k)));
        Object err = r.get("error") instanceof String s && !s.isBlank() ? JsonLite.parse(s) : null;
        m.put("error_code", err instanceof Map<?, ?> e ? e.get("code") : null);
        m.put("error_message", err instanceof Map<?, ?> e ? e.get("message") : null);
        return m;
    }

    public void control(User by, String runId, String action, String ip) {
        require(by, "runs.stop", "control runs");
        Map<String, Object> r = db.one("SELECT * FROM runs WHERE id = ?", runId);
        if (r == null) throw notFound("Run");
        try { folders.require(by, (String) r.get("bot_path"), "run", "control this agent's runs"); }   // run review X1
        catch (OoaException e) {
            audit.record(by.username(), "run." + (Set.of("stop", "pause", "resume").contains(action) ? action : "control"), "run", runId, Map.of("reason", "no Run right on the agent's folder"), "denied", ip);
            if (!folders.mayView(by, (String) r.get("bot_path"))) throw notFound("Run");   // as the run's page answers: the folder's name stays hidden
            throw e;
        }
        if ("suspended".equals(r.get("status"))) {   // a suspended run (G36) has no runner: stopping it cancels its wait
            if (!action.equals("stop")) throw new OoaException("CR.CONFLICT", "The run is suspended", "Resume it or stop it from the Suspended tab.");
            runWaits.stopSuspended(runId, by.username(), ip);
            return;
        }
        if (!Set.of("queued", "running").contains(String.valueOf(r.get("status")))) {
            if (!Set.of("stop", "pause", "resume").contains(action)) throw new OoaException("CR.BAD_INPUT", "Unknown action " + action);
            throw new OoaException("CR.CONFLICT", "The run has already ended", "Refresh the list: there is nothing left to " + action + ".");
        }
        switch (action) {
            case "stop" -> {
                Map<String, Object> err = Map.of("code", "RUN.CANCELLED", "message", "Stopped by " + by.username() + " before it started");
                if ("queued".equals(r.get("status")) && db.update("UPDATE runs SET status = 'stopped', finished = ?, error = ? WHERE id = ? AND status = 'queued'", now(), JsonLite.write(err), runId) == 1) {
                    // no runner will report this run, so its work item, workflow, test set, chat and callback are told here
                    audit.record(by.username(), "run.stop", "run", runId, null, "ok", ip);
                    afterRunEnded(r, "stopped", Map.of("error", err));
                    return;
                }
                db.update("UPDATE runs SET cancel_requested = TRUE WHERE id = ?", runId);   // running (or a runner took it just now): the runner stops it
            }
            case "pause" -> db.update("UPDATE runs SET pause_requested = TRUE WHERE id = ?", runId);
            case "resume" -> db.update("UPDATE runs SET pause_requested = FALSE WHERE id = ?", runId);
            default -> throw new OoaException("CR.BAD_INPUT", "Unknown action " + action);
        }
        Map<String, Object> dev = db.one("SELECT device_id FROM runs WHERE id = ?", runId);
        if (dev != null && dev.get("device_id") != null) wake((String) dev.get("device_id"), true);
        audit.record(by.username(), "run." + action, "run", runId, null, "ok", ip);
    }

    public List<Map<String, Object>> runs(User by, String filter, int limit) {
        require(by, "runs.view", "view runs");
        List<Object> sp = new ArrayList<>();
        String scope = folders.scopeClause(by, "view", "r.bot_path", sp);   // run review X1: only runs of folders the person may see
        String where = ("active".equals(filter) ? "WHERE r.status IN ('queued', 'running')" : "history".equals(filter) ? "WHERE r.status IN ('success', 'failed', 'stopped')"
                : "suspended".equals(filter) ? "WHERE r.status = 'suspended'" : "WHERE 1 = 1") + " AND " + NOT_RESUMED + (scope == null ? "" : " AND " + scope);
        return db.query("SELECT r.id, r.bot_path, r.version, r.device_id, r.pool_id, d.name AS device_name, d.device_type, r.status, r.requested_by, r.on_behalf_of, r.run_as, r.run_mode, r.source, r.created, r.started, r.finished, r.duration_ms, " +
                "r.error, r.pause_requested, r.cancel_requested, r.steps, r.healed_steps FROM runs r LEFT JOIN devices d ON d.id = r.device_id " + where + " ORDER BY r.created DESC LIMIT " + Math.max(1, Math.min(500, limit)), sp.toArray());
    }

    /**
     * Phase 3.7: a run waiting for a person is a suspended run whose open wait is a Task inbox task. Runs waiting for a
     * time, a work item, another run or a callback go on by themselves, so they are only "suspended".
     */
    static final String WAITING_PERSON = "(r.status = 'suspended' AND EXISTS (SELECT 1 FROM run_waits w WHERE w.run_id = r.id AND w.status = 'waiting' AND w.kind = 'task'))";
    /** Phase 3.7 runner kinds: Serverless from the runner's type; the others from the run's mode (empty: unattended). */
    static final Map<String, String> RUNNER_KINDS = Map.of(
        "serverless", "d.device_type = 'serverless'",
        "attended", "(d.device_type IS NULL OR d.device_type <> 'serverless') AND r.run_mode = 'attended'",
        "headless", "(d.device_type IS NULL OR d.device_type <> 'serverless') AND r.run_mode = 'headless'",
        "unattended", "(d.device_type IS NULL OR d.device_type <> 'serverless') AND (r.run_mode IS NULL OR r.run_mode NOT IN ('attended', 'headless'))");

    /** RU-063: a run that suspended and was then carried on by a new run (its wait has a resumed run). */
    static final String NOT_RESUMED = "NOT EXISTS (SELECT 1 FROM run_waits rw WHERE rw.run_id = r.id AND rw.resumed_run_id IS NOT NULL)";

    /**
     * Runs with filters (filter=active|progress|history|suspended, status, bot, device, user, source, kind, healed, q,
     * from, to: when the run was asked for, or for filter=history when it ended) and paging (offset, limit). Status, bot,
     * device, source and kind take one value or several as a comma
     * list (tables and filters, item 2d). filter=progress is Agent activity's In progress tab: queued and running runs
     * and runs waiting for a person (status value waiting_person, Phase 3.7). Running runs carry their progress: steps
     * finished, total steps and the step running now; suspended runs carry what they wait for (waiting_for: kind, ref),
     * read for the whole page at once.
     */
    /** Run review R8: the columns the run lists sort by on the server ("-" first: descending). */
    static final Map<String, String> RUN_SORT = Map.of("agent", "LOWER(r.bot_path)", "status", "r.status", "runner", "LOWER(COALESCE(d.name, r.device_id, ''))",
            "requested_by", "LOWER(r.requested_by)", "created", "r.created", "started", "r.started", "finished", "r.finished", "duration", "r.duration_ms");

    /** The ORDER BY of a run list: a known column (id breaks ties), else newest first (finished runs by when they ended). */
    static String runOrder(String sort, String filter) {
        String def = "history".equals(filter) ? "r.finished DESC, r.id DESC" : "r.created DESC, r.id DESC";
        if (sort == null || sort.isBlank()) return def;
        boolean desc = sort.startsWith("-");
        String col = RUN_SORT.get(desc ? sort.substring(1) : sort);
        if (col == null) return def;
        // nulls (a run not started yet) come last either way
        return "CASE WHEN " + col + " IS NULL THEN 1 ELSE 0 END, " + col + (desc ? " DESC" : " ASC") + ", r.id" + (desc ? " DESC" : " ASC");
    }

    /**
     * Run review R10: the failed runs a list's filters find (the newest 5,000), grouped by error code (or the first words
     * of the message when there is none): {groups: [{code, message, runs, agents, last, run_ids (up to 500)}], read, more}.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> runFailures(User by, Map<String, String> q) {
        require(by, "runs.view", "view runs");
        Map<String, String> f = new HashMap<>(q);
        f.put("filter", "history");
        f.put("status", "failed");
        List<Object> p = new ArrayList<>();
        String w = runsWhere(by, f, p);
        boolean kinds = !listParam(q.get("kind")).isEmpty();
        String where = (kinds ? " LEFT JOIN devices d ON d.id = r.device_id" : "") + w + " ORDER BY r.finished DESC, r.id DESC LIMIT 5001";
        List<Map<String, Object>> rows = db.query("SELECT r.id, r.bot_path, r.finished, r.error FROM runs r" + where, p.toArray());
        boolean more = rows.size() > 5000;
        if (more) rows = rows.subList(0, 5000);
        Map<String, Map<String, Object>> groups = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            String code = null, message = null;
            try {
                Map<String, Object> e = (Map<String, Object>) JsonLite.parse(String.valueOf(r.get("error")));
                code = e.get("code") == null ? null : String.valueOf(e.get("code"));
                message = e.get("message") == null ? null : String.valueOf(e.get("message"));
            } catch (RuntimeException notJson) { message = r.get("error") == null ? null : String.valueOf(r.get("error")); }
            String key = code != null ? code : message == null ? "(no error recorded)" : message.length() > 80 ? message.substring(0, 80) : message;
            Map<String, Object> g = groups.computeIfAbsent(key, k -> new LinkedHashMap<>(Map.of("key", k, "runs", 0, "run_ids", new ArrayList<String>(), "agents", new TreeSet<String>())));
            if (code != null) g.putIfAbsent("code", code);
            if (message != null) g.putIfAbsent("message", message);
            g.putIfAbsent("last", String.valueOf(r.get("finished")));
            g.put("runs", (Integer) g.get("runs") + 1);
            List<String> ids = (List<String>) g.get("run_ids");
            if (ids.size() < 500) ids.add((String) r.get("id"));
            ((Set<String>) g.get("agents")).add((String) r.get("bot_path"));
        }
        List<Map<String, Object>> out = new ArrayList<>(groups.values());
        for (Map<String, Object> g : out) g.put("agents", new ArrayList<>((Set<String>) g.get("agents")));
        out.sort((a, b) -> Integer.compare((Integer) b.get("runs"), (Integer) a.get("runs")));
        return Map.of("groups", out, "read", rows.size(), "more", more);
    }

    /**
     * Run review R10/X7: where a run came from, for a link: the schedule, trigger or work queue (with its name) and the
     * queue item it worked, when it had one.
     */
    Map<String, Object> runSource(String runId, String source) {
        Map<String, Object> out = new LinkedHashMap<>();
        String s = source == null ? "" : source;
        int colon = s.indexOf(':');
        String kind = colon < 0 ? s : s.substring(0, colon), id = colon < 0 ? null : s.substring(colon + 1);
        if (id != null) {
            Map<String, Object> named = switch (kind) {
                case "schedule" -> db.one("SELECT name FROM schedules WHERE id = ?", id);
                case "trigger", "webhook", "file" -> db.one("SELECT name FROM triggers WHERE id = ?", id);
                case "queue" -> db.one("SELECT name FROM queues WHERE id = ?", id);
                default -> null;
            };
            out.put("kind", kind.equals("webhook") || kind.equals("file") ? "trigger" : kind);
            out.put("id", id);
            if (named != null) out.put("name", named.get("name")); else out.put("gone", true);
        }
        Map<String, Object> item = db.one("SELECT id, queue_id, reference, status FROM queue_items WHERE run_id = ?", runId);
        if (item != null) out.put("queue_item", item);
        return out;
    }

    /** The WHERE of a run list (its filters and the person's folders); params are added to p. Shared by the list and Failures by error. */
    String runsWhere(User by, Map<String, String> q, List<Object> p) {
        List<String> where = new ArrayList<>();
        // RU-063: a run that suspended and was resumed is one run in the list, the latest of its chain; resumed=show lists every part
        if (!"show".equals(q.get("resumed"))) where.add(NOT_RESUMED);
        String scope = folders.scopeClause(by, "view", "r.bot_path", p);   // run review X1: only runs of folders the person may see
        if (scope != null) where.add(scope);
        String filter = q.getOrDefault("filter", "all");
        if ("active".equals(filter)) where.add("r.status IN ('queued', 'running')");
        else if ("progress".equals(filter)) where.add("(r.status IN ('queued', 'running') OR " + WAITING_PERSON + ")");
        else if ("history".equals(filter)) where.add("r.status IN ('success', 'failed', 'stopped')");
        else if ("suspended".equals(filter)) where.add("r.status = 'suspended'");
        List<String> statuses = listParam(q.get("status")).stream().filter(Set.of("queued", "running", "success", "failed", "stopped", "suspended", "waiting_person")::contains).toList();
        if (!statuses.isEmpty()) {
            List<String> plain = statuses.stream().filter(s -> !s.equals("waiting_person")).toList(), any = new ArrayList<>();
            if (!plain.isEmpty()) any.add(sqlIn("r.status", plain, p));
            if (statuses.contains("waiting_person")) any.add(WAITING_PERSON);
            where.add("(" + String.join(" OR ", any) + ")");
        }
        List<String> kinds = listParam(q.get("kind")).stream().filter(RUNNER_KINDS::containsKey).toList();
        if (!kinds.isEmpty()) where.add("(" + String.join(" OR ", kinds.stream().map(k -> "(" + RUNNER_KINDS.get(k) + ")").toList()) + ")");
        if ("1".equals(q.get("healed")) || "true".equals(q.get("healed"))) where.add("r.healed_steps > 0");
        for (String[] f : new String[][] {{"bot", "r.bot_path"}, {"device", "r.device_id"}}) {
            List<String> v = listParam(q.get(f[0]));
            if (!v.isEmpty()) where.add(sqlIn(f[1], v, p));
        }
        String user = q.get("user");
        if (user != null && !user.isBlank()) { where.add("r.requested_by = ?"); p.add(user); }
        List<String> sources = listParam(q.get("source"));
        if (!sources.isEmpty()) {
            List<String> any = new ArrayList<>();
            for (String source : sources) { any.add("r.source = ? OR r.source LIKE ?"); p.add(source); p.add(source + ":%"); }
            where.add("(" + String.join(" OR ", any) + ")");
        }
        String text = q.get("q");
        if (text != null && !text.isBlank()) {
            String like = Platform.likeAny(text);
            where.add("(LOWER(r.bot_path) LIKE ? ESCAPE '!' OR LOWER(r.id) LIKE ? ESCAPE '!' OR LOWER(COALESCE(r.error, '')) LIKE ? ESCAPE '!' OR LOWER(r.requested_by) LIKE ? ESCAPE '!')");
            p.add(like); p.add(like); p.add(like); p.add(like);
        }
        Instant from = instant(q.get("from"), false), to = instant(q.get("to"), true);
        // Phase 3.6 (P3): runs that ended are counted by when they ended, as the Home figures count them; the others by when
        // they were asked for
        String at = "history".equals(filter) ? "r.finished" : "r.created";
        if (from != null) { where.add(at + " >= ?"); p.add(from); }
        if (to != null) { where.add(at + " < ?"); p.add(to); }
        String w = where.isEmpty() ? "" : " WHERE " + String.join(" AND ", where);
        return w;
    }

    /** Run review R7: each person's Agent activity figures, kept a few seconds so open pages share one count. */
    private final Map<String, Map.Entry<Instant, Map<String, Object>>> runSummaries = new java.util.concurrent.ConcurrentHashMap<>();
    static final Duration RUN_SUMMARY_KEPT = Duration.ofSeconds(10);

    /**
     * Run review R7: the figures on top of Agent activity in one call (they were nine): running and queued now, waiting
     * for a person, the last 24 hours by result, completed in 90 days, suspended runs and the next scheduled run. Counted
     * with grouped queries over the runs the person may see, and kept for RUN_SUMMARY_KEPT.
     */
    /**
     * Run review R7b: a short token that changes when a run the person may see is added, starts, ends, moves a step or
     * starts or stops waiting for a person. An open Agent activity page asks for it every few seconds (one small
     * query) and reads its list again only when it changed, instead of reading the whole list on a fixed timer.
     */
    public Map<String, Object> runChanges(User by) {
        require(by, "runs.view", "view runs");
        List<Object> p = new ArrayList<>();
        p.add(now().minus(Duration.ofDays(1)));
        String scope = folders.scopeClause(by, "view", "bot_path", p);
        Map<String, Object> r = db.one("SELECT COUNT(*) AS n, MAX(created) AS c, MAX(started) AS s, MAX(finished) AS f, SUM(COALESCE(progress_done, 0)) AS d, "
                + "SUM(COALESCE(progress_seq, 0)) AS q FROM runs WHERE (status IN ('queued', 'running') OR finished > ?)" + (scope == null ? "" : " AND " + scope), p.toArray());
        long waits = count("SELECT COUNT(*) AS n FROM run_waits WHERE status = 'waiting'");
        String token = Integer.toHexString((r.get("n") + "|" + r.get("c") + "|" + r.get("s") + "|" + r.get("f") + "|" + r.get("d") + "|" + r.get("q") + "|" + waits).hashCode());
        return Map.of("token", token);
    }

    public Map<String, Object> runSummary(User by) {
        require(by, "runs.view", "view runs");
        var kept = runSummaries.get(by.username());
        if (kept != null && kept.getKey().isAfter(now())) return kept.getValue();
        List<Object> p = new ArrayList<>();
        String scope = folders.scopeClause(by, "view", "r.bot_path", p);
        String where = " WHERE " + NOT_RESUMED + (scope == null ? "" : " AND " + scope);
        Map<String, Object> out = new LinkedHashMap<>(Map.of("running", 0L, "queued", 0L, "failed", 0L, "succeeded", 0L, "ended", 0L));
        for (Map<String, Object> r : db.query("SELECT r.status, COUNT(*) AS n FROM runs r" + where + " AND r.status IN ('queued', 'running') GROUP BY r.status", p.toArray()))
            out.put((String) r.get("status"), ((Number) r.get("n")).longValue());
        List<Object> day = new ArrayList<>(p); day.add(now().minus(Duration.ofDays(1)));
        long ended = 0;
        for (Map<String, Object> r : db.query("SELECT r.status, COUNT(*) AS n FROM runs r" + where + " AND r.status IN ('success', 'failed', 'stopped') AND r.finished >= ? GROUP BY r.status", day.toArray())) {
            long n = ((Number) r.get("n")).longValue();
            ended += n;
            if ("success".equals(r.get("status"))) out.put("succeeded", n); else if ("failed".equals(r.get("status"))) out.put("failed", n);
        }
        out.put("ended", ended);
        List<Object> ninety = new ArrayList<>(p); ninety.add(now().minus(Duration.ofDays(90)));
        out.put("completed", count("SELECT COUNT(*) AS n FROM runs r" + where + " AND r.status IN ('success', 'failed', 'stopped') AND r.finished >= ?", ninety.toArray()));
        out.put("waiting_person", count("SELECT COUNT(*) AS n FROM runs r" + where + " AND " + WAITING_PERSON, p.toArray()));
        List<Object> wp = new ArrayList<>();
        String wscope = folders.scopeClause(by, "view", "w.bot_path", wp);
        out.put("suspended", count("SELECT COUNT(*) AS n FROM run_waits w WHERE w.status = 'waiting' AND w.step_id IS NOT NULL" + (wscope == null ? "" : " AND " + wscope), wp.toArray()));
        if (can(by, "schedules.view")) {
            List<Map<String, Object>> on = schedules(by).stream().filter(s -> Boolean.TRUE.equals(s.get("enabled"))).toList();
            out.put("schedules_on", on.size());
            on.stream().filter(s -> s.get("next_run") != null).min(Comparator.comparing(s -> String.valueOf(s.get("next_run"))))
                    .ifPresent(s -> out.put("next", Map.of("id", s.get("id"), "name", s.get("name"), "bot_path", s.get("bot_path"), "next_run", String.valueOf(s.get("next_run")))));
        }
        runSummaries.put(by.username(), Map.entry(now().plus(RUN_SUMMARY_KEPT), out));
        if (runSummaries.size() > 1000) runSummaries.entrySet().removeIf(e -> e.getValue().getKey().isBefore(now()));
        return out;
    }

    public Map<String, Object> runsPage(User by, Map<String, String> q) {
        require(by, "runs.view", "view runs");
        List<Object> p = new ArrayList<>();
        String w = runsWhere(by, q, p);
        String filter = q.getOrDefault("filter", "all");
        List<String> kinds = listParam(q.get("kind")).stream().filter(RUNNER_KINDS::containsKey).toList();
        int limit = Math.max(1, Math.min(500, intOr(q.get("limit"), 100))), offset = Math.max(0, intOr(q.get("offset"), 0));
        long total = count("SELECT COUNT(*) AS n FROM runs r" + (kinds.isEmpty() ? "" : " LEFT JOIN devices d ON d.id = r.device_id") + w, p.toArray());
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT r.id, r.bot_path, r.version, r.device_id, r.pool_id, d.name AS device_name, d.device_type, r.status, r.requested_by, r.on_behalf_of, r.run_as, r.run_mode, r.source, r.created, r.started, r.finished, " +
                "r.duration_ms, r.error, r.pause_requested, r.cancel_requested, r.steps, r.healed_steps FROM runs r LEFT JOIN devices d ON d.id = r.device_id" + w +
                " ORDER BY " + runOrder(q.get("sort"), filter) + " LIMIT " + limit + " OFFSET " + offset, p.toArray())) {
            Map<String, Object> m = new LinkedHashMap<>(r);
            if ("running".equals(r.get("status"))) m.put("progress", progress((String) r.get("id")));
            out.add(m);
        }
        // RU-063: a run that carries on a suspended one names the run it came from and the first run of the chain
        List<String> ids = out.stream().map(r -> (String) r.get("id")).toList();
        if (!ids.isEmpty()) {
            Map<String, Map<String, Object>> byId = new HashMap<>();
            for (Map<String, Object> r : out) byId.put((String) r.get("id"), r);
            for (Map<String, Object> w2 : resumedFrom(ids)) {
                Map<String, Object> r = byId.get((String) w2.get("resumed_run_id"));
                if (r == null) continue;
                r.put("resumed_from", w2.get("run_id"));
                r.put("first_run", runWaits.rootRun((String) r.get("id")));
            }
        }
        // what the page's suspended runs wait for, in one query (Phase 3.7); a callback's own id says nothing to people
        List<String> suspended = out.stream().filter(r -> "suspended".equals(r.get("status"))).map(r -> (String) r.get("id")).toList();
        if (!suspended.isEmpty()) {
            Map<String, Map<String, Object>> waits = waitingFor(suspended);
            for (Map<String, Object> r : out) if (waits.containsKey(r.get("id"))) r.put("waiting_for", waits.get(r.get("id")));
        }
        return Map.of("runs", out, "total", total, "offset", offset, "limit", limit);
    }

    /** Which runs these runs carried on from (RU-063), in one query: rows of run_id and resumed_run_id. */
    private List<Map<String, Object>> resumedFrom(List<String> runIds) {
        List<Object> rp = new ArrayList<>();
        String where = sqlIn("resumed_run_id", runIds, rp);   // resumed_run_id IN (?,?,...): placeholders only
        return db.query("SELECT run_id, resumed_run_id FROM run_waits WHERE " + where, rp.toArray());
    }

    /** What each of these suspended runs waits for (kind and ref), in one query; a callback's own id is left out. */
    private Map<String, Map<String, Object>> waitingFor(List<String> runIds) {
        List<Object> wp = new ArrayList<>();
        String where = sqlIn("run_id", runIds, wp);   // run_id IN (?,?,...): placeholders only
        Map<String, Map<String, Object>> waits = new HashMap<>();
        for (Map<String, Object> w : db.query("SELECT run_id, kind, ref FROM run_waits WHERE status = 'waiting' AND step_id IS NOT NULL AND " + where, wp.toArray())) {
            Map<String, Object> wf = new LinkedHashMap<>();
            wf.put("kind", w.get("kind"));
            wf.put("ref", "callback".equals(w.get("kind")) ? null : w.get("ref"));
            waits.put((String) w.get("run_id"), wf);
        }
        return waits;
    }

    public static int intOr(String v, int dflt) { try { return v == null ? dflt : Integer.parseInt(v.trim()); } catch (NumberFormatException e) { return dflt; } }

    /** An ISO time (2026-11-02T09:00:00Z) from a request, or null when none is given; anything else is refused. */
    static Instant instantOr(Object v) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        try { return Instant.parse(String.valueOf(v).trim()); }
        catch (java.time.format.DateTimeParseException e) { throw new OoaException("CR.BAD_INPUT", "Not a time: " + v, "Use an ISO time such as 2026-11-02T09:00:00Z."); }
    }

    /** An instant, or a date (YYYY-MM-DD, UTC); for an end date the day is included. */
    static Instant instant(String v, boolean endOfDay) {
        if (v == null || v.isBlank()) return null;
        try { return Instant.parse(v.trim()); } catch (RuntimeException ignored) { }
        try { LocalDate d = LocalDate.parse(v.trim()); return (endOfDay ? d.plusDays(1) : d).atStartOfDay(ZoneOffset.UTC).toInstant(); }
        catch (RuntimeException e) { throw new OoaException("CR.BAD_INPUT", "Not a date: " + v, "Use YYYY-MM-DD."); }
    }

    /**
     * Run review R7b: the step progress of a running run kept on the run as its events arrive, so the run list reads
     * one row instead of every event: the steps of the top-level run (from run.started), the steps finished, and the
     * step started last (by event number, so a batch sent again or out of order does not move it back).
     */
    @SuppressWarnings("unchecked")
    void keepProgress(String runId, List<Object> fresh) {
        if (fresh.isEmpty()) return;
        Map<String, Object> now = db.one("SELECT progress_done FROM runs WHERE id = ?", runId);
        if (now == null) return;
        if (now.get("progress_done") == null) {   // the first batch kept (or a run started before the upgrade): count every event once
            Map<String, Object> p = progressFromEvents(runId);
            long last = fresh.stream().mapToLong(o -> ((Map<?, ?>) o).get("seq") instanceof Number n ? n.longValue() : -1).max().orElse(-1);
            db.update("UPDATE runs SET progress_total = ?, progress_done = ?, progress_step = ?, progress_action = ?, progress_seq = ? WHERE id = ?",
                    p.get("total"), p.get("finished"), clip((String) p.get("step_id")), clip((String) p.get("action")), last, runId);
            return;
        }
        Integer total = null;
        int done = 0;
        long stepSeq = -1;
        String step = null, action = null;
        for (Object o : fresh) {
            Map<String, Object> e = (Map<String, Object>) o;
            if (e.get("runId") != null && !runId.equals(e.get("runId"))) continue;
            Map<String, Object> d = e.get("data") instanceof Map ? (Map<String, Object>) e.get("data") : Map.of();
            String type = String.valueOf(e.get("type"));
            long seq = e.get("seq") instanceof Number n ? n.longValue() : -1;
            if (type.equals("run.started") && d.get("totalSteps") instanceof Number n && (!(d.get("depth") instanceof Number dp) || dp.intValue() == 0)) total = n.intValue();
            else if (type.equals("step.started") && seq > stepSeq) { stepSeq = seq; step = (String) e.get("stepId"); action = String.valueOf(d.get("action")); }
            else if (type.equals("step.finished")) done++;
        }
        if (total != null) db.update("UPDATE runs SET progress_total = ? WHERE id = ? AND (progress_total IS NULL OR progress_total = 0)", total, runId);
        if (done > 0 || total != null) db.update("UPDATE runs SET progress_done = COALESCE(progress_done, 0) + ? WHERE id = ?", done, runId);
        if (step != null) db.update("UPDATE runs SET progress_step = ?, progress_action = ?, progress_seq = ? WHERE id = ? AND (progress_seq IS NULL OR progress_seq < ?)",
                clip(step), clip(action), stepSeq, runId, stepSeq);
    }

    Map<String, Object> progress(String runId) {
        // run review R7b: kept on the run when its events came in after the upgrade; older runs are worked out from the events
        Map<String, Object> kept = db.one("SELECT progress_total, progress_done, progress_step, progress_action FROM runs WHERE id = ?", runId);
        if (kept != null && kept.get("progress_done") != null) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("total", kept.get("progress_total") == null ? 0 : ((Number) kept.get("progress_total")).intValue());
            m.put("finished", ((Number) kept.get("progress_done")).intValue());
            m.put("step_id", kept.get("progress_step"));
            m.put("action", kept.get("progress_action"));
            return m;
        }
        return progressFromEvents(runId);
    }

    private static String clip(String v) { return v == null || v.length() <= 200 ? v : v.substring(0, 200); }

    /**
     * Steps finished, total steps (top-level bot) and the step running now, from the run's live events. Only the agent's
     * own steps count: child agents and AI agent tool runs (events with another run id, Phase 4 G-b) are its steps' work.
     */
    @SuppressWarnings("unchecked")
    Map<String, Object> progressFromEvents(String runId) {
        int total = 0, finished = 0;
        String stepId = null, action = null;
        for (Map<String, Object> row : db.query("SELECT event FROM run_events WHERE run_id = ? ORDER BY seq", runId)) {
            Map<String, Object> e;
            try { e = (Map<String, Object>) JsonLite.parse((String) row.get("event")); } catch (RuntimeException bad) { continue; }
            if (e.get("runId") != null && !runId.equals(e.get("runId"))) continue;
            Map<String, Object> d = e.get("data") instanceof Map ? (Map<String, Object>) e.get("data") : Map.of();
            String type = String.valueOf(e.get("type"));
            if (type.equals("run.started") && total == 0 && d.get("totalSteps") instanceof Number n && (!(d.get("depth") instanceof Number dp) || dp.intValue() == 0)) total = n.intValue();
            else if (type.equals("step.started")) { stepId = (String) e.get("stepId"); action = String.valueOf(d.get("action")); }
            else if (type.equals("step.finished")) finished++;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("total", total);
        m.put("finished", finished);
        m.put("step_id", stepId);
        m.put("action", action);
        return m;
    }

    /** Marker of a private input in runs.inputs (Phase 2.12): {"$private": ciphertext}, bound to the agent and the input. */
    static final String PRIVATE_INPUT = "$private";

    /** A private input as runs.inputs keeps it: encrypted; one already kept so (Run again, a resumed run) stays as it is. */
    Map<String, Object> privateInput(String path, String name, Object value) {
        String bound = "run-input:" + path + ":" + name;
        if (value instanceof Map<?, ?> m && m.size() == 1 && m.get(PRIVATE_INPUT) instanceof String ct) {
            try { vault.decrypt(ct, bound); } catch (RuntimeException ex) {
                throw new OoaException("CR.BAD_INPUT", "Input '" + name + "' is private and its kept value cannot be read", "Give the value again.");
            }
            return Map.of(PRIVATE_INPUT, ct);
        }
        return Map.of(PRIVATE_INPUT, vault.encrypt(JsonLite.write(value), bound));
    }

    /** The inputs a runner gets: private inputs decrypted (Phase 2.12). */
    @SuppressWarnings("unchecked")
    Map<String, Object> inputsForJob(String path, String stored) {
        Object parsed = stored == null ? null : JsonLite.parse(stored);
        Map<String, Object> in = parsed instanceof Map<?, ?> m ? new LinkedHashMap<>((Map<String, Object>) m) : new LinkedHashMap<>();
        for (var e : in.entrySet())
            if (e.getValue() instanceof Map<?, ?> m && m.size() == 1 && m.get(PRIVATE_INPUT) instanceof String ct)
                try { e.setValue(JsonLite.parse(vault.decrypt(ct, "run-input:" + path + ":" + e.getKey()))); }
                catch (RuntimeException ex) { throw new OoaException("CR.BAD_INPUT", "Private input '" + e.getKey() + "' cannot be read", "Start the run again and give the value."); }
        return in;
    }

    /** The inputs as people see them (run details): private inputs as ****. */
    @SuppressWarnings("unchecked")
    static String inputsShown(String stored) {
        if (stored == null || !stored.contains(PRIVATE_INPUT)) return stored;
        Object parsed = JsonLite.parse(stored);
        if (!(parsed instanceof Map<?, ?> m)) return stored;
        Map<String, Object> in = new LinkedHashMap<>((Map<String, Object>) m);
        in.replaceAll((k, v) -> v instanceof Map<?, ?> pm && pm.size() == 1 && pm.containsKey(PRIVATE_INPUT) ? com.oneofficeautomation.sdk.SecureString.MASK : v);
        return JsonLite.write(in);
    }

    /** Runs the bot again on the same device with the same inputs (the current production version). */
    @SuppressWarnings("unchecked")
    public Map<String, Object> rerun(User by, String runId, String ip) {
        Map<String, Object> r = db.one("SELECT bot_path, device_id, pool_id, inputs, run_as, run_mode, priority, callback_url, run_window FROM runs WHERE id = ?", runId);
        if (r == null || !folders.mayView(by, (String) r.get("bot_path"))) throw notFound("Run");
        Map<String, Object> inputs = r.get("inputs") == null ? Map.of() : (Map<String, Object>) JsonLite.parse((String) r.get("inputs"));
        // run review R3: the run is started again as it was (run-as, mode, priority, callback, window), on its pool when it had one
        String pool = (String) r.get("pool_id");
        boolean poolExists = pool != null && db.one("SELECT id FROM device_pools WHERE id = ?", pool) != null;
        return startRun(by.username(), by.role(), (String) r.get("bot_path"), poolExists ? null : (String) r.get("device_id"), poolExists ? pool : null, inputs, "rerun", ip,
                r.get("priority") instanceof Number n ? n.intValue() : 0, (String) r.get("callback_url"), (String) r.get("run_as"), (String) r.get("run_mode"), (Object) r.get("run_window"));
    }

    /** Command names for the console's run log, e.g. "ooa.excel/open" -> "Open workbook". */
    @SuppressWarnings("unchecked")
    public Map<String, Object> actionNames() {
        Map<String, Object> names = new TreeMap<>();
        for (Map<String, Object> m : registry.allManifests())
            for (Object a : (List<Object>) m.getOrDefault("actions", List.of())) {
                Map<String, Object> am = (Map<String, Object>) a;
                names.put(m.get("id") + "/" + am.get("id"), am.get("name"));
            }
        return names;
    }

    /** Events of a run read at a time (run review R2: the run view reads every page). */
    static final int RUN_EVENTS_PAGE = 2000;

    public Map<String, Object> run(User by, String runId, long afterSeq) {
        require(by, "runs.view", "view runs");
        Map<String, Object> r = db.one("SELECT r.*, d.name AS device_name FROM runs r LEFT JOIN devices d ON d.id = r.device_id WHERE r.id = ?", runId);
        if (r == null || !folders.mayView(by, (String) r.get("bot_path"))) throw notFound("Run");   // run review X1
        List<Object> events = new ArrayList<>();
        List<Map<String, Object>> page = db.query("SELECT seq, event FROM run_events WHERE run_id = ? AND seq > ? ORDER BY seq LIMIT " + RUN_EVENTS_PAGE, runId, afterSeq);
        for (Map<String, Object> e : page) {
            // Phase 4 G-b: an event that cannot be read (one cut by an older release) is left out, not the whole run view
            try { events.add(JsonLite.parse((String) e.get("event"))); } catch (RuntimeException unreadable) { /* skipped */ }
        }
        Map<String, Object> out = new LinkedHashMap<>(r);
        // run review R2: a long run's events come a page at a time; more says another page waits, events_total how many there are
        out.put("more", page.size() == RUN_EVENTS_PAGE);
        if (!page.isEmpty()) out.put("last_seq", page.get(page.size() - 1).get("seq"));
        if (afterSeq == 0) out.put("events_total", count("SELECT COUNT(*) AS n FROM run_events WHERE run_id = ?", runId));
        out.put("inputs", inputsShown((String) r.get("inputs")));
        if (afterSeq == 0) out.put("source_link", runSource(runId, (String) r.get("source")));   // run review R10/X7
        out.put("events", events);
        out.putAll(runWaits.chain(runId));   // suspended and resumed runs (G36): what it waits for, the runs before and after
        return out;
    }

    /**
     * The console's change feed (live updates): returns as soon as something people see changes, or after wait seconds.
     * The token joins the newest audit entry (changes made on any node, through the shared database) with this node's
     * own write count (run progress, queue items); a token from before differs from the current one when anything
     * changed. The console redraws the open page when changed is true.
     */
    public Map<String, Object> changes(User by, String since, int waitSeconds) {
        long deadline = System.currentTimeMillis() + Math.max(0, Math.min(25, waitSeconds)) * 1000L;
        while (true) {
            long local = db.changeCount();
            Map<String, Object> a = db.one("SELECT MAX(seq) AS s FROM audit");
            String token = (a == null || a.get("s") == null ? "0" : String.valueOf(a.get("s"))) + "." + local;
            long left = deadline - System.currentTimeMillis();
            if (since == null || since.isBlank() || !token.equals(since) || left <= 0) return Map.of("token", token, "changed", since != null && !since.isBlank() && !token.equals(since));
            try { db.awaitChange(local, Math.min(left, 2000)); }   // a write here wakes it at once; changes on other nodes within 2 seconds
            catch (InterruptedException e) { Thread.currentThread().interrupt(); return Map.of("token", token, "changed", false); }
        }
    }

    /**
     * Ends a run its runner will never report: failed with AGENT.LOST, followed by all that follows any failed run (its
     * work item, failure mail, callback, workflow). Does nothing when the run has ended meanwhile.
     */
    void loseRun(String runId, Instant ended, String why, String fix) {
        Map<String, Object> error = Map.of("code", "AGENT.LOST", "message", why, "suggestedFix", fix);
        if (db.update("UPDATE runs SET status = 'failed', finished = ?, error = ? WHERE id = ? AND status = 'running'", ended, JsonLite.write(error), runId) == 0) return;
        audit.record("system", "run.lost", "run", runId, null, "failed", null);
        try { locks.releaseForRun(runId, "its runner was lost"); } catch (RuntimeException ignored) { /* the server clock tries again */ }
        try { runWaits.onRunEnd(runId, "failed"); } catch (RuntimeException ignored) { /* a wait left open runs out by itself */ }
        afterRunEnded(db.one("SELECT * FROM runs WHERE id = ?", runId), "failed", Map.of("status", "failed", "error", error));
    }

    /**
     * What the runner says it runs, against what One CommandCenter thinks. A run from before the runner was started (it
     * crashed or the computer restarted) is lost; a run given up here while the line was cut is stopped on the runner, as
     * its work item may be with another runner already. Returns the runs to stop. Older runners send no up_seconds.
     */
    private List<Object> matchRuns(String deviceId, Map<String, Object> info) {
        if (!(info.get("up_seconds") instanceof Number up) || !(info.get("running") instanceof List<?> running)) return List.of();
        Instant before = now().minusSeconds(up.longValue() + 2);
        for (Map<String, Object> r : db.query("SELECT id FROM runs WHERE device_id = ? AND status = 'running' AND started < ?", deviceId, before))
            if (!running.contains(r.get("id")))
                loseRun((String) r.get("id"), now(), "The runner was started again while the agent was running", "Look in the runner's log for why it stopped (Run > Runners), then run the agent again.");
        List<Object> stop = new ArrayList<>();
        for (Object id : running) {
            Map<String, Object> r = db.one("SELECT status FROM runs WHERE id = ? AND device_id = ?", String.valueOf(id), deviceId);
            if (r != null && !"running".equals(r.get("status"))) stop.add(id);
        }
        return stop;
    }

    /** Fails running jobs whose device stopped reporting (2 minutes), and marks schedules due. Called by the server clock. */
    public void reap() {
        try { platform.purgeIfDue(); } catch (RuntimeException ignored) { /* retention never stops the clock */ }
        Instant cutoff = now().minus(Duration.ofMinutes(2));
        for (Map<String, Object> r : db.query("SELECT r.id, r.started, d.last_seen FROM runs r JOIN devices d ON d.id = r.device_id WHERE r.status = 'running' AND (d.last_seen IS NULL OR d.last_seen < ?)", cutoff)) {
            // the run ended when its runner went quiet, not when this clock noticed (a computer asleep overnight is not a busy night)
            Instant ended = now();
            if (r.get("last_seen") != null) {
                Instant seen = Instant.parse(String.valueOf(r.get("last_seen")));
                Instant began = r.get("started") == null ? seen : Instant.parse(String.valueOf(r.get("started")));
                ended = seen.isBefore(began) ? began : seen;
            }
            loseRun((String) r.get("id"), ended, "The runner stopped reporting while the agent was running", "Check the runner is on and the OneRunner is running.");
        }
        platform.disableInactiveUsers();
        try { expireTemporaryRunners(); } catch (RuntimeException ignored) { /* retried at the next tick */ }
        try { abandonStaleItems(); } catch (RuntimeException ignored) { /* retried at the next tick */ }
        try { locks.sweep(); } catch (RuntimeException ignored) { /* retried at the next tick */ }
        try { events.checkRunners(); } catch (RuntimeException ignored) { /* retried at the next tick */ }
        try { audit.checkpointIfDue(); } catch (RuntimeException ignored) { /* retried at the next tick */ }
        try { vaultAdmin.care.tickIfDue(); } catch (RuntimeException ignored) { /* manage review V6/V8: retried at the next tick */ }
        try { backups.tickIfDue(); } catch (RuntimeException ignored) { /* retried at the next tick */ }
        try { licensing.mailIfDue(); } catch (RuntimeException ignored) { /* retried at the next tick */ }
        // monitor review X1: runs that ended without finish() (lost runners, stopped before starting, ...) join the figures
        try { if (!figures.rollup.catchUp(com.oneofficeautomation.controlroom.module.figures.RunRollup.STEP)) figures.rollup.catchUpInBackground(); } catch (RuntimeException ignored) { /* retried at the next tick */ }
    }

    // ===================== schedules =====================


    /** A schedule row as the API shows it: the timing_rule column (RULE is reserved in SQL Server) is the schedule's rule. */
    static Map<String, Object> scheduleRow(Map<String, Object> r) {
        if (r != null && r.containsKey("timing_rule")) { r = new LinkedHashMap<>(r); r.put("rule", r.remove("timing_rule")); }
        return r;
    }

    static List<Map<String, Object>> scheduleRows(List<Map<String, Object>> rows) {
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) out.add(scheduleRow(r));
        return out;
    }

    /**
     * The schedule's next time after {@code after}. Monthly and cron schedules follow their rule (ScheduleRules); a cron
     * rule whose years have all passed has no next time (null), so the schedule stays enabled but does not run again.
     */
    static Instant nextRun(Map<String, Object> s, Instant after) {
        ZoneId zone = ZoneId.of(String.valueOf(s.getOrDefault("time_zone", "UTC")));
        // run review S9: run once at a time; otherwise not before the first day and, for "every", inside the daily window
        if ("once".equals(String.valueOf(s.get("kind")))) {
            Instant at = Instant.parse(String.valueOf(s.get("rule")));
            return at.isAfter(after) ? at : null;
        }
        LocalDate first = day(s.get("starts_on"));
        Instant from = after;
        if (first != null && from.isBefore(first.atStartOfDay(zone).toInstant())) from = first.atStartOfDay(zone).toInstant().minusMillis(1);
        return bounded(s, regularNext(s, from));
    }

    static LocalDate day(Object v) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        try { return LocalDate.parse(String.valueOf(v).substring(0, 10)); } catch (RuntimeException e) { return null; }
    }

    /**
     * Run review S9: a time moved into the schedule's daily window (from-to, local time; a window past midnight such as
     * 22:00-06:00 works), and none after its last day. Applied to every next time, "every N minutes" included.
     */
    static Instant bounded(Map<String, Object> s, Instant n) {
        if (n == null) return null;
        ZoneId zone = ZoneId.of(String.valueOf(s.getOrDefault("time_zone", "UTC")));
        String wf = s.get("window_from") == null ? null : String.valueOf(s.get("window_from")), wt = s.get("window_to") == null ? null : String.valueOf(s.get("window_to"));
        if (wf != null && wt != null && !wf.isBlank() && !wt.isBlank() && !wf.equals(wt)) {
            LocalTime a = LocalTime.parse(wf), b = LocalTime.parse(wt);
            ZonedDateTime z = n.atZone(zone);
            LocalTime t = z.toLocalTime();
            boolean inside = a.isBefore(b) ? !t.isBefore(a) && t.isBefore(b) : !t.isBefore(a) || t.isBefore(b);
            if (!inside) {
                ZonedDateTime start = z.with(a).withSecond(0).withNano(0);
                if (!start.isAfter(z)) start = start.plusDays(1);
                n = start.toInstant();
            }
        }
        LocalDate last = day(s.get("ends_on"));
        if (last != null && !n.isBefore(last.plusDays(1).atStartOfDay(zone).toInstant())) return null;
        return n;
    }

    /** The next time by the schedule's timing alone (every, daily, weekly, monthly, cron). */
    static Instant regularNext(Map<String, Object> s, Instant after) {
        ZoneId zone = ZoneId.of(String.valueOf(s.getOrDefault("time_zone", "UTC")));
        String kind = String.valueOf(s.get("kind"));
        if (kind.equals("every")) return after.plus(Duration.ofMinutes(((Number) s.get("every_minutes")).longValue()));
        if (kind.equals("monthly") || kind.equals("cron"))
            return ScheduleRules.next(ScheduleRules.of(kind, (String) s.get("rule"), String.valueOf(s.get("at_time")), java.time.YearMonth.from(after.atZone(zone))), after, zone);
        LocalTime at = LocalTime.parse(String.valueOf(s.get("at_time")));
        Set<DayOfWeek> days = new HashSet<>();
        if (kind.equals("weekly")) for (String d : String.valueOf(s.get("days")).split(",")) days.add(DayOfWeek.valueOf(switch (d.trim().toUpperCase(Locale.ROOT)) {
            case "MON" -> "MONDAY"; case "TUE" -> "TUESDAY"; case "WED" -> "WEDNESDAY"; case "THU" -> "THURSDAY"; case "FRI" -> "FRIDAY"; case "SAT" -> "SATURDAY"; default -> "SUNDAY"; }));
        ZonedDateTime t = after.atZone(zone).with(at).withSecond(0).withNano(0);
        for (int i = 0; i < 15; i++) {
            if (t.toInstant().isAfter(after) && (days.isEmpty() || days.contains(t.getDayOfWeek()))) return t.toInstant();
            t = t.plusDays(1).with(at);
        }
        throw new OoaException("CR.BAD_SCHEDULE", "No next run could be computed", "Correct the schedule in Run > Start agents > Schedules and save it again.");
    }

    static final Set<String> SCHEDULE_KINDS = Set.of("every", "daily", "weekly", "monthly", "cron", "once");

    /**
     * Checks a schedule's timing (kind, every_minutes, at_time, days, rule, time_zone) and returns it ready to store: the
     * time zone filled in, a monthly rule written the stored way (with its start month when it repeats every N months),
     * a cron expression with its spaces tidied. Refuses a rule that never runs again.
     */
    Map<String, Object> scheduleTiming(Map<String, Object> s) {
        String kind = String.valueOf(s.get("kind"));
        if (!SCHEDULE_KINDS.contains(kind)) throw new OoaException("CR.BAD_SCHEDULE", "kind must be once, every, daily, weekly, monthly or cron", "Set the kind to once, every, daily, weekly, monthly or cron.");
        if (kind.equals("once")) {   // run review S9: one run at a time (run_at, an ISO time)
            Instant at;
            try { at = Instant.parse(String.valueOf(s.get("run_at"))); } catch (RuntimeException e) { throw new OoaException("CR.BAD_SCHEDULE", "run_at must be a time such as 2027-01-15T09:00:00Z", "Choose the date and time to run it."); }
            if (!at.isAfter(now())) throw new OoaException("CR.BAD_SCHEDULE", "The time to run it has passed", "Choose a time in the future.");
            String tzOnce = s.get("time_zone") instanceof String z && !z.isBlank() ? z.trim() : defaultTimeZone();
            Map<String, Object> once = new HashMap<>(Map.of("kind", kind, "time_zone", tzOnce, "rule", at.toString()));
            return once;
        }
        if (kind.equals("every") && (!(s.get("every_minutes") instanceof Number n) || n.intValue() < 1)) throw new OoaException("CR.BAD_SCHEDULE", "every_minutes must be at least 1", "Set every_minutes to 1 or more.");
        if (!kind.equals("every") && !kind.equals("cron") && !String.valueOf(s.get("at_time")).matches("^([01]\\d|2[0-3]):[0-5]\\d$")) throw new OoaException("CR.BAD_SCHEDULE", "at_time must look like 08:30", "Write the time as hours and minutes, for example 08:30.");
        if (kind.equals("weekly") && !String.valueOf(s.get("days")).matches("^(MON|TUE|WED|THU|FRI|SAT|SUN)(,(MON|TUE|WED|THU|FRI|SAT|SUN))*$"))
            throw new OoaException("CR.BAD_SCHEDULE", "days must be like MON,WED,FRI", "Write the days as three-letter names separated by commas, for example MON,WED,FRI.");
        String tz = s.get("time_zone") instanceof String z && !z.isBlank() ? z.trim() : defaultTimeZone();
        ZoneId zone;
        try { zone = ZoneId.of(tz); } catch (DateTimeException e) { throw new OoaException("CR.BAD_SCHEDULE", "Unknown time zone " + tz, "Example: Asia/Kolkata, Europe/London, UTC"); }
        Map<String, Object> t = new HashMap<>();
        t.put("kind", kind);
        t.put("time_zone", tz);
        if (kind.equals("every")) t.put("every_minutes", ((Number) s.get("every_minutes")).intValue());
        if (!kind.equals("every") && !kind.equals("cron")) t.put("at_time", s.get("at_time"));
        if (kind.equals("weekly")) t.put("days", s.get("days"));
        String rule = s.get("rule") == null ? null : String.valueOf(s.get("rule"));
        if (kind.equals("monthly")) t.put("rule", ScheduleRules.monthly(rule, LocalTime.parse(String.valueOf(s.get("at_time"))), java.time.YearMonth.from(now().atZone(zone))).text());
        if (kind.equals("cron")) t.put("rule", ScheduleRules.cron(rule).text);
        scheduleBounds(s, t);   // run review S9
        if (nextRun(t, now()) == null && (kind.equals("monthly") || kind.equals("cron") || t.get("ends_on") != null))
            throw new OoaException("CR.BAD_SCHEDULE", "This schedule never runs again" + (t.get("ends_on") != null ? ": its last day has passed or no time falls before it" : ""), "Check the last day and the timing.");
        if ((kind.equals("monthly") || kind.equals("cron")) && nextRun(t, now()) == null)
            throw new OoaException("CR.BAD_SCHEDULE", "The rule '" + t.get("rule") + "' never runs again", kind.equals("cron") ? ScheduleRules.CRON_EXAMPLE : ScheduleRules.MONTHLY_EXAMPLE);
        return t;
    }

    /** Run review S9: the first and last day (yyyy-mm-dd) and the daily window (HH:MM, for "every") put into the timing. */
    static void scheduleBounds(Map<String, Object> s, Map<String, Object> t) {
        for (String k : List.of("starts_on", "ends_on")) {
            Object v = s.get(k);
            if (v == null || String.valueOf(v).isBlank()) continue;
            if (!String.valueOf(v).matches("^\\d{4}-\\d{2}-\\d{2}$") || day(v) == null) throw new OoaException("CR.BAD_SCHEDULE", k.replace('_', ' ') + " must be a date such as 2027-01-31", "Choose the date.");
            t.put(k, String.valueOf(v));
        }
        if (t.get("starts_on") != null && t.get("ends_on") != null && day(t.get("ends_on")).isBefore(day(t.get("starts_on"))))
            throw new OoaException("CR.BAD_SCHEDULE", "The last day is before the first day", "Swap the dates.");
        Object wf = s.get("window_from"), wt = s.get("window_to");
        boolean hasF = wf != null && !String.valueOf(wf).isBlank(), hasT = wt != null && !String.valueOf(wt).isBlank();
        if (hasF || hasT) {
            if (!"every".equals(t.get("kind"))) throw new OoaException("CR.BAD_SCHEDULE", "A daily window is for schedules that repeat every few minutes", "Clear the window, or choose Every.");
            if (!(hasF && hasT) || !String.valueOf(wf).matches("^([01]\\d|2[0-3]):[0-5]\\d$") || !String.valueOf(wt).matches("^([01]\\d|2[0-3]):[0-5]\\d$"))
                throw new OoaException("CR.BAD_SCHEDULE", "The window needs a from and a to time such as 08:00 and 18:00", "Fill in both times.");
            if (wf.equals(wt)) throw new OoaException("CR.BAD_SCHEDULE", "The window starts and ends at the same time", "Give two different times, or clear the window.");
            t.put("window_from", String.valueOf(wf)); t.put("window_to", String.valueOf(wt));
        }
    }

    /**
     * Run review S8/S11: what happens when a start fails (try again after start_retry_minutes, up to 3 times; tell the
     * owner when notify_failed) and the priority of its runs (0 to 10; above 5 needs pools.manage, as it jumps the queue
     * of shared runners). Only the keys given change.
     */
    void scheduleOptions(User by, String sid, Map<String, Object> s) {
        if (s.containsKey("start_retry_minutes")) {
            Object v = s.get("start_retry_minutes");
            Integer m = v == null || String.valueOf(v).isBlank() ? null : v instanceof Number n ? n.intValue() : intOr(String.valueOf(v), -1);
            if (m != null && (m < 0 || m > 120)) throw new OoaException("CR.BAD_INPUT", "Try a failed start again after 1 to 120 minutes (0: do not)");
            db.update("UPDATE schedules SET start_retry_minutes = ? WHERE id = ?", m == null || m == 0 ? null : m, sid);
        }
        if (s.containsKey("notify_failed")) db.update("UPDATE schedules SET notify_failed = ? WHERE id = ?", Boolean.TRUE.equals(s.get("notify_failed")), sid);
        if (s.containsKey("calendar_action")) {   // run review S10
            String a = s.get("calendar_action") == null ? "skip" : String.valueOf(s.get("calendar_action"));
            if (!CALENDAR_ACTIONS.contains(a)) throw new OoaException("CR.BAD_INPUT", "On a calendar day: skip, skip_weekend, next or previous");
            db.update("UPDATE schedules SET calendar_action = ? WHERE id = ?", a.equals("skip") ? null : a, sid);
        }
        if (s.containsKey("missed_grace_minutes")) {   // run review S12
            Object v = s.get("missed_grace_minutes");
            Integer g = v == null || String.valueOf(v).isBlank() ? null : v instanceof Number n ? n.intValue() : intOr(String.valueOf(v), -1);
            if (g != null && (g < 1 || g > 1440)) throw new OoaException("CR.BAD_INPUT", "A time counts as missed after 1 to 1,440 minutes");
            db.update("UPDATE schedules SET missed_grace_minutes = ? WHERE id = ?", g, sid);
        }
        if (s.containsKey("priority")) {
            Object v = s.get("priority");
            int p = v == null || String.valueOf(v).isBlank() ? 0 : v instanceof Number n ? n.intValue() : intOr(String.valueOf(v), -1);
            if (p < 0 || p > 10) throw new OoaException("CR.BAD_INPUT", "Priority is 0 (normal) to 10");
            if (p > 5) require(by, "pools.manage", "give scheduled runs a high priority (above 5)");
            db.update("UPDATE schedules SET priority = ? WHERE id = ?", p == 0 ? null : p, sid);
        }
    }

    /**
     * The next times a draft schedule would run (for the console's preview), each with whether its holiday calendar
     * skips it. Nothing is stored. {@code count} is 1 to 20 (default 5).
     */
    public Map<String, Object> previewSchedule(User by, Map<String, Object> s) {
        require(by, "schedules.view", "view schedules");
        Map<String, Object> t = scheduleTiming(s);
        String cal = s.get("holiday_calendar") instanceof String cs && !cs.isBlank() ? cs : null;
        if (cal != null && db.one("SELECT name FROM holiday_calendars WHERE name = ?", cal) == null) throw notFound("Holiday calendar");
        t.put("holiday_calendar", cal);
        int count = s.get("count") instanceof Number n ? Math.max(1, Math.min(20, n.intValue())) : 5;
        List<Map<String, Object>> runs = new ArrayList<>();
        Instant at = now();
        ZoneId zone = ZoneId.of((String) t.get("time_zone"));
        while (runs.size() < count && (at = nextRun(t, at)) != null) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("time", at.toString());
            r.put("local", at.atZone(zone).toOffsetDateTime().toString());
            r.put("holiday", platform.isHoliday(t, at));
            runs.add(r);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", t.get("kind"));
        out.put("time_zone", t.get("time_zone"));
        if (t.get("rule") != null) out.put("rule", t.get("rule"));
        out.put("next_runs", runs);
        return out;
    }

    public Map<String, Object> createSchedule(User by, Map<String, Object> s, String ip) { return db.saveAll(() -> createScheduleNow(by, s, ip)); }

    private Map<String, Object> createScheduleNow(User by, Map<String, Object> s, String ip) {
        require(by, "schedules.manage", "manage schedules");
        String name = s.containsKey("name") ? s.get("name") instanceof String n0 ? n0.trim() : "" : "Schedule";
        if (name.isEmpty() || name.length() > 200) throw new OoaException("CR.BAD_INPUT", "Schedule names have 1 to 200 characters");
        if (s.get("inputs") != null && !(s.get("inputs") instanceof Map)) throw new OoaException("CR.BAD_INPUT", "The inputs are names with values");
        Map<String, Object> timing = scheduleTiming(s);
        String kind = (String) timing.get("kind");
        String tz = (String) timing.get("time_zone");
        content(String.valueOf(s.get("bot_path")), "production");
        folders.require(by, String.valueOf(s.get("bot_path")), "run", "schedule agents");
        String pool = s.get("pool_id") instanceof String ps && !ps.isBlank() ? ps : null;
        String runAs = s.get("run_as") instanceof String ra && !ra.isBlank() ? ra : null;
        if (runAs != null) { checkRunAs(runAs, pool == null && !(s.get("device_id") instanceof String dd && !dd.isBlank())); runAsGrants.require(by.username(), by.role(), runAs); }
        if (pool != null) { if (db.one("SELECT id FROM device_pools WHERE id = ?", pool) == null) throw notFound("Runner pool"); }
        else if (runAs == null || s.get("device_id") instanceof String dd2 && !dd2.isBlank()) { if (db.one("SELECT id FROM devices WHERE id = ?", s.get("device_id")) == null) throw notFound("Runner"); }
        String cal = s.get("holiday_calendar") instanceof String cs && !cs.isBlank() ? cs : null;
        if (cal != null && db.one("SELECT name FROM holiday_calendars WHERE name = ?", cal) == null) throw notFound("Holiday calendar");
        String sid = id("sch");
        Instant next = nextRun(timing, now());
        db.update("INSERT INTO schedules (id, name, bot_path, device_id, kind, every_minutes, at_time, days, time_zone, inputs, enabled, next_run, created_by) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                sid, name, s.get("bot_path"), s.get("device_id"), kind, timing.get("every_minutes"),
                timing.get("at_time"), timing.get("days"), tz, JsonLite.write(s.get("inputs") == null ? Map.of() : s.get("inputs")), true, next, by.username());
        db.update("UPDATE schedules SET pool_id = ?, holiday_calendar = ?, run_as = ?, missed_runs = ?, overlap = ?, timing_rule = ? WHERE id = ?", pool, cal, runAs,
                scheduleOption(s.get("missed_runs"), MISSED_RUNS), scheduleOption(s.get("overlap"), OVERLAP), timing.get("rule"), sid);
        db.update("UPDATE schedules SET starts_on = ?, ends_on = ?, window_from = ?, window_to = ? WHERE id = ?",
                timing.get("starts_on"), timing.get("ends_on"), timing.get("window_from"), timing.get("window_to"), sid);
        scheduleOptions(by, sid, s);
        Map<String, Object> what = new LinkedHashMap<>();
        what.put("bot", s.get("bot_path"));
        what.put("kind", kind);
        if (timing.get("rule") != null) what.put("rule", timing.get("rule"));
        audit.record(by.username(), "schedule.create", "schedule", sid, what, "ok", ip);
        return Map.of("id", sid, "next_run", next.toString());
    }

    /** Rename a schedule, change its holiday calendar, or hand it to another owner (whose permissions its runs then use). */
    public void updateSchedule(User by, String sid, Map<String, Object> changes, String ip) { db.saveAll(() -> { updateScheduleNow(by, sid, changes, ip); return null; }); }

    private void updateScheduleNow(User by, String sid, Map<String, Object> changes, String ip) {
        require(by, "schedules.manage", "manage schedules");
        Map<String, Object> row = scheduleFor(by, sid, "run", "change this agent's schedules");
        // run review S17: check every change before saving any, so a refused hand-over leaves the schedule as it was
        String newOwner = changes.get("owner") instanceof String o && !o.equals(row.get("created_by")) ? o : null;
        String newRunAs = changes.containsKey("run_as") ? (changes.get("run_as") instanceof String r && !r.isBlank() ? r : null) : (String) row.get("run_as");
        if (newOwner != null) checkNewOwner(by, newOwner, (String) row.get("bot_path"), newRunAs);
        else if (changes.containsKey("run_as") && newRunAs != null) runAsGrants.require(String.valueOf(row.get("created_by")), roleOf(String.valueOf(row.get("created_by"))), newRunAs);
        if (changes.containsKey("run_as") && newRunAs != null) runAsGrants.require(by.username(), by.role(), newRunAs);
        if (changes.get("name") instanceof String n) {
            if (n.isBlank() || n.length() > 200) throw new OoaException("CR.BAD_INPUT", "Schedule names have 1 to 200 characters");
            db.update("UPDATE schedules SET name = ? WHERE id = ?", n.trim(), sid);
        }
        if (changes.containsKey("holiday_calendar")) {
            String cal = changes.get("holiday_calendar") instanceof String c && !c.isBlank() ? c : null;
            if (cal != null && db.one("SELECT name FROM holiday_calendars WHERE name = ?", cal) == null) throw notFound("Holiday calendar");
            db.update("UPDATE schedules SET holiday_calendar = ? WHERE id = ?", cal, sid);
        }
        if (newOwner != null) db.update("UPDATE schedules SET created_by = ? WHERE id = ?", newOwner, sid);
        if (changes.containsKey("run_as")) {
            String ra = changes.get("run_as") instanceof String r && !r.isBlank() ? r : null;
            Map<String, Object> cur = db.one("SELECT device_id, pool_id FROM schedules WHERE id = ?", sid);
            if (ra != null) checkRunAs(ra, cur.get("device_id") == null && cur.get("pool_id") == null);
            else if (cur.get("device_id") == null && cur.get("pool_id") == null) throw new OoaException("CR.BAD_INPUT", "The schedule has no runner of its own; keep a run-as user or set a runner");
            db.update("UPDATE schedules SET run_as = ? WHERE id = ?", ra, sid);
        }
        if (changes.get("kind") instanceof String) {
            // 29 Nov 2026: the timing changes in place (it was changed by making a copy); the next run is worked out again
            Map<String, Object> before = scheduleRow(db.one("SELECT * FROM schedules WHERE id = ?", sid));
            Map<String, Object> t = scheduleTiming(changes);
            Instant next = nextRun(t, now());
            // skipped or moved runs belong to the old timing: they go with it
            int dropped = db.update("DELETE FROM schedule_run_changes WHERE schedule_id = ?", sid);
            db.update("UPDATE schedules SET kind = ?, every_minutes = ?, at_time = ?, days = ?, time_zone = ?, timing_rule = ?, next_run = ?, starts_on = ?, ends_on = ?, window_from = ?, window_to = ?, start_retries = NULL WHERE id = ?",
                    t.get("kind"), t.get("every_minutes"), t.get("at_time"), t.get("days"), t.get("time_zone"), t.get("rule"),
                    Boolean.TRUE.equals(before.get("enabled")) ? next : Times.of(before.get("next_run")), t.get("starts_on"), t.get("ends_on"), t.get("window_from"), t.get("window_to"), sid);
            Map<String, Object> was = new LinkedHashMap<>();
            for (String k : List.of("kind", "every_minutes", "at_time", "days", "time_zone", "rule")) if (before.get(k) != null) was.put(k, before.get(k));
            Map<String, Object> timingWhat = new LinkedHashMap<>();
            timingWhat.put("was", was); timingWhat.put("now", t);
            if (dropped > 0) timingWhat.put("run_changes_dropped", dropped);
            audit.record(by.username(), "schedule.timing", "schedule", sid, timingWhat, "ok", ip);
        }
        scheduleWhat(by, sid, row, changes, ip);   // run review S13
        scheduleOptions(by, sid, changes);   // run review S8/S11
        if (changes.containsKey("missed_runs")) db.update("UPDATE schedules SET missed_runs = ? WHERE id = ?", scheduleOption(changes.get("missed_runs"), MISSED_RUNS), sid);
        if (changes.containsKey("overlap")) db.update("UPDATE schedules SET overlap = ? WHERE id = ?", scheduleOption(changes.get("overlap"), OVERLAP), sid);
        if (changes.containsKey("enabled")) setScheduleEnabled(by, sid, Boolean.TRUE.equals(changes.get("enabled")), ip);
        Map<String, Object> said = new LinkedHashMap<>(changes);
        if (said.get("inputs") instanceof Map<?, ?> in) said.put("inputs", new ArrayList<>(in.keySet().stream().map(String::valueOf).toList()));   // names only: values may be private
        audit.record(by.username(), "schedule.update", "schedule", sid, said, "ok", ip);
    }

    /**
     * Run review S13: the agent, runner, pool and inputs change in place (they were changed by a copy, losing the
     * history), checked like a new schedule, with an audit record of the old and new values (input names only).
     */
    @SuppressWarnings("unchecked")
    private void scheduleWhat(User by, String sid, Map<String, Object> row, Map<String, Object> changes, String ip) {
        boolean bot = changes.get("bot_path") instanceof String, where = changes.containsKey("device_id") || changes.containsKey("pool_id"), in = changes.get("inputs") instanceof Map;
        if (!bot && !where && !in) return;
        Map<String, Object> was = new LinkedHashMap<>(), now = new LinkedHashMap<>();
        if (bot) {
            String b = String.valueOf(changes.get("bot_path"));
            content(b, "production");
            folders.require(by, b, "run", "schedule agents");
            // another agent would run with the owner's permissions: only someone who may run agents as the owner chooses it
            if (!b.equals(row.get("bot_path")) && !(changes.get("owner") instanceof String)) runAsGrants.require(by.username(), by.role(), String.valueOf(row.get("created_by")));
            if (!b.equals(row.get("bot_path"))) { was.put("bot_path", row.get("bot_path")); now.put("bot_path", b); db.update("UPDATE schedules SET bot_path = ? WHERE id = ?", b, sid); }
        }
        if (where) {
            String dev = changes.containsKey("device_id") ? (changes.get("device_id") instanceof String d && !d.isBlank() ? d : null) : (String) row.get("device_id");
            String pool = changes.containsKey("pool_id") ? (changes.get("pool_id") instanceof String p && !p.isBlank() ? p : null) : (String) row.get("pool_id");
            if (pool != null && db.one("SELECT id FROM device_pools WHERE id = ?", pool) == null) throw notFound("Runner pool");
            if (dev != null && db.one("SELECT id FROM devices WHERE id = ?", dev) == null) throw notFound("Runner");
            String runAs = changes.containsKey("run_as") ? (changes.get("run_as") instanceof String r && !r.isBlank() ? r : null) : (String) row.get("run_as");
            if (dev == null && pool == null && runAs == null) throw new OoaException("CR.BAD_INPUT", "Choose a runner or a pool (or a run-as user whose default runner it uses)");
            if (!Objects.equals(dev, row.get("device_id")) || !Objects.equals(pool, row.get("pool_id"))) {
                was.put("device_id", row.get("device_id")); was.put("pool_id", row.get("pool_id")); now.put("device_id", dev); now.put("pool_id", pool);
                db.update("UPDATE schedules SET device_id = ?, pool_id = ? WHERE id = ?", dev, pool, sid);
            }
        }
        if (in) {
            Map<String, Object> before = row.get("inputs") == null ? Map.of() : (Map<String, Object>) JsonLite.parse(String.valueOf(row.get("inputs")));
            Map<String, Object> after = (Map<String, Object>) changes.get("inputs");
            if (!before.equals(after)) {
                was.put("inputs", new TreeSet<>(before.keySet())); now.put("inputs", new TreeSet<>(after.keySet()));
                List<String> changed = new ArrayList<>();
                for (String k : new TreeSet<>(java.util.stream.Stream.concat(before.keySet().stream(), after.keySet().stream()).toList())) if (!Objects.equals(before.get(k), after.get(k))) changed.add(k);
                now.put("inputs_changed", changed);
                db.update("UPDATE schedules SET inputs = ? WHERE id = ?", JsonLite.write(after), sid);
            }
        }
        if (!now.isEmpty()) audit.record(by.username(), "schedule.change", "schedule", sid, Map.of("was", was, "now", now), "ok", ip);
    }

    /** The schedules, each with its last run's id and how it ended. */
    public List<Map<String, Object>> schedules(User by) {
        require(by, "schedules.view", "view schedules");
        List<Map<String, Object>> out = new ArrayList<>();
        List<Object> sp = new ArrayList<>();
        String scope = folders.scopeClause(by, "view", "bot_path", sp);   // run review X1/S2: only schedules of agents the person may see
        // run review X5b: the last run of every schedule in one query (it was one query per schedule)
        Map<String, Map<String, Object>> lastOf = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT r.source, r.id, r.status FROM runs r JOIN (SELECT source, MAX(created) AS c FROM runs WHERE source LIKE 'schedule:%' GROUP BY source) x "
                + "ON r.source = x.source AND r.created = x.c")) lastOf.putIfAbsent(String.valueOf(r.get("source")), r);
        for (Map<String, Object> s : scheduleRows(db.query("SELECT * FROM schedules" + (scope == null ? "" : " WHERE " + scope) + " ORDER BY name", sp.toArray()))) {
            Map<String, Object> m = new LinkedHashMap<>(s);
            Map<String, Object> last = lastOf.get("schedule:" + s.get("id"));
            if (last != null) { m.put("last_run_id", last.get("id")); m.put("last_status", last.get("status")); }
            out.add(m);
        }
        return out;
    }

    static String scheduleWhere(Map<String, Object> s) {
        return s.get("pool_id") != null ? "pool:" + s.get("pool_id") : s.get("device_id") != null ? "runner:" + s.get("device_id") : "default";
    }

    static String scheduleLast(Map<String, Object> s) {
        if (s.get("last_run_id") == null && s.get("last_run") == null) return "never";
        String st = String.valueOf(s.get("last_status"));
        return Set.of("failed", "success", "stopped").contains(st) ? st : "other";
    }

    private static final Map<String, java.util.function.Function<Map<String, Object>, Comparable<?>>> SCHEDULE_SORT = Map.of(
            "name", s -> String.valueOf(s.get("name")).toLowerCase(Locale.ROOT),
            "agent", s -> String.valueOf(s.get("bot_path")).toLowerCase(Locale.ROOT),
            "status", s -> Boolean.TRUE.equals(s.get("enabled")) ? 0 : 1,
            "next", s -> s.get("next_run") == null || !Boolean.TRUE.equals(s.get("enabled")) ? "~" : String.valueOf(s.get("next_run")),
            "last", s -> s.get("last_run") == null ? "" : String.valueOf(s.get("last_run")),
            "owner", s -> String.valueOf(s.getOrDefault("created_by", "")).toLowerCase(Locale.ROOT));

    /**
     * Run review X5b: the Schedules list searched, filtered, sorted and paged on the server. Filters: q (name, agent,
     * owner, run as), state (on/off), agent, where (pool:id, runner:id, default), owner, last (failed, success, stopped,
     * never), all comma lists; sort is a SCHEDULE_SORT key ("-" first for newest/last first), group (status or agent)
     * sorts by the group first so a page keeps its groups together. Returns the page, the total that match, all and
     * enabled counts, and the filter choices of every schedule the person may see.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public Map<String, Object> schedulesPage(User by, Map<String, String> q) {
        List<Map<String, Object>> all = schedules(by);
        String text = q.getOrDefault("q", "").strip().toLowerCase(Locale.ROOT);
        Set<String> state = new HashSet<>(csv(q.get("state"))), agent = new HashSet<>(csv(q.get("agent"))), where = new HashSet<>(csv(q.get("where"))),
                owner = new HashSet<>(csv(q.get("owner"))), last = new HashSet<>(csv(q.get("last")));
        List<Map<String, Object>> f = new ArrayList<>();
        for (Map<String, Object> s : all) {
            if (!text.isEmpty() && !(s.get("name") + " " + s.get("bot_path") + " " + s.getOrDefault("created_by", "") + " " + s.getOrDefault("run_as", "")).toLowerCase(Locale.ROOT).contains(text)) continue;
            if (!state.isEmpty() && !state.contains(Boolean.TRUE.equals(s.get("enabled")) ? "on" : "off")) continue;
            if (!agent.isEmpty() && !agent.contains(String.valueOf(s.get("bot_path")))) continue;
            if (!where.isEmpty() && !where.contains(scheduleWhere(s))) continue;
            if (!owner.isEmpty() && !owner.contains(String.valueOf(s.getOrDefault("created_by", "")))) continue;
            if (!last.isEmpty() && !last.contains(scheduleLast(s))) continue;
            f.add(s);
        }
        String sort = q.getOrDefault("sort", "");
        boolean desc = sort.startsWith("-");
        var key = SCHEDULE_SORT.getOrDefault(desc ? sort.substring(1) : sort, SCHEDULE_SORT.get("name"));
        Comparator<Map<String, Object>> c = Comparator.comparing(s -> (Comparable) key.apply(s));
        c = (desc ? c.reversed() : c).thenComparing(s -> String.valueOf(s.get("name")).toLowerCase(Locale.ROOT));
        var groupKey = "status".equals(q.get("group")) ? SCHEDULE_SORT.get("status") : "agent".equals(q.get("group")) ? SCHEDULE_SORT.get("agent") : null;
        if (groupKey != null) c = Comparator.comparing((Map<String, Object> s) -> (Comparable) groupKey.apply(s)).thenComparing(c);
        f.sort(c);
        Map<String, Object> out = new LinkedHashMap<>(page("schedules", f, q));
        out.put("all", all.size());
        out.put("enabled", all.stream().filter(s -> Boolean.TRUE.equals(s.get("enabled"))).count());
        out.put("facets", Map.of(
                "agents", all.stream().map(s -> String.valueOf(s.get("bot_path"))).distinct().sorted().toList(),
                "places", all.stream().map(ControlRoom::scheduleWhere).distinct().sorted().toList(),
                "owners", all.stream().map(s -> String.valueOf(s.getOrDefault("created_by", ""))).filter(o -> !o.isBlank() && !"null".equals(o)).distinct().sorted().toList()));
        return out;
    }

    /**
     * A schedule's history (29 Nov 2026): the runs it started (newest first) and the times it did not start one (skipped
     * for a holiday, a missed time or a run still going, or a start that failed), from the audit trail; at most limit
     * (1 to 200, default 50) of each.
     */
    public Map<String, Object> scheduleHistory(User by, String sid, int limit) { return scheduleHistory(by, sid, limit, 0); }

    /** Run review S14: a page of the history (offset rows in), and whether there is more. */
    public Map<String, Object> scheduleHistory(User by, String sid, int limit, int offset) {
        require(by, "schedules.view", "view schedules");
        scheduleFor(by, sid, "view", "see this agent's schedules");
        int n = Math.max(1, Math.min(200, limit <= 0 ? 50 : limit)), from = Math.max(0, Math.min(10_000, offset)), want = from + n + 1;
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT id, status, created, started, finished, duration_ms, error FROM runs WHERE source = ? ORDER BY created DESC LIMIT " + Math.min(want, 10_201), "schedule:" + sid)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("at", r.get("created")); m.put("what", "run"); m.put("run_id", r.get("id")); m.put("status", r.get("status"));
            m.put("duration_ms", r.get("duration_ms")); m.put("error", r.get("error"));
            rows.add(m);
        }
        for (Map<String, Object> a : db.query("SELECT ts, actor, action, details, result FROM audit WHERE object_type = 'schedule' AND object_id = ? AND action IN "
                + "('schedule.skip_holiday', 'schedule.skip_missed', 'schedule.skip_overlap', 'schedule.fire', 'schedule.timing', 'schedule.run_skip', 'schedule.run_move', 'schedule.run_undo') "
                + "ORDER BY seq DESC LIMIT " + (2 * want + 200), sid)) {
            String action = (String) a.get("action");
            if (action.equals("schedule.fire") && !"failed".equals(a.get("result"))) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("at", a.get("ts"));
            m.put("what", switch (action) {
                case "schedule.skip_holiday" -> "skipped: holiday";
                case "schedule.skip_missed" -> "skipped: time missed";
                case "schedule.skip_overlap" -> "skipped: previous run still going";
                case "schedule.timing" -> "timing changed";
                case "schedule.run_skip" -> "one run skipped";
                case "schedule.run_move" -> "one run moved";
                case "schedule.run_undo" -> "change to one run undone";
                default -> "not started";
            });
            m.put("details", a.get("details"));
            if (!"scheduler".equals(a.get("actor"))) m.put("by", a.get("actor"));
            rows.add(m);
        }
        rows.sort(Times.newest("at"));
        List<Map<String, Object>> page = rows.size() > from ? rows.subList(from, Math.min(rows.size(), from + n)) : List.of();
        return Map.of("history", page, "more", rows.size() > from + n);
    }

    /**
     * Run review S14: every enabled schedule's runs from a time for 1 to 7 days, each with its runner or pool and how
     * long its agent's runs usually take, for a day or week view by runner. Only schedules the person may see.
     */
    public Map<String, Object> scheduleTimeline(User by, Instant from, int days) {
        require(by, "schedules.view", "view schedules");
        Instant start = from == null ? now() : from, until = start.plus(Duration.ofDays(Math.max(1, Math.min(7, days))));
        List<Object> sp = new ArrayList<>();
        String scope = folders.scopeClause(by, "view", "bot_path", sp);
        List<Map<String, Object>> runs = new ArrayList<>();
        Map<String, Long> minutes = new HashMap<>();
        for (Map<String, Object> s : scheduleRows(db.query("SELECT * FROM schedules WHERE enabled = TRUE" + (scope == null ? "" : " AND " + scope) + " ORDER BY name", sp.toArray()))) {
            long mins = minutes.computeIfAbsent((String) s.get("bot_path"), this::typicalRunMinutes);
            Map<String, Object> t = new HashMap<>(s);
            List<Instant> times = new ArrayList<>();
            Instant at = start.minusSeconds(1);
            try { while (times.size() < 300 && (at = nextRun(t, at)) != null && at.isBefore(until)) times.add(at); }
            catch (RuntimeException ignored) { /* a timing that cannot be read has no runs here */ }
            for (Instant x : times) {
                if (s.get("holiday_calendar") != null && platform.isHoliday(s, x)) continue;
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("schedule_id", s.get("id")); r.put("schedule", s.get("name")); r.put("bot_path", s.get("bot_path"));
                r.put("device_id", s.get("device_id")); r.put("pool_id", s.get("pool_id")); r.put("at", x.toString()); r.put("minutes", mins);
                runs.add(r);
                if (runs.size() >= 2000) return Map.of("runs", runs, "cut", true);
            }
        }
        runs.sort(Times.by("at"));
        return Map.of("runs", runs, "cut", false);
    }

    /** How long an agent's runs usually take (its last 20 finished runs), or 10 minutes when it has none yet. */
    long typicalRunMinutes(String botPath) {
        long sum = 0, n = 0;
        for (Map<String, Object> r : db.query("SELECT duration_ms FROM runs WHERE bot_path = ? AND duration_ms IS NOT NULL ORDER BY created DESC LIMIT 20", botPath))
            if (r.get("duration_ms") instanceof Number x) { sum += x.longValue(); n++; }
        return n == 0 || sum <= 0 ? 10 : Math.max(1, (sum / n + 59_999) / 60_000);
    }

    /**
     * Would this schedule's runs overlap another enabled schedule's on the same runner or pool, in the next days (1 to 14,
     * default 7)? Each run is taken to last as long as its agent's runs usually take. Returns up to 20 overlaps, each with
     * the other schedule and when. Nothing is stored.
     */
    public Map<String, Object> scheduleConflicts(User by, Map<String, Object> s) {
        require(by, "schedules.view", "view schedules");
        Map<String, Object> t = scheduleTiming(s);
        String device = s.get("device_id") instanceof String d && !d.isBlank() ? d : null, pool = s.get("pool_id") instanceof String p && !p.isBlank() ? p : null;
        String self = s.get("id") instanceof String i ? i : "";
        int days = s.get("days_ahead") instanceof Number n ? Math.max(1, Math.min(14, n.intValue())) : 7;
        Instant until = now().plus(Duration.ofDays(days));
        long mine = s.get("bot_path") instanceof String b ? typicalRunMinutes(b) : 10;
        return Map.of("conflicts", overlaps(device, pool, self, upcoming(t, until), mine, until), "minutes", mine);
    }

    /**
     * Where runs at these times (each lasting {@code mine} minutes) overlap the runs of other enabled schedules on the
     * same runner or pool before {@code until}: at most 20, each with the other schedule and both times.
     */
    private List<Map<String, Object>> overlaps(String device, String pool, String self, List<Instant> runs, long mine, Instant until) {
        List<Map<String, Object>> found = new ArrayList<>();
        if (device == null && pool == null) return found;
        for (Map<String, Object> o : scheduleRows(db.query(device != null ? "SELECT * FROM schedules WHERE enabled = TRUE AND id <> ? AND device_id = ?"
                : "SELECT * FROM schedules WHERE enabled = TRUE AND id <> ? AND pool_id = ?", self,
                device != null ? device : pool))) {
            long theirs = typicalRunMinutes((String) o.get("bot_path"));
            Map<String, Object> ot = new HashMap<>(o);
            ot.put("rule", o.get("rule"));
            for (Instant b : upcoming(ot, until))
                for (Instant a : runs)
                    if (a.isBefore(b.plus(Duration.ofMinutes(theirs))) && b.isBefore(a.plus(Duration.ofMinutes(mine)))) {
                        Map<String, Object> c = new LinkedHashMap<>();
                        c.put("schedule_id", o.get("id")); c.put("schedule", o.get("name")); c.put("at", a.toString()); c.put("theirs_at", b.toString());
                        found.add(c);
                        if (found.size() >= 20) return found;
                    }
        }
        return found;
    }

    // ----- one run skipped or moved (29 Nov 2026, step 4 of the pending list) -----

    /** How far ahead one run may be skipped or moved, and how many upcoming runs the schedule's page lists at most. */
    static final Duration RUN_CHANGE_AHEAD = Duration.ofDays(90);
    static final int UPCOMING_MAX = 30;

    private static Instant instant(Object v) { return v == null ? null : Instant.parse(String.valueOf(v)); }

    /**
     * The schedule's next run after {@code after}, taking its one-run changes into account: a run that was skipped or
     * moved is passed over, and a moved run comes at its new time.
     */
    Instant nextWithChanges(Map<String, Object> s, Instant after) {
        Instant regular = nextRun(s, after);
        List<Map<String, Object>> changes = db.query("SELECT original_at, change_kind, new_at FROM schedule_run_changes WHERE schedule_id = ?", s.get("id"));
        if (changes.isEmpty()) return regular;
        Set<Instant> changed = new HashSet<>();
        Instant moved = null;
        for (Map<String, Object> c : changes) {
            changed.add(instant(c.get("original_at")));
            Instant to = instant(c.get("new_at"));
            if ("move".equals(c.get("change_kind")) && to != null && to.isAfter(after) && (moved == null || to.isBefore(moved))) moved = to;
        }
        for (int i = 0; regular != null && changed.contains(regular) && i < 1000; i++) regular = nextRun(s, regular);
        if (moved == null) return regular;
        return regular == null || moved.isBefore(regular) ? moved : regular;
    }

    /** The schedule's own run times (its timing only) from now, at most {@code count} and none beyond {@code until}. */
    private static List<Instant> regularRuns(Map<String, Object> s, int count, Instant until) {
        List<Instant> out = new ArrayList<>();
        Instant at = now();
        while (out.size() < count && (at = nextRun(s, at)) != null && !at.isAfter(until)) out.add(at);
        return out;
    }

    private Map<String, Object> scheduleOrThrow(String sid) {
        Map<String, Object> s = scheduleRow(db.one("SELECT * FROM schedules WHERE id = ?", sid));
        if (s == null) throw notFound("Schedule");
        return s;
    }

    /**
     * A schedule's next runs as they will happen (default 10, at most 30): skipped runs marked, moved runs at their new
     * time with where they came from, each with whether its holiday calendar skips it. Schedules that repeat every few
     * minutes have no single runs to change (can_change false).
     */
    public Map<String, Object> scheduleUpcoming(User by, String sid, int count) {
        require(by, "schedules.view", "view schedules");
        scheduleFor(by, sid, "view", "see this agent's schedules");
        Map<String, Object> s = scheduleOrThrow(sid);
        int n = Math.max(1, Math.min(UPCOMING_MAX, count <= 0 ? 10 : count));
        ZoneId zone = ZoneId.of(String.valueOf(s.getOrDefault("time_zone", "UTC")));
        Map<Instant, Map<String, Object>> byOriginal = new HashMap<>();
        List<Map<String, Object>> moves = new ArrayList<>();
        for (Map<String, Object> c : db.query("SELECT * FROM schedule_run_changes WHERE schedule_id = ? ORDER BY original_at", sid)) {
            byOriginal.put(instant(c.get("original_at")), c);
            if ("move".equals(c.get("change_kind"))) moves.add(c);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        List<Instant> regular = new ArrayList<>();
        try { regular = regularRuns(s, n, now().plus(RUN_CHANGE_AHEAD)); } catch (RuntimeException ignored) { /* a timing that cannot be read lists nothing */ }
        for (Instant at : regular) {
            Map<String, Object> c = byOriginal.get(at);
            if (c != null && "move".equals(c.get("change_kind"))) continue;   // listed at its new time below
            Map<String, Object> r = upcomingRow(s, at, zone);
            if (c != null) { r.put("change", "skipped"); changeDetails(r, c); }
            out.add(r);
        }
        Instant last = regular.isEmpty() ? now().plus(RUN_CHANGE_AHEAD) : regular.get(regular.size() - 1);
        for (Map<String, Object> c : moves) {
            Instant to = instant(c.get("new_at"));
            if (to == null || !to.isAfter(now()) || to.isAfter(last)) continue;
            Map<String, Object> r = upcomingRow(s, to, zone);
            r.put("change", "moved");
            r.put("moved_from", instant(c.get("original_at")).toString());
            changeDetails(r, c);
            out.add(r);
        }
        out.sort(Times.by("time"));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("can_change", !"every".equals(s.get("kind")));
        m.put("time_zone", zone.getId());
        m.put("runs", out);
        return m;
    }

    private Map<String, Object> upcomingRow(Map<String, Object> s, Instant at, ZoneId zone) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("time", at.toString());
        r.put("local", at.atZone(zone).toOffsetDateTime().toString());
        r.put("holiday", platform.isHoliday(s, at));
        return r;
    }

    private static void changeDetails(Map<String, Object> r, Map<String, Object> c) {
        r.put("change_id", c.get("id"));
        r.put("reason", c.get("reason"));
        r.put("by", c.get("created_by"));
    }

    /**
     * Skips one run of a schedule, or moves it to another time, leaving the timing as it is. {@code at} is the run as the
     * timing has it (one of its next runs, within 90 days); {@code to} is where a moved run goes (in the future, within 90
     * days). With {@code check}, nothing is stored: only the overlaps a move would make with other schedules on the same
     * runner or pool are returned. The run's next time is worked out again.
     */
    public Map<String, Object> changeScheduleRun(User by, String sid, Map<String, Object> b, String ip) {
        require(by, "schedules.manage", "manage schedules");
        scheduleFor(by, sid, "run", "change this agent's schedules");
        Map<String, Object> s = scheduleOrThrow(sid);
        if ("every".equals(s.get("kind")))
            throw new OoaException("CR.BAD_SCHEDULE", "A schedule that repeats every few minutes has no single runs to skip or move", "Switch the schedule off for a while instead.");
        String kind = String.valueOf(b.get("change"));
        if (!kind.equals("skip") && !kind.equals("move")) throw new OoaException("CR.BAD_INPUT", "change is skip or move", "Send change: skip or change: move.");
        Instant at = timeIn(b.get("at"), "at");
        Instant limit = now().plus(RUN_CHANGE_AHEAD);
        boolean known = false;
        for (Instant r : regularRuns(s, 1000, limit)) if (r.equals(at)) { known = true; break; }
        if (!known) throw new OoaException("CR.BAD_SCHEDULE", "The schedule has no run at " + at + " in the next 90 days", "Pick one of the runs the schedule lists as upcoming.");
        if (db.one("SELECT id FROM schedule_run_changes WHERE schedule_id = ? AND original_at = ?", sid, at) != null)
            throw new OoaException("CR.BAD_SCHEDULE", "That run is already skipped or moved", "Undo the change first, then change it again.");
        Instant to = null;
        if (kind.equals("move")) {
            to = timeIn(b.get("to"), "to");
            if (!to.isAfter(now())) throw new OoaException("CR.BAD_SCHEDULE", "A run can only be moved to a time still to come", "Pick a later time.");
            if (to.isAfter(limit)) throw new OoaException("CR.BAD_SCHEDULE", "A run can be moved at most 90 days ahead", "Pick an earlier time.");
            if (to.equals(at)) throw new OoaException("CR.BAD_SCHEDULE", "The new time is the run's own time", "Pick another time.");
        }
        String reason = b.get("reason") instanceof String r && !r.isBlank() ? r.trim() : null;
        if (reason != null && reason.length() > 500) throw new OoaException("CR.BAD_INPUT", "The reason has at most 500 characters", "Shorten the reason.");
        long mine = typicalRunMinutes((String) s.get("bot_path"));
        List<Map<String, Object>> conflicts = to == null ? List.of()
                : overlaps((String) s.get("device_id"), (String) s.get("pool_id"), sid, List.of(to), mine, to.plus(Duration.ofDays(1)));
        if (Boolean.TRUE.equals(b.get("check"))) return Map.of("conflicts", conflicts, "minutes", mine);
        String cid = id("src");
        db.update("INSERT INTO schedule_run_changes (id, schedule_id, original_at, change_kind, new_at, reason, created_by, created) VALUES (?,?,?,?,?,?,?,?)",
                cid, sid, at, kind, to, reason, by.username(), now());
        Instant next = refreshNextRun(s);
        Map<String, Object> what = new LinkedHashMap<>();
        what.put("at", at.toString());
        if (to != null) what.put("to", to.toString());
        if (reason != null) what.put("reason", reason);
        audit.record(by.username(), kind.equals("skip") ? "schedule.run_skip" : "schedule.run_move", "schedule", sid, what, "ok", ip);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", cid);
        out.put("next_run", next == null ? null : next.toString());
        out.put("conflicts", conflicts);
        return out;
    }

    /** Undoes one skipped or moved run: the run happens at its own time again. */
    public Map<String, Object> undoScheduleRunChange(User by, String sid, String cid, String ip) {
        require(by, "schedules.manage", "manage schedules");
        scheduleFor(by, sid, "run", "change this agent's schedules");
        Map<String, Object> s = scheduleOrThrow(sid);
        Map<String, Object> c = db.one("SELECT * FROM schedule_run_changes WHERE id = ? AND schedule_id = ?", cid, sid);
        if (c == null) throw notFound("Change of a run");
        db.update("DELETE FROM schedule_run_changes WHERE id = ?", cid);
        Instant next = refreshNextRun(s);
        Map<String, Object> what = new LinkedHashMap<>();
        what.put("change", c.get("change_kind"));
        what.put("at", instant(c.get("original_at")).toString());
        if (c.get("new_at") != null) what.put("to", instant(c.get("new_at")).toString());
        audit.record(by.username(), "schedule.run_undo", "schedule", sid, what, "ok", ip);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("next_run", next == null ? null : next.toString());
        return out;
    }

    /** Works out an enabled schedule's next run again after its run changes changed; a paused schedule keeps none. */
    private Instant refreshNextRun(Map<String, Object> s) {
        if (!Boolean.TRUE.equals(s.get("enabled"))) return null;
        Instant next = nextWithChanges(s, now());
        db.update("UPDATE schedules SET next_run = ? WHERE id = ? AND enabled = TRUE", next, s.get("id"));
        return next;
    }

    private static Instant timeIn(Object v, String name) {
        try { return Instant.parse(String.valueOf(v)); }
        catch (DateTimeException e) { throw new OoaException("CR.BAD_INPUT", name + " must be a time like 2026-12-03T09:00:00Z", "Send the time in ISO 8601, in UTC."); }
    }

    /** A schedule's run times from now until a time (at most 500). */
    private static List<Instant> upcoming(Map<String, Object> t, Instant until) {
        List<Instant> out = new ArrayList<>();
        Instant at = now();
        try { while (out.size() < 500 && (at = nextRun(t, at)) != null && at.isBefore(until)) out.add(at); }
        catch (RuntimeException ignored) { /* a timing that cannot be read has no runs here */ }
        return out;
    }

    public Map<String, Object> schedule(User by, String sid) {
        require(by, "schedules.view", "view schedules");
        scheduleFor(by, sid, "view", "see this agent's schedules");
        return scheduleRow(db.one("SELECT * FROM schedules WHERE id = ?", sid));
    }

    /**
     * Run review X1: a schedule the person may reach at this level on its agent's folder. A schedule of an agent the
     * person may not see is "not found", as the agent is.
     */
    Map<String, Object> scheduleFor(User by, String sid, String level, String what) {
        Map<String, Object> s = db.one("SELECT * FROM schedules WHERE id = ?", sid);
        if (s == null || !folders.mayView(by, (String) s.get("bot_path"))) throw notFound("Schedule");
        folders.require(by, (String) s.get("bot_path"), level, what);
        return s;
    }

    /** The same for a trigger. */
    Map<String, Object> triggerFor(User by, String tid, String level, String what) {
        Map<String, Object> t = db.one("SELECT * FROM triggers WHERE id = ?", tid);
        if (t == null || !folders.mayView(by, (String) t.get("bot_path"))) throw notFound("Trigger");
        folders.require(by, (String) t.get("bot_path"), level, what);
        return t;
    }

    /**
     * Run review S17: a schedule or trigger is handed to someone whose permissions its runs then use; they must be an
     * active user who may start runs, may run this agent and may run as its run-as person; and the person who hands it over
     * must be allowed to run agents as the new owner, or anyone could have agents run as an administrator.
     */
    void checkNewOwner(User by, String owner, String botPath, String runAs) {
        // the runs start with the owner's permissions, so giving them to someone needs the same right as running as them
        runAsGrants.require(by.username(), by.role(), owner);
        Map<String, Object> u = db.one("SELECT role FROM users WHERE username = ? AND enabled = TRUE", owner);
        if (u == null) throw notFound("User " + owner);
        String role = (String) u.get("role");
        if (rolesOf(owner, role).stream().noneMatch(r -> allowed(r, "runs.start")))
            throw new OoaException("CR.FORBIDDEN", owner + " may not start runs, so the runs could not start as them", "Choose an owner whose role may start runs.");
        if (!Folders.atLeast(folders.access(owner, role, botPath), "run"))
            throw new OoaException("CR.FORBIDDEN", owner + " may not run " + botPath, "Choose an owner with Run on the agent's folder, or change the folder's permissions.");
        if (runAs != null && !runAsGrants.may(owner, role, runAs))
            throw new OoaException("CR.FORBIDDEN", owner + " may not run agents as " + runAs, "Ask " + runAs + " or an administrator to let " + owner + " run agents as them first.");
    }

    /** A user's main role, or null when they are not an active user. */
    String roleOf(String username) {
        Map<String, Object> u = db.one("SELECT role FROM users WHERE username = ? AND enabled = TRUE", username);
        return u == null ? null : (String) u.get("role");
    }

    /** A run-as user must exist and be enabled; with no runner given, they need a default runner. */
    void checkRunAs(String user, boolean needsDefault) {
        if (db.one("SELECT id FROM users WHERE username = ? AND enabled = TRUE", user) == null) throw notFound("Run-as user " + user);
        if (needsDefault && db.one("SELECT device_id FROM user_devices WHERE username = ?", user) == null)
            throw new OoaException("CR.NO_DEFAULT_RUNNER", user + " has no default runner", "Set one in Users, or choose a runner.");
    }

    /** Several schedules at once: enable, disable or hand to another owner. Returns how many changed. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> bulkSchedules(User by, Map<String, Object> b, String ip) {
        require(by, "schedules.manage", "manage schedules");
        List<String> ids = csv(b.get("ids"));
        if (ids.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Give the schedule ids");
        String action = String.valueOf(b.get("action"));
        String owner = b.get("owner") instanceof String o ? o : null;
        if (action.equals("owner") && (owner == null || db.one("SELECT id FROM users WHERE username = ? AND enabled = TRUE", owner) == null)) throw notFound("User " + owner);
        if (!List.of("enable", "disable", "owner", "runner", "calendar", "time_zone").contains(action)) throw new OoaException("CR.BAD_INPUT", "The action is enable, disable, owner, runner, calendar or time_zone");
        // run review S13: several schedules to another runner or pool, holiday calendar or time zone
        Map<String, Object> change = new LinkedHashMap<>();
        switch (action) {
            case "runner" -> { change.put("device_id", b.get("device_id")); change.put("pool_id", b.get("pool_id")); }
            case "calendar" -> change.put("holiday_calendar", b.get("holiday_calendar"));
            case "time_zone" -> {
                String z = b.get("time_zone") instanceof String zs ? zs.trim() : "";
                try { ZoneId.of(z); } catch (RuntimeException e) { throw new OoaException("CR.BAD_INPUT", "Unknown time zone: " + z); }
                change.put("time_zone", z);
            }
            default -> { }
        }
        int n = 0;
        // run review X4: each schedule's own result, so one that may not change does not hide the others
        List<Map<String, Object>> results = new ArrayList<>();
        for (String id : ids) {
            Map<String, Object> r = new LinkedHashMap<>(Map.of("id", id));
            try {
                Map<String, Object> s = scheduleRow(scheduleFor(by, id, "run", "change this agent's schedules"));
                r.put("name", s.get("name"));
                switch (action) {
                    case "enable" -> n += db.update("UPDATE schedules SET enabled = TRUE, next_run = ? WHERE id = ?", nextWithChanges(s, now()), id);
                    case "disable" -> n += db.update("UPDATE schedules SET enabled = FALSE, next_run = NULL WHERE id = ?", id);
                    case "runner", "calendar" -> { updateSchedule(by, id, new HashMap<>(change), ip); n++; }
                    case "time_zone" -> {
                        db.update("UPDATE schedules SET time_zone = ? WHERE id = ?", change.get("time_zone"), id);
                        Map<String, Object> again = scheduleRow(db.one("SELECT * FROM schedules WHERE id = ?", id));
                        if (Boolean.TRUE.equals(again.get("enabled"))) db.update("UPDATE schedules SET next_run = ? WHERE id = ?", nextWithChanges(again, now()), id);
                        audit.record(by.username(), "schedule.timing", "schedule", id, Map.of("was", Map.of("time_zone", String.valueOf(s.get("time_zone"))), "now", Map.of("time_zone", change.get("time_zone"))), "ok", ip);
                        n++;
                    }
                    default -> { checkNewOwner(by, owner, (String) s.get("bot_path"), (String) s.get("run_as")); n += db.update("UPDATE schedules SET created_by = ? WHERE id = ?", owner, id); }
                }
                r.put("ok", true);
            } catch (OoaException e) { r.put("ok", false); r.put("error", e.getMessage()); }
            results.add(r);
        }
        audit.record(by.username(), "schedule.bulk_" + action, "schedule", null, Map.of("ids", ids, "changed", n, "owner", owner == null ? "" : owner), "ok", ip);
        return Map.of("changed", n, "results", results);
    }

    /** Starts a schedule's bot now, with its device and inputs, as the person who asked. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> runScheduleNow(User by, String sid, String ip) {
        Map<String, Object> s = scheduleRow(scheduleFor(by, sid, "run", "run this agent"));
        Map<String, Object> inputs = s.get("inputs") == null ? Map.of() : (Map<String, Object>) JsonLite.parse((String) s.get("inputs"));
        return startRun(by.username(), by.role(), (String) s.get("bot_path"), (String) s.get("device_id"), (String) s.get("pool_id"), inputs, "schedule:" + sid, ip, 0, null, (String) s.get("run_as"), null);
    }

    public void setScheduleEnabled(User by, String sid, boolean en, String ip) {
        require(by, "schedules.manage", "manage schedules");
        Map<String, Object> s = scheduleRow(scheduleFor(by, sid, "run", "change this agent's schedules"));
        db.update("UPDATE schedules SET enabled = ?, next_run = ? WHERE id = ?", en, en ? nextWithChanges(s, now()) : null, sid);
        audit.record(by.username(), en ? "schedule.enable" : "schedule.disable", "schedule", sid, null, "ok", ip);
    }

    public void deleteSchedule(User by, String sid, String ip) {
        require(by, "schedules.manage", "manage schedules");
        scheduleFor(by, sid, "run", "delete this agent's schedules");
        if (db.update("DELETE FROM schedules WHERE id = ?", sid) == 0) throw notFound("Schedule");
        db.update("DELETE FROM schedule_run_changes WHERE schedule_id = ?", sid);
        audit.record(by.username(), "schedule.delete", "schedule", sid, null, "ok", ip);
    }

    /** What a schedule does with times it missed (One CommandCenter was down): run once for them (default), or skip them. */
    static final List<String> MISSED_RUNS = List.of("once", "skip");
    /** What a schedule does when its previous run is still queued or running: start another (default), or skip this time. */
    // run review S12: also keep one run waiting (the next due time waits for the run going, later ones fold into it), or stop the previous run
    static final List<String> OVERLAP = List.of("allow", "skip", "wait_one", "stop_previous");
    /** A due time later than this counts as missed (for missed_runs = skip); the clock looks every 15 s. */
    static final java.time.Duration MISSED_AFTER = java.time.Duration.ofMinutes(15);

    static String scheduleOption(Object v, List<String> allowed) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        String s = String.valueOf(v).trim().toLowerCase(Locale.ROOT);
        if (!allowed.contains(s)) throw new OoaException("CR.BAD_SCHEDULE", "Use one of " + String.join(", ", allowed) + ", not '" + v + "'", "Use one of the values the message lists.");
        return s.equals(allowed.get(0)) ? null : s;   // the default is kept as empty
    }

    /** Run review S10: skip the calendar's dates; also its weekend days; or move the run to the next or previous working day. */
    static final List<String> CALENDAR_ACTIONS = List.of("skip", "skip_weekend", "next", "previous");

    /**
     * Run review S10: a run due on a calendar day moves to the next or previous working day (same time of day), as a
     * moved run of the schedule, so Upcoming runs shows it. Returns the time it moved to, or null.
     */
    Instant moveForCalendar(Map<String, Object> s, Instant at) {
        String action = String.valueOf(s.get("calendar_action"));
        if (at == null || !(action.equals("next") || action.equals("previous")) || !platform.isHoliday(s, at)) return null;
        Instant to = platform.movedToWorkingDay(s, at, action.equals("next") ? 1 : -1);
        if (to == null || !to.isAfter(now())) return null;
        if (db.one("SELECT id FROM schedule_run_changes WHERE schedule_id = ? AND original_at = ?", s.get("id"), at) != null) return null;
        db.update("INSERT INTO schedule_run_changes (id, schedule_id, original_at, change_kind, new_at, reason, created_by, created) VALUES (?,?,?,?,?,?,?,?)",
                id("src"), s.get("id"), at, "move", to, "a day of the holiday calendar " + s.get("holiday_calendar"), "scheduler", now());
        audit.record("scheduler", "schedule.move_holiday", "schedule", (String) s.get("id"), Map.of("from", at.toString(), "to", to.toString()), "ok", null);
        return to;
    }

    /** Tries a failed start again at most this many times (S8). */
    static final int START_RETRIES = 3;

    /**
     * Run review S8: a start that failed is tried again after the schedule's retry minutes (up to 3 times, never past its
     * next regular time), and its owner is told in the task inbox when it asks to be (after the last try).
     */
    private void startFailed(Map<String, Object> s, Instant next, String why) {
        String sid = (String) s.get("id");
        int tries = s.get("start_retries") instanceof Number n ? n.intValue() : 0;
        Integer wait = s.get("start_retry_minutes") instanceof Number m && m.intValue() > 0 ? m.intValue() : null;
        if (wait != null && tries < START_RETRIES) {
            Instant again = now().plus(Duration.ofMinutes(wait));
            if (next == null || again.isBefore(next)) {
                db.update("UPDATE schedules SET next_run = ?, start_retries = ? WHERE id = ?", again, tries + 1, sid);
                audit.record("scheduler", "schedule.retry", "schedule", sid, Map.of("at", again.toString(), "try", tries + 1), "ok", null);
                return;
            }
        }
        db.update("UPDATE schedules SET start_retries = NULL WHERE id = ?", sid);
        if (Boolean.TRUE.equals(s.get("notify_failed")) || "1".equals(String.valueOf(s.get("notify_failed")))) {
            String task = id("task");
            String title = "Schedule " + s.get("name") + " could not start its run";
            db.update("INSERT INTO human_tasks (id, kind, title, description, assignee, status, created) VALUES (?,?,?,?,?,?,?)", task, "notification", title.length() > 200 ? title.substring(0, 200) : title,
                    (why.length() > 1500 ? why.substring(0, 1500) : why) + (tries > 0 ? " (tried " + (tries + 1) + " times)" : ""), "user:" + s.get("created_by"), "open", now());
            audit.record("scheduler", "task.create", "task", task, Map.of("kind", "notification", "schedule", sid), "ok", null);
        }
    }

    /** Run review S4: the latest time a schedule did not start a run, and why (shown beside its last run). */
    private void skipped(String sid, Instant due, String why) {
        db.update("UPDATE schedules SET last_skipped = ?, last_skip_reason = ? WHERE id = ?", due, why.length() > 300 ? why.substring(0, 300) : why, sid);
    }

    /**
     * Run review S5: an "every N minutes" schedule keeps its rhythm from the due time (it drifted later by the clock's
     * delay each time); times passed while nothing ran are stepped over, so one run makes up for them.
     */
    static Instant everyAfter(Map<String, Object> s, Instant due, Instant now) {
        Duration step = Duration.ofMinutes(((Number) s.get("every_minutes")).longValue());
        Instant n = due.plus(step);
        if (!n.isAfter(now)) n = n.plus(step.multipliedBy((Duration.between(n, now).toMillis() / step.toMillis()) + 1));
        return n;
    }

    /** Starts due schedules; runs carry the schedule creator as requester (so vault permissions follow that person). */
    @SuppressWarnings("unchecked")
    public int tickSchedules() {
        int started = 0;
        for (Map<String, Object> s : scheduleRows(db.query("SELECT * FROM schedules WHERE enabled = TRUE AND next_run <= ?", now()))) {
            Instant due = Instant.parse(s.get("next_run").toString());
            Instant next;
            boolean retrying = s.get("start_retries") instanceof Number rn && rn.intValue() > 0;
            // a retry time is not part of the rhythm: after it the regular times carry on (S8)
            try { next = "every".equals(s.get("kind")) && !retrying ? bounded(s, everyAfter(s, due, now())) : nextWithChanges(s, now()); }
            catch (RuntimeException e) {   // a rule that cannot be read stops this schedule only, not the others
                if (db.update("UPDATE schedules SET next_run = NULL WHERE id = ? AND next_run = ?", s.get("id"), due) == 1)
                    audit.record("scheduler", "schedule.fire", "schedule", (String) s.get("id"), "its timing cannot be read: " + e.getMessage(), "failed", null);
                continue;
            }
            // run review S10: a coming run on a calendar day moves to the previous working day while there is still time
            if ("previous".equals(s.get("calendar_action"))) { Instant earlier = moveForCalendar(s, next); if (earlier != null && earlier.isBefore(next)) next = nextWithChanges(s, now()); }
            // run review S4: claiming the due time moves next_run only; last_run is when a run really started
            if (db.update("UPDATE schedules SET next_run = ? WHERE id = ? AND next_run = ?", next, s.get("id"), due) != 1) continue;
            String sid = (String) s.get("id");
            // run review S6: the holiday is judged by the due time (a late catch-up after midnight is still the day it was due)
            if ("next".equals(s.get("calendar_action")) && platform.isHoliday(s, due)) {   // run review S10: to the next working day
                Instant later = moveForCalendar(s, due);
                if (later != null) {
                    if (next == null || later.isBefore(next)) db.update("UPDATE schedules SET next_run = ? WHERE id = ?", later, sid);
                    skipped(sid, due, "a day of " + s.get("holiday_calendar") + ": moved to " + later);
                    continue;
                }
            }
            if (platform.isHoliday(s, due)) { skipped(sid, due, "a holiday in " + s.get("holiday_calendar")); audit.record("scheduler", "schedule.skip_holiday", "schedule", sid, s.get("holiday_calendar"), "ok", null); continue; }
            // run review S12: keep one waiting: while a run of the schedule is going, the due time waits (later times fold into it)
            if ("wait_one".equals(s.get("overlap")) && count("SELECT COUNT(*) AS n FROM runs WHERE source = ? AND status IN ('queued', 'running', 'waiting_for_pool')", "schedule:" + sid) > 0) {
                db.update("UPDATE schedules SET next_run = ? WHERE id = ?", due, sid);
                continue;
            }
            Duration grace = s.get("missed_grace_minutes") instanceof Number gm && gm.intValue() > 0 ? Duration.ofMinutes(gm.intValue()) : MISSED_AFTER;
            if ("skip".equals(s.get("missed_runs")) && !"wait_one".equals(s.get("overlap")) && due.isBefore(now().minus(grace))) {
                skipped(sid, due, "missed while One CommandCenter was not running");
                audit.record("scheduler", "schedule.skip_missed", "schedule", sid, Map.of("due", due.toString()), "ok", null);
                continue;
            }
            if ("skip".equals(s.get("overlap")) && count("SELECT COUNT(*) AS n FROM runs WHERE source = ? AND status IN ('queued', 'running')", "schedule:" + sid) > 0) {
                skipped(sid, due, "the previous run was still going");
                audit.record("scheduler", "schedule.skip_overlap", "schedule", sid, "the previous run is still going", "ok", null);
                continue;
            }
            if ("stop_previous".equals(s.get("overlap"))) {   // run review S12: the previous run makes way for this one
                for (Map<String, Object> old : db.query("SELECT id, status FROM runs WHERE source = ? AND status IN ('queued', 'running', 'waiting_for_pool')", "schedule:" + sid)) {
                    if ("running".equals(old.get("status"))) db.update("UPDATE runs SET cancel_requested = TRUE WHERE id = ?", old.get("id"));
                    else db.update("UPDATE runs SET status = 'stopped', finished = ?, error = ? WHERE id = ? AND status = ?", now(),
                            JsonLite.write(Map.of("code", "RUN.CANCELLED", "message", "Stopped by its schedule: the next run started")), old.get("id"), old.get("status"));
                    audit.record("scheduler", "schedule.stop_previous", "schedule", sid, Map.of("run", String.valueOf(old.get("id"))), "ok", null);
                }
            }
            Map<String, Object> creator = db.one("SELECT role FROM users WHERE username = ? AND enabled = TRUE", s.get("created_by"));
            if (creator == null) {
                skipped(sid, due, "could not start: the owner " + s.get("created_by") + " is disabled or deleted");
                audit.record("scheduler", "schedule.fire", "schedule", sid, "owner " + s.get("created_by") + " is disabled or deleted", "failed", null);
                continue;
            }
            try {
                startRun((String) s.get("created_by"), (String) creator.get("role"), (String) s.get("bot_path"), (String) s.get("device_id"), (String) s.get("pool_id"),
                        (Map<String, Object>) JsonLite.parse((String) s.get("inputs")), "schedule:" + sid, null, s.get("priority") instanceof Number pr ? pr.intValue() : 0, null, (String) s.get("run_as"), null);
                db.update("UPDATE schedules SET last_run = ?, start_retries = NULL WHERE id = ?", now(), sid);
                started++;
            } catch (OoaException e) {
                skipped(sid, due, "could not start: " + e.getMessage());
                audit.record("scheduler", "schedule.fire", "schedule", sid, e.getMessage(), "failed", null);
                startFailed(s, next, e.getMessage());
            }
        }
        // one-run changes whose times have both passed are done with (the audit trail keeps them)
        Instant done = now().minus(Duration.ofHours(1));
        db.update("DELETE FROM schedule_run_changes WHERE original_at < ? AND (new_at IS NULL OR new_at < ?)", done, done);
        return started;
    }

    // ===================== triggers =====================

    public Map<String, Object> createTrigger(User by, Map<String, Object> t, String ip) { return db.saveAll(() -> createTriggerNow(by, t, ip)); }

    private Map<String, Object> createTriggerNow(User by, Map<String, Object> t, String ip) {
        require(by, "triggers.manage", "manage triggers");
        String kind = String.valueOf(t.get("kind"));
        TriggerKinds.kind(kind);
        Map<String, Object> config = TriggerKinds.validate(kind, t);
        // New email (any mail account): the account must be one the person may use; the trigger's rule says which emails
        Map<String, Object> mailAccount = kind.equals("mail") ? mailAccounts.requireUse(by, String.valueOf(config.get("mail_account"))) : null;
        if (mailAccount != null) { config.put("mail_account", mailAccount.get("id")); config.put("mail_account_name", mailAccount.get("name")); }
        // an Outlook trigger that signs in with Microsoft reads the mailbox with that person's access: only they may use it
        if (config.get("ms_signin") instanceof String signIn) config.put("ms_account", microsoft.accountFor(by, signIn));
        content(String.valueOf(t.get("bot_path")), "production");
        folders.require(by, String.valueOf(t.get("bot_path")), "run", "set triggers for agents");
        // run review S19: a runner, a pool (the runner, if given, is tried first), or the run-as person's default runner
        String trgDevice = t.get("device_id") instanceof String dv && !dv.isBlank() ? dv : null;
        String trgPool = t.get("pool_id") instanceof String pv && !pv.isBlank() ? pv : null;
        if (trgDevice != null && db.one("SELECT id FROM devices WHERE id = ?", trgDevice) == null) throw notFound("Runner");
        if (trgPool != null) { if (db.one("SELECT id FROM device_pools WHERE id = ?", trgPool) == null) throw notFound("Runner pool"); platform.requirePoolUse(by.username(), by.role(), trgPool); }
        if (trgDevice == null && TriggerKinds.KINDS.get(kind).where() == TriggerKinds.Where.RUNNER)
            throw new OoaException("CR.BAD_INPUT", "This trigger is checked on a runner: choose the runner", "Pick the runner that watches for the event.");
        String name = !t.containsKey("name") ? "Trigger" : t.get("name") instanceof String given ? given.trim() : "";
        if (name.isBlank() || name.length() > 200) throw new OoaException("CR.BAD_INPUT", "Trigger names have 1 to 200 characters");
        boolean folderKind = TriggerKinds.FOLDER_KINDS.contains(kind);
        String pattern = t.get("pattern") == null || String.valueOf(t.get("pattern")).isBlank() ? "*" : String.valueOf(t.get("pattern"));
        String tid = id("trg");
        String secret = kind.equals("webhook") ? Security.token(24) : null;
        db.update("INSERT INTO triggers (id, name, bot_path, device_id, kind, folder, pattern, secret_hash, enabled, created_by) VALUES (?,?,?,?,?,?,?,?,?,?)",
                tid, name, t.get("bot_path"), trgDevice, kind, folderKind ? String.valueOf(t.get("folder")).trim() : null, folderKind ? pattern : null,
                secret == null ? null : Security.sha256(secret), true, by.username());
        String runAs = t.get("run_as") instanceof String ra && !ra.isBlank() ? ra : null;
        if (runAs != null) { checkRunAs(runAs, false); runAsGrants.require(by.username(), by.role(), runAs); }
        db.update("UPDATE triggers SET config = ?, fire_count = 0, run_as = ?, pool_id = ? WHERE id = ?", JsonLite.write(config), runAs, trgPool, tid);
        triggerLimits(tid, t);
        if (mailAccount != null) {
            Map<String, Object> rule = new LinkedHashMap<>(Map.of("name", name, "target_kind", "trigger", "target", tid));
            if (t.get("conditions") != null) rule.put("conditions", t.get("conditions"));
            if (config.get("folder") != null) rule.put("folder", config.get("folder"));
            if (t.get("after_read") != null) rule.put("after_read", t.get("after_read"));
            mailRouter.saveRule(by, null, String.valueOf(mailAccount.get("id")), rule, ip);
        }
        audit.record(by.username(), "trigger.create", "trigger", tid, Map.of("kind", kind, "bot", t.get("bot_path")), "ok", ip);
        Map<String, Object> out = new LinkedHashMap<>(Map.of("id", tid));
        if (secret != null) { out.put("secret", secret); out.put("url", "/api/hooks/" + tid); }
        return out;
    }

    /** Triggers with their settings (vault references only, never secrets) and monitoring: last fired, fire count, last error. */
    public List<Map<String, Object>> triggers(User by) {
        require(by, "triggers.view", "view triggers");
        List<Map<String, Object>> out = new ArrayList<>();
        List<Object> sp = new ArrayList<>();
        String scope = folders.scopeClause(by, "view", "bot_path", sp);   // run review X1/S18: only triggers of agents the person may see
        // run review X5b: the waiting events of every trigger in one query (it was three queries per trigger)
        Map<String, Map<String, Long>> pendingOf = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT trigger_id, status, COUNT(*) AS n FROM trigger_pending GROUP BY trigger_id, status"))
            pendingOf.computeIfAbsent(String.valueOf(r.get("trigger_id")), k -> new HashMap<>()).put(String.valueOf(r.get("status")), ((Number) r.get("n")).longValue());
        for (Map<String, Object> t : db.query("SELECT id, name, bot_path, device_id, pool_id, kind, folder, pattern, enabled, created_by, run_as, config, last_fired, fire_count, last_error, "
                + "max_running, dedupe_minutes, dedupe_field, batch_seconds, active_from, active_to, time_zone, old_secret_until FROM triggers"
                + (scope == null ? "" : " WHERE " + scope) + " ORDER BY name", sp.toArray())) {
            Map<String, Object> m = new LinkedHashMap<>(t);
            m.put("config", TriggerKinds.publicConfig(TriggerPollers.config(t)));
            m.put("fire_count", t.get("fire_count") == null ? 0 : t.get("fire_count"));
            TriggerKinds.Kind k = TriggerKinds.KINDS.get(String.valueOf(t.get("kind")));
            m.put("evaluated_on", k == null ? "unknown" : k.where().name().toLowerCase(Locale.ROOT));
            m.put("windows_only", k != null && k.windowsOnly());
            m.put("status", !Boolean.TRUE.equals(t.get("enabled")) ? "paused" : t.get("last_error") != null ? "error" : "active");
            Map<String, Long> pc = pendingOf.getOrDefault((String) t.get("id"), Map.of());
            m.put("pending", pc.getOrDefault("retry", 0L));
            m.put("set_aside", pc.getOrDefault("dead", 0L));
            m.put("held", pc.getOrDefault("held", 0L) + pc.getOrDefault("batch", 0L));
            if (t.get("old_secret_until") != null && !instant(t.get("old_secret_until")).isAfter(now())) m.remove("old_secret_until");
            out.add(m);
        }
        return out;
    }

    static String triggerHealth(Map<String, Object> t) {
        return "error".equals(t.get("status")) || t.get("last_error") != null ? "error" : Boolean.TRUE.equals(t.get("enabled")) ? "listening" : "paused";
    }

    private static final Map<String, java.util.function.Function<Map<String, Object>, Comparable<?>>> TRIGGER_SORT = Map.of(
            "name", t -> String.valueOf(t.get("name")).toLowerCase(Locale.ROOT),
            "agent", t -> String.valueOf(t.get("bot_path")).toLowerCase(Locale.ROOT),
            "kind", t -> String.valueOf(t.get("kind")),
            "health", ControlRoom::triggerHealth,
            "fired", t -> t.get("last_fired") == null ? "" : String.valueOf(t.get("last_fired")),
            "count", t -> ((Number) t.getOrDefault("fire_count", 0)).longValue(),
            "owner", t -> String.valueOf(t.getOrDefault("created_by", "")).toLowerCase(Locale.ROOT));

    /**
     * Run review X5b: the Triggers list searched (name, agent, event, settings), filtered (where: server or runner;
     * health: listening, paused, error; kind), sorted and paged on the server; group (kind, agent, health) sorts by the
     * group first. Returns the page, the total that match, the counts of all, listening and error, and the events used.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public Map<String, Object> triggersPage(User by, Map<String, String> q) {
        List<Map<String, Object>> all = triggers(by);
        String text = q.getOrDefault("q", "").strip().toLowerCase(Locale.ROOT), where = q.getOrDefault("where", "");
        Set<String> health = new HashSet<>(csv(q.get("health"))), kind = new HashSet<>(csv(q.get("kind")));
        List<Map<String, Object>> f = new ArrayList<>();
        for (Map<String, Object> t : all) {
            if (!text.isEmpty() && !(t.get("name") + " " + t.get("bot_path") + " " + t.get("kind") + " " + String.valueOf(t.get("kind")).replace('_', ' ') + " "
                    + t.getOrDefault("folder", "") + " " + t.getOrDefault("pattern", "") + " " + t.getOrDefault("config", "")).toLowerCase(Locale.ROOT).contains(text)) continue;
            if (!where.isBlank() && !where.equals(t.get("evaluated_on"))) continue;
            if (!health.isEmpty() && !health.contains(triggerHealth(t))) continue;
            if (!kind.isEmpty() && !kind.contains(String.valueOf(t.get("kind")))) continue;
            f.add(t);
        }
        String sort = q.getOrDefault("sort", "");
        boolean desc = sort.startsWith("-");
        var key = TRIGGER_SORT.getOrDefault(desc ? sort.substring(1) : sort, TRIGGER_SORT.get("name"));
        Comparator<Map<String, Object>> c = Comparator.comparing(t -> (Comparable) key.apply(t));
        c = (desc ? c.reversed() : c).thenComparing(t -> String.valueOf(t.get("name")).toLowerCase(Locale.ROOT));
        var groupKey = TRIGGER_SORT.get(q.getOrDefault("group", ""));
        if (groupKey != null && Set.of("kind", "agent", "health").contains(q.get("group"))) c = Comparator.comparing((Map<String, Object> t) -> (Comparable) groupKey.apply(t)).thenComparing(c);
        f.sort(c);
        Map<String, Object> out = new LinkedHashMap<>(page("triggers", f, q));
        out.put("all", all.size());
        out.put("listening", all.stream().filter(t -> "listening".equals(triggerHealth(t))).count());
        out.put("errors", all.stream().filter(t -> "error".equals(triggerHealth(t))).count());
        out.put("kinds", all.stream().map(t -> String.valueOf(t.get("kind"))).distinct().sorted().toList());
        return out;
    }

    /** Run review S15: a trigger's events whose run could not start: waiting to try again (retry) or set aside (dead); no event data. */
    public List<Map<String, Object>> triggerPending(User by, String tid) {
        require(by, "triggers.view", "view triggers");
        triggerFor(by, tid, "view", "see this trigger's history");
        return db.query("SELECT id, created, attempts, next_try, last_error, status, source FROM trigger_pending WHERE trigger_id = ? ORDER BY created DESC LIMIT 500", tid);
    }

    /** Try a kept event again now (it goes back to the retry list), or discard it. */
    public Map<String, Object> actOnTriggerPending(User by, String tid, String pid, String action, String ip) {
        require(by, "triggers.manage", "manage triggers");
        triggerFor(by, tid, "run", "start this agent's runs");
        if (db.one("SELECT id FROM trigger_pending WHERE id = ? AND trigger_id = ?", pid, tid) == null) throw notFound("Kept event");
        boolean started = false;
        switch (action) {
            case "retry" -> {
                db.update("UPDATE trigger_pending SET status = 'retry', attempts = 0 WHERE id = ?", pid);
                started = triggerPollers.retryNow(pid);
            }
            case "discard" -> db.update("DELETE FROM trigger_pending WHERE id = ?", pid);
            default -> throw new OoaException("CR.BAD_INPUT", "The action is retry or discard");
        }
        audit.record(by.username(), "trigger.pending_" + action, "trigger", tid, Map.of("event", pid), "ok", ip);
        return Map.of("ok", true, "started", started);
    }

    /** Run review S16/X1: Check now, by a person who may run the trigger's agent. */
    public Map<String, Object> checkTriggerNow(User by, String tid) {
        require(by, "triggers.manage", "manage triggers");
        triggerFor(by, tid, "run", "check this agent's triggers");
        return triggerPollers.pollNow(tid);
    }

    public Map<String, Object> trigger(User by, String tid) {
        return triggers(by).stream().filter(t -> tid.equals(t.get("id"))).findFirst().orElseThrow(() -> notFound("Trigger"));
    }

    /** Rename a trigger, hand it to another owner (whose permissions it fires with), or set the user its runs run as. */
    public void updateTrigger(User by, String tid, Map<String, Object> changes, String ip) { db.saveAll(() -> { updateTriggerNow(by, tid, changes, ip); return null; }); }

    private void updateTriggerNow(User by, String tid, Map<String, Object> changes, String ip) {
        require(by, "triggers.manage", "manage triggers");
        Map<String, Object> row = triggerFor(by, tid, "run", "change this agent's triggers");
        // run review S17: every change is checked before any is saved
        String newOwner = changes.get("owner") instanceof String o && !o.equals(row.get("created_by")) ? o : null;
        String newRunAs = changes.containsKey("run_as") ? (changes.get("run_as") instanceof String r && !r.isBlank() ? r : null) : (String) row.get("run_as");
        if (changes.containsKey("run_as") && newRunAs != null) { checkRunAs(newRunAs, false); runAsGrants.require(by.username(), by.role(), newRunAs); }
        if (newOwner != null) checkNewOwner(by, newOwner, (String) row.get("bot_path"), newRunAs);
        else if (changes.containsKey("run_as") && newRunAs != null) runAsGrants.require(String.valueOf(row.get("created_by")), roleOf(String.valueOf(row.get("created_by"))), newRunAs);
        if (changes.get("name") instanceof String n) {
            if (n.isBlank() || n.length() > 200) throw new OoaException("CR.BAD_INPUT", "Trigger names have 1 to 200 characters");
            db.update("UPDATE triggers SET name = ? WHERE id = ?", n.trim(), tid);
        }
        if (newOwner != null) db.update("UPDATE triggers SET created_by = ? WHERE id = ?", newOwner, tid);
        if (changes.containsKey("run_as")) db.update("UPDATE triggers SET run_as = ? WHERE id = ?", newRunAs, tid);
        if (changes.containsKey("pool_id") || changes.containsKey("device_id")) {   // run review S19
            String dv = changes.containsKey("device_id") ? (changes.get("device_id") instanceof String d && !d.isBlank() ? d : null) : (String) row.get("device_id");
            String pv = changes.containsKey("pool_id") ? (changes.get("pool_id") instanceof String p && !p.isBlank() ? p : null) : (String) row.get("pool_id");
            if (dv != null && db.one("SELECT id FROM devices WHERE id = ?", dv) == null) throw notFound("Runner");
            if (pv != null) { if (db.one("SELECT id FROM device_pools WHERE id = ?", pv) == null) throw notFound("Runner pool"); platform.requirePoolUse(by.username(), by.role(), pv); }
            TriggerKinds.Kind k = TriggerKinds.KINDS.get(String.valueOf(row.get("kind")));
            if (dv == null && k != null && k.where() == TriggerKinds.Where.RUNNER) throw new OoaException("CR.BAD_INPUT", "This trigger is checked on a runner: choose the runner");
            db.update("UPDATE triggers SET device_id = ?, pool_id = ? WHERE id = ?", dv, pv, tid);
        }
        triggerLimits(tid, changes);   // run review S21
        triggerSettings(by, tid, row, changes, ip);   // run review S23
        Map<String, Object> said = new LinkedHashMap<>(changes);
        if (said.get("config") instanceof Map<?, ?> c) said.put("config", new ArrayList<>(c.keySet().stream().map(String::valueOf).toList()));   // names: values are in trigger.change
        audit.record(by.username(), "trigger.update", "trigger", tid, said, "ok", ip);
    }

    /**
     * Run review S23: a trigger's event settings change in place (they were changed by deleting and creating it again,
     * losing its history and webhook address), checked as for a new trigger, with an audit of the old and new settings
     * (vault references only, never secrets). A New email trigger's rule changes in Mail accounts.
     */
    @SuppressWarnings("unchecked")
    private void triggerSettings(User by, String tid, Map<String, Object> row, Map<String, Object> changes, String ip) {
        if (!(changes.get("config") instanceof Map<?, ?> cfg) || cfg.isEmpty()) return;
        String kind = String.valueOf(row.get("kind"));
        if (kind.equals("mail")) throw new OoaException("CR.BAD_INPUT", "A New email trigger's rule is changed in Mail accounts, under its rules");
        Map<String, Object> old = TriggerPollers.config(row);
        Map<String, Object> body = new LinkedHashMap<>(old);
        boolean folderKind = TriggerKinds.FOLDER_KINDS.contains(kind);
        if (folderKind) { body.put("folder", row.get("folder")); body.put("pattern", row.get("pattern")); }
        body.putAll((Map<String, Object>) cfg);
        Map<String, Object> config = TriggerKinds.validate(kind, body);
        for (String keep : List.of("ms_account", "mail_account", "mail_account_name")) if (!config.containsKey(keep) && old.containsKey(keep)) config.put(keep, old.get(keep));
        if (config.get("ms_signin") instanceof String signIn && !signIn.equals(old.get("ms_signin"))) config.put("ms_account", microsoft.accountFor(by, signIn));
        String folder = folderKind ? String.valueOf(body.get("folder")).trim() : null;
        String pattern = folderKind ? (body.get("pattern") == null || String.valueOf(body.get("pattern")).isBlank() ? "*" : String.valueOf(body.get("pattern"))) : null;
        db.update("UPDATE triggers SET config = ?, folder = ?, pattern = ? WHERE id = ?", JsonLite.write(config), folder, pattern, tid);
        Map<String, Object> was = new LinkedHashMap<>(TriggerKinds.publicConfig(old)), now = new LinkedHashMap<>(TriggerKinds.publicConfig(config));
        if (folderKind) { was.put("folder", row.get("folder")); was.put("pattern", row.get("pattern")); now.put("folder", folder); now.put("pattern", pattern); }
        audit.record(by.username(), "trigger.change", "trigger", tid, Map.of("was", was, "now", now), "ok", ip);
        triggerPollers.reset(tid);   // the new settings are read at the next check
    }

    /** Run review S24: several triggers at once: pause, resume, delete or hand to another owner; a result for each. */
    public Map<String, Object> bulkTriggers(User by, Map<String, Object> b, String ip) {
        require(by, "triggers.manage", "manage triggers");
        List<String> ids = csv(b.get("ids"));
        if (ids.isEmpty() || ids.size() > 500) throw new OoaException("CR.BAD_INPUT", "Give 1 to 500 trigger ids");
        String action = String.valueOf(b.get("action"));
        if (!List.of("enable", "disable", "delete", "owner").contains(action)) throw new OoaException("CR.BAD_INPUT", "The action is enable, disable, delete or owner");
        String owner = b.get("owner") instanceof String o && !o.isBlank() ? o : null;
        if (action.equals("owner") && owner == null) throw new OoaException("CR.BAD_INPUT", "Give the new owner");
        List<Map<String, Object>> results = new ArrayList<>();
        int n = 0;
        for (String id : ids) {
            Map<String, Object> r = new LinkedHashMap<>(Map.of("id", id));
            try {
                Map<String, Object> t = triggerFor(by, id, "run", "change this agent's triggers");
                r.put("name", t.get("name"));
                switch (action) {
                    case "enable", "disable" -> setTriggerEnabled(by, id, action.equals("enable"), ip);
                    case "delete" -> deleteTrigger(by, id, ip);
                    default -> updateTrigger(by, id, new HashMap<>(Map.of("owner", owner)), ip);
                }
                r.put("ok", true); n++;
            } catch (OoaException e) { r.put("ok", false); r.put("error", e.getMessage()); }
            results.add(r);
        }
        audit.record(by.username(), "trigger.bulk_" + action, "trigger", null, Map.of("ids", ids, "changed", n), "ok", ip);
        return Map.of("changed", n, "results", results);
    }

    /** Pause (false) or resume (true) a trigger; resuming clears the last error and polls again soon. */
    public void setTriggerEnabled(User by, String tid, boolean en, String ip) {
        require(by, "triggers.manage", "manage triggers");
        triggerFor(by, tid, "run", "pause or resume this agent's triggers");
        if (db.update("UPDATE triggers SET enabled = ? WHERE id = ?", en, tid) == 0) throw notFound("Trigger");
        if (en) { db.update("UPDATE triggers SET last_error = NULL WHERE id = ?", tid); triggerPollers.reset(tid); }
        audit.record(by.username(), en ? "trigger.enable" : "trigger.disable", "trigger", tid, null, "ok", ip);
    }

    public void deleteTrigger(User by, String tid, String ip) {
        require(by, "triggers.manage", "manage triggers");
        triggerFor(by, tid, "run", "delete this agent's triggers");
        if (db.update("DELETE FROM triggers WHERE id = ?", tid) == 0) throw notFound("Trigger");
        db.update("DELETE FROM trigger_firings WHERE trigger_id = ?", tid);   // its history goes with it (Phase 3.9)
        db.update("DELETE FROM trigger_pending WHERE trigger_id = ?", tid);
        mailRouter.forgetTarget("trigger", tid);   // its mail rule, if it was a New email (any mail account) trigger
        audit.record(by.username(), "trigger.delete", "trigger", tid, null, "ok", ip);
    }

    /** The names of an agent's inputs (variables with direction input or in_out): only these are passed to a run started for an event. */
    @SuppressWarnings("unchecked")
    static Set<String> declaredInputs(Map<String, Object> flow) {
        Set<String> declared = new HashSet<>();
        for (Object v : (List<Object>) flow.getOrDefault("variables", List.of()))
            if (v instanceof Map<?, ?> m && java.util.Arrays.asList("input", "in_out").contains(m.get("direction"))) declared.add(String.valueOf(m.get("name")));
        return declared;
    }

    /** Starts the trigger's agent with the event values it declares as inputs, and records the firing (or why it failed). */
    @SuppressWarnings("unchecked")
    public Map<String, Object> fireTrigger(Map<String, Object> t, Map<String, Object> event, String source, String ip) {
        return fireTrigger(t, event, source, ip, false);
    }

    /** Run review S21: the trigger's limits, checked before a run starts; null when the run may start now. */
    Map<String, Object> triggerGate(Map<String, Object> t, Map<String, Object> event, String source, boolean fromBatch) {
        String tid = (String) t.get("id");
        // duplicates: the same value of the field (or the same event) within the minutes is ignored
        if (t.get("dedupe_minutes") instanceof Number dm && dm.intValue() > 0) {
            String key = dedupeKey(t, event);
            if (db.one("SELECT id FROM trigger_firings WHERE trigger_id = ? AND dedupe_key = ? AND fired > ? AND outcome IN ('started', 'held')",
                    tid, key, now().minus(Duration.ofMinutes(dm.intValue()))) != null) {
                recordFiring(t, "duplicate", null, source, "the same event came within " + dm.intValue() + " minutes", key);
                return Map.of("duplicate", true);
            }
        }
        // active hours: outside them the event waits for the next start of the hours
        Instant opens = triggerOpens(t, now());
        if (opens != null) {
            triggerPollers.hold(t, event, source, "outside the trigger's active hours", opens, "held");
            recordFiring(t, "held", null, source, "held until " + opens, dedupeKeyOrNull(t, event));
            return Map.of("held_until", opens.toString());
        }
        // batching: events within the seconds start one run, with every event in the input "events"
        if (!fromBatch && t.get("batch_seconds") instanceof Number bs && bs.intValue() > 0) {
            Map<String, Object> open = db.one("SELECT next_try FROM trigger_pending WHERE trigger_id = ? AND status = 'batch' ORDER BY next_try LIMIT 1", tid);
            Instant due = open != null ? instant(open.get("next_try"))
                : now().plusSeconds(bs.intValue());
            triggerPollers.hold(t, event, source, "gathered for one run", due, "batch");
            recordFiring(t, "held", null, source, "gathered into the run at " + due, dedupeKeyOrNull(t, event));
            return Map.of("batched_until", due.toString());
        }
        // at most this many of its runs at once: the event waits a minute and tries again
        if (t.get("max_running") instanceof Number mr && mr.intValue() > 0
                && count("SELECT COUNT(*) AS n FROM trigger_firings f JOIN runs r ON r.id = f.run_id WHERE f.trigger_id = ? AND r.status IN ('queued', 'running')", tid) >= mr.intValue()) {
            triggerPollers.hold(t, event, source, mr.intValue() + " of its runs are going", now().plus(Duration.ofMinutes(1)), "held");
            recordFiring(t, "held", null, source, "waiting: " + mr.intValue() + " of its runs are going", dedupeKeyOrNull(t, event));
            return Map.of("held_until", now().plus(Duration.ofMinutes(1)).toString());
        }
        return null;
    }

    private String dedupeKeyOrNull(Map<String, Object> t, Map<String, Object> event) {
        return t.get("dedupe_minutes") instanceof Number dm && dm.intValue() > 0 ? dedupeKey(t, event) : null;
    }

    /** The hash of the event's dedupe field (or of the whole event): only the hash is kept. */
    static String dedupeKey(Map<String, Object> t, Map<String, Object> event) {
        Object f = t.get("dedupe_field");
        Object v = f != null && !String.valueOf(f).isBlank() ? valueAt(event, String.valueOf(f)) : event;
        return Security.sha256(JsonLite.write(v == null ? "" : v));
    }

    /** A value of the event by a dotted path (payload.order.id), or null. */
    @SuppressWarnings("unchecked")
    static Object valueAt(Object x, String path) {
        for (String part : path.split("\\.")) { if (!(x instanceof Map<?, ?> m)) return null; x = ((Map<String, Object>) m).get(part); }
        return x;
    }

    /** Run review S21: when the trigger's active hours next open, or null when they are open now (or not set). */
    static Instant triggerOpens(Map<String, Object> t, Instant at) {
        Object from = t.get("active_from"), to = t.get("active_to");
        if (from == null || to == null || String.valueOf(from).isBlank() || String.valueOf(to).isBlank()) return null;
        ZoneId zone;
        try { zone = ZoneId.of(t.get("time_zone") == null || String.valueOf(t.get("time_zone")).isBlank() ? "UTC" : String.valueOf(t.get("time_zone"))); } catch (RuntimeException e) { zone = ZoneOffset.UTC; }
        ZonedDateTime z = at.atZone(zone);
        LocalTime f = LocalTime.parse(String.valueOf(from)), e = LocalTime.parse(String.valueOf(to)), now = z.toLocalTime();
        boolean open = f.isBefore(e) ? !now.isBefore(f) && now.isBefore(e) : !now.isBefore(f) || now.isBefore(e);
        if (open) return null;
        ZonedDateTime next = z.with(f);
        if (!next.isAfter(z)) next = next.plusDays(1);
        return next.toInstant();
    }

    /** Run review S21/S19: saves the trigger's limits from the keys given; each is checked. */
    void triggerLimits(String tid, Map<String, Object> b) {
        if (b.containsKey("max_running")) db.update("UPDATE triggers SET max_running = ? WHERE id = ?", boundedInt(b.get("max_running"), 0, 100, "At most this many runs at once"), tid);
        if (b.containsKey("dedupe_minutes")) db.update("UPDATE triggers SET dedupe_minutes = ? WHERE id = ?", boundedInt(b.get("dedupe_minutes"), 0, 10080, "Ignore the same event for (minutes)"), tid);
        if (b.containsKey("dedupe_field")) {
            String f = b.get("dedupe_field") instanceof String s && !s.isBlank() ? s.trim() : null;
            if (f != null && !f.matches("^[A-Za-z0-9_.-]{1,120}$")) throw new OoaException("CR.BAD_INPUT", "The field is a name or a dotted path, as payload.id");
            db.update("UPDATE triggers SET dedupe_field = ? WHERE id = ?", f, tid);
        }
        if (b.containsKey("batch_seconds")) db.update("UPDATE triggers SET batch_seconds = ? WHERE id = ?", boundedInt(b.get("batch_seconds"), 0, 3600, "Gather events for (seconds)"), tid);
        if (b.containsKey("active_from") || b.containsKey("active_to")) {
            String f = b.get("active_from") instanceof String s && !s.isBlank() ? s : null, e = b.get("active_to") instanceof String s2 && !s2.isBlank() ? s2 : null;
            if ((f == null) != (e == null)) throw new OoaException("CR.BAD_INPUT", "Give both the start and the end of the active hours, or neither");
            for (String x : new String[] {f, e}) if (x != null && !x.matches("^([01]\\d|2[0-3]):[0-5]\\d$")) throw new OoaException("CR.BAD_INPUT", "Active hours are HH:MM");
            if (f != null && f.equals(e)) throw new OoaException("CR.BAD_INPUT", "The active hours start and end at different times");
            db.update("UPDATE triggers SET active_from = ?, active_to = ? WHERE id = ?", f, e, tid);
        }
        if (b.containsKey("time_zone")) {
            String z = b.get("time_zone") instanceof String s && !s.isBlank() ? s.trim() : null;
            if (z != null) try { ZoneId.of(z); } catch (RuntimeException e) { throw new OoaException("CR.BAD_INPUT", "Unknown time zone: " + z); }
            db.update("UPDATE triggers SET time_zone = ? WHERE id = ?", z, tid);
        }
    }

    private static Integer boundedInt(Object v, int min, int max, String what) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        int n;
        try { n = v instanceof Number x ? x.intValue() : Integer.parseInt(String.valueOf(v).trim()); } catch (NumberFormatException e) { throw new OoaException("CR.BAD_INPUT", what + ": a whole number"); }
        if (n < min || n > max) throw new OoaException("CR.BAD_INPUT", what + ": " + min + " to " + max);
        return n == 0 ? null : n;
    }

    /** Run review S22: a new webhook secret; the old one keeps working for the hours given (0 to 168), so senders can change over. */
    public Map<String, Object> replaceWebhookSecret(User by, String tid, int overlapHours, String ip) {
        require(by, "triggers.manage", "manage triggers");
        Map<String, Object> row = triggerFor(by, tid, "run", "change this agent's triggers");
        if (!"webhook".equals(row.get("kind"))) throw new OoaException("CR.BAD_INPUT", "Only webhook triggers have a secret");
        if (overlapHours < 0 || overlapHours > 168) throw new OoaException("CR.BAD_INPUT", "The old secret keeps working for 0 to 168 hours");
        String secret = Security.token(24);
        Map<String, Object> cur = db.one("SELECT secret_hash FROM triggers WHERE id = ?", tid);
        db.update("UPDATE triggers SET secret_hash = ?, old_secret_hash = ?, old_secret_until = ? WHERE id = ?", Security.sha256(secret),
                overlapHours == 0 ? null : cur.get("secret_hash"), overlapHours == 0 ? null : now().plus(Duration.ofHours(overlapHours)), tid);
        audit.record(by.username(), "trigger.secret_replace", "trigger", tid, Map.of("old_works_hours", overlapHours), "ok", ip);
        Map<String, Object> out = new LinkedHashMap<>(Map.of("secret", secret, "url", "/api/hooks/" + tid));
        if (overlapHours > 0) out.put("old_until", now().plus(Duration.ofHours(overlapHours)).toString());
        return out;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> fireTrigger(Map<String, Object> t, Map<String, Object> event, String source, String ip, boolean fromBatch) {
        Map<String, Object> gated = triggerGate(t, event, source, fromBatch);
        if (gated != null) return gated;
        try {
            Map<String, Object> flow = (Map<String, Object>) content((String) t.get("bot_path"), "production").get("flow");
            Set<String> declared = declaredInputs(flow);
            Map<String, Object> in = new LinkedHashMap<>();
            event.forEach((k, v) -> { if (declared.contains(k)) in.put(k, v); });
            Map<String, Object> creator = db.one("SELECT role FROM users WHERE username = ? AND enabled = TRUE", t.get("created_by"));
            String role = creator == null ? "viewer" : (String) creator.get("role");
            String dv = (String) t.get("device_id"), pv = (String) t.get("pool_id");
            Map<String, Object> r;
            try {
                r = startRun((String) t.get("created_by"), role, (String) t.get("bot_path"), dv, dv == null ? pv : null, in, source, ip, 0, null, (String) t.get("run_as"), null);
            } catch (OoaException first) {
                // run review S19: the runner is off or disabled: the pool takes the run instead
                if (dv == null || pv == null || !Set.of("CR.RUNNER_OFFLINE", "CR.DEVICE_DISABLED", "CR.LICENSE_REQUIRED").contains(first.code())) throw first;
                r = startRun((String) t.get("created_by"), role, (String) t.get("bot_path"), null, pv, in, source, ip, 0, null, (String) t.get("run_as"), null);
                audit.record("trigger", "trigger.failover", "trigger", (String) t.get("id"), Map.of("runner", dv, "pool", pv, "why", first.code()), "ok", ip);
            }
            db.update("UPDATE triggers SET last_fired = ?, fire_count = COALESCE(fire_count, 0) + 1, last_error = NULL WHERE id = ?", now(), t.get("id"));
            recordFiring(t, "started", (String) r.get("run_id"), source, null, dedupeKeyOrNull(t, event));
            return r;
        } catch (OoaException e) {
            String msg = e.getMessage() == null ? e.code() : e.getMessage();
            db.update("UPDATE triggers SET last_error = ? WHERE id = ?", msg.length() > 1900 ? msg.substring(0, 1900) : msg, t.get("id"));
            recordFiring(t, "failed", null, source, msg);
            audit.record("trigger", "trigger.fire", "trigger", (String) t.get("id"), Map.of("source", String.valueOf(source), "error", msg), "failed", ip);
            throw e;
        }
    }

    /** One row of a trigger's history (Phase 3.9): when it fired and whether the run started; the event data is not kept. */
    private void recordFiring(Map<String, Object> t, String outcome, String runId, String source, String detail) { recordFiring(t, outcome, runId, source, detail, null); }

    private void recordFiring(Map<String, Object> t, String outcome, String runId, String source, String detail, String dedupeKey) {
        db.update("INSERT INTO trigger_firings (id, trigger_id, fired, outcome, run_id, source, detail, dedupe_key) VALUES (?,?,?,?,?,?,?,?)", id("tfr"), t.get("id"), now(), outcome, runId,
                source == null ? null : source.length() > 60 ? source.substring(0, 60) : source, detail == null ? null : detail.length() > 2000 ? detail.substring(0, 2000) : detail, dedupeKey);
    }

    /**
     * A trigger's history (Phase 3.9), newest first: when it fired, whether its run started (with the run's status, end
     * and duration) or why it could not start. Counts cover the days the history is kept (trigger_history_retention_days).
     */
    public Map<String, Object> triggerHistory(User by, String tid, Map<String, String> q) {
        require(by, "triggers.view", "view triggers");
        triggerFor(by, tid, "view", "see this trigger's history");
        int limit = Math.max(1, Math.min(200, intOr(q.get("limit"), 50))), offset = Math.max(0, intOr(q.get("offset"), 0));
        String outcome = q.get("outcome");
        if (outcome != null && !outcome.isBlank() && !List.of("started", "failed", "held", "duplicate").contains(outcome))
            throw new OoaException("CR.BAD_INPUT", "Outcome is started, failed, held or duplicate", "Leave it out for every firing.");
        boolean byOutcome = outcome != null && !outcome.isBlank();
        List<Object> args = new ArrayList<>(List.of(tid));
        if (byOutcome) args.add(outcome);
        String where = "f.trigger_id = ?" + (byOutcome ? " AND f.outcome = ?" : "");
        long total = count("SELECT COUNT(*) AS n FROM trigger_firings f WHERE " + where, args.toArray());
        List<Object> page = new ArrayList<>(args);
        page.add(limit); page.add(offset);
        // the run's status, end and duration joined (a run removed by its own retention leaves them empty)
        List<Map<String, Object>> rows = db.query("SELECT f.id, f.fired, f.outcome, f.run_id, f.source, f.detail, r.status AS run_status, r.finished AS run_finished, r.duration_ms "
                + "FROM trigger_firings f LEFT JOIN runs r ON r.id = f.run_id WHERE " + where + " ORDER BY f.fired DESC, f.id DESC LIMIT ? OFFSET ?", page.toArray());
        // started and failed in the days kept (0 = kept always: every firing), in one query
        int days = platform.intSetting("trigger_history_retention_days");
        Instant since = days > 0 ? now().minus(Duration.ofDays(days)) : Instant.EPOCH;
        Map<String, Object> n = db.one("SELECT SUM(CASE WHEN outcome = 'started' THEN 1 ELSE 0 END) AS started, SUM(CASE WHEN outcome = 'failed' THEN 1 ELSE 0 END) AS failed "
                + "FROM trigger_firings WHERE trigger_id = ? AND fired >= ?", tid, since);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("firings", rows);
        out.put("total", total);
        out.put("started", n == null || n.get("started") == null ? 0L : ((Number) n.get("started")).longValue());
        out.put("failed", n == null || n.get("failed") == null ? 0L : ((Number) n.get("failed")).longValue());
        out.put("days", days);
        return out;
    }

    public Map<String, Object> webhook(String tid, String secret, Object payload, String ip) {
        Map<String, Object> t = db.one("SELECT * FROM triggers WHERE id = ? AND kind = 'webhook'", tid);
        if (t == null || !Security.constantEquals(secret == null ? "" : Security.sha256(secret), (String) t.get("secret_hash"))) {
            audit.record("webhook", "trigger.fire", "trigger", tid, null, "denied", ip);
            throw new OoaException("CR.FORBIDDEN", "Unknown webhook or wrong secret", "Check the webhook's address and secret in Run > Triggers; copy them again if the secret was replaced.");
        }
        if (!Boolean.TRUE.equals(t.get("enabled"))) throw new OoaException("CR.TRIGGER_DISABLED", "This webhook is disabled", "Enable the trigger in Run > Triggers.");
        return fireTrigger(t, payload == null ? Map.of() : Map.of("payload", payload), "webhook:" + tid, ip);
    }

    /**
     * A webhook call as it came (G6): the body in any content type, the headers (looked up by name, any case). An
     * address check is answered with its challenge; a signed webhook needs no X-OOA-Secret header (a wrong one is still
     * refused); the required header is checked; mapped payload values become agent inputs of their own.
     */
    public com.oneofficeautomation.controlroom.runs.Webhooks.Reply webhook(String tid, java.util.function.Function<String, String> header, byte[] raw, String contentType, String ip) {
        Map<String, Object> t = db.one("SELECT * FROM triggers WHERE id = ? AND kind = 'webhook'", tid);
        String secret = header.apply("X-OOA-Secret");
        if (t == null) {
            audit.record("webhook", "trigger.fire", "trigger", tid, null, "denied", ip);
            throw new OoaException("CR.FORBIDDEN", "Unknown webhook or wrong secret", "Check the webhook's address and secret in Run > Triggers; copy them again if the secret was replaced.");
        }
        Map<String, Object> cfg = TriggerPollers.config(t);
        Object payload = com.oneofficeautomation.controlroom.runs.Webhooks.payload(raw, contentType);
        String challenge = com.oneofficeautomation.controlroom.runs.Webhooks.challenge(cfg, payload);
        if (challenge != null) {   // the sender checks the address before it sends events: nothing starts
            audit.record("webhook", "trigger.challenge", "trigger", tid, null, "ok", ip);
            return new com.oneofficeautomation.controlroom.runs.Webhooks.Reply(200, Map.of("challenge", challenge));
        }
        boolean secretOk = secret != null && (Security.constantEquals(Security.sha256(secret), (String) t.get("secret_hash"))
                || t.get("old_secret_hash") != null && t.get("old_secret_until") != null && instant(t.get("old_secret_until")).isAfter(now())
                    && Security.constantEquals(Security.sha256(secret), (String) t.get("old_secret_hash")));   // run review S22
        if (secret != null ? !secretOk : !com.oneofficeautomation.controlroom.runs.Webhooks.signed(cfg)) {
            audit.record("webhook", "trigger.fire", "trigger", tid, null, "denied", ip);
            throw new OoaException("CR.FORBIDDEN", "Unknown webhook or wrong secret", "Check the webhook's address and secret in Run > Triggers; copy them again if the secret was replaced.");
        }
        try { com.oneofficeautomation.controlroom.runs.Webhooks.check(cfg, header, raw, ref -> triggerPollers.triggerSecret(t, ref)); }
        catch (OoaException e) { audit.record("webhook", "trigger.fire", "trigger", tid, Map.of("reason", String.valueOf(e.getMessage())), "denied", ip); throw e; }
        if (!Boolean.TRUE.equals(t.get("enabled"))) throw new OoaException("CR.TRIGGER_DISABLED", "This webhook is disabled", "Enable the trigger in Run > Triggers.");
        Map<String, Object> in = new LinkedHashMap<>();
        in.put("payload", payload);
        in.putAll(com.oneofficeautomation.controlroom.runs.Webhooks.inputs(cfg, payload));
        return new com.oneofficeautomation.controlroom.runs.Webhooks.Reply(202, fireTrigger(t, in, "webhook:" + tid, ip));
    }

    public Map<String, Object> fileFired(Map<String, Object> d, String tid, String file) {
        return localFired(d, tid, Map.of("path", String.valueOf(file)));
    }

    /**
     * A runner reports a local event (file or folder, window, process, service, hotkey, key press, click) for one of its
     * triggers. The agent receives trigger_event (all details) and, by kind, trigger_file, trigger_window,
     * trigger_process, trigger_service, trigger_hotkey, trigger_key (the configured key) or trigger_click (the clicked
     * element's name, else the window title).
     */
    public Map<String, Object> localFired(Map<String, Object> d, String tid, Map<String, Object> event) {
        Map<String, Object> t = db.one("SELECT * FROM triggers WHERE id = ? AND device_id = ? AND enabled = TRUE", tid, d.get("id"));
        if (t == null) throw notFound("Trigger");
        String kind = String.valueOf(t.get("kind"));
        TriggerKinds.Kind k = TriggerKinds.KINDS.get(kind);
        if (k == null || k.where() != TriggerKinds.Where.RUNNER) throw new OoaException("CR.BAD_TRIGGER", "Trigger " + tid + " is not a runner trigger", "Choose a trigger of the kind This runner watches in Run > Triggers.");
        Map<String, Object> ev = new LinkedHashMap<>(event == null ? Map.of() : event);
        ev.put("kind", kind);
        ev.put("trigger_id", tid);
        ev.put("trigger_name", t.get("name"));
        ev.putIfAbsent("time", now().toString());
        String input = kind.startsWith("window") ? "trigger_window" : kind.startsWith("process") ? "trigger_process" : kind.startsWith("service") ? "trigger_service"
                : kind.equals("hotkey") ? "trigger_hotkey" : kind.equals("key_pressed") ? "trigger_key" : kind.equals("mouse_clicked") ? "trigger_click" : "trigger_file";
        Object main = ev.get(switch (input) { case "trigger_window" -> "title"; case "trigger_process" -> "process"; case "trigger_service" -> "service"; case "trigger_hotkey" -> "hotkey";
            case "trigger_key" -> "key"; case "trigger_click" -> ev.get("element_name") instanceof String n && !n.isBlank() ? "element_name" : "window"; default -> "path"; });
        Map<String, Object> in = new LinkedHashMap<>();
        in.put("trigger_event", ev);
        if (main != null) in.put(input, String.valueOf(main));
        return fireTrigger(t, in, kind.equals("file") ? "file:" + tid : "trigger:" + tid, null);
    }

    /** A runner reports that it cannot watch a trigger (folder missing, hotkey taken, not supported), or that it can again (null). */
    public void localTriggerStatus(Map<String, Object> d, String tid, String error) {
        String e = error == null || error.isBlank() ? null : error.length() > 1900 ? error.substring(0, 1900) : error;
        db.update("UPDATE triggers SET last_error = ? WHERE id = ? AND device_id = ?", e, tid, d.get("id"));
    }

    // ===================== lockers, credentials, global values =====================

    public static List<String> csv(Object v) {
        List<String> out = new ArrayList<>();
        if (v instanceof List<?> l) for (Object o : l) out.add(String.valueOf(o).trim());
        else if (v != null) for (String s : String.valueOf(v).split(",")) if (!s.isBlank()) out.add(s.trim());
        return out;
    }

    public boolean ownsLocker(User u, Map<String, Object> locker) {
        return can(u, "lockers.manage") || csv(locker.get("owners")).contains(u.username());
    }

    /**
     * The caller's place in a vault folder: owner (everything, members included), manager (every credential),
     * participant (sees the folder; adds credentials and changes their own), consumer (agents use its credentials),
     * or null. Managers, participants and consumers can be users, roles or teams.
     */
    public String lockerRole(User u, Map<String, Object> locker) {
        if (ownsLocker(u, locker)) return "owner";
        List<String> mine = teams.principalsOf(u.username(), u.role());
        if (csv(locker.get("managers")).stream().anyMatch(mine::contains)) return "manager";
        if (csv(locker.get("participants")).stream().anyMatch(mine::contains)) return "participant";
        if (csv(locker.get("consumers")).stream().anyMatch(mine::contains)) return "consumer";
        return null;
    }

    /** Owners and managers change every credential; a participant creates credentials and changes the ones they own. */
    public boolean canChangeCredential(User u, Map<String, Object> locker, String credential) {
        String r = lockerRole(u, locker);
        if ("owner".equals(r) || "manager".equals(r)) return true;
        if (!"participant".equals(r)) return false;
        Map<String, Object> meta = db.one("SELECT owner FROM credential_meta WHERE locker = ? AND name = ?", locker.get("name"), credential);
        boolean exists = meta != null || db.one("SELECT name FROM credentials WHERE locker = ? AND name = ? LIMIT 1", locker.get("name"), credential) != null;
        return !exists || (meta != null && u.username().equals(meta.get("owner")));
    }

    public void createLocker(User by, String name, String description, Object consumers, String ip) {
        if (!can(by, "lockers.manage") && !can(by, "lockers.own")) throw denied("create lockers");
        if (name == null || !NAME.matcher(name).matches()) throw new OoaException("CR.BAD_INPUT", com.oneofficeautomation.sdk.VaultNames.RULE, com.oneofficeautomation.sdk.VaultNames.fix());
        List<String> cons = csv(consumers);
        for (String c : cons) teams.checkPrincipal(c);
        nameFree("SELECT name FROM lockers WHERE LOWER(name) = ?", "vault folder", name);
        db.update("INSERT INTO lockers (name, description, owners, consumers, created_by) VALUES (?,?,?,?,?)", name, description, by.username(), String.join(",", cons), by.username());
        audit.record(by.username(), "locker.create", "locker", name, Map.of("consumers", cons), "ok", ip);
    }

    public void updateLocker(User by, String name, Object consumers, Object owners, String ip) {
        Map<String, Object> l = db.one("SELECT * FROM lockers WHERE name = ?", name);
        if (l == null) throw notFound("Vault folder");
        if (!ownsLocker(by, l)) throw denied("change this vault folder");
        if (consumers != null) db.update("UPDATE lockers SET consumers = ? WHERE name = ?", String.join(",", csv(consumers)), name);
        if (owners != null) { List<String> o = csv(owners); if (o.isEmpty()) throw new OoaException("CR.BAD_INPUT", "A vault folder needs at least one owner"); db.update("UPDATE lockers SET owners = ? WHERE name = ?", String.join(",", o), name); }
        audit.record(by.username(), "locker.update", "locker", name, Map.of("consumers", String.valueOf(consumers), "owners", String.valueOf(owners)), "ok", ip);
    }

    public List<Map<String, Object>> lockers(User by) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> l : db.query("SELECT * FROM lockers ORDER BY name")) {
            String role = lockerRole(by, l);
            if (role == null) continue;
            Map<String, Object> m = new LinkedHashMap<>(l);
            m.remove("external_secret");
            m.put("external", l.get("external") == null ? null : JsonLite.parse((String) l.get("external")));
            m.put("can_manage", role.equals("owner"));
            m.put("my_role", role);
            for (String k : List.of("managers", "participants")) m.put(k, csv(l.get(k)));
            List<Object> creds = new ArrayList<>();
            for (Map<String, Object> c : db.query("SELECT name, attribute, updated, updated_by FROM credentials WHERE locker = ? ORDER BY name, attribute", l.get("name"))) creds.add(c);
            m.put("credentials", creds);
            m.put("credential_info", vaultAdmin.credentialInfo(by, (String) l.get("name")));
            out.add(m);
        }
        return out;
    }

    /** Whether a user (directly, by role, or through a team) may use a vault folder's credentials in agents. */
    public boolean consumes(String username, String role, Map<String, Object> locker) {
        List<String> c = csv(locker.get("consumers"));
        return teams.principalsOf(username, role).stream().anyMatch(c::contains);
    }

    public void setCredential(User by, String locker, String name, String attribute, String value, String ip) {
        Map<String, Object> l = db.one("SELECT * FROM lockers WHERE name = ?", locker);
        if (l == null) throw notFound("Vault folder");
        if (!canChangeCredential(by, l, name)) throw denied("change this credential");
        if (!NAME.matcher(name == null ? "" : name).matches() || !NAME.matcher(attribute == null ? "" : attribute).matches()) throw new OoaException("CR.BAD_INPUT", com.oneofficeautomation.sdk.VaultNames.RULE, com.oneofficeautomation.sdk.VaultNames.fix());
        if (value == null || value.isEmpty()) throw new OoaException("CR.BAD_INPUT", "The value is empty");
        String ref = locker + "/" + name + "/" + attribute;
        if (vaultAdmin.userProvided(locker, name, attribute)) throw new OoaException("CR.BAD_INPUT", "'" + attribute + "' is user-provided: each person stores their own value (My value)");
        // the vault lock is held until the value is stored, so a key rotation never sees it half-way
        synchronized (vault) {
            String ct = vault.encrypt(value, ref);
            db.tx(() -> {
                if (db.update("UPDATE credentials SET ciphertext = ?, updated = ?, updated_by = ? WHERE locker = ? AND name = ? AND attribute = ?", ct, now(), by.username(), locker, name, attribute) == 0)
                    db.update("INSERT INTO credentials (locker, name, attribute, ciphertext, updated, updated_by) VALUES (?,?,?,?,?,?)", locker, name, attribute, ct, now(), by.username());
                // the person who creates a credential owns it
                if (db.one("SELECT name FROM credential_meta WHERE locker = ? AND name = ?", locker, name) == null)
                    db.update("INSERT INTO credential_meta (locker, name, owner, created) VALUES (?,?,?,?)", locker, name, by.username(), now());
                return null;
            });
        }
        audit.record(by.username(), "credential.set", "credential", ref, null, "ok", ip);
        if (!db.afterSave(() -> vaultAdmin.care.valueChanged(by, locker, name, attribute))) vaultAdmin.care.valueChanged(by, locker, name, attribute);   // manage review V8: the owner is told when someone else changes it
    }

    public void deleteCredential(User by, String locker, String name, String attribute, String ip) {
        Map<String, Object> l = db.one("SELECT * FROM lockers WHERE name = ?", locker);
        if (l == null) throw notFound("Vault folder");
        if (!canChangeCredential(by, l, name)) throw denied("change this credential");
        db.update("DELETE FROM credentials WHERE locker = ? AND name = ? AND attribute = ?", locker, name, attribute);
        audit.record(by.username(), "credential.delete", "credential", locker + "/" + name + "/" + attribute, null, "ok", ip);
    }

    /** Just-in-time secret for a running bot: the run must be running on this device and its requester must consume the locker. */
    /**
     * A credential read by a signed-in person for a check of their own (testing a model connection): only from vault
     * folders they consume, recorded in the audit trail with the purpose.
     */
    String credentialForUser(User by, String ref, String purpose) {
        String[] p = ref == null ? new String[0] : ref.split("/");
        if (p.length != 3) throw new OoaException("CR.BAD_INPUT", "The key is a vault reference: vault folder/credential/attribute");
        Map<String, Object> l = db.one("SELECT * FROM lockers WHERE name = ?", p[0]);
        if (l == null || !consumes(by.username(), by.role(), l)) {
            audit.record(by.username(), "credential.read", "credential", ref, Map.of("purpose", purpose), "denied", null);
            throw new OoaException("VAULT.DENIED", "You may not use vault folder '" + p[0] + "'", "Ask the vault folder owner to add you as a consumer.");
        }
        vaultAdmin.care.checkUsable(p[0], p[1], by.username(), ref, Map.of("purpose", purpose));   // manage review V8
        String v;
        if (l.get("external") != null) v = readExternal(l, p[1], p[2]);
        else if (vaultAdmin.userProvided(p[0], p[1], p[2])) {
            Map<String, Object> uv = db.one("SELECT ciphertext FROM credential_user_values WHERE locker = ? AND name = ? AND attribute = ? AND username = ?", p[0], p[1], p[2], by.username());
            if (uv == null) throw new OoaException("VAULT.NOT_FOUND", "You have not stored your own value for '" + ref + "'", "Store your own value for this credential in Manage > Credentials (My values).");
            v = vault.decrypt((String) uv.get("ciphertext"), VaultAdmin.userBound(ref, by.username()));
        } else {
            Map<String, Object> c = db.one("SELECT ciphertext FROM credentials WHERE locker = ? AND name = ? AND attribute = ?", p[0], p[1], p[2]);
            if (c == null) throw new OoaException("VAULT.NOT_FOUND", "Credential '" + ref + "' not found", "Check the credential's name and folder in Manage > Credentials, and that the agent's user may use it.");
            v = vault.decrypt((String) c.get("ciphertext"), ref);
        }
        audit.record(by.username(), "credential.read", "credential", ref, Map.of("purpose", purpose), "ok", null);
        return v;
    }

    public String credentialForRun(Map<String, Object> d, String runId, String ref) {
        Map<String, Object> r0 = runOnDevice(d, runId);
        // a run-as user's run reads credentials as that user
        Map<String, Object> r = new HashMap<>(r0);
        if (r0.get("run_as") != null) r.put("requested_by", r0.get("run_as"));
        String[] p = ref == null ? new String[0] : ref.split("/");
        String actor = "agent:" + d.get("name") + " for " + r.get("requested_by");
        if (ref != null && ref.startsWith("mail:") && "running".equals(r.get("status")))   // a mail account's password (MA-4), for a run's user it is lent to
            return mailAccounts.forRun(String.valueOf(r.get("requested_by")), ref.substring(5));
        if (!"running".equals(r.get("status")) || p.length != 3) { audit.record(actor, "credential.read", "credential", ref, Map.of("run", runId), "denied", null); throw new OoaException("VAULT.DENIED", "Credentials are only available to running agents", "Read credentials from a step of a running agent, not from outside a run."); }
        Map<String, Object> l = db.one("SELECT * FROM lockers WHERE name = ?", p[0]);
        Map<String, Object> u = db.one("SELECT role FROM users WHERE username = ?", r.get("requested_by"));
        if (l == null || u == null || !consumes((String) r.get("requested_by"), (String) u.get("role"), l)) {
            audit.record(actor, "credential.read", "credential", ref, Map.of("run", runId), "denied", null);
            throw new OoaException("VAULT.DENIED", "'" + r.get("requested_by") + "' may not use vault folder '" + p[0] + "'", "Ask the vault folder owner to add the user or role as a consumer.");
        }
        vaultAdmin.care.checkUsable(p[0], p[1], actor, ref, Map.of("run", runId));   // manage review V8: turned off, or expired when Settings refuses those
        if (l.get("external") != null) {
            // Linked to an external vault: same permission check and audit, value read live from the external vault.
            try {
                String v = readExternal(l, p[1], p[2]);
                audit.record(actor, "credential.read", "credential", ref, Map.of("run", runId, "external", true), "ok", null);
                return v;
            } catch (OoaException e) {
                audit.record(actor, "credential.read", "credential", ref, Map.of("run", runId, "external", true, "error", e.code()), "failed", null);
                throw e;
            }
        }
        if (vaultAdmin.userProvided(p[0], p[1], p[2])) {
            // a user-provided attribute: the value the run's user stored for themselves
            String who = (String) r.get("requested_by");
            Map<String, Object> uv = db.one("SELECT ciphertext FROM credential_user_values WHERE locker = ? AND name = ? AND attribute = ? AND username = ?", p[0], p[1], p[2], who);
            if (uv == null) {
                audit.record(actor, "credential.read", "credential", ref, Map.of("run", runId, "user_value", true), "not_found", null);
                throw new OoaException("VAULT.NOT_FOUND", who + " has not stored their own value for '" + ref + "'", "Ask " + who + " to enter it in Credential vault (My value).");
            }
            audit.record(actor, "credential.read", "credential", ref, Map.of("run", runId, "user_value", true), "ok", null);
            return vault.decrypt((String) uv.get("ciphertext"), VaultAdmin.userBound(ref, who));
        }
        Map<String, Object> c = db.one("SELECT ciphertext FROM credentials WHERE locker = ? AND name = ? AND attribute = ?", p[0], p[1], p[2]);
        if (c == null) { audit.record(actor, "credential.read", "credential", ref, Map.of("run", runId), "not_found", null); throw new OoaException("VAULT.NOT_FOUND", "Credential '" + ref + "' not found", "Check the credential's name and folder in Manage > Credentials, and that the agent's user may use it."); }
        audit.record(actor, "credential.read", "credential", ref, Map.of("run", runId), "ok", null);
        return vault.decrypt((String) c.get("ciphertext"), ref);
    }

    @SuppressWarnings("unchecked")
    String readExternal(Map<String, Object> locker, String name, String attribute) {
        Map<String, Object> cfg = (Map<String, Object>) JsonLite.parse((String) locker.get("external"));
        ExternalVaults.checkAllowed(cfg, String.valueOf(locker.get("name")), name);   // manage review V5: only the names or prefixes the folder allows
        String secret = locker.get("external_secret") == null ? null : vault.decrypt((String) locker.get("external_secret"), "external:" + locker.get("name"));
        return externalVaults.read(cfg, secret, name, attribute);
    }

    /** Links a vault folder to an external vault (or unlinks it with cfg == null). The sign-in secret is kept encrypted here. */
    public void linkExternalVault(User by, String locker, Map<String, Object> cfg, String secret, String ip) {
        Map<String, Object> l = db.one("SELECT * FROM lockers WHERE name = ?", locker);
        if (l == null) throw notFound("Vault folder");
        if (!ownsLocker(by, l)) throw denied("change this vault folder");
        if (cfg == null) {
            db.update("UPDATE lockers SET external = NULL, external_secret = NULL WHERE name = ?", locker);
            audit.record(by.username(), "locker.unlink_external", "locker", locker, null, "ok", ip);
            return;
        }
        Map<String, Object> clean = ExternalVaults.validate(cfg);
        @SuppressWarnings("unchecked") Map<String, Object> before = l.get("external") == null ? null : (Map<String, Object>) JsonLite.parse((String) l.get("external"));
        boolean keep = secret == null || secret.isEmpty();
        // manage review V4: the stored secret is never sent to a new place: a changed provider, address or sign-in name needs it typed again
        List<String> moved = ExternalVaults.whereChanged(before, clean);
        if (keep && l.get("external_secret") != null && !moved.isEmpty())
            throw new OoaException("CR.BAD_INPUT", "Type the sign-in secret again: " + String.join(", ", moved) + " changed",
                    "The stored secret is only kept for the same provider, address and sign-in name, so it is never sent to another server.");
        synchronized (vault) {
            String ct = keep ? (String) l.get("external_secret") : vault.encrypt(secret, "external:" + locker);
            db.update("UPDATE lockers SET external = ?, external_secret = ? WHERE name = ?", JsonLite.write(clean), ct, locker);
        }
        Map<String, Object> det = new LinkedHashMap<>();
        det.put("provider", clean.get("provider"));
        if (before != null && !moved.isEmpty()) det.put("was", ExternalVaults.place(before));
        det.put("now", ExternalVaults.place(clean));
        det.put("secret", keep ? "kept" : "new");
        if (clean.get("allowed") != null) det.put("allowed", clean.get("allowed"));
        audit.record(by.username(), "locker.link_external", "locker", locker, det, "ok", ip);
    }

    /** Checks that a credential can be read from the linked external vault, without returning the value. */
    public Map<String, Object> testExternalVault(User by, String locker, String name, String attribute, String ip) {
        Map<String, Object> l = db.one("SELECT * FROM lockers WHERE name = ?", locker);
        if (l == null) throw notFound("Vault folder");
        if (!ownsLocker(by, l)) throw denied("test this vault folder");
        if (l.get("external") == null) throw new OoaException("CR.BAD_INPUT", "This vault folder is not linked to an external vault");
        try {
            String v = readExternal(l, name, attribute == null || attribute.isBlank() ? "value" : attribute);
            audit.record(by.username(), "locker.test_external", "locker", locker, Map.of("credential", name), "ok", ip);
            return Map.of("ok", true, "length", v.length());
        } catch (OoaException e) {
            audit.record(by.username(), "locker.test_external", "locker", locker, Map.of("credential", name, "error", e.code()), "failed", ip);
            return Map.of("ok", false, "code", e.code(), "message", e.getMessage());
        }
    }

    public List<Map<String, Object>> globals(User by) {
        require(by, "globals.view", "view shared values");
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Object> mine = new HashMap<>();
        for (Map<String, Object> v : db.query("SELECT name, json_value FROM user_global_values WHERE username = ?", by.username())) mine.put((String) v.get("name"), JsonLite.parse((String) v.get("json_value")));
        Map<String, List<Object>> teams = new HashMap<>();
        for (Map<String, Object> v : db.query("SELECT v.name, v.team_id, t.name AS team_name, v.json_value FROM team_global_values v JOIN teams t ON t.id = v.team_id ORDER BY t.name"))
            teams.computeIfAbsent((String) v.get("name"), k -> new ArrayList<>()).add(Map.of("team_id", v.get("team_id"), "team_name", v.get("team_name"), "value", JsonLite.parse((String) v.get("json_value"))));
        for (Map<String, Object> g : db.query("SELECT * FROM global_values ORDER BY name")) {
            Map<String, Object> m = new LinkedHashMap<>(g);
            m.remove("json_value");
            m.remove("value_type");
            m.put("value", JsonLite.parse((String) g.get("json_value")));
            m.put("type", g.get("value_type") == null ? "any" : g.get("value_type"));
            m.put("changeable", Boolean.TRUE.equals(g.get("changeable")));
            if (Boolean.TRUE.equals(g.get("changeable")) && mine.containsKey((String) g.get("name"))) m.put("my_value", mine.get((String) g.get("name")));
            m.put("team_values", teams.getOrDefault((String) g.get("name"), List.of()));
            if (m.get("description") == null) m.put("description", null);
            out.add(m);
        }
        return out;
    }

    /** Types a shared value can be given; any keeps whatever is set (values made before types existed). */
    static final List<String> GLOBAL_TYPES = List.of("text", "number", "boolean", "date", "list", "record", "any");

    /** Checks a value against its shared value's type; returns it in canonical form (numbers as numbers, dates as yyyy-MM-dd or ISO date-time). */
    public static Object typedGlobal(String name, String type, Object value) {
        String t = type == null ? "any" : type;
        String bad = "The value of " + name + " must be ";
        return switch (t) {
            case "text" -> { if (value instanceof String) yield value; throw new OoaException("CR.BAD_INPUT", bad + "text"); }
            case "number" -> {
                if (value instanceof Number) yield value;
                if (value instanceof String s) try { yield new java.math.BigDecimal(s.trim()); } catch (NumberFormatException ignored) { }
                throw new OoaException("CR.BAD_INPUT", bad + "a number");
            }
            case "boolean" -> {
                if (value instanceof Boolean) yield value;
                if ("true".equals(value) || "false".equals(value)) yield Boolean.parseBoolean((String) value);
                throw new OoaException("CR.BAD_INPUT", bad + "true or false");
            }
            case "date" -> {
                String s = value == null ? "" : String.valueOf(value).trim();
                try { java.time.LocalDate.parse(s); yield s; } catch (java.time.DateTimeException ignored) { }
                try { java.time.LocalDateTime.parse(s); yield s; } catch (java.time.DateTimeException ignored) { }
                try { java.time.OffsetDateTime.parse(s); yield s; } catch (java.time.DateTimeException ignored) { }
                throw new OoaException("CR.BAD_INPUT", bad + "a date (yyyy-MM-dd) or date and time (ISO 8601)");
            }
            case "list" -> { if (value instanceof List) yield value; throw new OoaException("CR.BAD_INPUT", bad + "a list, e.g. [\"a\", \"b\"]"); }
            case "record" -> { if (value instanceof Map) yield value; throw new OoaException("CR.BAD_INPUT", bad + "a record, e.g. {\"key\": \"value\"}"); }
            default -> value;
        };
    }

    private String globalType(String name) {
        Map<String, Object> g = db.one("SELECT value_type FROM global_values WHERE name = ?", name);
        if (g == null) throw notFound("Shared value " + name);
        return g.get("value_type") == null ? "any" : (String) g.get("value_type");
    }

    /** A team's value of a shared value: runs of the team's members use it (a person's own value still wins). */
    public void setTeamGlobal(User by, String name, String teamId, Object value, String ip) {
        require(by, "globals.manage", "manage shared values");
        String type = globalType(name);
        if (db.one("SELECT id FROM teams WHERE id = ?", teamId) == null) throw notFound("Team");
        String json = JsonLite.write(typedGlobal(name, type, value));
        if (json.length() > 100_000) throw new OoaException("CR.TOO_LARGE", "A shared value is at most 100000 characters", "Keep shared values under 100,000 characters; put larger data in a file in the repository instead.");
        db.tx(() -> {
            if (db.update("UPDATE team_global_values SET json_value = ?, updated = ?, updated_by = ? WHERE name = ? AND team_id = ?", json, now(), by.username(), name, teamId) == 0)
                db.update("INSERT INTO team_global_values (name, team_id, json_value, updated, updated_by) VALUES (?,?,?,?,?)", name, teamId, json, now(), by.username());
            return null;
        });
        audit.record(by.username(), "global.team_value", "global", name, Map.of("team", teamId), "ok", ip);
    }

    public void deleteTeamGlobal(User by, String name, String teamId, String ip) {
        require(by, "globals.manage", "manage shared values");
        if (db.update("DELETE FROM team_global_values WHERE name = ? AND team_id = ?", name, teamId) == 0) throw notFound("The team's value of " + name);
        audit.record(by.username(), "global.team_value_delete", "global", name, Map.of("team", teamId), "ok", ip);
    }

    // ---------------------------------------------------------------- saved connections

    /** Saved connections: a connector's address and other settings plus vault references for its secrets (never the secrets). */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> connections(User by) {
        return sharedData.connections(by);   // manage review CN5: header values only for those who may change connections
    }

    /**
     * Toolkits a connection can be saved for, with the inputs it supplies: those a connector repeats on (nearly) every
     * action and that include a secret, such as its address and sign-in (Studio applies the same rule).
     */
    @SuppressWarnings("unchecked")
    /** R2 (batch 8): what a web connection keeps for REST and SOAP: base address, headers, sign-in, proxy, client certificate. */
    static final List<String> WEB_CONNECTION_INPUTS = List.of("base_url", "headers", "basic_user", "basic_password", "bearer_token", "windows_auth",
            "oauth_token_url", "oauth_client_id", "oauth_client_secret", "oauth_refresh_token", "oauth_scope", "oauth_audience", "oauth_resource", "oauth_client_auth",
            "oauth1_consumer_key", "oauth1_consumer_secret", "oauth1_token", "oauth1_token_secret", "oauth1_signature_method",
            "ntlm_user", "ntlm_domain", "ntlm_password", "proxy", "proxy_user", "proxy_password", "client_certificate", "client_certificate_password", "insecure_tls");

    @SuppressWarnings("unchecked")
    private static Map<String, Object> webConnectionKind(String id, String name, List<Map<String, Object>> actions) {
        Map<String, Map<String, Object>> prop = new HashMap<>();
        for (Map<String, Object> a : actions)
            for (var e : ((Map<String, Object>) ((Map<String, Object>) a.getOrDefault("inputs", Map.of())).getOrDefault("properties", Map.of())).entrySet())
                prop.putIfAbsent(e.getKey(), (Map<String, Object>) e.getValue());
        List<Map<String, Object>> inputs = new ArrayList<>();
        for (String n : WEB_CONNECTION_INPUTS) {
            Map<String, Object> p = prop.get(n);
            if (p == null) continue;
            inputs.add(Map.of("name", n, "type", String.valueOf(p.getOrDefault("x-ooa-type", "String")), "credential", "Credential".equals(p.get("x-ooa-type")),
                    "description", String.valueOf(p.getOrDefault("description", ""))));
        }
        return Map.of("package", id, "name", name, "inputs", inputs, "sign_in", true);
    }

    public List<Map<String, Object>> connectionKinds(User by) {
        require(by, "globals.view", "view saved connections");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> m : registry.allManifests()) {
            String id = String.valueOf(m.get("id"));
            List<Map<String, Object>> actions = m.get("actions") instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
            if (id.equals("ooa.rest") || id.equals("ooa.soap")) { out.add(webConnectionKind(id, String.valueOf(m.getOrDefault("name", id)), actions)); continue; }
            if (actions.size() < 3 || Set.of("ooa.excel_desktop", "ooa.powerpoint_desktop", "ooa.pdf", "ooa.genai").contains(id)) continue;
            Map<String, Integer> count = new LinkedHashMap<>();
            Map<String, Map<String, Object>> prop = new HashMap<>();
            for (Map<String, Object> a : actions) {
                Map<String, Object> props = (Map<String, Object>) ((Map<String, Object>) a.getOrDefault("inputs", Map.of())).getOrDefault("properties", Map.of());
                for (var e : props.entrySet()) { count.merge(e.getKey(), 1, Integer::sum); prop.putIfAbsent(e.getKey(), (Map<String, Object>) e.getValue()); }
            }
            List<Map<String, Object>> inputs = new ArrayList<>();
            boolean secret = false;
            for (var e : count.entrySet()) {
                if (e.getValue() < 0.8 * actions.size()) continue;
                Map<String, Object> p = prop.get(e.getKey());
                boolean cred = "Credential".equals(p.get("x-ooa-type"));
                secret |= cred;
                inputs.add(Map.of("name", e.getKey(), "type", String.valueOf(p.getOrDefault("x-ooa-type", "String")), "credential", cred,
                        "description", String.valueOf(p.getOrDefault("description", ""))));
            }
            // A1: a toolkit with sessions that signs in with an access token (Email's IMAP with OAuth): its Connect step's settings
            boolean signIn = false;
            for (Map<String, Object> a : actions) {
                Map<String, Object> props = (Map<String, Object>) ((Map<String, Object>) a.getOrDefault("inputs", Map.of())).getOrDefault("properties", Map.of());
                if (props.get("access_token") instanceof Map<?, ?> t && "Credential".equals(t.get("x-ooa-type"))) signIn = true;
                // K1 (batch 10): any toolkit that marks the input taking a sign-in's token
                for (Object p : props.values()) if (p instanceof Map<?, ?> pm && Boolean.TRUE.equals(pm.get("x-ooa-sign-in-token"))) signIn = true;
                if (!secret && "connect".equals(a.get("id")) && props.get("access_token") instanceof Map<?, ?> t && "Credential".equals(t.get("x-ooa-type"))) {
                    inputs.clear();
                    for (var e : props.entrySet()) {
                        if (e.getKey().equals("session") || e.getKey().equals("timeout_seconds")) continue;
                        Map<String, Object> p = (Map<String, Object>) e.getValue();
                        inputs.add(Map.of("name", e.getKey(), "type", String.valueOf(p.getOrDefault("x-ooa-type", "String")), "credential", "Credential".equals(p.get("x-ooa-type")),
                                "description", String.valueOf(p.getOrDefault("description", ""))));
                    }
                    secret = true;
                }
            }
            if (secret) out.add(Map.of("package", id, "name", String.valueOf(m.getOrDefault("name", id)), "inputs", inputs, "sign_in", signIn));
        }
        out.sort(Comparator.comparing(x -> String.valueOf(x.get("name"))));
        return out;
    }

    /** Creates or replaces a saved connection. Credentials are vault references (locker/credential/attribute). */
    @SuppressWarnings("unchecked")
    public void saveConnection(User by, String name, Map<String, Object> body, String ip) {
        sharedData.saveConnection(by, name, body, ip);   // manage review CN4, CN5, SD5
    }

    public void deleteConnection(User by, String name, String ip) {
        sharedData.deleteConnection(by, name, ip);   // manage review SD4, SD5
    }

    /** What a job carries: every connection by name (vault references only; the runner fetches secrets as the run's user). */
    private Map<String, Object> connectionsForJob() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map<String, Object> c : db.query("SELECT name, package, json_values, json_credentials FROM connections"))
            out.put((String) c.get("name"), Map.of("package", c.get("package"), "values", JsonLite.parse((String) c.get("json_values")),
                    "credentials", JsonLite.parse((String) c.get("json_credentials"))));
        return out;
    }

    public void setGlobal(User by, String name, Object value, String ip) { setGlobal(by, name, value, null, ip); }

    public void setGlobal(User by, String name, Object value, Boolean changeable, String ip) { setGlobal(by, name, value, changeable, null, ip); }

    /**
     * Sets a shared value. changeable (when given): each person may set their own value, which their runs use instead
     * of this one; turning it off removes everyone's own values.
     */
    /**
     * Sets a shared value. changeable (when given): each person may set their own value, which their runs use instead
     * of this one; turning it off removes everyone's own values. type (when given) is checked for this value and for
     * team and personal values; changing it removes team and personal values that no longer fit.
     */
    public void setGlobal(User by, String name, Object value, Boolean changeable, String type, String ip) {
        sharedData.setGlobal(by, name, value, changeable, type, null, false, "upsert", ip);   // manage review SD2-SD5, SD7, SD9
    }

    public void deleteGlobal(User by, String name, String ip) {
        sharedData.deleteGlobal(by, name, ip);   // manage review SD4, SD5
    }

    /** A person's own value of a changeable shared value; their runs use it. */
    public void setMyGlobal(User by, String name, Object value, String ip) {
        require(by, "globals.view", "view shared values");
        Map<String, Object> g = db.one("SELECT changeable FROM global_values WHERE name = ?", name);
        if (g == null) throw notFound("Shared value " + name);
        if (!Boolean.TRUE.equals(g.get("changeable"))) throw new OoaException("CR.FORBIDDEN", "Everyone uses the same value of " + name, "An administrator can let people change it for themselves.");
        String json = JsonLite.write(typedGlobal(name, globalType(name), value));
        if (json.length() > 100_000) throw new OoaException("CR.TOO_LARGE", "A shared value is at most 100000 characters", "Keep shared values under 100,000 characters; put larger data in a file in the repository instead.");
        db.tx(() -> {
            if (db.update("UPDATE user_global_values SET json_value = ?, updated = ? WHERE name = ? AND username = ?", json, now(), name, by.username()) == 0)
                db.update("INSERT INTO user_global_values (name, username, json_value, updated) VALUES (?,?,?,?)", name, by.username(), json, now());
            return null;
        });
        audit.record(by.username(), "global.my_value", "global", name, null, "ok", ip);
    }

    public void deleteMyGlobal(User by, String name, String ip) {
        if (db.update("DELETE FROM user_global_values WHERE name = ? AND username = ?", name, by.username()) == 0) throw notFound("Your value of " + name);
        audit.record(by.username(), "global.my_value_delete", "global", name, null, "ok", ip);
    }

    /**
     * Audit search: free text (q), who (actor), action (a prefix such as repo. or the exact action), object type and id,
     * result, a date range (from, to: dates or times), sort (newest or oldest first), paging (limit up to 1000, offset)
     * and the total. Who, action and result take several values as a comma list. The hash chain is unchanged by searching.
     */
    public Map<String, Object> auditSearch(User by, Map<String, String> f) {
        require(by, "audit.view", "view the audit trail");
        List<String> where = new ArrayList<>();
        List<Object> p = new ArrayList<>();
        String q = f.get("q");
        if (q != null && !q.isBlank()) {
            String like = "%" + q.toLowerCase(Locale.ROOT) + "%";
            where.add("(LOWER(actor) LIKE ? OR LOWER(action) LIKE ? OR LOWER(COALESCE(object_id, '')) LIKE ? OR LOWER(COALESCE(details, '')) LIKE ?)");
            p.add(like); p.add(like); p.add(like); p.add(like);
        }
        List<String> actors = listParam(f.get("actor")).stream().map(a -> a.toLowerCase(Locale.ROOT)).toList();
        if (!actors.isEmpty()) where.add(sqlIn("LOWER(actor)", actors, p));
        List<String> actions = listParam(f.get("action"));
        if (!actions.isEmpty()) {
            List<String> any = new ArrayList<>();
            for (String a : actions) {
                if (a.endsWith(".") || a.endsWith("*")) { any.add("action LIKE ?"); p.add(a.replace("*", "") + "%"); } else { any.add("action = ?"); p.add(a); }
            }
            where.add("(" + String.join(" OR ", any) + ")");
        }
        for (String[] k : new String[][] {{"object_type", "object_type"}, {"object_id", "object_id"}})
            if (f.get(k[0]) != null && !f.get(k[0]).isBlank()) { where.add(k[1] + " = ?"); p.add(f.get(k[0])); }
        List<String> results = listParam(f.get("result"));
        if (!results.isEmpty()) where.add(sqlIn("result", results, p));
        // checkpoints=hide leaves out the hash checkpoints the system writes after activity (they seal history, but crowd the list)
        if ("hide".equals(f.get("checkpoints"))) { where.add("action <> ?"); p.add("audit.checkpoint"); }
        if (f.get("from") != null && !f.get("from").isBlank()) { where.add("ts >= ?"); p.add(instant(f.get("from"), false)); }
        if (f.get("to") != null && !f.get("to").isBlank()) { where.add("ts <= ?"); p.add(instant(f.get("to"), true)); }
        // manage review AU3: an export pages by sequence number below a fixed top (records written meanwhile never shift it)
        for (String[] k : new String[][] {{"top_seq", "seq <= ?"}, {"before_seq", "seq < ?"}, {"after_seq", "seq > ?"}})
            if (f.get(k[0]) != null && f.get(k[0]).trim().matches("\\d{1,18}")) { where.add(k[1]); p.add(Long.parseLong(f.get(k[0]).trim())); }
        String w = where.isEmpty() ? "" : " WHERE " + String.join(" AND ", where);
        long total = "no".equals(f.get("total")) ? -1 : count("SELECT COUNT(*) AS n FROM audit" + w, p.toArray());
        String order = "oldest".equals(f.get("sort")) ? "ASC" : "DESC";
        List<Object> page = new ArrayList<>(p);
        page.add(Math.max(1, Math.min(1000, intOr(f.get("limit"), 100))));
        page.add(Math.max(0, intOr(f.get("offset"), 0)));
        List<Map<String, Object>> rows = db.query("SELECT seq, ts, actor, action, object_type, object_id, details, result, ip FROM audit" +
                w + " ORDER BY seq " + order + " LIMIT ? OFFSET ?", page.toArray());
        return Map.of("records", rows, "total", total);
    }

    /** The search as CSV (up to AuditExport.MAX records, from a fixed top), for compliance exports. Exporting is itself recorded. */
    public String auditCsv(User by, Map<String, String> f, String ip) {
        StringBuilder sb = new StringBuilder();
        try { AuditExport.write(this, by, f, AuditExport.plan(this, by, f), sb, ip); } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        return sb.toString();
    }

    public List<Map<String, Object>> auditLog(User by, String q, int limit) {
        require(by, "audit.view", "view the audit trail");
        String like = "%" + (q == null ? "" : q.toLowerCase(Locale.ROOT)) + "%";
        return db.query("SELECT seq, ts, actor, action, object_type, object_id, details, result, ip FROM audit WHERE LOWER(actor) LIKE ? OR LOWER(action) LIKE ? OR LOWER(COALESCE(object_id, '')) LIKE ? " +
                "ORDER BY seq DESC LIMIT " + Math.max(1, Math.min(1000, limit)), like, like, like);
    }

    public Map<String, Object> dashboard(User by) { return dashboard(by, null); }

    /**
     * Monitor > Overview > Status: each figure with the permission of the page it opens and only the folders the person
     * may see, counted as every other page counts them (monitor review OV1/OV2/OV6; StatusFigures). The runs-per-day chart
     * counts days in the viewer's time zone (an IANA name, UTC when absent or unknown).
     */
    public Map<String, Object> dashboard(User by, String timeZone) { return new StatusFigures(this).figures(by, timeZone); }

    public long count(String sql, Object... p) { return ((Number) db.one(sql, p).get("n")).longValue(); }
}
