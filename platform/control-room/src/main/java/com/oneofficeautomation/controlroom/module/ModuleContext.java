package com.oneofficeautomation.controlroom.module;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.MailSource;
import com.oneofficeautomation.controlroom.Vault;
import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What the kernel gives a {@link CommandCenterModule}: its services (database, people and permissions, folders, vault,
 * audit, settings, runs) and the places a module plugs in (routes, clock jobs, settings, task kinds, trigger kinds, AI
 * assistant tools, template parts). This is the only way a module reaches the kernel, so the kernel can change inside
 * without touching modules, and a module can change without touching the kernel (docs/architecture/13-modules.md).
 */
public interface ModuleContext {

    // ------------------------------------------------------------------ where and who

    /** The tenant in the SaaS service, or null on premises. */
    String tenant();

    /** One CommandCenter's data folder. */
    Path dataDir();

    /** The database (the module's own tables and the kernel's shared ones, such as human_tasks and triggers). */
    Db db();

    /** The vault, to keep a module's own secrets encrypted with the data folder's master key. */
    Vault vault();

    /** An active user by name, or null when there is none or they are switched off. */
    User activeUser(String username);

    /** Whether the person has the permission (custom roles and switched-off roles included). */
    boolean can(User u, String permission);

    /** Refuses with CR.FORBIDDEN, saying what the person may not do, unless they have the permission. */
    void require(User u, String permission, String what);

    /** Refuses when the licence does not include the feature (what names it in the message). */
    void requireFeature(String feature, String what);

    // ------------------------------------------------------------------ folders, vault, audit, settings

    /** Every folder's permission entries, read once for a batch of checks. */
    Map<String, Map<String, String>> folderEntries();

    /** What a person may do in a folder path ("Finance/Accounts payable"): none, view, run, edit or manage. */
    String folderAccess(String username, String role, String folder, Map<String, Map<String, String>> entries);

    /** True when an access level (none, view, run, edit, manage) is at least the level needed. */
    boolean atLeast(String access, String level);

    /** A folder path as the repository keeps it ("Finance/AP"); refuses one that is not valid (CR.BAD_PATH). */
    String normalizeFolder(String path);

    /** Whether the person may see a repository path (an agent) by its folder's permissions. */
    boolean mayView(User u, String path);

    /**
     * Monitor review AL7: an SQL condition keeping only rows whose agent path (column) the person may reach at this level
     * (view, run, edit, manage), its parameters added to params; null when no folder hides anything from them.
     */
    String folderScope(User u, String level, String column, List<Object> params);

    /** Re-encrypts a module's own vault-encrypted rows with the next key, inside a master-key rotation's transaction; returns how many. */
    @FunctionalInterface
    interface VaultRewrap { int inTransaction(com.oneofficeautomation.controlroom.Db db, com.oneofficeautomation.controlroom.Vault current, com.oneofficeautomation.controlroom.Vault next); }

    /** Monitor review AL2: registers a module's re-encryption for master-key rotation (VaultAdmin runs it with the kernel's own). */
    static void onVaultRotation(String name, VaultRewrap rewrap) {
        com.oneofficeautomation.controlroom.vault.VaultRotationHooks.register(name, new com.oneofficeautomation.controlroom.vault.VaultRotationHooks.Hook() {
            @Override public int inTransaction(com.oneofficeautomation.controlroom.Db db, com.oneofficeautomation.controlroom.Vault current, com.oneofficeautomation.controlroom.Vault next) {
                return rewrap.inTransaction(db, current, next);
            }
        });
    }

    /** Monitor review AL10: the HMAC-SHA256 signature (hex) of "timestamp.body", as the kernel signs event-subscription webhooks. */
    static String webhookSignature(String secret, String timestamp, String body) {
        return com.oneofficeautomation.controlroom.EventSubscriptions.sign(secret, timestamp, body);
    }

    /**
     * Monitor review X1/X3: run figures (counts, success rate, run time, hours saved) from the quarter-hour rollup, with
     * one rule for every page and the person's folders applied in SQL (com.oneofficeautomation.controlroom.module.figures.RunFigures).
     */
    com.oneofficeautomation.controlroom.module.figures.RunFigures runFigures();

    /** What a person may do with a repository path (an agent) by its folder: none, view, run, edit or manage. */
    String pathAccess(String username, String role, String path);

    /** An agent as the person may see it (content, versions, labels), at a version or "latest" / "production". */
    Map<String, Object> getAgent(User by, String path, Object version);

    /** The agents the person may see in the repository. */
    List<Map<String, Object>> listAgents(User by);

