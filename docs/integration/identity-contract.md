# Identity contract v1: oneofficeautomation.com and the portals

Phase P1 of [single-sign-on-plan.md](single-sign-on-plan.md). This file is the **only** thing the parts share.
.com (the identity service) and each portal (docs, downloads, support, store, partners, licenses) are built
against it and never against each other's code or database.

Status: **v1, 9 Dec 2026.** The .com side is built in P2 (Website branch `sso/p2-identity-service`, off until switched on).

## 1. Rules for changing this contract

- Additions (a new claim, a new optional field, a new event) are allowed in v1. Every part must ignore what it
  does not know.
- Removing or changing the meaning of anything needs **v2**. .com then serves v1 and v2 side by side for at least
  90 days, and each portal moves on its own timetable.
- Every change is a pull request to this file first, then code.

## 2. Names and addresses

| Item | Value |
|---|---|
| Issuer (`iss`) | `https://oneofficeautomation.com` |
| Discovery | `https://oneofficeautomation.com/.well-known/openid-configuration` |
| Authorize | `/oauth2/authorize` (GET) |
| Token | `/oauth2/token` (POST) |
| User info | `/oauth2/userinfo` (GET, bearer access token) |
| Public keys | `/oauth2/jwks.json` |
| Sign out (end session) | `/oauth2/logout` (GET) |
| Revoke | `/oauth2/revoke` (POST) |
| Health | `/oauth2/healthz` (GET, no secrets, answers 200 or 503) |

`/oauth2/` is kept apart from the existing social sign-in addresses (`/api/oauth/<provider>/start|callback`) and from
the CMS (`/api/...`). Portals read every address from discovery, never from their own code.

## 3. Sign-in flow

- **Authorization code flow with PKCE (S256) for every client.** No implicit flow, no password grant.
- Clients are confidential: each portal app and each static site's sign-in service has a client id and secret (`client_secret_basic`).
- Scopes: `openid email profile ooa.portals offline_access`.
- `state` and `nonce` are required.
- `prompt=none` is supported: a person already signed in on .com comes straight back with no page shown. If they are
  not signed in, the answer is `login_required` and the portal then sends them to the normal sign-in.
- `acr_values=mfa` asks .com for a second step (app code, passkey or recovery code) before the answer. Portal admin
  pages ask for it. A person who has none set up sees a page that sends them to their security settings.
- **Anyone with the `admin` role on the portal** (or on a portal it serves) always takes the second step before .com
  answers, whatever the portal asked (D7).
- `prompt=login` sends the person through the sign-in page again (`/signin?fresh=1`); they come back to the authorize
  address with `max_age=300` instead of `prompt`. `prompt=none` cannot be combined with `login`.
- `max_age` (seconds): a sign-in older than that signs in again, or answers `login_required` with `prompt=none`.
- With `prompt=none`, a needed second step answers `interaction_required`.
- Discovery lists `acr_values_supported: ["1", "mfa"]` and `prompt_values_supported: ["none", "login"]`.
- Two-step sign-in itself (methods, limits, step-up, recovery) is the website's module `server/mfa`; its README has
  the rules. Portals only see the result in `acr`, `amr` and `auth_time`.
- A signed-out person is sent to `/signin?continue=<the authorize address>`; the sign-in pages (customer, partner and
  social buttons) only accept a continue address that starts with `/oauth2/authorize?`.
- `login_hint` (an e-mail address) is passed through to the sign-in page.
- Redirect addresses must match one in the portal registry **exactly**.

## 4. Tokens

| Token | Form | Lifetime | Notes |
|---|---|---|---|
| ID token | JWT, ES256, header `kid` | 5 minutes | Read once at sign-in |
| Access token | JWT, ES256, `aud` = client id | 15 minutes | For `/oauth2/userinfo` only |
| Refresh token | Random, only its hash stored | 14 days, ends with the .com session | Changes on every use. A second use of an old one ends the whole chain and logs `token.refresh_reuse` |

The 15-minute check: every portal uses its refresh token at least every 15 minutes. The answer `invalid_grant`
means the person signed out, was switched off, or lost access, and the portal ends its session at once.

