import type { CrUser } from "../../api/cr";
import { canSee, MENU_SECTIONS } from "../../shell/menu";

/**
 * The console's own search sources (G5, 17 Dec 2026): pages (by name or other words), actions, settings, error codes
 * and docs. The server's sources (agents, runs, schedules, work queues, users, runners, saved credentials, commands)
 * come from /api/search. Each result opens a console address (#/...), a docs key (doc:<key>) or an action (action:<id>).
 */
export type SearchItem = { source: string; ref: string; label: string; detail: string; open: string };
export type SearchGroup = { source: string; label: string; items: SearchItem[] };
export type SourceInfo = { label: string; on: boolean; server: boolean };
export type SearchConfig = { sources: Record<string, SourceInfo>; recent: boolean; words: Record<string, string> };

/** Without the search module on the server: pages and agents, as the top bar searched before. */
export const FALLBACK: SearchConfig = {
  sources: { pages: { label: "Pages", on: true, server: false }, agents: { label: "Agents", on: true, server: false } },
  recent: false, words: {},
};

/** "Search pages, agents and runs" from the sources switched on (the first three; "and more" after them). */
export function placeholderOf(c: SearchConfig): string {
  const on = Object.values(c.sources).filter((s) => s.on).map((s) => s.label.toLowerCase());
  if (!on.length) return "Search";
  if (on.length <= 3) return "Search " + (on.length === 1 ? on[0] : on.slice(0, -1).join(", ") + " and " + on[on.length - 1]);
  return "Search " + on.slice(0, 3).join(", ") + " and more";
}

const sectionWord = (s: string) => s.charAt(0).toUpperCase() + s.slice(1);
const has = (v: string | undefined, t: string) => !!v && v.toLowerCase().includes(t);

/** Pages the person may open whose name or other words match. */
export function findPages(t: string, user: CrUser, words: Record<string, string>): SearchItem[] {
  return MENU_SECTIONS.flatMap((s) => s.pages.filter((p) => canSee(p, user) && (has(p.label, t) || has(words[p.id], t)))
    .map((p) => ({ source: "pages", ref: p.id, label: p.label, detail: sectionWord(s.label) + (has(p.label, t) ? "" : " · " + words[p.id]), open: "#/" + p.id }))).slice(0, 6);
}

/** What a person can do from search; each opens a place, or an action the top bar carries out. */
export const ACTIONS: { id: string; label: string; detail: string; open: string; perm?: string; words: string }[] = [
  { id: "create-agent", label: "Create agent", detail: "A new agent in your private workspace", open: "#/automation/private/new", perm: "repo.checkin", words: "new agent, build, bot" },
  { id: "my-account", label: "My account", detail: "Your profile, sign-in and devices", open: "action:my-account", words: "profile, me, account" },
  { id: "change-password", label: "Change password", detail: "Your own password", open: "action:change-password", words: "password, sign-in" },
  { id: "two-step", label: "Turn on two-step sign-in", detail: "A code from an authenticator app as well", open: "action:two-step", words: "mfa, 2fa, authenticator, two-factor" },
  { id: "api-keys", label: "Your API keys", detail: "Keys for scripts and tools", open: "action:api-keys", words: "token, key, api" },
  { id: "phone", label: "Phone notifications", detail: "Messages to your phone", open: "action:phone", words: "sms, mobile, alerts" },
  { id: "shortcuts", label: "Keyboard shortcuts", detail: "Every key", open: "action:shortcuts", words: "keys, hotkeys" },
  { id: "new-schedule", label: "Schedule an agent", detail: "Run > Schedules", open: "#/schedules", perm: "schedules.manage", words: "schedule, timer, cron" },
];

export function findActions(t: string, user: CrUser): SearchItem[] {
  return ACTIONS.filter((a) => (!a.perm || user.permissions.includes(a.perm)) && (has(a.label, t) || has(a.words, t)))
    .map((a) => ({ source: "actions", ref: a.id, label: a.label, detail: a.detail, open: a.open })).slice(0, 5);
}

/** Settings by name, for people who may change settings; each opens its section. */
export function findSettings(t: string, user: CrUser, index: { key: string; label: string; section: string; sectionTitle: string; tab?: string }[]): SearchItem[] {
  if (!user.permissions.includes("settings.manage")) return [];
  return index.filter((x) => has(x.label, t) || has(x.sectionTitle, t)).slice(0, 5)
    .map((x) => ({ source: "settings", ref: x.key, label: x.label, detail: "Settings · " + x.sectionTitle, open: "#/settings?section=" + x.section + (x.tab ? "&tab=" + x.tab : "") }));
}

/** An error code as typed (CR.FORBIDDEN, MAIL.NOT_SET_UP): its page in the docs. */
const CODE = /^[A-Za-z][A-Za-z0-9_]*\.[A-Za-z0-9_.]+$/;
export function findErrorCode(q: string): SearchItem[] {
  const c = q.trim();
  if (!CODE.test(c) || c.length > 60) return [];
  const code = c.toUpperCase();
  return [{ source: "error_codes", ref: code, label: code, detail: "What it means and what to do", open: "doc:error:" + code }];
}

/** The help page of each page found. */
export function findDocs(pages: SearchItem[]): SearchItem[] {
  return pages.slice(0, 4).map((p) => ({ source: "docs", ref: "page:" + p.ref, label: "Help: " + p.label, detail: "In the docs", open: "doc:page:" + p.ref }));
}

/** The groups in the order of the sources, each with its name; empty groups left out. */
export function grouped(config: SearchConfig, items: SearchItem[]): SearchGroup[] {
  const order = Object.keys(config.sources);
  const by = new Map<string, SearchItem[]>();
  for (const i of items) { if (!by.has(i.source)) by.set(i.source, []); by.get(i.source)!.push(i); }
  return [...by.entries()].sort((a, b) => order.indexOf(a[0]) - order.indexOf(b[0]))
    .map(([source, list]) => ({ source, label: config.sources[source]?.label ?? source, items: list }));
}