    /**
     * The records of one kind the person may see, exactly as the console's own page for them lists them (G5 search, 17
     * Dec 2026): runs (the latest 500), schedules, queues, runners, users, lockers (with their credentials' names) and
     * commands (each toolkit's manifest). Throws CR.FORBIDDEN, as the page does, when the person may not see that page.
     */
    default List<Map<String, Object>> visible(User by, String what) { throw notFound("The list " + what); }

    /** What a group of principals (a person's user:, role: and team: entries) may do in a folder path. */
    String folderAccessFor(List<String> principals, String role, String folder, Map<String, Map<String, String>> entries);

    /** Refuses unless the person has the level on the folder of a repository path (an agent). */
    void requirePathAccess(String username, String role, String path, String level, String what);

    /** As above, for a person. */
    default void requirePathAccess(User u, String path, String level, String what) { requirePathAccess(u.username(), u.role(), path, level, what); }

    /** A secret One CommandCenter itself needs, from a vault reference folder/credential/attribute. */
    String systemCredential(String ref);

    /** Whether the person may use the vault folder (as its consumer). */
    boolean consumesVaultFolder(String username, String role, String folder);

    /** Records an Audit trail entry; details is usually a map, or a short text. */
    void audit(String by, String action, String objectType, String objectId, Object details, String outcome, String ip);

    /** A Settings value (the module's own, from {@link #defineSetting}, or the kernel's). */
    Object setting(String key);

    /** A whole-number setting (0 when it is not a number). */
    default int intSetting(String key) { return setting(key) instanceof Number n ? n.intValue() : 0; }

    /** COUNT(*) AS n of a query, as a long. */
    default long count(String sql, Object... params) { return ((Number) db().one(sql, params).get("n")).longValue(); }

    /** Refuses an outbound address the network policy does not allow (Settings > Outbound connections). */
    void checkHost(String host, String what);

    // ------------------------------------------------------------------ runs and agents

    /** An agent's checked-in content at a label or version ("production"). */
    Map<String, Object> agentContent(String path, Object version);

    /**
     * Manage review (CN8, SD6): the agents whose latest or production content matches the pattern, for "used by" lists
     * before a rename or delete. The needle is a plain word every match contains; it only narrows the rows read.
     */
    default List<String> agentsUsing(String needle, java.util.regex.Pattern match) { return com.oneofficeautomation.controlroom.AgentRefs.agentsUsing(db(), needle, match); }

    /** Those agents as the person may see them: named where they may see the folder, counted where they may not. */
    default com.oneofficeautomation.controlroom.AgentRefs.Seen agentsSeen(User u, List<String> paths) {
        Map<String, Map<String, String>> entries = folderEntries();
        return com.oneofficeautomation.controlroom.AgentRefs.seen(paths, p -> atLeast(folderAccess(u.username(), u.role(), p.contains("/") ? p.substring(0, p.lastIndexOf('/')) : "", entries), "view"));
    }

    /** Refuses a folder the repository does not have, for things kept in a folder ("" is every folder). */
    default void requireFolderExists(String folder) {
        if (folder == null || folder.isEmpty() || com.oneofficeautomation.controlroom.repository.Folders.exists(db(), folder)) return;
        throw new com.oneofficeautomation.sdk.OoaException("CR.BAD_INPUT", "There is no folder '" + folder + "' in the repository", "Choose a folder from the list, or make it in Build > Agents first.");
    }

    /**
     * Manage review (SD5): keeps a version of a shared item (kind such as data_record, key such as entity id/record id):
     * the value after the action (create, update, restore) or before it (delete); {@code before} is kept first when the
     * item has no versions yet. The last 50 per item are kept.
     */
    default void keepVersion(String kind, String key, Object before, Object value, String action, String by) { new com.oneofficeautomation.controlroom.ItemVersions(db()).keep(kind, key, before, value, action, by); }

    /** The kept versions of an item, newest first: {id, action, value, changed, changed_by}. */
    default List<Map<String, Object>> versions(String kind, String key) { return new com.oneofficeautomation.controlroom.ItemVersions(db()).list(kind, key); }

    /** One kept version of an item (CR.NOT_FOUND when it is no longer kept). */
    default Map<String, Object> version(String kind, String key, String id) { return new com.oneofficeautomation.controlroom.ItemVersions(db()).get(kind, key, id); }

    /** Forgets the versions of an item and of every item under it (key/...). */
    default void forgetVersions(String kind, String key) { new com.oneofficeautomation.controlroom.ItemVersions(db()).forget(kind, key); }

    /** The inputs an agent declares. */
    Set<String> declaredInputs(Map<String, Object> flow);