If .com cannot be reached (timeout or 5xx), the portal keeps the session for at most **60 minutes** more, then ends
it. Each such case is logged on the portal as `sso.idp_unreachable`.

## 5. Claims

Standard claims:

| Claim | Meaning |
|---|---|
| `iss`, `aud`, `exp`, `iat`, `nonce` | As in OpenID Connect |
| `sub` | The person's stable id on .com (UUID). Never the e-mail. Never reused. |
| `sid` | The .com session id. Needed for sign-out |
| `auth_time` | When the person last signed in on .com (password, provider or invitation) |
| `amr` | How, a list: first `pwd` (password) or `fed` (social provider), then `otp` (app or recovery code) or `hwk` (passkey) after a second step. Left out when unknown |
| `acr` | `1` for one step, `mfa` for two steps. Refreshed ID tokens keep the values of the first sign-in of the chain |
| `email`, `email_verified` | Tokens are only given for a verified e-mail, so `email_verified` is always `true` |
| `name`, `given_name`, `family_name`, `locale` | From the account |

Our own claims (prefix `ooa_` so they never clash with standard names):

| Claim | Type | Meaning |
|---|---|---|
| `ooa_kind` | `customer`, `partner` or `staff` | What kind of account this is |
| `ooa_portals` | list of `{ "portal": "store", "role": "member" }` | Every portal the person may open, with the role |
| `ooa_groups` | list of strings | The same grants as flat strings: `store`, `store:member`. Made for oauth2-proxy; no client reads it since 11 Dec (kept in v1) |
| `ooa_partner_org` | `{ "id": "…", "name": "…" }`, only for partners | The partner company |
| `ooa_company` | string, optional | The company the person gave when registering |

Portal keys and role codes use only lowercase letters and digits (`^[a-z][a-z0-9]{1,19}$`). They never contain dots or
hyphens, because oauth2-proxy mishandles group names that contain both.

## 6. Portal registry (data on .com, edited in admin)

| Field | Rule |
|---|---|
| `key` | `^[a-z][a-z0-9]{1,19}$`, never changes |
| `name` | Shown to people |
| `base_url` | For example `https://store.oneofficeautomation.com` |
| `client_id`, client secret | The secret is shown once and stored only as a hash on .com |
| `redirect_uris` | Exact list |
| `post_logout_redirect_uris` | Exact list |
| `backchannel_logout_uri` | Where .com posts the sign-out message |
| `roles` | Role codes and labels offered. Default `member` (Member) and `admin` (Admin) |
| `auto_grant` | Optional rule, for example `partner_approved:admin` (approving a partner application grants the partners portal as admin) |
| `public` | When true, no grant is needed to open it (for later, when a portal goes public) |
| `active` | Off: the portal gets no tokens and disappears from menus and account pages |
| `serves` | The portal keys this client opens; a portal serves itself. Added in P2 for the oauth2-proxy client `gate`, which serves `docs` and `downloads` |
| `listed` | Shown on menus and account pages (false for `gate`) |

