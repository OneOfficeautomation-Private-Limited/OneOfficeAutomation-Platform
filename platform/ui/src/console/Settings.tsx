import { Fragment, useCallback, useEffect, useMemo, useState, type ReactNode } from "react";
import type { CrApi, ScimToken } from "../api/cr";
import { Button, HelpButton, Select, TabPanel, Tabs, TextArea, TextInput, type HelpTopic, reportMinor, PageError } from "../components";
import { SETTING_HELP } from "./settingsHelp";
import { ROLE_NAMES } from "./roleNames";
import { PageIntro } from "../shell/PageIntro";
import { HelpLinks } from "../shell/HelpLinks";
import { modulePart } from "../modules/pages";
import { PageTabs, PageTitle } from "../shell/PageFrame";
import { GuardDialog, HistoryDialog, ImportDialog, exportSettings, exposuresOf, type Guarded } from "./SettingsTools";

/** Document Automation's "Folders processes may use" (its module part), under that section when the module is installed. */
const AllowedFolders = modulePart<{ onNotice: (t: string) => void; onError: (e: string) => void }>("allowed-folders");
// S5: the OneChat service's version and whether it works with this release (One Chat tab of AI assistants)
const OneChatStatus = modulePart<{ api: CrApi; engine: string }>("onechat-status");
const OneChatModelStatus = modulePart<{ api: CrApi }>("onechat-model-status");
/** Search > Other words per page (G5): the search module's table, there only with that module. */
const SearchWords = modulePart<{ api: CrApi; onNotice: (t: string) => void; onError: (e: string) => void }>("search-words");

/**
 * Manage > Settings (reviewed 31 Oct 2026): sections down the side as tabs, each
 * saved on its own and only with the values changed; a search across every setting (by name, hint or key); and each
 * section's own actions (send a test e-mail or syslog message, sync Git now, back up now, remove old runs now).
 * Laid out as the design plan's step 6 (approved on the canvas 31 Oct 2026): a setting is one row (its name, a short
 * hint, the control with its unit), long sections are grouped, a changed row is marked with what it was, a save bar
 * shows only while something is changed, yes/no settings are switches, and changes in the search results save there.
 * Review round 2 (1 Nov 2026): Remove old runs now asks first, with the saved numbers it uses (not the ones typed but
 * unsaved), and has nothing to do while both are 0 (always).
 */
type Kind = "text" | "number" | "area" | "check" | "select" | "roles" | "pick" | "multi" | "seg";
/**
 * One setting. pick is one choice and multi a comma-separated list, both from a list the server gives (source: the
 * One Model connections or the shared Prompt skills); empty is what an empty pick means.
 */
type Setting = { key: string; label: string; hint?: string; unit?: string; kind: Kind; min?: number; max?: number; step?: number; placeholder?: string;
  options?: [string, string][]; source?: "connections" | "skills" | "mailSenders" | "roles"; empty?: string };
type Group = { title: string; settings: Setting[] };
/** A tab of a section (AI assistants, S2 20 Nov 2026): its own groups and its own Save. It shows only when its settings exist on the server. */
type Tab = { id: string; title: string; mark: string; colour: string; note?: string; groups: Group[] };
type Section = { id: string; title: string; about: string; mark: string; colour: string; groups: Group[]; tabs?: Tab[] };
type Choices = { connections: [string, string][]; skills: [string, string][]; mailSenders: [string, string][]; roles: [string, string][] };

/** One Chat's tool rules (S3): always (with each tool's own risk rules), ask first, never. */
const TOOL_RULES: [string, string][] = [["always", "Always"], ["ask", "Ask first"], ["never", "Never"]];
const LANGUAGE_CHOICES: [string, string][] = [["", "The person's console language"], ["en", "English"], ["de", "Deutsch"], ["fr", "Français"], ["es", "Español"], ["ja", "日本語"]];
/** Model and behaviour, and instructions and skills, for one AI assistant (p: chat_ or studio_); One Chat's model is chat_connection. */
const assistantGroups = (p: "chat_" | "studio_", modelKey: string, extra: Setting[]): Group[] => [
  { title: "Model and behaviour", settings: [
    ...extra,
    { key: modelKey, label: "Model", hint: "The One Model Connection used by default.", kind: "pick", source: "connections", empty: "The person's first allowed connection" },
    { key: p + "models", label: "Models people may choose", hint: "People pick one of these in My account. None ticked: only the default.", kind: "multi", source: "connections" },
    { key: p + "temperature", label: "Creativity", hint: "0 = the same answer every time, 1 = more varied.", unit: "0 to 1", kind: "number", min: 0, max: 1, step: 0.1 },
    { key: p + "max_tokens", label: "Longest answer", hint: "100 to 8000.", unit: "tokens", kind: "number", min: 100, max: 8000 },
    { key: p + "language", label: "Answer language", hint: "Agent names, codes and values are never translated.", kind: "select", options: LANGUAGE_CHOICES }] },
  { title: "Instructions and skills", settings: [
    { key: p + "instructions", label: "Company instructions", hint: "Given to the model before every request. Up to 2,000 characters.", kind: "area" },
    { key: p + "skills", label: "Prompt skills it may use", hint: "Shared skills from Build › Prompt skills.", kind: "multi", source: "skills" },
    { key: p + "own_instructions", label: "People may add their own instructions", hint: "Added after the company's, never instead of them.", kind: "check" }] },
];