    /**
     * Starts an agent run as a person (ControlRoom.startRun): on a runner (deviceId) or pool, or the person's default
     * runner when runAs names them; source says what started it ("docflow:process").
     */
    Map<String, Object> startRun(String requestedBy, String role, String path, String deviceId, String poolId, Map<String, Object> inputs,
                                 String source, String ip, int priority, String callbackUrl, String runAs, String mode);

    /**
     * Refuses (CR.FORBIDDEN) unless this person may run agents as the other one: themselves, someone who let them, or
     * anyone for people with users.manage. Ask it before work that person will own starts with the other's permissions.
     */
    void requireRunAs(User by, String username);

    /** A run of the calling runner (a device), refused when it is not that runner's. */
    Map<String, Object> runOfDevice(Map<String, Object> device, String runId);

    /** Starts a trigger's agent with these inputs, as the trigger's owner. */
    Map<String, Object> fireTrigger(Map<String, Object> trigger, Map<String, Object> inputs, String source, String ip);

    /**
     * Adds work items to a work queue on behalf of a person (an app's publisher, with actor saying who used the app):
     * the queue's rules and the person's rights apply. Returns {ids}.
     */
    Map<String, Object> addWorkItems(User by, String actor, String queueId, List<Object> items, String ip);

    /** Every main and further role of a person. */
    List<String> rolesOf(String username, String role);

    /** Whether a role exists (built in or custom). */
    boolean roleExists(String role);

    /** Whether user:NAME, role:NAME or team:NAME names someone there is; * and anything else counts as known. */
    boolean principalExists(String principal);

    /** An online runner that takes work, or null when none is online. */
    String onlineRunner();

    /** The model connections (AI gateway) a person's roles may use, as a run's job carries them. */
    Map<String, Object> modelConnectionsFor(List<String> roles);

    /**
     * The AI gateway's model task names (B27, 20 Dec 2026): {alias, connection, fallbacks, description, provider?, model?,
     * missing?}. A skill that asks for a task name gets the connection the administrator maps it to, so a model is
     * switched in one place. Default: none (an older kernel).
     */
    default List<Map<String, Object>> modelAliases() { return List.of(); }

    /**
     * Administration tools for AI assistants (S3, 20 Nov 2026): those this person's permissions allow, as plain maps
     * {id, group (admin_read, admin_change, admin_high), risk, name, description, examples, inputs, undo?, page}, with
     * each input's choices filled in for them.
     */
    List<Map<String, Object>> adminTools(User u);

    /** Uses one administration tool as this person, with the console's own checks and audit: {text, rows?, columns?, page}. */
    Map<String, Object> runAdminTool(User u, String id, Map<String, Object> inputs, String ip);

    /** The toolkits' manifests, what Studio shows for each command (S5: the Studio area of AI assistants). */
    List<Map<String, Object>> toolkitManifests();

    /** Checks an agent as check-in does: the problems found, empty when none (S5: the Studio area of AI assistants). */
    List<Map<String, Object>> checkAgent(Map<String, Object> flow);

    /** Records the AI calls a run (or a chat turn) made, for AI governance. */
    void recordAiCalls(Map<String, Object> run, List<?> calls);

    /** The teams and roles a person acts as (user:, role:, team: principals), for sharing checks. */
    List<String> principalsOf(String username, String role);

    /** One CommandCenter's default time zone (Settings), as an id such as Asia/Kolkata. */
    String defaultTimeZone();

    /** Whether the person may use a work queue at a level (view, work, manage). */
    boolean queueAllows(User u, String queueId, String level);

    /** A work queue's item counts by status. */
    Map<String, Object> queueCounts(String queueId);

    /** The AI tokens a model connection used this month. */
    long tokensThisMonth(String connection);

    /** Publishes an event to the event subscriptions (events out), as the kernel's own events go. */
    void emitEvent(String type, Map<String, Object> data);

    /** Whether outgoing mail is set up (Settings > Mail). */
    boolean mailConfigured();

    /**
     * Tells the people a new task is given to (Settings: e-mail, phone, Teams; approvals with their own Approve and
     * Reject links), as the Task inbox does for its own tasks.
     */
    void notifyTaskCreated(String taskId, String kind, String title, String assignee, java.time.Instant due, Map<String, Object> data);

    /** A file sent with a mail. */
    record MailAttachment(String name, String contentType, byte[] bytes) {}

    /** Sends a mail through Settings > Mail. */
    void sendMail(List<String> to, String subject, String body, List<MailAttachment> attachments);

    /** Sends a mail without attachments. */
    default void sendMail(List<String> to, String subject, String body) { sendMail(to, subject, body, List.of()); }

