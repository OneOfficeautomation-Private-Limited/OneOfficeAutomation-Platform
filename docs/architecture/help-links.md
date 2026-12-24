# Help links: Docs and Video everywhere

Every page, dialog, Settings section, agent command and coded error in the product shows two links: **Docs** (the
documentation) and **Video** (how to use it). They all come from one catalogue, so a link is changed in one place and
never inside a page. Added on 13 Nov 2026 (round 3, items 5 and 6).

## Where the links show

| Place | Key | Shown as |
| --- | --- | --- |
| Each console page, beside its title and one-line description | `page:<page id>` (as in `#/<id>`) | Docs · Video |
| Studio's Agents page | `studio:agents-public`, `studio:agents-private` | Docs · Video |
| Document Automation's pages | `docs:<tab>` | Docs · Video |
| The help panel (ⓘ) | the page's key | Read the documentation · Watch how to use it (video) |
| Dialogs: Run, Create (each item type), schedules, triggers, users, credentials, folder permissions, approvals | `dialog:<name>`, `item:<kind>` | Docs · Video beside the title |
| Settings sections | `setting:<section id>` | Docs · Video beside the section title |
| Agent commands: the Actions list (on hover) and a selected step's Properties | `command:<toolkit>.<action>` | icons, or Docs · Video |
| Errors with a code (the page's red bar, a run's Why it ended) | `error:<CODE>` | Learn more |

The one-line page descriptions are in `platform/ui/src/shell/PageIntro.tsx` (`PAGE_INTROS`); a test fails if a page in the
menu has none.

## How an address is made

1. A link set for the key is used as it is: first the server's `<data>/config/help-links.json`, then `OVERRIDES` in
   `platform/ui/src/shell/helpCatalogue.ts`.
2. Otherwise, with the **link service** (the default since 16 Dec 2026, G1): **docs address +
   `go?k=<key>&v=<version>&kind=doc|video`** (and `&t=<name on screen>` where the link has one). The docs site's link
   service (docs repository: `apps/docs/links/`, its README "Help links") looks the key up in a table made at each docs
   build: every key's page from `help-keys.json`, plus `apps/docs/links/links.json` edited by hand (videos, moved
   pages, pages not ready, names). It opens the page or the video, or shows its own **Coming soon** page with the name,
   a link to the docs and a search. So a link is changed on the docs site, with no product release. A development
   build's version (`1.0.0-dev`) opens the latest docs.
3. With **direct addresses** (`help_link_mode` = `direct`, for a copy without the link service): **docs address +
   version + path** and **video address + path**, where the path comes from the key: `page:activity` →
   `pages/activity`, `command:excel.open-workbook` → `commands/excel/open-workbook`, `error:RUN.INPUT_MISSING` →
   `errors/run-input-missing`. So a new page or command has both links on its own.

Both open in a **new tab**. `help_video_open` = `panel` plays Video in a panel beside the page instead; it works with
direct addresses only (the docs site does not let itself be shown inside another site), so with the link service
Video always opens in a new tab.

The docs address is `https://docs.oneofficeautomation.com/` (public since 16 Dec 2026); the video address
`https://videos.oneofficeautomation.com/` is used with direct addresses only. **Settings > General > Help links**
(`help_docs_base`, `help_video_base`, `help_link_mode`, `help_video_open`) points them at a company's own copy, for
servers with no internet access; a copy of the docs build has `/go` too. The version is the server's
(`/api/help-links`, which also sends `link_mode` and `video_open`). Docs paths of guides (What's new's `doc`) drop the
file's number, as the docs site does: `user-guide/05-operators-guide` opens `user-guide/operators-guide`.

## The Help menu (Phase 3.10, 5 Dec 2026)