const VAULT_REF = "A vault reference: folder/credential/attribute. The value stays in the vault.";
const SECTIONS: Section[] = [
  { id: "general", title: "General", mark: "G", colour: "#2f6fde", about: "What everyone sees, and the address of this One CommandCenter.", groups: [
    { title: "For everyone", settings: [
      { key: "announcement", label: "Announcement", hint: "Shown to everyone at the top of the page. Empty: none.", kind: "area", placeholder: "Maintenance on Saturday 10:00–12:00 UTC" },
      // G2 N1: the bell's list for everyone (the notifications module); off, the bell shows the open alerts as before
      { key: "notifications_on", label: "Notifications", hint: "The bell lists failed runs, silent runners and alerts, for the people who may see them.", kind: "check" },
      { key: "public_url", label: "Public address", hint: "Of this One CommandCenter, for sign-in redirects and links in e-mails.", kind: "text", placeholder: "https://ooa.example.com" }] },
    // G2 N3: notification e-mails go through one of the workspace's mail accounts; none picked, none are sent
    { title: "Notification e-mails", settings: [
      { key: "notification_mail_account", label: "Send through", hint: "A mail account from Manage › Connections › Mail accounts.", kind: "pick", source: "mailSenders", empty: "None: no notification e-mails" },
      { key: "notification_summary_default", label: "Summary e-mail", hint: "For people who have not chosen; each person can change theirs from the bell's cog.", kind: "select", options: [["daily", "Every day"], ["hourly", "Every hour"], ["off", "Off"]] },
      { key: "notification_summary_hour", label: "Daily summary at", hint: "0 to 23, in the time zone for new schedules (else the server's).", unit: ":00", kind: "number", min: 0, max: 23 },
      { key: "notification_licence_days", label: "Licence expiring: say it", hint: "0 = off.", unit: "days before", kind: "number", min: 0, max: 365 },
      { key: "notification_credential_days", label: "Saved credential expiring: say it", hint: "0 = off.", unit: "days before", kind: "number", min: 0, max: 365 },
      { key: "notification_waiting_run_minutes", label: "Run waiting for a runner: say it after", hint: "0 = off.", unit: "minutes", kind: "number", min: 0, max: 10080 },
      { key: "notification_schedule_late_minutes", label: "Schedule did not start: say it after", hint: "0 = off.", unit: "minutes", kind: "number", min: 0, max: 10080 },
      { key: "notification_queue_overdue", label: "Queue items overdue", hint: "Items waiting longer than their queue's time limit; once a day per queue.", kind: "check" }] },
    // monitor review AL5 and BU1 (22 Dec 2026)
    { title: "Alerts and dashboard e-mails", settings: [
      { key: "alert_clear_after_checks", label: "Clear an alert after", hint: "Clean checks in a row (one a minute) before an alert on a state clears.", unit: "checks", kind: "number", min: 1, max: 60 },
      { key: "alert_min_open_minutes", label: "Keep alerts open at least", hint: "0 = no minimum.", unit: "minutes", kind: "number", min: 0, max: 10080 },
      { key: "dashboard_mail_domains", label: "Dashboard e-mails to outside addresses", hint: "Domains allowed, separated by commas. Empty: only people with an account.", kind: "text", placeholder: "example.com, partner.example" }] },
    { title: "This environment", settings: [
      { key: "environment_label", label: "Environment name", hint: "Shown in the top bar and on the sign-in page. Empty: none.", kind: "text", placeholder: "Production" },
      { key: "environment_colour", label: "Environment colour", kind: "select", options: [["blue", "Blue"], ["green", "Green"], ["amber", "Amber"], ["red", "Red"], ["grey", "Grey"]] },
      { key: "default_time_zone", label: "Time zone for new schedules", hint: "Empty: each person's own.", kind: "text", placeholder: "Asia/Kolkata" }] },
    { title: "Limits", settings: [
      { key: "max_upload_mb", label: "Largest upload", hint: "1 to 1024.", unit: "MB", kind: "number", min: 1, max: 1024 },
      { key: "queue_poll_seconds", label: "Work queue check interval", hint: "3 to 3600.", unit: "seconds", kind: "number", min: 3, max: 3600 },
      { key: "serverless_max_minutes", label: "Longest serverless Agent API run", hint: "1 to 60.", unit: "minutes", kind: "number", min: 1, max: 60 },
      { key: "serverless_parallel", label: "Serverless runs at the same time", hint: "1 to 16.", kind: "number", min: 1, max: 16 }] },
    { title: "Value of automation", settings: [
      { key: "default_minutes_saved", label: "Minutes saved per successful run", hint: "For agents without their own value.", unit: "minutes", kind: "number", min: 0, max: 100000 },
      { key: "hourly_cost", label: "Cost of an hour of the manual work", hint: "For money saved in Value.", kind: "number", min: 0, max: 100000 },
      { key: "currency", label: "Currency", hint: "A three-letter code: INR, USD, EUR.", kind: "text", placeholder: "INR" }] },
    { title: "Store and templates", settings: [
      { key: "store_url", label: "Store address", hint: "Toolkits from the store. Empty: the ONEOFFICEAUTOMATION store; off: none.", kind: "text", placeholder: "https://store.oneofficeautomation.com" },
      { key: "template_catalog_url", label: "Template catalogue", hint: "An https address of templates.json. Empty: the store's; off: none.", kind: "text", placeholder: "https://store.oneofficeautomation.com/catalogue/templates.json" }] },
    // round 3, item 6: where every Docs and Video link points; a company's own copy for servers with no internet
    { title: "Help links", settings: [
      { key: "help_docs_base", label: "Documentation address", hint: "Where every Docs link points. Empty: the product's documentation.", kind: "text", placeholder: "https://docs.example.com/ooa/" },
      { key: "help_video_base", label: "Video address", hint: "Where every Video link points. Empty: the product's videos.", kind: "text", placeholder: "https://videos.example.com/ooa/" },
      // G1 (16 Dec 2026): links go through the docs site's link service by default; Video opens in a new tab
      { key: "help_link_mode", label: "How links are made", hint: "Link service: the docs site finds each page or video, or shows Coming soon. Direct: the address plus the page's path.", kind: "select",
        options: [["service", "Link service (recommended)"], ["direct", "Direct addresses"]] },
      { key: "help_video_open", label: "Video opens in", hint: "The side panel works with direct addresses only.", kind: "select",
        options: [["tab", "A new tab"], ["panel", "The side panel"]] },
      // Phase 3.10: the Help menu's other items; off hides one
      { key: "help_release_notes_url", label: "Release notes address", hint: "Help > Release notes. Empty: the product's release page. off: hidden.", kind: "text", placeholder: "https://intranet.example.com/ooa/releases" },
      { key: "help_support_url", label: "Support address", hint: "Help > Get support. Empty: the product's support site. off: hidden.", kind: "text", placeholder: "https://servicedesk.example.com/" },
      { key: "help_feedback_url", label: "Feedback address", hint: "Help > Send feedback. Empty: the support site's request form. off: hidden.", kind: "text", placeholder: "https://servicedesk.example.com/new" }] },
  ] },
  { id: "security", title: "Sign-in and security", mark: "S", colour: "#be185d", about: "Sessions, passwords, two-step sign-in, and which addresses may connect. This computer is always allowed.", groups: [
    { title: "Sessions", settings: [
      { key: "session_hours", label: "Sign-in session length", hint: "How long a sign-in lasts. 1 to 720.", unit: "hours", kind: "number", min: 1, max: 720 },
      { key: "max_sessions_per_user", label: "Sign-ins per person at once", hint: "1 to 50.", unit: "at once", kind: "number", min: 1, max: 50 },
      { key: "inactive_user_days", label: "Disable people inactive for", hint: "0 = never.", unit: "days", kind: "number", min: 0, max: 3650 },
      { key: "idle_minutes", label: "Sign out after no activity for", hint: "In this console. 0 = never.", unit: "minutes", kind: "number", min: 0, max: 1440 }] },
    { title: "Passwords", settings: [
      { key: "password_min_length", label: "Shortest password", hint: "12 to 64.", unit: "characters", kind: "number", min: 12, max: 64 },
      { key: "password_history", label: "Passwords that cannot be used again", hint: "The last N a person used. 0 = no rule.", unit: "last passwords", kind: "number", min: 0, max: 24 },
      { key: "password_max_days", label: "Change passwords every", hint: "0 = never.", unit: "days", kind: "number", min: 0, max: 3650 },
      { key: "password_expiry_warn_days", label: "Warn before a password must change", hint: "0 = no warning.", unit: "days", kind: "number", min: 0, max: 60 },
      { key: "password_min_days", label: "Keep a new password at least", hint: "Before it can be changed again. 0 = no rule.", unit: "days", kind: "number", min: 0, max: 365 },
      { key: "password_needs_mixed_case", label: "Upper- and lower-case letters", hint: "Letters and digits are always needed.", kind: "check" },
      { key: "password_needs_symbol", label: "A symbol, such as ! or #", kind: "check" }] },
    { title: "Lockout", settings: [
      { key: "lockout_attempts", label: "Lock an account after", hint: "Wrong passwords or codes in a row. 0 = never lock.", unit: "attempts", kind: "number", min: 0, max: 20 },
      { key: "lockout_minutes", label: "Keep it locked for", hint: "1 to 1440. An administrator can unlock it sooner in Users.", unit: "minutes", kind: "number", min: 1, max: 1440 }] },
    { title: "Sign-in page", settings: [
      { key: "signin_notice", label: "Notice on the sign-in page", hint: "For example terms of use. Empty: none.", kind: "area", placeholder: "This system is for authorised use only." },
      { key: "signin_notice_accept", label: "People accept the notice to sign in", hint: "They tick it before any sign-in button works.", kind: "check" }] },
    { title: "API keys", settings: [
      { key: "api_key_max_days", label: "Longest an API key may last", hint: "0 = up to 730 days, or no end.", unit: "days", kind: "number", min: 0, max: 730 }] },
    { title: "Credential vault", settings: [
      { key: "vault_expiry_notice_days", label: "Remind owners before a credential expires", hint: "0 = no reminders. Once a day, by e-mail, and again when it has expired.", unit: "days", kind: "number", min: 0, max: 365 },
      { key: "vault_refuse_expired", label: "Refuse expired credentials to runs", hint: "Off: an expired credential is still given to runs (and marked).", kind: "check" },
      { key: "vault_trash_days", label: "Deleted credentials can be restored for", hint: "1 to 365. Afterwards they are removed for good.", unit: "days", kind: "number", min: 1, max: 365 }] },
    { title: "Two-step sign-in", settings: [
      { key: "mfa_required", label: "Two-step sign-in", hint: "A code from an authenticator app as well as the password.", kind: "select",
        options: [["0", "Optional (each person decides)"], ["1", "Required for administrators"], ["2", "Required for everyone with a password"], ["3", "Required for the roles chosen below"]] },
      // G4: per role; on the cloud administrators must until this is changed
      { key: "mfa_required_roles", label: "Roles that must use it", hint: "Used when Two-step sign-in is Required for the roles chosen below. People in any of these roles set it up at their next sign-in.", kind: "multi", source: "roles" }] },
    { title: "Network", settings: [
      { key: "ip_allow_list", label: "IP allow list", hint: "Addresses or CIDR ranges, separated by commas. Empty: every address.", kind: "area", placeholder: "10.0.0.0/8, 203.0.113.7" },
      { key: "trusted_proxies", label: "Trusted proxies", hint: "Load balancers whose X-Forwarded-For names the client.", kind: "area", placeholder: "10.0.5.10, 10.0.6.0/24" }] },
    { title: "Built-in roles", settings: [
      { key: "switched_off_roles", label: "Built-in roles in use", hint: "Switched off, a role gives no permissions and cannot be given; people keep their other roles.", kind: "roles" }] },
  ] },
  { id: "sso", title: "Single sign-on", mark: "SO", colour: "#1d4ed8", about: "OpenID Connect and SAML 2.0 (Entra ID, Okta, Google, Keycloak, ADFS), and Active Directory or LDAP. Local accounts always sign in with their password too.", groups: [
    { title: "OpenID Connect", settings: [
      { key: "sso_issuer", label: "Issuer URL", kind: "text", placeholder: "https://login.microsoftonline.com/<tenant>/v2.0" },
      { key: "sso_client_id", label: "Client id", kind: "text" },
      { key: "sso_client_secret_ref", label: "Client secret", hint: VAULT_REF, kind: "text", placeholder: "sso/oidc/client_secret" },
      { key: "sso_label", label: "OpenID Connect button text", kind: "text", placeholder: "Sign in with your organisation account" }] },
    { title: "SAML 2.0", settings: [
      { key: "saml_idp_sso_url", label: "Identity provider sign-in address", kind: "text", placeholder: "https://login.microsoftonline.com/<tenant>/saml2" },
      { key: "saml_idp_entity_id", label: "Identity provider entity id", hint: "Its issuer.", kind: "text" },
      { key: "saml_sp_entity_id", label: "This One CommandCenter's entity id", hint: "Empty: the metadata address.", kind: "text" },
      { key: "saml_label", label: "SAML button text", kind: "text", placeholder: "Sign in with SAML" },
      { key: "saml_idp_certificate", label: "Identity provider signing certificate", hint: "PEM.", kind: "area", placeholder: "-----BEGIN CERTIFICATE-----" }] },
    { title: "Active Directory or LDAP", settings: [
      { key: "ldap_urls", label: "Directory addresses", hint: "ldaps://, more than one for failover. Empty: off.", kind: "text", placeholder: "ldaps://dc1.corp.example.com:636 ldaps://dc2.corp.example.com:636" },
      { key: "ldap_base_dn", label: "Where people are found", hint: "The base of the search.", kind: "text", placeholder: "DC=corp,DC=example,DC=com" },
      { key: "ldap_bind_dn", label: "Service account", hint: "Finds people; reads only.", kind: "text", placeholder: "svc-ooa@corp.example.com" },
      { key: "ldap_bind_password_ref", label: "Service account password", hint: VAULT_REF, kind: "text", placeholder: "directory/svc-ooa/password" },
      { key: "ldap_user_filter", label: "Search filter", hint: "{0} is the user name typed.", kind: "text", placeholder: "(|(sAMAccountName={0})(userPrincipalName={0}))" },
      { key: "ldap_name_attribute", label: "User name from", hint: "The attribute an account is named after.", kind: "text", placeholder: "sAMAccountName" },
      { key: "ldap_nested_groups", label: "Groups inside groups count", hint: "Active Directory only.", kind: "check" }] },
    { title: "New people and groups", settings: [
      { key: "sso_default_role", label: "Role for new people", hint: "Single sign-on only. Empty: only existing accounts sign in this way.", kind: "text", placeholder: "viewer" },
      { key: "sso_group_roles", label: "Groups to roles", hint: "Single sign-on, the directory and SCIM. One line per group: group = role. The first match wins, at every sign-in.", kind: "area", placeholder: "OOA Admins = admin\nFinance Automation = bot_runner" }] },
  ] },
  { id: "runners", title: "Runner machines", mark: "M", colour: "#0e7490", about: "Updates, temporary runners, secrets, limits and screen pictures for every runner (a runner can have its own limits).", groups: [
    { title: "Updates and secrets", settings: [
      { key: "runner_auto_update", label: "Update runners automatically", hint: "To this One CommandCenter's version, when they are idle.", kind: "check" },
      { key: "runner_secret_days", label: "Give runners a new secret every", hint: "0 = never.", unit: "days", kind: "number", min: 0, max: 365 },
      { key: "temporary_runner_hours", label: "Remove temporary runners after", hint: "Hours without contact. 1 to 720.", unit: "hours", kind: "number", min: 1, max: 720 }] },
    { title: "Limits", settings: [
      { key: "runner_cpu_max", label: "Take no new work above this CPU use", hint: "0 = no limit.", unit: "%", kind: "number", min: 0, max: 100 },
      { key: "runner_mem_max", label: "Take no new work above this memory use", hint: "0 = no limit.", unit: "%", kind: "number", min: 0, max: 100 }] },
    { title: "Registration and connections", settings: [
      { key: "runner_registration_open", label: "New runners may register", hint: "Off: registration keys stop working until it is on again.", kind: "check" },
      { key: "runner_require_https", label: "Runners connect only over HTTPS", hint: "This computer's own runner always may.", kind: "check" }] },
    { title: "Runs, triggers and work queues", settings: [
      { key: "runs_refuse_offline_runner", label: "Refuse runs for a runner that is offline", hint: "Off: the run waits until the runner is back.", kind: "check" },
      { key: "run_max_hours", label: "Stop a run after", hint: "The longest a run may last on a runner. 1 to 168.", unit: "hours", kind: "number", min: 1, max: 168 },
      { key: "trigger_max_failures", label: "Switch a trigger off after", hint: "Failed runs in a row. 0 = never.", unit: "failed runs", kind: "number", min: 0, max: 100 },
      { key: "trigger_failure_grace_days", label: "Only when failing for at least", hint: "Days since the first of those failed runs. 0 = no wait.", unit: "days", kind: "number", min: 0, max: 30 },
      { key: "queue_abandon_hours", label: "Mark work items abandoned after", hint: "In progress this long without an answer. 0 = never.", unit: "hours", kind: "number", min: 0, max: 720 }] },
    { title: "Screens", settings: [
      { key: "runner_screen_pictures", label: "Pictures of a runner's screen", hint: "Administrators may ask for one; each is recorded in the Audit trail.", kind: "check" },
      { key: "runner_error_screenshots", label: "Screenshots when a step fails", hint: "Off: Catch blocks that ask for one get none.", kind: "check" }] },
    // item 1 (21 Nov 2026): the run window on a runner's screen, as OneAgentStudio shows it
    { title: "Run window", settings: [
      { key: "run_window_show", label: "Show the run window", hint: "A small window on the runner's screen while an agent runs. Never for headless runs.", kind: "check" },
      { key: "run_window_size", label: "Size", hint: "Small: the agent and a progress bar. Large: also the last lines of the run.", kind: "select",
        options: [["0", "Small"], ["1", "Medium"], ["2", "Large"]] },
      { key: "run_window_minimised", label: "Start minimised", hint: "As a small tab at the screen edge; a click opens it.", kind: "check" },
      { key: "run_window_controls", label: "Pause and Stop on the window", hint: "Off: only One CommandCenter can pause or stop the run.", kind: "check" },
      { key: "run_window_per_run", label: "People may choose for one run", hint: "Run now offers Hidden, Small, Medium or Large.", kind: "check" }] },
  ] },
  { id: "agents", title: "Agents and repository", mark: "A", colour: "#2f6fde", about: "Rules for what goes into the agent repository and into production, and its copy in Git.", groups: [
    { title: "Rules", settings: [
      { key: "production_approval", label: "Approval before production", hint: "A second person approves every version before it goes live.", kind: "check" },
      { key: "production_approval_author", label: "Authors may approve their own version", hint: "For small teams: when a colleague asked for it. Nobody approves their own request.", kind: "check" },
      { key: "block_executable_uploads", label: "Block programs and scripts in uploads", hint: ".exe, .dll, .ps1 and similar.", kind: "check" },
      { key: "agents_write_credentials", label: "Agents may save credentials", hint: "For example a new password after a reset; the run's user needs permission to change the credential.", kind: "check" },
      { key: "promotion_targets", label: "Promote agents only to", hint: "One CommandCenter addresses, separated by commas, starting with https. Empty: agents cannot be promoted.", kind: "text", placeholder: "https://cc-prod.example.com" }] },
    { title: "Git copy", settings: [
      { key: "git_remote_url", label: "Git remote", hint: "https://…git", kind: "text", placeholder: "https://github.com/acme/agents.git" },
      { key: "git_branch", label: "Git branch", kind: "text", placeholder: "main" },
      { key: "git_username", label: "Git user name", hint: "Any, when you use a token.", kind: "text" },
      { key: "git_token_ref", label: "Git access token", hint: VAULT_REF, kind: "text", placeholder: "git/agents-repo/token" },
      { key: "git_auto_push", label: "Push to Git after every change", hint: "After every check-in, production change and deletion.", kind: "check" }] },
    { title: "Files", settings: [
      { key: "repo_files_folder", label: "Shared folder for repository files", hint: "For several nodes. Empty: the data folder.", kind: "text" }] },
    { title: "Studio", settings: [
      { key: "studio_agents_md", label: "AGENTS.md for coding assistants", hint: "Studio writes AGENTS.md and CLAUDE.md into a workspace that has none. It never changes or removes them.", kind: "check" },
      { key: "studio_draft_seconds", label: "Keep a draft of unsaved changes after", hint: "On the developer's own computer. 0 = no drafts.", unit: "seconds", kind: "number", min: 0, max: 600 }] },
  ] },
  // S2 (20 Nov 2026), layout A from the design plan: one section, a tab per assistant, each with its own Save
  { id: "mcp", title: "AI assistants", mark: "AI", colour: "#6d28d9", about: "Studio's assistant, One Chat and outside assistants (MCP). You set the company rules here; each person adjusts within them under My account › AI assistants.", groups: [], tabs: [
    { id: "studio", title: "Studio assistant", mark: "S", colour: "#2f6fde", note: "Development only. Studio follows these settings while it is signed in to One CommandCenter; on its own it keeps its own Model connections.",
      groups: [...assistantGroups("studio_", "studio_connection", []),
        { title: "Limits and privacy", settings: [
          { key: "studio_ktokens_per_person", label: "Tokens per person", hint: "0 = only the Model Connection's own budget.", unit: "thousand a month", kind: "number", min: 0, max: 100000 },
          { key: "studio_timeout_seconds", label: "Wait for an answer", hint: "30 to 600.", unit: "seconds", kind: "number", min: 30, max: 600 },
          { key: "studio_mask_pii", label: "Mask personal data before the model", hint: "Names, e-mail addresses and numbers in the request are hidden from the model and put back in the answer.", kind: "check" },
          { key: "studio_onechat_mode", label: "How hard a OneChat model works", hint: "Where Studio's dialog starts; builders change it for each request.", kind: "select",
            options: [["auto", "Auto: picks for each request"], ["fast", "Fast"], ["smart", "Smart"], ["ultra", "Ultra: several answers, up to 3 minutes"]] },
          { key: "studio_fallback_connection", label: "If the OneChat model fails, try", hint: "Another Model Connection answers instead, with a note saying so. Empty: Studio shows the error.", kind: "pick", source: "connections", empty: "No other connection" },
          { key: "studio_training_feedback", label: "Send results to the OneChat model for training", hint: "Only for a OneChat model connection: the request as typed, the suggested steps, and whether the person inserted them. Off by default.", kind: "check" }] }] },
    { id: "chat", title: "One Chat", mark: "C", colour: "#7c3aed", note: "Every setting below applies to both engines: the built-in one and the OneChat service.",
      groups: [
        { title: "Engine", settings: [
          { key: "chat_engine", label: "Chat engine", hint: "OneChat service: messages go to it, and it acts only through One CommandCenter, as the person. It also answers Studio's assistant.", kind: "seg",
            options: [["builtin", "Built in"], ["service", "OneChat service"]] },
          { key: "onechat_url", label: "OneChat address", hint: "Empty: OOA_ONECHAT_URL, then http://127.0.0.1:8086.", kind: "text", placeholder: "http://127.0.0.1:8086" },
          { key: "onechat_token_ref", label: "Service token", hint: VAULT_REF + " Empty: OOA_ONECHAT_TOKEN.", kind: "text", placeholder: "onechat/service/token" },
          { key: "onechat_fallback", label: "When OneChat is not available", hint: "Built-in engine: it answers, with a note saying so. Show the error: nothing answers until OneChat is back.", kind: "seg",
            options: [["builtin", "Built-in engine answers"], ["off", "Show the error"]] },
          { key: "onechat_pause_seconds", label: "Pause OneChat after 3 failures", hint: "30 to 3600. It is not asked during the pause; Check again ends it.", unit: "seconds", kind: "number", min: 30, max: 3600 }] },
        ...assistantGroups("chat_", "chat_connection", [
        { key: "chat_mode", label: "How chat understands requests", hint: "Rules need no model; the AI model is asked only when the rules are unsure.", kind: "select",
          options: [["deterministic", "Rules only (no AI model)"], ["hybrid", "Rules first, the AI model when unsure"], ["llm", "AI model"]] },
        { key: "chat_mode_by_role", label: "A different mode for some roles", hint: "One role=mode per line, such as admin=hybrid. A person's main role decides.", kind: "area", placeholder: "bot_runner=deterministic" }]),
        { title: "Tools and permissions", settings: [
          { key: "chat_tool_read", label: "Read runs and tasks", hint: "My runs and their status.", kind: "seg", options: TOOL_RULES },
          { key: "chat_tool_agents", label: "Run agents", hint: "Agents the person may run; each agent's risk class still applies.", kind: "seg", options: TOOL_RULES },
          { key: "chat_tool_admin_read", label: "Administration: look up", hint: "People, runners, failed runs, schedules and work queues, as the console shows them to the person.", kind: "seg", options: TOOL_RULES },
          { key: "chat_tool_admin_change", label: "Administration: changes", hint: "Disable or enable a person, pause or resume a schedule, stop a run, switch a runner off or on. Always waits for a yes.", kind: "seg", options: TOOL_RULES },
          { key: "chat_tool_admin_high", label: "Administration: high impact", hint: "Delete a person. Someone other than the person who asked approves it in the Task inbox.", kind: "seg", options: TOOL_RULES }] },
        { title: "Memory, limits and privacy", settings: [
          { key: "chat_memory", label: "Memory", hint: "What the model is given besides the current message.", kind: "select",
            options: [["chat", "This chat only"], ["off", "Off: only the current message"], ["across", "Across chats: also what people ask it to remember"]] },
          { key: "chat_keep_hours", label: "Keep chats for", hint: "Unused chats are deleted after this (24 = a day, 168 = a week). 1 to 8760 (a year). The Audit trail keeps what was asked of agents and tools.", unit: "hours", kind: "number", min: 1, max: 8760 },
          { key: "chat_ktokens_per_person", label: "Tokens per person", hint: "0 = only the Model Connection's own budget.", unit: "thousand a month", kind: "number", min: 0, max: 100000 },
          { key: "chat_timeout_seconds", label: "Wait for an answer", hint: "10 to 300. The chat says so when the model takes longer.", unit: "seconds", kind: "number", min: 10, max: 300 },
          { key: "chat_mask_pii", label: "Mask personal data before the model", hint: "Names, e-mail addresses and numbers are hidden from the model and put back in the answer.", kind: "check" }] },
        { title: "Runs and approvals", settings: [
          { key: "chat_runner", label: "Runner or runner pool id", hint: "Where chat runs go. Empty: any online runner.", kind: "text" },
          { key: "chat_approvers", label: "Who approves high-impact (R3) requests", hint: "user:name and role:name, separated by commas. Never the person who asked.", kind: "text", placeholder: "role:admin" },
          { key: "chat_approval_hours", label: "Approval requests expire after", hint: "1 to 720. An expired request is closed and the person who asked is told.", unit: "hours", kind: "number", min: 1, max: 720 },
          { key: "chat_actions_per_hour", label: "Actions per person", hint: "Runs, changes and approval requests started from chat. 0 = no limit.", unit: "an hour", kind: "number", min: 0, max: 1000 },
          { key: "chat_enabled", label: "One Chat is on", hint: "Off: nobody can chat; approvals already asked for can still be decided. Who may chat is the Use One Chat permission in Roles.", kind: "check" }] }] },
    { id: "mcp", title: "Outside assistants (MCP)", mark: "M", colour: "#0e7490", note: "Copilot, Claude and other assistants connect to /api/mcp as the person, with their API key or a company sign-in token. Their model, instructions and memory are set in the assistant itself.",
      groups: [
        { title: "Connection", settings: [
          { key: "mcp_oauth_audience", label: "Company sign-in token audience", hint: "Lets assistants sign in with your identity provider. Empty: API keys only.", kind: "text", placeholder: "api://ooa-mcp" },
          { key: "mcp_oauth_scope", label: "Scope the token must carry", hint: "Optional.", kind: "text", placeholder: "mcp.use" }] },
        { title: "Tools", settings: [
          { key: "mcp_agents", label: "Agents offered as tools", hint: "Paths, separated by commas; * for all. People still see only the agents they may run.", kind: "text", placeholder: "Finance/Invoice lookup.flow.json" },
          { key: "mcp_documents", label: "Document Automation tools", hint: "Send documents, read results, review: as the person, with their permissions.", kind: "check" }] },
        { title: "Limits", settings: [
          { key: "mcp_runner", label: "Runner or runner pool id", hint: "Empty: any online runner.", kind: "text" },
          { key: "mcp_timeout_seconds", label: "Wait for a result", hint: "10 to 3600.", unit: "seconds", kind: "number", min: 10, max: 3600 },
          { key: "mcp_runs_per_hour", label: "Runs per person", hint: "0 = no limit.", unit: "an hour", kind: "number", min: 0, max: 10000 }] }] },
  ] },
  { id: "documents", title: "Document Automation", mark: "DA", colour: "#0f766e", about: "Build > Document Automation reads documents with the DocFlow service. One CommandCenter forwards each request with the person's tenant and name; the browser never sees DocFlow's address or token.", groups: [
    { title: "DocFlow service", settings: [
      { key: "docflow_autostart", label: "Start with One CommandCenter", hint: "Starts DocFlow installed on this server, and stops it with One CommandCenter.", kind: "check" },
      { key: "docflow_url", label: "DocFlow address", hint: "Empty: http://127.0.0.1:8085. A path is allowed behind a reverse proxy.", kind: "text", placeholder: "http://127.0.0.1:8085" },
      { key: "docflow_token_ref", label: "Service token", hint: VAULT_REF, kind: "text", placeholder: "docflow/service/token" }] },
    { title: "Timing", settings: [
      { key: "docflow_review_sync_seconds", label: "Look at reviews every", hint: "5 or more; applies after a restart.", unit: "seconds", kind: "number", min: 5, max: 3600 },
      { key: "docflow_mail_poll_seconds", label: "Look at process email inboxes every", hint: "10 or more; applies after a restart.", unit: "seconds", kind: "number", min: 10, max: 86400 }] },
  ] },
  { id: "connections", title: "E-mail, proxy and SIEM", mark: "E", colour: "#b45309", about: "One CommandCenter's own e-mail, its proxy to the internet, and audit forwarding to your SIEM.", groups: [
    { title: "Outgoing e-mail", settings: [
      { key: "mail_smtp_host", label: "Outgoing mail server", kind: "text", placeholder: "smtp.office365.com" },
      { key: "mail_smtp_port", label: "Port", hint: "1 to 65535.", kind: "number", min: 1, max: 65535 },
      { key: "mail_smtp_security", label: "Security", kind: "select", options: [["starttls", "STARTTLS (port 587)"], ["ssl", "SSL/TLS (port 465)"], ["none", "None (trusted network only)"]] },
      { key: "mail_smtp_user", label: "Mail account", hint: "Empty: no sign-in.", kind: "text" },
      { key: "mail_smtp_password_ref", label: "Mail account password", hint: VAULT_REF, kind: "text", placeholder: "mail/smtp/password" },
      { key: "mail_from", label: "Sender address", kind: "text" },
      { key: "license_mail_to", label: "Also send licence reminders to", hint: "Addresses, separated by commas.", kind: "text" }] },
    { title: "Sign in with Microsoft", settings: [
      { key: "microsoft_app_id", label: "Microsoft app ID", hint: "For Sign in with Microsoft (email inboxes, Outlook triggers). Empty: One CommandCenter's own app.", kind: "text", placeholder: "11111111-2222-3333-4444-555555555555" }] },
    { title: "Notifications", settings: [
      { key: "notify_run_failed", label: "E-mail people when a run they started fails", hint: "To the address on their account.", kind: "check" },
      { key: "notify_task_assigned", label: "E-mail people when a workflow gives them a task", hint: "Forms and approvals; not tasks for everyone.", kind: "check" }] },
    { title: "Approvals outside the Task inbox", settings: [
      { key: "task_action_links", label: "Approve and reject from e-mail, Teams and phone", hint: "Each person gets their own signed links. Needs the public address.", kind: "check" },
      { key: "task_link_hours", label: "Links work for", hint: "1 to 720.", unit: "hours", kind: "number", min: 1, max: 720 },
      { key: "teams_approval_webhook_ref", label: "Teams channel webhook", hint: VAULT_REF + " Empty: no Teams cards.", kind: "text", placeholder: "teams/approvals/url" },
      { key: "push_server", label: "Push server for phones", hint: "An ntfy server. Empty: no phone notifications.", kind: "text", placeholder: "https://ntfy.sh" },
      { key: "push_token_ref", label: "Push server token", hint: VAULT_REF + " Empty: none.", kind: "text", placeholder: "push/ntfy/token" }] },
    { title: "Proxy", settings: [
      { key: "outbound_proxy", label: "Proxy for outgoing connections", hint: "http://host:port. Empty: direct.", kind: "text", placeholder: "http://proxy.example.com:8080" },
      { key: "outbound_proxy_bypass", label: "Reach these directly", hint: "Host names; * allowed.", kind: "text", placeholder: "*.example.com, 10.*" }] },
    { title: "SIEM", settings: [
      { key: "syslog_target", label: "Syslog target", hint: "host:port, for every audit entry. Empty: off.", kind: "text", placeholder: "siem.example.com:514" },
      { key: "syslog_protocol", label: "Syslog protocol", kind: "select", options: [["udp", "UDP"], ["tcp", "TCP"]] },
      { key: "siem_https_url", label: "HTTPS collector", hint: "Every audit entry as JSON. Empty: off.", kind: "text", placeholder: "https://splunk.example.com:8088/services/collector/event" },
      { key: "siem_https_token_ref", label: "Collector token", hint: VAULT_REF, kind: "text", placeholder: "siem/collector/token" },
      { key: "siem_https_auth", label: "Collector sign-in", kind: "select", options: [["bearer", "Bearer token"], ["splunk", "Splunk HTTP Event Collector"]] }] },
    { title: "Event subscriptions", settings: [
      { key: "events_allow_http", label: "Allow plain http:// receivers", hint: "Test systems only; events then travel unencrypted.", kind: "check" },
      { key: "events_internal_allow", label: "Receivers allowed in your network", hint: "Host names, *.domain, addresses or ranges such as 10.20.0.0/16, separated by commas. "
        + "Events may go to these private addresses only.", kind: "text", placeholder: "siem.corp.example.com, 10.20.0.0/16" },
      { key: "events_allow_private", label: "Allow every private address", hint: "10.x, 192.168.x, this computer and similar. Prefer the list above.", kind: "check" },
      { key: "events_pause_after_failures", label: "Pause a subscription after", hint: "Deliveries failed in a row; an alert is raised. 0 = never.", unit: "failures", kind: "number", min: 0, max: 1000 },
      { key: "events_delivery_log_days", label: "Keep delivered and failed events for", hint: "1 to 90.", unit: "days", kind: "number", min: 1, max: 90 }] },
  ] },
  { id: "data", title: "Data retention and backups", mark: "D", colour: "#0f766e", about: "How long history is kept (removed once an hour; queued and running runs never), and the backups of everything.", groups: [
    { title: "Keep history", settings: [
      { key: "run_log_retention_days", label: "Keep step logs for", hint: "0 = always.", unit: "days", kind: "number", min: 0, max: 36500 },
      { key: "run_retention_days", label: "Keep runs for", hint: "0 = always.", unit: "days", kind: "number", min: 0, max: 36500 },
      { key: "audit_retention_days", label: "Keep audit entries for", hint: "At least 90; 0 = always. Older ones are archived first.", unit: "days", kind: "number", min: 0, max: 36500 },
      { key: "ai_call_retention_days", label: "Keep AI call records for", hint: "0 = always.", unit: "days", kind: "number", min: 0, max: 36500 },
      { key: "ai_feedback_retention_days", label: "Keep feedback on AI answers for", hint: "365 at first; 0 = always.", unit: "days", kind: "number", min: 0, max: 36500 },
      { key: "ai_content_retention_days", label: "Keep logged prompts and answers for", hint: "With full AI logging on. 30 at first; 0 = as long as the call record.", unit: "days", kind: "number", min: 0, max: 36500 },
      { key: "ai_enabled", label: "AI in agents", hint: "Off: every AI step fails with AI.DISABLED.", kind: "check" },
      { key: "ai_log_content", label: "Keep AI prompts and answers", hint: "Off: only the model, tokens and time are kept. On: also the prompt and answer, masked.", kind: "check" },
      { key: "ai_model_hosts", label: "Model hosts", hint: "Hosts model connections may send keys and prompts to, separated by commas (*.example.com covers its sub-hosts). Empty: any.", kind: "text", placeholder: "api.openai.com, *.openai.azure.com" },
      { key: "notification_retention_days", label: "Keep notifications for", hint: "1 to 3650.", unit: "days", kind: "number", min: 1, max: 3650 },
      { key: "work_item_retention_days", label: "Keep finished work-queue items for", hint: "0 = always.", unit: "days", kind: "number", min: 0, max: 36500 },
      { key: "runner_usage_retention_days", label: "Keep runners' CPU and memory history for", hint: "0 = always.", unit: "days", kind: "number", min: 0, max: 36500 },
      { key: "trigger_history_retention_days", label: "Keep trigger history for", hint: "0 = always.", unit: "days", kind: "number", min: 0, max: 36500 }] },
    { title: "Backups", settings: [
      { key: "backup_hours", label: "Back up every", hint: "0 = never.", unit: "hours", kind: "number", min: 0, max: 168 },
      { key: "backup_keep_days", label: "Keep backups for", hint: "1 to 3650.", unit: "days", kind: "number", min: 1, max: 3650 },
      { key: "backup_folder", label: "Backup folder", hint: "Empty: the data folder's backups folder.", kind: "text" }] },
  ] },
  // G5: the search module's settings (there only with it): each source a switch, and recent items
  { id: "search", title: "Search", mark: "Q", colour: "#2f6fde", about: "What the search at the top finds, and whether it keeps each person's recent items.", groups: [
    { title: "What search finds", settings: [
      ...([["pages", "Pages", "The pages a person may open, by name or by other words (below)."], ["actions", "Actions", "Create agent, My account, Change password and the like."],
        ["agents", "Agents", "The agents a person may see, by name or folder."], ["runs", "Runs", "By run id or agent name; the latest 500 runs."],
        ["schedules", "Schedules", ""], ["queues", "Work queues", ""], ["users", "Users", "For people who may open Users."], ["runners", "Runners", ""],
        ["credentials", "Saved credentials", "Names only, in the lockers a person is in; never a value."], ["settings", "Settings", "For people who may change settings."],
        ["commands", "Commands", "Opens the command's page in the docs."], ["error_codes", "Error codes", "A code such as CR.FORBIDDEN opens its page in the docs."],
        ["docs", "Docs", "The help page of each page found."]] as const).map(([k, label, hint]) =>
        ({ key: "search_source_" + k, label, hint: hint || undefined, kind: "check" as const }))] },
    { title: "Recent items", settings: [
      { key: "search_recent", label: "Keep each person's recent items", hint: "Shown when the search is empty. Kept on the server, for that person only.", kind: "check" },
      { key: "search_recent_days", label: "Keep recent items for", hint: "1 to 365.", unit: "days", kind: "number", min: 1, max: 365 }] },
  ] },
  { id: "about", title: "This One CommandCenter", mark: "i", colour: "#475569", about: "The database and the nodes serving this One CommandCenter (read-only here; the database is changed with the ooa db command).", groups: [] },
];
const ROLES = Object.entries(ROLE_NAMES).filter(([r]) => r !== "admin");   // the administrator role cannot be switched off
/** A section's groups, with its tabs' groups named after their tab. */
const groupsOf = (s: Section): Group[] => [...s.groups, ...(s.tabs ?? []).flatMap((t) => t.groups.map((g) => ({ ...g, title: t.title + ": " + g.title })))];
const settingsOf = (s: Section) => groupsOf(s).flatMap((g) => g.settings);
/** A tab as a section of its own, for its Save bar: only its settings, under its name. */
const tabSection = (s: Section, t: Tab): Section => ({ id: s.id + ":" + t.id, title: t.title, about: s.about, mark: t.mark, colour: t.colour, groups: t.groups });
/** The Help panel's text for settings: how to use each one (settingsHelp.ts), or its hint. */
const helpOf = (title: string, list: Setting[], about?: string): HelpTopic => ({ title, about, items: list.map((x) => ({ name: x.label, text: SETTING_HELP[x.key] ?? x.hint ?? "" })) });
const PAGE_HELP: HelpTopic = { title: "Settings", about: "Settings for everyone, by section. Change a value, then save its section with the bar that appears; each section saves on its own and every change is recorded in the Audit trail. Find a setting searches every section.",
  items: SECTIONS.map((s) => ({ name: s.title, text: s.about })) };