    /**
     * The workspace's mail accounts (Manage > Connections), each with id, name, address, can_send and, when it cannot
     * send, why (N3, 16 Dec 2026). No secrets.
     */
    List<Map<String, Object>> mailSenders();

    /**
     * Sends one plain-text mail from a mail account, for the system (purpose names it in the audit, such as
     * "notifications"). Throws OoaException when the account is gone, cannot send, or the server refuses.
     */
    void sendMailFrom(String mailAccount, List<String> to, String subject, String body, String purpose);

    /** The mail addresses of people (user names, role:, team:), as the kernel resolves them. */
    List<String> addressesOf(java.util.Collection<String> people);

    /** The server-side runner's device id (serverless Agent APIs run there). */
    String serverlessDevice();

    /** Refuses an agent the server-side runner cannot run (screen steps, toolkits not allowed there). */
    void checkServerless(Map<String, Object> flow);

    /** Stores a new version of an agent as the person (as an import: no check-out needed), with every check-in check. */
    Map<String, Object> storeAgentVersion(User by, String path, Map<String, Object> flow, String comment, boolean production, String ip);

    /** Every module's tools for AI assistants (the MCP server lists and calls them). */
    List<McpTools> mcpTools();

    /** A trigger's settings (its config), as the trigger pollers read them. */
    Map<String, Object> triggerConfig(Map<String, Object> trigger);

    /** A mailbox over IMAP (as email triggers read it). */
    MailSource imapMailbox(String host, int port, boolean ssl, String user, String password, String folder, int timeoutMillis) throws IOException;

    /** A mailbox over POP3 (servers that offer POP3 only): read, never changed. */
    MailSource pop3Mailbox(String host, int port, boolean ssl, String user, String password, int timeoutMillis) throws IOException;

    /** A Microsoft 365 mailbox through Microsoft Graph, signed in as an app with a client secret. */
    MailSource graphMailbox(String tenantId, String clientId, String clientSecret, String mailbox, String folder) throws IOException;

    /**
     * A Microsoft 365 mailbox through Microsoft Graph, read with a person's sign-in (an access token from "Sign in with
     * Microsoft"): their own mailbox when mailbox is empty, or a shared mailbox they may read. Graph's address is
     * graph.microsoft.com, or OOA_MICROSOFT_GRAPH_URL (national clouds such as graph.microsoft.us).
     */
    MailSource graphMailbox(String accessToken, String mailbox, String folder);

    /** "Sign in with Microsoft" for Microsoft 365 mailboxes, shared with the kernel's Outlook trigger. */
    MicrosoftSignIns microsoftSignIn();

    /** Where mail rules can send emails besides the kernel's triggers (Mail accounts): Document Automation registers "process". */
    void mailTarget(String kind, MailTarget target);

    /** A place mail rules send emails to, such as a Document Automation process. */
    interface MailTarget {
        /** On saving a rule: checks the person may send emails to this target (throws when not); returns its name for people. */
        String check(User u, String target);
        /** One email for the target, as the rule's owner (asUser). */
        void deliver(MailDelivery d) throws IOException;
    }

    /**
     * One email a mail rule sends: the account and rule it came through, the person it acts as (the rule's owner), the
     * target, the email (from, to, subject, date, message_id, body_preview, mail_account, rule), its attachments, and
     * what the target reads (attachments, email or both).
     */
    record MailDelivery(String accountId, String accountName, String ruleId, String ruleName, String asUser, String target,
                        Map<String, Object> email, List<MailSource.Attachment> attachments, String readWhat) {}

    /**
     * The kernel's "Sign in with Microsoft" (device code flow; the sign-ins are kept in ms_signins, the lasting sign-in
     * encrypted with the vault key): whether it is offered, starting and following a person's sign-in, a sign-in as
     * kept (account, tenant, who started it, status; never the secret), and an access token for reading a mailbox.
     */
    interface MicrosoftSignIns {
        boolean ready();
        Map<String, Object> start(User u) throws IOException;
        Map<String, Object> poll(User u, String id) throws IOException;
        /** A sign-in as kept, or null. */
        Map<String, Object> row(String id);
        String accessToken(String id) throws IOException;
        /** Unfinished and failed sign-ins are forgotten after a day. */
        void cleanUp();
    }

    // ------------------------------------------------------------------ HTTP helpers for routes

    /** Sends a JSON answer. */
    void sendJson(HttpExchange ex, int status, Object body) throws IOException;

    /** Sends a file to download (Content-Disposition attachment), with the kernel's security headers. */
    void sendFile(HttpExchange ex, byte[] content, String contentType, String fileName) throws IOException;

    /** The request body, up to Settings > Largest upload (CR.TOO_LARGE beyond). */
    byte[] body(HttpExchange ex) throws IOException;