The **?** on the console's top bar has, in this order: **User guide**, **What's new**, **Release notes**, **Keyboard
shortcuts**, **Get support**, **Send feedback** and **Copy support details**. Links open in a new tab. Studio's Help is
unchanged (it already has What's new).

| Item | Address | Setting (empty: the default; `off`: the item is hidden) |
| --- | --- | --- |
| User guide | the link service's `menu:user-guide` (direct links: key `page:user-guide`) | `help_docs_base` |
| Release notes | the link service's `menu:release-notes`: the downloads portal's release page at this version's entry (direct links: `https://downloads.oneofficeautomation.com/releases/index.html#v<version>`) | `help_release_notes_url` |
| Get support | the link service's `menu:support` (direct links: `https://support.oneofficeautomation.com/`) | `help_support_url` |
| Send feedback | the form below when the server has the support portal's key; else the link service's `menu:feedback` (direct links: `https://support.oneofficeautomation.com/tickets/new`, the support portal's request form) | `help_feedback_url` |

G3 (16 Dec 2026): with `help_link_mode` `service` (the default) an empty address is
`<help_docs_base>go?k=menu:...&v=<version>&kind=doc`, so where the Help menu goes changes in the Docs repo
(`apps/docs/links/links.json`, keys `menu:*`) without a release. An address there may hold `{v}`, the version.

**Send feedback as a form** (module `feedback`, G3): when the server has the support portal's API key, Help > Send
feedback opens a short form (what it is about, a few words) and the server files it as a request on the support
portal, with the version, the page and the workspace. The key is the server's, never a workspace's: environment
settings `OOA_FEEDBACK_KEY` (a support portal API key) and `OOA_FEEDBACK_ORG` (the portal organisation number the
requests are filed under), `OOA_FEEDBACK_API` for another portal (default `https://support.oneofficeautomation.com/api/v1`).
On the cloud they go in `/etc/ooa-cloud/<ENV>/ooa.env`, then the workspaces restart. At most 5 a person an hour;
each is audited (`feedback.send`) and kept in `feedback_sent`. Setting `feedback_form_on` (1) set to 0 turns the form
off; `GET /api/feedback` says whether it is offered.

The three settings are in **Settings > General > Help links**. Each is empty, `off` (any case; saved as `off`), or an
http(s) address. `GET /api/help-links` (signed in) returns them as `release_notes_url`, `support_url` and
`feedback_url` with the defaults filled in, so the UI shows what the server says. An older server sends none and the UI
uses the link service (or, with direct links, `DEFAULT_RELEASE_NOTES`, `DEFAULT_SUPPORT`, `DEFAULT_FEEDBACK` in `helpCatalogue.ts`).

**What's new** reads `GET /api/whats-new` (signed in): the entries of `control-room/src/main/resources/console/whats-new.json`,
in the format of Studio's list (`{date, title, text, doc}`; `doc` is a docs path, opened by the docs rule). Add entries
there with each release, in plain words; `HelpLinksTest` checks each entry's fields and that its docs page exists. The
dialog is Studio's `studio/WhatsNew.tsx`. The newest date a person has seen is kept per person in the browser
(`shell/personal.ts`); entries after it are marked New and the **?** shows a dot.

**Copy support details** copies short lines: product version, database schema (both from `/api/help-links`), page (the
address after `#`), time (UTC), browser and the person's role. `/api/help-links` adds `install_id` only for
administrators and people with `users.manage`, the same rule as `/api/license`, so only they copy it. The top bar then
says "Support details copied · Show"; **Show** opens the text to read before sending. **Settings > About** shows the
product version and, for administrators, the installation id, each with Copy.

**New and Preview badges** (P10): a menu page in `shell/menu.ts` can carry `badge: "new" | "preview"` and `since:
"<version>"`. Menu items (`components/Menu.tsx`) take `badge` too. Both draw the same small pill (`.ui-badge`, theme
colour pairs that `npm run contrast` checks). "preview" shows until it is removed from the page. "new" shows only while
the running version is of the release in `since` (its first two numbers: 0.3.0 and 0.3.2 are one release) and until the
person opens the page; the pages opened are kept per person in the browser (`shell/pageBadges.ts`). No page has a badge
yet.

## Changing links after a release (no rebuild, no restart)

Put a file at `<data>/config/help-links.json`:

```json
{ "links": {
    "page:schedules": { "video": "https://videos.example.com/schedules-intro" },
    "command:excel.open-workbook": { "doc": "https://docs.example.com/excel/open" } } }
```

The server reads it on each request (`GET /api/help-links`); the pages pick it up when they next load. A file that does
not parse is reported in the answer (`problem`) and ignored, so a typo never takes the links away.

## Changing links in the product

- A one-off address: add the key to `OVERRIDES` in `helpCatalogue.ts`.
- A new page: add its sentence to `PAGE_INTROS` and put `<PageIntro k="page:<id>" />` after its title's ⓘ.
- A new dialog: pass `help={<HelpLinks k="dialog:<name>" label="..." />}` to `Dialog`.
- Before a release, check that the addresses answer (a dead-link check run on request; tests never go to the internet).
