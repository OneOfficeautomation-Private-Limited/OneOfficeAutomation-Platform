package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.module.Times;
import com.oneofficeautomation.controlroom.auth.Directory;
import com.oneofficeautomation.controlroom.runs.QueueTools;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.OoaException;
import com.oneofficeautomation.sdk.PackageRegistry;

import java.time.*;
import java.util.*;

import static com.oneofficeautomation.controlroom.ControlRoom.*;
import com.oneofficeautomation.controlroom.ControlRoom.User;

/**
 * One CommandCenter platform services added in Part 4: settings, custom roles, API keys, runner pools, work queues,
 * central model connections, holiday calendars and the toolkit manager. Every method checks a permission and writes
 * the audit trail, like ControlRoom.
 */
public final class Platform {
    private final ControlRoom cr;

    ControlRoom cr() { return cr; }
    private final Db db;
    private final PackageRegistry registry;

    /** Work queue upgrades (G31): tags, unlock, delete by filter, copy and move, unique references, encrypted data, agents' commands. */
    public final QueueTools queueTools;

    Platform(ControlRoom cr, PackageRegistry registry) { this.cr = cr; this.db = cr.db; this.registry = registry; this.queueTools = new QueueTools(cr, this); this.settingsAdmin = new SettingsAdmin(cr, this); }

    /** Guarded settings, history, reset, export and import (Manage review PL2, PL3). */
    public final SettingsAdmin settingsAdmin;

    // ===================== settings =====================

    /**
     * The Help menu's addresses (Phase 3.10, P8) and the built-in one each uses while its setting is empty: the downloads
     * portal's release page at this version's entry, the support portal and its request form. "off" hides the item.
     */
    static final Map<String, String> HELP_MENU_ADDRESSES = Map.of(
            "help_release_notes_url", "https://downloads.oneofficeautomation.com/releases/index.html#v" + ControlRoom.VERSION,
            "help_support_url", "https://support.oneofficeautomation.com/",
            "help_feedback_url", "https://support.oneofficeautomation.com/tickets/new");

    /** The link service's key of each Help menu address (G3, 16 Dec 2026): the docs site's /go table says where it goes. */
    static final Map<String, String> HELP_MENU_KEYS = Map.of(
            "help_release_notes_url", "menu:release-notes", "help_support_url", "menu:support", "help_feedback_url", "menu:feedback");
    static final String DEFAULT_DOCS_BASE = "https://docs.oneofficeautomation.com/";

    /**
     * A Help menu address as people get it: the setting; when it is empty, the docs site's link service for the item
     * (help_link_mode "service", the default: go?k=menu:...&v=VERSION, so the address changes on the docs site without
     * a release; Release notes opens the release page at this version, or at its top, the latest release), or the
     * built-in address with help_link_mode "direct". "off" stays "off".
     */
    public String helpAddress(String key) {
        String s = String.valueOf(setting(key) == null ? "" : setting(key)).trim();
        if (!s.isEmpty()) return s;
        if (!"direct".equals(String.valueOf(setting("help_link_mode"))) && HELP_MENU_KEYS.containsKey(key)) {
            String base = String.valueOf(setting("help_docs_base") == null ? "" : setting("help_docs_base")).trim();
            if (base.isEmpty()) base = DEFAULT_DOCS_BASE;
            if (!base.endsWith("/")) base += "/";
            return base + "go?k=" + java.net.URLEncoder.encode(HELP_MENU_KEYS.get(key), java.nio.charset.StandardCharsets.UTF_8)
                    + "&v=" + java.net.URLEncoder.encode(ControlRoom.VERSION, java.nio.charset.StandardCharsets.UTF_8) + "&kind=doc";
        }
        return HELP_MENU_ADDRESSES.get(key);
    }

    /** Defaults for settings an administrator can change. */
    static final Map<String, Object> DEFAULTS = new LinkedHashMap<>();
    /** Checks of the settings feature modules define (ModuleContext.defineSetting). */
    static final Map<String, ModuleContext.SettingCheck> MODULE_CHECKS = new java.util.concurrent.ConcurrentHashMap<>();

    /** A feature module's setting: its default (the type sets how it is saved) and its check. A kernel setting keeps its own. */
    static synchronized void defineModuleSetting(String key, Object defaultValue, ModuleContext.SettingCheck check) {
        if (!key.matches("[a-z][a-z0-9_]{1,79}")) throw new IllegalArgumentException("A setting key is lower case letters, digits and _: " + key);
        if (DEFAULTS.containsKey(key) && !MODULE_KEYS.contains(key)) throw new IllegalStateException("The setting " + key + " is the kernel's");
        MODULE_KEYS.add(key);
        DEFAULTS.put(key, defaultValue);
        if (check != null) MODULE_CHECKS.put(key, check); else MODULE_CHECKS.remove(key);
    }

    /** The settings feature modules defined (their own, defined again when another One CommandCenter starts in this process). */
    private static final Set<String> MODULE_KEYS = java.util.concurrent.ConcurrentHashMap.newKeySet();
    static {
        DEFAULTS.put("announcement", "");
        DEFAULTS.put("inactive_user_days", 0);
        DEFAULTS.put("session_hours", 8);
        DEFAULTS.put("max_upload_mb", 25);   // Excel work items and licence files travel inside JSON, as Base64
        DEFAULTS.put("queue_poll_seconds", 15);
        DEFAULTS.put("serverless_max_minutes", 5);      // the longest a serverless Agent API run may last (G55)
        DEFAULTS.put("serverless_parallel", 4);         // how many serverless runs at once
        DEFAULTS.put("default_minutes_saved", 0);
        DEFAULTS.put("hourly_cost", 0);   // what an hour of the manual work costs, for money saved (Value)
        DEFAULTS.put("currency", "");     // its currency, ISO 4217 (INR, USD, EUR)
        DEFAULTS.put("public_url", "");
        // Settings > Connections > Microsoft app ID: the app "Sign in with Microsoft" uses for Microsoft 365 mailboxes
        // (email inboxes, Outlook triggers); empty: OOA's own multi-tenant app. A customer may register their own.
        DEFAULTS.put("microsoft_app_id", "");
        DEFAULTS.put("sso_issuer", "");
        DEFAULTS.put("sso_client_id", "");
        DEFAULTS.put("sso_client_secret_ref", "");
        DEFAULTS.put("sso_default_role", "");
        DEFAULTS.put("sso_group_roles", "");
        DEFAULTS.put("sso_label", "");
        DEFAULTS.put("mcp_agents", "");
        DEFAULTS.put("mcp_runner", "");
        DEFAULTS.put("mcp_timeout_seconds", 120);
        DEFAULTS.put("run_retention_days", 0);
        DEFAULTS.put("run_log_retention_days", 0);
        DEFAULTS.put("syslog_target", "");
        DEFAULTS.put("syslog_protocol", "udp");
        DEFAULTS.put("ip_allow_list", "");
        // load balancers and reverse proxies whose X-Forwarded-For header names the client (addresses or CIDR ranges)
        DEFAULTS.put("trusted_proxies", "");
        DEFAULTS.put("max_sessions_per_user", 5);
        DEFAULTS.put("password_min_length", 12);
        DEFAULTS.put("block_executable_uploads", 0);
        DEFAULTS.put("mfa_required", 0);                // 3 (G4): required for the roles in mfa_required_roles
        DEFAULTS.put("mfa_required_roles", "");
        DEFAULTS.put("production_approval", 0);
        DEFAULTS.put("runner_auto_update", 0);
        DEFAULTS.put("runner_cpu_max", 0);          // a runner above this CPU use (%) takes no new work; 0: no limit
        DEFAULTS.put("runner_mem_max", 0);          // the same for memory use (%)
        DEFAULTS.put("runner_screen_pictures", 0);  // administrators may ask a runner for a picture of its screen
        DEFAULTS.put("git_remote_url", "");
        DEFAULTS.put("git_branch", "main");
        DEFAULTS.put("git_username", "");
        DEFAULTS.put("git_token_ref", "");
        DEFAULTS.put("git_auto_push", 0);
        DEFAULTS.put("temporary_runner_hours", 8);
        DEFAULTS.put("audit_retention_days", 0);
        DEFAULTS.put("vault_trash_days", 30);           // manage review V6: deleted credentials can be restored this long
        DEFAULTS.put("vault_expiry_notice_days", 14);   // manage review V8: owners are told this many days before a credential expires; 0: never
        DEFAULTS.put("vault_refuse_expired", 0);        // manage review V8: runs are refused expired credentials
        DEFAULTS.put("backup_hours", 0);
        DEFAULTS.put("repo_files_folder", "");
        DEFAULTS.put("password_history", 0);
        DEFAULTS.put("password_max_days", 0);
        DEFAULTS.put("ai_call_retention_days", 0);
        DEFAULTS.put("ai_feedback_retention_days", 365);   // Phase 4.13: thumbs and comments on AI answers, a year unless changed
        DEFAULTS.put("ai_enabled", 1);       // item 4n: AI on; an administrator can switch it off for every agent
        DEFAULTS.put("ai_log_content", 0);   // item 4n: only metadata is logged unless an administrator turns this on
        // the AI gateway (/api/ai/v1, 4.0): the organisation's instructions added to every call through it (AGT-5),
        // personal data masked, the largest request (MB, page images included), and how early a retiring model is flagged
        DEFAULTS.put("ai_guardrail_prompt", "");
        DEFAULTS.put("ai_gateway_mask_pii", 1);
        DEFAULTS.put("ai_gateway_max_mb", 20);
        DEFAULTS.put("ai_model_retire_warn_days", 60);
        DEFAULTS.put("ai_default_connection", "");   // the gateway's default connection (Model names); empty: the first by name
        DEFAULTS.put("ai_model_hosts", "");   // manage review CN1: hosts model connections may use (comma list, *.example.com); empty: any
        DEFAULTS.put("work_item_retention_days", 0);
        DEFAULTS.put("runner_usage_retention_days", 90);   // runners' CPU and memory history (29 Nov 2026); 0 = always
        DEFAULTS.put("trigger_history_retention_days", 90);   // each trigger's firings (Phase 3.9); 0 = always
        DEFAULTS.put("trigger_pending_retention_days", 7);   // run review S15: trigger events set aside after their last try (they can hold personal data)
        DEFAULTS.put("backup_keep_days", 7);
        DEFAULTS.put("backup_folder", "");
        DEFAULTS.put("template_catalog_url", "");   // empty: the store's signed catalogue (Templates.DEFAULT_URL); "off": none
        DEFAULTS.put("store_url", "");   // empty: https://store.oneofficeautomation.com; "off": no store (Get from Store, 3 Dec 2026)
        DEFAULTS.put("runner_secret_days", 30);
        DEFAULTS.put("saml_idp_sso_url", "");
        DEFAULTS.put("saml_idp_entity_id", "");
        DEFAULTS.put("saml_idp_certificate", "");
        DEFAULTS.put("saml_sp_entity_id", "");
        DEFAULTS.put("saml_label", "");
        DEFAULTS.put("mail_smtp_host", "");
        DEFAULTS.put("mail_smtp_port", 587);
        DEFAULTS.put("mail_smtp_security", "starttls");
        DEFAULTS.put("mail_smtp_user", "");
        DEFAULTS.put("mail_smtp_password_ref", "");
        DEFAULTS.put("mail_from", "");
        DEFAULTS.put("license_mail_to", "");
        DEFAULTS.put("switched_off_roles", "");
        DEFAULTS.put("mcp_oauth_audience", "");
        DEFAULTS.put("mcp_oauth_scope", "");
        DEFAULTS.put("outbound_proxy", "");
        DEFAULTS.put("outbound_proxy_bypass", "");
        // sign-in and security (Settings item 4, 1 Nov 2026)
        DEFAULTS.put("password_needs_mixed_case", 0);   // upper- and lower-case letters
        DEFAULTS.put("password_needs_symbol", 0);       // a character that is not a letter or digit
        DEFAULTS.put("password_min_days", 0);           // days before a new password may be changed again
        DEFAULTS.put("password_expiry_warn_days", 0);   // warn this many days before a password must be changed
        DEFAULTS.put("lockout_attempts", 5);            // wrong passwords before the account is locked; 0: never locked
        DEFAULTS.put("lockout_minutes", 15);
        DEFAULTS.put("idle_minutes", 0);                // the console signs out after this long without activity; 0: off
        DEFAULTS.put("signin_notice", "");              // shown on the sign-in page (terms of use, a consent statement)
        DEFAULTS.put("signin_notice_accept", 0);        // people tick it before they can sign in
        DEFAULTS.put("api_key_max_days", 0);            // the longest an API key may last; 0: up to 730 days, or no end
        // help links (13 Nov 2026 round 3, item 6): where every Docs and Video link points; empty: the product's own
        // addresses. A company without internet points these at its own copy of the documentation and videos.
        DEFAULTS.put("help_docs_base", "");
        DEFAULTS.put("help_video_base", "");
        // G1 (16 Dec 2026): how the links are made. service: every link goes by key to the docs site's link service
        // (<docs address>/go?k=<key>), which opens the page or video or shows Coming soon, so links change there without
        // a product release; direct: the old rule (<docs address><version>/<path>, <video address><path>), for a copy
        // that has no link service. Video opens in a new tab, or in the side panel (direct addresses only: the link
        // service cannot be shown inside the product).
        DEFAULTS.put("help_link_mode", "service");
        DEFAULTS.put("help_video_open", "tab");
        // the Help menu's other addresses (Phase 3.10): empty: our portal pages; off: the item is hidden (offline or private installs)
        DEFAULTS.put("help_release_notes_url", "");
        DEFAULTS.put("help_support_url", "");
        DEFAULTS.put("help_feedback_url", "");
        // runners and runs (Settings item 4, batch 2)
        DEFAULTS.put("runner_registration_open", 1);    // new runners may register with a key
        DEFAULTS.put("runner_require_https", 0);        // runners connect only over HTTPS (this computer always may)
        DEFAULTS.put("runs_refuse_offline_runner", 0);  // a run for a runner that is offline is refused instead of waiting
        DEFAULTS.put("trigger_max_failures", 0);        // a trigger is switched off after this many failed runs in a row; 0: never
        DEFAULTS.put("trigger_failure_grace_days", 0);  // ...only when the first of those failed runs is at least this many days old; 0: no wait
        DEFAULTS.put("run_max_hours", 24);              // the longest a run may last on a runner (RUN.TIMEOUT after it); older runners keep 24
        DEFAULTS.put("queue_abandon_hours", 0);         // a work item in progress longer than this is marked failed (abandoned); 0: never
        DEFAULTS.put("runner_error_screenshots", 1);    // runners take a picture of the screen when a step fails (a Catch block asks)
        DEFAULTS.put("studio_agents_md", 1);            // Studio writes AGENTS.md and CLAUDE.md for coding assistants into a workspace that has none (Phase 1.8)
        // the run window on a runner's screen while an agent runs (item 1, 21 Nov 2026)
        DEFAULTS.put("run_window_show", 1);             // shown for runs on a runner with a signed-in desktop (not headless runs)
        DEFAULTS.put("run_window_size", 1);             // 0 small, 1 medium, 2 large
        DEFAULTS.put("run_window_minimised", 0);        // starts as the small tab at the screen edge
        DEFAULTS.put("run_window_controls", 1);         // Pause and Stop on the window
        DEFAULTS.put("run_window_per_run", 1);          // people may choose for one run in Run now
        // notifications, region, SIEM, promotion and this environment (Settings item 4, batch 3)
        DEFAULTS.put("notify_run_failed", 0);           // e-mail the person who started a run when it fails
        DEFAULTS.put("notify_task_assigned", 0);        // e-mail the people a workflow task is given to
        // approving outside the Task inbox (G43)
        DEFAULTS.put("task_action_links", 0);           // approvals carry each person's own signed Approve and Reject links (needs public_url)
        DEFAULTS.put("task_link_hours", 72);            // how long those links work
        DEFAULTS.put("teams_approval_webhook_ref", ""); // a vault reference to a Teams Workflows webhook address: new tasks post a card there
        DEFAULTS.put("push_server", "");                // an ntfy server for phone notifications, e.g. https://ntfy.sh or one on the company network
        DEFAULTS.put("push_token_ref", "");             // a vault reference to that server's access token, when it needs one
        // G45: what a Citizen Developer seat cannot check in (scripts, code, the command line)
        DEFAULTS.put("citizen_blocked_toolkits", "ooa.script, ooa.dotnet, ooa.shell, ooa.application");
        DEFAULTS.put("default_time_zone", "");          // for new schedules; empty: the person's own time zone (UTC through the API)
        DEFAULTS.put("siem_https_url", "");             // audit entries also go to this HTTPS collector (Splunk HEC, Sentinel, Elastic...)
        DEFAULTS.put("siem_https_token_ref", "");       // a vault reference to its token
        DEFAULTS.put("siem_https_auth", "bearer");      // bearer or splunk (Authorization: Splunk <token>)
        DEFAULTS.put("promotion_targets", "");          // the only One CommandCenters agents may be promoted to; empty: any
        DEFAULTS.put("environment_label", "");          // shown in the top bar and on the sign-in page, e.g. Development, Test, Production
        DEFAULTS.put("environment_colour", "blue");     // blue, green, amber, red or grey
        // Business (Operational Insights step 2): this year's savings goal; set with insights.admin on the Value tab
        DEFAULTS.put("value_goal_hours", 0);
        DEFAULTS.put("value_goal_money", 0);
        // sign-in with Active Directory or LDAP (Settings item 4f): passwords stay in the directory
        DEFAULTS.put("ldap_urls", "");                  // ldaps://dc1.example.com:636, more for failover; empty: off
        DEFAULTS.put("ldap_base_dn", "");               // where people are found, e.g. DC=corp,DC=example,DC=com
        DEFAULTS.put("ldap_bind_dn", "");               // the service account that finds them
        DEFAULTS.put("ldap_bind_password_ref", "");     // its password: a vault reference
        DEFAULTS.put("ldap_user_filter", "(|(sAMAccountName={0})(userPrincipalName={0}))");
        DEFAULTS.put("ldap_name_attribute", "sAMAccountName");   // the user name an account gets
        DEFAULTS.put("ldap_nested_groups", 0);          // AD: groups inside groups count too
        // agents may save credentials in the vault (gap G30): off until an administrator switches it on
        DEFAULTS.put("agents_write_credentials", 0);
        // event subscriptions (gap G38): receivers at plain http:// addresses, and at private or local addresses
        DEFAULTS.put("events_allow_http", 0);
        DEFAULTS.put("events_allow_private", 0);
        // manage review PL7/PL8: receivers inside your own network allowed one by one (host names, *.domain, addresses or ranges);
        // a subscription pauses after this many deliveries fail in a row (0: never); delivered and failed deliveries are kept this long
        DEFAULTS.put("events_internal_allow", "");
        DEFAULTS.put("events_pause_after_failures", 20);
        DEFAULTS.put("events_delivery_log_days", 7);
        // trace export to an OpenTelemetry collector (Phase 4.11): off; set on Manage > Event subscriptions (events.manage)
        DEFAULTS.put("otlp_enabled", 0);
        DEFAULTS.put("otlp_url", "");
        DEFAULTS.put("otlp_headers", "");   // [{"name": "...", "ref": "vault folder/credential/attribute"}]
    }

    static final List<String> ENVIRONMENT_COLOURS = List.of("blue", "green", "amber", "red", "grey");
    /** help_link_mode and help_video_open (G1, 16 Dec 2026): the first of each is the default. */
    static final List<String> HELP_LINK_MODES = List.of("service", "direct");
    static final List<String> HELP_VIDEO_OPEN = List.of("tab", "panel");

    /** The allowed range of each number setting (the console uses the same limits). */
    static final Map<String, long[]> RANGES = Map.ofEntries(
        Map.entry("inactive_user_days", new long[] { 0, 3650 }),
        Map.entry("session_hours", new long[] { 1, 720 }),
        Map.entry("max_upload_mb", new long[] { 1, 1024 }),
        Map.entry("queue_poll_seconds", new long[] { 3, 3600 }),
        Map.entry("serverless_max_minutes", new long[] { 1, 60 }),
        Map.entry("serverless_parallel", new long[] { 1, 16 }),
        Map.entry("default_minutes_saved", new long[] { 0, 100000 }),
        Map.entry("hourly_cost", new long[] { 0, 100000 }),
        Map.entry("mcp_timeout_seconds", new long[] { 10, 3600 }),
        Map.entry("run_retention_days", new long[] { 0, 36500 }),
        Map.entry("run_log_retention_days", new long[] { 0, 36500 }),
        Map.entry("max_sessions_per_user", new long[] { 1, 50 }),
        Map.entry("password_min_length", new long[] { 12, 64 }),
        Map.entry("block_executable_uploads", new long[] { 0, 1 }),
        Map.entry("mfa_required", new long[] { 0, 3 }),
        Map.entry("production_approval", new long[] { 0, 1 }),
        Map.entry("runner_auto_update", new long[] { 0, 1 }),
        Map.entry("runner_cpu_max", new long[] { 0, 100 }),
        Map.entry("runner_mem_max", new long[] { 0, 100 }),
        Map.entry("runner_screen_pictures", new long[] { 0, 1 }),
        Map.entry("git_auto_push", new long[] { 0, 1 }),
        Map.entry("temporary_runner_hours", new long[] { 1, 720 }),
        Map.entry("audit_retention_days", new long[] { 0, 36500 }),
        Map.entry("vault_trash_days", new long[] { 1, 365 }),
        Map.entry("vault_expiry_notice_days", new long[] { 0, 365 }),
        Map.entry("vault_refuse_expired", new long[] { 0, 1 }),
        Map.entry("backup_hours", new long[] { 0, 168 }),
        Map.entry("password_history", new long[] { 0, 24 }),
        Map.entry("password_max_days", new long[] { 0, 3650 }),
        Map.entry("ai_call_retention_days", new long[] { 0, 36500 }),
        Map.entry("ai_feedback_retention_days", new long[] { 0, 36500 }),
        Map.entry("ai_enabled", new long[] { 0, 1 }),
        Map.entry("ai_log_content", new long[] { 0, 1 }),
        Map.entry("ai_gateway_mask_pii", new long[] { 0, 1 }),
        Map.entry("ai_gateway_max_mb", new long[] { 1, 200 }),
        Map.entry("ai_model_retire_warn_days", new long[] { 0, 365 }),
        Map.entry("work_item_retention_days", new long[] { 0, 36500 }),
        Map.entry("runner_usage_retention_days", new long[] { 0, 36500 }),
        Map.entry("trigger_history_retention_days", new long[] { 0, 36500 }),
        Map.entry("trigger_pending_retention_days", new long[] { 1, 90 }),
        Map.entry("backup_keep_days", new long[] { 1, 3650 }),
        Map.entry("runner_secret_days", new long[] { 0, 365 }),
        Map.entry("mail_smtp_port", new long[] { 1, 65535 }),
        Map.entry("password_needs_mixed_case", new long[] { 0, 1 }),
        Map.entry("password_needs_symbol", new long[] { 0, 1 }),
        Map.entry("password_min_days", new long[] { 0, 365 }),
        Map.entry("password_expiry_warn_days", new long[] { 0, 60 }),
        Map.entry("lockout_attempts", new long[] { 0, 20 }),
        Map.entry("lockout_minutes", new long[] { 1, 1440 }),
        Map.entry("idle_minutes", new long[] { 0, 1440 }),
        Map.entry("signin_notice_accept", new long[] { 0, 1 }),
        Map.entry("api_key_max_days", new long[] { 0, 730 }),
        Map.entry("runner_registration_open", new long[] { 0, 1 }),
        Map.entry("runner_require_https", new long[] { 0, 1 }),
        Map.entry("runs_refuse_offline_runner", new long[] { 0, 1 }),
        Map.entry("trigger_max_failures", new long[] { 0, 100 }),
        Map.entry("trigger_failure_grace_days", new long[] { 0, 30 }),
        Map.entry("run_max_hours", new long[] { 1, 168 }),
        Map.entry("queue_abandon_hours", new long[] { 0, 720 }),
        Map.entry("runner_error_screenshots", new long[] { 0, 1 }),
        Map.entry("studio_agents_md", new long[] { 0, 1 }),
        Map.entry("run_window_show", new long[] { 0, 1 }),
        Map.entry("run_window_size", new long[] { 0, 2 }),
        Map.entry("run_window_minimised", new long[] { 0, 1 }),
        Map.entry("run_window_controls", new long[] { 0, 1 }),
        Map.entry("run_window_per_run", new long[] { 0, 1 }),
        Map.entry("agents_write_credentials", new long[] { 0, 1 }),
        Map.entry("events_allow_http", new long[] { 0, 1 }),
        Map.entry("events_allow_private", new long[] { 0, 1 }),
        Map.entry("events_pause_after_failures", new long[] { 0, 1000 }),
        Map.entry("events_delivery_log_days", new long[] { 1, 90 }),
        Map.entry("otlp_enabled", new long[] { 0, 1 }),
        Map.entry("notify_run_failed", new long[] { 0, 1 }),
        Map.entry("notify_task_assigned", new long[] { 0, 1 }),
        Map.entry("task_action_links", new long[] { 0, 1 }),
        Map.entry("task_link_hours", new long[] { 1, 720 }),
        Map.entry("value_goal_hours", new long[] { 0, 100_000_000 }),
        Map.entry("ldap_nested_groups", new long[] { 0, 1 }),
        Map.entry("value_goal_money", new long[] { 0, 1_000_000_000_000L }));

    /** Settings are read on every request (session length, upload size), so they are kept for a few seconds; a change clears the copy. */
    private volatile Map<String, Object> cached;
    private volatile long cachedAt;
    // counts changes to the settings: a read that a change overlapped is not kept (it may hold the values from before)
    private long settingsChanges;
    private final Object cacheLock = new Object();

    /**
     * Defaults that differ on the cloud (a workspace of a region): two-step sign-in required for administrators (G4,
     * 16 Dec 2026). An administrator may still change it; on-premises the plain default stays.
     */
    static final Map<String, Object> CLOUD_DEFAULTS = Map.of("mfa_required", 1);

    /** The default of a setting here: the cloud's when this is a cloud workspace, else the plain one. */
    public Object defaultOf(String name) { return cr.tenant != null && CLOUD_DEFAULTS.containsKey(name) ? CLOUD_DEFAULTS.get(name) : DEFAULTS.get(name); }

    public Map<String, Object> settings() {
        Map<String, Object> c = cached;
        if (c != null && System.currentTimeMillis() - cachedAt < 5000) return new LinkedHashMap<>(c);
        long changes = settingsChanges();
        Map<String, Object> out = readSettings();
        keepSettings(out, changes);
        return new LinkedHashMap<>(out);
    }

    /** The settings as they are in the database now, with the defaults for those never set. */
    Map<String, Object> readSettings() {
        Map<String, Object> out = new LinkedHashMap<>(DEFAULTS);
        if (cr.tenant != null) out.putAll(CLOUD_DEFAULTS);
        // only the settings people may change; internal rows (the evaluation start) stay out of view
        for (Map<String, Object> r : db.query("SELECT name, json_value FROM settings")) if (DEFAULTS.containsKey((String) r.get("name"))) out.put((String) r.get("name"), JsonLite.parse((String) r.get("json_value")));
        return out;
    }

    long settingsChanges() { synchronized (cacheLock) { return settingsChanges; } }

    /** Keeps a read as the copy for 5 seconds, unless a change was saved since the read began. */
    void keepSettings(Map<String, Object> read, long changesBefore) {
        synchronized (cacheLock) {
            if (settingsChanges != changesBefore) return;
            cached = read; cachedAt = System.currentTimeMillis();
        }
    }

