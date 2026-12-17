# Partners and licences: the APIs between the services

Companion to `partners-and-licences-plan.md` (sections 6.3 and 7). Every address below is under `/api/`, which the
portals' private wall leaves open; each call carries its own key. JSON in and out (`Content-Type: application/json`).
Errors: `{ "error": "<code>", "detail": "<words>" }` with 400, 401, 403, 404, 409 or 422.

## 1. Service keys

Each pair of services shares one random key (at least 32 characters, `openssl rand -hex 32`), kept only in the two
settings files on the server, never in a repository. Sent as `Authorization: Bearer <key>`, compared in constant time
(on the portals: `apps/<app>/src/lib/servicekeys.mjs`).

| Pair | In partners.env | In licenses.env | In .com's .env |
|---|---|---|---|
| partners. and licenses. | `SERVICE_KEY_LICENSES` | `SERVICE_KEY_PARTNERS` | |
| partners. and .com | `SERVICE_KEY_COM` | | `PARTNERS_SERVICE_KEY` |

A service with no key for a link leaves that link out (the page says it is not connected); it never fails to start.

## 2. partners. offers

### 2.1 `GET /api/directory` (public, no key)

The partners listed in the public directory, for .com's Partners page. Cached by the caller for an hour.

```json
{ "partners": [ { "code": "acme", "name": "Acme Automation", "type": "reseller", "level": "gold",
  "countries": ["IN", "AE"], "website": "https://acme.example", "about": "…", "logo": "https://partners…/api/directory/acme/logo" } ] }
```

### 2.2 `POST /api/onboarding/applications` (key: `com`)

.com's Apply form passes each application on. Idempotent by `ref` (.com's lead id).

```json
{ "ref": "lead-123", "company": "Acme", "website": "https://…", "country": "IN", "type": "reseller",
  "contact": { "name": "…", "email": "…", "phone": "…" }, "message": "…", "submitted_at": "2026-12-11T10:00:00Z" }
```
Answer `201 { "id": 7 }` (or `200 { "id": 7 }` when the `ref` was already there).

### 2.3 `GET /api/service/people?email=<e-mail>` (key: `licenses`)

Which partner company a person belongs to, for licenses.' partner view.
`{ "partner": { "code": "acme", "name": "Acme Automation" } | null, "roles": ["partner_admin"] }`

### 2.4 `POST /api/service/import` (key: `com`) and `apps/partners/scripts/partners-import.mjs`

The one-time move from .com (plan 5.3). The script reads the export file and posts it; both answer
`{ "counts": { "orgs": n, "people": n, "deals": n, "applications": n }, "checksum": "<sha256 of the sorted source ids>" }`.
Running it twice makes no duplicates (keyed by the .com ids).

## 3. licenses. offers

### 3.1 `GET /api/service/partner-customers?partner=<code>` (key: `partners`)

A partner's customers and their licence summary, for partners.' `customers` module.

```json
{ "customers": [ { "id": 12, "name": "Globex", "country": "DE", "licences": { "active": 2, "expiring_30": 1, "expired": 0 },
  "next_expiry": "2027-03-31" } ] }
```

### 3.2 The signing bridge (plan 6.3) for `ooa license sync`

The owner's PC holds a **device key** (Ed25519; private half in `%USERPROFILE%\OOA License Keys\device.key`, PKCS#8
Base64, made once by `ooa license sync --register`, which prints the public half). The owner adds the public half
(X.509 SPKI, Base64) in licenses. under Signing > Devices. The portal stores only the public half and its fingerprint
(`SHA-256` of the SPKI bytes, lower-case hex, first 16 characters).

1. `POST /api/signing/challenge` `{ "device": "<fingerprint>" }` → `{ "challenge": "<Base64 of 32 random bytes>", "expires_in": 300 }`
2. `POST /api/signing/token` `{ "device": "<fingerprint>", "challenge": "<as received>", "signature": "<Base64 Ed25519 signature over the UTF-8 bytes of the challenge string>" }`
   → `{ "token": "<random>", "expires_in": 1800 }`. A challenge works once. A device that is switched off gets 401.
3. `GET /api/signing/queue` (`Authorization: Bearer <token>`) → the approved requests waiting for a file:

```json
{ "items": [ { "queue_id": 31, "request": "REQ-2026-0042", "terms": {
  "id": "LIC-2026-0107", "customer": "Globex GmbH", "edition": "Enterprise", "issued": "2026-12-11", "expires": "2027-12-10",
  "grace_days": 14, "seats": { "developer": 5, "citizen_developer": 0, "attended_runner": 2, "unattended_runner": 3, "nonproduction_runner": 1 },
  "install_id": "", "notes": "", "features": [] },
  "summary": "Globex GmbH, Enterprise, 11 Dec 2026 to 10 Dec 2027, 11 seats" } ] }
```
   `terms` holds every term (all five seat types present; `notes`, `install_id`, `features` may be empty). The PC signs
   them unchanged with the existing issue code. `License.terms()` leaves an empty `notes`, `install_id` and `features`
   out of the signed payload, so when the portal compares the upload with the queue item, missing and empty count as
   equal for those three.
4. `POST /api/signing/upload` (Bearer token) `{ "queue_id": 31, "file": "<the licence file text>" }` → `200 { "licence": "LIC-2026-0107", "sha256": "<hex of the file text>" }`.
   The portal checks the file (format `ooa-license-1`, Ed25519 signature over the payload bytes with the product's
   public key `License.VENDOR_PUBLIC_KEY`) and that every term equals the queue item; otherwise
   `422 { "error": "signature" | "terms_differ" | "format", "detail": "…" }`, logged. An item already signed answers 409.

The same checks apply when staff upload a file by hand in `register`.

## 4. .com offers (phase A2)

### 4.1 `POST /api/service/partners/grant` (key: `PARTNERS_SERVICE_KEY`)

partners.' `team` module: give a person access to partners. and set their partner company (the `ooa_partner_org` claim).
`{ "email": "…", "name": "…", "role": "member" | "admin", "org": { "id": "acme", "name": "Acme Automation" } }`
→ `200 { "customer": "<.com customer id>", "invited": false, "changed": true | false }`. The person needs a .com account
with that e-mail address: otherwise `409 { "error": "no_account", "detail": "…" }`, and partners. asks them to make a free
account first, then invites again.

### 4.2 `POST /api/service/partners/revoke` (same key)

`{ "email": "…" }` → `200 { "removed": true | false }`: the `partners` grant and the partner company are removed.