const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const str = (v: unknown) => v === null || v === undefined ? "" : String(v);
/** A value as people read it: a choice's words, On / Off, the roles in use, or "empty". */
function shown(x: Setting, v: string) {
  if (x.kind === "check") return v === "1" ? "On" : "Off";
  if (x.kind === "select" || x.kind === "seg") return x.options!.find(([k]) => k === (v || x.options![0][0]))?.[1] ?? v;
  if (x.kind === "roles") { const off = v.split(",").filter(Boolean); return off.length ? off.map((r) => ROLES.find(([k]) => k === r)?.[1] ?? r).join(", ") + " off" : "all on"; }
  return v === "" ? "empty" : v.length > 28 ? v.slice(0, 26) + "…" : v;
}
/** The search words marked in a name. */
function marked(text: string, q: string): ReactNode {
  const at = q ? text.toLowerCase().indexOf(q) : -1;
  return at < 0 ? text : <>{text.slice(0, at)}<mark>{text.slice(at, at + q.length)}</mark>{text.slice(at + q.length)}</>;
}

export function Settings({ api, onNotice }: { api: CrApi; onNotice: (t: string) => void }) {
  const [saved, setSaved] = useState<Record<string, string> | null>(null);
  const [form, setForm] = useState<Record<string, string>>({});
  // the section open (its own full-width page, in the address as #/settings?section=<id>), or null for the start page
  const sectionInAddress = () => { const id = new URLSearchParams(location.hash.split("?")[1] ?? "").get("section"); return SECTIONS.some((x) => x.id === id) ? id : null; };
  const [section, setSectionState] = useState<string | null>(sectionInAddress);
  // a tabbed section's tab (AI assistants), in the address as &tab=<id>
  const tabInAddress = () => new URLSearchParams(location.hash.split("?")[1] ?? "").get("tab");
  const [tabId, setTabState] = useState<string | null>(tabInAddress);
  const setSection = (id: string | null, tab: string | null = null) => { setSectionState(id); setTabState(tab);
    history.replaceState(null, "", "#/settings" + (id ? "?section=" + id + (tab ? "&tab=" + tab : "") : "")); };
  useEffect(() => { const on = () => { setSectionState(sectionInAddress()); setTabState(tabInAddress()); }; addEventListener("hashchange", on); return () => removeEventListener("hashchange", on); }, []);
  const [q, setQ] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [choices, setChoices] = useState<Choices>({ connections: [], skills: [], mailSenders: [], roles: Object.entries(ROLE_NAMES) });
  // manage review PL2/PL3: a guarded change to confirm, a setting's history open, the import dialog
  const [guard, setGuard] = useState<Guarded | null>(null);
  const [historyOf, setHistoryOf] = useState<Setting | null>(null);
  const [importing, setImporting] = useState(false);

  const load = useCallback(async () => {
    try { const s = await api.settings(); const m = Object.fromEntries(Object.entries(s).map(([k, v]) => [k, str(v)])); setSaved(m); setForm(m); setError(null); }
    catch (e) { setError(message(e)); }
  }, [api]);
  useEffect(() => { load(); }, [load]);
  // the AI assistants' lists to choose from (the One Chat module's; without it the tabs that need them are not there)
  const assistants = !!saved && "chat_models" in saved;
  useEffect(() => {
    if (!assistants) return;
    api.request<{ connections: { name: string; provider: string; model: string }[]; skills: { name: string; description: string }[] }>("GET", "assistants/options").then((o) => setChoices((c) => ({ ...c,
      connections: o.connections.map((c) => [c.name, c.name + " (" + c.provider + (c.model ? ", " + c.model : "") + ")"]),
      skills: o.skills.map((s) => [s.name, s.name + (s.description ? " · " + s.description : "")]) as [string, string][] })), (e) => reportMinor("the AI assistants' choices", e));
  }, [api, assistants]);
  // N3: the mail accounts notification e-mails may go through (the notifications module's; without it the row is not there)
  const notifyMail = !!saved && "notification_mail_account" in saved;
  useEffect(() => {
    if (!notifyMail) return;
    api.request<{ accounts: { id: string; name: string; address: string; can_send: boolean; why?: string }[] }>("GET", "notifications/mail").then((o) => setChoices((c) => ({ ...c,
      mailSenders: o.accounts.map((a) => [a.id, a.name + " (" + a.address + ")" + (a.can_send ? "" : " · cannot send: " + (a.why ?? ""))]) })), (e) => reportMinor("the mail accounts", e));
  }, [api, notifyMail]);
  // the roles to choose from (built-in and custom), for the two-step sign-in roles (G4)
  useEffect(() => {
    if (typeof api.roles !== "function") return;
    api.roles().then((rs) => { if (rs.length) setChoices((c) => ({ ...c, roles: rs.map((r) => [r.name, ROLE_NAMES[r.name] ?? r.name] as [string, string]) })); }, () => {});
  }, [api]);
  /** A setting the server has (a module's settings are there only with the module). */
  const has = (x: Setting) => !saved || x.key in saved;
  const tabsOf = (s: Section) => (s.tabs ?? []).filter((t) => t.groups.some((g) => g.settings.some(has)));

  const text = q.trim().toLowerCase();
  const found = useMemo(() => text ? SECTIONS.map((s) => ({ s, groups: groupsOf(s).map((g) => ({ ...g, settings: g.settings.filter((x) => (!saved || x.key in saved) && (x.label + " " + (x.hint ?? "") + " " + x.key).toLowerCase().includes(text)) }))
    .filter((g) => g.settings.length) })).filter((r) => r.groups.length) : [], [text, saved]);
  const changedIn = (s: Section) => saved ? settingsOf(s).filter((x) => has(x) && form[x.key] !== saved[x.key]) : [];
  const save = async (s: Section) => {
    const changes: Record<string, string | number> = {};
    for (const x of changedIn(s)) changes[x.key] = x.kind === "number" || x.kind === "check" || (x.kind === "select" && (x.key === "mfa_required" || x.key === "run_window_size")) ? Number(form[x.key] || 0) : form[x.key].trim();
    const done = async () => { onNotice("Saved " + Object.keys(changes).length + " setting" + (Object.keys(changes).length === 1 ? "" : "s") + " in " + s.title + "."); await load(); };
    try { await api.saveSettings(changes); await done(); }
    catch (e) {
      // PL2: a change that weakens protection is confirmed with what it exposes and the person's password
      const exp = exposuresOf(e);
      if (exp) setGuard({ exposures: exp, run: async (c) => { await api.saveSettings(changes, c); await done(); } });
      else setError(message(e));
    }
  };
  const undo = (s: Section) => saved && setForm({ ...form, ...Object.fromEntries(settingsOf(s).map((x) => [x.key, saved[x.key]])) });

  /** One setting as a row: its name and hint on the left, the control with its unit on the right, and what it was when changed. */
  const row = (x: Setting) => {
    const v = form[x.key] ?? "";
    const set = (nv: string) => setForm({ ...form, [x.key]: nv });
    const changed = !!saved && v !== saved[x.key];
    const id = "cc-set-" + x.key, hintId = x.hint ? id + "-hint" : undefined;
    let control: ReactNode;
    if (x.kind === "roles") {
      const off = v.split(",").map((r) => r.trim()).filter(Boolean);
      control = <span className="cc-set-switches" role="group" aria-label={x.label}>{ROLES.map(([r, l]) => <label key={r} className="cc-switch">
        <input type="checkbox" role="switch" aria-label={l + " in use"} checked={!off.includes(r)} onChange={(e) => set((e.target.checked ? off.filter((o) => o !== r) : [...off, r]).join(","))} />
        <span className="cc-switch-track" aria-hidden="true" />{l}</label>)}</span>;
    } else if (x.kind === "check") {
      control = <label className="cc-switch"><input id={id} type="checkbox" role="switch" aria-describedby={hintId} checked={v === "1"} onChange={(e) => set(e.target.checked ? "1" : "0")} />
        <span className="cc-switch-track" aria-hidden="true" />{v === "1" ? "On" : "Off"}</label>;
    } else if (x.kind === "area") {
      control = <TextArea id={id} aria-describedby={hintId} rows={x.key === "saml_idp_certificate" || x.key === "sso_group_roles" ? 4 : 2} value={v} placeholder={x.placeholder} onChange={(e) => set(e.target.value)} />;
    } else if (x.kind === "select") {
      control = <Select id={id} aria-describedby={hintId} value={v || x.options![0][0]} onChange={(e) => set(e.target.value)} options={x.options!.map(([value, label]) => ({ value, label }))} />;
    } else if (x.kind === "seg") {
      // a few choices side by side (S3's tool rules): radio buttons drawn as one segmented control
      const on = v || x.options![0][0];
      control = <span className="cc-set-seg" role="radiogroup" aria-label={x.label}>{x.options!.map(([k, l]) =>
        <label key={k} className={"cc-set-seg-opt" + (on === k ? " is-on" : "")}><input type="radio" name={id} value={k} checked={on === k} onChange={() => set(k)} />{l}</label>)}</span>;
    } else if (x.kind === "pick") {
      // one from the server's list; a value no longer on it stays shown, so it is not lost by accident
      const list = choices[x.source!];
      const opts: [string, string][] = [["", x.empty ?? "None"], ...list, ...(v && !list.some(([k]) => k === v) ? [[v, v + " (not found)"] as [string, string]] : [])];
      control = <Select id={id} aria-describedby={hintId} value={v} onChange={(e) => set(e.target.value)} options={opts.map(([value, label]) => ({ value, label }))} />;
    } else if (x.kind === "multi") {
      const on = v.split(",").map((s) => s.trim()).filter(Boolean);
      const list = choices[x.source!];
      const all: [string, string][] = [...list, ...on.filter((n) => !list.some(([k]) => k === n)).map((n) => [n, n + " (not found)"] as [string, string])];
      control = all.length ? <span className="cc-set-chips" role="group" aria-label={x.label}>{all.map(([k, l]) => <label key={k} className="cc-set-chip">
          <input type="checkbox" checked={on.includes(k)} onChange={(e) => set((e.target.checked ? [...on, k] : on.filter((o) => o !== k)).join(","))} />{l}</label>)}</span>
        : <span className="cc-set-hint">{x.source === "roles" ? "No roles yet." : x.source === "connections" ? "No One Model connections yet: add them in AI › One Model connections." : "No shared Prompt skills yet: share them in Build › Prompt skills."}</span>;
    } else {
      control = <TextInput id={id} aria-describedby={hintId} className={x.kind === "number" ? "cc-set-num" : undefined} type={x.kind === "number" ? "number" : "text"}
        min={x.min} max={x.max} step={x.step} value={v} placeholder={x.placeholder} onChange={(e) => set(e.target.value)} />;
    }
    return (
      <div key={x.key} className={"cc-set-row" + (changed ? " is-changed" : "")}>
        <div className="cc-set-text">
          {x.kind === "roles" || x.kind === "multi" || x.kind === "seg" ? <span className="cc-set-name">{marked(x.label, text)}</span> : <label htmlFor={id} className="cc-set-name">{marked(x.label, text)}</label>}
          {x.hint && <div id={hintId} className="cc-set-hint">{x.hint}</div>}
          <button type="button" className="cc-link cc-set-hist" onClick={() => setHistoryOf(x)}>History<span className="st-sr"> of {x.label}</span></button>
        </div>
        <div className="cc-set-ctl">{control}{x.unit && <span className="cc-set-unit">{x.unit}</span>}{changed && <span className="cc-set-was">was {shown(x, saved![x.key] ?? "")}</span>}</div>
      </div>
    );
  };
  /** The bar that shows while a section has changes: how many, Undo changes, Save. */
  const saveBar = (s: Section) => {
    const n = changedIn(s).length;
    return n > 0 && <div className="cc-set-save" role="group" aria-label={"Changes in " + s.title}>
      <span><strong>{n} change{n === 1 ? "" : "s"}</strong> in {s.title}</span><span className="ov-fill" />
      <Button kind="plain" onClick={() => undo(s)}>Undo changes</Button>
      <Button kind="primary" onClick={() => save(s)}>Save {s.title}</Button>
    </div>;
  };
  const tile = (s: Section) => <span className="cc-set-tile" style={{ background: s.colour }} aria-hidden="true">{s.mark}</span>;
  const current = SECTIONS.find((s) => s.id === section) ?? null;

  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-settings-title">
      <header className="cc-list-head">
        <PageTitle id="cc-settings-title" name="Settings" />
        <HelpButton topic={PAGE_HELP} /><PageIntro k="page:settings" />
        <span className="cc-list-count">Each section saves on its own</span>
        <span className="ov-fill" />
        <span className="cc-list-search"><TextInput type="search" aria-label="Search settings" placeholder="Find a setting" value={q} onChange={(e) => setQ(e.target.value)} /></span>
        <Button kind="secondary" onClick={() => exportSettings(api).catch((e) => setError(message(e)))}>Export settings</Button>
        <Button kind="secondary" onClick={() => setImporting(true)}>Import settings…</Button>
      </header><PageTabs />
      {guard && <GuardDialog g={guard} onClose={() => setGuard(null)} />}
      {historyOf && <HistoryDialog api={api} name={historyOf.key} label={historyOf.label} show={(v) => shown(historyOf, v === null || v === undefined ? "" : String(v)) || "(empty)"}
        onClose={() => setHistoryOf(null)} onChanged={(t) => { onNotice(t); load(); }} onGuard={setGuard} />}
      {importing && <ImportDialog api={api} onClose={() => setImporting(false)} onDone={(t) => { onNotice(t); setImporting(false); load(); }} onGuard={setGuard} />}
      {error && <PageError text={error} />}
      {!saved && !error && <p className="cc-none" role="status">Loading…</p>}
      {saved && (text ? <div className="cc-set cc-set-full">
        <div className="cc-set-form" role="region" aria-label="Settings found">
          <div className="cc-set-head"><h2>{found.reduce((n, r) => n + r.groups.reduce((m, g) => m + g.settings.length, 0), 0) || "No"} setting{found.reduce((n, r) => n + r.groups.reduce((m, g) => m + g.settings.length, 0), 0) === 1 ? "" : "s"} match “{q.trim()}”</h2>
            <p>{found.length ? "In " + found.length + " section" + (found.length === 1 ? "" : "s") + ". Change them here; each section saves on its own." : "Try another word: names, hints and setting keys are searched."}</p></div>
          {found.map(({ s, groups }) => <Fragment key={s.id}>
            <div className="cc-set-group is-section">{tile(s)}<span>{s.title}</span><span className="ov-fill" />
              <button type="button" className="cc-link" aria-label={"Open " + s.title} onClick={() => { setSection(s.id); setQ(""); }}>Open the section ›</button></div>
            {groups.flatMap((g) => g.settings).map(row)}
            {saveBar(s)}
          </Fragment>)}
          {found.length > 0 && <p className="cc-set-foot">Searches names, hints and setting keys (such as <code>password_min_length</code>).</p>}
        </div>
      </div> : !current ? <nav className="cc-set-start" aria-label="Settings sections">
        {SECTIONS.map((s) => { const n = changedIn(s).length, count = settingsOf(s).filter(has).length;
          return <button key={s.id} type="button" className="cc-set-card" aria-label={s.title} onClick={() => setSection(s.id)}>
            <span className="cc-set-card-head">{tile(s)}<span className="cc-set-card-title">{s.title}</span>
              {n > 0 && <span className="cc-set-badge" title="Changed, not saved yet">{n}</span>}</span>
            <span className="cc-set-card-about">{s.about}</span>
            <span className="cc-set-card-foot">{count ? count + " setting" + (count === 1 ? "" : "s") : "Facts and actions"} ›</span>
          </button>; })}
      </nav> : <div className="cc-set cc-set-full">
        <div className="cc-set-bar">
          <Button kind="secondary" onClick={() => setSection(null)}>‹ All settings</Button>
          <span className="cc-set-crumb">{tile(current)}<strong>{current.title}</strong></span>
          <span className="ov-fill" />
          <Select aria-label="Go to section" value={current.id} onChange={(e) => setSection(e.target.value)}
            options={SECTIONS.map((x) => ({ value: x.id, label: x.title + (changedIn(x).length ? " (" + changedIn(x).length + " not saved)" : "") }))} />
        </div>
        <div className="cc-set-form" role="region" aria-label={current.title}>
            <div className="cc-set-head"><h2>{current.title}{current.groups.length > 0 && <HelpButton topic={helpOf(current.title, settingsOf(current), current.about)} />}<HelpLinks k={"setting:" + current.id} label={current.title} /></h2><p>{current.about}</p>
              {current.id === "sso" && <p>Register these with your provider. OpenID Connect redirect: <code>{(saved.public_url || location.origin) + "/api/auth/sso/callback"}</code>.
                SAML metadata: <code>{(saved.public_url || location.origin) + "/api/auth/saml/metadata"}</code>.</p>}</div>
            {current.groups.map((g) => <Fragment key={g.title}>
              <div className="cc-set-group">{g.title}<HelpButton topic={helpOf(current.title + ": " + g.title, g.settings)} /></div>
              {g.settings.map(row)}
            </Fragment>)}
            {(() => {
              // a tabbed section (AI assistants): a tab per assistant, each with its note, its groups and its own Save
              const tabs = tabsOf(current);
              if (!tabs.length) return null;
              const tab = tabs.find((t) => t.id === tabId) ?? tabs[0];
              return <Tabs label={current.title} value={tab.id} onChange={(v) => setSection(current.id, v)}
                tabs={tabs.map((t) => { const n = changedIn(tabSection(current, t)).length;
                  return { value: t.id, label: <span className="cc-set-tablabel"><span className="cc-set-tile" style={{ background: t.colour }} aria-hidden="true">{t.mark}</span>{t.title}
                    {n > 0 && <span className="cc-set-badge" title="Changed, not saved yet">{n}</span>}</span> }; })}>
                <TabPanel value={tab.id}>
                  {tab.note && <p className="cc-set-note">{tab.note}</p>}
                  {tab.id === "studio" && OneChatModelStatus && "chat_engine" in (saved ?? {}) && <OneChatModelStatus api={api} />}
                  {tab.id === "chat" && OneChatStatus && "chat_engine" in (saved ?? {}) &&
                    <OneChatStatus key={[saved?.chat_engine, saved?.onechat_url, saved?.onechat_token_ref, saved?.onechat_fallback].join("|")} api={api} engine={String(saved?.chat_engine ?? "builtin")} />}
                  {tab.groups.map((g) => { const list = g.settings.filter(has); return list.length > 0 && <Fragment key={g.title}>
                    <div className="cc-set-group">{g.title}<HelpButton topic={helpOf(tab.title + ": " + g.title, list)} /></div>
                    {list.map(row)}
                  </Fragment>; })}
                  {saveBar(tabSection(current, tab))}
                </TabPanel>
              </Tabs>;
            })()}
            <div className="cc-set-extras"><Extras api={api} section={current.id} form={form} saved={saved ?? {}} onNotice={onNotice} onError={setError} /></div>
            {!current.tabs && saveBar(current)}
        </div>
      </div>)}
    </section>
  );
}