    /** A change was saved: the copy goes, and reads that began before it are not kept. */
    void forgetSettings() {
        synchronized (cacheLock) { settingsChanges++; cached = null; }
    }

    public Object setting(String name) { return settings().get(name); }

    /** The built-in roles switched off in Settings (read on every permission check, so kept with the settings copy). */
    Set<String> switchedOffRoles() {
        String s = String.valueOf(setting("switched_off_roles"));
        if (s.isBlank()) return Set.of();
        return new HashSet<>(Arrays.asList(s.split(",")));
    }

    /**
     * One CommandCenter's own outgoing connections (single sign-on, SAML metadata, Git, model connections, external
     * vaults, webhooks it calls) go through this proxy when set: http://host:port, with host names to reach directly.
     * Applied at start and when the setting changes, through Java's proxy settings.
     */
    private volatile boolean proxyApplied;

    void applyOutboundProxy() {
        String p = String.valueOf(setting("outbound_proxy")).trim(), bypass = String.valueOf(setting("outbound_proxy_bypass")).trim();
        if (p.isEmpty()) {
            // only undo what this setting did: proxy properties given to Java at start (JAVA_OPTS) stay
            if (proxyApplied) for (String k : List.of("http.proxyHost", "http.proxyPort", "https.proxyHost", "https.proxyPort", "http.nonProxyHosts")) System.clearProperty(k);
            proxyApplied = false;
            return;
        }
        proxyApplied = true;
        java.net.URI u = java.net.URI.create(p);
        for (String scheme : List.of("http", "https")) { System.setProperty(scheme + ".proxyHost", u.getHost()); System.setProperty(scheme + ".proxyPort", String.valueOf(u.getPort())); }
        // this computer is always reached directly (the built-in runner and Studio listener)
        String direct = "localhost|127.*|[::1]" + (bypass.isEmpty() ? "" : "|" + String.join("|", bypass.split("[,;\\s|]+")));
        System.setProperty("http.nonProxyHosts", direct);
    }