    /** The request body as a JSON object (CR.BAD_JSON otherwise). */
    Map<String, Object> jsonBody(HttpExchange ex) throws IOException;

    /** The request body parsed as JSON (an object, a list or a value; CR.BAD_JSON when it is not JSON). */
    Object jsonValue(HttpExchange ex) throws IOException;

    /** The bearer token or session cookie of a request, or null (a module checks its own tokens with it). */
    String requestToken(HttpExchange ex);

    /** The request's query parameters (decoded). */
    Map<String, String> query(HttpExchange ex);

    /** Settings > Largest upload, in bytes. */
    int maxBody();

    // ------------------------------------------------------------------ what a module adds

    /** A signed-in person's request under /api/{prefix}/...: the route after the prefix ("" for /api/{prefix}). */
    @FunctionalInterface interface UserRoute { void handle(HttpExchange ex, User u, String method, String route, String ip) throws IOException; }

    /** A runner's request at /api/agent/{route}, authenticated as that runner (the device). Returns the JSON answer. */
    @FunctionalInterface interface AgentRoute { Object handle(HttpExchange ex, Map<String, Object> device, Map<String, String> query) throws IOException; }

    /** A call from another service at /api/{route}, before sign-in: the module authenticates it (a service token). Returns the JSON answer. */
    @FunctionalInterface interface CallbackRoute { Object handle(HttpExchange ex, String ip) throws IOException; }

    /** Told around every check-in (and import) of an agent, workflow or form. */
    interface CheckinListener {
        /** Before the version is stored: throws OoaException to refuse it (code analysis rules that block check-in). */
        default void before(String path, Map<String, Object> flow) { }
        /** After the version is stored, in the same transaction (code analysis stores its report). */
        default void checkedIn(User by, String path, int version, Map<String, Object> flow, String comment) { }
    }

    /** Decides whether making a version live needs someone's approval first (production approval). */
    interface ProductionGate {
        /** True when production versions need approval now. */
        boolean required();
        /** Asks for a version to go live; returns the request. */
        Map<String, Object> request(User by, String path, int version, String comment, String ip);
    }

    /** The AI guardrails for an agent's runs (by its folder), merged into the run's job; null when none. */
    @FunctionalInterface interface Guardrails { Map<String, Object> forAgent(String path); }

    /** Told when something in the repository changed (a check-in, a version made live), for Git sync. */
    @FunctionalInterface interface RepositoryChange { void changed(String by, String message); }

    /** A request a running agent makes of One CommandCenter (raise_alert): the run, its user, the step's arguments and the audit actor. */
    @FunctionalInterface interface RunRequest { Map<String, Object> handle(Map<String, Object> run, User as, Map<String, Object> args, String actor); }

    /**
     * A request under /api/{prefix}/ before sign-in: the module authenticates it itself (an embed key, a task token). The
     * route is after the prefix. Returns false when it is not one of the module's public requests, so the kernel goes on
     * to sign the person in (a prefix may have public and signed-in routes).
     */
    @FunctionalInterface interface PublicRoute { boolean handle(HttpExchange ex, String method, String route, String ip) throws IOException; }

    /** The sites that may show a page in a frame, as a frame-ancestors list ("https://a.example https://b.example"), or null when there is no such page. */
    @FunctionalInterface interface FrameOrigins { String forPage(String id); }

    /** Told when a run (or a chain of suspended and resumed runs) ends: success, failed or stopped. */
    @FunctionalInterface interface RunEnded { void ended(Map<String, Object> run, String status, Map<String, Object> result); }

    /** A kernel event: its type (run.failed...) and its data, as Manage > Event subscriptions sends them. */
    @FunctionalInterface interface EventListener { void event(String type, Map<String, Object> data); }

    /** Task inbox tasks of a stage a module opens (One Chat's R3 approvals), whatever their kind. */
    interface TaskStage {
        /** Refuses (OoaException) a person completing the task, such as approving their own request. */
        default void checkComplete(User u, Map<String, Object> task) { }
        /** The task was decided; returns the id of a run it started, or null. */
        String decided(Map<String, Object> task, User u, String outcome, String comment, String ip);
    }

    /** Told when a run for a runner pool finds no online runner of it (demand, for pool auto-scaling). */
    @FunctionalInterface interface NoRunner { void forPool(String poolId); }

