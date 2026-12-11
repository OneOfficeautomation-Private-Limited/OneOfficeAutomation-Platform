# Single sign-on plan: one account on oneofficeautomation.com for every portal

Status (9 Dec 2026): all decisions D1-D10 taken (section 11). P1 done; P2 merged, deployed and switched on 9 Dec (Website PRs #5 and #6); P3 merged and live (Website PR #7); P4 merged and live 9 Dec (Website PR #8, main 52f6d33); P5 merged and live 9 Dec (Website PR #9, main 2b6651b); MFA_KEY still to be set on the VPS.

## 1. The goal in one paragraph

oneofficeautomation.com (".com") does three jobs only: **show** (the public website and its content), **admin**
(the CMS, leads, partners, people and who may use what), and **register and sign in** (one account per person,
including social sign-in). Everything else lives on its own subdomain: docs., downloads., support., store., and two
new ones, partners. (the partner workspace) and licenses. (licences and renewals, a later phase).
A person registers once on .com. An admin grants portals on .com. The same account then opens every granted
portal with no second password.

## 2. How large companies do this (what we copy)

| Practice | Who does it | What we take |
|---|---|---|
| One identity, apart from the products | Atlassian (one account at id.atlassian.com, used across all its apps); Google (accounts.google.com); Microsoft (one sign-in page for all its services) | .com is the identity; portals never keep passwords |
| Access granted separately from the account | Atlassian grants "product access" plus a product role in admin.atlassian.com | A Portal access panel on .com: portal + role per person |
| Standard protocol between identity and apps | OpenID Connect everywhere (Google, Microsoft, Okta, Auth0) | .com speaks OpenID Connect; each portal is a registered client |
| Single sign-out via back-channel | OpenID back-channel logout (spec), Auth0, IBM, Ping | .com tells each portal "end this session" server to server |
| Phishing-resistant sign-in, step-up checks | OWASP MFA and passkey cheat sheets | Passkeys and app codes; required for admins; asked again for risky actions |
| Every sign-in event logged; generic errors to users | OWASP authentication cheat sheet | A sign-in log and an admin activity log, both searchable and exported |
| Managed vs self-owned accounts, verified company domains | Atlassian managed accounts | Later: a company verifies its domain and manages its people's access |
| Automatic user provisioning (SCIM) | Okta, Entra, Atlassian Guard | Later, for enterprise customers; the contract leaves room for it |
| Emergency (break-glass) admin | Standard in Entra and Okta guidance | One local admin per portal, kept offline, every use alerted |

How they **monitor and operate** it:
- A synthetic sign-in runs every few minutes from outside and pages someone when it fails.
- Each part has a target (an SLO), for example 99.9% of sign-ins succeed within 2 seconds, plus an error budget.
- A public status page shows each part (website, sign-in, docs, downloads, support, store).
- Sign-in, admin and access-change logs go to one place, kept for at least a year, with alerts. Examples: many failed
  sign-ins, sign-ins from a new country, an admin granting themselves access, a break-glass sign-in.
- Signing keys are rotated on a timetable, and old keys stay published until tokens signed with them expire.
- Access is reviewed every quarter: who has which portal, which admins are still needed.
- Written runbooks cover: the sign-in service is down, a key has leaked, an account is taken over.
- Deploys go one part at a time behind a switch, with a one-step undo.

## 3. The modular rule for this work (and every change from now on)

Every piece is its own module with a written contract, its own switch, its own tables and its own tests. A change
to one piece never needs a change in another.

| Piece | Lives in | Contract it offers | Switch |
|---|---|---|---|
| Identity service (OpenID Connect) | Website `server/identity/` (new folder, apart from CMS code) | discovery, authorize, token, userinfo, keys, logout | `identity.enabled` |
| Each social provider | Website `server/identity/providers/<name>.ts`, one file each | `start()`, `finish()` returning a verified profile | per provider, set in admin |
| Portal registry | Website table `portals` + admin page | key, name, address, sign-in address, roles offered | per portal `active` |
| Access grants | Website table `portal_access` + `server/identity/access.ts` | `grant`, `revoke`, `list`; the `portals` claim | none (always on once identity is on) |
| Sign-in client for Support and Store | portal-core `modules/sso/` (own module, like `accounts`) | turns an OpenID token into a portal person and session | `sso.enabled`, `sso.localPasswords` |
| Sign-in checker for Docs and Downloads | `deploy/vps/sso-gate` in each repo: a small Node service per site (replaced oauth2-proxy, 11 Dec) | nginx asks it before serving any page | `sso-gate.sh on/off <app>` |
| partners. and licenses. apps | own repos, each on portal-core with its own database | OpenID client like Support and Store | per portal `active` |
| Link map (.com to subdomains) | Website CMS setting `links.portals` | one place holding each subdomain's address | edited in admin |

Rules:
- The portal list is **data**, not code. Adding a fifth portal is an admin task, not a code change.
- No portal reads the .com database. They only use the OpenID contract.
- Each portal's addresses come from config, never hard-coded.
- Each module has its own migration numbers and its own tests. CI fails if one module imports another's inside files.

## 4. Who goes where

**Stays on .com:** the public pages (home, platform, solutions, customers, pricing, partners, about, careers,
contact, legal, trust, blog, events, webinars, community, gated downloads such as white papers), the admin, sign-up,
sign-in, account, partner applications, the chat widget.

**Moves to a subdomain (link or redirect from .com):**

| .com today | Goes to | How |
|---|---|---|
| `/resources/docs`, `/resources/docs/:product`, `/:article` | docs. | Permanent redirect (301) per article where a match exists, else the docs home. Menu, error page and 404 page links changed. |
| `/resources/faqs` (product questions) | docs. | 301. Pricing questions (`/pricing#faq`) stay. |
| `/resources/toolkits`, `/resources/toolkits/:id` | store. (install) with a "Reference" link to docs. | 301 to the matching store item |
| `/resources/templates?article=…` | store. | 301 to the matching template |
| `/resources/support` | support. | Plan comparison stays on .com; "Raise a ticket" and "My tickets" go to support. |
| Product installers | downloads. | New "Downloads" link in the menu, footer and account page |
| `/resources/training`, `/resources/learn?article=…` | docs. (learning paths) | 301 once the docs pages exist (decision D8) |
| Partner portal `/partner`, `/partner/login` (deals, team, profile) | partners. | 301 once partners. is live. The public Partners page, levels and Apply form stay on .com |

Every redirect lives in one table (old address → new address), shown in admin. A CI check opens each old
address and expects the 301.

## 4a. Partners: the partners. portal

**Replaced by [partners-and-licences-plan.md](partners-and-licences-plan.md) (11 Dec, decisions DP1-DP4). The notes below are the first sketch.**

- **One login:** partners use their .com account. There is no separate partner login.
- **Stays on .com:** the public Partners page, programme levels and the Apply form; the admin's review of applications.
- **partners. holds:** deals, team, profile (moved from .com), and later partner downloads, training and
  certification, and the licences of the partner's own customers (read from licenses.).
- **Access:** approving an application on .com grants the "partners" portal automatically, with role Admin for the
  applicant. A partner admin invites their team from partners.; each invite creates (or links) a .com account with
  the partners grant and the partner company id in the token (`partner_org` claim).
- **Build:** its own repo OneOfficeAutomation-Partners, its own app on portal-core (like Support and Store), its own
  database `ooa_partners`, port 3103, its own deploy. The deal and team data move from the .com database with a
  one-time export and import script; .com keeps a read-only copy for 30 days.

## 4b. Licensing: the licenses. portal (later phase)

**Replaced by [partners-and-licences-plan.md](partners-and-licences-plan.md) (11 Dec). Signing stays on the owner's PC, now through `ooa license sync`.**

- **Signing stays on the owner's PC.** The vendor key never goes on any server. The product still checks the licence
  file offline, so the "no licence server" decision (C8) stands.
- **What it does:** customers see their licences (seats by type, expiry, grace dates), download the signed licence
  file, and ask for a renewal or more seats. Partners see their own customers' licences.
- **How a licence is issued:** the portal lists requests; the owner signs on the PC with `ooa license issue` and
  uploads the signed files (the same pattern as the Store catalogue); the portal checks each file against the public
  key before anyone can download it. Expiry reminders by e-mail at 30 and 7 days, matching the product's warnings.
- **Changes decision L4** (licences sent by hand): customers download them instead. E-mail stays as a fallback.
- **Build:** its own repo OneOfficeAutomation-Licenses, own app on portal-core, own database `ooa_licenses`,
  port 3104, own deploy. No payment in this phase.

## 5. Social sign-in for registration

Each provider is one module, off until its keys are entered in admin (the existing OAuth settings page grows).
Only an e-mail the provider says is verified links to an existing account. Otherwise the person confirms their
e-mail first.

| Provider | Gives a verified e-mail | Cost or setup note |
|---|---|---|
| Google | Yes | Free; already built |
| GitHub | Yes (primary verified) | Free; already built |
| Microsoft (personal and work) | Yes | Free (Entra app registration) |
| Apple | Yes (may be a private relay address) | Needs the paid Apple developer programme |
| LinkedIn | Yes (OpenID Connect sign-in) | Free product, app needs approval |
| Facebook | Usually | Needs Meta business verification before the public can use it |
| X (Twitter) | Only with extra permission | E-mail access needs approval; else the person types and confirms an e-mail |

People can link several providers to one account and remove them from the account page. Each link and unlink is
logged.

## 6. Build phases

Each phase is a branch and a pull request in its own repo. Nothing goes live until phase 9.

**P1. Contracts (Platform docs, no code). Done 9 Dec: [identity-contract.md](identity-contract.md).** The OpenID claims (`sub`, `email`, `email_verified`, `name`,
`portals`: list of `{portal, role}`, `sid`), the portal registry fields, the back-channel logout message, error
pages, the redirect table format.

**P2. .com identity service (Website). Merged and switched on 9 Dec: Website PR #5 (68aa8b6) plus packaging fix PR #6 (59ca929); no portal clients active yet.**
- One account kind for sign-in. Customers and partner users both get an identity row. Their current tables stay
  as they are, linked by id, so nothing in CMS or deals changes.
- OpenID addresses, signing key from the server environment (not in the repo), rotation script.
- Clients for Support, Store and oauth2-proxy, with secrets in GitHub org secrets.
- Back-channel logout to each portal.
- Rate limits and lockout on every sign-in path.

**P3. Social providers (Website). Built 9 Dec: Website PR #7, branch `sso/p3-social-providers`, module `server/social`.** Microsoft, Apple, LinkedIn, Facebook and X as one file each, next to Google
and GitHub. Account page: linked sign-in methods. Each provider stays hidden until the owner registers its app and saves the keys.

**P4. Access (Website). Built 9 Dec: Website PR #8, branch `sso/p4-portal-access`, sub-module `server/identity/access`.**
- Tables `identity_portals`, `identity_access` (from P2) and `identity_access_requests` (new, made on first use).
- Admin: a Portals page (the registry) and a Portal access panel on each customer and partner page; bulk grant.
- Person: "Your portals" on the account page, "Request access" button, e-mail on grant and on removal.
- Every change goes to the activity log.
- Also built: access requests page with approve/decline and a note, dashboard count, removal signs the person out of that portal only.

**P5. MFA (Website). Merged and live 9 Dec: Website PR #9 (main 2b6651b), module `server/mfa`.** App codes (TOTP) and passkeys; required for admins; optional for customers, then
required for portal admins. Recovery codes.
- Module `server/mfa` with its own switch (`MFA=off`) and tables `mfa_factors`, `mfa_recovery_codes`, `mfa_pending`, `mfa_failures`
  (made on first use). App-code secrets sealed with `MFA_KEY` (generated on the VPS, never in git).
- Every sign-in (password, social, invitation, reset link, admin) goes through it: with a second step set up, only a 5-minute
  pending sign-in is issued until `/signin/step` is done. 5 wrong codes end it; 10 in 15 minutes lock for 15 minutes.
- Step-up (second step in the last 10 minutes) before password change, adding or removing a method, new recovery codes, account deletion.
- Admins must set it up at their next sign-in; full admins can reset anyone's (logged, e-mailed); console fallback `scripts/mfa-reset.mjs`.
- Sign-in service: `acr`/`amr` in tokens, `acr_values=mfa`, `prompt=login`, `max_age`; portal Admin role always asks (contract section 3).
- Audit events `mfa.*` in the identity events log. Not in P5: text-message codes, "remember this device".

**P6. Support and Store (portal-core `modules/sso`). Merged and live: Store 11 Dec, Support 11 Dec.**
- "Sign in with OneOfficeAutomation". The first sign-in links to the existing portal person by verified e-mail.
- Local sign-up off. Local passwords off except the break-glass admin.
- Role from the `portals` claim (Member or Admin). Support's own L1-L3 and region roles stay inside Support.
- Back-channel logout address. The session is checked against .com every 15 minutes and ends on removal.
- No-access page with a link to request access.

**P7. Docs and Downloads. Merged and live 11 Dec: Docs PRs #4 and #5, Downloads PRs #4 and #5 (`deploy/vps/sso-gate`).**
- Not oauth2-proxy after all (D11): it checks one group list for every site behind it and cannot read the
  per-portal `ooa_portals` claim without a second service, and it is an outside download on the server.
- Instead a small Node service of our own per site (no dependencies), PM2 `ooa-sso-docs` (port 3111) and
  `ooa-sso-downloads` (port 3112). Its sign-in checks are a copy of portal-core's tested ones (`oidc.mjs`):
  PKCE, state, nonce, ES256 ID token, sealed refresh token, 15-minute check, 60 minutes when .com is unreachable,
  back-channel sign-out, sign-out on to .com.
- nginx `auth_request` asks it before every page. Signed out: the "Sign in to <site>" page; no grant: "No access
  yet" with Request access. Settings file `/srv/portals/<app>/shared/sso.env` (secret made on the server, never shown).
- `sso-gate.sh on <app>` takes the owner-only gate out in the same nginx change; `off` makes the site public.
  The deploy workflow updates the service. CI: `test.mjs` (fake .com) and `test-sso-gate.sh` (real nginx 1.24).

**P8. .com links and redirects (Website).** The link map setting, menu and footer changes, the redirect
table and its CI check, content clean-up of the moved pages (kept in history, not deleted until the redirects
are live for 30 days).

**P9. Monitoring and operations (all repos).**
- Health address on each part (`/healthz`) and on the identity service.
- A synthetic sign-in check every 5 minutes (GitHub Actions on a schedule to start with), e-mail alert on failure.
- Sign-in log and admin log pages in .com admin with filters and CSV export, kept 400 days.
- Alerts: failed-sign-in bursts, new-country sign-in for admins, self-grant by an admin, break-glass use,
  signing-key age over 180 days.
- Public status page (status. or a page on .com) fed by the health checks.
- Runbooks in Platform docs: identity down, key leak, account takeover, rollback per phase.
- Quarterly access review report (who has which portal, admins, unused accounts).

**P11. partners. portal (new repo). Now phases A0-A3 of [partners-and-licences-plan.md](partners-and-licences-plan.md).** The app, the move of deals and team, the auto-grant on approval, team
invites, 301s from `/partner`. Needs P2, P4 and P6 (the portal-core sign-in module).

**P12. licenses. portal (new repo, later). Now phases L0-L2 of [partners-and-licences-plan.md](partners-and-licences-plan.md).** Requests, upload of signed files with the public-key check, customer
and partner views, reminders. Needs P11 for the partner view.

**P10. Switch-over. Done 11 Dec, all four, each tested by the owner before the next.** Store first, then Support,
then Docs and Downloads. No Coming soon page any more (D11): every portal opens with its own sign-in page and only
people with a grant get in.
- Store and Support: `SSO_PRIVATE=on` (Store PR #5, Support PR #5, which also fixed sign-out not reaching .com and
  sign-in after sign-out landing on a 404). Break-glass `/local-signin` stays.
- Docs and Downloads: `sso-gate.sh on <app>`. No break-glass (D12).
- The owner's .com account has Admin on all four.
- The gate lines of Store and Support were taken out by hand (backup first, `nginx -t`), because `gate.sh off`
  checks that the site is open afterwards and puts the gate back when it is not. Fix that check before using it again.
- Undo per site: Store/Support `SSO_PRIVATE=off` and reload, then `gate.sh on <app>`; Docs/Downloads
  `sso-gate.sh off <app>` then `gate.sh on <app>`.

## 7. Testing

- Unit tests per module, including a test that fails if a module reaches into another.
- A local run of all six parts (.com, identity, Support, Store, the static sites' sign-in service with a static docs folder).
- CI end-to-end test per portal: register, confirm e-mail, no access, grant, sign in, open portal, remove,
  session ends within 15 minutes, sign out everywhere.
- Each social provider tested with its own test app before its switch goes on.

## 8. Security notes

- Signing keys and client secrets only in server environment files and GitHub org secrets, never in the public repos.
- Redirect addresses are an exact allow-list per client.
- PKCE on every sign-in, short-lived codes, tokens bound to the client.
- Cookies: secure, http-only, same-site; each portal keeps its own cookie.

## 9. Server steps (owner runs as root)

DNS names and certificates for partners. and licenses., their nginx sites. Docs and Downloads: `sso-gate.sh on <app>` (done 11 Dec, see P7).
I give the exact commands with each phase.

## 10. Order and size (rough)

P1 small; P2 large; P3 medium; P4 medium; P5 medium; P6 medium; P7 small to medium; P8 medium; P9 medium;
P10 small per portal; P11 medium to large; P12 medium. P3, P5 and P8 do not depend on each other and can run side by side once P2 is merged.

## 11. Decisions

Taken on 9 Dec: D1 anyone registers, no portal access until granted; D2 partners use the same sign-on;
D3 .com grants access plus Member or Admin, detailed roles stay in each portal; D4 oauth2-proxy for Docs and
Downloads; D5 one break-glass admin per portal; all social providers; extra-modular rule.

D6 (9 Dec): partners get their own partners. portal on the .com account; licensing gets a licenses. portal later,
signing stays on the owner's PC.

D7-D10 (9 Dec, as recommended): two-step sign-in optional for customers and required for every admin; training and
learning paths move to docs.; .com documentation articles missing on docs. are copied there before their redirect;
the status page is a page on .com.

D11 (11 Dec): no Coming soon page; every portal (Store, Support, Docs, Downloads) opens with a proper sign-in page
in step with .com, and an e-mail without a grant gets no access to any of them. Docs and Downloads use our own small
sign-in service instead of oauth2-proxy (replaces D4).

D12 (11 Dec): break-glass stays for Store and Support (`/local-signin`); none for Docs and Downloads: if .com is
down for more than 60 minutes those two are closed until it is back.

## Sources

- Atlassian, What is an Atlassian account: https://support.atlassian.com/atlassian-account/docs/what-is-an-atlassian-account
- Atlassian, global account model: https://support.atlassian.com/user-management/docs/make-atlassians-global-account-model-work-for-you
- OWASP Authentication cheat sheet: https://cheatsheetseries.owasp.org/cheatsheets/Authentication_Cheat_Sheet.html
- OWASP MFA cheat sheet: https://cheatsheetseries.owasp.org/cheatsheets/Multifactor_Authentication_Cheat_Sheet.html
- OWASP Passkey security cheat sheet: https://cheatsheetseries.owasp.org/cheatsheets/Passkey_Security_Cheat_Sheet.html
- OpenID back-channel logout: https://openid.net/specs/openid-connect-backchannel-1_0.html
- Auth0 back-channel logout: https://auth0.com/docs/authenticate/login/logout/back-channel-logout
- oauth2-proxy with nginx: https://oauth2-proxy.github.io/oauth2-proxy/configuration/integrations/nginx
- oauth2-proxy endpoints: https://oauth2-proxy.github.io/oauth2-proxy/features/endpoints
