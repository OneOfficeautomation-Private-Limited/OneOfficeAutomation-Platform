# Partners and licences plan: the partners. and licenses. portals

Status (12 Dec 2026): all phases A0-A3, L0-L2 and X1 built, merged and live (section 10a). Written 11 Dec 2026 after
the owner's OK on the proposal and decisions DP1-DP4 (section 3). This plan replaces the short P11 and P12 sections of [single-sign-on-plan.md](single-sign-on-plan.md)
(sections 4a, 4b, 6), which now point here. Identity, grants and sign-in follow
[identity-contract.md](identity-contract.md); nothing here changes that contract except where section 9 says so.

## 1. The goal

Two new portals, each future-ready and built from separate modules:

- **partners.oneofficeautomation.com**: everything about partner companies, in one place. Today that lives inside
  oneofficeautomation.com (".com"): partner companies, partner users with their own login, deal registration, the
  team and the profile, and the admin's review pages. It moves out; .com keeps only the public Partners page and the
  Apply form.
- **licenses.oneofficeautomation.com**: the record of every licence issued to every end customer (direct or through a
  partner), the requests for new licences, renewals and seats, and the download of the signed licence file. Today
  licences are signed on the owner's PC and sent by hand, with no record of what went to whom.

Both are private portals (decision D11 of the single sign-on plan): people sign in with their .com account and need a
grant for the portal.

## 2. What exists today

| Where | What | Notes |
|---|---|---|
| .com database | `partner_orgs` (company, country, type, level, status, checklist, website, about, listed) | Approved partners; `listed` feeds the public directory |
| .com database | `partner_users` (org, e-mail, name, role, own password hash) | A second login beside the .com account; retired by this plan |
| .com database | `deals` (org, customer, contact, country, value, notes, status, reason, protected_until) | Deal registration |
| .com database | `leads` kind `partner` + `lead_meta` | Partner applications from the Apply form |
| .com code | `server/_lib/portal.ts` (`/api/partner/*`: login, me, team, deals, profile, accept, forgot, reset; `/api/partners/directory`), admin `/partners` and `/deals`, `src/pages/partner` | |
| .com CMS | `partners.types`, `partners.process`, `partners.benefits`, `partners.tiers` | Public page text: stays on .com |
| Product | Signed licence file `ooa-license-1` (Ed25519): id, customer, edition, features, issued, expires, grace_days, seats (developer, citizen_developer, attended_runner, unattended_runner, non-production), install_id, notes | [functional/13-licensing-and-editions.md](../functional/13-licensing-and-editions.md) |
| Owner PC | Vendor key in `%USERPROFILE%\OOA License Keys`; License Studio (`ooa license ui`), `ooa license issue` | Never on a server; never regenerated |

## 3. Decisions (11 Dec 2026)

- **DP1. Partner records move to partners.** Partner companies, their people, deals, applications under review and
  their management all move. .com keeps the public Partners page text and the Apply form; a submitted application is
  sent on to partners. The separate partner login on .com is retired: partners use their .com account.
- **DP2. Licences are signed only on the owner's PC.** The vendor key never goes on a server. licenses. holds
  requests, approvals, the register and the downloads. A new vendor command `ooa license sync` on the owner's PC
  fetches approved requests, signs them with the local key and uploads the signed files. licenses. checks every file
  against the public key before anyone can download it.
- **DP3. Partners may request licences for their own customers.** The owner's team approves each request. A partner
  sees only its own customers.
- **DP4. No payments in this plan.** Commissions and incentives are records and statements only. Each module has a
  named place to connect billing later (section 10).

## 4. Rules for both portals (the extra-modular rule)

- Own repository, own database, own deploy, own PM2 app, built on portal-core like Store and Support (copied from
  Store; portal-core stays byte-identical across the portal repos).
- **Every feature is a module** under `src/modules/<name>/` with: its own switch (`<NAME>=off` in the settings file,
  read through portal-core config), its own tables (made by its own migrations, prefixed with the module name), its
  own routes, its own tests, and a `contract.md` naming what it offers to other modules.
- Modules talk to each other only through the portal-core event bus (`events.emit('deal.approved', …)`) or a small
  interface listed in the other module's `contract.md`. A test fails if a module imports another module's files.
- A module that is off: its menu entries, routes and jobs disappear; its data stays.
- Every change writes to the portal's audit log (who, what, before, after). Every list exports to CSV.
- Settings that differ by country or customer are data with an "Other" choice, never hard-coded (global first).
- Sign-in: `SSO=on`, `SSO_PRIVATE=on`, break-glass `/local-signin` (as Store and Support). Role from the grant
  (Member or Admin); finer roles stay inside the portal.

## 5. partners. portal

Repository `OneOfficeAutomation-Partners`, database `ooa_partners`, port 3103, PM2 `ooa-portal-partners`.