    /**
     * The workflow engine's side of the Task inbox (the orchestration module): what a workflow task shows (its workflow,
     * reference and stage bar), where a rejected approval goes, and the workflow continuing once a task is done.
     */
    interface WorkflowTasks {
        /** Fields to add to a workflow task in the inbox; runs caches workflow runs (by id) across one listing. */
        Map<String, Object> describe(Map<String, Object> task, Map<Object, Map<String, Object>> runs);
        /** Where a rejected approval goes: "end", "continue" or a stage id. */
        String onReject(Map<String, Object> task);
        /** The task is done: the workflow continues (event is approved, rejected or task_completed). */
        void completed(Map<String, Object> task, String event, Map<String, Object> result, String by, String forcedNext);
        /** Refuses (OoaException) completing the task this way: a rejection without the reason the step asks for, a second approval by the same person. */
        default void checkComplete(User u, Map<String, Object> task, String outcome, String comment) { }
    }

    /** Checks a definition kept in the repository (a workflow, a form) at check-in; returns the problems ({message, stage}). */
    @FunctionalInterface interface DefinitionCheck { List<Map<String, Object>> problems(Map<String, Object> definition); }

    /** Checks a value saved in Settings for a module's setting; throws OoaException (CR.BAD_INPUT) to refuse it. */
    @FunctionalInterface interface SettingCheck { void check(String value, boolean saas); }

    /** How the Task inbox treats a kind of task a module opens. */
    interface TaskKind {
        /** Whether the person sees the task (beyond being its assignee), from its data. */
        default boolean visible(User u, Map<String, Object> data, Map<String, Map<String, String>> folderEntries) { return true; }
        /** Why the task cannot be completed in the Task inbox (it closes elsewhere), or null when it can. */
        default String completeElsewhere() { return null; }
    }

    /** A trigger kind whose events a module pushes (nothing is polled). */
    @FunctionalInterface interface TriggerKind {
        /** A trigger's settings as stored, from what was sent when it was saved; throws OoaException (CR.BAD_INPUT) to refuse them. */
        Map<String, Object> config(Map<String, Object> request);
    }

    /** Tools a module offers AI assistants through One CommandCenter's MCP server, as the calling person. */
    interface McpTools {
        Set<String> names();
        List<Map<String, Object>> tools(User u);
        Map<String, Object> call(User u, String name, Map<String, Object> args, String ip);
        /** What the assistant is told about these tools (one or two sentences). */
        default String instructions() { return ""; }
    }

    /** What a module adds to a template's bundle when it is shared, and creates when it is installed. */
    interface TemplatePart {
        /** Adds the chosen items (by id) to the bundle being shared. */
        void addToBundle(User by, Map<String, Object> bundle, List<String> ids);
        /** Creates the bundle's items in the folder the template is installed in; returns each with its status. */
        List<Map<String, Object>> install(User by, Map<String, Object> bundle, String folder);
    }

    /**
     * Offers one of the module's objects to the rest of One CommandCenter by its type (its tests, and other modules
     * through an interface the kernel publishes); {@code Modules.service(type)} finds it.
     */
    <T> void provide(Class<T> type, T service);

    /** An object a module or the kernel offers by this type, or null when none does. */
    <T> T service(Class<T> type);

    // ------------------------------------------------------------------ the kernel's conventions, the same for every module

    /** The server-side runner's device id (to recognise its runs; serverlessDevice() also sets it up). */
    String SERVERLESS_DEVICE = com.oneofficeautomation.controlroom.ControlRoom.SERVERLESS_DEVICE_ID;

    /** How long after its last heartbeat a runner still counts as online. */
    java.time.Duration ONLINE = com.oneofficeautomation.controlroom.ControlRoom.ONLINE_WINDOW;

    /** A new id with a prefix ("idea_3f2a..."), as the kernel makes them. */
    /** A form's answers checked against its fields (required, types, choices), as the Task inbox checks a submitted form. */
    static Map<String, Object> checkAnswers(Map<String, Object> form, Map<String, Object> answers) { return com.oneofficeautomation.controlroom.TaskInbox.checkAnswers(form, answers); }

    static String id(String prefix) { return com.oneofficeautomation.controlroom.ControlRoom.newId(prefix); }

    /** Now, to the millisecond, as the kernel stores times. */
    static java.time.Instant now() { return com.oneofficeautomation.controlroom.ControlRoom.nowMillis(); }

    /** CR.FORBIDDEN: "You do not have permission to {what}". */
    static com.oneofficeautomation.sdk.OoaException denied(String what) { return com.oneofficeautomation.controlroom.ControlRoom.deniedTo(what); }

    /** A random token of this many bytes, URL-safe (embed keys, API keys), as the kernel makes them. */
    static String secureToken(int bytes) { return com.oneofficeautomation.controlroom.Security.token(bytes); }

    /** The SHA-256 of a text, in hex (how keys are kept: only their hash). */
    static String sha256(String text) { return com.oneofficeautomation.controlroom.Security.sha256(text); }