/** A section's own actions and facts: test e-mail and syslog, Git sync, backups, removing old runs, nodes and database. */
function Extras({ api, section, form, saved, onNotice, onError }: { api: CrApi; section: string; form: Record<string, string>; saved: Record<string, string>;
  onNotice: (t: string) => void; onError: (e: string) => void }) {
  const [info, setInfo] = useState<ReactNode>(null);
  const [to, setTo] = useState("");
  const [who, setWho] = useState("");   // the directory test: a user name to look up
  const [asking, setAsking] = useState(false);   // removing old runs, asked first
  // removing old runs uses the saved numbers; 0 keeps them always
  const runDays = Number(saved.run_retention_days || 0), logDays = Number(saved.run_log_retention_days || 0);
  const what = [runDays ? "runs older than " + runDays + " days" : "", logDays ? "step logs older than " + logDays + " days" : ""].filter(Boolean).join(" and ");
  const fail = (e: unknown) => onError(message(e));
  useEffect(() => {
    setInfo(null);
    if (section === "agents") api.gitStatus().then((g) => setInfo(<p className="st-muted">{!g.configured ? "Git: not set up." : g.state === "never" ? "Git: not synced yet."
      : g.state === "ok" ? "Git: last sync " + new Date(g.at!).toLocaleString() + ", " + g.agents + " agent(s)" + (g.changed ? ", commit " + String(g.commit).slice(0, 8) : ", nothing changed") + "."
        : "Git: last sync failed " + new Date(g.at!).toLocaleString() + ": " + g.error}</p>), (e) => reportMinor("the Git status", e));
    if (section === "data") api.backups().then((b) => setInfo(<p className="st-muted">{b.backups.length ? b.backups.length + " backup(s) in " + b.folder + ", newest " + new Date(b.backups[0].created).toLocaleString() + " (" + b.backups[0].size_mb + " MB)."
      : "No backups in " + b.folder + " yet."}{b.state === "failed" ? " Last attempt failed: " + b.error : ""} {b.key_note}</p>), (e) => reportMinor("the backups", e));
    // Phase 3.10: the product version, and the installation id the server sends administrators, each with Copy
    const copy = (text: string, what: string) => { navigator.clipboard?.writeText(text).then(() => onNotice("Copied the " + what + "."), () => onError("Copying did not work here: select the " + what + " and copy it.")); };
    if (section === "about") Promise.all([api.database().catch(() => null), api.cluster().catch(() => null),
      Promise.resolve().then(() => api.modules()).catch(() => null), Promise.resolve().then(() => api.helpLinks()).catch(() => null)]).then(([d, c, mods, h]) => setInfo(<>
      {h && <dl className="cc-facts" aria-label="Product">
        <dt>Product version</dt><dd>{h.version} <Button kind="plain" aria-label="Copy the product version" onClick={() => copy(h.version, "product version")}>Copy</Button></dd>
        {h.install_id && <><dt>Installation id</dt><dd><span className="ui-mono">{h.install_id}</span> <Button kind="plain" aria-label="Copy the installation id"
          onClick={() => copy(h.install_id!, "installation id")}>Copy</Button></dd></>}
      </dl>}
      {d && <dl className="cc-facts">
        <dt>Database</dt><dd>{str(d.engine)} {str(d.version)}{d.edition ? " (" + d.edition + ")" : ""}</dd>
        {d.server && <><dt>Server</dt><dd>{str(d.server)}</dd></>}
        <dt>Database name</dt><dd>{str(d.database) || "—"}</dd>
        {d.account && <><dt>Signed in as</dt><dd>{str(d.account)}</dd></>}
        <dt>Encrypted connection</dt><dd>{d.encrypted ? "Yes" : "No"}</dd>
        <dt>Schema</dt><dd>version {str(d.schema_version)} of {str(d.schema_latest)}{Number(d.schema_version) < Number(d.schema_latest) ? " (run ooa db migrate)" : ""}</dd>
        {d.size_mb !== null && d.size_mb !== undefined && <><dt>Size</dt><dd>{str(d.size_mb)} MB</dd></>}
      </dl>}
      {c && <p className="st-muted">{c.nodes.length} node(s): {c.nodes.map((n) => n.node_id + (n.leader ? " (leads background work)" : "") + (n.this_node ? " (this one)" : "")).join(", ")}.
        More nodes on the same database behind a load balancer give high availability.</p>}
      {mods && mods.length > 0 && <>
        <h3 className="cc-log-title">Modules</h3>
        <table className="st-table" aria-label="Modules">
          <thead><tr><th>Module</th><th>Version</th><th>Own database steps</th></tr></thead>
          <tbody>{mods.map((m) => <tr key={m.id}><td>{m.name}</td><td>{m.version}</td><td>{m.schema || "none (kernel tables)"}</td></tr>)}</tbody>
        </table>
        <p className="st-muted">Each feature module has its own version, so a fix in one module ships without the others changing.</p>
      </>}
    </>));
  }, [api, section]);
  return <>
    {info}
    {section === "connections" && <div className="cc-inline cc-test">
      <TextInput aria-label="Send a test e-mail to" placeholder="test e-mail to (your own address)" value={to} onChange={(e) => setTo(e.target.value)} />
      <Button kind="secondary" onClick={() => api.mailTest(to.trim()).then((r) => onNotice("Test e-mail sent to " + r.to + "."), fail)}>Send a test e-mail</Button>
      <Button kind="secondary" disabled={!form.syslog_target} onClick={() => api.syslogTest().then(() => onNotice("Test message sent to " + form.syslog_target + "."), fail)}>Send a test syslog message</Button>
      <Button kind="secondary" disabled={!form.siem_https_url} onClick={() => api.siemTest().then(() => onNotice("The HTTPS collector accepted a test entry."), fail)}>Send a test SIEM entry</Button>
      <Button kind="secondary" disabled={!form.teams_approval_webhook_ref} onClick={() => api.teamsTest().then(() => onNotice("Teams accepted a test card."), fail)}>Send a test Teams card</Button>
    </div>}
    {section === "sso" && <ScimTokens api={api} publicUrl={String(form.public_url ?? "")} onNotice={onNotice} fail={fail} />}
    {section === "sso" && <div className="cc-inline cc-test">
      <TextInput aria-label="A user name to look up in the directory" placeholder="a user name to look up (optional)" value={who} onChange={(e) => setWho(e.target.value)} />
      <Button kind="secondary" disabled={!form.ldap_urls} onClick={() => api.ldapTest(who.trim()).then((r) => onNotice(!who.trim() ? "The directory " + r.server + " answered." :
        !r.found ? "The directory answered, but has no one called " + who.trim() + "." :
        r.username + (r.display_name ? " (" + r.display_name + ")" : "") + " is in " + (r.groups?.length ? r.groups.join(", ") : "no group") + "; " + (r.role ? "they get the role " + r.role + "." : "no group gives a role, so they cannot sign in.")), fail)}>
        Test the directory</Button>
    </div>}
    {section === "documents" && AllowedFolders && <AllowedFolders onNotice={onNotice} onError={onError} />}
    {section === "search" && SearchWords && <SearchWords api={api} onNotice={onNotice} onError={onError} />}
    {section === "agents" && <Button kind="secondary" onClick={() => api.gitSync().then((r) => onNotice(r.changed ? "Pushed to Git." : "Git is up to date."), fail)}>Sync Git now</Button>}
    {section === "agents" && <Button kind="secondary" onClick={() => api.gitPull().then((r) => onNotice(pullNotice(r)), fail)}>Pull from Git</Button>}
    {section === "data" && <span className="cc-inline">
      <Button kind="secondary" onClick={() => api.backupNow().then((r) => onNotice("Backup made: " + r.file + " (" + r.size_mb + " MB)."), fail)}>Back up now</Button>
      <Button kind="secondary" disabled={!what || asking} title={what ? undefined : "Keep runs for and Keep step logs for are 0 (always): there is nothing to remove"}
        onClick={() => setAsking(true)}>Remove old runs now…</Button>
    </span>}
    {section === "data" && asking && <div className="cc-list-bulk" role="alert"><span>Remove {what}? This cannot be undone.</span>
      <Button kind="danger" onClick={() => { setAsking(false); api.purgeRuns(runDays, logDays).then((r) => onNotice("Removed " + r.runs_removed + " run(s) and " + r.log_lines_removed + " log line(s)."), fail); }}>Remove</Button>
      <Button kind="plain" onClick={() => setAsking(false)}>Cancel</Button></div>}
    {(section === "connections" || section === "agents" || section === "data") && <p className="st-muted">The buttons use the saved settings: save first.</p>}
  </>;
}