    public int intSetting(String name) { Object v = setting(name); return v instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(v)); }

    /** The addresses agents may be promoted to (Settings), without a trailing slash and in lower case; empty: any. */
    public List<String> promotionTargets() {
        List<String> out = new ArrayList<>();
        for (String t : String.valueOf(setting("promotion_targets")).split("[,;\\s]+"))
            if (!t.isBlank()) out.add(t.trim().replaceAll("/+$", "").toLowerCase(Locale.ROOT));
        return out;
    }

    /** This environment's name and colour (Settings), for the top bar and the sign-in page; null when none is set. */
    Map<String, Object> environment() {
        String label = String.valueOf(setting("environment_label")).trim();
        return label.isEmpty() ? null : Map.of("label", label, "colour", String.valueOf(setting("environment_colour")));
    }

    /** Checks every change first (known name, whole number in its range, address format), then saves them all in one transaction. */
    public Map<String, Object> updateSettings(User by, Map<String, Object> changes, String ip) { return updateSettings(by, changes, ip, false); }

    /**
     * As updateSettings, for a person's request (the console, the API, reset and import): a change that weakens protection
     * needs its confirmation and the person's password (Manage review PL2, SettingsAdmin).
     */
    public Map<String, Object> updateSettingsGuarded(User by, Map<String, Object> changes, String ip) { return updateSettings(by, changes, ip, true); }

    private Map<String, Object> updateSettings(User by, Map<String, Object> changes, String ip, boolean guarded) {
        cr.require(by, "settings.manage", "change settings");
        changes = new LinkedHashMap<>(changes);
        Object confirm = changes.remove("_confirm");   // PL2: the confirmation of a guarded change ({"password": ...})
        Map<String, Object> clean = new LinkedHashMap<>();
        for (var e : changes.entrySet()) {
            String k = e.getKey();
            if (!DEFAULTS.containsKey(k)) throw new OoaException("CR.BAD_INPUT", "Unknown setting '" + k + "'", "Settings: " + DEFAULTS.keySet());
            // Phase 4.11: trace export is set where its address and vault references are checked
            if (k.startsWith("otlp_")) throw new OoaException("CR.BAD_INPUT", "Trace export is set on Manage > Event subscriptions", "Open Manage > Event subscriptions > Trace export.");
            Object v = e.getValue();
            if (DEFAULTS.get(k) instanceof Number) {
                long n;
                try { n = v instanceof Number num ? num.longValue() : Long.parseLong(String.valueOf(v).trim()); }
                catch (NumberFormatException x) { throw new OoaException("CR.BAD_INPUT", "Setting '" + k + "' needs a whole number"); }
                long[] r = RANGES.getOrDefault(k, new long[] { 0, 100000 });
                if (k.equals("audit_retention_days") && n > 0 && n < 90) throw new OoaException("CR.BAD_INPUT", "Keep audit entries for at least 90 days (0 keeps them always)");
                if (n < r[0] || n > r[1]) throw new OoaException("CR.BAD_INPUT", "Setting '" + k + "' must be from " + r[0] + " to " + r[1]);
                ModuleContext.SettingCheck numberCheck = MODULE_CHECKS.get(k);   // a feature module's own number setting
                if (numberCheck != null) numberCheck.check(String.valueOf(n), cr.tenant != null);
                v = n;
            } else {
                String s = String.valueOf(v == null ? "" : v).trim();
                if (s.length() > (k.equals("saml_idp_certificate") ? 10000 : 2000)) throw new OoaException("CR.BAD_INPUT", "Setting '" + k + "' is too long");
                // a SaaS tenant's files stay in its own folder of the shared server
                if (cr.tenant != null && (k.equals("repo_files_folder") || k.equals("backup_folder")) && !s.isEmpty())
                    throw ControlRoom.notInSaas("Choosing a folder on the server");
                if (k.equals("saml_idp_sso_url") && !s.isEmpty() && !s.matches("(?i)https?://[^\\s]+"))
                    throw new OoaException("CR.BAD_INPUT", "The identity provider's sign-in address starts with https://");
                if (k.equals("saml_idp_certificate") && !s.isEmpty()) {
                    try { java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(new java.io.ByteArrayInputStream(
                            Base64.getDecoder().decode(s.replaceAll("-----(BEGIN|END) CERTIFICATE-----", "").replaceAll("\\s", "")))); }
                    catch (Exception x) { throw new OoaException("CR.BAD_INPUT", "The identity provider certificate is not a PEM certificate", "Paste the signing certificate from the identity provider's SAML set-up or metadata."); }
                }
                if (k.equals("store_url") && !s.isEmpty() && !s.equalsIgnoreCase("off") && !s.matches("(?i)https://[^\\s/?#]+/?"))
                    throw new OoaException("CR.BAD_INPUT", "The store address is https:// and a host name, such as https://store.oneofficeautomation.com (or off)");
                if (k.equals("template_catalog_url") && !s.isEmpty() && !s.equalsIgnoreCase("off") && !s.matches("(?i)https://[^\\s/?#]+[^\\s]*"))
                    throw new OoaException("CR.BAD_INPUT", "The template catalogue address starts with https:// (or is off)");
                if ((k.equals("public_url") || k.equals("sso_issuer")) && !s.isEmpty() && !s.matches("(?i)https?://[^\\s/?#]+[^\\s]*"))
                    throw new OoaException("CR.BAD_INPUT", "Setting '" + k + "' must be a web address starting with https:// (or http:// on a test system)");
                if (k.equals("git_remote_url") && !s.isEmpty() && !s.matches("(?i)(https?://[^\\s]+|file:[^\\s]+)"))
                    throw new OoaException("CR.BAD_INPUT", "The Git remote is an https:// address, for example https://github.com/acme/agents.git");
                if (k.equals("microsoft_app_id") && !s.isEmpty() && !s.matches("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
                    throw new OoaException("CR.BAD_INPUT", "The Microsoft app ID is the app's Application (client) ID, such as 11111111-2222-3333-4444-555555555555");
                if (k.equals("currency") && !s.isEmpty() && !s.matches("[A-Z]{3}")) throw new OoaException("CR.BAD_INPUT", "The currency is a three-letter code, for example INR, USD or EUR");
                if (k.equals("git_branch") && !s.isEmpty() && !s.matches("[A-Za-z0-9._/-]{1,100}") ) throw new OoaException("CR.BAD_INPUT", "Not a branch name: " + s);
                if (k.equals("git_token_ref") && !s.isEmpty() && s.split("/").length != 3) throw new OoaException("CR.BAD_INPUT", "The token is a vault reference: vault folder/credential/attribute");
                if (k.equals("syslog_target") && !s.isEmpty() && !s.matches("[A-Za-z0-9.\\-\\[\\]:]+:\\d{1,5}"))
                    throw new OoaException("CR.BAD_INPUT", "The syslog target is host:port, for example siem.example.com:514");
                if (k.equals("switched_off_roles") && !s.isEmpty()) {
                    List<String> off = new ArrayList<>();
                    for (String r : s.split("[,;\\s]+")) {
                        if (r.isEmpty()) continue;
                        if (r.equals("admin")) throw new OoaException("CR.BAD_INPUT", "The administrator role cannot be switched off");
                        if (!Rbac.ROLES.contains(r)) throw new OoaException("CR.BAD_INPUT", "Only built-in roles are switched off here: " + r, "Delete a custom role on the Roles page instead.");
                        if (!off.contains(r)) off.add(r);
                    }
                    s = String.join(",", off);
                }
                if ((k.equals("help_docs_base") || k.equals("help_video_base")) && !s.isEmpty() && !s.matches("(?i)https?://[^\\s\"'<>]+"))
                    throw new OoaException("CR.BAD_INPUT", "The help address is a web address, for example https://docs.example.com/ooa/");
                if (HELP_MENU_ADDRESSES.containsKey(k) && s.equalsIgnoreCase("off")) s = "off";
                else if (HELP_MENU_ADDRESSES.containsKey(k) && !s.isEmpty() && !s.matches("(?i)https?://[^\\s\"'<>]+"))
                    throw new OoaException("CR.BAD_INPUT", "The help address is a web address, for example https://support.example.com/, or off to hide the item");
                if (k.equals("outbound_proxy") && !s.isEmpty() && !s.matches("(?i)http://[A-Za-z0-9.\\-]+:\\d{1,5}/?"))
                    throw new OoaException("CR.BAD_INPUT", "The proxy is http://host:port, for example http://proxy.example.com:8080");
                if (k.equals("outbound_proxy_bypass") && !s.isEmpty() && !s.matches("[A-Za-z0-9.*\\-|,; ]+"))
                    throw new OoaException("CR.BAD_INPUT", "List host names to reach directly, for example *.example.com, 10.*");
                if (k.equals("mail_smtp_security") && !List.of("starttls", "ssl", "none").contains(s)) throw new OoaException("CR.BAD_INPUT", "The mail security is starttls, ssl or none");
                // a feature module's own setting: its check (docs/architecture/13-modules.md)
                ModuleContext.SettingCheck moduleCheck = MODULE_CHECKS.get(k);
                if (moduleCheck != null) moduleCheck.check(s, cr.tenant != null);
                if (k.equals("mail_smtp_password_ref") && !s.isEmpty() && s.split("/").length != 3) throw new OoaException("CR.BAD_INPUT", "The mail password is a vault reference: vault folder/credential/attribute");
                if (k.equals("mail_smtp_host") && !s.isEmpty() && !s.matches("[A-Za-z0-9.-]+")) throw new OoaException("CR.BAD_INPUT", "The mail server is a host name, for example smtp.office365.com");
                if (k.equals("mail_from") && !s.isEmpty()) Mailer.address(s);
                if (k.equals("license_mail_to") && !s.isEmpty()) for (String a : s.split("[,;\\s]+")) if (!a.isEmpty()) Mailer.address(a);
                if (k.equals("syslog_protocol") && !s.equals("udp") && !s.equals("tcp")) throw new OoaException("CR.BAD_INPUT", "The syslog protocol is udp or tcp");
                if (k.equals("ldap_urls") && !s.isEmpty()) for (String u : s.split("[,;\\s]+")) if (!u.isBlank()) Directory.checkUrl(u.trim());
                if (k.equals("ldap_bind_password_ref") && !s.isEmpty() && s.split("/").length != 3) throw new OoaException("CR.BAD_INPUT", "The service account's password is a vault reference: vault folder/credential/attribute");
                if (k.equals("ldap_user_filter") && !s.isEmpty() && (!s.contains("{0}") || !s.startsWith("(") || !s.endsWith(")")))
                    throw new OoaException("CR.BAD_INPUT", "The search filter is in brackets and holds {0} where the typed user name goes", "Example: (|(sAMAccountName={0})(userPrincipalName={0}))");
                if (k.equals("ldap_name_attribute") && !s.isEmpty() && !s.matches("[A-Za-z][A-Za-z0-9-]{0,60}")) throw new OoaException("CR.BAD_INPUT", "Not an attribute name: " + s);
                if (k.equals("default_time_zone") && !s.isEmpty())
                    try { java.time.ZoneId.of(s); } catch (java.time.DateTimeException x) { throw new OoaException("CR.BAD_INPUT", "Unknown time zone " + s, "Example: Asia/Kolkata, Europe/London, UTC"); }
                if (k.equals("siem_https_url") && !s.isEmpty() && !s.matches("(?i)https?://[^\\s/?#]+[^\\s]*"))
                    throw new OoaException("CR.BAD_INPUT", "The SIEM address starts with https://, for example https://splunk.example.com:8088/services/collector/event");
                if (k.equals("siem_https_token_ref") && !s.isEmpty() && s.split("/").length != 3) throw new OoaException("CR.BAD_INPUT", "The SIEM token is a vault reference: vault folder/credential/attribute");
                if ((k.equals("teams_approval_webhook_ref") || k.equals("push_token_ref")) && !s.isEmpty() && s.split("/").length != 3)
                    throw new OoaException("CR.BAD_INPUT", "This is a vault reference: vault folder/credential/attribute", "Keep the secret in the vault and give where it is.");
                if (k.equals("push_server") && !s.isEmpty() && !s.matches("(?i)https?://[^\\s/?#]+[^\\s?#]*"))
                    throw new OoaException("CR.BAD_INPUT", "The push server is a web address such as https://ntfy.sh");
                if (k.equals("siem_https_auth") && !s.equals("bearer") && !s.equals("splunk")) throw new OoaException("CR.BAD_INPUT", "The SIEM sign-in is bearer or splunk");
                if (k.equals("promotion_targets") && !s.isEmpty())
                    for (String t : s.split("[,;\\s]+"))
                        if (!t.isEmpty() && !t.matches("(?i)^https?://[^\\s/]+(:\\d+)?(/\\S*)?$"))
                            throw new OoaException("CR.BAD_INPUT", "Not a One CommandCenter address: " + t, "List addresses such as https://cc-prod.example.com, separated by commas");
                if (k.equals("environment_label") && s.length() > 30) throw new OoaException("CR.BAD_INPUT", "The environment name is at most 30 characters");
                if (k.equals("help_link_mode") && !HELP_LINK_MODES.contains(s)) throw new OoaException("CR.BAD_INPUT", "How help links are made is one of " + HELP_LINK_MODES);
                if (k.equals("help_video_open") && !HELP_VIDEO_OPEN.contains(s)) throw new OoaException("CR.BAD_INPUT", "Where a video opens is one of " + HELP_VIDEO_OPEN);
                if (k.equals("environment_colour") && !ENVIRONMENT_COLOURS.contains(s)) throw new OoaException("CR.BAD_INPUT", "The environment colour is one of " + ENVIRONMENT_COLOURS);
                if (k.equals("trusted_proxies")) IpAllowList.parse(s);
                if (k.equals("events_internal_allow")) EventSubscriptions.InternalAllow.parse(s);   // PL7
                if (k.equals("ip_allow_list")) {
                    IpAllowList l = IpAllowList.parse(s);
                    // never lock out the person saving the list (this computer is always allowed)
                    boolean local = ip == null || ip.startsWith("127.") || ip.equals("0:0:0:0:0:0:0:1") || ip.equals("::1");
                    if (!l.isEmpty() && !local && !l.allows(ip)) throw new OoaException("CR.BAD_INPUT", "Your own address " + ip + " is not on the list; saving it would lock you out", "Add your address or its range to the list");
                }
                if (k.equals("sso_group_roles") && !s.isEmpty())
                    for (String role : ControlRoom.parseGroupRoles(s).values())
                        if (!Rbac.ROLES.contains(role) && db.one("SELECT name FROM roles WHERE name = ?", role) == null)
                            throw new OoaException("CR.BAD_INPUT", "The groups-to-roles list names a role that does not exist: " + role);
                if (k.equals("mfa_required_roles") && !s.isEmpty()) {   // G4: the roles that must use two-step sign-in
                    List<String> roles = new ArrayList<>();
                    for (String role : s.split("[,;\\s]+")) {
                        if (role.isEmpty() || roles.contains(role)) continue;
                        if (!Rbac.ROLES.contains(role) && db.one("SELECT name FROM roles WHERE name = ?", role) == null)
                            throw new OoaException("CR.BAD_INPUT", "The two-step sign-in roles name a role that does not exist: " + role);
                        roles.add(role);
                    }
                    s = String.join(",", roles);
                }
                if (k.equals("sso_default_role") && !s.isEmpty() && !Rbac.ROLES.contains(s) && db.one("SELECT name FROM roles WHERE name = ?", s) == null)
                    throw new OoaException("CR.BAD_INPUT", "Setting 'sso_default_role' names a role that does not exist: " + s);
                v = s;
            }
            clean.put(k, v);
        }
        List<String> exposed = guarded ? settingsAdmin.guard(by, clean, confirm, ip) : List.of();   // PL2: a weakening change needs confirming
        write(by, clean, ip);
        settingsAdmin.told(by, clean, exposed, ip);
        if (clean.containsKey("outbound_proxy") || clean.containsKey("outbound_proxy_bypass")) applyOutboundProxy();
        return settings();
    }

    /** How long a sign-in lasts (Settings: session_hours, 1 to 720). */
    public java.time.Duration sessionLength() { return java.time.Duration.ofHours(Math.max(1, Math.min(720, intSetting("session_hours")))); }

    /** The largest request body: Settings max_upload_mb, plus room for Base64 (files travel inside JSON). */
    public int maxBodyBytes() { long mb = Math.max(1, Math.min(1024, intSetting("max_upload_mb"))); return (int) Math.min(Integer.MAX_VALUE - 8, mb * 1024 * 1024 * 4 / 3 + 1024 * 1024); }

    /** Disables users who have not signed in for the configured number of days (0 = never). Called by the server clock. */
    public int disableInactiveUsers() {
        int days = intSetting("inactive_user_days");
        if (days <= 0) return 0;
        Instant cutoff = now().minus(Duration.ofDays(days));
        int n = 0;
        for (Map<String, Object> u : db.query("SELECT id, username, role, last_login, created FROM users WHERE enabled = TRUE")) {
            Object seen = u.get("last_login") != null ? u.get("last_login") : u.get("created");
            if (Instant.parse(String.valueOf(seen)).isAfter(cutoff) || "admin".equals(u.get("role"))) continue;
            db.update("UPDATE users SET enabled = FALSE WHERE id = ?", u.get("id"));
            db.update("DELETE FROM sessions WHERE user_id = ?", u.get("id"));
            cr.audit.record("system", "user.auto_disable", "user", (String) u.get("username"), Map.of("inactive_days", days), "ok", null);
            n++;
        }
        return n;
    }

    // ===================== custom roles =====================

    public List<Map<String, Object>> roles(User by) {
        cr.people.requireRolesView(by);   // manage review P11: roles.manage, or giving roles to people (the pickers)
        List<Map<String, Object>> out = new ArrayList<>();
        // who holds each role, as main role or further role
        Map<String, Set<String>> holders = new HashMap<>();
        for (Map<String, Object> u : db.query("SELECT username, role FROM users")) holders.computeIfAbsent((String) u.get("role"), k -> new TreeSet<>()).add((String) u.get("username"));
        for (Map<String, Object> u : db.query("SELECT username, role FROM user_roles")) holders.computeIfAbsent((String) u.get("role"), k -> new TreeSet<>()).add((String) u.get("username"));
        for (String r : Rbac.ROLES) {
            Map<String, Object> m = new LinkedHashMap<>(Map.of("name", r, "builtin", true, "permissions", Rbac.permissions(r), "description", "Built-in role", "switched_off", cr.roleSwitchedOff(r)));
            m.put("members", new ArrayList<>(holders.getOrDefault(r, Set.of())));
            m.put("users", holders.getOrDefault(r, Set.of()).size());
            out.add(m);
        }
        for (Map<String, Object> r : db.query("SELECT * FROM roles ORDER BY name")) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", r.get("name")); m.put("builtin", false); m.put("permissions", csv(r.get("permissions")));
            m.put("description", r.get("description")); m.put("created_by", r.get("created_by")); m.put("created", r.get("created"));
            m.put("version", roleVersion(r));   // manage review P7: an edit sends it back
            m.put("members", new ArrayList<>(holders.getOrDefault((String) r.get("name"), Set.of())));
            m.put("users", holders.getOrDefault((String) r.get("name"), Set.of()).size());
            out.add(m);
        }
        return out;
    }

    /** Manage review P7: a custom role's version, from what it holds; an edit sends back the one it started from. */
    static String roleVersion(Map<String, Object> row) {
        return Security.sha256(row.get("description") + "\n" + String.join(",", new TreeSet<>(csv(row.get("permissions"))))).substring(0, 16);
    }

    /** Checks a role's name and permissions, for creating or changing it. */
    private List<String> roleInput(User by, String name, Object permissions) {
        cr.require(by, People.ROLES, "manage roles");
        if (name == null || !name.matches("^[a-z][a-z0-9_]{2,39}$")) throw new OoaException("CR.BAD_INPUT", "Role names use 3-40 lower-case letters, digits and _");
        if (Rbac.ROLES.contains(name)) throw new OoaException("CR.BAD_INPUT", "Built-in roles cannot be changed", "Create a new role instead.");
        List<String> perms = csv(permissions);
        for (String p : perms) if (!Rbac.all().contains(p)) throw new OoaException("CR.BAD_INPUT", "Unknown permission '" + p + "'");
        cr.people.requireMayShapeRole(by, name, perms);   // manage review P1
        return perms;
    }

    /** Manage review P7: a new role; a name in use (built-in or custom) is refused rather than overwritten. */
    public void createRole(User by, String name, String description, Object permissions, String ip) {
        List<String> perms = roleInput(by, name, permissions);
        if (db.one("SELECT name FROM roles WHERE name = ?", name) != null)
            throw new OoaException("CR.CONFLICT", "There is a role named " + name + " already", "Choose another name, or open that role to change it.");
        db.update("INSERT INTO roles (name, description, permissions, created_by, created) VALUES (?,?,?,?,?)", name, description, String.join(",", perms), by.username(), now());
        cr.loadRoles();
        cr.audit.record(by.username(), "role.create", "role", name, Map.of("permissions", perms), "ok", ip);
    }

    /** Saves a role, making it when there is none (older callers); see the version-checked one. */
    public void saveRole(User by, String name, String description, Object permissions, String ip) { saveRole(by, name, description, permissions, null, ip); }

    /**
     * Changes a custom role (or makes it, when there is none and no version is given). Manage review P7: with a version
     * (from the roles list), a role changed by someone else since is refused, so neither edit is lost; P1: a role with
     * permissions you do not have, before or after, is for administrators.
     */
    public void saveRole(User by, String name, String description, Object permissions, String version, String ip) {
        List<String> perms = roleInput(by, name, permissions);
        String joined = String.join(",", perms);
        db.tx(() -> {
            Map<String, Object> had = db.one("SELECT description, permissions FROM roles WHERE name = ?", name);
            if (had == null) {
                if (version != null && !version.isBlank()) throw new OoaException("CR.CONFLICT", "The role " + name + " was deleted while you were changing it", "Reload the roles, and create it again if it is still needed.");
                db.update("INSERT INTO roles (name, description, permissions, created_by, created) VALUES (?,?,?,?,?)", name, description, joined, by.username(), now());
                return null;
            }
            if (version != null && !version.isBlank() && !version.equals(roleVersion(had)))
                throw new OoaException("CR.CONFLICT", "Someone else changed the role " + name + " while you were changing it", "Reload the role, then make your change again.");
            cr.people.requireMayShapeRole(by, name, csv(had.get("permissions")));   // what it gives now, too
            db.update("UPDATE roles SET description = ?, permissions = ? WHERE name = ?", description, joined, name);
            return null;
        });
        cr.loadRoles();
        cr.audit.record(by.username(), "role.save", "role", name, Map.of("permissions", perms), "ok", ip);
    }

    public void deleteRole(User by, String name, String ip) {
        cr.require(by, People.ROLES, "manage roles");
        Map<String, Object> had = db.one("SELECT permissions FROM roles WHERE name = ?", name);
        if (had != null) cr.people.requireMayShapeRole(by, name, csv(had.get("permissions")));
        // manage review P4: a rule that names the role would give its access to a new role of the same name
        List<String> used = cr.people.ruleUses("role:" + name);
        if (!used.isEmpty()) throw new OoaException("CR.IN_USE", "The role is still named in " + String.join(", ", used), "Remove it there first.", false, Map.of("used_by", used));
        long users = ((Number) db.one("SELECT COUNT(*) AS n FROM users WHERE role = ?", name).get("n")).longValue()
            + ((Number) db.one("SELECT COUNT(*) AS n FROM user_roles WHERE role = ?", name).get("n")).longValue();
        if (users > 0) throw new OoaException("CR.CONFLICT", users + " user(s) still have the role '" + name + "'", "Give them another role first.");
        if (db.update("DELETE FROM roles WHERE name = ?", name) == 0) throw notFound("Role");
        cr.loadRoles();
        cr.audit.record(by.username(), "role.delete", "role", name, null, "ok", ip);
    }

    // ===================== API keys =====================

    /**
     * An API key's scope (Phase 4.1, schema 57): {@code all}, everything its owner may do (the default, and every key made
     * before); {@code repo}, the repository only (/api/repo and its code analysis, and /api/auth/me), for build pipelines.
     */
    public static final String KEY_SCOPE_ALL = "all", KEY_SCOPE_REPO = "repo";

    /** An API key in use: whose it is, and what it may reach. */
    public record ApiKeyUse(User user, String scope) {
        public boolean repositoryOnly() { return KEY_SCOPE_REPO.equals(scope); }
    }

    /** Whether a Repository-only key may call this API route (the path after /api/). */
    public static boolean repositoryRoute(String route) {
        return route.equals("repo") || route.startsWith("repo/") || route.equals("auth/me");
    }

    public List<Map<String, Object>> apiKeys(User by) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> k : db.query("SELECT id, name, created, expires, last_used, scope FROM api_keys WHERE user_id = ? ORDER BY created DESC", by.id())) {
            Map<String, Object> m = new LinkedHashMap<>(k);
            m.put("scope", KEY_SCOPE_REPO.equals(k.get("scope")) ? KEY_SCOPE_REPO : KEY_SCOPE_ALL);
            out.add(m);
        }
        return out;
    }

    /** Creates a key for the signed-in user; the key is shown once and only its hash is stored. */
    public Map<String, Object> createApiKey(User by, String name, int days, String ip) { return createApiKey(by, name, days, KEY_SCOPE_ALL, ip); }

    /** As above, with its scope: {@code all} (or none) or {@code repo}. */
    public Map<String, Object> createApiKey(User by, String name, int days, String scope, String ip) {
        if (name == null || name.isBlank() || name.length() > 120) throw new OoaException("CR.BAD_INPUT", "Give the key a name of up to 120 characters");
        String s = scope == null || scope.isBlank() ? KEY_SCOPE_ALL : scope.trim();
        if (!s.equals(KEY_SCOPE_ALL) && !s.equals(KEY_SCOPE_REPO))
            throw new OoaException("CR.BAD_INPUT", "A key's scope is all (everything you may do) or repo (the repository only)", "Choose Everything you may do, or Repository only for a build pipeline.");
        String key = "ooak_" + Security.token(30);
        String kid = id("key");
        // with a longest lifetime set (Settings: api_key_max_days), a key with no end, or a longer one, gets that lifetime
        int most = intSetting("api_key_max_days");
        if (most > 0 && (days <= 0 || days > most)) days = most;
        Instant expires = days <= 0 ? null : now().plus(Duration.ofDays(Math.min(days, 730)));
        db.update("INSERT INTO api_keys (id, user_id, name, key_hash, created, expires, scope) VALUES (?,?,?,?,?,?,?)", kid, by.id(), name.trim(), Security.sha256(key), now(), expires, s);
        cr.audit.record(by.username(), "apikey.create", "apikey", kid, Map.of("name", name, "days", days, "scope", s), "ok", ip);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", kid); out.put("key", key); out.put("expires", expires == null ? null : expires.toString()); out.put("scope", s);
        return out;
    }

    public void deleteApiKey(User by, String kid, String ip) {
        if (db.update("DELETE FROM api_keys WHERE id = ? AND user_id = ?", kid, by.id()) == 0) throw notFound("API key");
        cr.audit.record(by.username(), "apikey.delete", "apikey", kid, null, "ok", ip);
    }

    /** The user behind an API key, or null. */
    public User apiKeyUser(String key) {
        ApiKeyUse k = apiKey(key);
        return k == null ? null : k.user();
    }

    /** The user behind an API key and the key's scope, or null for an unknown, expired or revoked key. */
    public ApiKeyUse apiKey(String key) {
        if (key == null || !key.startsWith("ooak_")) return null;
        Map<String, Object> k = db.one("SELECT k.id AS kid, k.expires, k.scope AS key_scope, u.* FROM api_keys k JOIN users u ON u.id = k.user_id WHERE k.key_hash = ?", Security.sha256(key));
        if (k == null || !Boolean.TRUE.equals(k.get("enabled"))) return null;
        if (k.get("expires") != null && Instant.parse(String.valueOf(k.get("expires"))).isBefore(now())) return null;
        db.update("UPDATE api_keys SET last_used = ? WHERE id = ?", now(), k.get("kid"));
        User u = new User((String) k.get("id"), (String) k.get("username"), (String) k.get("role"), (String) k.get("display_name"), false);
        cr.licensing.checkSignIn(u);
        return new ApiKeyUse(u, KEY_SCOPE_REPO.equals(k.get("key_scope")) ? KEY_SCOPE_REPO : KEY_SCOPE_ALL);
    }

    // ===================== runner pools =====================

    public List<Map<String, Object>> pools(User by) {
        cr.require(by, "devices.view", "view runners");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> p : db.query("SELECT * FROM device_pools ORDER BY name")) {
            Map<String, Object> m = new LinkedHashMap<>(p);
            m.put("devices", csv(p.get("devices")));
            m.put("owners", csv(p.get("owners")));
            m.put("consumers", csv(p.get("consumers")));
            m.put("can_manage", cr.can(by, "pools.manage") || csv(p.get("owners")).contains(by.username()));
            m.put("used_by", poolUsers((String) p.get("id")));   // run review R15
            out.add(m);
        }
        return out;
    }

    public Map<String, Object> savePool(User by, String poolId, String name, String description, Object devices, String ip) {
        return savePool(by, poolId, name, description, devices, null, null, ip);
    }

    /**
     * Creates or changes a runner pool. Owners (people) may change and delete their pool without pools.manage; only
     * someone with pools.manage chooses the owners. Users (roles) limit who may send runs to the pool; none: anyone
     * who may start runs. {@code owners} or {@code consumers} null: kept as they are.
     */
    public Map<String, Object> savePool(User by, String poolId, String name, String description, Object devices, Object owners, Object consumers, String ip) {
        boolean isNew = poolId == null || poolId.isBlank();
        Map<String, Object> old = isNew ? null : db.one("SELECT owners FROM device_pools WHERE id = ?", poolId);
        if (!isNew && old == null) throw notFound("Pool");
        boolean manager = cr.can(by, "pools.manage");
        if (!manager && (isNew || !csv(old.get("owners")).contains(by.username()))) throw denied("manage runner pools");
        if (!manager && owners != null && !new HashSet<>(csv(owners)).equals(new HashSet<>(csv(old.get("owners"))))) throw denied("choose the owners of a runner pool");
        if (name == null || name.isBlank() || name.length() > 120) throw new OoaException("CR.BAD_INPUT", "Pool names have 1 to 120 characters");
        if (db.one("SELECT id FROM device_pools WHERE name = ? AND id <> ?", name.trim(), isNew ? "" : poolId) != null) throw new OoaException("CR.CONFLICT", "There is already a runner pool named " + name.trim(), "Give this pool another name.");
        List<String> ids = csv(devices);
        for (String d : ids) if (db.one("SELECT id FROM devices WHERE id = ?", d) == null) throw notFound("Runner " + d);
        if (owners != null) for (String o : csv(owners)) if (db.one("SELECT id FROM users WHERE username = ?", o) == null) throw notFound("User " + o);
        if (consumers != null) {
            Set<String> known = new HashSet<>(Rbac.ROLES);
            known.addAll(cr.customRoles.keySet());
            for (String c : csv(consumers)) if (!known.contains(c)) throw notFound("Role " + c);
        }
        String pid = isNew ? id("pool") : poolId;
        if (isNew)
            db.update("INSERT INTO device_pools (id, name, description, devices, created_by, created, owners, consumers) VALUES (?,?,?,?,?,?,?,?)", pid, name.trim(), description,
                String.join(",", ids), by.username(), now(), owners == null ? null : String.join(",", csv(owners)), consumers == null ? null : String.join(",", csv(consumers)));
        else {
            db.update("UPDATE device_pools SET name = ?, description = ?, devices = ? WHERE id = ?", name.trim(), description, String.join(",", ids), pid);
            if (owners != null) db.update("UPDATE device_pools SET owners = ? WHERE id = ?", String.join(",", csv(owners)), pid);
            if (consumers != null) db.update("UPDATE device_pools SET consumers = ? WHERE id = ?", String.join(",", csv(consumers)), pid);
        }
        Map<String, Object> details = new LinkedHashMap<>(Map.of("name", name, "devices", ids));
        if (owners != null) details.put("owners", csv(owners));
        if (consumers != null) details.put("users", csv(consumers));
        cr.audit.record(by.username(), "pool.save", "pool", pid, details, "ok", ip);
        return Map.of("id", pid);
    }

    /** Whether this person may send runs to the pool: it has no users set, or they hold one of its roles, own it or manage pools. */
    public void requirePoolUse(String username, String role, String poolId) {
        Map<String, Object> p = db.one("SELECT owners, consumers FROM device_pools WHERE id = ?", poolId);
        if (p == null) throw notFound("Runner pool");
        List<String> users = csv(p.get("consumers"));
        if (users.isEmpty() || csv(p.get("owners")).contains(username)) return;
        List<String> mine = cr.rolesOf(username, role);
        if (mine.stream().anyMatch(users::contains) || mine.stream().anyMatch(r -> cr.allowed(r, "pools.manage"))) return;
        throw new OoaException("CR.FORBIDDEN", "You may not send runs to this runner pool", "Ask an owner of the pool to add one of your roles to its users.");
    }

    /** Run review R15: what sends work to a pool: its schedules, API tasks and work queues ("Schedule: Nightly"), at most 20. */
    List<String> poolUsers(String poolId) {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT name FROM schedules WHERE pool_id = ? ORDER BY name LIMIT 20", poolId)) out.add("Schedule: " + r.get("name"));
        for (Map<String, Object> r : db.query("SELECT name FROM api_tasks WHERE pool_id = ? ORDER BY name LIMIT 20", poolId)) out.add("API task: " + r.get("name"));
        for (Map<String, Object> r : db.query("SELECT name FROM queues WHERE pool_id = ? ORDER BY name LIMIT 20", poolId)) out.add("Work queue: " + r.get("name"));
        return out.size() > 20 ? out.subList(0, 20) : out;
    }

    public void deletePool(User by, String poolId, String ip) {
        Map<String, Object> own = db.one("SELECT name, devices, owners, consumers FROM device_pools WHERE id = ?", poolId);
        if (!(own != null && csv(own.get("owners")).contains(by.username()))) cr.require(by, "pools.manage", "manage runner pools");
        if (own == null) throw notFound("Pool");
        // run review R15: a schedule or API task sending to a deleted pool would fail at its next start, so they block it too
        List<String> users = poolUsers(poolId);
        if (!users.isEmpty()) throw new OoaException("CR.CONFLICT", "This pool is still used by " + String.join(", ", users.subList(0, Math.min(5, users.size())))
                + (users.size() > 5 ? " and " + (users.size() - 5) + " more" : ""), "Send those to another pool or runner first.");
        if (db.update("DELETE FROM device_pools WHERE id = ?", poolId) == 0) throw notFound("Pool");
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("name", own.get("name")); detail.put("runners", csv(own.get("devices"))); detail.put("owners", csv(own.get("owners"))); detail.put("users", csv(own.get("consumers")));
        cr.audit.record(by.username(), "pool.delete", "pool", poolId, detail, "ok", ip);
    }

    /** The online, enabled runner of a pool with the fewest active runs; null if none is online. */
    /** The least busy online runner, or null. */
    public String onlineRunner() {
        String best = null; long bestLoad = Long.MAX_VALUE;
        for (Map<String, Object> d : db.query("SELECT id, last_seen FROM devices WHERE enabled = TRUE")) {
            if (d.get("last_seen") == null || Instant.parse(String.valueOf(d.get("last_seen"))).isBefore(now().minus(ONLINE))) continue;
            long load = cr.count("SELECT COUNT(*) AS n FROM runs WHERE device_id = ? AND status IN ('queued', 'running')", d.get("id"));
            if (load < bestLoad) { best = (String) d.get("id"); bestLoad = load; }
        }
        return best;
    }

    public String pickDevice(String poolId) { return pickDevice(poolId, null); }

    /**
     * The least busy online runner of a pool that takes work; with a runtime range (the agent's requires.runtime), only
     * runners whose version meets it.
     */
    /** Creates or changes a runner pool with its options, all or nothing. */
    public Map<String, Object> savePool(User by, String poolId, Map<String, Object> b, String ip) {
        return db.saveAll(() -> {
            Map<String, Object> saved = savePool(by, poolId, b.get("name") instanceof String n ? n : null, b.get("description") instanceof String d ? d : null, b.get("devices"), b.get("owners"), b.get("consumers"), ip);
            poolOptions(by, (String) saved.get("id"), b);
            return saved;
        });
    }

    /** Run review R19: when no runner is free (wait or fail) and how work is shared (least_busy or in_order); only keys given change. */
    public void poolOptions(User by, String poolId, Map<String, Object> b) {
        if (poolId == null) return;
        if (b.get("when_none") instanceof String w) {
            if (!Set.of("wait", "fail").contains(w)) throw new OoaException("CR.BAD_INPUT", "When no runner is free: wait or fail");
            db.update("UPDATE device_pools SET when_none = ? WHERE id = ?", w, poolId);
        }
        if (b.get("distribution") instanceof String d) {
            if (!Set.of("least_busy", "in_order").contains(d)) throw new OoaException("CR.BAD_INPUT", "Share work: least_busy or in_order");
            db.update("UPDATE device_pools SET distribution = ? WHERE id = ?", d, poolId);
        }
    }

    /** Run review R19: whether a run waits on the pool when no runner of it is free (the default) rather than failing. */
    public boolean poolWaits(String poolId) {
        Map<String, Object> p = db.one("SELECT when_none FROM device_pools WHERE id = ?", poolId);
        return p != null && !"fail".equals(p.get("when_none"));
    }

    public String pickDevice(String poolId, String runtimeRange) {
        Map<String, Object> p = db.one("SELECT devices, distribution FROM device_pools WHERE id = ?", poolId);
        boolean inOrder = p != null && "in_order".equals(p.get("distribution"));   // R19: the first free runner in the pool's order
        if (p == null) throw notFound("Runner pool");
        String best = null;
        long bestLoad = Long.MAX_VALUE;
        for (String d : csv(p.get("devices"))) {
            Map<String, Object> dev = db.one("SELECT enabled, last_seen, maintenance, cpu_pct, mem_pct, cpu_max, mem_max, agent_version FROM devices WHERE id = ?", d);
            if (dev == null || !Boolean.TRUE.equals(dev.get("enabled")) || dev.get("last_seen") == null
                    || Instant.parse(String.valueOf(dev.get("last_seen"))).isBefore(now().minus(ONLINE))) continue;
            if (cr.runnerCare.whyNoWork(dev) != null) continue;   // in maintenance, or above its CPU or memory limit
            if (!ControlRoom.runtimeMet(dev.get("agent_version"), runtimeRange)) continue;   // too old (or new) for the agent
            long load = cr.count("SELECT COUNT(*) AS n FROM runs WHERE device_id = ? AND status IN ('queued', 'running')", d);
            if (inOrder && load == 0) return d;
            if (load < bestLoad) { best = d; bestLoad = load; }
        }
        return best;
    }

    // ===================== work queues =====================

    /**
     * Saves checked settings in one transaction, with one Audit trail entry that keeps each setting's old and new value:
     * {setting: {was, now}} (a setting never saved before was its default).
     */
    private void write(User by, Map<String, Object> clean, String ip) {
        db.tx(() -> {
            Map<String, Object> changes = new LinkedHashMap<>();
            for (var e : clean.entrySet()) {
                Map<String, Object> old = db.one("SELECT json_value FROM settings WHERE name = ?", e.getKey());
                Object was = old == null ? defaultOf(e.getKey()) : JsonLite.parse((String) old.get("json_value"));
                Map<String, Object> wasNow = new LinkedHashMap<>();
                wasNow.put("was", was);
                wasNow.put("now", e.getValue());
                changes.put(e.getKey(), wasNow);
                String json = JsonLite.write(e.getValue());
                if (db.update("UPDATE settings SET json_value = ?, updated = ?, updated_by = ? WHERE name = ?", json, now(), by.username(), e.getKey()) == 0)
                    db.update("INSERT INTO settings (name, json_value, updated, updated_by) VALUES (?,?,?,?)", e.getKey(), json, now(), by.username());
            }
            forgetSettings();
            cr.audit.record(by.username(), "settings.update", "settings", null, changes, "ok", ip);
            return null;
        });
        forgetSettings();
    }

    /** Trace export's settings (Phase 4.11), checked by TraceExport (events.manage), saved with one Audit trail entry. */
    void saveTraceExport(User by, Map<String, Object> clean, String ip) { write(by, clean, ip); }

    /** The AI gateway's default connection (Model names, connections.manage): a connection's name, or empty for the first by name. */
    void saveAiDefaultConnection(User by, String name, String ip) {
        cr.require(by, "connections.manage", "choose the default model connection");
        String n = name == null ? "" : name.trim();
        if (!n.isEmpty() && db.one("SELECT name FROM model_connections WHERE name = ?", n) == null)
            throw new OoaException("CR.BAD_INPUT", "There is no model connection named '" + n + "'", "Choose one from the list, or create it under Model connections first.");
        write(by, Map.of("ai_default_connection", n), ip);
    }

    /** A whole number from 0 to max, or null (use the default) when empty. */
    private static Integer savingsNumber(Object v, String what, int max) {
        if (v == null || "".equals(v)) return null;
        if (!(v instanceof Number n) || n.doubleValue() < 0 || n.doubleValue() > max || n.doubleValue() != Math.floor(n.doubleValue()))
            throw new OoaException("CR.BAD_INPUT", what + " is a whole number from 0 to " + max);
        return n.intValue();
    }

    /**
     * An agent's savings (Business > Value): minutes saved a run, its own cost of an hour, and the runs a month expected
     * (estimated against actual). Empty values use the defaults. Needs insights.admin, or repo.production as before.
     */
    public void setAgentSavings(User by, Map<String, Object> b, String ip) {
        if (!cr.can(by, "insights.admin")) cr.require(by, "repo.production", "set the value of agents");
        String path = String.valueOf(b.get("path"));
        Integer minutes = savingsNumber(b.get("minutes_saved"), "Minutes saved", 100000), cost = savingsNumber(b.get("hourly_cost"), "The cost of an hour", 100000),
            runs = savingsNumber(b.get("estimated_runs_month"), "Runs a month", 10_000_000);
        if (db.update("UPDATE bots SET minutes_saved = ?, hourly_cost = ?, estimated_runs_month = ? WHERE path = ?", minutes, cost, runs, path) == 0) throw notFound("Agent");
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("minutes_saved", minutes); d.put("hourly_cost", cost); d.put("estimated_runs_month", runs);
        cr.audit.record(by.username(), "bot.savings", "bot", path, d, "ok", ip);
    }

    /** A work queue's savings: minutes saved and the cost of an hour for each item done; empty: its agent's values count. */
    public void setQueueSavings(User by, String queueId, Map<String, Object> b, String ip) {
        cr.require(by, "insights.admin", "set the value of work queues");
        Integer minutes = savingsNumber(b.get("minutes_saved"), "Minutes saved", 100000), cost = savingsNumber(b.get("hourly_cost"), "The cost of an hour", 100000);
        if (db.update("UPDATE queues SET minutes_saved = ?, hourly_cost = ? WHERE id = ?", minutes, cost, queueId) == 0) throw notFound("Work queue");
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("minutes_saved", minutes); d.put("hourly_cost", cost);
        cr.audit.record(by.username(), "queue.savings", "queue", queueId, d, "ok", ip);
    }

    /** This year's savings goal in hours and money (0: none), set by insights.admin rather than in Settings. */
    public Map<String, Object> setSavingsGoal(User by, Map<String, Object> b, String ip) {
        cr.require(by, "insights.admin", "set the savings goal");
        Integer hours = savingsNumber(b.get("hours"), "The goal in hours", 100_000_000), money = savingsNumber(b.get("money"), "The goal in money", 2_000_000_000);
        Map<String, Object> clean = new LinkedHashMap<>();
        clean.put("value_goal_hours", hours == null ? 0 : hours);
        clean.put("value_goal_money", money == null ? 0 : money);
        write(by, clean, ip);
        return clean;
    }

    /** Minutes of manual work one successful run of the agent saves; null falls back to the default in Settings. */
    public void setMinutesSaved(User by, String path, Object minutes, String ip) {
        cr.require(by, "repo.production", "set the value of agents");
        Integer m = minutes instanceof Number n ? n.intValue() : null;
        if (m != null && (m < 0 || m > 100000)) throw new OoaException("CR.BAD_INPUT", "Minutes saved must be between 0 and 100000");
        if (db.update("UPDATE bots SET minutes_saved = ? WHERE path = ?", m, path) == 0) throw notFound("Agent");
        cr.audit.record(by.username(), "bot.minutes_saved", "bot", path, minutes, "ok", ip);
    }

    // ===================== AI governance =====================

    /** Stores the AI calls a run reported (model, tokens, masking, tool calls and a hash of the prompt; never the prompt itself). */
    void recordAiCalls(Map<String, Object> run, List<?> calls) {
        String runId = String.valueOf(run.get("id"));
        Map<String, Map<String, Object>> prices = null;   // the connections' prices, read once for the run's calls
        for (Object o : calls) {
            if (!(o instanceof Map<?, ?> c)) continue;
            Instant ts;
            try { ts = Instant.parse(String.valueOf(c.get("ts"))); } catch (RuntimeException e) { ts = now(); }
            Object masked = c.get("masked"), tools = c.get("tool_calls");
            String callId = id("ai");
            // full logging (item 4n, off at first): the masked prompt and answer, kept beside the record, removed with it
            if (c.get("content") instanceof Map<?, ?> content && intSetting("ai_log_content") == 1) {
                try {
                    java.nio.file.Path dir = cr.dataDir.resolve("ai-content");
                    java.nio.file.Files.createDirectories(dir);
                    java.nio.file.Files.writeString(dir.resolve(callId + ".json"), JsonLite.write(content), java.nio.charset.StandardCharsets.UTF_8);
                } catch (java.io.IOException ignored) { /* the record itself is still kept */ }
            }
            // Phase 4.11c (Q18): the cost is worked out here from the connection's prices, which runners never get; a
            // figure a runner sends is not taken
            String connection = cut(c.get("connection"), 60);
            Double cost = null;
            if (connection != null) {
                if (prices == null) {
                    prices = new HashMap<>();
                    for (Map<String, Object> p : db.query("SELECT name, price_in_per_1k, price_out_per_1k FROM model_connections")) prices.put(String.valueOf(p.get("name")), p);
                }
                Map<String, Object> p = prices.get(connection);
                if (p != null) cost = AiGateway.cost(p, c.get("input_tokens"), c.get("output_tokens"));
            }
            // the step the call came from, and the sub-run (a child agent or an AI agent's tool run) when it is not the run itself
            String subRun = c.get("run_id") instanceof String rid && !rid.isBlank() && !rid.equals(runId) ? cut(rid, 200) : null;
            db.update("INSERT INTO ai_calls (id, run_id, bot_path, requested_by, ts, purpose, provider, model, input_tokens, output_tokens, latency_ms, masked, tool_calls, prompt_sha256, connection, " +
                            "caller, document_id, process_id, pages, cost, alias, step_id, sub_run_id) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)", callId, run.get("id"), run.get("bot_path"), run.get("requested_by"), ts,
                    cut(c.get("purpose"), 80), cut(c.get("provider"), 40), cut(c.get("model"), 200), num(c.get("input_tokens")), num(c.get("output_tokens")),
                    c.get("latency_ms") instanceof Number n ? n.longValue() : null,
                    masked == null ? null : cut(masked instanceof String ms ? ms : JsonLite.write(masked), 1000), tools == null ? null : cut(JsonLite.write(tools), 2000), cut(c.get("prompt_sha256"), 64),
                    connection, cut(c.get("caller"), 60), cut(c.get("document_id"), 80), cut(c.get("process_id"), 80), num(c.get("pages")),
                    cost == null ? null : java.math.BigDecimal.valueOf(cost), cut(c.get("alias"), 60), cut(c.get("step_id"), 200), subRun);
        }
    }

    /** Phase 4.11c: each model connection's currency (the one its prices are in); "" when it names none. */
    Map<String, String> connectionCurrencies() {
        Map<String, String> m = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT name, currency FROM model_connections"))
            m.put(String.valueOf(r.get("name")), r.get("currency") == null ? "" : String.valueOf(r.get("currency")));
        return m;
    }

    /** Adds an amount to a row's cost per currency (amounts in different currencies are never added together). */
    @SuppressWarnings("unchecked")
    private static void addCost(Map<String, Object> row, Map<String, String> currencies, Object connection, Object amount) {
        Map<String, Double> c = (Map<String, Double>) row.computeIfAbsent("cost", k -> new LinkedHashMap<String, Double>());
        if (!(amount instanceof Number n)) return;
        String cur = connection == null ? "" : currencies.getOrDefault(String.valueOf(connection), "");
        c.merge(cur, n.doubleValue(), (a, b) -> Math.round((a + b) * 1_000_000) / 1_000_000.0);
    }

    private static String cut(Object v, int max) { if (v == null) return null; String s = String.valueOf(v); return s.length() > max ? s.substring(0, max) : s; }
    private static Integer num(Object v) { return v instanceof Number n ? n.intValue() : null; }

    /** The AI calls of one run in order (A3 trace): purpose, model, connection, tokens, time, masking and tools used. Prompts are never kept. */
    public List<Map<String, Object>> aiCallsOfRun(User by, String runId) {
        cr.require(by, "runs.view", "view runs");
        Map<String, Object> r = db.one("SELECT bot_path FROM runs WHERE id = ?", runId);
        if (r == null) throw notFound("Run");
        cr.folders.require(by, (String) r.get("bot_path"), "view", "view this agent's runs");
        List<Map<String, Object>> out = new ArrayList<>();
        boolean seeContent = cr.can(by, "audit.view");
        Map<String, String> currencies = null;
        for (Map<String, Object> c : db.query("SELECT id, ts, purpose, provider, model, connection, input_tokens, output_tokens, latency_ms, masked, tool_calls, cost, step_id, sub_run_id "
                + "FROM ai_calls WHERE run_id = ? ORDER BY ts", runId)) {
            Map<String, Object> m = new LinkedHashMap<>(c);
            java.nio.file.Path f = cr.dataDir.resolve("ai-content").resolve(c.get("id") + ".json");
            m.remove("id");
            // Phase 4.11c: the cost, in the connection's currency
            if (c.get("cost") instanceof Number cost) {
                if (currencies == null) currencies = connectionCurrencies();
                m.put("cost", cost.doubleValue());
                m.put("currency", c.get("connection") == null ? "" : currencies.getOrDefault(String.valueOf(c.get("connection")), ""));
            }
            // the prompt and answer (full logging, item 4n) only for people who may read the audit trail
            if (seeContent && java.nio.file.Files.isRegularFile(f)) try { m.put("content", JsonLite.parse(java.nio.file.Files.readString(f))); } catch (Exception ignored) { }
            for (String k : List.of("masked", "tool_calls")) if (c.get(k) instanceof String sv && !sv.isBlank()) { try { m.put(k, JsonLite.parse(sv)); } catch (RuntimeException ignored) { } }
            out.add(m);
        }
        return out;
    }

    /** Totals by model, agent and day, masking and tool use, and the latest calls, for the last N days. */
    public Map<String, Object> aiGovernance(User by, int days) { return aiGovernance(by, Map.of("days", String.valueOf(days))); }

    /** AI calls over a period: from and to (ISO times or dates), or the last days (30, at most 365) up to now. */
    public Map<String, Object> aiGovernance(User by, Map<String, String> q) {
        cr.require(by, "audit.view", "view AI governance");
        int days = Math.max(1, Math.min(365, intOr(q.get("days"), 30)));
        Instant until = q.get("to") == null || q.get("to").isBlank() ? now() : instant(q.get("to"), true);
        Instant since = q.get("from") == null || q.get("from").isBlank() ? until.minus(Duration.ofDays(days)) : instant(q.get("from"), false);
        if (since.isAfter(until)) throw new OoaException("CR.BAD_INPUT", "The start of the period is after its end");
        Map<String, Object> m = new LinkedHashMap<>();
        Map<String, Object> t = db.one("SELECT COUNT(*) AS calls, SUM(input_tokens) AS input_tokens, SUM(output_tokens) AS output_tokens, AVG(latency_ms) AS avg_latency_ms, " +
                "SUM(CASE WHEN masked IS NOT NULL AND masked <> '[]' AND masked <> '' THEN 1 ELSE 0 END) AS masked_calls, " +
                "SUM(CASE WHEN tool_calls IS NOT NULL AND tool_calls <> '[]' THEN 1 ELSE 0 END) AS tool_calls FROM ai_calls WHERE ts >= ? AND ts < ?", since, until);
        // Phase 4.11c: cost per currency (each connection's prices are in its own currency), in the totals, per model and per agent
        Map<String, String> currencies = connectionCurrencies();
        Map<String, Object> totals = new LinkedHashMap<>(t);
        totals.put("cost", new LinkedHashMap<String, Double>());
        List<Map<String, Object>> byModel = new ArrayList<>(), byAgent = new ArrayList<>();
        Map<String, Map<String, Object>> modelRows = new HashMap<>(), agentRows = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT provider, model, COUNT(*) AS calls, SUM(input_tokens) AS input_tokens, SUM(output_tokens) AS output_tokens, AVG(latency_ms) AS avg_latency_ms " +
                "FROM ai_calls WHERE ts >= ? AND ts < ? GROUP BY provider, model ORDER BY calls DESC", since, until)) {
            Map<String, Object> row = new LinkedHashMap<>(r);
            row.put("cost", new LinkedHashMap<String, Double>());
            byModel.add(row);
            modelRows.put(r.get("provider") + "\u0000" + r.get("model"), row);
        }
        for (Map<String, Object> r : db.query("SELECT bot_path, COUNT(*) AS calls, SUM(input_tokens) + SUM(output_tokens) AS tokens FROM ai_calls WHERE ts >= ? AND ts < ? GROUP BY bot_path ORDER BY calls DESC LIMIT 20", since, until)) {
            Map<String, Object> row = new LinkedHashMap<>(r);
            row.put("cost", new LinkedHashMap<String, Double>());
            byAgent.add(row);
            agentRows.put(String.valueOf(r.get("bot_path")), row);
        }
        for (Map<String, Object> r : db.query("SELECT provider, model, bot_path, connection, SUM(cost) AS c FROM ai_calls WHERE ts >= ? AND ts < ? AND cost IS NOT NULL " +
                "GROUP BY provider, model, bot_path, connection", since, until)) {
            addCost(totals, currencies, r.get("connection"), r.get("c"));
            Map<String, Object> mr = modelRows.get(r.get("provider") + "\u0000" + r.get("model")), ar = agentRows.get(String.valueOf(r.get("bot_path")));
            if (mr != null) addCost(mr, currencies, r.get("connection"), r.get("c"));
            if (ar != null) addCost(ar, currencies, r.get("connection"), r.get("c"));
        }
        m.put("totals", totals);
        m.put("by_model", byModel);
        m.put("by_agent", byAgent);
        m.put("by_user", db.query("SELECT requested_by, COUNT(*) AS calls FROM ai_calls WHERE ts >= ? AND ts < ? GROUP BY requested_by ORDER BY calls DESC LIMIT 20", since, until));
        List<Map<String, Object>> recent = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT id, run_id, bot_path, requested_by, ts, purpose, provider, model, connection, input_tokens, output_tokens, latency_ms, masked, tool_calls, prompt_sha256, cost, step_id " +
                "FROM ai_calls WHERE ts >= ? AND ts < ? ORDER BY ts DESC LIMIT 200", since, until)) {
            Map<String, Object> row = new LinkedHashMap<>(r);
            if (r.get("cost") instanceof Number cost) {
                row.put("cost", cost.doubleValue());
                row.put("currency", r.get("connection") == null ? "" : currencies.getOrDefault(String.valueOf(r.get("connection")), ""));
            }
            recent.add(row);
        }
        m.put("recent", recent);
        m.put("days", days);
        m.put("from", since.toString());
        m.put("to", until.toString());
        return m;
    }

    /** Run review Q12: text for LIKE '%…%' ESCAPE '!', lower case, with %, _ and [ taken as written. */
    static String likeAny(String text) {
        return "%" + text.strip().toLowerCase(Locale.ROOT).replace("!", "!!").replace("%", "!%").replace("_", "!_").replace("[", "![") + "%";
    }

    /**
     * Every queue the person may see, with its counts. Run review Q12: the counts and the members of all queues are
     * read in one query each (they were read per queue, every 10 seconds per open page).
     */
    public List<Map<String, Object>> queues(User by) {
        cr.require(by, "queues.view", "view work queues");
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Map<String, Object>> counts = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT queue_id, status, COUNT(*) AS n FROM queue_items GROUP BY queue_id, status"))
            counts.computeIfAbsent((String) r.get("queue_id"), k -> emptyCounts()).put((String) r.get("status"), r.get("n"));
        Map<String, List<String>> members = new HashMap<>();
        boolean all = cr.can(by, "queues.all");
        List<String> mine = all ? List.of() : cr.teams.principalsOf(by.username(), by.role());
        Set<String> hasMembers = new HashSet<>();
        for (Map<String, Object> r : db.query("SELECT queue_id, principal, member_role FROM queue_members")) {
            hasMembers.add((String) r.get("queue_id"));
            if (mine.contains((String) r.get("principal"))) members.computeIfAbsent((String) r.get("queue_id"), k -> new ArrayList<>()).add((String) r.get("member_role"));
        }
        for (Map<String, Object> q : db.query("SELECT * FROM queues ORDER BY name")) {
            String qid = (String) q.get("id");
            List<String> my = members.getOrDefault(qid, List.of()).stream().distinct().toList();
            if (!all && hasMembers.contains(qid) && my.isEmpty()) continue;
            Map<String, Object> m = new LinkedHashMap<>(q);
            m.put("my_roles", my);
            m.put("counts", counts.getOrDefault(qid, emptyCounts()));
            if (q.get("sla_minutes") instanceof Number sla && sla.intValue() > 0)
                m.put("overdue", cr.count("SELECT COUNT(*) AS n FROM queue_items WHERE queue_id = ? AND status IN (" + slaStatuses(q.get("sla_pause_deferred")) + ") AND created < ?",
                        q.get("id"), now().minus(Duration.ofMinutes(sla.intValue()))));
            out.add(m);
        }
        return out;
    }

    private static Map<String, Object> emptyCounts() {
        Map<String, Object> c = new LinkedHashMap<>();
        for (String s : List.of("new", "in_progress", "review", "retry", "success", "failed", "deferred")) c.put(s, 0L);
        return c;
    }

    public Map<String, Object> counts(String queueId) {
        Map<String, Object> c = emptyCounts();
        for (Map<String, Object> r : db.query("SELECT status, COUNT(*) AS n FROM queue_items WHERE queue_id = ? GROUP BY status", queueId)) c.put((String) r.get("status"), r.get("n"));
        return c;
    }

    public Map<String, Object> saveQueue(User by, String queueId, Map<String, Object> q, String ip) { return db.saveAll(() -> saveQueueNow(by, queueId, q, ip)); }

    private Map<String, Object> saveQueueNow(User by, String queueId, Map<String, Object> q, String ip) {
        cr.require(by, "queues.manage", "manage work queues");
        if (queueId != null && !queueId.isBlank()) requireQueue(by, queueId, "manage", "change this work queue");
        String model = q.get("model_id") instanceof String ms && !ms.isBlank() ? ms : null;
        if (model != null && db.one("SELECT id FROM work_item_models WHERE id = ?", model) == null) throw notFound("Work item model");
        String name = String.valueOf(q.getOrDefault("name", "")).trim();
        if (name.isEmpty() || name.length() > 120) throw new OoaException("CR.BAD_INPUT", "Queue names have 1 to 120 characters");
        if (db.one("SELECT id FROM queues WHERE name = ? AND id <> ?", name, queueId == null ? "" : queueId) != null) throw new OoaException("CR.CONFLICT", "There is already a work queue named " + name, "Give this queue another name.");
        if (q.get("description") instanceof String d0 && d0.length() > 1000) throw new OoaException("CR.BAD_INPUT", "A description has at most 1,000 characters");
        String bot = (String) q.get("bot_path");
        if (bot != null && !bot.isBlank()) cr.content(bot, "production");
        String pool = (String) q.get("pool_id");
        if (pool != null && !pool.isBlank() && db.one("SELECT id FROM device_pools WHERE id = ?", pool) == null) throw notFound("Runner pool");
        int attempts = q.get("max_attempts") == null || String.valueOf(q.get("max_attempts")).isBlank() ? 1 : cr0(smallInt(q.get("max_attempts"), 0, 10, "Attempts"));
        if (attempts < 1 || attempts > 10) throw new OoaException("CR.BAD_INPUT", "Attempts must be between 1 and 10");
        Integer sla = smallInt(q.get("sla_minutes"), 0, 525_600, "Minutes to finish an item");
        String qid = queueId == null || queueId.isBlank() ? id("queue") : queueId;
        if (queueId == null || queueId.isBlank())
            db.update("INSERT INTO queues (id, name, description, bot_path, pool_id, sla_minutes, max_attempts, processing, run_as, created_by, created) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    qid, name, q.get("description"), blankToNull(bot), blankToNull(pool), sla, attempts, false, by.username(), by.username(), now());
        else if (db.update("UPDATE queues SET name = ?, description = ?, bot_path = ?, pool_id = ?, sla_minutes = ?, max_attempts = ? WHERE id = ?",
                name, q.get("description"), blankToNull(bot), blankToNull(pool), sla, attempts, qid) == 0) throw notFound("Queue");
        if (q.containsKey("model_id")) {
            if (queueId != null && !queueId.isBlank() && model != null && !model.equals(db.one("SELECT model_id FROM queues WHERE id = ?", qid).get("model_id"))
                    && cr.count("SELECT COUNT(*) AS n FROM queue_items WHERE queue_id = ?", qid) > 0)
                throw new OoaException("CR.CONFLICT", "The queue already has work items", "The work item model can only change while the queue is empty.");
            db.update("UPDATE queues SET model_id = ? WHERE id = ?", model, qid);
        }
        cr.audit.record(by.username(), "queue.save", "queue", qid, Map.of("name", name), "ok", ip);
        // "Encrypt item data" (G31): the queue's items are re-written encrypted (or plain) at once
        if (q.get("encrypt_data") instanceof Boolean enc) queueTools.setEncryption(by, qid, enc, ip);
        if (q.containsKey("retry_delay_seconds") || q.containsKey("dead_letter_queue")) saveRetryPolicy(qid, q);
        if (q.containsKey("sla_pause_deferred")) db.update("UPDATE queues SET sla_pause_deferred = ? WHERE id = ?", Boolean.TRUE.equals(q.get("sla_pause_deferred")), qid);
        queueLimits(qid, q);   // run review Q10
        return Map.of("id", qid);
    }

    /** Run review Q10: at most N runners, its share, the hours it starts items in, and the minutes before an item's deadline it goes first. */
    void queueLimits(String qid, Map<String, Object> q) {
        if (q.containsKey("max_runners")) db.update("UPDATE queues SET max_runners = ? WHERE id = ?", smallInt(q.get("max_runners"), 0, 500, "At most this many runners"), qid);
        if (q.containsKey("share_weight")) db.update("UPDATE queues SET share_weight = ? WHERE id = ?", smallInt(q.get("share_weight"), 0, 100, "Share"), qid);
        if (q.containsKey("deadline_minutes")) db.update("UPDATE queues SET deadline_minutes = ? WHERE id = ?", smallInt(q.get("deadline_minutes"), 0, 10080, "Minutes before the deadline"), qid);
        if (q.containsKey("window_from") || q.containsKey("window_to")) {
            String f = q.get("window_from") instanceof String s && !s.isBlank() ? s : null, e = q.get("window_to") instanceof String s2 && !s2.isBlank() ? s2 : null;
            if ((f == null) != (e == null)) throw new OoaException("CR.BAD_INPUT", "Give both the start and the end of the hours, or neither");
            for (String x : new String[] {f, e}) if (x != null && !x.matches("^([01]\\d|2[0-3]):[0-5]\\d$")) throw new OoaException("CR.BAD_INPUT", "Hours are HH:MM");
            if (f != null && f.equals(e)) throw new OoaException("CR.BAD_INPUT", "The hours start and end at different times");
            db.update("UPDATE queues SET window_from = ?, window_to = ? WHERE id = ?", f, e, qid);
        }
        // run review Q13
        if (q.containsKey("exception_reasons")) db.update("UPDATE queues SET exception_reasons = ? WHERE id = ?", reasonList(q.get("exception_reasons")), qid);
        if (q.containsKey("defer_reasons")) db.update("UPDATE queues SET defer_reasons = ? WHERE id = ?", reasonList(q.get("defer_reasons")), qid);
        if (q.containsKey("time_zone")) {
            String z = q.get("time_zone") instanceof String s && !s.isBlank() ? s.trim() : null;
            if (z != null) try { ZoneId.of(z); } catch (RuntimeException ex) { throw new OoaException("CR.BAD_INPUT", "Unknown time zone: " + z); }
            db.update("UPDATE queues SET time_zone = ? WHERE id = ?", z, qid);
        }
    }

    /** Run review Q13: a list of reasons (an array, or one per line): each up to 100 characters, at most 50, stored one per line. */
    static String reasonList(Object v) {
        List<String> out = new ArrayList<>();
        for (Object o : v instanceof List<?> l ? l : v == null ? List.of() : Arrays.asList(String.valueOf(v).split("\\R"))) {
            String t = String.valueOf(o).strip();
            if (t.isEmpty() || out.contains(t)) continue;
            if (t.length() > 100) throw new OoaException("CR.BAD_INPUT", "A reason has at most 100 characters: " + t.substring(0, 40) + "…");
            out.add(t);
        }
        if (out.size() > 50) throw new OoaException("CR.BAD_INPUT", "At most 50 reasons");
        return out.isEmpty() ? null : String.join("\n", out);
    }

    static List<String> reasons(Object stored) { return stored == null ? List.of() : Arrays.stream(String.valueOf(stored).split("\n")).filter(x -> !x.isBlank()).toList(); }

    private static int cr0(Integer n) { return n == null ? 0 : n; }

    private static Integer smallInt(Object v, int min, int max, String what) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        int n;
        try { n = v instanceof Number x ? x.intValue() : Integer.parseInt(String.valueOf(v).trim()); } catch (NumberFormatException e) { throw new OoaException("CR.BAD_INPUT", what + ": a whole number"); }
        if (n < min || n > max) throw new OoaException("CR.BAD_INPUT", what + ": " + min + " to " + max);
        return n == 0 ? null : n;
    }

    /** Run review Q10: whether the queue's hours are open now (true when it has none). */
    static boolean queueOpen(Map<String, Object> q, Instant at) {
        Object from = q.get("window_from"), to = q.get("window_to");
        if (from == null || to == null) return true;
        ZoneId zone;
        try { zone = ZoneId.of(q.get("time_zone") == null ? "UTC" : String.valueOf(q.get("time_zone"))); } catch (RuntimeException e) { zone = ZoneOffset.UTC; }
        java.time.LocalTime f = java.time.LocalTime.parse(String.valueOf(from)), e = java.time.LocalTime.parse(String.valueOf(to)), now = at.atZone(zone).toLocalTime();
        return f.isBefore(e) ? !now.isBefore(f) && now.isBefore(e) : !now.isBefore(f) || now.isBefore(e);
    }

    static String blankToNull(String s) { return s == null || s.isBlank() ? null : s; }

    public void deleteQueue(User by, String qid, String ip) {
        cr.require(by, "queues.manage", "manage work queues");
        requireQueue(by, qid, "manage", "delete this work queue");
        if (cr.count("SELECT COUNT(*) AS n FROM queue_items WHERE queue_id = ? AND status = 'in_progress'", qid) > 0)
            throw new OoaException("CR.CONFLICT", "Items are being worked on", "Stop processing and wait for them to finish.");
        db.tx(() -> { db.update("DELETE FROM queue_items WHERE queue_id = ?", qid); db.update("DELETE FROM queue_members WHERE queue_id = ?", qid);
            if (db.update("DELETE FROM queues WHERE id = ?", qid) == 0) throw notFound("Queue"); return null; });
        cr.audit.record(by.username(), "queue.delete", "queue", qid, null, "ok", ip);
    }

    /** Starts or stops automatic processing; processing needs an agent and a runner pool. The person who starts it is the run-as user. */
    public void setProcessing(User by, String qid, boolean on, String ip) {
        cr.require(by, "queues.work", "process work queues");
        requireQueue(by, qid, "process", "process this work queue");
        Map<String, Object> q = db.one("SELECT * FROM queues WHERE id = ?", qid);
        if (q == null) throw notFound("Queue");
        if (on && (q.get("bot_path") == null || q.get("pool_id") == null))
            throw new OoaException("CR.BAD_INPUT", "Choose the agent and the runner pool that process this queue first");
        db.update("UPDATE queues SET processing = ?, run_as = ? WHERE id = ?", on, by.username(), qid);
        cr.audit.record(by.username(), on ? "queue.start" : "queue.stop", "queue", qid, null, "ok", ip);
    }

    /**
     * Adds work items: a list of dictionaries (data), each optionally with "_reference" and "_priority", and (G31)
     * "_tags" (a list or comma-separated text) and "_if_exists" (error, skip or update: the reference is then unique in
     * the queue). Answers added, ids (in order, also of items skipped or updated), outcomes, skipped and updated.
     */
    public Map<String, Object> addItems(User by, String qid, List<Object> items, String ip) { return addItemsAs(by, by.username(), qid, items, ip); }

    @SuppressWarnings("unchecked")
    public Map<String, Object> addItemsAs(User by, String actor, String qid, List<Object> items, String ip) {
        cr.require(by, "queues.work", "add work items");
        Map<String, Object> queue = db.one("SELECT id, model_id FROM queues WHERE id = ?", qid);
        if (queue == null) throw notFound("Queue");
        requireQueue(by, qid, "add", "add work items to this queue");
        if (items == null || items.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Send at least one item");
        if (items.size() > 10000) throw new OoaException("CR.TOO_LARGE", "Add at most 10,000 items at a time", "Add the items in parts of at most 10,000.");
        List<Map<String, Object>> fields = modelFields((String) queue.get("model_id"));
        boolean encrypt = queueTools.encrypted(qid);
        List<String> ids = new ArrayList<>();
        List<Object> outcomes = new ArrayList<>();
        List<String> refs = new ArrayList<>();
        db.tx(() -> {
            int row = 0;
            for (Object o : items) {
                row++;
                if (!(o instanceof Map<?, ?> m)) throw new OoaException("CR.BAD_INPUT", "Each item is a JSON object");
                Map<String, Object> item = new LinkedHashMap<>((Map<String, Object>) m);
                Object ref = item.remove("_reference");
                Object pr = item.remove("_priority");
                if (pr != null && !(pr instanceof Number)) throw new OoaException("CR.BAD_INPUT", "Item " + row + ": the priority is a number", "Give a whole number, such as 5; higher goes first.");
                Instant deadline = deadlineOf(item.remove("_deadline"));   // run review Q10
                List<String> tags = QueueTools.tags(item.remove("_tags"));
                String ifExists = QueueTools.ifExists(item.remove("_if_exists"));
                if (fields != null) item = checkItem(fields, item, "Item " + row);
                Map<String, Object> r = queueTools.addOne(qid, encrypt, item, ref == null ? null : String.valueOf(ref), pr instanceof Number n ? n.intValue() : null, tags, ifExists);
                ids.add((String) r.get("id"));
                if (deadline != null && !"skipped".equals(r.get("outcome"))) db.update("UPDATE queue_items SET deadline = ? WHERE id = ?", deadline, r.get("id"));
                outcomes.add(r.get("outcome"));
                refs.add(ref == null ? null : String.valueOf(ref));
            }
            return null;
        });
        // queue.item_added (G38) once the items are saved, so a batch that was refused announces nothing
        for (int i = 0; i < ids.size(); i++) if ("added".equals(outcomes.get(i))) cr.events.emit("queue.item_added", QueueTools.item(ids.get(i), qid, refs.get(i), "new"));
        long added = outcomes.stream().filter("added"::equals).count(), skipped = outcomes.stream().filter("skipped"::equals).count();
        Map<String, Object> detail = new LinkedHashMap<>(Map.of("count", added));
        if (skipped > 0) detail.put("skipped", skipped);
        if (added + skipped < outcomes.size()) detail.put("updated", outcomes.size() - added - skipped);
        cr.audit.record(actor, "queue.add_items", "queue", qid, detail, "ok", ip);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("added", (int) added); out.put("ids", ids); out.put("outcomes", outcomes);
        out.put("skipped", (int) skipped); out.put("updated", (int) (outcomes.size() - added - skipped));
        return out;
    }

    public Map<String, Object> items(User by, String qid, String status, String q, int limit, int offset) { return items(by, qid, status, q, null, limit, offset); }

    /** A page of items, newest first; tag (comma-separated): only items with every one of these tags (G31). */
    public Map<String, Object> items(User by, String qid, String status, String q, String tag, int limit, int offset) {
        Map<String, String> f = new HashMap<>();
        if (status != null) f.put("status", status);
        if (q != null) f.put("q", q);
        if (tag != null) f.put("tag", tag);
        return items(by, qid, f, limit, offset);
    }

    /** Run review Q8: the columns a list of items sorts by (newest first when none is given). */
    static final Map<String, String> ITEM_SORT = Map.ofEntries(Map.entry("created", "created"), Map.entry("priority", "priority"), Map.entry("status", "status"),
            Map.entry("attempts", "attempts"), Map.entry("reference", "reference"), Map.entry("updated", "updated"), Map.entry("finished", "finished"), Map.entry("deadline", "deadline"));

    /**
     * Run review Q8: the WHERE of a list of items from its filters: status, q (reference and, on a plain queue, data),
     * tag, error_kind, created_from / created_to (YYYY-MM-DD), sla (overdue | at_risk, from the queue's target time),
     * and f.<field>=value (a data field equal to the value; not on an encrypted queue).
     */
    String itemsWhere(String qid, Map<String, String> f, List<Object> p) {
        p.add(qid);
        StringBuilder where = new StringBuilder(" WHERE queue_id = ?");
        String status = f.get("status"), q = f.get("q");
        if (status != null && !status.isBlank()) { where.append(" AND status = ?"); p.add(status); }
        boolean encrypted = queueTools.encrypted(qid);
        if (q != null && !q.isBlank()) {
            String like = likeAny(q);   // run review Q12: % and _ are searched as written
            if (encrypted) { where.append(" AND LOWER(COALESCE(reference, '')) LIKE ? ESCAPE '!'"); p.add(like); }
            else { where.append(" AND (LOWER(COALESCE(reference, '')) LIKE ? ESCAPE '!' OR LOWER(data) LIKE ? ESCAPE '!')"); p.add(like); p.add(like); }
        }
        where.append(QueueTools.tagFilter("tags", QueueTools.tags(f.get("tag")), p));
        if (f.get("error_kind") instanceof String ek && !ek.isBlank()) { where.append(" AND error_kind = ?"); p.add(ek); }
        if (f.get("reason") instanceof String rs && !rs.isBlank()) { where.append(" AND reason = ?"); p.add(rs.strip()); }   // run review Q13
        if (f.get("created_from") instanceof String cf && !cf.isBlank()) { where.append(" AND created >= ?"); p.add(ControlRoom.instant(cf, false)); }
        if (f.get("created_to") instanceof String ct && !ct.isBlank()) { where.append(" AND created <= ?"); p.add(ControlRoom.instant(ct, true)); }
        if (f.get("sla") instanceof String sla && !sla.isBlank()) {
            Map<String, Object> qu = db.one("SELECT sla_minutes, sla_pause_deferred FROM queues WHERE id = ?", qid);
            if (qu == null || !(qu.get("sla_minutes") instanceof Number mins)) where.append(" AND 1 = 0");   // no target time: nothing is late
            else {
                where.append(" AND status IN (" + slaStatuses(qu.get("sla_pause_deferred")) + ") AND created < ?");
                Instant due = now().minus(Duration.ofMinutes(mins.longValue()));
                if (sla.equals("overdue")) p.add(due);
                else if (sla.equals("at_risk")) { p.add(now().minus(Duration.ofMinutes(mins.longValue() * 3 / 4))); where.append(" AND created >= ?"); p.add(due); }
                else throw new OoaException("CR.BAD_INPUT", "sla is overdue or at_risk");
            }
        }
        for (var e : f.entrySet()) {
            if (!e.getKey().startsWith("f.") || e.getValue() == null || e.getValue().isBlank()) continue;
            String field = e.getKey().substring(2);
            if (!FIELD.matcher(field).matches()) throw new OoaException("CR.BAD_INPUT", "Not a field name: " + field);
            if (encrypted) throw new OoaException("CR.BAD_INPUT", "This queue keeps its item data encrypted, so items cannot be filtered by a field", "Filter by reference, status, tag or dates.");
            // the stored JSON: "field":"value" for text, "field":value for numbers and true/false
            String v = e.getValue().trim();
            where.append(" AND (data LIKE ? OR data LIKE ?)");
            p.add("%\"" + field + "\":" + JsonLite.write(v) + "%");
            p.add("%\"" + field + "\":" + v.replaceAll("[^0-9A-Za-z.\\-]", "") + "%");
        }
        return where.toString();
    }

    /** Run review Q8: a page of items, filtered (see itemsWhere) and sorted by a column (sort=priority or -priority). */
    public Map<String, Object> items(User by, String qid, Map<String, String> f, int limit, int offset) {
        cr.require(by, "queues.view", "view work queues");
        requireQueue(by, qid, "view", "view this work queue");
        List<Object> p = new ArrayList<>();
        String where = itemsWhere(qid, f, p);
        long total = cr.count("SELECT COUNT(*) AS n FROM queue_items" + where, p.toArray());
        List<Object> page = new ArrayList<>(p);
        page.add(Math.max(1, Math.min(500, limit)));
        page.add(Math.max(0, offset));
        String sort = f.getOrDefault("sort", "");
        boolean desc = sort.startsWith("-");
        String col = ITEM_SORT.get(desc ? sort.substring(1) : sort);
        String order = col == null ? "created DESC, id DESC"
            : "CASE WHEN " + col + " IS NULL THEN 1 ELSE 0 END, " + col + (desc ? " DESC" : " ASC") + ", id DESC";   // empty values last; id keeps pages apart
        List<Map<String, Object>> rows = db.query("SELECT * FROM queue_items" + where + " ORDER BY " + order + " LIMIT ? OFFSET ?", page.toArray());
        return Map.of("items", rows.stream().map(queueTools::view).toList(), "total", total);
    }

    /** Run review Q7: the ids of every item matching the filters (at most EXPORT_MAX), for an action on all of them. */
    public List<Object> matchingIds(User by, String qid, Map<String, String> f) {
        cr.require(by, "queues.view", "view work queues");
        requireQueue(by, qid, "view", "view this work queue");
        List<Object> p = new ArrayList<>();
        String where = itemsWhere(qid, f, p);
        List<Object> ids = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT id FROM queue_items" + where + " ORDER BY created LIMIT " + (EXPORT_MAX + 1), p.toArray())) ids.add(r.get("id"));
        if (ids.size() > EXPORT_MAX) throw new OoaException("CR.TOO_LARGE", "More than " + EXPORT_MAX + " items match", "Narrow the filter and run the action again.");
        return ids;
    }

    /**
     * Run review Q7: an action (retry, defer, delete) on every item that matches the filters, in parts of 1,000, with
     * one audit record naming the filter. Returns {changed, skipped, matched}.
     */
    public Map<String, Object> updateMatching(User by, String qid, Map<String, String> f, String action, Instant until, String ip) { return updateMatching(by, qid, f, action, until, null, ip); }

    /** Run review Q13: with the reason items are deferred for. */
    public Map<String, Object> updateMatching(User by, String qid, Map<String, String> f, String action, Instant until, String reason, String ip) {
        cr.require(by, "queues.work", "change work items");
        List<Object> ids = matchingIds(by, qid, f);
        int changed = 0, skipped = 0;
        for (int i = 0; i < ids.size(); i += 1000) {
            Map<String, Object> r = updateItems(by, qid, ids.subList(i, Math.min(ids.size(), i + 1000)), action, until, null, false, reason);
            changed += ((Number) r.get("changed")).intValue(); skipped += ((Number) r.get("skipped")).intValue();
        }
        Map<String, Object> detail = new LinkedHashMap<>(Map.of("matched", ids.size(), "changed", changed, "filter", new TreeMap<>(f)));
        cr.audit.record(by.username(), "queue.items_" + action + "_matching", "queue", qid, detail, "ok", ip);
        return Map.of("changed", changed, "skipped", skipped, "matched", ids.size());
    }

    /** Run review Q9: one line of an item's history. */
    void itemEvent(String itemId, String qid, String actor, String action, String detail) {
        db.update("INSERT INTO queue_item_events (id, item_id, queue_id, at, actor, action, detail) VALUES (?,?,?,?,?,?,?)", id("qie"), itemId, qid, now(), actor, action,
                detail == null ? null : detail.length() > 1900 ? detail.substring(0, 1900) : detail);
    }

    /**
     * Run review Q9: an item's history, newest first: each attempt (its run, runner, how it ended and the error code)
     * and each change people made (retried, deferred, changed, moved), with who and when.
     */
    public List<Map<String, Object>> itemHistory(User by, String qid, String itemId) {
        cr.require(by, "queues.view", "view work queues");
        requireQueue(by, qid, "view", "view this work queue");
        if (db.one("SELECT id FROM queue_items WHERE id = ? AND queue_id = ?", itemId, qid) == null) throw notFound("Work item");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT r.id, r.status, r.created, r.started, r.finished, r.error, r.device_id, d.name AS device_name FROM runs r LEFT JOIN devices d ON d.id = r.device_id "
                + "WHERE r.queue_item_id = ? ORDER BY r.created DESC LIMIT 200", itemId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("at", r.get("started") != null ? r.get("started") : r.get("created"));
            m.put("kind", "attempt");
            m.put("run_id", r.get("id")); m.put("status", r.get("status")); m.put("finished", r.get("finished"));
            m.put("runner", r.get("device_name") != null ? r.get("device_name") : r.get("device_id"));
            if (r.get("error") != null) try { Object e = JsonLite.parse(String.valueOf(r.get("error"))); if (e instanceof Map<?, ?> em) m.put("error", em.get("code")); } catch (RuntimeException ignored) { /* not JSON */ }
            out.add(m);
        }
        for (Map<String, Object> e : db.query("SELECT at, actor, action, detail FROM queue_item_events WHERE item_id = ? ORDER BY at DESC LIMIT 500", itemId)) {
            Map<String, Object> m = new LinkedHashMap<>(e);
            m.put("kind", "change");
            out.add(m);
        }
        out.sort(Times.newest("at"));
        return out;
    }

    public Map<String, Object> updateItems(User by, String qid, List<Object> ids, String action, String ip) { return updateItems(by, qid, ids, action, null, ip); }

    /**
     * Puts failed or deferred items back to new (attempts reset) or marks items deferred. A deferred item with a time
     * (until) is picked up again by itself once that time has passed; without one it waits until someone retries it.
     */
    public Map<String, Object> updateItems(User by, String qid, List<Object> ids, String action, Instant until, String ip) { return updateItems(by, qid, ids, action, until, ip, true); }

    Map<String, Object> updateItems(User by, String qid, List<Object> ids, String action, Instant until, String ip, boolean audited) { return updateItems(by, qid, ids, action, until, ip, audited, null); }

    /** Run review Q13: a defer says why (one of the queue's defer reasons, or any text for Other). */
    public Map<String, Object> updateItems(User by, String qid, List<Object> ids, String action, Instant until, String ip, boolean audited, String reason) {
        cr.require(by, "queues.work", "change work items");
        int asked = ids == null ? 0 : ids.size();
        // run review Q1: what changed, and how many were left as they were (in progress, or done)
        if (action.equals("delete")) { int d = deleteItems(by, qid, ids, ip); return Map.of("changed", d, "skipped", asked - d); }
        requireQueue(by, qid, "process", "change work items in this queue");
        String to = switch (action) { case "retry" -> "new"; case "defer" -> "deferred"; default -> throw new OoaException("CR.BAD_INPUT", "Use retry, defer or delete"); };
        Instant deferUntil = to.equals("deferred") ? until : null;
        String why = to.equals("deferred") && reason != null && !reason.isBlank() ? reason.strip().substring(0, Math.min(200, reason.strip().length())) : null;
        int n = 0;
        for (Object o : ids == null ? List.of() : ids) {
            // a retried item starts afresh (its reason goes); a deferred one keeps why
            int one = db.update("UPDATE queue_items SET status = ?, attempts = CASE WHEN ? = 'new' THEN 0 ELSE attempts END, defer_until = ?, updated = ?, updated_by = ?, reason = ? WHERE id = ? AND queue_id = ? AND status IN ('failed', 'deferred', 'new', 'retry')",
                    to, to, deferUntil, now(), by.username(), why, String.valueOf(o), qid);
            if (one == 1) itemEvent(String.valueOf(o), qid, by.username(), action.equals("retry") ? "retried" : "deferred",
                    deferUntil == null && why == null ? null : ((deferUntil == null ? "" : "until " + deferUntil) + (why == null ? "" : (deferUntil == null ? "" : "; ") + why)));   // run review Q9
            n += one;
        }
        Map<String, Object> detail = new LinkedHashMap<>(Map.of("count", n));
        if (deferUntil != null) detail.put("until", deferUntil.toString());
        if (why != null) detail.put("reason", why);
        if (audited) cr.audit.record(by.username(), "queue.items_" + action, "queue", qid, detail, "ok", ip);
        return Map.of("changed", n, "skipped", asked - n);
    }

    // ----- work item models, queue members, single items, CSV -----

    static final Set<String> FIELD_TYPES = Set.of("text", "number", "boolean", "date");
    static final java.util.regex.Pattern FIELD = java.util.regex.Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,63}$");

    public List<Map<String, Object>> workItemModels(User by) {
        cr.require(by, "queues.view", "view work queues");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> m : db.query("SELECT * FROM work_item_models ORDER BY name")) {
            Map<String, Object> r = new LinkedHashMap<>(m);
            r.put("fields", JsonLite.parse((String) m.get("fields")));
            r.put("queues", cr.count("SELECT COUNT(*) AS n FROM queues WHERE model_id = ?", m.get("id")));
            out.add(r);
        }
        return out;
    }

    /**
     * A work item model: the fields every item of a queue has, each {name, type: text|number|boolean|date, required,
     * display (shown in the item list)}. Items are checked against it when they are added or changed.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> saveWorkItemModel(User by, String modelId, Map<String, Object> m, String ip) {
        cr.require(by, "queues.manage", "manage work queues");
        String name = String.valueOf(m.getOrDefault("name", "")).trim();
        if (name.isEmpty() || name.length() > 120) throw new OoaException("CR.BAD_INPUT", "Model names have 1 to 120 characters");
        if (!(m.get("fields") instanceof List<?> list) || list.isEmpty()) throw new OoaException("CR.BAD_INPUT", "A model has at least one field");
        if (list.size() > 100) throw new OoaException("CR.TOO_LARGE", "A model has at most 100 fields", "Keep a work item model to at most 100 fields.");
        List<Map<String, Object>> fields = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> f)) throw new OoaException("CR.BAD_INPUT", "Each field is {name, type, required}");
            String fn = String.valueOf(f.get("name")), type = String.valueOf(f.containsKey("type") ? f.get("type") : "text");
            if (!FIELD.matcher(fn).matches()) throw new OoaException("CR.BAD_INPUT", "Field '" + fn + "': names start with a letter or _ and use letters, digits and _");
            if (!seen.add(fn.toLowerCase(Locale.ROOT))) throw new OoaException("CR.BAD_INPUT", "Field '" + fn + "' is there twice");
            if (!FIELD_TYPES.contains(type)) throw new OoaException("CR.BAD_INPUT", "Field '" + fn + "': the type is text, number, boolean or date");
            Map<String, Object> clean = new LinkedHashMap<>();
            clean.put("name", fn); clean.put("type", type);
            clean.put("required", Boolean.TRUE.equals(f.get("required")));
            clean.put("display", !Boolean.FALSE.equals(f.get("display")));
            fields.add(clean);
        }
        String id = modelId == null || modelId.isBlank() ? id("model") : modelId;
        if (modelId == null || modelId.isBlank())
            db.update("INSERT INTO work_item_models (id, name, description, fields, created, created_by) VALUES (?,?,?,?,?,?)", id, name, m.get("description"), JsonLite.write(fields), now(), by.username());
        else {
            Map<String, Object> old = db.one("SELECT fields FROM work_item_models WHERE id = ?", id);
            if (old == null) throw notFound("Work item model");
            // a model in use can gain optional fields and change labels, but not lose fields, change types or add required ones
            if (cr.count("SELECT COUNT(*) AS n FROM queues q JOIN queue_items i ON i.queue_id = q.id WHERE q.model_id = ?", id) > 0) {
                Map<String, Map<String, Object>> before = new HashMap<>();
                for (Object o : (List<Object>) JsonLite.parse((String) old.get("fields"))) before.put(String.valueOf(((Map<String, Object>) o).get("name")), (Map<String, Object>) o);
                for (Map<String, Object> f : fields) {
                    Map<String, Object> b = before.remove(String.valueOf(f.get("name")));
                    if (b == null ? Boolean.TRUE.equals(f.get("required")) : !Objects.equals(b.get("type"), f.get("type")) || (!Boolean.TRUE.equals(b.get("required")) && Boolean.TRUE.equals(f.get("required"))))
                        throw new OoaException("CR.CONFLICT", "Queues with work items use this model: field '" + f.get("name") + "' cannot become required or change type", "Add a new optional field instead, or make a new model for new queues.");
                }
                if (!before.isEmpty()) throw new OoaException("CR.CONFLICT", "Queues with work items use this model: fields " + before.keySet() + " cannot be removed", "Keep the fields; queues with items still use them.");
            }
            db.update("UPDATE work_item_models SET name = ?, description = ?, fields = ? WHERE id = ?", name, m.get("description"), JsonLite.write(fields), id);
        }
        cr.audit.record(by.username(), "queue.model_save", "work_item_model", id, Map.of("name", name, "fields", fields.size()), "ok", ip);
        return Map.of("id", id);
    }

    public void deleteWorkItemModel(User by, String modelId, String ip) {
        cr.require(by, "queues.manage", "manage work queues");
        if (cr.count("SELECT COUNT(*) AS n FROM queues WHERE model_id = ?", modelId) > 0) throw new OoaException("CR.IN_USE", "Queues use this model", "Change those queues first.");
        if (db.update("DELETE FROM work_item_models WHERE id = ?", modelId) == 0) throw notFound("Work item model");
        cr.audit.record(by.username(), "queue.model_delete", "work_item_model", modelId, null, "ok", ip);
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> modelFields(String modelId) {
        if (modelId == null) return null;
        Map<String, Object> m = db.one("SELECT fields FROM work_item_models WHERE id = ?", modelId);
        return m == null ? null : (List<Map<String, Object>>) JsonLite.parse((String) m.get("fields"));
    }

    /** An item's data checked against the model: known fields only, required ones present, values of the field's type. */
    public static Map<String, Object> checkItem(List<Map<String, Object>> fields, Map<String, Object> data, String where) {
        Map<String, Object> out = new LinkedHashMap<>();
        Set<String> known = new HashSet<>();
        for (Map<String, Object> f : fields) {
            String n = String.valueOf(f.get("name"));
            known.add(n);
            Object v = data.get(n);
            if (v == null || (v instanceof String sv && sv.isEmpty())) {
                if (Boolean.TRUE.equals(f.get("required"))) throw new OoaException("CR.BAD_ITEM", where + ": the field '" + n + "' is required", "Fill in the field the message names.");
                continue;
            }
            out.put(n, switch (String.valueOf(f.get("type"))) {
                case "number" -> {
                    if (v instanceof Number) yield v;
                    try { yield new java.math.BigDecimal(String.valueOf(v).trim()); }
                    catch (NumberFormatException e) { throw new OoaException("CR.BAD_ITEM", where + ": the field '" + n + "' must be a number, not '" + v + "'", "Give a number in the field the message names."); }
                }
                case "boolean" -> {
                    if (v instanceof Boolean) yield v;
                    String t = String.valueOf(v).trim().toLowerCase(Locale.ROOT);
                    if (Set.of("true", "yes", "1").contains(t)) yield true;
                    if (Set.of("false", "no", "0").contains(t)) yield false;
                    throw new OoaException("CR.BAD_ITEM", where + ": the field '" + n + "' must be true or false, not '" + v + "'", "Give true or false in the field the message names.");
                }
                case "date" -> {
                    String t = String.valueOf(v).trim();
                    try { LocalDate.parse(t.length() > 10 ? t.substring(0, 10) : t); yield t; }
                    catch (DateTimeException e) { throw new OoaException("CR.BAD_ITEM", where + ": the field '" + n + "' must be a date like 2026-10-23, not '" + v + "'", "Give the date as year-month-day, for example 2026-10-23."); }
                }
                default -> String.valueOf(v);
            });
        }
        for (String k : data.keySet()) if (!known.contains(k)) throw new OoaException("CR.BAD_ITEM", where + ": '" + k + "' is not a field of the work item model", "Remove the field, or add it to the work item model first.");
        return out;
    }

    // members: owners manage the queue, participants add and change items, consumers process them (their runs work it)
    // run review Q11: deleting items is a right of its own (owners, and members given "remover")
    static final Set<String> MEMBER_ROLES = Set.of("owner", "participant", "consumer", "remover");

    List<String> memberRoles(User u, String qid) {
        List<String> out = new ArrayList<>();
        List<String> mine = null;
        for (Map<String, Object> r : db.query("SELECT principal, member_role FROM queue_members WHERE queue_id = ?", qid)) {
            if (mine == null) mine = cr.teams.principalsOf(u.username(), u.role());
            if (mine.contains((String) r.get("principal")) && !out.contains(r.get("member_role"))) out.add((String) r.get("member_role"));
        }
        return out;
    }

    /**
     * Whether the user may view, add, process or manage a queue. A queue without members follows the roles alone; one
     * with members admits only them (owners everything, participants view and add, consumers view and process), except
     * people with queues.all.
     */
    boolean queueAllows(User u, String qid, String need) {
        if (cr.can(u, "queues.all")) return true;
        if (cr.count("SELECT COUNT(*) AS n FROM queue_members WHERE queue_id = ?", qid) == 0) return true;
        List<String> mine = memberRoles(u, qid);
        if (mine.contains("owner")) return true;
        return switch (need) {
            case "view" -> !mine.isEmpty();
            case "add" -> mine.contains("participant");
            case "process" -> mine.contains("consumer");
            case "delete" -> mine.contains("remover");
            default -> false;
        };
    }

    /** Run review Q11: what the person may do in a queue, so the page shows only those actions. */
    public List<String> queueRights(User u, String qid) {
        List<String> out = new ArrayList<>();
        for (String need : List.of("view", "add", "process", "delete", "manage")) if (queueAllows(u, qid, need)) out.add(need);
        return out;
    }

    public void requireQueue(User u, String qid, String need, String what) {
        if (db.one("SELECT id FROM queues WHERE id = ?", qid) == null) throw notFound("Queue");
        if (!queueAllows(u, qid, need)) throw new OoaException("CR.FORBIDDEN", "You do not have permission to " + what,
                "Ask an owner of the queue to add you as " + (need.equals("add") ? "a participant" : need.equals("process") ? "a consumer" : need.equals("delete") ? "a member who deletes items" : "an owner") + ".");
    }

    /** One queue with its counts, model and members. */
    public Map<String, Object> queue(User by, String qid) {
        cr.require(by, "queues.view", "view work queues");
        requireQueue(by, qid, "view", "view this work queue");
        Map<String, Object> m = new LinkedHashMap<>(db.one("SELECT * FROM queues WHERE id = ?", qid));
        m.put("counts", counts(qid));
        m.put("model", m.get("model_id") == null ? null : Map.of("id", m.get("model_id"), "fields", modelFields((String) m.get("model_id"))));
        m.put("members", db.query("SELECT principal, member_role, updated, updated_by FROM queue_members WHERE queue_id = ? ORDER BY member_role, principal", qid));
        m.put("my_roles", memberRoles(by, qid));
        m.put("rights", queueRights(by, qid));   // run review Q11
        m.put("exception_reasons", reasons(m.get("exception_reasons")));   // run review Q13
        m.put("defer_reasons", reasons(m.get("defer_reasons")));
        return m;
    }

    /** Replaces the queue's members [{principal: user:x | role:y, role: owner | participant | consumer}]; the caller must stay an owner. */
    public void setQueueMembers(User by, String qid, List<Object> members, String ip) {
        cr.require(by, "queues.manage", "manage work queues");
        requireQueue(by, qid, "manage", "change this queue's members");
        List<String[]> clean = new ArrayList<>();
        for (Object o : members == null ? List.of() : members) {
            if (!(o instanceof Map<?, ?> mm)) throw new OoaException("CR.BAD_INPUT", "Each member is {principal, role}");
            String principal = String.valueOf(mm.get("principal")), role = String.valueOf(mm.get("role"));
            if (!MEMBER_ROLES.contains(role)) throw new OoaException("CR.BAD_INPUT", "Member roles are owner, participant, consumer and remover");
            cr.teams.checkPrincipal(principal);
            clean.add(new String[]{principal, role});
        }
        boolean hasOwner = clean.stream().anyMatch(c -> c[1].equals("owner"));
        if (!clean.isEmpty() && !hasOwner) throw new OoaException("CR.BAD_INPUT", "A queue with members needs at least one owner");
        List<String> mine = cr.teams.principalsOf(by.username(), by.role());
        if (!clean.isEmpty() && !cr.can(by, "queues.all") && clean.stream().noneMatch(c -> c[1].equals("owner") && mine.contains(c[0])))
            throw new OoaException("CR.BAD_INPUT", "Keep yourself (or your role) as an owner, or you could not change the queue any more");
        db.tx(() -> {
            db.update("DELETE FROM queue_members WHERE queue_id = ?", qid);
            for (String[] c : clean) if (db.one("SELECT queue_id FROM queue_members WHERE queue_id = ? AND principal = ? AND member_role = ?", qid, c[0], c[1]) == null)
                db.update("INSERT INTO queue_members (queue_id, principal, member_role, updated, updated_by) VALUES (?,?,?,?,?)", qid, c[0], c[1], now(), by.username());
            return null;
        });
        cr.audit.record(by.username(), "queue.members", "queue", qid, Map.of("members", clean.stream().map(c -> c[0] + "=" + c[1]).toList()), "ok", ip);
    }

    public Map<String, Object> item(User by, String qid, String itemId) {
        cr.require(by, "queues.view", "view work queues");
        requireQueue(by, qid, "view", "view this work queue");
        Map<String, Object> i = db.one("SELECT * FROM queue_items WHERE id = ? AND queue_id = ?", itemId, qid);
        if (i == null) throw notFound("Work item");
        Map<String, Object> m = queueTools.view(i);
        m.put("data", JsonLite.parse((String) m.get("data")));
        if (i.get("device_id") != null && db.one("SELECT name FROM devices WHERE id = ?", i.get("device_id")) instanceof Map<String, Object> dev) m.put("device_name", dev.get("name"));
        if (i.get("result") != null) m.put("result", JsonLite.parse((String) i.get("result")));
        if (i.get("error") != null) m.put("error", JsonLite.parse((String) i.get("error")));
        return m;
    }

    /** Changes an item's data, reference or priority while it is not being worked on. */
    @SuppressWarnings("unchecked")
    public void updateItem(User by, String qid, String itemId, Map<String, Object> changes, String ip) {
        cr.require(by, "queues.work", "change work items");
        requireQueue(by, qid, "add", "change work items in this queue");
        Map<String, Object> i = db.one("SELECT i.status, i.unique_ref, q.model_id FROM queue_items i JOIN queues q ON q.id = i.queue_id WHERE i.id = ? AND i.queue_id = ?", itemId, qid);
        if (i == null) throw notFound("Work item");
        if ("in_progress".equals(i.get("status"))) throw new OoaException("CR.CONFLICT", "The item is being worked on", "Change it after its run ends.");
        Integer priority = priorityOf(changes.get("priority"));   // checked before anything is written
        if (changes.get("data") instanceof Map<?, ?> d) {
            Map<String, Object> data = new LinkedHashMap<>((Map<String, Object>) d);
            List<Map<String, Object>> fields = modelFields((String) i.get("model_id"));
            if (fields != null) data = checkItem(fields, data, "The item");
            String json = JsonLite.write(data);
            cr.vault.sealing(() -> db.update("UPDATE queue_items SET data = ?, updated = ? WHERE id = ?", queueTools.seal(queueTools.encrypted(qid), itemId, json), now(), itemId));
        }
        // a reference added as unique stays unique when it is changed (G31)
        if (changes.containsKey("reference") && i.get("unique_ref") != null) {
            String ref = changes.get("reference") == null ? null : String.valueOf(changes.get("reference"));
            if (ref != null && db.one("SELECT id FROM queue_items WHERE queue_id = ? AND reference = ? AND id <> ? LIMIT 1", qid, ref, itemId) != null)
                throw new OoaException("CR.DUPLICATE_REFERENCE", "The queue already has an item with reference '" + ref + "'", "Use a new reference, or update the item that has it.");
            db.update("UPDATE queue_items SET unique_ref = ? WHERE id = ?", ref, itemId);
        }
        if (changes.containsKey("reference")) db.update("UPDATE queue_items SET reference = ?, updated = ? WHERE id = ?", changes.get("reference") == null ? null : String.valueOf(changes.get("reference")), now(), itemId);
        if (priority != null) db.update("UPDATE queue_items SET priority = ?, updated = ? WHERE id = ?", priority, now(), itemId);
        db.update("UPDATE queue_items SET updated_by = ? WHERE id = ?", by.username(), itemId);
        itemEvent(itemId, qid, by.username(), "changed", String.join(", ", changes.keySet()));   // run review Q9: names only, never values
        cr.audit.record(by.username(), "queue.item_update", "work_item", itemId, Map.of("queue", qid, "fields", new ArrayList<>(changes.keySet())), "ok", ip);
    }

    /**
     * A priority as the column keeps it: a whole number that fits INT, or null when none was given. Anything else is
     * refused, where a decimal or a too-large number used to be cut quietly.
     */
    static Integer priorityOf(Object v) {
        if (v == null) return null;
        try {
            java.math.BigDecimal d = v instanceof java.math.BigDecimal b ? b : new java.math.BigDecimal(String.valueOf(v).trim());
            return d.stripTrailingZeros().intValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            throw new OoaException("CR.BAD_INPUT", "The priority must be a whole number from " + Integer.MIN_VALUE + " to " + Integer.MAX_VALUE + ", not '" + v + "'",
                    "Give a whole number, such as 0, 5 or 10.");
        }
    }

    /** The most items one bulk change takes (P11, 5 Dec 2026). The older bulk actions keep no limit, so API callers do not break. */
    public static final int MAX_CHANGE_ITEMS = 1000;

    /** Keys that are not data: they name the reference, priority, tags and duplicate rule when items are added. */
    static final Set<String> ITEM_KEYS = Set.of("_reference", "_priority", "_tags", "_if_exists", "_deadline");

    /**
     * Changes the priority and some data fields of several items at once (Phase 3.11), as updateItem does for one:
     * items being worked on are skipped and counted; set is merged into each item's data (a null value clears the
     * field), checked against the queue's model and stored sealed again. All or nothing: when one item fails the
     * model check nothing changes, and the error names that item. The reference is not changed in bulk, as it may have
     * to be unique. One audit record keeps the count, the priorities before (a count per value) and after, and only
     * the names of the changed fields, never their values. Returns {changed, skipped}.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> changeItems(User by, String qid, List<Object> ids, Object priorityValue, Object setValue, String ip) {
        cr.require(by, "queues.work", "change work items");
        requireQueue(by, qid, "add", "change work items in this queue");
        if (ids == null || ids.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Choose at least one item");
        List<String> wanted = ids.stream().map(String::valueOf).distinct().toList();
        if (wanted.size() > MAX_CHANGE_ITEMS) throw new OoaException("CR.TOO_LARGE", "Change at most " + MAX_CHANGE_ITEMS + " items at a time",
                "Change the items in parts of at most " + MAX_CHANGE_ITEMS + ".");
        Integer priority = priorityOf(priorityValue);
        if (setValue != null && !(setValue instanceof Map<?, ?>)) throw new OoaException("CR.BAD_INPUT", "set is an object of field names and values");
        Map<String, Object> set = new LinkedHashMap<>();
        if (setValue instanceof Map<?, ?> sm) for (var e : sm.entrySet()) {
            String k = String.valueOf(e.getKey());
            if (k.isBlank() || k.length() > 200) throw new OoaException("CR.BAD_INPUT", "Field names have 1 to 200 characters");
            if (ITEM_KEYS.contains(k)) throw new OoaException("CR.BAD_INPUT", "'" + k + "' is not a data field",
                    "The reference is changed one item at a time; use priority for the priority and Tags for tags.");
            set.put(k, e.getValue());
        }
        if (set.size() > 100) throw new OoaException("CR.TOO_LARGE", "Change at most 100 fields at a time", "Change fewer fields at once.");
        if (priority == null && set.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Give a priority or at least one data field to change");
        Map<String, Object> queue = db.one("SELECT model_id FROM queues WHERE id = ?", qid);
        List<Map<String, Object>> fields = modelFields((String) queue.get("model_id"));
        boolean encrypt = queueTools.encrypted(qid);
        Map<String, Integer> priorityWas = new TreeMap<>(Comparator.comparingInt(Integer::parseInt));   // the priorities before, lowest first
        int[] n = new int[2];   // changed, skipped
        try (Vault.Held held = cr.vault.hold()) {   // manage review V3: no key rotation between encrypt and store
            db.tx(() -> {
                List<Object> params = new ArrayList<>(List.of(qid));
                params.addAll(wanted);
                String where = "queue_id = ? AND id IN (" + String.join(",", Collections.nCopies(wanted.size(), "?")) + ") ORDER BY created";   // placeholders only
                // the data is read only when data fields change; a priority change does not need it
                List<Map<String, Object>> rows = set.isEmpty()
                        ? db.query("SELECT id, reference, status, priority FROM queue_items WHERE " + where, params.toArray())
                        : db.query("SELECT id, reference, status, priority, data FROM queue_items WHERE " + where, params.toArray());
                for (Map<String, Object> i : rows) {
                    String iid = (String) i.get("id");
                    if ("in_progress".equals(i.get("status"))) { n[1]++; continue; }
                    String sealed = null;
                    if (!set.isEmpty()) {
                        Object parsed = JsonLite.parse(queueTools.open(iid, i.get("data")));
                        Map<String, Object> data = parsed instanceof Map<?, ?> pm ? new LinkedHashMap<>((Map<String, Object>) pm) : new LinkedHashMap<>();
                        for (var e : set.entrySet()) { if (e.getValue() == null) data.remove(e.getKey()); else data.put(e.getKey(), e.getValue()); }
                        if (fields != null) data = checkItem(fields, data, "Item " + (i.get("reference") == null ? iid : i.get("reference")));
                        sealed = queueTools.seal(encrypt, iid, JsonLite.write(data));
                    }
                    // the status is checked again here: a runner may have taken the item since it was read
                    int done = sealed == null
                            ? db.update("UPDATE queue_items SET priority = ?, updated = ? WHERE id = ? AND status <> 'in_progress'", priority, now(), iid)
                            : priority == null
                            ? db.update("UPDATE queue_items SET data = ?, updated = ? WHERE id = ? AND status <> 'in_progress'", sealed, now(), iid)
                            : db.update("UPDATE queue_items SET data = ?, priority = ?, updated = ? WHERE id = ? AND status <> 'in_progress'", sealed, priority, now(), iid);
                    if (done == 0) { n[1]++; continue; }
                    n[0]++;
                    db.update("UPDATE queue_items SET updated_by = ? WHERE id = ?", by.username(), iid);
                    itemEvent(iid, qid, by.username(), "changed", (priority != null ? "priority " + priority : "") + (set.isEmpty() ? "" : (priority != null ? "; " : "") + String.join(", ", set.keySet())));
                    if (priority != null) priorityWas.merge(String.valueOf(((Number) i.get("priority")).intValue()), 1, Integer::sum);
                }
                return null;
            });
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("count", n[0]);
        if (n[1] > 0) detail.put("skipped", n[1]);
        if (priority != null) { Map<String, Object> wasNow = new LinkedHashMap<>(); wasNow.put("was", priorityWas); wasNow.put("now", priority); detail.put("priority", wasNow); }
        if (!set.isEmpty()) detail.put("fields", new ArrayList<>(set.keySet()));   // names only: values can be secret
        cr.audit.record(by.username(), "queue.items_change", "queue", qid, detail, "ok", ip);
        return Map.of("changed", n[0], "skipped", n[1]);
    }

    /** Deletes items that are not being worked on; returns how many went. */
    public int deleteItems(User by, String qid, List<Object> ids, String ip) {
        cr.require(by, "queues.work", "delete work items");
        requireQueue(by, qid, "delete", "delete work items in this queue");   // run review Q11
        int n = 0;
        for (Object o : ids == null ? List.of() : ids) n += db.update("DELETE FROM queue_items WHERE id = ? AND queue_id = ? AND status <> 'in_progress'", String.valueOf(o), qid);
        cr.audit.record(by.username(), "queue.items_delete", "queue", qid, Map.of("count", n), "ok", ip);
        return n;
    }

    /** Adds items from CSV text: the first row names the fields (reference and priority are kept apart), each other row is an item. */
    public Map<String, Object> importCsv(User by, String qid, String csv, String ip) {
        return importRows(by, qid, Csv.parse(csv == null ? "" : csv), "CSV", ip);
    }

    /**
     * Adds items from an Excel workbook (.xlsx, sent as Base64): a sheet by name (or the first one), its first row
     * naming the fields like a CSV file. Cells are read as shown in Excel (dates as yyyy-mm-dd), then checked against
     * the queue's work item model.
     */
    public Map<String, Object> importXlsx(User by, String qid, String base64, String sheet, String ip) {
        byte[] bytes;
        try { bytes = Base64.getDecoder().decode(base64 == null ? "" : base64.replaceFirst("^data:[^,]*,", "")); }
        catch (IllegalArgumentException e) { throw new OoaException("CR.BAD_INPUT", "The workbook is not valid Base64"); }
        List<List<String>> rows = new ArrayList<>();
        try (org.apache.poi.xssf.usermodel.XSSFWorkbook wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(bytes))) {
            org.apache.poi.ss.usermodel.Sheet sh = sheet == null || sheet.isBlank() ? wb.getSheetAt(0) : wb.getSheet(sheet);
            if (sh == null) throw new OoaException("CR.BAD_INPUT", "The workbook has no sheet '" + sheet + "'");
            org.apache.poi.ss.usermodel.DataFormatter fmt = new org.apache.poi.ss.usermodel.DataFormatter();
            org.apache.poi.ss.usermodel.FormulaEvaluator ev = wb.getCreationHelper().createFormulaEvaluator();
            int width = 0;
            for (org.apache.poi.ss.usermodel.Row r : sh) {
                if (rows.size() > 10_001) break;
                List<String> cells = new ArrayList<>();
                int last = Math.max(r.getLastCellNum(), rows.isEmpty() ? 0 : width);
                for (int c = 0; c < last; c++) {
                    org.apache.poi.ss.usermodel.Cell cell = r.getCell(c);
                    if (cell == null) { cells.add(""); continue; }
                    org.apache.poi.ss.usermodel.CellType type = cell.getCellType() == org.apache.poi.ss.usermodel.CellType.FORMULA ? ev.evaluateFormulaCell(cell) : cell.getCellType();
                    if (type == org.apache.poi.ss.usermodel.CellType.NUMERIC && org.apache.poi.ss.usermodel.DateUtil.isCellDateFormatted(cell))
                        cells.add(cell.getLocalDateTimeCellValue().toLocalDate().toString());
                    else if (type == org.apache.poi.ss.usermodel.CellType.NUMERIC) {
                        double d = cell.getNumericCellValue();
                        cells.add(d == Math.rint(d) && Math.abs(d) < 1e15 ? String.valueOf((long) d) : java.math.BigDecimal.valueOf(d).toPlainString());
                    } else cells.add(fmt.formatCellValue(cell, ev));
                }
                if (rows.isEmpty()) width = cells.size();
                rows.add(cells);
            }
        } catch (java.io.IOException | org.apache.poi.EmptyFileException | org.apache.poi.openxml4j.exceptions.NotOfficeXmlFileException e) {
            throw new OoaException("CR.BAD_INPUT", "This is not an Excel workbook (.xlsx): " + e.getMessage());
        }
        return importRows(by, qid, rows, "workbook", ip);
    }

    Map<String, Object> importRows(User by, String qid, List<List<String>> rows, String what, String ip) {
        if (rows.size() < 2) throw new OoaException("CR.BAD_INPUT", "The " + what + " needs a header row and at least one item");
        List<String> head = rows.get(0).stream().map(String::trim).toList();
        List<Object> items = new ArrayList<>();
        for (int r = 1; r < rows.size(); r++) {
            List<String> row = rows.get(r);
            if (row.size() == 1 && row.get(0).isBlank()) continue;
            Map<String, Object> item = new LinkedHashMap<>();
            for (int c = 0; c < head.size(); c++) {
                String v = c < row.size() ? row.get(c) : "";
                String h = head.get(c);
                if (h.equalsIgnoreCase("reference") || h.equals("_reference")) { if (!v.isEmpty()) item.put("_reference", v); }
                else if (h.equalsIgnoreCase("priority") || h.equals("_priority")) { if (!v.isBlank()) try { item.put("_priority", Integer.parseInt(v.trim())); } catch (NumberFormatException e) { throw new OoaException("CR.BAD_ITEM", "Row " + (r + 1) + ": priority must be a whole number", "Give the priority as a whole number."); } }
                else if (!h.isEmpty()) item.put(h, v);
            }
            items.add(item);
        }
        return addItems(by, qid, items, ip);
    }

    /** The queue's items as CSV: reference, priority, status, attempts, dates, then the data fields. */
    @SuppressWarnings("unchecked")
    public String exportCsv(User by, String qid, String status) { return (String) exportCsv(by, qid, status, null, null, null).get("csv"); }

    /** The most items one CSV export holds; a longer list is cut and the export says so. */
    static final int EXPORT_MAX = 100_000;

    /**
     * Run review Q6: the items the list shows (status, search and tag filters alike), with their run, runner, tags,
     * exception, error and the queue they came from; {csv, rows, cut}. Exporting an encrypted queue's data is audited.
     */
    public Map<String, Object> exportCsv(User by, String qid, String status, String q, String tag, String ip) {
        cr.require(by, "queues.view", "view work queues");
        requireQueue(by, qid, "view", "view this work queue");
        List<Object> p = new ArrayList<>(List.of(qid));
        String where = " WHERE queue_id = ?";
        if (status != null && !status.isBlank()) { where += " AND status = ?"; p.add(status); }
        if (q != null && !q.isBlank()) { where += " AND (LOWER(COALESCE(reference, '')) LIKE ? ESCAPE '!' OR LOWER(data) LIKE ? ESCAPE '!')"; String like = likeAny(q); p.add(like); p.add(like); }
        where += QueueTools.tagFilter("tags", QueueTools.tags(tag), p);
        List<Map<String, Object>> rows = db.query("SELECT * FROM queue_items" +
                where + " ORDER BY created, id LIMIT " + (EXPORT_MAX + 1), p.toArray());
        boolean cut = rows.size() > EXPORT_MAX;
        if (cut) rows = rows.subList(0, EXPORT_MAX);
        List<String> fields = new ArrayList<>();
        List<Map<String, Object>> model = modelFields((String) db.one("SELECT model_id FROM queues WHERE id = ?", qid).get("model_id"));
        if (model != null) for (Map<String, Object> f : model) fields.add(String.valueOf(f.get("name")));
        List<Map<String, Object>> datas = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> d = (Map<String, Object>) JsonLite.parse(queueTools.open((String) r.get("id"), r.get("data")));
            datas.add(d);
            if (model == null) for (String k : d.keySet()) if (!fields.contains(k)) fields.add(k);
        }
        StringBuilder sb = new StringBuilder();
        List<String> cols = List.of("id", "reference", "priority", "status", "attempts", "created", "finished", "defer_until", "run_id", "device_id", "tags", "error_kind", "error", "moved_from", "reason");
        List<String> head = new ArrayList<>(cols);
        // a data field named like a column is written as data.<name>, so no two columns share a heading
        for (String f : fields) head.add(cols.contains(f) ? "data." + f : f);
        sb.append(Csv.row(head));
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> r = rows.get(i);
            List<String> cells = new ArrayList<>();
            for (String h : cols) {
                Object v = h.equals("tags") ? String.join(", ", QueueTools.tagList(r.get("tags"))) : r.get(h);
                cells.add(v == null ? "" : String.valueOf(v));
            }
            for (String f : fields) { Object v = datas.get(i).get(f); cells.add(v == null ? "" : v instanceof Map || v instanceof List ? JsonLite.write(v) : String.valueOf(v)); }
            sb.append(Csv.row(cells));
        }
        if (ip != null && queueTools.encrypted(qid))
            cr.audit.record(by.username(), "queue.items_export", "queue", qid, Map.of("rows", rows.size(), "encrypted", true), "ok", ip);
        return Map.of("csv", sb.toString(), "rows", rows.size(), "cut", cut);
    }

    /**
     * A queue's definition as a file: its settings, work item model and members, and optionally its waiting items
     * (new, retry and deferred, which become new). The runner pool is named, not linked, since pools differ between
     * One CommandCenter installations.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> exportQueue(User by, String qid, boolean withItems) {
        Map<String, Object> q = queue(by, qid);
        Map<String, Object> def = new LinkedHashMap<>();
        def.put("format", "ooa.queue"); def.put("format_version", 1); def.put("exported_at", now().toString()); def.put("exported_by", by.username());
        Map<String, Object> settings = new LinkedHashMap<>();
        for (String k : List.of("name", "description", "bot_path", "sla_minutes", "max_attempts", "retry_delay_seconds", "retry_doubling", "retry_max_delay_seconds", "sla_pause_deferred", "max_runners", "share_weight", "window_from", "window_to", "time_zone", "deadline_minutes", "exception_reasons", "defer_reasons")) settings.put(k, q.get(k));
        // the dead-letter queue by its name (ids differ between Command Centers)
        Map<String, Object> dead = q.get("dead_letter_queue") == null ? null : db.one("SELECT name FROM queues WHERE id = ?", q.get("dead_letter_queue"));
        settings.put("dead_letter_queue_name", dead == null ? null : dead.get("name"));
        if (Boolean.TRUE.equals(q.get("encrypt_data"))) settings.put("encrypt_data", true);
        Map<String, Object> pool = q.get("pool_id") == null ? null : db.one("SELECT name FROM device_pools WHERE id = ?", q.get("pool_id"));
        settings.put("pool_name", pool == null ? null : pool.get("name"));
        def.put("queue", settings);
        if (q.get("model_id") != null) {
            Map<String, Object> m = db.one("SELECT name, description, fields FROM work_item_models WHERE id = ?", q.get("model_id"));
            def.put("model", Map.of("name", m.get("name"), "description", m.get("description") == null ? "" : m.get("description"), "fields", JsonLite.parse((String) m.get("fields"))));
        }
        List<Object> members = new ArrayList<>();
        for (Object o : (List<Object>) q.get("members")) { Map<String, Object> mm = (Map<String, Object>) o; members.add(Map.of("principal", mm.get("principal"), "role", mm.get("member_role"))); }
        def.put("members", members);
        if (withItems) {
            List<Object> items = new ArrayList<>();
            for (Map<String, Object> i : db.query("SELECT id, reference, priority, data, tags FROM queue_items WHERE queue_id = ? AND status IN ('new', 'retry', 'deferred') ORDER BY created LIMIT 10000", qid)) {
                Map<String, Object> it = new LinkedHashMap<>((Map<String, Object>) JsonLite.parse(queueTools.open((String) i.get("id"), i.get("data"))));
                if (i.get("tags") != null) it.put("_tags", QueueTools.tagList(i.get("tags")));
                if (i.get("reference") != null) it.put("_reference", i.get("reference"));
                if (i.get("priority") instanceof Number n && n.intValue() != 0) it.put("_priority", n.intValue());
                items.add(it);
            }
            def.put("items", items);
        }
        cr.audit.record(by.username(), "queue.export", "queue", qid, Map.of("items", withItems), "ok", null);
        return def;
    }

    /**
     * Makes a queue from an exported definition (optionally under another name). Its work item model is reused when one
     * with the same name and fields exists, else made. The agent and runner pool are linked when they exist here; members
     * whose users, roles or teams do not exist here are left out and reported.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> importQueue(User by, Map<String, Object> def, String newName, String ip) {
        cr.require(by, "queues.manage", "manage work queues");
        if (def == null || !"ooa.queue".equals(def.get("format")) || !(def.get("queue") instanceof Map<?, ?> qm)) throw new OoaException("CR.BAD_INPUT", "This is not a queue definition");
        Map<String, Object> q = new LinkedHashMap<>((Map<String, Object>) qm);
        String name = newName != null && !newName.isBlank() ? newName.trim() : String.valueOf(q.get("name"));
        if (db.one("SELECT id FROM queues WHERE name = ?", name) != null) throw new OoaException("CR.CONFLICT", "There is already a queue called " + name, "Import it under another name.");
        List<String> notes = new ArrayList<>();
        String modelId = null;
        if (def.get("model") instanceof Map<?, ?> mm) {
            Map<String, Object> model = (Map<String, Object>) mm;
            String fieldsJson = JsonLite.write(model.get("fields"));
            Map<String, Object> same = db.one("SELECT id, fields FROM work_item_models WHERE name = ?", model.get("name"));
            if (same != null && JsonLite.write(JsonLite.parse((String) same.get("fields"))).equals(fieldsJson)) modelId = (String) same.get("id");
            else {
                String mName = String.valueOf(model.get("name"));
                for (int k = 2; db.one("SELECT id FROM work_item_models WHERE name = ?", mName) != null; k++) mName = model.get("name") + " (" + k + ")";
                modelId = (String) saveWorkItemModel(by, null, Map.of("name", mName, "description", String.valueOf(model.getOrDefault("description", "")), "fields", model.get("fields")), ip).get("id");
                if (!mName.equals(model.get("name"))) notes.add("The work item model was made as " + mName);
            }
        }
        String bot = q.get("bot_path") instanceof String b && db.one("SELECT path FROM bots WHERE path = ? AND deleted_at IS NULL AND production_version IS NOT NULL", b) != null ? b : null;
        if (q.get("bot_path") != null && bot == null) notes.add("The agent " + q.get("bot_path") + " is not here (or has no live version); choose one in the queue settings");
        Map<String, Object> pool = q.get("pool_name") == null ? null : db.one("SELECT id FROM device_pools WHERE name = ?", q.get("pool_name"));
        if (q.get("pool_name") != null && pool == null) notes.add("There is no runner pool called " + q.get("pool_name") + " here");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name); body.put("description", q.get("description")); body.put("bot_path", bot); body.put("pool_id", pool == null ? null : pool.get("id"));
        body.put("sla_minutes", q.get("sla_minutes")); body.put("max_attempts", q.get("max_attempts") instanceof Number n ? n : 1); body.put("model_id", modelId);
        if (Boolean.TRUE.equals(q.get("encrypt_data"))) body.put("encrypt_data", true);
        if (q.get("retry_delay_seconds") != null) { body.put("retry_delay_seconds", q.get("retry_delay_seconds")); body.put("retry_doubling", q.get("retry_doubling"));
            body.put("retry_max_delay_seconds", q.get("retry_max_delay_seconds")); }
        Map<String, Object> dead = q.get("dead_letter_queue_name") == null ? null : db.one("SELECT id FROM queues WHERE name = ?", q.get("dead_letter_queue_name"));
        if (dead != null) body.put("dead_letter_queue", dead.get("id"));
        else if (q.get("dead_letter_queue_name") != null) notes.add("There is no queue called " + q.get("dead_letter_queue_name") + " here for items that fail for good");
        String qid = (String) saveQueue(by, null, body, ip).get("id");
        List<Object> members = new ArrayList<>();
        for (Object o : def.get("members") instanceof List<?> l ? l : List.of()) {
            Map<String, Object> mm = (Map<String, Object>) o;
            try { cr.teams.checkPrincipal(String.valueOf(mm.get("principal"))); members.add(mm); }
            catch (OoaException e) { notes.add("Member " + mm.get("principal") + " is not here and was left out"); }
        }
        if (!members.isEmpty()) {
            List<String> mine = cr.teams.principalsOf(by.username(), by.role());
            boolean iOwn = members.stream().anyMatch(x -> "owner".equals(((Map<String, Object>) x).get("role")) && mine.contains(String.valueOf(((Map<String, Object>) x).get("principal"))));
            if (!iOwn && !cr.can(by, "queues.all")) { members.add(Map.of("principal", "user:" + by.username(), "role", "owner")); notes.add("You were added as an owner"); }
            setQueueMembers(by, qid, members, ip);
        }
        int items = 0;
        if (def.get("items") instanceof List<?> il && !il.isEmpty()) items = ((Number) addItems(by, qid, new ArrayList<>((List<Object>) il), ip).get("added")).intValue();
        cr.audit.record(by.username(), "queue.import", "queue", qid, Map.of("name", name, "items", items), "ok", ip);
        return Map.of("id", qid, "name", name, "items", items, "notes", notes);
    }

    // ----- toolkit versions -----

    /**
     * Which agents use a toolkit, at which required version range, and the version each resolves to. Manage review: only
     * agents in folders the caller may see are listed, with a count of the others (K3); a range is met when any installed
     * version meets it, not only the default (K7); the uses come from the kept usage table (K8).
     */
    public Map<String, Object> toolkitVersions(User by, String pid) {
        cr.require(by, "repo.view", "view toolkits");
        if (registry.allManifests().stream().noneMatch(m -> pid.equals(m.get("id")))) throw notFound("Toolkit " + pid);
        String installed = registry.defaultVersion(pid);
        List<String> versions = registry.versions(pid);
        com.oneofficeautomation.controlroom.repository.ToolkitUsage usage = new com.oneofficeautomation.controlroom.repository.ToolkitUsage(cr);
        List<com.oneofficeautomation.controlroom.repository.ToolkitUsage.Use> uses = usage.of(pid);
        Set<String> all = new TreeSet<>();
        for (var u : uses) all.add(u.path());
        Set<String> visible = usage.visible(by, all);
        Map<String, Map<String, Object>> rows = new TreeMap<>();
        Map<String, Integer> byRange = new TreeMap<>();
        for (var u : uses) {
            if (!visible.contains(u.path())) continue;
            if (u.kind().equals("production") && rows.containsKey(u.path())) {   // the live version is listed with the latest when it differs
                Map<String, Object> a = rows.get(u.path());
                if (!Objects.equals(a.get("required"), u.range())) a.put("live_required", u.range());
                a.put("live_version", u.version());
                continue;
            }
            Map<String, Object> a = new LinkedHashMap<>();
            String resolves;
            try { resolves = com.oneofficeautomation.sdk.PackageRegistry.resolveAmong(versions, installed, u.range()); } catch (OoaException e) { resolves = null; }
            a.put("path", u.path()); a.put("version", u.version()); a.put("required", u.range());
            a.put("satisfied", resolves != null);
            a.put("resolves_to", resolves);
            a.put("default_fits", u.range() == null || installed == null || com.oneofficeautomation.sdk.PackageRegistry.satisfies(installed, u.range()));
            rows.put(u.path(), a);
            byRange.merge(u.range() == null ? "(any)" : u.range(), 1, Integer::sum);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("toolkit", pid); out.put("installed", installed == null ? "" : installed); out.put("versions", versions);
        out.put("agents", new ArrayList<>(rows.values())); out.put("by_range", byRange); out.put("hidden", all.size() - visible.size());
        return out;
    }

    /**
     * Sets the version range of a toolkit that agents require (for example ^2.0.0 after an upgrade) by checking in a new
     * version of each agent that uses it (latest version, not made live). Agents checked out by others or that fail
     * validation are reported and left as they are.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> updateToolkitRange(User by, String pid, String range, List<Object> only, String ip) {
        cr.require(by, "repo.checkin", "update agents");
        Map<String, Object> v = toolkitVersions(by, pid);
        if (range == null || range.isBlank()) throw new OoaException("CR.BAD_INPUT", "Give the version range, e.g. ^2.0.0");
        try { com.oneofficeautomation.sdk.PackageRegistry.satisfies("0.0.0", range); }
        catch (OoaException e) { throw new OoaException("CR.BAD_INPUT", "'" + range + "' is not a version range", "Write a version with three numbers, such as 2.1.0, or with ^, ~ or >= before it, such as ^2.0.0."); }
        @SuppressWarnings("unchecked") List<String> have = (List<String>) v.get("versions");
        if (have.stream().noneMatch(x -> com.oneofficeautomation.sdk.PackageRegistry.satisfies(x, range)))
            throw new OoaException("CR.BAD_INPUT", "No installed version (" + String.join(", ", have) + ") satisfies " + range, "Agents would not run; choose a range an installed version satisfies.");
        Set<String> filter = only == null ? null : new HashSet<>(csv(only));
        List<Object> results = new ArrayList<>();
        for (Object o : (List<Object>) v.get("agents")) {
            Map<String, Object> a = (Map<String, Object>) o;
            String path = (String) a.get("path");
            if (filter != null && !filter.contains(path)) continue;
            Map<String, Object> r = new LinkedHashMap<>(Map.of("path", path));
            if (range.equals(a.get("required"))) { r.put("status", "unchanged"); results.add(r); continue; }
            try {
                Map<String, Object> flow = new LinkedHashMap<>((Map<String, Object>) cr.content(path, "latest").get("flow"));
                Map<String, Object> req = new LinkedHashMap<>(flow.get("requires") instanceof Map<?, ?> rq ? (Map<String, Object>) rq : Map.of());
                Map<String, Object> pk = new LinkedHashMap<>(req.get("packages") instanceof Map<?, ?> p ? (Map<String, Object>) p : Map.of());
                pk.put(pid, range); req.put("packages", pk); flow.put("requires", req);
                Map<String, Object> s = cr.storeVersion(by, path, flow, "Toolkit " + pid + " required as " + range, false, false, ip);
                r.put("status", "updated"); r.put("version", s.get("version"));
            } catch (OoaException e) { r.put("status", "failed"); r.put("error", e.toMap()); }
            results.add(r);
        }
        cr.audit.record(by.username(), "toolkit.update_agents", "toolkit", pid, Map.of("range", range, "agents", results.size()), "ok", ip);
        return Map.of("toolkit", pid, "range", range, "results", results);
    }

    // ----- run history retention -----

    private volatile Instant lastPurge = Instant.EPOCH;

    /** Called by the server clock: applies the retention settings at most once an hour. */
    void purgeIfDue() {
        if (Duration.between(lastPurge, now()).toMinutes() < 60) return;
        lastPurge = now();
        int runDays = ((Number) setting("run_retention_days")).intValue(), logDays = ((Number) setting("run_log_retention_days")).intValue();
        if (runDays > 0 || logDays > 0) purge(runDays, logDays, "system", null);
        // AI call records and finished work-queue items (D2)
        int aiDays = intSetting("ai_call_retention_days"), itemDays = intSetting("work_item_retention_days");
        if (aiDays > 0) {
            java.nio.file.Path dir = cr.dataDir.resolve("ai-content");
            if (java.nio.file.Files.isDirectory(dir))
                for (Map<String, Object> old : db.query("SELECT id FROM ai_calls WHERE ts < ?", now().minus(Duration.ofDays(aiDays))))
                    try { java.nio.file.Files.deleteIfExists(dir.resolve(old.get("id") + ".json")); } catch (java.io.IOException ignored) { }
        }
        if (aiDays > 0) { int n = db.update("DELETE FROM ai_calls WHERE ts < ?", now().minus(Duration.ofDays(aiDays))); if (n > 0) cr.audit.record("system", "ai.calls_purged", "ai", null, Map.of("removed", n, "days", aiDays), "ok", null); }
        if (itemDays > 0) { int n = db.update("DELETE FROM queue_items WHERE status IN ('success', 'failed') AND finished < ?", now().minus(Duration.ofDays(itemDays))); if (n > 0) cr.audit.record("system", "queue.items_purged", "queue", null, Map.of("removed", n, "days", itemDays), "ok", null); }
        int usageDays = intSetting("runner_usage_retention_days");
        if (usageDays > 0) db.update("DELETE FROM runner_samples WHERE ts < ?", now().minus(Duration.ofDays(usageDays)));
        int triggerDays = intSetting("trigger_history_retention_days");
        if (triggerDays > 0) db.update("DELETE FROM trigger_firings WHERE fired < ?", now().minus(Duration.ofDays(triggerDays)));
        db.update("DELETE FROM trigger_pending WHERE status = 'dead' AND created < ?", now().minus(Duration.ofDays(intSetting("trigger_pending_retention_days"))));
        int auditDays = intSetting("audit_retention_days");
        if (auditDays > 0) cr.audit.purgeOlderThan(auditDays);
        // Phase 4.13: feedback on AI answers (with its masked snapshots)
        int feedbackDays = intSetting("ai_feedback_retention_days");
        if (feedbackDays > 0) { int n = db.update("DELETE FROM ai_feedback WHERE ts < ?", now().minus(Duration.ofDays(feedbackDays))); if (n > 0) cr.audit.record("system", "ai.feedback_purged", "ai", null, Map.of("removed", n, "days", feedbackDays), "ok", null); }
    }

    /**
     * Removes the step logs of runs that finished more than logDays ago, and whole runs (with their logs) that finished
     * more than runDays ago; 0 keeps them. Queued and running runs are never touched; work items keep their results.
     */
    public Map<String, Object> purge(int runDays, int logDays, String by, String ip) {
        long events = 0, runs = 0;
        if (logDays > 0) events += db.update("DELETE FROM run_events WHERE run_id IN (SELECT id FROM runs WHERE finished < ? AND status IN ('success', 'failed', 'stopped'))", now().minus(Duration.ofDays(logDays)));
        if (runDays > 0) {
            Instant cut = now().minus(Duration.ofDays(runDays));
            events += db.update("DELETE FROM run_events WHERE run_id IN (SELECT id FROM runs WHERE finished < ? AND status IN ('success', 'failed', 'stopped'))", cut);
            runs = db.update("DELETE FROM runs WHERE finished < ? AND status IN ('success', 'failed', 'stopped')", cut);
            // ended waits of long-running agents (G36) go with them; a suspended run's wait is never removed
            db.update("DELETE FROM run_waits WHERE status <> 'waiting' AND finished < ?", cut);
        }
        cr.audit.record(by, "runs.purge", "runs", null, Map.of("run_days", runDays, "log_days", logDays, "runs", runs, "log_lines", events), "ok", ip);
        return Map.of("runs_removed", runs, "log_lines_removed", events);
    }

    public Map<String, Object> purgeNow(User by, Map<String, Object> b, String ip) {
        cr.require(by, "settings.manage", "remove run history");
        int runDays = b.get("run_days") instanceof Number n ? n.intValue() : 0, logDays = b.get("log_days") instanceof Number n2 ? n2.intValue() : 0;
        if (runDays <= 0 && logDays <= 0) throw new OoaException("CR.BAD_INPUT", "Give run_days and/or log_days (more than 0)");
        return purge(runDays, logDays, by.username(), ip);
    }

    /** What this One CommandCenter is and holds: the edition from the license (or the evaluation) and what it has in use. */
    public Map<String, Object> license(User by) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("product", "ONEOFFICEAUTOMATION One CommandCenter");
        Map<String, Object> lic = cr.licensing.status(by);
        String state = String.valueOf(lic.get("state"));
        boolean licensed = List.of("active", "expiring", "grace", "expired").contains(state);
        boolean cloud = state.equals("subscription");   // a cloud workspace: the seats come with the subscription, no license file
        m.put("edition", licensed ? lic.getOrDefault("edition", "Enterprise") + " (licensed to " + lic.getOrDefault("customer", "?") + ")"
            : cloud ? "Cloud subscription"
            : state.startsWith("evaluation") ? "Evaluation (" + Licensing.EVALUATION_DAYS + " days, until " + lic.get("evaluation_ends") + ")" : "Unlicensed (no license installed)");
        m.put("limits", licensed || cloud || state.startsWith("evaluation") ? "seats per license type; see Manage > Licenses" : "none until a license is installed");
        m.put("license", lic);
        m.put("users", cr.count("SELECT COUNT(*) AS n FROM users WHERE enabled = TRUE"));
        m.put("runners", cr.count("SELECT COUNT(*) AS n FROM devices WHERE enabled = TRUE"));
        m.put("agents", cr.count("SELECT COUNT(*) AS n FROM bots WHERE deleted_at IS NULL"));
        m.put("toolkits", registry.allManifests().size());
        m.put("toolkits_switched_off", cr.count("SELECT COUNT(*) AS n FROM toolkit_settings WHERE enabled = FALSE"));
        return m;
    }

    /** Small RFC 4180 CSV reader and writer (quotes, doubled quotes, line breaks inside quotes). */
    static final class Csv {
        static List<List<String>> parse(String text) {
            List<List<String>> rows = new ArrayList<>();
            List<String> row = new ArrayList<>();
            StringBuilder cell = new StringBuilder();
            boolean quoted = false;
            String t = text.startsWith("\uFEFF") ? text.substring(1) : text;
            for (int i = 0; i < t.length(); i++) {
                char c = t.charAt(i);
                if (quoted) {
                    if (c == '"' && i + 1 < t.length() && t.charAt(i + 1) == '"') { cell.append('"'); i++; }
                    else if (c == '"') quoted = false;
                    else cell.append(c);
                } else if (c == '"' && cell.isEmpty()) quoted = true;
                else if (c == ',') { row.add(cell.toString()); cell.setLength(0); }
                else if (c == '\n' || c == '\r') {
                    if (c == '\r' && i + 1 < t.length() && t.charAt(i + 1) == '\n') i++;
                    row.add(cell.toString()); cell.setLength(0);
                    rows.add(row); row = new ArrayList<>();
                } else cell.append(c);
            }
            if (!cell.isEmpty() || !row.isEmpty()) { row.add(cell.toString()); rows.add(row); }
            return rows;
        }

        static String row(List<String> cells) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < cells.size(); i++) {
                if (i > 0) sb.append(',');
                String v = cells.get(i);
                // a leading = + - @ (or a tab or carriage return) would be read as a formula by spreadsheet programs (run review X3)
                if (!v.isEmpty() && "=+-@\t\r".indexOf(v.charAt(0)) >= 0 && !v.matches("^-?\\d+(\\.\\d+)?$")) v = "'" + v;
                if (v.contains(",") || v.contains("\"") || v.contains("\n") || v.contains("\r")) v = "\"" + v.replace("\"", "\"\"") + "\"";
                sb.append(v);
            }
            return sb.append("\r\n").toString();
        }
    }

    /**
     * Gives each idle runner of a processing queue's pool the next item (priority, then age). The agent receives the item
     * as an input named work_item (and work_item_id) when it declares them. Called by the server clock.
     */
    /** How long a queue waits after its agent could not start (run review Q3). */
    static final Duration DISPATCH_HOLD = Duration.ofMinutes(2);

    /** A deadline given with an item (_deadline): an ISO time, or a date (the end of that day, UTC). */
    static Instant deadlineOf(Object v) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        String s = String.valueOf(v).trim();
        try { return s.length() == 10 ? ControlRoom.instant(s, true) : Instant.parse(s); }
        catch (RuntimeException e) { throw new OoaException("CR.BAD_INPUT", "_deadline is a time (2027-01-31T17:00:00Z) or a date (2027-01-31)"); }
    }

    public synchronized int dispatch() {
        int started = 0;
        // run review Q10: queues that may start items now (processing, not held, within their hours, under their runner limit),
        // in rounds: each round a queue starts at most its share (default 1), so queues waiting for the same runners take turns
        List<Map<String, Object>> open = new ArrayList<>();
        for (Map<String, Object> q : db.query("SELECT * FROM queues WHERE processing = TRUE")) {
            // run review Q3: a queue whose agent could not start waits a while before trying again
            if (q.get("dispatch_held_until") != null && Instant.parse(String.valueOf(q.get("dispatch_held_until"))).isAfter(now())) continue;
            if (!queueOpen(q, now())) continue;
            open.add(q);
        }
        Map<Object, String> ranges = new HashMap<>();
        Set<Object> done = new HashSet<>();
        for (int round = 0; round < 50 && done.size() < open.size(); round++) {
            for (Map<String, Object> q : open) {
                if (done.contains(q.get("id"))) continue;
                int share = q.get("share_weight") instanceof Number w && w.intValue() > 0 ? w.intValue() : 1;
                for (int k = 0; k < share; k++) {
                    int r = startNext(q, ranges);
                    if (r <= 0) { done.add(q.get("id")); break; }
                    started += r;
                }
            }
        }
        return started;
    }

    /** Starts the queue's next item on an idle runner: 1 when one started; 0 when there is no item, runner or room; -1 when the queue was held. */
    private int startNext(Map<String, Object> q, Map<Object, String> ranges) {
            if (q.get("max_runners") instanceof Number mx && mx.intValue() > 0
                    && cr.count("SELECT COUNT(*) AS n FROM queue_items WHERE queue_id = ? AND status = 'in_progress'", q.get("id")) >= mx.intValue()) return 0;
            for (int guard = 0; guard < 5; guard++) {
                // new and retry items, and deferred items whose time has come; an item whose deadline is near goes first (Q10)
                Instant t = now();
                Instant soon = q.get("deadline_minutes") instanceof Number dm ? t.plus(Duration.ofMinutes(dm.longValue())) : t.plus(Duration.ofHours(1));
                Map<String, Object> next = db.one("SELECT id, data, status FROM queue_items WHERE queue_id = ? AND (status = 'new' OR (status = 'retry' AND defer_until IS NULL) OR (status IN ('retry', 'deferred') AND defer_until <= ?)) "
                        + "ORDER BY CASE WHEN deadline IS NOT NULL AND deadline <= ? THEN 0 ELSE 1 END, priority DESC, CASE WHEN deadline IS NULL THEN 1 ELSE 0 END, deadline, created LIMIT 1", q.get("id"), t, soon);
                if (next == null) return 0;
                if (!ranges.containsKey(q.get("id"))) ranges.put(q.get("id"), runtimeRangeOf((String) q.get("bot_path")));
                String range = ranges.get(q.get("id"));
                String device = pickIdle((String) q.get("pool_id"), range);
                if (device == null) return 0;
                if (db.update("UPDATE queue_items SET status = 'in_progress', attempts = attempts + 1, device_id = ?, defer_until = NULL, updated = ? WHERE id = ? "
                        + "AND (status = 'new' OR (status = 'retry' AND defer_until IS NULL) OR (status IN ('retry', 'deferred') AND defer_until <= ?))", device, now(), next.get("id"), t) != 1) continue;
                try {
                    Map<String, Object> inputs = new LinkedHashMap<>();
                    Map<String, Object> declared = declaredInputs((String) q.get("bot_path"));
                    if (declared.containsKey("work_item")) inputs.put("work_item", JsonLite.parse(queueTools.open((String) next.get("id"), next.get("data"))));
                    if (declared.containsKey("work_item_id")) inputs.put("work_item_id", next.get("id"));
                    Map<String, Object> creator = db.one("SELECT role FROM users WHERE username = ? AND enabled = TRUE", q.get("run_as"));
                    // the run carries its work item from the start: a quick agent may finish before this method goes on
                    Map<String, Object> run = cr.startRun((String) q.get("run_as"), creator == null ? "viewer" : (String) creator.get("role"), (String) q.get("bot_path"), device,
                            null, inputs, "queue:" + q.get("id"), null, 0, null, null, null, (String) next.get("id"));
                    db.update("UPDATE queue_items SET run_id = ? WHERE id = ?", run.get("run_id"), next.get("id"));
                    cr.events.emit("queue.item_started", QueueTools.item((String) next.get("id"), (String) q.get("id"), null, "in_progress", (String) run.get("run_id")));
                    if (q.get("dispatch_error") != null) { db.update("UPDATE queues SET dispatch_error = NULL, dispatch_held_until = NULL WHERE id = ?", q.get("id")); q.put("dispatch_error", null); }
                    return 1;
                } catch (OoaException e) {
                    // run review Q3: the run never started, so the item did not fail: it goes back as it was, without using a
                    // try, and the queue holds its dispatch for a while (the queue's page says why) instead of failing item after item
                    String was = "new".equals(next.get("status")) ? "new" : "retry";
                    db.update("UPDATE queue_items SET status = ?, attempts = CASE WHEN attempts > 0 THEN attempts - 1 ELSE 0 END, device_id = NULL, run_id = NULL, updated = ? WHERE id = ?",
                            was, now(), next.get("id"));
                    String msg = e.getMessage() == null ? e.code() : e.getMessage();
                    db.update("UPDATE queues SET dispatch_error = ?, dispatch_held_until = ? WHERE id = ?", msg.length() > 1900 ? msg.substring(0, 1900) : msg,
                            now().plus(DISPATCH_HOLD), q.get("id"));
                    cr.audit.record("scheduler", "queue.dispatch", "queue", (String) q.get("id"), Map.of("error", msg, "item", next.get("id")), "failed", null);
                    return -1;
                }
            }
            return 0;
    }

    /** The requires.runtime range of an agent's live version, or null. */
    @SuppressWarnings("unchecked")
    private String runtimeRangeOf(String botPath) {
        try { return ControlRoom.runtimeRange((Map<String, Object>) cr.content(botPath, "production").get("flow")); }
        catch (OoaException e) { return null; /* no live version: the start says so */ }
    }

    /** An online runner of the pool with no queued or running work, whose version meets the range. */
    private String pickIdle(String poolId, String range) {
        String d = pickDevice(poolId, range);
        if (d == null) return null;
        return cr.count("SELECT COUNT(*) AS n FROM runs WHERE device_id = ? AND status IN ('queued', 'running')", d) == 0 ? d : null;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> declaredInputs(String botPath) {
        Map<String, Object> flow = (Map<String, Object>) cr.content(botPath, "production").get("flow");
        Map<String, Object> out = new LinkedHashMap<>();
        for (Object v : (List<Object>) flow.getOrDefault("variables", List.of()))
            if (v instanceof Map<?, ?> m && java.util.Arrays.asList("input", "in_out").contains(m.get("direction"))) out.put(String.valueOf(m.get("name")), m);
        return out;
    }

    /**
     * A queue's retry policy (29 Nov 2026): retry_delay_seconds (0 to 1 day; empty: at once), retry_doubling (each wait
     * twice the last), retry_max_delay_seconds (the longest wait, up to 7 days) and dead_letter_queue (another queue that
     * items failing for good are moved to, or empty).
     */
    /**
     * Run review Q2: the statuses a queue's service-level clock runs in: every unfinished one (to validate included), and
     * deferred unless the queue pauses the clock while an item is deferred. Shared by every count of items past it.
     */
    public static String slaStatuses(Object pauseDeferred) {
        return "'new', 'in_progress', 'retry', 'review'" + (Boolean.TRUE.equals(pauseDeferred) || "1".equals(String.valueOf(pauseDeferred)) ? "" : ", 'deferred'");
    }

    void saveRetryPolicy(String qid, Map<String, Object> q) {
        Integer delay = seconds(q.get("retry_delay_seconds"), 86_400, "The wait before trying again is 0 seconds to 1 day");
        Integer most = seconds(q.get("retry_max_delay_seconds"), 604_800, "The longest wait is up to 7 days");
        if (delay != null && most != null && most < delay) throw new OoaException("CR.BAD_INPUT", "The longest wait cannot be shorter than the first wait");
        String dlq = q.get("dead_letter_queue") instanceof String d && !d.isBlank() ? d.strip() : null;
        if (dlq != null && dlq.equals(qid)) throw new OoaException("CR.BAD_INPUT", "A queue cannot be its own dead-letter queue");
        if (dlq != null && db.one("SELECT id FROM queues WHERE id = ?", dlq) == null) throw notFound("Dead-letter queue");
        db.update("UPDATE queues SET retry_delay_seconds = ?, retry_doubling = ?, retry_max_delay_seconds = ?, dead_letter_queue = ? WHERE id = ?",
                delay == null || delay == 0 ? null : delay, Boolean.TRUE.equals(q.get("retry_doubling")), most, dlq, qid);
    }

    private static Integer seconds(Object v, int max, String rule) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        int n;
        try { n = v instanceof Number x ? x.intValue() : Integer.parseInt(String.valueOf(v).trim()); }
        catch (NumberFormatException e) { throw new OoaException("CR.BAD_INPUT", rule); }
        if (n < 0 || n > max) throw new OoaException("CR.BAD_INPUT", rule);
        return n;
    }

    /** How long to wait before the next try, after this many tries: the first wait, doubled each time when asked, up to the longest. */
    static long retryWait(Map<String, Object> q, int attempts) {
        long delay = q.get("retry_delay_seconds") instanceof Number n ? n.longValue() : 0;
        if (delay <= 0) return 0;
        long wait = delay;
        if (Boolean.TRUE.equals(q.get("retry_doubling"))) for (int i = 1; i < attempts && wait < 604_800; i++) wait *= 2;
        long most = q.get("retry_max_delay_seconds") instanceof Number n && n.longValue() > 0 ? n.longValue() : 604_800;
        return Math.min(wait, most);
    }

    /**
     * After an item's try failed: a retry waits as the queue's policy says; an item failing for good moves to the queue's
     * dead-letter queue (still failed, with moved_from), when it has one. Returns the item's status now.
     */
    public String afterFailure(String itemId, String queueId, int attempts, String next) {
        if (!next.equals("retry") && !next.equals("failed")) return next;
        Map<String, Object> q = db.one("SELECT retry_delay_seconds, retry_doubling, retry_max_delay_seconds, dead_letter_queue FROM queues WHERE id = ?", queueId);
        if (q == null) return next;
        if (next.equals("retry")) {
            long wait = retryWait(q, attempts);
            if (wait > 0) db.update("UPDATE queue_items SET defer_until = ? WHERE id = ?", now().plusSeconds(wait), itemId);
            return next;
        }
        if (q.get("dead_letter_queue") instanceof String dlq && !dlq.isBlank() && db.one("SELECT id FROM queues WHERE id = ?", dlq) != null) {
            db.update("UPDATE queue_items SET queue_id = ?, moved_from = ?, updated = ? WHERE id = ?", dlq, queueId, now(), itemId);
            cr.audit.record("system", "queue.item_dead_letter", "work_item", itemId, Map.of("from", queueId, "to", dlq), "ok", null);
        }
        return next;
    }

    /** After a run of a queue item ends: success, or retry while attempts remain, or failed. */
    void itemFinished(String runId, String status, Object error, Object outputs) {
        Map<String, Object> r = db.one("SELECT queue_item_id FROM runs WHERE id = ?", runId);
        if (r == null || r.get("queue_item_id") == null) return;
        Map<String, Object> item = db.one("SELECT i.*, q.max_attempts FROM queue_items i JOIN queues q ON q.id = i.queue_id WHERE i.id = ?", r.get("queue_item_id"));
        if (item == null) return;
        // the agent marked its item itself while it ran (ooa.workload with central on, G31): its mark stays
        if (!"in_progress".equals(item.get("status")) && !("failed".equals(item.get("status")) && item.get("error_kind") == null)) return;
        String next = "success".equals(status) ? "success"
                : ((Number) item.get("attempts")).intValue() < ((Number) item.get("max_attempts")).intValue() && !"stopped".equals(status) ? "retry" : "failed";
        // the agent asked a person to check what it read (A1): the item waits in "review" until validated
        if (next.equals("success") && outputs instanceof Map<?, ?> o && o.get("validation") instanceof Map<?, ?> v && v.get("fields") instanceof Map<?, ?>) next = "review";
        db.update("UPDATE queue_items SET status = ?, error = ?, result = ?, updated = ?, finished = ? WHERE id = ?", next,
                error == null ? null : JsonLite.write(error), outputs == null ? null : JsonLite.write(outputs), now(),
                next.equals("retry") || next.equals("review") ? null : now(), item.get("id"));
        if (error != null && (next.equals("retry") || next.equals("failed"))) db.update("UPDATE queue_items SET error_kind = 'system' WHERE id = ?", item.get("id"));
        next = afterFailure((String) item.get("id"), (String) item.get("queue_id"), ((Number) item.get("attempts")).intValue(), next);
        cr.events.emit("queue.item_finished", QueueTools.item((String) item.get("id"), (String) item.get("queue_id"), (String) item.get("reference"), next, runId));
        if (next.equals("review")) cr.audit.record("system", "queue.item_review", "work_item", (String) item.get("id"), Map.of("queue", item.get("queue_id")), "ok", null);
    }

    /**
     * The validation queue (A1): a person checks the fields an agent read with too little confidence. Approve puts the
     * item back in its queue with the checked values (data.validated_fields, validated, validated_by), so the agent's
     * next run uses them; reject fails it with the reason.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> validateItem(User by, String qid, String itemId, Map<String, Object> b, String ip) {
        cr.require(by, "queues.work", "validate work items");
        requireQueue(by, qid, "process", "validate work items in this queue");
        Map<String, Object> i = db.one("SELECT * FROM queue_items WHERE id = ? AND queue_id = ?", itemId, qid);
        if (i == null) throw notFound("Work item");
        if (!"review".equals(i.get("status"))) throw new OoaException("CR.CONFLICT", "The item is not waiting for validation", "Reload Agent activity: the run has moved on, so this action no longer applies.");
        Map<String, Object> result = i.get("result") == null ? Map.of() : (Map<String, Object>) JsonLite.parse((String) i.get("result"));
        Map<String, Object> asked = result.get("validation") instanceof Map<?, ?> v && v.get("fields") instanceof Map<?, ?> f ? (Map<String, Object>) f : Map.of();
        if (Boolean.TRUE.equals(b.get("reject"))) {
            String reason = b.get("reason") == null ? "" : String.valueOf(b.get("reason")).trim();
            if (reason.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Say why the document is rejected");
            db.update("UPDATE queue_items SET status = 'failed', error = ?, updated = ?, finished = ? WHERE id = ?",
                JsonLite.write(Map.of("code", "VALIDATION.REJECTED", "message", reason, "suggestedFix", "Rejected by " + by.username())), now(), now(), itemId);
            cr.audit.record(by.username(), "queue.item_reject", "work_item", itemId, Map.of("queue", qid, "reason", reason), "ok", ip);
            return Map.of("status", "failed");
        }
        Map<String, Object> checked = new LinkedHashMap<>();
        Map<String, Object> given = b.get("fields") instanceof Map<?, ?> g ? (Map<String, Object>) g : Map.of();
        for (String k : asked.keySet()) checked.put(k, given.containsKey(k) ? given.get(k) : asked.get(k));   // only the fields the agent asked about
        List<String> changed = new ArrayList<>();
        for (String k : asked.keySet()) if (!Objects.equals(String.valueOf(asked.get(k)), String.valueOf(checked.get(k)))) changed.add(k);
        Map<String, Object> data = new LinkedHashMap<>((Map<String, Object>) JsonLite.parse(queueTools.open(itemId, i.get("data"))));
        data.put("validated_fields", checked);
        data.put("validated", true);
        data.put("validated_by", by.username());
        cr.vault.sealing(() -> db.update("UPDATE queue_items SET status = 'new', data = ?, updated = ?, finished = NULL WHERE id = ?", queueTools.seal(queueTools.encrypted(qid), itemId, JsonLite.write(data)), now(), itemId));
        cr.audit.record(by.username(), "queue.item_validate", "work_item", itemId, Map.of("queue", qid, "changed", changed), "ok", ip);
        return Map.of("status", "new", "changed", changed);
    }

    // ===================== model connections =====================

    static final Set<String> PROVIDERS = Set.of("openai", "azure_openai", "anthropic", "openai_compatible", "huggingface", "aws_bedrock_sagemaker",
            "aws_bedrock", "google_vertex");

    public List<Map<String, Object>> modelConnections(User by) {
        cr.connectionRules.requireView(by);   // manage review CN2
        List<Map<String, Object>> out = new ArrayList<>();
        List<Map<String, Object>> rows = db.query("SELECT name, provider, model, base_url, key_ref, description, allowed_roles, model_type, monthly_tokens, calls_per_minute, calls_per_run, pii_analyzer_url, content_check, "
                + "region, data_region, fallback, price_in_per_1k, price_out_per_1k, currency, retires_on, updated, updated_by FROM model_connections ORDER BY name");
        // 4.8: the connections that name each one as their fallback (deleting it is refused while there are any)
        Map<String, List<String>> fallbackOf = new HashMap<>();
        Map<String, Long> used = tokensThisMonthByConnection();   // manage review CN9: one grouped query, not one per row
        for (Map<String, Object> c : rows) if (c.get("fallback") instanceof String f && !f.isBlank()) fallbackOf.computeIfAbsent(f, k -> new ArrayList<>()).add((String) c.get("name"));
        for (Map<String, Object> c : rows) {
            Map<String, Object> m = new LinkedHashMap<>(c);
            m.put("fallback_of", fallbackOf.getOrDefault((String) c.get("name"), List.of()));
            // the model catalogue (RTE-3, 4.0): a model the provider retires soon is flagged
            m.put("retiring", cr.aiGateway.retiring((String) c.get("retires_on")));
            m.put("local", AiGateway.local((String) c.get("provider"), (String) c.get("base_url")));
            m.put("allowed_roles", csv(c.get("allowed_roles")));
            if (m.get("model_type") == null) m.put("model_type", "standard");
            for (String k : List.of("monthly_tokens", "calls_per_minute", "calls_per_run")) if (m.get(k) == null) m.put(k, 0);
            m.put("tokens_this_month", used.getOrDefault((String) c.get("name"), 0L));
            out.add(cr.connectionRules.forViewer(by, m));
        }
        return out;
    }

    public void saveModelConnection(User by, Map<String, Object> c, String ip) {
        cr.require(by, "connections.manage", "manage model connections");
        String name = String.valueOf(c.getOrDefault("name", "")).trim();
        if (!name.matches("^[A-Za-z0-9_.-]{1,60}$")) throw new OoaException("CR.BAD_INPUT", "Connection names use letters, digits, . _ - (up to 60)");
        String provider = String.valueOf(c.get("provider"));
        if (!PROVIDERS.contains(provider)) throw new OoaException("CR.BAD_INPUT", "Provider must be one of " + PROVIDERS);
        String keyRef = (String) c.get("key_ref");
        if (keyRef != null && !keyRef.isBlank() && keyRef.split("/").length != 3) throw new OoaException("CR.BAD_INPUT", "The key is a vault reference: vault folder/credential/attribute");
        String type = c.get("model_type") == null ? "standard" : String.valueOf(c.get("model_type"));
        if (!type.equals("standard") && !type.equals("fine_tuned")) throw new OoaException("CR.BAD_INPUT", "The model type is standard or fine_tuned");
        // roles that may use the connection; none listed means every role
        List<String> roles = new ArrayList<>();
        if (c.get("allowed_roles") instanceof List<?> l) for (Object o : l) {
            String r = String.valueOf(o).trim();
            if (r.isEmpty()) continue;
            if (!cr.roleExists(r)) throw new OoaException("CR.BAD_INPUT", "There is no role named '" + r + "'");
            roles.add(r);
        }
        String rolesCsv = roles.isEmpty() ? null : String.join(",", roles);
        long monthly = limit(c.get("monthly_tokens"), 1_000_000_000_000L, "Tokens a month");
        int perMinute = (int) limit(c.get("calls_per_minute"), 100_000, "Calls a minute"), perRun = (int) limit(c.get("calls_per_run"), 1_000_000, "Calls a run");
        String analyzer = c.get("pii_analyzer_url") == null ? null : blankToNull(String.valueOf(c.get("pii_analyzer_url")).trim());
        if (analyzer != null && !analyzer.matches("(?i)(https://|http://(localhost|127\\.0\\.0\\.1)(:|/|$))\\S*"))
            throw new OoaException("CR.BAD_INPUT", "The PII analyzer address starts with https:// (http:// only on this computer)", "For example https://presidio.internal.example");
        String check = c.get("content_check") == null || String.valueOf(c.get("content_check")).isBlank() ? "none" : String.valueOf(c.get("content_check"));
        if (!check.equals("none") && !check.equals("moderation")) throw new OoaException("CR.BAD_INPUT", "The content check is none or moderation");
        if (check.equals("moderation") && !List.of("openai", "azure_openai", "openai_compatible").contains(provider))
            throw new OoaException("CR.BAD_INPUT", "The content check uses an OpenAI-style moderation endpoint, which " + provider + " does not have");
        // the model catalogue (RTE-3, 4.0): where it runs, its price per 1,000 tokens, and when the provider retires the model
        String region = c.get("region") == null ? null : blankToNull(String.valueOf(c.get("region")).trim());
        if (region != null && !region.matches("^[A-Za-z0-9 ._-]{1,60}$")) throw new OoaException("CR.BAD_INPUT", "The region uses letters, digits, spaces and . _ - (up to 60)");
        java.math.BigDecimal priceIn = price(c.get("price_in_per_1k"), "Price per 1,000 input tokens"), priceOut = price(c.get("price_out_per_1k"), "Price per 1,000 output tokens");
        String currency = c.get("currency") == null ? null : blankToNull(String.valueOf(c.get("currency")).trim().toUpperCase(Locale.ROOT));
        if (currency != null && !currency.matches("^[A-Z]{3}$")) throw new OoaException("CR.BAD_INPUT", "The currency is a three-letter code, such as USD or INR");
        String retires = c.get("retires_on") == null ? null : blankToNull(String.valueOf(c.get("retires_on")).trim());
        if (retires != null) try { java.time.LocalDate.parse(retires); } catch (RuntimeException x) { throw new OoaException("CR.BAD_INPUT", "The retirement date is a date such as 2027-06-30"); }
        // 4.8 (Q12, Q14): one fallback connection, and where the provider keeps the data (an open list: any name, up to 60 characters)
        String dataRegion = c.get("data_region") == null ? null : blankToNull(String.valueOf(c.get("data_region")).strip());
        if (dataRegion != null && !dataRegion.matches("^[\\p{L}\\p{N} ._()/,'&-]{1,60}$"))
            throw new OoaException("CR.BAD_INPUT", "The data region uses letters, digits, spaces and . _ ( ) / , ' & - (up to 60)", "For example European Union, India or On premises.");
        String fallback = c.get("fallback") == null ? null : blankToNull(String.valueOf(c.get("fallback")).strip());
        checkFallbacks(name, fallback, roles);
        ConnectionRules.checkWebAddress(c.get("base_url") == null ? null : String.valueOf(c.get("base_url")));
        if (db.query("SELECT name FROM model_connections WHERE LOWER(name) = ?", name.toLowerCase(Locale.ROOT)).stream().noneMatch(o -> name.equals(o.get("name"))))
            cr.nameFree("SELECT name FROM model_connections WHERE LOWER(name) = ?", "model connection", name);
        checkModelAddress(c.get("base_url") == null ? null : String.valueOf(c.get("base_url")), "The model");
        checkModelAddress(analyzer, "The personal-data analyzer");
        Map<String, Object> keyDetails = cr.connectionRules.checkSave(by, name, c);   // manage review CN1
        if (db.update("UPDATE model_connections SET provider = ?, model = ?, base_url = ?, key_ref = ?, description = ?, allowed_roles = ?, model_type = ?, monthly_tokens = ?, calls_per_minute = ?, calls_per_run = ?, pii_analyzer_url = ?, content_check = ?, "
                        + "region = ?, data_region = ?, fallback = ?, price_in_per_1k = ?, price_out_per_1k = ?, currency = ?, retires_on = ?, updated = ?, updated_by = ? WHERE name = ?",
                provider, c.get("model"), c.get("base_url"), blankToNull(keyRef), c.get("description"), rolesCsv, type, monthly, perMinute, perRun, analyzer, check,
                region, dataRegion, fallback, priceIn, priceOut, currency, retires, now(), by.username(), name) == 0)
            db.update("INSERT INTO model_connections (name, provider, model, base_url, key_ref, description, allowed_roles, model_type, monthly_tokens, calls_per_minute, calls_per_run, pii_analyzer_url, content_check, "
                            + "region, data_region, fallback, price_in_per_1k, price_out_per_1k, currency, retires_on, updated, updated_by) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    name, provider, c.get("model"), c.get("base_url"), blankToNull(keyRef), c.get("description"), rolesCsv, type, monthly, perMinute, perRun, analyzer, check,
                    region, dataRegion, fallback, priceIn, priceOut, currency, retires, now(), by.username());
        Map<String, Object> details = new LinkedHashMap<>(Map.of("provider", provider, "allowed_roles", roles));
        if (fallback != null) details.put("fallback", fallback);
        if (dataRegion != null) details.put("data_region", dataRegion);
        details.putAll(keyDetails);
        cr.audit.record(by.username(), "connection.save", "connection", name, details, "ok", ip);
    }

    /** How many fallbacks a chain may have (Q12): the runner follows no more. */
    static final int FALLBACK_STEPS = 3;

    /**
     * 4.8 (Q12): the fallbacks as they would be once connection {@code name} is saved with this fallback and these roles.
     * The fallback is another existing connection; a chain through this connection has at most 3 fallbacks and never
     * goes round in a loop; and a fallback may be used by every role that may use the connection that names it (its own
     * fallback, and the connections that name this one), so a run never switches to a connection its roles may not use.
     */
    private void checkFallbacks(String name, String fallback, List<String> roles) {
        Map<String, String> next = new LinkedHashMap<>();
        Map<String, List<String>> rolesOf = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT name, fallback, allowed_roles FROM model_connections")) {
            next.put((String) r.get("name"), blankToNull((String) r.get("fallback")));
            rolesOf.put((String) r.get("name"), csv(r.get("allowed_roles")));
        }
        next.put(name, fallback);
        rolesOf.put(name, roles);
        if (fallback != null && fallback.equals(name)) throw new OoaException("CR.BAD_INPUT", "A connection cannot be its own fallback", "Choose another connection, or none.");
        if (fallback != null && !rolesOf.containsKey(fallback)) throw new OoaException("CR.BAD_INPUT", "There is no model connection named '" + fallback + "'", "Choose one of the saved connections.");
        // the saved connection first, so a loop is named from it, whatever order the database returns the rows in
        List<String> starts = new ArrayList<>(List.of(name));
        for (String k : next.keySet()) if (!k.equals(name)) starts.add(k);
        for (String start : starts) {
            List<String> path = new ArrayList<>(List.of(start));
            for (String at = next.get(start); at != null; at = next.get(at)) {
                boolean loop = path.contains(at);
                path.add(at);
                if (!path.contains(name)) { if (loop || path.size() > FALLBACK_STEPS + 1) break; continue; }   // not changed by this save
                if (loop) throw new OoaException("CR.BAD_INPUT", "These fallbacks would go round in a loop: " + String.join(" > ", path), "Choose a fallback that does not lead back to this connection.");
                if (path.size() > FALLBACK_STEPS + 1)
                    throw new OoaException("CR.BAD_INPUT", "A chain of fallbacks has at most " + FALLBACK_STEPS + " connections after the first: " + String.join(" > ", path), "Choose a fallback with a shorter chain.");
            }
        }
        for (var e : next.entrySet()) {
            String from = e.getKey(), to = e.getValue();
            if (to == null || !rolesOf.containsKey(to) || !(from.equals(name) || to.equals(name))) continue;
            List<String> toRoles = rolesOf.get(to), fromRoles = rolesOf.get(from);
            if (toRoles.isEmpty() || (!fromRoles.isEmpty() && toRoles.containsAll(fromRoles))) continue;
            throw new OoaException("CR.BAD_INPUT", "The fallback '" + to + "' may not be used by every role that may use '" + from + "' (" + (fromRoles.isEmpty() ? "every role" : String.join(", ", fromRoles)) + ")",
                    "Allow the same roles on '" + to + "', or choose another fallback.");
        }
    }

    /**
     * B1: on the cloud (a tenant), a model connection's address and its personal-data analyzer must be on the public
     * internet, so a workspace cannot reach the server's own network through the model client. The server's operator
     * (never a workspace) may allow named internal hosts, for a model run next to the cloud, with
     * OOA_AI_ALLOWED_INTERNAL_HOSTS (or -Dooa.ai.allowed.internal.hosts): host names separated by commas. On-premises
     * installs are not checked.
     */
    public void checkModelAddress(String url, String what) {
        if (url == null || url.isBlank()) return;
        cr.connectionRules.checkAllowedHost(url, what);   // manage review CN1: the optional list of model hosts, on premises too
        if (cr.tenant == null) return;
        if (allowedInternalModelHosts().contains(NetGuard.hostOf(url))) return;
        NetGuard.check(cr, url, what);
    }

    /** The same check as a yes or no, for lists of connections handed to callers on the server. */
    public boolean modelAddressAllowed(Map<String, Object> connection) {
        try {
            if (connection.get("base_url") instanceof String u) checkModelAddress(u, "The model");
            if (connection.get("pii_analyzer_url") instanceof String u) checkModelAddress(u, "The personal-data analyzer");
            return true;
        } catch (OoaException e) { return false; }
    }

    static Set<String> allowedInternalModelHosts() {
        String v = System.getProperty("ooa.ai.allowed.internal.hosts", System.getenv("OOA_AI_ALLOWED_INTERNAL_HOSTS"));
        Set<String> hosts = new HashSet<>();
        if (v != null) for (String h : v.split("[,;\\s]+")) if (!h.isBlank()) hosts.add(h.trim().toLowerCase(Locale.ROOT));
        return hosts;
    }

    /**
     * Tries a connection (saved or as typed in the dialog) with one very small request. The key is read from the vault
     * for this request only.
     */
    public Map<String, Object> testModelConnection(User by, Map<String, Object> c, String ip) {
        cr.require(by, "connections.manage", "manage model connections");
        String provider = String.valueOf(c.get("provider"));
        if (!PROVIDERS.contains(provider)) throw new OoaException("CR.BAD_INPUT", "Provider must be one of " + PROVIDERS);
        checkModelAddress(c.get("base_url") == null ? null : String.valueOf(c.get("base_url")), "The model");   // before the key is read
        String keyRef = c.get("key_ref") instanceof String k && !k.isBlank() ? k.trim() : null;
        String key = keyRef == null ? null : cr.credentialForUser(by, keyRef, "connection_test");
        Map<String, Object> r = com.oneofficeautomation.packages.ModelProbe.test(provider, (String) c.get("model"), (String) c.get("base_url"), key);
        cr.audit.record(by.username(), "connection.test", "connection", String.valueOf(c.getOrDefault("name", "")), Map.of("provider", provider, "ok", r.get("ok")), Boolean.TRUE.equals(r.get("ok")) ? "ok" : "failed", ip);
        return r;
    }

    public void deleteModelConnection(User by, String name, String ip) {
        cr.require(by, "connections.manage", "manage model connections");
        // 4.8: a connection others fall back to stays until they name another
        List<String> users = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT name FROM model_connections WHERE fallback = ? ORDER BY name", name)) users.add((String) r.get("name"));
        if (!users.isEmpty()) throw new OoaException("CR.CONFLICT", "The model connection '" + name + "' is the fallback of " + String.join(", ", users),
                "Choose another fallback for " + (users.size() == 1 ? "it" : "them") + " first.");
        cr.connectionRules.checkDelete(by, name);   // manage review CN6: model names, the default and agents too
        if (db.update("DELETE FROM model_connections WHERE name = ?", name) == 0) throw notFound("Model connection");
        cr.audit.record(by.username(), "connection.delete", "connection", name, null, "ok", ip);
    }

    /** A price from the dialog: empty (none), or a number from 0 to 1,000,000. */
    private static java.math.BigDecimal price(Object v, String what) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        java.math.BigDecimal p;
        try { p = new java.math.BigDecimal(String.valueOf(v).trim()); } catch (NumberFormatException e) { throw new OoaException("CR.BAD_INPUT", what + " needs a number"); }
        if (p.signum() < 0 || p.compareTo(java.math.BigDecimal.valueOf(1_000_000)) > 0) throw new OoaException("CR.BAD_INPUT", what + " must be from 0 to 1,000,000");
        return p;
    }

    /** A budget or limit from the dialog: a whole number from 0 (none) to max. */
    private static long limit(Object v, long max, String what) {
        if (v == null || String.valueOf(v).isBlank()) return 0;
        long n;
        try { n = v instanceof Number num ? num.longValue() : Long.parseLong(String.valueOf(v).trim()); }
        catch (NumberFormatException e) { throw new OoaException("CR.BAD_INPUT", what + " needs a whole number"); }
        if (n < 0 || n > max) throw new OoaException("CR.BAD_INPUT", what + " must be from 0 (no limit) to " + max);
        return n;
    }

    /** Input and output tokens used through a connection since the start of this month (UTC). */
    /** Manage review CN9: this month's tokens of every connection at once. */
    Map<String, Long> tokensThisMonthByConnection() {
        Instant month = java.time.LocalDate.now(java.time.ZoneOffset.UTC).withDayOfMonth(1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant();
        Map<String, Long> out = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT connection, SUM(COALESCE(input_tokens, 0) + COALESCE(output_tokens, 0)) AS n FROM ai_calls WHERE ts >= ? GROUP BY connection", month))
            if (r.get("connection") != null && r.get("n") instanceof Number n) out.put((String) r.get("connection"), n.longValue());
        return out;
    }

    long tokensThisMonth(String connection) {
        Instant month = java.time.LocalDate.now(java.time.ZoneOffset.UTC).withDayOfMonth(1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant();
        Map<String, Object> r = db.one("SELECT SUM(COALESCE(input_tokens, 0) + COALESCE(output_tokens, 0)) AS n FROM ai_calls WHERE connection = ? AND ts >= ?", connection, month);
        return r == null || r.get("n") == null ? 0 : ((Number) r.get("n")).longValue();
    }

    /**
     * The connections handed to runners with each job: keys stay vault references ({"$credential": ref}). Only the
     * connections the run's role may use are sent. A connection whose monthly token budget is used up goes as blocked
     * (its AI steps fail with AI.BUDGET_REACHED); its call limits go along for the runner to keep.
     */
    Map<String, Object> connectionsForJob(List<String> runRoles) {
        List<Object> list = new ArrayList<>();
        for (Map<String, Object> c : db.query("SELECT * FROM model_connections ORDER BY name")) {
            List<String> roles = csv(c.get("allowed_roles"));
            if (!roles.isEmpty() && !runRoles.contains("admin") && runRoles.stream().noneMatch(roles::contains)) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", c.get("name")); m.put("provider", c.get("provider"));
            if (c.get("model") != null) m.put("model", c.get("model"));
            if (c.get("base_url") != null) m.put("base_url", c.get("base_url"));
            if (c.get("key_ref") != null) m.put("api_key", Map.of("$credential", c.get("key_ref")));
            long monthly = c.get("monthly_tokens") instanceof Number n ? n.longValue() : 0;
            if (monthly > 0 && tokensThisMonth((String) c.get("name")) >= monthly)
                m.put("blocked", "The connection's budget of " + monthly + " tokens this month is used up");
            if (c.get("calls_per_minute") instanceof Number n && n.intValue() > 0) m.put("calls_per_minute", n.intValue());
            if (c.get("calls_per_run") instanceof Number n && n.intValue() > 0) m.put("calls_per_run", n.intValue());
            if (c.get("pii_analyzer_url") instanceof String pa && !pa.isBlank()) m.put("pii_analyzer_url", pa);
            if ("moderation".equals(c.get("content_check"))) m.put("content_check", "moderation");
            // 4.8 (Q12-Q14): the runner switches to the fallback on errors worth retrying elsewhere and after the retirement
            // date, and keeps to the folder's allowed data regions; a fallback the run's roles may not use is not in this list
            if (c.get("fallback") instanceof String f && !f.isBlank()) m.put("fallback", f);
            if (c.get("data_region") instanceof String dr && !dr.isBlank()) m.put("data_region", dr);
            if (c.get("retires_on") instanceof String ro && !ro.isBlank()) m.put("retires_on", ro);
            list.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("default", list.isEmpty() ? "" : ((Map<String, Object>) list.get(0)).get("name"));
        out.put("connections", list);
        return out;
    }

    // ===================== holiday calendars =====================

    public List<Map<String, Object>> calendars(User by) {
        cr.require(by, "schedules.view", "view schedules");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> c : db.query("SELECT * FROM holiday_calendars ORDER BY name")) {
            Map<String, Object> m = calendarRecord(c);
            m.put("used_by", cr.count("SELECT COUNT(*) AS n FROM schedules WHERE holiday_calendar = ?", c.get("name")));   // run review S3
            out.add(m);
        }
        return out;
    }

    /** A calendar as the console and agents see it: its dates as a list and its weekend as a list of MON..SUN. */
    private static Map<String, Object> calendarRecord(Map<String, Object> c) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : c.entrySet()) m.put(e.getKey().toLowerCase(Locale.ROOT), e.getValue());
        m.put("dates", csv(c.get("dates")));
        m.put("weekend", weekendDays(c.get("weekend") == null ? null : String.valueOf(c.get("weekend"))));
        return m;
    }

    /** Days of the week in calendar order, as stored in holiday_calendars.weekend. */
    static final List<String> WEEK = List.of("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN");

    /** The weekend days a stored value means: empty or null is SAT,SUN (as before version 37), NONE is no weekend. */
    static List<String> weekendDays(String stored) {
        if (stored == null || stored.isBlank()) return List.of("SAT", "SUN");
        if (stored.trim().equalsIgnoreCase("NONE")) return List.of();
        List<String> out = new ArrayList<>();
        for (String d : WEEK) if (csv(stored).contains(d)) out.add(d);
        return out;
    }

    /**
     * The value stored for a weekend given as a list or comma text of day names (MON or Monday, any case). Nothing given
     * means SAT,SUN; NONE (or an empty list in a list with NONE) means every day is a working day.
     */
    static String weekendValue(Object given) {
        List<String> parts = new ArrayList<>();
        if (given instanceof List<?> l) { for (Object o : l) if (o != null) parts.addAll(csv(String.valueOf(o))); }
        else if (given != null) parts.addAll(csv(String.valueOf(given).replace(';', ',').replace(' ', ',')));
        parts.removeIf(String::isBlank);
        if (parts.isEmpty()) return "SAT,SUN";
        if (parts.size() == 1 && parts.get(0).equalsIgnoreCase("NONE")) return "NONE";
        Set<String> days = new HashSet<>();
        for (String p : parts) {
            String d = p.trim().toUpperCase(Locale.ROOT);
            String day = d.length() >= 3 ? d.substring(0, 3) : d;
            if (!WEEK.contains(day) || d.length() > 3 && !java.time.DayOfWeek.valueOf(fullDay(day)).name().equals(d))
                throw new OoaException("CR.BAD_INPUT", "Not a day of the week: " + p, "Use MON, TUE, WED, THU, FRI, SAT, SUN (or NONE for no weekend).");
            days.add(day);
        }
        if (days.size() == 7) throw new OoaException("CR.BAD_INPUT", "A calendar needs at least one working day in the week", "Leave at least one day out of the weekend.");
        List<String> out = new ArrayList<>();
        for (String d : WEEK) if (days.contains(d)) out.add(d);
        return String.join(",", out);
    }

    private static String fullDay(String three) {
        for (java.time.DayOfWeek d : java.time.DayOfWeek.values()) if (d.name().startsWith(three)) return d.name();
        return three;
    }

    public void saveCalendar(User by, String name, Object dates, String ip) { saveCalendar(by, name, dates, null, false, ip); }

    /**
     * Adds or changes a calendar. The weekend is changed only when weekendGiven (a calendar saved without one keeps its
     * weekend; a new one gets SAT,SUN). Audited with the number of dates and the weekend.
     */
    public void saveCalendar(User by, String name, Object dates, Object weekend, boolean weekendGiven, String ip) {
        cr.require(by, "schedules.manage", "manage holiday calendars");
        if (name == null || !name.matches("^[A-Za-z0-9 _.-]{1,80}$")) throw new OoaException("CR.BAD_INPUT", "Calendar names use letters, digits, spaces and . _ -");
        List<String> ds = new ArrayList<>(new TreeSet<>(csv(dates)));
        // run review S10: *-MM-DD is that day every year
        for (String d : ds) try { LocalDate.parse(d.startsWith("*-") ? "2024" + d.substring(1) : d); }
            catch (RuntimeException e) { throw new OoaException("CR.BAD_INPUT", "Not a date: " + d, "Use YYYY-MM-DD, or *-MM-DD for the same day every year."); }
        Map<String, Object> before = db.one("SELECT weekend FROM holiday_calendars WHERE name = ?", name);
        String wk = weekendGiven ? weekendValue(weekend)
            : before != null && before.get("weekend") != null ? String.valueOf(before.get("weekend")) : "SAT,SUN";
        if (db.update("UPDATE holiday_calendars SET dates = ?, weekend = ?, updated = ?, updated_by = ? WHERE name = ?", String.join(",", ds), wk, now(), by.username(), name) == 0)
            db.update("INSERT INTO holiday_calendars (name, dates, weekend, updated, updated_by) VALUES (?,?,?,?,?)", name, String.join(",", ds), wk, now(), by.username());
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("dates", ds.size());
        details.put("weekend", wk);
        String was = before == null ? null : String.join(",", weekendDays(before.get("weekend") == null ? null : String.valueOf(before.get("weekend"))));
        String now = String.join(",", weekendDays(wk));
        if (was != null && !was.equals(now)) details.put("weekend_was", was.isEmpty() ? "NONE" : was);
        cr.audit.record(by.username(), "calendar.save", "calendar", name, details, "ok", ip);
    }

    /**
     * A calendar for a running agent (ooa.datetime working-day actions), read as the run's user: they need View
     * schedules, as in the console. Null when there is no calendar of that name.
     */
    Map<String, Object> calendarFor(User as, String name) {
        cr.require(as, "schedules.view", "read holiday calendars");
        Map<String, Object> c = name == null ? null : db.one("SELECT name, dates, weekend FROM holiday_calendars WHERE name = ?", name.strip());
        if (c == null) return null;
        Map<String, Object> m = calendarRecord(c);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", m.get("name")); out.put("dates", expandYearly(csv(c.get("dates")))); out.put("weekend", m.get("weekend"));
        return out;
    }

    public void deleteCalendar(User by, String name, String ip) {
        cr.require(by, "schedules.manage", "manage holiday calendars");
        // run review S3: a calendar schedules still use is not deleted (they would run on their holidays without a word)
        List<Map<String, Object>> using = db.query("SELECT name FROM schedules WHERE holiday_calendar = ? ORDER BY name", name);
        if (!using.isEmpty()) {
            List<String> names = using.stream().limit(5).map(r -> String.valueOf(r.get("name"))).toList();
            throw new OoaException("CR.CONFLICT", using.size() + (using.size() == 1 ? " schedule uses" : " schedules use") + " the calendar " + name + ": " + String.join(", ", names)
                    + (using.size() > 5 ? " and " + (using.size() - 5) + " more" : ""), "Choose another calendar (or none) on those schedules first.");
        }
        if (db.update("DELETE FROM holiday_calendars WHERE name = ?", name) == 0) throw notFound("Calendar");
        cr.audit.record(by.username(), "calendar.delete", "calendar", name, null, "ok", ip);
    }

    /** True when the schedule's holiday calendar contains this date (in the schedule's time zone). */
    boolean isHoliday(Map<String, Object> schedule, Instant when) {
        Object cal = schedule.get("holiday_calendar");
        if (cal == null) return false;
        Map<String, Object> c = db.one("SELECT dates, weekend FROM holiday_calendars WHERE name = ?", cal);
        if (c == null) return false;
        LocalDate day = when.atZone(ZoneId.of(String.valueOf(schedule.getOrDefault("time_zone", "UTC")))).toLocalDate();
        // run review S10: weekend days count when the schedule says so, or when it moves runs to working days
        boolean weekends = !"skip".equals(String.valueOf(schedule.getOrDefault("calendar_action", "skip"))) && schedule.get("calendar_action") != null;
        return !workingDay(c, day, weekends);
    }

    /** Run review S10: whether a day is a working day of the calendar (not one of its dates; with weekends, not a weekend day). */
    static boolean workingDay(Map<String, Object> c, LocalDate day, boolean weekends) {
        List<String> dates = csv(c.get("dates"));
        if (dates.contains(day.toString()) || dates.contains("*-" + day.toString().substring(5))) return false;
        if (weekends) {
            String dow = day.getDayOfWeek().toString().substring(0, 3);
            if (weekendDays(c.get("weekend") == null ? null : String.valueOf(c.get("weekend"))).contains(dow)) return false;
        }
        return true;
    }

    /**
     * Run review S10: the working day a run on a calendar day moves to (+1: the next, -1: the previous), at the same time
     * of day; null when the schedule does not move runs or no working day is found within 60 days.
     */
    Instant movedToWorkingDay(Map<String, Object> schedule, Instant when, int direction) {
        Object cal = schedule.get("holiday_calendar");
        Map<String, Object> c = cal == null ? null : db.one("SELECT dates, weekend FROM holiday_calendars WHERE name = ?", cal);
        if (c == null) return null;
        ZonedDateTime z = when.atZone(ZoneId.of(String.valueOf(schedule.getOrDefault("time_zone", "UTC"))));
        for (int i = 1; i <= 60; i++) {
            ZonedDateTime d = z.plusDays((long) direction * i);
            if (workingDay(c, d.toLocalDate(), true)) return d.toInstant();
        }
        return null;
    }

    /** Yearly dates (*-MM-DD) written out for last year to five years ahead, for agents' working-day steps. */
    static List<String> expandYearly(List<String> dates) {
        TreeSet<String> out = new TreeSet<>();
        int y = LocalDate.now(ZoneOffset.UTC).getYear();
        for (String d : dates) {
            if (!d.startsWith("*-")) { out.add(d); continue; }
            for (int year = y - 1; year <= y + 5; year++) {
                try { out.add(LocalDate.parse(year + d.substring(1)).toString()); } catch (RuntimeException feb29) { /* not a leap year */ }
            }
        }
        return new ArrayList<>(out);
    }

    // ===================== toolkits =====================

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> toolkits(User by) {
        cr.require(by, "repo.view", "view toolkits");
        Map<String, Boolean> enabled = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT id, enabled FROM toolkit_settings")) enabled.put((String) r.get("id"), Boolean.TRUE.equals(r.get("enabled")));
        // K8: counted from the kept usage table (latest and live versions), not by reading every agent on every load
        com.oneofficeautomation.controlroom.repository.ToolkitUsage usage = new com.oneofficeautomation.controlroom.repository.ToolkitUsage(cr);
        Map<String, Integer> used = usage.agentCounts(usage.all());
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> m : registry.allManifests()) {
            String pid = (String) m.get("id");
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("id", pid); t.put("name", m.get("name")); t.put("version", m.get("version")); t.put("description", m.get("description"));
            t.put("publisher", m.get("publisher") instanceof Map<?, ?> pub ? pub.get("name") : m.get("publisher"));
            t.put("actions", ((List<Object>) m.getOrDefault("actions", List.of())).size());
            t.put("conditions", ((List<Object>) m.getOrDefault("conditions", List.of())).size());
            t.put("enabled", enabled.getOrDefault(pid, true));
            t.put("used_by", used.getOrDefault(pid, 0));
            List<String> versions = registry.versions(pid);
            if (versions.size() > 1) t.put("versions", versions);
            t.put("custom", cr.customToolkits != null && cr.customToolkits.isCustom(pid));
            out.add(t);
        }
        out.sort(Comparator.comparing(t -> String.valueOf(t.get("name"))));
        return out;
    }

    /** The agents that use a toolkit (latest or live version), only those in folders the caller may see (K3). */
    public List<String> toolkitUsers(User by, String pid) {
        cr.require(by, "repo.view", "view toolkits");
        com.oneofficeautomation.controlroom.repository.ToolkitUsage usage = new com.oneofficeautomation.controlroom.repository.ToolkitUsage(cr);
        Set<String> paths = new TreeSet<>();
        for (var u : usage.of(pid)) paths.add(u.path());
        return new ArrayList<>(usage.visible(by, paths));
    }

    public void setToolkitEnabled(User by, String pid, boolean on, String ip) {
        cr.require(by, "toolkits.manage", "manage toolkits");
        if ("core".equals(pid)) throw new OoaException("CR.BAD_INPUT", "The core toolkit cannot be switched off");
        if (registry.allManifests().stream().noneMatch(m -> pid.equals(m.get("id")))) throw notFound("Toolkit");
        if (db.update("UPDATE toolkit_settings SET enabled = ?, updated = ?, updated_by = ? WHERE id = ?", on, now(), by.username(), pid) == 0)
            db.update("INSERT INTO toolkit_settings (id, enabled, updated, updated_by) VALUES (?,?,?,?)", pid, on, now(), by.username());
        cr.audit.record(by.username(), on ? "toolkit.enable" : "toolkit.disable", "toolkit", pid, null, "ok", ip);
    }

    /** Refuses an agent that uses a switched-off toolkit (at check-in and before runs). */
    @SuppressWarnings("unchecked")
    void checkToolkits(Map<String, Object> flow) {
        Set<String> off = new HashSet<>();
        for (Map<String, Object> r : db.query("SELECT id FROM toolkit_settings WHERE enabled = FALSE")) off.add((String) r.get("id"));
        if (off.isEmpty()) return;
        for (Map<String, Object> s : com.oneofficeautomation.runner.Steps.walkFlow(flow)) {
            String pid = String.valueOf(s.get("action")).split("/")[0];
            if (off.contains(pid)) throw new OoaException("CR.TOOLKIT_DISABLED", "The toolkit '" + pid + "' is switched off in this One CommandCenter (step " + s.get("id") + ")",
                    "Ask an administrator to switch it on under Toolkits, or remove the step.");
            // a coded agent's step (G70) lists the toolkits its code may call
            if (s.get("args") instanceof Map<?, ?> a && a.get("uses") instanceof List<?> uses && "ooa.coded".equals(pid))
                for (Object u : uses) if (off.contains(String.valueOf(u).trim()))
                    throw new OoaException("CR.TOOLKIT_DISABLED", "The toolkit '" + u + "' is switched off in this One CommandCenter (its code in step " + s.get("id") + " may call it)",
                        "Ask an administrator to switch it on under Toolkits, or take it out of the step's Toolkits it may call.");
        }
    }
}