    /** Compares two secrets in constant time. */
    static boolean constantEquals(String a, String b) { return com.oneofficeautomation.controlroom.Security.constantEquals(a, b); }

    /** A folder path as the repository keeps it ("Finance/AP"); refuses one that is not valid (CR.BAD_PATH). */
    static String folderPath(String path) { return com.oneofficeautomation.controlroom.ControlRoom.normalizedFolder(path); }

    /** Who did it ("agent:… for ann") in at most max characters: a long name loses its beginning, never the person. */
    static String fitActor(String actor, int max) { return com.oneofficeautomation.controlroom.Audit.fitActor(actor, max); }

    /** The folder of a repository path ("Finance/AP/Post.flow.json" -> "Finance/AP"). */
    static String folderOf(String path) { return com.oneofficeautomation.controlroom.ControlRoom.folderOfPath(path); }

    /** One CSV line (with its line break), quoted and protected against spreadsheet formulas, as the kernel's exports write it. */
    static String csvRow(List<String> cells) { return com.oneofficeautomation.controlroom.ControlRoom.csvLine(cells); }

    /** Run review Q2: the SQL list of statuses a queue's service-level clock runs in (its sla_pause_deferred value given). */
    static String queueSlaStatuses(Object pauseDeferred) { return com.oneofficeautomation.controlroom.Platform.slaStatuses(pauseDeferred); }

    /** Checks a mail address (CR.BAD_INPUT when it is not one); returns it trimmed. */
    static String mailAddress(String address) { return com.oneofficeautomation.controlroom.ControlRoom.mailAddressChecked(address); }

    /** A person as the kernel represents them, from a users row. */
    static User userOf(Map<String, Object> row) { return com.oneofficeautomation.controlroom.ControlRoom.userFromRow(row); }

    /** A whole number from a request parameter, or the default when it is missing or not a number. */
    static int intOr(String value, int dflt) { return com.oneofficeautomation.controlroom.ControlRoom.intOrDefault(value, dflt); }

    /** The values of a filter that may name several, as a comma list; empty when none is given. */
    static List<String> listParam(String value) { return com.oneofficeautomation.controlroom.ControlRoom.listParam(value); }

    /** "column = ?" or "column IN (?, ...)" for the values, adding them to the parameters. */
    static String sqlIn(String column, List<String> values, List<Object> params) { return com.oneofficeautomation.controlroom.ControlRoom.sqlIn(column, values, params); }

    /** A time from a request parameter (an ISO instant or a date; a date's end with endOfDay), or null; anything else is CR.BAD_INPUT. */
    static java.time.Instant instant(String value, boolean endOfDay) { return com.oneofficeautomation.controlroom.ControlRoom.instantOf(value, endOfDay); }

    /** A simple PDF of a title and text lines (mailed reports), as the kernel writes them. */
    static byte[] textPdf(String title, List<String> lines) { return com.oneofficeautomation.controlroom.ControlRoom.textPdfOf(title, lines); }

    /** A comma list or a JSON list as trimmed texts, as the kernel reads them. */
    static List<String> csv(Object value) { return com.oneofficeautomation.controlroom.ControlRoom.csvList(value); }

    /** AWS Signature Version 4 headers for a request (calls to AWS APIs), as the kernel's external vaults sign them. */
    static Map<String, String> awsSigV4(String method, java.net.URI uri, Map<String, String> headers, String body, String accessKey, String secretKey,
                                        String region, String service, java.time.ZonedDateTime now) throws Exception {
        return com.oneofficeautomation.controlroom.vault.ExternalVaults.SigV4.sign(method, uri, headers, body, accessKey, secretKey, region, service, now);
    }

    /** CR.NOT_FOUND: "{what} not found". */
    static com.oneofficeautomation.sdk.OoaException notFound(String what) { return com.oneofficeautomation.controlroom.ControlRoom.notFoundError(what); }

    /** A part a module adds to every run's job when a runner takes it (Prompt skills: the skills the agent names). */
    @FunctionalInterface interface JobPart {
        /**
         * The part for this run: the agent's flow, its bundle (the agents it calls) and the person it runs as. Empty
         * when there is nothing to add; an OoaException fails the run before it starts, with the reason.
         */
        Map<String, Object> forJob(Map<String, Object> flow, Map<String, Object> bundle, String principal);
    }

    /** Adds a part, under this key, to the job of every run (the runner reads it there). */
    void jobPart(String key, JobPart part);

    /** Requests under /api/{prefix}/ from signed-in people. */
    void route(String prefix, UserRoute handler);

