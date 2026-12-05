import { useSyncExternalStore } from "react";
import { setErrorLinkResolver } from "../components/errorLink";

/**
 * Help links (13 Nov 2026 round 3, item 6): every Docs and Video link in the product comes from here, by a key, so a
 * link is changed in one place and never inside a page.
 *
 * Keys: `page:<page id>` (a console page, as #/<id>), `studio:agents-public`, `studio:agents-private`,
 * `docs:<tab>` (Document Automation), `dialog:<name>`, `setting:<section>`, `item:<kind>` (what Create makes),
 * `command:<toolkit>.<action>` (an agent command), `error:<CODE>` and `rule:<id>` (a code analysis rule, Phase 2.8).
 *
 * How an address is made:
 * 1. A link set for the key in OVERRIDES below, or in the server's `<data>/config/help-links.json` (read on each start
 *    of a page; changes there need no rebuild), is used as it is.
 * 2. Otherwise the rule builds it: the docs address + version + the key as a path, for example
 *    `https://docs.oneofficeautomation.com/0.2.0/pages/activity` or `.../commands/excel/open-workbook`; the video
 *    address + the same path. Every key therefore has both links, and a new page or command gets them on its own.
 * The addresses are placeholders until the documentation and video sites exist (the user's choice on 13 Nov 2026:
 * show the links now, change them later). Settings > Help links (help_docs_base, help_video_base) points them at a
 * company's own copy, for servers with no internet. How to update: docs/architecture/help-links.md.
 * Phase 3.10: the console's Help menu also takes its Release notes, Get support and Send feedback addresses from here
 * (helpMenuLinks), as the server sends them (help_release_notes_url, help_support_url, help_feedback_url; "off" hides one).
 */
export const DEFAULT_DOCS_BASE = "https://docs.oneofficeautomation.com/";
export const DEFAULT_VIDEO_BASE = "https://videos.oneofficeautomation.com/";

/**
 * The Help menu's other addresses (Phase 3.10), used when the server gives none (an older server): the downloads
 * portal's release page (at the version's entry), the support portal and its request form. The server fills in the
 * same ones while its settings are empty, and sends "off" for an item an administrator hid.
 */
export const DEFAULT_RELEASE_NOTES = "https://downloads.oneofficeautomation.com/releases/index.html";
export const DEFAULT_SUPPORT = "https://support.oneofficeautomation.com/";
export const DEFAULT_FEEDBACK = "https://support.oneofficeautomation.com/tickets/new";

export type HelpLink = { doc?: string; video?: string };
/** Links set by hand for a key, where the rule's address is not the right one. */
export const OVERRIDES: Record<string, HelpLink> = {};

type Config = { version: string; docsBase: string; videoBase: string; links: Record<string, HelpLink>; releaseNotes?: string; support?: string; feedback?: string };
let config: Config = { version: "latest", docsBase: DEFAULT_DOCS_BASE, videoBase: DEFAULT_VIDEO_BASE, links: {} };
const subscribers = new Set<() => void>();
const withSlash = (s: string) => s.endsWith("/") ? s : s + "/";

/** What the server says (GET /api/help-links): its version, its addresses (empty: ours) and the links set there. */
export function setHelpConfig(c: { version?: string; docs_base?: string; video_base?: string; links?: Record<string, HelpLink>;
  release_notes_url?: string; support_url?: string; feedback_url?: string }) {
  config = {
    version: c.version || config.version,
    docsBase: c.docs_base ? withSlash(c.docs_base) : DEFAULT_DOCS_BASE,
    videoBase: c.video_base ? withSlash(c.video_base) : DEFAULT_VIDEO_BASE,
    links: c.links ?? {},
    releaseNotes: c.release_notes_url, support: c.support_url, feedback: c.feedback_url,
  };
  subscribers.forEach((f) => f());
}

export type HelpMenuLinks = { releaseNotes?: string; support?: string; feedback?: string };
/** Help > Release notes, Get support and Send feedback: the server's address, ours when it gave none, nothing for "off" (hidden). */
export function helpMenuLinks(): HelpMenuLinks {
  const pick = (v: string | undefined, fallback: string) => v?.trim().toLowerCase() === "off" ? undefined : v?.trim() || fallback;
  return {
    releaseNotes: pick(config.releaseNotes, DEFAULT_RELEASE_NOTES + (config.version === "latest" ? "" : "#v" + config.version)),
    support: pick(config.support, DEFAULT_SUPPORT),
    feedback: pick(config.feedback, DEFAULT_FEEDBACK),
  };
}
/** The running product version the server said (undefined until it answered), for the New badge's release (P10). */
export function useHelpVersion(): string | undefined {
  useSyncExternalStore((f) => { subscribers.add(f); return () => { subscribers.delete(f); }; }, () => config);
  return config.version === "latest" ? undefined : config.version;
}
/** The same, for a component: it updates when the server's answer arrives. */
export function useHelpMenuLinks(): HelpMenuLinks {
  useSyncExternalStore((f) => { subscribers.add(f); return () => { subscribers.delete(f); }; }, () => config);
  return helpMenuLinks();
}
/** Asks the server once for its help links; without an answer (Studio on its own) the rule's addresses are used. */
let loaded = false;
export function loadHelpConfig(base = "/api/") {
  if (loaded || typeof fetch !== "function" || import.meta.env.MODE === "test") return;
  loaded = true;
  fetch(base + "help-links", { credentials: "same-origin" }).then((r) => r.ok ? r.json() : null).then((c) => { if (c) setHelpConfig(c); }, () => {});
}

/** A key's path under the docs and video addresses: "page:activity" → "pages/activity"; "command:excel.open-workbook" → "commands/excel/open-workbook". */
export function helpPath(key: string): string {
  const [kind, ...rest] = key.split(":");
  const name = rest.join(":");
  const slug = (s: string) => s.trim().toLowerCase().replace(/[^a-z0-9.]+/g, "-").replace(/^-|-$/g, "");
  if (kind === "command") return "commands/" + name.split(".").map(slug).join("/");
  return kind + "s/" + slug(name).replace(/\./g, "-");
}

/** The Docs and Video addresses for a key: a set link first, else the rule's. */
export function helpLinks(key: string): HelpLink {
  const set = { ...OVERRIDES[key], ...config.links[key] };
  const path = helpPath(key);
  return { doc: set.doc ?? config.docsBase + config.version + "/" + path, video: set.video ?? config.videoBase + path };
}

/** A docs page by its path under the docs address and version ("user-guide/02-studio-basics"); a full address is kept. */
export function docLink(path: string): string {
  return /^https?:\/\//i.test(path) ? path : config.docsBase + config.version + "/" + path.replace(/^\/+/, "");
}

/** The same, for a component: it updates when the server's answer arrives. */
export function useHelpLinks(key: string): HelpLink {
  useSyncExternalStore((f) => { subscribers.add(f); return () => { subscribers.delete(f); }; }, () => config);
  return helpLinks(key);
}

// errors' Learn more (PageError, the run panel) points at the error's page: …/errors/run-input-missing
setErrorLinkResolver((code) => helpLinks("error:" + code).doc);

/** A command's key, from its action name ("excel.openWorkbook" → "command:excel.open-workbook"). */
export const commandKey = (action: string) => "command:" + action.replace("/", ".").replace(/([a-z0-9])([A-Z])/g, "$1-$2").toLowerCase();
