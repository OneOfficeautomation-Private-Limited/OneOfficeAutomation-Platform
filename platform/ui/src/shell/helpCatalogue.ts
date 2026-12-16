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
 * 2. Otherwise, with the link service (help_link_mode "service", the default since G1 on 16 Dec 2026): the docs address
 *    + `go?k=<key>&v=<version>&kind=doc|video`. The docs site's link service looks the key up in a table kept there
 *    (the docs repository's apps/docs/links/links.json) and opens the page or video, or shows "Coming soon", so a link
 *    is changed on the docs site without a product release.
 * 3. With help_link_mode "direct" (a company's own copy without the link service): the docs address + version + the
 *    key as a path, for example `https://docs.oneofficeautomation.com/1.0.0/pages/activity`; the video address + the
 *    same path. Every key therefore has both links, and a new page or command gets them on its own.
 * Settings > Help links (help_docs_base, help_video_base) points them at a company's own copy, for servers with no
 * internet; help_video_open says whether Video opens in a new tab (default) or the side panel (direct addresses only:
 * the docs site cannot be shown inside the product). How to update: docs/architecture/help-links.md.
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

export type LinkMode = "service" | "direct";
type Config = { version: string; docsBase: string; videoBase: string; links: Record<string, HelpLink>; mode: LinkMode; videoOpen: "tab" | "panel";
  releaseNotes?: string; support?: string; feedback?: string };
let config: Config = { version: "latest", docsBase: DEFAULT_DOCS_BASE, videoBase: DEFAULT_VIDEO_BASE, links: {}, mode: "service", videoOpen: "tab" };
const subscribers = new Set<() => void>();
const withSlash = (s: string) => s.endsWith("/") ? s : s + "/";

/** What the server says (GET /api/help-links): its version, its addresses (empty: ours) and the links set there. */
export function setHelpConfig(c: { version?: string; docs_base?: string; video_base?: string; links?: Record<string, HelpLink>;
  link_mode?: string; video_open?: string; release_notes_url?: string; support_url?: string; feedback_url?: string }) {
  config = {
    version: c.version || config.version,
    docsBase: c.docs_base ? withSlash(c.docs_base) : DEFAULT_DOCS_BASE,
    videoBase: c.video_base ? withSlash(c.video_base) : DEFAULT_VIDEO_BASE,
    links: c.links ?? {},
    mode: c.link_mode === "direct" ? "direct" : "service",
    videoOpen: c.video_open === "panel" ? "panel" : "tab",
    releaseNotes: c.release_notes_url, support: c.support_url, feedback: c.feedback_url,
  };
  subscribers.forEach((f) => f());
}

export type HelpMenuLinks = { releaseNotes?: string; support?: string; feedback?: string };
/**
 * Help > Release notes, Get support and Send feedback: the server's address; when it gave none, the link service's
 * (G3: keys menu:release-notes, menu:support, menu:feedback on the docs site's /go table), or ours with direct links;
 * nothing for "off" (hidden).
 */
export function helpMenuLinks(): HelpMenuLinks {
  const pick = (v: string | undefined, key: string, fallback: string) => v?.trim().toLowerCase() === "off" ? undefined
    : v?.trim() || (config.mode === "service" ? serviceLink(key, "doc") : fallback);
  return {
    releaseNotes: pick(config.releaseNotes, "menu:release-notes", DEFAULT_RELEASE_NOTES + (config.version === "latest" ? "" : "#v" + config.version)),
    support: pick(config.support, "menu:support", DEFAULT_SUPPORT),
    feedback: pick(config.feedback, "menu:feedback", DEFAULT_FEEDBACK),
  };
}

/** Help > User guide (G3): the link service's menu:user-guide, or the user guide page with direct links. */
export function userGuideLink(): string | undefined {
  return config.mode === "service" ? helpLinks("menu:user-guide").doc : helpLinks("page:user-guide").doc;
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

/** The link service's address for a key (G1): the docs site opens the page or video, or shows Coming soon. `title` is
 * what the item is called on screen, for that page. */
export function serviceLink(key: string, kind: "doc" | "video", title?: string): string {
  const q = new URLSearchParams({ k: key, v: config.version, kind });
  if (title?.trim()) q.set("t", title.trim().slice(0, 80));
  return config.docsBase + "go?" + q.toString();
}

/** The Docs and Video addresses for a key: a set link first, else the link service's (or the direct rule's). */
export function helpLinks(key: string, title?: string): HelpLink {
  const set = { ...OVERRIDES[key], ...config.links[key] };
  if (config.mode === "service") return { doc: set.doc ?? serviceLink(key, "doc", title), video: set.video ?? serviceLink(key, "video", title) };
  const path = helpPath(key);
  return { doc: set.doc ?? config.docsBase + config.version + "/" + path, video: set.video ?? config.videoBase + path };
}

/** Where Video opens: a new tab, or the side panel when an administrator chose it and the links are direct addresses
 * (the docs site's link service refuses to be shown inside another site). */
export function videoOpensIn(): "tab" | "panel" {
  return config.mode === "direct" && config.videoOpen === "panel" ? "panel" : "tab";
}

/** A docs page by its path under the docs address and version ("user-guide/02-studio-basics"); a full address is kept.
 * The docs site drops a file's number from its address (user-guide/studio-basics), so the number is dropped here too. */
export function docLink(path: string): string {
  if (/^https?:\/\//i.test(path)) return path;
  const clean = path.replace(/^\/+/, "").split("/").map((seg) => seg.replace(/^\d+-/, "")).join("/");
  return config.docsBase + config.version + "/" + clean;
}

/** The same, for a component: it updates when the server's answer arrives. */
export function useHelpLinks(key: string, title?: string): HelpLink {
  useSyncExternalStore((f) => { subscribers.add(f); return () => { subscribers.delete(f); }; }, () => config);
  return helpLinks(key, title);
}
/** videoOpensIn(), for a component. */
export function useVideoOpensIn(): "tab" | "panel" {
  useSyncExternalStore((f) => { subscribers.add(f); return () => { subscribers.delete(f); }; }, () => config);
  return videoOpensIn();
}

// errors' Learn more (PageError, the run panel) points at the error's page: …/errors/run-input-missing
setErrorLinkResolver((code) => helpLinks("error:" + code).doc);

/** A command's key, from its action name ("excel.openWorkbook" → "command:excel.open-workbook"). */
export const commandKey = (action: string) => "command:" + action.replace("/", ".").replace(/([a-z0-9])([A-Z])/g, "$1-$2").toLowerCase();