/**
 * SCIM provisioning (Settings item 4f): the address to give the identity provider (Entra ID, Okta), its tokens with
 * when each was last used, a new token shown this once (kept only as a hash), and Revoke.
 */
function ScimTokens({ api, publicUrl, onNotice, fail }: { api: CrApi; publicUrl: string; onNotice: (t: string) => void; fail: (e: unknown) => void }) {
  const [list, setList] = useState<ScimToken[] | null>(null);
  const [name, setName] = useState("");
  const [made, setMade] = useState<{ name: string; token: string } | null>(null);
  const load = useCallback(() => api.scimTokens().then(setList, fail), [api]);   // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { load(); }, [load]);
  const address = (publicUrl.trim().replace(/\/+$/, "") || location.origin) + "/scim/v2";
  const when = (t?: string | null) => t ? new Date(t).toLocaleString() : "never";
  return <section className="cc-scim" aria-label="SCIM provisioning">
    <h3>SCIM provisioning</h3>
    <p className="st-muted">Entra ID, Okta and other identity providers create, change and switch off people here, and push groups (the groups-to-roles list gives the role).
      Give them this address and a token: <code>{address}</code></p>
    {made && <div className="st-notice" role="status"><span>The token for {made.name}, shown this once: copy it into the identity provider now.</span>
      <input className="ui-input ui-mono cc-scim-token" readOnly value={made.token} aria-label="The new SCIM token" onFocus={(e) => e.currentTarget.select()} />
      <Button kind="secondary" onClick={() => setMade(null)}>Done</Button></div>}
    {list && list.length > 0 && <table className="st-table" aria-label="SCIM tokens"><thead><tr><th scope="col">For</th><th scope="col">Made</th><th scope="col">Last used</th><th scope="col"><span className="st-sr">Actions</span></th></tr></thead>
      <tbody>{list.map((t) => <tr key={t.id}><td>{t.name}</td><td>{when(t.created)} by {t.created_by}</td><td>{when(t.last_used)}</td>
        <td><Button kind="plain" onClick={() => api.revokeScimToken(t.id).then(() => { onNotice("Revoked the SCIM token for " + t.name + "; it no longer works."); load(); }, fail)}>Revoke</Button></td></tr>)}</tbody></table>}
    <div className="cc-inline">
      <TextInput aria-label="Name of the new SCIM token" placeholder="the identity provider, e.g. Entra ID" value={name} onChange={(e) => setName(e.target.value)} />
      <Button kind="secondary" disabled={!name.trim()} onClick={() => api.makeScimToken(name.trim()).then((r) => { setMade({ name: r.name, token: r.token }); setName(""); load(); }, fail)}>Make a SCIM token</Button>
    </div>
  </section>;
}

