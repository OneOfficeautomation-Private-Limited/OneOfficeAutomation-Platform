# Upgrade review: Manage (People, Security, Connections, Shared data, Agent ToolKits, Platform), 22 Dec 2026

The Manage section has 19 pages in six groups. Each finding was read in the code on branch run/upgrades-2 (file and line in
the working notes of the review, kept with the build). Items marked * were checked twice, the second time by hand.
Tags: S security, L lost work or data, D defect, U usability or scale, T tests missing. The bar for lists is the one the
Run pages now meet: server paging, sort and search, filters kept in the address, bulk actions, CSV.

Capability gaps come from the public documentation of enterprise automation control rooms (offline copy), described in
our own words.

## 0. The ones that matter most
- P1*, P2*: anyone given "manage users" in a custom role can make themselves an administrator, or take over an admin
  account through a password reset (the temporary password is shown to them).
- V1*: anyone who may change a credential (folder owners and managers, every vault administrator) can untick Masked on a
  password and then read it with Show.
- CN1*, CN3*: a model connection or outside tool can name any vault secret, and the server then sends it to an address of
  the saver's choosing; the saver's own vault access is never checked on save.
- K1*, K2*: an uploaded toolkit's code runs on the server before its signature is checked, and the signature does not
  cover the whole jar.
- PL1*, CN2*, SD1*: settings and model connections can be read by anyone signed in; the data store ignores folder limits
  for people.
- V2*: a key rotation that fails half-way leaves every secret unreadable.

## 1. People (Users, Roles, Teams, Run-as grants)
| # | Tag | Finding | Fix |
|---|---|---|---|
| P1* | S | "Manage users" lets a custom-role holder create an admin, set their own role to admin, add further roles to themselves and add any permission to a role they hold. Only the console greys out the own role. | Only admins give or take admin or edit roles; others may assign only roles within their own permissions; no changes to your own roles. |
| P2* | S | A user manager can reset an admin's password (and sees the temporary one), reset their two-step sign-in and unlock them; the person is not told. | Acting on someone with more rights than you needs an admin; reason required; mail the person on reset. |
| P3* | S | Last-admin lockout: delete has no last-admin check; directory pushes can demote or disable the last admin; the admin count is read without a lock. | Enforce "one enabled admin" in delete and directory sync, inside the transaction. |
| P4* | S | Deleting a user, team or role leaves run-as grants and folder, queue and vault rules naming it; a new user, team or role with the same name gets that access back. | Remove or refuse on every rule naming the principal; add run-as grants to the team's "used in". |
| P5 | S | "Run agents as anyone" follows "manage users", not admin; the page says only admins may. | Admin or an explicit permission; page text to match. |
| P6 | D | Directory-provisioned people get role and enabled recalculated on every push, silently undoing console changes; the list does not show the source. | Source column; lock or warn on directory-owned fields. |
| P7 | L | Create role with an existing custom role's name overwrites its permissions. | Separate create that refuses an existing name; edits carry the version they started from. |
| P8 | L | Team members are saved as a whole list; two editors at once lose each other's changes. | Send adds and removes, or refuse a stale save. |
| P9 | U | Users list loads every user, filters in the browser; the server stops at 1000, so later people vanish from list, counts, CSV, bulk and pickers. | Server page call (search, filters incl. locked, sort, total) as on Schedules; server CSV. |
| P10 | U | No CSV import of users; bulk bar only enables, disables, deletes. | Import with preview and per-row errors; bulk set role, add role, add to team. |
| P11 | U | One permission covers people, roles, teams, run-as and install id; a helpdesk "unlock only" role cannot be built. | Split into create/edit/delete people, manage roles, reset/unlock; map the old one on upgrade. |
| P12 | U | Teams page: one query per team, "used in" scans every vault folder per team; search not in the address. | Grouped counts; `useListState`. |
| P13 | T | No page tests for Users, Roles, Teams, Run-as; 3 server tests; nothing for P1-P4, P7. | Tests for each. |