First rows (all inactive until each portal's phase): `docs`, `downloads`, `support`, `store`, `partners`, `licenses`, and `gate` (the oauth2-proxy client for docs and downloads).
Since 11 Dec `docs` and `downloads` are their own clients (each site's sign-in service); `gate` stays off and unused.

The .com menus and pages link to portals through the registry (`{portal:docs}/path` in CMS links), so a portal's
address is held in one place.

## 7. Access grants

| Field | Rule |
|---|---|
| `person` | The `sub` |
| `portal` | A registry key |
| `role` | One of that portal's roles |
| `source` | `admin`, `auto` or `request` |
| `granted_by`, `granted_at` | Who and when |
| `removed_by`, `removed_at` | Empty while active |

- One active grant per person per portal. Changing the role closes the old row and opens a new one, so history stays.
- Removing a grant also sends a back-channel sign-out to that portal for that person, so the effect is immediate
  (and at worst within 15 minutes).
- Access requests: `pending`, then `approved` (which creates a grant with source `request`) or `declined`, with an
  optional note. The person gets an e-mail either way.
- Removing a grant revokes the person's refresh tokens for that portal and for any client whose `serves` includes it
  (for example `gate` for docs and downloads). The website session and the person's other portals are not touched.
- A person has at most one `pending` request per portal, and cannot ask for a portal they already have, a portal that
  is off, not listed, public, or has no roles.

Built in the Website repo (P4), `server/identity/access`:

| Address (website) | Who | Does |
|---|---|---|
| `GET /api/admin/identity/portals` | Full admins | The registry with grant counts; never the secret hash |
| `PUT /api/admin/identity/portals/{key}` | Full admins | Name, base URL, redirect URIs, post-logout URIs, back-channel URI, roles, listed |
| `POST /api/admin/identity/portals/{key}/secret` | Full admins | New client secret, returned once; only its SHA-256 is kept |
| `POST /api/admin/identity/portals/{key}/active` | Full admins | `{on}`; on needs a secret (or a serving client) and roles |
| `GET /api/admin/identity/access?kind=&id=` | Staff who can see that kind of person | Current grants, history, requests, grantable portals |
| `POST /api/admin/identity/access` / `access/remove` / `access/bulk` | Staff who can edit that kind of person | Grant or change role; remove; same grant for many |
| `GET /api/admin/identity/requests?status=` | As above | `pending` (default), `approved`, `declined`, `all` |
| `POST /api/admin/identity/requests/{id}/approve` / `decline` | As above | `{role, note}` |
| `GET /api/account/portals`, `POST /api/account/portals/request` | The signed-in person | Their portals, what they can ask for, pending requests; ask (`{portal, note}`) |

Audit events: `access.granted`, `access.removed`, `access.requested`, `access.request_decided`, `client.secret_set`,
`client.on`, `client.off`, `client.changed`.

## 8. Signing out everywhere (back-channel logout)

- .com POSTs `logout_token=<JWT>` (form encoded) to each portal's `backchannel_logout_uri`.
- The token has `iss`, `aud`, `iat`, `jti`, `events: {"http://schemas.openid.net/event/backchannel-logout": {}}`, and
  `sid` and/or `sub`. It never has `nonce`. Our extra claim `ooa_reason` is one of `signout`, `password_changed`,
  `disabled`, `access_removed` or `admin`.
- With `sid`: end that session. With only `sub`: end all of that person's sessions on the portal.
- The portal answers 200 when done and 400 for a bad token. .com tries 3 times over 10 minutes and logs each try.
  Because the 15-minute check exists, a missed message never leaves access open for long.

## 9. What every portal must do

1. Store the person as `identities(provider = 'ooa', subject = sub)`. portal-core already has this table.
2. On the first sign-in only, link to an existing portal person with the same verified e-mail. After that, link only
   by `sub`.
3. Check that `ooa_portals` contains its own key. If not, show the no-access page with a button to
   `https://oneofficeautomation.com/account/portals?request=<key>`.
4. Map the role: `admin` gives the portal's built-in admin role, `member` its default role. Finer roles (Support's
   L1-L3 and regions) stay inside the portal and are never sent back to .com.
5. Keep its own session cookie (never a cookie shared across subdomains) and store `sid` with it.
6. Use the refresh token every 15 minutes (section 4) and accept back-channel sign-out (section 8).
7. Turn off local sign-up and local passwords once `sso.enabled` is on, except the one break-glass admin.
8. **Break-glass admin:** one local account, signed in at `/local-signin` (not linked from any page), password kept
   offline by the owner. Every use writes `breakglass.used` to the portal's audit log and e-mails the owner.
   Static sites (Docs, Downloads) have none: when .com is unreachable for more than 60 minutes they are closed.
9. **Private portal** (all four since 11 Dec): signed out, every address shows the portal's sign-in page (200 at `/`,
   401 elsewhere) and nothing else; `X-Robots-Tag: noindex, nofollow` and a `robots.txt` that lists nothing. Open
   without signing in: the sign-in, callback and sign-out addresses, the back-channel address and the page's look.

## 10. Social sign-in providers (a module contract inside .com)

Social sign-in is its own Website module, `server/social`, separate from the identity service so it also works when single sign-on
is off. Each provider is one file in `server/social/providers/<key>.ts` (the list is `providers/index.ts`) with:

```ts
interface SocialProvider {
  key: string;                       // ^[a-z]{1,20}$, also oauth_identities.provider
  label: string;                     // shown on buttons
  where: string;                     // where the admin creates the keys
  fields: { name: string; label: string; secret?: boolean; multiline?: boolean; check?: boolean; hint?: string }[];
                                     // shown on the admin page; first clientId, then secret
  formPost?: boolean;                // the answer arrives as a form POST (Apple)
  start(ctx): string;                // the provider's address, with state and (where supported) PKCE
  finish(ctx): Promise<{ subject: string; email: string; emailVerified: boolean; first: string; last: string } | null>;
}
```

- A provider appears only when its fields are filled in and its switch is on (or its keys are in the server settings,
  `<KEY>_CLIENT_ID`, `<KEY>_CLIENT_SECRET`, `<KEY>_<FIELD>`). `SOCIAL_SIGNIN=off` hides them all.
- Only `emailVerified: true` links to an existing account. An unverified or missing e-mail (X without approval, Facebook
  always, Microsoft work accounts without `xms_edov`) goes through the confirm-e-mail step: a link that works once, within an
  hour, only in the browser that started the sign-in.
- One person may link several providers (My account → Sign-in methods). Each link and unlink is logged. The last method
  can't be removed until the person has set a password.
- The core never names a provider. Adding or removing one touches only its own file and the list.
- Tables: `oauth_identities` (shared), `social_pending` and `social_random_password` (owned by the module).

## 11. Redirect table (old .com addresses to portals)

| Field | Rule |
|---|---|
| `from_path` | Exact path, or a prefix ending in `*` |
| `to` | Full address, may use `{portal:<key>}` and `{rest}` (the part after the prefix) |
| `code` | 301 (default) or 302 while testing |
| `active`, `note` | |

A CI job opens every active `from_path` and expects the code and the target.

## 12. Audit events

Each event has: `at`, `event`, `sub` (if known), `actor` (the admin, if any), `portal` (if any), `ip`, `user_agent`
(cut to 300 characters), `detail` (JSON, never a password, token or secret).

| Event | Written by |
|---|---|
| `signin.success`, `signin.failure`, `signin.locked` | .com |
| `mfa.enrolled`, `mfa.removed`, `mfa.challenge_failed`, `mfa.reset`, `mfa.recovery_used` | .com (P5; admins have no `sub`, their id is in `detail.admin`) |
| `provider.linked`, `provider.unlinked` | .com |
| `access.granted`, `access.removed`, `access.requested`, `access.request_decided` | .com |
| `token.issued`, `token.refresh_reuse` | .com |
| `logout.sent`, `logout.failed` | .com |
| `key.rotated` | .com |
| `client.secret_set`, `client.on`, `client.off` | .com (added in P2) |
| `sso.signin`, `sso.no_access`, `sso.idp_unreachable`, `sso.logout_received` | each portal |
| `breakglass.used` | each portal |

Kept for 400 days, searchable in each admin, CSV export.

## 13. Keys and secrets

- The token signing key (ES256) is created on the server and lives in a root-only file next to the Website's
  environment file. It is never in a repository.
- New key every 90 days. The old public key stays in `jwks.json` for 7 more days. A leaked key is replaced at once,
  and every refresh token is ended.
- Client secrets go to GitHub as repository secrets of the one repo that needs each (`SSO_CLIENT_SECRET`), not as
  organisation secrets, because organisation secrets reach every public repo.
- In practice (11 Dec) each secret is made on the server (`node scripts/identity-client.mjs secret <portal>` in the
  Website's folder) and piped straight into that portal's settings file; it is never shown or stored anywhere else.
  A new one replaces it the same way.

## 14. Health and the synthetic check

- Every part answers `GET /healthz` (portals) or `GET /oauth2/healthz` (.com) with 200 or 503 and a short JSON body
  (`{"ok":true,"version":"…"}`). No personal data.
- The synthetic check signs in a test account (no portal admin rights) through `prompt=login`, opens each portal's
  first page, and signs out. It runs every 5 minutes. Two failures in a row send an alert.

## 15. Decisions recorded with this contract

- D7: two-step sign-in is optional for customers and required for every admin (on .com and in portals).
- D8: training and learning paths move to docs.
- D9: .com documentation articles missing on docs. are copied there before their redirect goes live.
- D10: the status page is a page on .com, fed by the health checks.
