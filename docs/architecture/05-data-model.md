# 05 Data model

## What this covers / who it is for

This document describes One CommandCenter's database: the supported engines, how the schema is created and
upgraded, every table grouped by business area with its purpose and key columns, what is kept outside the database,
and how a SaaS region gives each tenant its own schema. It is for database administrators, developers adding features
and security reviewers who need to know where sensitive data is stored. Table and column names come from
`control-room/.../Db.java` (schema versions 1 to 25), `Tenants.java` and `RegionDirectory.java`.

## Contents

1. [Supported databases](#1-supported-databases)
2. [Access layer](#2-access-layer)
3. [Schema versions and migrations](#3-schema-versions-and-migrations)
4. [Tables by area](#4-tables-by-area)
5. [Data kept outside the database](#5-data-kept-outside-the-database)
6. [Sensitive columns](#6-sensitive-columns)
7. [Schema per tenant and the region catalog](#7-schema-per-tenant-and-the-region-catalog)
8. [Conventions for changing the schema](#8-conventions-for-changing-the-schema)
9. [Related documents](#related-documents)

---

## 1. Supported databases

| Engine | Use | Notes |
| --- | --- | --- |
| Microsoft SQL Server 2019 or later | Production; required before a customer install can take a licence (PostgreSQL also accepted) | `SqlServerDialect` translates the portable SQL; SQL login or Windows sign-in (service account, gMSA) |
| PostgreSQL 14 or later | Production; the only engine for SaaS regions | Schemas per tenant |
| H2 2.2, embedded | Evaluation and tests; default without `config/ooa-db.properties` | File `controlroom.mv.db` in the data folder, PostgreSQL mode |

The settings file `config/ooa-db.properties` (`DbConfig`) names `engine` (`h2`, `sqlserver`, `postgresql`), host,
port, optional instance, database, runtime `user` and `password`, `setup.user` and `setup.password`, `tls`
(`off`/`required`), `tls.ca`, `tls.trustAnyCertificate`, `pool.max` (default 20 in the sample) and
`pool.timeoutSeconds`. Passwords are stored as `enc:v1:` values encrypted with the vault master key, or as
`env:VARIABLE`; a clear-text password is refused at start.

Two accounts are used: a **setup** account that creates and upgrades the schema (`ooa db init`, `migrate`, `copy`)
and a **runtime** account with data read/write rights only.

## 2. Access layer

`Db` is a small JDBC layer with no ORM:

- a connection pool (`borrow`/`giveBack`, validity check, `pool.max`);
- `tx(work)` for transactions; nested calls join the outer transaction; any exception rolls back;
- `query`, `one`, `update` with `?` placeholders only (enforced by `ArchitectureTest`);
- SQL states starting with `23` become `CR.CONFLICT`; other errors `CR.DB_ERROR`;
- timestamps come back as ISO-8601 text, CLOBs as strings, column names in lower case;
- a **change counter**: writes that the console shows (not heartbeats, sessions, settings, cluster or licence-usage
  bookkeeping) wake the `/api/changes` long poll;
- `inSchema(name, poolMax)` opens a pool bound to another schema (PostgreSQL and H2), creating it when missing;
  `dropSchema(name)` removes one; schema names must match `^[a-z][a-z0-9_]{0,62}$`.

`SqlServerDialect` rewrites statements for SQL Server: `TRUE`/`FALSE` to `1`/`0`, `LIMIT`/`OFFSET` to
`OFFSET … FETCH` or `TOP`, text types to Unicode, booleans to `BIT`, and brackets the reserved column name
`external`. Parameter order is adjusted when the rewrite moves them.

## 3. Schema versions and migrations

- The schema is a list of arrays `SCHEMA_V1` … `SCHEMA_V24` in `Db.java`; `Db.LATEST = 24`.
- The applied version is stored in `schema_version`. At start the missing versions are applied in order.
- H2 upgrades itself. SQL Server and PostgreSQL stop with `CR.DB_UPGRADE_NEEDED` until `ooa db migrate` runs with the
  setup account.
- A database at a higher version than the program stops with `CR.DB_NEWER`.
- `ooa db script --engine sqlserver` prints the full DDL for a DBA who prefers to create it by hand.

| Version | Added |
| --- | --- |
| 1 | users, sessions, audit, bots, bot_versions, devices, registration_keys, runs, run_events, schedules, triggers, lockers, credentials, global_values |
| 2 | settings, roles, api_keys, device_pools, queues, queue_items, model_connections, holiday_calendars, toolkit_settings; run callback, priority, queue item; schedule calendars and pools; trigger config and status; minutes saved; user e-mail |
| 3 | external vault links on lockers, ai_calls, workflow_runs, human_tasks, users.sso_subject |
| 4 | repo_folders, folder_permissions, soft delete of agents, bot_labels, user_devices, run_as and run_mode on runs, work_item_models, queue model, queue_members |
| 5 | teams, team_members, locker managers and participants, credential_meta, credential_user_values, audit and run indexes |
| 6 | run-as for schedules and triggers, workflow reference, code_policy, code_analysis, api_tasks |
| 7 | repo_files, credential attribute details, user_roles, user name details, changeable shared values and user_global_values, runner log level and type, model connection roles and type, prompt_skills, prompt_skill_versions |
| 8 | connections (saved connections) |
| 9 | licenses, license_assignments |
| 10 | runner screen state and after-run action |
| 11 | two-step sign-in columns on users |
| 12 | production_requests |
| 13 | runner build and update request |
| 14 | temporary runners, runner secret rotation |
| 15 | toolkits each runner has |
| 16 | audit chain algorithm |
| 17 | password history and last change |
| 18 | cluster_lease, cluster_nodes, auth_pending |
| 19 | license_usage; model connection budgets and limits; ai_calls.connection |
| 20 | test_sets, test_runs, test_results |
| 21 | PII analyzer and content check per model connection |
| 22 | kpi_values, dashboards |
| 23 | toolkit_publishers, custom_toolkits |
| 24 | defer_until on queue_items; missed_runs and overlap on schedules |
| 25 | Looking after runners: nickname, description, maintenance, CPU and memory use and limits, logs and screen requests on devices; runner_files; owners and users (roles) on device_pools |
| 26 | alert_rules, alerts |
| 27 | policies given to folders (code analysis rules and AI) |
| 28 | savings for Business: an agent's own cost of an hour |
| 29 | dashboards e-mailed on a schedule |
| 30 | accounts from a directory (LDAP or SCIM) |
| 31 | SCIM provisioning: identity providers' tokens (hashes) |
| 32 | a type the server checks on shared global values |
| 33 | docflow_mail (how far each Document Automation inbox was read) |
| 34 | expires on credential_meta (credential expiry, gap G30) |
| 35 | encrypt_data on queues; tags, error_kind and unique_ref on queue_items, with a unique index per queue (gap G31) |
| 36 | environment_locks (named locks one run holds at a time, gap G33) |
| 37 | weekend on holiday_calendars (business calendars for working-day steps, gap G34) |
| 38 | timing_rule on schedules (monthly and cron schedules, gap G35) |
| 39 | run_waits (suspended runs of long-running agents and what they wait for, gap G36) |
| 40 | event_subscriptions (where One CommandCenter posts its events, gap G38) |
| 41 | ideas (automation ideas: suggested, voted, assessed, gap G65) |
| 42 | entities, entity_records, buckets (business data store, gap G66) |
| 43 | apps, app_runs (low-code apps, gap G67) |
| 44 | app_embeds (apps shown inside other sites, gap G68) |
| 45 | chat_sessions, chat_runs (One Chat's conversations and the runs they started; numbered 25 on the One Chat branch) |
| 54 | ai_model_aliases; region, prices, currency and retirement date on model_connections; caller, document_id, process_id, pages and cost on ai_calls (the AI gateway, 1 Dec 2026) |
| 55 | alias on ai_calls: the model name a service asked the AI gateway for, so Model names shows calls, tokens and cost per name (console screens, 1 Dec 2026) |

## 4. Tables by area

### 4.1 People and access

| Table | Purpose | Key columns |
| --- | --- | --- |
| `users` | People who sign in | `id`, `username` (unique), `display_name`, `first_name`, `last_name`, `email`, `password_hash` (PBKDF2), `role`, `enabled`, `must_change`, `failed`, `locked_until`, `last_login`, `sso_subject`, `mfa_enabled`, `mfa_secret` (vault-encrypted), `mfa_recovery` (hashes), `mfa_last_step`, `password_history`, `password_changed` |
| `user_roles` | Further roles per person | `username`, `role` |
| `sessions` | Signed-in sessions | `token_hash` (SHA-256), `user_id`, `created`, `expires`, `ip` |
| `roles` | Custom roles | `name`, `description`, `permissions` |
| `api_keys` | Personal API keys (`ooak_…`) | `id`, `user_id`, `name`, `key_hash` (unique), `expires`, `last_used` |
| `teams`, `team_members` | Teams with members and leads | `team_id`, `username`, `team_role` |
| `auth_pending` | Sign-ins in progress shared by nodes | `token` (kind:token), `kind`, `data`, `expires` |

### 4.2 Agent Repository

| Table | Purpose | Key columns |
| --- | --- | --- |
| `bots` | One row per agent, workflow or form | `path` (PK, for example `Finance/Pay.flow.json`), `bot_id` (unique), `name`, `latest_version`, `production_version`, `locked_by`, `locked_at`, `minutes_saved`, `deleted_at`, `deleted_by`, `updated_by` |
| `bot_versions` | Every checked-in version | `path`, `version`, `content` (JSON), `sha256`, `comment`, `author`, `created` |
| `bot_labels` | Named version pointers | `path`, `label`, `version` |
| `repo_folders` | Folders | `path`, `description` |
| `folder_permissions` | Access per folder | `folder`, `principal` (`role:`, `team:`, `user:`), `access` (view, run, edit, manage) |
| `repo_files` | Non-agent files | `path`, `size`, `sha256`, `content_type`, `version`, `updated_by` |
| `production_requests` | Approval before going live | `path`, `version`, `requested_by`, `status`, `decided_by`, `note` |
| `code_policy` | Code analysis rules (one row) | `json_value` |
| `code_analysis` | Report per analysed version | `path`, `version`, `errors`, `warnings`, `violations` |

### 4.3 Runners and runs

| Table | Purpose | Key columns |
| --- | --- | --- |
| `devices` | Runners | `id`, `name`, `hostname`, `os`, `agent_version`, `build`, `secret_hash`, `secret_prev_hash`, `secret_prev_until`, `secret_set`, `enabled`, `last_seen`, `log_level`, `device_type`, `session_state`, `after_run`, `lifespan` (temporary), `update_requested`, `toolkits`, `nickname`, `description`, `maintenance`, `maintenance_since`, `maintenance_by`, `cpu_pct`, `mem_pct`, `cpu_max`, `mem_max`, `logs_requested`, `screen_requested` |
| `registration_keys` | One-time runner keys | `key_hash`, `created_by`, `expires`, `used_by`, `temporary` |
| `device_pools` | Runner pools | `id`, `name`, `devices` (list), `owners` (user names), `consumers` (roles) |
| `runner_files` | The latest logs and screen picture a runner sent when asked | `device_id`, `kind` (logs, screen; key together), `taken`, `requested_by`, `error`, `content` |
| `environment_locks` | Environment locks: a named lock one run holds at a time. Taken with one INSERT (fails on the key when held) or one conditional UPDATE (only when held by the same run, past its lease, or its run is no longer running); given back when the run ends | `lock_key` (the name in lower case; key), `name`, `run_id`, `device_id`, `device_name`, `bot_path`, `held_by`, `acquired`, `expires` (the lease), `note` |
| `event_subscriptions` | Event subscriptions (Manage > Event subscriptions): an address that gets One CommandCenter's events (runs, work items, runners, alerts, audit entries, run log lines) as signed JSON or in Splunk's collector format. The secret is encrypted with the vault's key (bound to the row's id) and never returned after it is made; `failures` counts deliveries that failed in a row. The metrics token for `GET /metrics` is not here: it is a hash in `settings` (`metrics_token_hash`) | `id`, `name`, `url`, `events` (comma list; a type may end in `*`), `format` (`json`, `splunk`), `secret`, `enabled`, `filters` (folder or agent path prefixes), `last_status`, `last_error`, `last_delivery`, `failures`, `created`, `created_by` |
| `user_devices` | Each run-as user's default runner | `username`, `device_id` |
| `runs` | Every run | `id`, `bot_path`, `version`, `device_id`, `status` (queued, running, suspended, success, failed, stopped), `inputs`, `outputs`, `error`, `requested_by`, `run_as`, `run_mode`, `source`, `priority`, `queue_item_id`, `callback_url`, `cancel_requested`, `pause_requested`, `created`, `started`, `finished`, `duration_ms`, `steps` |
| `run_events` | Event stream per run | `run_id`, `seq`, `event` (JSON, cut at 19,000 characters) |
| `run_waits` | Long-running agents (G36): what a suspended run waits for, and the run that carried it on. A run in status `suspended` has one row with `step_id` set; a callback URL made before the wait has a row without it. The clock finds due rows by (`status`, `resume_at`) and (`status`, `timeout_at`); ending a wait is one conditional UPDATE (`status = 'waiting'`), so one node resumes it once | `id`, `run_id`, `bot_path`, `version`, `step_id` (the step to start the next run at), `saved_values` (the agent's variables as JSON, at most 1,000,000 characters; no credentials, window, element, image or binary values), `kind` (time, task, queue_item, callback, job), `ref` (the time, task, work item, run or callback id), `token_hash` (SHA-256 of a callback URL's token; the token is never kept), `resume_at` (when the wait is over: the time, or when the task, item, run or callback came), `timeout_at`, `status` (waiting, resumed, timed_out, cancelled), `resumed_run_id`, `payload` (what ended the wait, at most 100,000 characters), `created`, `created_by`, `run_as`, `device_id`, `pool_id`, `finished` |

### 4.4 Automation

| Table | Purpose | Key columns |
| --- | --- | --- |
| `schedules` | Timed starts (`kind` every, daily, weekly, monthly or cron; `timing_rule` holds the monthly days or the cron expression; the API calls it rule) | `kind`, `every_minutes`, `at_time`, `days`, `timing_rule`, `time_zone`, `holiday_calendar`, `device_id`, `pool_id`, `run_as`, `missed_runs`, `overlap`, `inputs`, `next_run`, `last_run`, `enabled` |
| `holiday_calendars` | Business calendars: dates schedules skip; with the weekend, the days agents' working-day steps (ooa.datetime) skip | `name`, `dates` (comma list of yyyy-MM-dd), `weekend` (comma list of MON..SUN; empty or null is SAT,SUN, NONE is no weekend), `updated`, `updated_by` |
| `triggers` | Event starts | `kind`, `device_id`, `folder`, `pattern`, `config` (JSON, vault references only), `secret_hash` (webhooks), `run_as`, `last_fired`, `fire_count`, `last_error`, `last_hash` (cursor) |
| `queues` | Work queues | `bot_path`, `pool_id`, `run_as`, `sla_minutes`, `max_attempts`, `processing`, `model_id` |
| `queue_items` | Work items | `queue_id`, `reference`, `data`, `status`, `priority`, `attempts`, `run_id`, `device_id`, `defer_until`, `error`, `result` |
| `work_item_models` | Typed item fields | `name`, `fields` |
| `queue_members` | Queue roles | `queue_id`, `principal`, `member_role` (owner, participant, consumer) |
| `workflow_runs` | Workflow instances; a parallel branch or sub-workflow is a run under its parent (schema 51) | `path`, `version`, `status`, `stage`, `data`, `history`, `reference`, `started_by`, `error`, `parent_id`, `branch`, `wake_at` |
| `human_tasks` | Task inbox | `workflow_run_id`, `stage`, `kind`, `title`, `form`, `data`, `assignee`, `status`, `claimed_by`, `outcome`, `result`, `due`, `completed_by`, `escalated` |
| `api_tasks` | Agents behind a URL | `bot_path`, `device_id`, `pool_id`, `token_hash`, `timeout_seconds`, `enabled`, `calls`, `last_used` |

### 4.5 Vault, values and connections

| Table | Purpose | Key columns |
| --- | --- | --- |
| `lockers` | Vault folders | `name`, `owners`, `managers`, `participants`, `consumers`, `external` (link config), `external_secret` (vault-encrypted sign-in secret) |
| `credentials` | Shared Global values | `locker`, `name`, `attribute`, `ciphertext` (AES-256-GCM, bound to `locker/name/attribute`) |
| `credential_meta` | Credential details | `owner`, `description`, `user_attributes`, `attributes_info` (masked, password fields only) |
| `credential_user_values` | Each person's own value | `locker`, `name`, `attribute`, `username`, `ciphertext` |
| `global_values` | Shared Global values | `name`, `json_value`, `changeable` |
| `user_global_values` | A person's own shared value | `name`, `username`, `json_value` |
| `connections` | Saved connections for toolkits | `name`, `package`, `json_values`, `json_credentials` (vault references) |
| `settings` | Settings, plus internal keys such as `audit_chain_key` (vault-encrypted) | `name`, `json_value` |
| `toolkit_settings` | Toolkits switched on or off | `id`, `enabled` |
| `toolkit_publishers` | Trusted publishers for custom toolkits | `publisher`, `public_key` |
| `custom_toolkits` | Uploaded signed jars | `toolkit_id`, `version` (unique together), `publisher`, `sha256`, `size_bytes` |

### 4.6 AI

| Table | Purpose | Key columns |
| --- | --- | --- |
| `model_connections` | Central model connections | `name`, `provider`, `model`, `base_url`, `key_ref` (vault reference), `allowed_roles`, `model_type`, `monthly_tokens`, `calls_per_minute`, `calls_per_run`, `pii_analyzer_url`, `content_check`, `region`, `price_in_per_1k`, `price_out_per_1k`, `currency`, `retires_on` |
| `ai_model_aliases` | Names services ask the AI gateway for | `alias`, `connection`, `fallbacks` (JSON list), `description`, `updated`, `updated_by` |
| `ai_calls` | Governance record per model call | `run_id`, `bot_path`, `requested_by`, `ts`, `purpose`, `provider`, `model`, `connection`, `input_tokens`, `output_tokens`, `latency_ms`, `masked`, `tool_calls`, `prompt_sha256` (never the prompt); through the AI gateway also `caller`, `document_id`, `process_id`, `pages`, `cost` |
| `prompt_skills`, `prompt_skill_versions` | Prompt Skills with history | `name`, `definition`, `version`, `shared`, `template`, `owner` |

### 4.7 Oversight, licensing and operations

| Table | Purpose | Key columns |
| --- | --- | --- |
| `audit` | Append-only audit chain | `seq`, `ts`, `actor`, `action`, `object_type`, `object_id`, `details`, `result`, `ip`, `prev_hash`, `hash`, `alg` (null = SHA-256, `h1` = HMAC-SHA256) |
| `licenses` | Installed licence files | `id`, `content`, `customer`, `expires`, `active` |
| `license_assignments` | Seats held | `principal_type`, `principal`, `license_type` |
| `license_usage` | Daily seat use | `snap_day`, `license_type`, `used`, `total` |
| `kpi_values` | Business KPIs from runs | `run_id`, `bot_path`, `name`, `num`, `text_value`, `ts` |
| `dashboards` | Dashboards | `owner`, `shared_with`, `widgets` |
| `cluster_lease`, `cluster_nodes` | Several nodes | `holder`, `expires`; `node_id`, `last_seen`, `leader_since` |
| `schema_version` | Applied schema version | – |

## 5. Data kept outside the database

| Item | Where | Notes |
| --- | --- | --- |
| Vault master key | `OOA_MASTER_KEY`, a key source (`OOA_MASTER_KEY_SOURCE`) or `master.key` in the data folder | Never in the database or in backups |
| Repository file contents and custom toolkit jars | `repo-files/<sha256>` (or the shared `repo_files_folder`) | The database keeps the metadata |
| Database and HTTPS settings | `config/ooa-db.properties`, `config/ooa-tls.properties` | Secrets as `enc:` values |
| Audit checkpoints and archive | `audit-checkpoints.log`, `audit-archive/*.jsonl.gz` | Compared by Verify integrity |
| Backups | `backups/` or `backup_folder` | Zip of all tables (JSON lines), repository files, configuration and a manifest; vault values stay encrypted |
| Git working copy | `git-sync/` | Mirror only |
| SaaS tenant folders | `DATA/tenants/<id>` | Shared storage in a multi-node region |

## 6. Sensitive columns

| Column | Protection |
| --- | --- |
| `users.password_hash`, `password_history` | PBKDF2-HMAC-SHA256, 210,000 iterations, random salt |
| `sessions.token_hash`, `api_keys.key_hash`, `devices.secret_hash`, `registration_keys.key_hash`, `api_tasks.token_hash`, `triggers.secret_hash` | SHA-256 only; the value is shown once |
| `credentials.ciphertext`, `credential_user_values.ciphertext`, `lockers.external_secret`, `users.mfa_secret`, the audit key in `settings` | AES-256-GCM with the vault key, bound to their location |
| `users.mfa_recovery` | SHA-256 hashes |
| `ai_calls` | Only a SHA-256 fingerprint of the prompt; tokens and masking counts |
| `runs.inputs`, `runs.outputs`, `run_events.event` | Credentials are never stored here; secret values are masked in events |

## 7. Schema per tenant and the region catalog

A SaaS region uses one PostgreSQL database:

| Schema | Content |
| --- | --- |
| `ooa_catalog` | `tenants` (`id`, `slug` unique, `name`, `status` active/suspended, `region`, `admin_email`, `seats`, `key_ciphertext` (the tenant's vault key encrypted with the region's master key), timestamps) and `shared_templates` (`name`, `category`, `tenant_id`, `publisher`, `bundle`, `status` pending/approved/rejected, review fields) |
| `t_<tenant id>` | The full One CommandCenter schema above, one per tenant |

Each tenant's `Db` is bound to its own schema with a small pool (up to 3 connections, closed after 10 idle minutes).
Because every query of a tenant runs inside its own schema, a missing filter cannot return another tenant's rows.
Deleting a tenant drops its schema with `CASCADE`. SQL Server is not supported for tenants (`CR.DB_CONFIG`).

The optional **directory** service has its own small database with one table `directory` (`slug`, `region`,
`created`) and no customer data.

## 8. Conventions for changing the schema

- Add a new `SCHEMA_Vn` array and raise `Db.LATEST`; never edit a version that may already be applied.
- Write portable SQL (PostgreSQL style); check that `SqlServerDialect` covers it.
- Use `?` placeholders; never concatenate values into SQL.
- Store secrets encrypted with the vault, or as hashes; never in clear text.
- Run One CommandCenter tests on SQL Server and PostgreSQL with `-Pooa.test.db=...` as well as on H2.

## Related documents

- [README.md](README.md)
- [01-system-overview.md](01-system-overview.md)
- [02-components-and-modules.md](02-components-and-modules.md)
- [03-agent-model-and-runner.md](03-agent-model-and-runner.md)
- [04-command-center-internals.md](04-command-center-internals.md)
- [06-security-architecture.md](06-security-architecture.md)
- [07-toolkit-architecture.md](07-toolkit-architecture.md)
- [08-ai-architecture.md](08-ai-architecture.md)
- [09-multi-tenant-saas-and-regions.md](09-multi-tenant-saas-and-regions.md)
- [10-extensibility-and-integration.md](10-extensibility-and-integration.md)
- Operations guide for the database: [../DATABASE.md](../infrastructure/05-databases.md)