## 2. Security (Credential vault, Policies, Audit trail)
| # | Tag | Finding | Fix |
|---|---|---|---|
| V1* | S | Untick Masked, save, press Show: any credential changer reads the password. The audit says only "attributes_info changed". | Masked is one-way once a value is set (unmasking clears it); record was/now per attribute; fresh sign-in before Show. |
| V2* | D/L | Rotation commits the re-encrypted database before the config files; if a file fails, the new key is never adopted and all secrets stop decrypting; the message says the old key still works. | Prepare config files first, swap after commit, or adopt and explain; fix the message. |
| V3 | D | Rotation misses the document-service token; several writers encrypt without the vault lock, so values saved during rotation are lost. | Re-encrypt hooks modules register; every encrypt-and-store takes the lock. |
| V4* | S | A company-vault link saved with a blank secret keeps the stored secret even when the address changes; it is then sent to the new server. | Ask for the secret again when provider, address or user changes; audit old and new address. |
| V5 | S | A folder linked to a company vault passes any secret name the service account can read. | Allowed names or prefix per folder. |
| V6 | L | Deleting a credential never checks where it is used; no reason, no restore; bulk delete is one call per row. | Where used; reason; restorable for N days; server bulk delete. |
| V7 | U | Vault list loaded whole (every folder, credential, extra queries each); filters in the browser. | Paged server list; `useListState`. |
| V8 | U/S | Expiry is display-only: no reminders, expired values still given to runs; no disabled flag; no change notices. | Daily expiry notice; optional refuse-expired; disabled flag; notices to users. |
| V9 | T | No tests for members/folder delete rules, unmask-and-read, company-vault address change, failed rotation, writes during rotation. | Tests for each. |
| PO1* | S/L | Renaming or moving a folder does not update policy folder lists: the folder silently loses its AI guardrails and code-analysis policy. | Rename hook rewrites policy folders in the same step; warn on policies naming missing folders. |
| PO2 | D | "What it stopped" counts masked AI data past the end date; scans every failed run in Java. | End-time condition; filter in SQL. |
| PO3 | D | "One policy per folder" and unique name are checked without a transaction; no folder validation, no versions, filters not in the address. | Unique policy-folder table; validate; versions with restore; `useListState`. |
| AU1* | S | The From address is stored but not in the record's hash, so it can be edited unnoticed. | New chain version including every column; old entries verified the old way. |
| AU2 | D/S | With several server nodes, two can take the same sequence number; the second action's audit record is lost and the user sees an error. | Allocate the number under a database lock; retry on clash. |
| AU3 | D | CSV export pages by offset on a newest-first list: records written meanwhile give duplicates or gaps; silently stops at 50,000. | Page by sequence number from a fixed top; stream; say when cut. |
| AU4 | S/U | Export and Check history need only view; Check history loads the whole table into memory; the Who filter knows only loaded pages. | Separate export permission; verify in chunks from the last checkpoint; server list of people. |

## 3. Connections (App connections, Model connections, Model names, Outside tools)
| # | Tag | Finding | Fix |
|---|---|---|---|
| CN1* | S | A model connection's key may name any vault secret; save checks only its shape; the gateway reads it with system rights and sends it to the endpoint (not checked on premises). | Saver must have use of the key's folder (as Test does), re-checked when endpoint or key changes; confirm a host change; optional on-premises allow-list. |
| CN2* | S | Model connections (endpoints, key references, budgets, usage) and model names can be read by anyone signed in. | View permission separate from manage; hide key and endpoints from viewers. |
| CN3* | S | Outside tools: save accepts any token reference and a new address without the saver's vault check; runs send the token there. | Vault check on save; confirm address change and force a new test; audit old address. |
| CN4 | D | App connections turn request headers into "[object Object]" and save that back. | Name/value rows; keep untouched values. |
| CN5 | S | App connection headers (may hold API keys) are plain settings shown to the read-only viewer role. | Vault reference per header; hide values from non-managers. |
| CN6 | L | Deleting a model connection checks only fallbacks, not model names, the default or agents. | Where used; refuse or typed confirm. |
| CN7 | S/L | Deleting a model name sends its callers to the default connection, possibly a cloud model in another region. | Show the default's location and region; optional refuse; an "unavailable" state. |
| CN8 | L | Renaming or deleting an outside tool breaks agents and guardrail rules that use it by name. | Fixed name, or where used and block. |
| CN9 | U | All four pages load everything and filter in the browser; model connections run one usage query per row. | Paged endpoints; `useListState`; grouped usage. |
| CN10 | U | App connections have no test or last used; outside tools can be tested only after saving. | Test before save; last used and last test result. |
| CN11 | T | No page tests for Connections and Model connections; no server test for viewer refusal or the vault check on save. | Tests for each. |

## 4. Shared data (Shared Global values, Data store)
| # | Tag | Finding | Fix |
|---|---|---|---|
| SD1* | S | Data store folder limits apply only to agents: people with data view read every entity, record and file; data edit changes them all. | Folder View/Manage checks on every call. |
| SD2 | L | Creating a shared value with an existing name overwrites it and its type. | Separate create and update. |
| SD3 | L | Changing a value's type silently deletes team and personal values that no longer fit. | Count and confirm, or refuse. |
| SD4 | L | Deleting a shared value, app connection or entity has no where-used check; deleting a missing value answers OK. | Find references in the delete prompt; not found when missing. |
| SD5 | L | No history or undo: audit keeps neither old nor new value; record deletes keep nothing. | Version rows, history in the dialog, restore. |
| SD6 | L | Renaming a data entity breaks agents that find it by name. | Fixed name, or where used and warn. |
| SD7 | D | The shared value has no size check (team and personal ones do): a large value fails as a database error. | Same limit and message. |
| SD8 | U | Data store records: every page loads up to 200,000 records into memory; search fires on every key; only "the first 200"; a bad limit is a server error. | SQL paging and filter; debounced search; pager, sort, address; CSV import/export; bulk delete. |
| SD9 | U | Shared values: no description, names unique only by case, no paging, export or import; every list returns all team values. | Description; case-insensitive uniqueness; paged list; CSV; team values on demand. |
| SD10 | T | No page test for Globals; no server tests for SD1-SD3. | Tests for each. |