    /** Requests at /api/agent/{route} from runners. */
    void agentRoute(String route, AgentRoute handler);

    /** Requests at /api/{route} from another service, before sign-in (POST only). */
    void callbackRoute(String route, CallbackRoute handler);

    /** Requests under /api/{prefix}/ before sign-in, which the module authenticates itself. */
    void publicRoute(String prefix, PublicRoute handler);

    /**
     * A service of this module that may call the AI gateway (POST /api/ai/v1/chat, ADR-002, 4.0) with its token: name
     * (a-z, 0-9, -), purpose (recorded with each call: document, chat...), the name its calls are recorded under in AI
     * governance, and its current token (read on each call; blank: the service may not call).
     */
    void aiCaller(String name, String purpose, String recordedAs, java.util.function.Supplier<String> token);

    /**
     * The console page at /{path}/{id} (apps embedded in other sites: /embed/{link}), which the sites the module names
     * may frame; an unknown id gets 404.
     */
    void embeddablePage(String path, FrameOrigins origins);

    /** Tells the module when runs end (after the kernel's own follow-up: work items, KPIs, workflows). */
    void onRunEnded(RunEnded listener);

    /**
     * The kernel's events as they happen (the types of Manage > Event subscriptions: run.failed, runner.offline,
     * alert.raised...), whether or not anything outside subscribed to them (notifications, G2 N1, 16 Dec 2026). Called in
     * the thread that caused the event, sometimes inside a database transaction: the listener only queues the event
     * for its own worker; it never blocks, waits or touches the database.
     */
    void onEvent(EventListener listener);

    /** Tasks whose stage the module owns (One Chat: chat_approval). */
    void taskStage(String stage, TaskStage rules);

    /** Told around every check-in. */
    void checkinListener(CheckinListener listener);

    /** Told inside every repository folder rename or move, in its transaction (Manage review PO1: folder policies move along). */
    void onFolderRenamed(com.oneofficeautomation.controlroom.repository.FolderRenameHooks.Listener listener);

    /**
     * As above, for things people know by name (entities, outside tools): the mover answers how many it moved, and the
     * rename says so under the key given in what.
     */
    void onFolderRenamed(String what, com.oneofficeautomation.controlroom.repository.FolderRenameHooks.Mover mover);

    /**
     * Told inside every move or rename of an agent or of a folder, in its transaction: for what a module keeps by agent
     * path. {@link #movedPath} gives a kept path's new value.
     */
    void onPathMoved(com.oneofficeautomation.controlroom.repository.FolderRenameHooks.Listener listener);

    /** The path after from (an agent or a folder) moved to to, or null when it did not move. */
    static String movedPath(String path, String from, String to) { return com.oneofficeautomation.controlroom.repository.FolderRenameHooks.moved(path, from, to); }

    /** The production gate (one module at most). */
    void productionGate(ProductionGate gate);

    /** AI guardrails for runs. */
    void guardrails(Guardrails source);

    /** Tells whoever follows repository changes (Git sync) that something changed. */
    void repositoryChanged(String by, String message);

    /** Follows repository changes (Git sync). */
    void onRepositoryChanged(RepositoryChange listener);

    /** Answers a running agent's request of this name (POST /api/agent/request with call). */
    void runRequest(String call, RunRequest handler);

    /** Hears when a pool has work but no online runner. */
    void onNoRunner(NoRunner listener);

    /**
     * A permission of this module (area.action, such as docs.review), for its routes' checks and custom roles; the
     * built-in roles named (viewer, bot_runner, bot_creator) have it, administrators always do. Without the module the
     * permission is not offered.
     */
    void permission(String name, String... builtInRoles);

    /** The workflow engine behind the Task inbox's workflow tasks (one module may register it). */
    void workflowTasks(WorkflowTasks source);

    /** Validates repository files whose name ends with suffix (".process.json") at check-in, instead of the agent schema. */
    void definitionCheck(String suffix, DefinitionCheck check);

    /** A job on One CommandCenter's clock, on the cluster's leader only, first after the delay. Failures are ignored until the next turn. */
    void every(Duration delay, Duration period, Runnable job);

    /** A setting with its default (its type sets how Settings saves it) and its check. */
    void defineSetting(String key, Object defaultValue, SettingCheck check);

    /** A kind of Task inbox task the module opens. */
    void taskKind(String kind, TaskKind rules);

    /** A trigger kind (at most 20 characters) with its label, whose events the module reports with {@link #fireTrigger}. */
    void triggerKind(String kind, String label, TriggerKind rules);

    /** Tools for AI assistants. */
    void mcpTools(McpTools tools);

    /** A part of template bundles. */
    void templatePart(TemplatePart part);
}