### 5.1 Who uses it

| Person | Grant on .com | Inside partners. |
|---|---|---|
| Owner's partner team | `partners` Admin | Staff roles: partner manager, channel sales, finance, read-only |
| A partner's lead contact | `partners` Member + `ooa_partner_org` | Partner admin of their company |
| A partner's people | `partners` Member + `ooa_partner_org` | Partner roles: admin, sales, technical, finance |

The partner company comes from the `ooa_partner_org` claim (identity contract section 5). A person without it, and
without a staff role, sees the no-access page.

### 5.2 Modules

| # | Module | What it does | Tables (own) | Switch |
|---|---|---|---|---|
| 1 | `orgs` | Partner company profile: legal name, type, level, regions, website, about, logo, listing in the public directory, status (applied, onboarding, active, suspended, ended) | `orgs_companies`, `orgs_addresses` | `ORGS` |
| 2 | `team` | People of each partner and their partner roles; invite by e-mail (creates or links a .com account, sets the grant and `ooa_partner_org` through .com's admin API); remove | `team_members`, `team_invites` | `TEAM` |
| 3 | `onboarding` | Applications from .com's Apply form, review, checklist, agreement acceptance (text and version recorded), starting level; approval activates the company and invites its lead contact | `onboarding_applications`, `onboarding_checklists`, `onboarding_agreements` | `ONBOARDING` |
| 4 | `deals` | Deal registration: clash check (same customer domain or name, open deals), approve or decline with a reason, protection period, stages, expiry reminders, convert to customer | `deals_deals`, `deals_stage_history` | `DEALS` |
| 5 | `customers` | The end customers each partner looks after (name, country, contacts); the shared list for licenses. (section 7) | `customers_links` | `CUSTOMERS` |
| 6 | `levels` | Level rules (targets, certified people, deals won), yearly review with history; levels and names are data | `levels_rules`, `levels_reviews` | `LEVELS` |
| 7 | `incentives` | Commission and marketing-fund records, claims with approval, statements per period (no payment, DP4) | `incentives_entries`, `incentives_claims`, `incentives_statements` | `INCENTIVES` |
| 8 | `enablement` | Courses (links to docs.), certifications with expiry per person, counts feed `levels` | `enablement_courses`, `enablement_certificates` | `ENABLEMENT` |
| 9 | `library` | Sales kits, logos, price lists: files with versions, visible by level and partner type | `library_files`, `library_versions` | `LIBRARY` |
| 10 | `news` | Announcements to partners (by level, type, region) and requests to the partner team | `news_posts`, `news_requests` | `NEWS` |
| 11 | `compliance` | Agreements, tax and registration documents with expiry dates and reminders | `compliance_documents` | `COMPLIANCE` |
| 12 | `reports` | Dashboards and CSV for staff and partner admins: pipeline, deals won, certifications, levels | none (reads through module interfaces) | `REPORTS` |
| 13 | `integrations` | Outgoing webhooks (deal approved, company activated, level changed) and a read API with keys, for a CRM later | `integrations_hooks`, `integrations_keys`, `integrations_deliveries` | `INTEGRATIONS` (off by default) |

### 5.3 Moving from .com

1. partners. modules 1-5 are live and tested with sample data.
2. A one-time export on .com (`scripts/partners-export.mjs`, run as deploy) writes `partner_orgs`, `partner_users`,
   `deals` and open partner `leads` to a JSON file; `scripts/partners-import.mjs` on partners. reads it. Counts and
   a checksum are compared; the import can run twice without making duplicates.
3. For each partner user, .com gets (or links) a .com account with the `partners` grant and `ooa_partner_org`; each
   person receives an e-mail explaining the new sign-in. Their old partner password stops working.
4. .com: `/partner` and `/partner/login` redirect (301) to partners.; the admin's `/partners` and `/deals` pages
   become read-only with a link to partners. for 30 days, then are removed. The tables stay for 30 days, then are
   archived with a backup and dropped (owner's OK at that time).
5. The public directory on .com (`/api/partners/directory`) reads listed partners from partners. (section 7) instead
   of its own table.
6. The Apply form on .com posts the application on to partners. (`onboarding`); .com keeps the lead record for its
   own pipeline.

## 6. licenses. portal

Repository `OneOfficeAutomation-Licenses`, database `ooa_licenses`, port 3104, PM2 `ooa-portal-licenses`.

### 6.1 Who uses it

| Person | Inside licenses. |
|---|---|
| Owner's licence team (Admin grant) | Staff roles: licence manager (approves), support (reads), finance (reads, exports) |
| A customer's people (Member grant, linked to a customer account) | See their licences and installations, download files, ask for renewals or seats |
| A partner's people (Member grant with `ooa_partner_org`) | See the licences of their own customers, request on their behalf (DP3) |

### 6.2 Modules

| # | Module | What it does | Tables (own) | Switch |
|---|---|---|---|---|
| 1 | `accounts` | End-customer accounts: legal name, country, contacts (linked to .com accounts by e-mail), the partner that looks after them (if any), installations (install ids, environment: production or non-production) | `accounts_customers`, `accounts_contacts`, `accounts_installs` | `ACCOUNTS` |
| 2 | `register` | Every licence: id, customer, edition, features, seats by type, issued, expires, grace days, install id, notes, the signed file, its checksum, who requested and approved it; versions (renewals, more seats) and "replaced by" links | `register_licences`, `register_files` | `REGISTER` |
| 3 | `requests` | New licence, renewal, more seats, trial extension, edition change. Raised by a customer, a partner or staff; approval by a licence manager (two-person approval optional per request type); comments; states requested, approved, signed, delivered, declined | `requests_requests`, `requests_comments` | `REQUESTS` |
| 4 | `signing` | The signing bridge (section 6.3): a queue of approved requests for the owner's PC, upload of signed files, the public-key check, matching each file to its request | `signing_queue`, `signing_devices` | `SIGNING` |
| 5 | `delivery` | Download of the `.lic` file (signed-in, logged), e-mail as fallback, SHA-256 checksum shown; "how to install" text per edition | `delivery_downloads` | `DELIVERY` |
| 6 | `reminders` | E-mails 30 and 7 days before expiry and during grace, to customer contacts and their partner, matching the product's own warnings; settings per customer | `reminders_sent`, `reminders_settings` | `REMINDERS` |
| 7 | `partnerview` | A partner's view: their customers' licences and requests, request on behalf (reads `ooa_partner_org`; customer links from section 7) | none | `PARTNERVIEW` |
| 8 | `usage` | Later: customers upload the usage export from Manage > Licenses; staff compare seats in use with seats licensed | `usage_reports` | `USAGE` (off) |
| 9 | `reports` | Dashboards and CSV: licences by edition, seats by type, expiring soon, renewals, by partner and country | none | `REPORTS` |
| 10 | `integrations` | Outgoing webhooks (request approved, licence delivered, licence expiring) and a read API with keys; the place for billing and SaaS subscription seats later | `integrations_hooks`, `integrations_keys`, `integrations_deliveries` | `INTEGRATIONS` (off) |

### 6.3 The signing bridge (DP2)

- New vendor-only command in the Platform repo (module `vendor-tools`, never in the customer build):
  `ooa license sync --portal https://licenses.oneofficeautomation.com --key "%USERPROFILE%\OOA License Keys\private.key"`.
- The PC signs in to licenses. with a **device key** (a per-PC key pair registered once by the owner in `signing`;
  the portal stores only its public half). No password or vendor key leaves the PC.
- `sync` downloads approved requests, shows each one (customer, edition, seats, dates, install id) and asks for a
  yes per request (or `--yes` for all), signs them locally with the existing `issue` code, and uploads each file.
- licenses. checks every upload: the signature against the product's public key (`License.VENDOR_PUBLIC_KEY`), and
  that every field matches the approved request. A file that does not match is refused and logged.
- License Studio gets the same "Sync with licenses portal" button later.
- If the bridge is not used, the owner can still issue on the PC by hand and upload the file in `register`; the same
  checks apply.

### 6.4 What cannot be done (offline licences)

A licence file that has been delivered cannot be switched off remotely: the product checks it offline (decision C8).
`register` can only mark it replaced or withdrawn for the record; the next licence for that install replaces it in
the product. A future online check would be a new product decision, not part of this plan.

## 7. Between the two portals and .com

| From | To | What | How |
|---|---|---|---|
| .com Apply form | partners. `onboarding` | New application | Server-to-server POST with a service key (below) |
| partners. `orgs` | .com directory | Listed partners (name, type, level, country, website, logo) | .com reads a public JSON list from partners., cached 1 hour |
| partners. `team` | .com identity | Invite: grant `partners`, set partner company | .com admin API with a service key; .com puts the company in `ooa_partner_org` |
| licenses. `accounts` | partners. `customers` | A partner's customers and their licence summary | partners. reads from licenses. with a service key, filtered by partner company |
| partners. `deals` (won) | licenses. `requests` | Optional: a won deal starts a licence request | Event to webhook, off by default |

**Service keys**: each pair of services has its own random key, stored only in the two settings files on the server
(never in a repository), sent as `Authorization: Bearer`, checked in constant time, rotated together. Later this can
become the OAuth client-credentials grant on .com (an addition to the identity contract, v1 rules).

## 8. Security

- Both portals private (`SSO_PRIVATE=on`), noindex, own cookies, CSRF checks, rate limits (portal-core).
- Staff actions that change licences or partner levels need the Admin grant **and** a recent second step
  (`acr=mfa` within 10 minutes; contract section 3).
- Licence files are downloadable only by the customer's own contacts, their partner and staff; every download is
  logged with the person and address.
- Uploaded documents (partners. `library`, `compliance`, licenses. `usage`) are type-checked, size-limited and
  virus-scanned when clamd is configured (as Support).
- Backups: both databases join the nightly encrypted backup and the off-site copy.

## 9. Changes to other documents

- Identity contract: none needed for phases A and B (the `ooa_partner_org` claim and `auto_grant` exist). Section 7
  gets the service-key note when phase C is built.
- Single sign-on plan: sections 4a, 4b and P11/P12 point here.
- Licensing guide (functional/13): the `ooa license sync` command and the portal, when phase L1 ships.

## 10. Phases

Each phase is one branch and one pull request per repository, merged only after the owner's OK, then tested by the
owner on the live site before the next phase.

| Phase | What | Repos |
|---|---|---|
| **A0** | partners. skeleton: repo from Store, DNS name and certificate (root step), nginx site, deploy, sign-in private, registry entry on .com, owner's grant | Partners (new), Platform docs |
| **L0** | licenses. skeleton: the same | Licenses (new) |
| **A1** | partners. modules `orgs`, `team`, `onboarding`, `deals`, `customers` with sample data | Partners |
| **A2** | The move from .com (section 5.3): export and import, accounts and grants, redirects, read-only admin pages, directory and Apply form | Website, Partners |
| **L1** | licenses. modules `accounts`, `register`, `requests`, `signing`, `delivery`; `ooa license sync` in the Platform | Licenses, Platform |
| **L2** | `reminders`, `partnerview`, `reports`; partners. `customers` reads from licenses. | Licenses, Partners |
| **A3** | partners. `levels`, `incentives`, `enablement`, `library`, `news`, `compliance`, `reports` | Partners |
| **X1** | `integrations` in both (off by default); later billing and SaaS subscription seats | Partners, Licenses |

Rough size: A0 and L0 small; A1 large; A2 medium; L1 large; L2 medium; A3 large; X1 medium. A1 and L1 do not depend on
each other and can be built side by side once A0 and L0 are live.

## 10a. What was built (11-12 Dec 2026)

| Phase | Where | State |
|---|---|---|
| A0, L0 | Partners and Licenses repos (public); DNS, certificates, nginx, PM2 `ooa-portal-partners` (3103) and `ooa-portal-licenses` (3104), databases `ooa_partners` and `ooa_licenses`; private sign-in through .com; owner has the admin grant on both | live |
| A1, A3, X1 | Partners PR #1: 13 modules (orgs, team, onboarding, deals, customers, enablement, levels, incentives, library, news, compliance, reports, integrations off) | live |
| L1, L2, X1 | Licenses PR #1: 10 modules (customers, register, requests, signing, delivery, reminders, partnerview, usage off, reports, integrations off) | live |
| L1 | Platform PR #51: `ooa license sync` (vendor build only) | merged to master |
| A2 | Website PR #15 (+ #16 pack fix): module `server/partnerPortal`, switch `PARTNER_PORTAL` | live; export on live data: 0 companies, 0 people, 0 deals, 0 open applications, so nothing to import |
| Scripts | Store, Support, Docs, Downloads PR #7: the shared `/srv/portals/bin` scripts know partners and licenses | merged |

Keys on the server (names only): .com `PARTNERS_SERVICE_KEY` = partners `SERVICE_KEY_COM`; partners
`SERVICE_KEY_LICENSES` = licenses `SERVICE_KEY_PARTNERS`. Checked live: .com grant answers `409 no_account` for an
unknown address with the key; the portals accept each other's key and refuse calls without it.

Not done (left for later, needs portal-core support): the recent second sign-in step (acr=mfa within 10 minutes) before
staff changes in licenses. and level changes in partners. (section 8). Also open: ending a partner company does not
take its people's access away by itself; the usage export format in licenses. needs checking against the real Manage >
Licenses export; partner reminder e-mails go to a contact field on the customer account.

## 11. Testing

- Unit tests per module, including the test that fails when a module reaches into another.
- Each module tested switched off (its routes answer 404, its menu entries are gone, other modules keep working).
- partners.: the move tested on a copy of the live .com partner tables (counts, checksum, run twice).
- licenses.: signing tested end to end with a test key pair (never the vendor key): request, approve, sync, upload,
  public-key check, download, and a tampered file refused.
- CI per repo with a real MySQL, as Store and Support.

## 12. Open points for later

- Billing and invoices (DP4), and whether partners buy licences at a discount through the portal.
- A self-service trial licence for new customers (today the product has a 60-day evaluation built in).
- An online licence check (would change decision C8).