## 5. Agent ToolKits
| # | Tag | Finding | Fix |
|---|---|---|---|
| K1* | S | An uploaded jar's static code runs before its signature is checked (upload and every restart). | Load without running code; check digest and signature over the raw bytes first; close the loader on failure. |
| K2* | S | The signature covers only the manifest and main class; helper classes and resources can be swapped after signing; an unreadable main class is left out quietly. | Sign every jar entry; refuse a missing main class; same on the runner. |
| K3 | S | "Used by" lists every agent path in every folder to anyone with repository view. | Filter by folder access. |
| K4 | L | A version can be deleted while agents pin it (only the last version is protected; only latest content checked). | Resolve every agent's range (latest and production); block or list and confirm. |
| K5 | L | Uploading a newer version silently makes it the default for agents with no range, even across a major version. | Keep the default until promoted; "Set default"; warn on a major jump. |
| K6 | S | Replacing a publisher key silently breaks installed versions at the next restart; the remove prompt contradicts the server. | Refuse or keep keys per version; confirm with fingerprints; alert on load failure; fix text. |
| K7 | D | Ranges are checked only against the default version, so agents pinned to an older installed one show as not satisfied. | Satisfied when any installed version meets it. |
| K8 | U | Every page load reads every agent's content; no "unused versions" view or bulk clean-up. | Usage table kept at check-in; unused filter with bulk delete (never default or latest). |
| K9 | T | One happy-path test; no page test. | Tests for K1-K4, K6 and a page test. |

## 6. Platform (Settings, Licenses, Templates, Event subscriptions)
| # | Tag | Finding | Fix |
|---|---|---|---|
| PL1* | S | GET settings has no permission check: any signed-in person reads the address allow-list, proxies, lockout and password rules, directory and sign-in settings, vault reference paths, log targets. | Require settings.manage; a small public call for what the shell needs. |
| PL2 | S | Weakening settings (two-step off, lockout 0, allow-list cleared, log forwarding cleared, private or plain-http webhooks) save in one click. | Guarded settings: confirm what it exposes, fresh sign-in, notice to other admins. |
| PL3 | U | No visible change history, revert or reset to default; no export/import between environments. | Per-setting history from the audit; revert; reset; export/import. |
| PL4 | D | Seats leak: deleting a person keeps their seats; a directory rename loses them; a new person with an old name inherits them. | Free on delete, move on rename (or key by id); free on de-provisioning. |
| PL5 | D | Seat limits can be passed by parallel requests (count then insert). | Lock while counting, or re-check after insert. |
| PL6 | U | Licence allocation loads users (max 1000) and hides disabled holders; no bulk assign. | Server-paged allocation list; show disabled holders; bulk give and take back. |
| PL7 | S | Webhook address check can be bypassed by DNS rebinding; internal receivers are all-or-nothing. | Connect to the checked address; allow-list of internal hosts. |
| PL8 | U | Webhooks: no delivery log or redelivery; in-memory queue loses events on overflow or restart. | Persistent outbox with log; redeliver; auto-pause with alert. |
| PL9 | D | Templates guesses installs by file name across the whole repository. | Use the server's install record and exact paths. |
| PL10 | D | An uploaded catalogue file overrides the online one forever; an older signed file can roll it back. | Remove option; show source and date; refuse older unless confirmed. |
| PL11 | T | No tests for settings read permission, seat freeing, parallel seats, rebinding, install detection; no page tests for Licenses, Templates, Toolkits. | Tests for each. |

## 7. Already in place (checked, not raised)
Audit trail paging, filters, hash chain, checkpoints and retention; licence file signature, install binding, expiry
warnings and usage trend; webhook secrets encrypted and shown once; delete confirms on toolkits, publishers,
subscriptions and template folders; settings search; per-user and team shared values.

## 8. Suggested order
1. Security first, server-side: P1-P5, V1, V4, CN1-CN3, CN5, SD1, K1-K3, PL1, PL2, PL7, AU1, PO1 (with tests).
2. Lost data and defects: V2, V3, P6-P8, SD2-SD7, CN4, CN6-CN8, K4-K7, PL4, PL5, PL9, PL10, AU2, AU3, PO2, PO3, V6.
3. Scale and usability: P9-P12, V7, V8, CN9, CN10, SD8, SD9, K8, PL3, PL6, PL8, AU4, V5.
4. Tests: P13, V9, CN11, SD10, K9, PL11 (written alongside each step).