/** What Pull from Git (G70) did, in one line: agents read, and the ones left alone and why. */
export function pullNotice(r: { imported: { path: string }[]; conflicts: { path: string }[]; problems: { path: string; error: string }[]; deleted_in_git: string[] }) {
  const parts = [r.imported.length ? "Read " + r.imported.length + " agent" + (r.imported.length === 1 ? "" : "s") + " from Git as new versions." : "Nothing new in Git."];
  if (r.conflicts.length) parts.push("Left alone, changed in both places: " + r.conflicts.map((c) => c.path).join(", ") + ".");
  if (r.problems.length) parts.push("Not read: " + r.problems.map((p) => p.path + " (" + p.error + ")").join("; ") + ".");
  if (r.deleted_in_git.length) parts.push("Deleted in Git but kept here: " + r.deleted_in_git.join(", ") + ".");
  return parts.join(" ");
}

/** Every setting by its name, with its section and tab (G5: search finds settings and opens their section). */
export function settingsIndex(): { key: string; label: string; section: string; sectionTitle: string; tab?: string }[] {
  return SECTIONS.flatMap((sec) => [
    ...sec.groups.flatMap((g) => g.settings.map((x) => ({ key: x.key, label: x.label, section: sec.id, sectionTitle: sec.title }))),
    ...(sec.tabs ?? []).flatMap((t) => t.groups.flatMap((g) => g.settings.map((x) => ({ key: x.key, label: x.label, section: sec.id, sectionTitle: sec.title + " · " + t.title, tab: t.id }))))]);
}
