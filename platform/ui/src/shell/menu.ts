import type { IconName } from "../components";
import { UI_MODULES, withModules } from "../modules/registry";

/**
 * One CommandCenter menu, shared by Studio and the console so the two never differ. Since 26 Nov 2026 (design S2 on the
 * canvas): no Home; sections by the life of an automation: Build, Run, Manage (all administration) and Monitor
 * (dashboards and analytics). Setup (the install guide) left the menu on 16 Dec 2026: installing is in the docs'
 * Install and set up checklist, and after the install people use only these four. Page ids are the console's (`/next/#/<id>` opens one) and
 * did not change, so old links work; `perm` is the permission a page needs (several joined by "|": any of them;
 * "team_lead" means the person leads a team), as today's console checks.
 */
export type MenuPage = { id: string; label: string; perm?: string;
  /** A small pill beside the page in the menus (Phase 3.10, P10): see pageBadge. No page has one yet. */
  badge?: PageBadge;
  /** The release that added the page, such as "0.3.0": a "new" badge shows only while that release runs. */
  since?: string };
/** New: a page this release added. Preview: a page still being finished, until the badge is taken away here. */
export type PageBadge = "new" | "preview";

/** The release a version belongs to: its first two numbers ("0.3.1" and "v0.3.0-preview" are both release 0.3). */
export const releaseOf = (version: string) => version.trim().replace(/^v/i, "").split(/[.+-]/).slice(0, 2).join(".");

/**
 * The badge a person sees on a page (P10): "preview" as long as the page has it; "new" until the person opens the page,
 * and only while the running version is of the release named in `since` (so it goes by itself with the next release).
 * The pages a person opened are kept per person in the browser (shell/personal.ts).
 */
export function pageBadge(page: MenuPage, seen: { version?: string; opened: readonly string[] }): PageBadge | null {
  if (page.badge === "preview") return "preview";
  if (page.badge !== "new" || !page.since || !seen.version) return null;
  return releaseOf(seen.version) === releaseOf(page.since) && !seen.opened.includes(page.id) ? "new" : null;
}

/** One badge for several pages (a menu entry with tabs): New if any page is new, else Preview if any is. */
export const strongestBadge = (badges: (PageBadge | null | undefined)[]): PageBadge | null =>
  badges.includes("new") ? "new" : badges.includes("preview") ? "preview" : null;
export type MenuSection = { id: string; label: string; color: string; icon: IconName; pages: MenuPage[] };

/** The kernel's own pages; feature modules add theirs (modules/<id>/module.ts). */
export const KERNEL_SECTIONS: MenuSection[] = [
  { id: "build", label: "Build", color: "#2f6fde", icon: "folder", pages: [
    { id: "automation", label: "Agents", perm: "repo.view" }] },
  { id: "run", label: "Run", color: "#0f766e", icon: "play", pages: [
    { id: "activity", label: "Agent activity", perm: "runs.view" },
    { id: "schedules", label: "Schedules", perm: "schedules.view" }, { id: "triggers", label: "Triggers", perm: "triggers.view" },
    { id: "queues", label: "Work queues", perm: "queues.view" }, { id: "inbox", label: "Task inbox" },
    { id: "devices", label: "Runner machines", perm: "devices.view" }, { id: "locks", label: "Environment locks", perm: "locks.view" }] },
  { id: "manage", label: "Manage", color: "#475569", icon: "gear", pages: [
    // manage review P11: users.manage is split; it still gives every part, so its holders see both pages
    { id: "users", label: "Users", perm: "users.create|users.edit|users.delete|users.reset|users.manage" }, { id: "roles", label: "Roles", perm: "roles.manage|users.manage" },
    { id: "teams", label: "Teams", perm: "teams.manage|team_lead" },
    { id: "credentials", label: "Credential vault" }, { id: "audit", label: "Audit trail", perm: "audit.view" },
    { id: "savedconn", label: "App connections", perm: "globals.view" }, { id: "connections", label: "Model connections", perm: "connections.view|connections.manage" },
    { id: "aliases", label: "Model names", perm: "connections.view|connections.manage" },
    { id: "globals", label: "Shared Global values", perm: "globals.view" },
    { id: "toolkits", label: "Agent ToolKits", perm: "toolkits.manage" },
    { id: "settings", label: "Settings", perm: "settings.manage" }, { id: "licenses", label: "Licenses", perm: "users.manage|settings.manage" },
    { id: "templates", label: "Templates", perm: "settings.manage" },
    { id: "events", label: "Event subscriptions", perm: "events.manage" }] },
  { id: "monitor", label: "Monitor", color: "#0e7490", icon: "chart", pages: [
    { id: "status", label: "Status" }] },
];

/** The menu: the kernel's sections with the pages of every module found (modules/registry.ts). */
export const MENU_SECTIONS: MenuSection[] = withModules(KERNEL_SECTIONS, UI_MODULES);

/** Where a person lands after signing in, or on an address with no page: Build > Agents, else the first page they may see. */
export const FIRST_PAGE = "automation";

/**
 * The menu's entries: one per group of related pages, shown as tabs of one page (Start agents: Schedules, Triggers,
 * Agent APIs, Upcoming runs). Every page keeps its own address; an entry opens the first of its pages the person may see. A page
 * in no group (a module added later) is an entry of its own in its section.
 */
export type MenuGroup = { id: string; label: string; icon: IconName; section: string; pages: string[] };
export const MENU_GROUPS: MenuGroup[] = [
  { id: "g-automation", label: "Agents", icon: "folder", section: "build", pages: ["automation"] },
  { id: "g-docs", label: "Document Automation", icon: "doc", section: "build", pages: ["docautomation"] },
  { id: "g-apps", label: "Apps", icon: "grid", section: "build", pages: ["apps"] },
  { id: "g-ai-blocks", label: "AI building blocks", icon: "spark", section: "build", pages: ["skills", "knowledge"] },
  { id: "g-ideas", label: "Ideas", icon: "idea", section: "build", pages: ["ideas"] },
  { id: "g-activity", label: "Agent activity", icon: "pulse", section: "run", pages: ["activity"] },
  { id: "g-workflows", label: "Workflow runs", icon: "process", section: "run", pages: ["workflows"] },
  { id: "g-scheduling", label: "Start agents", icon: "clock", section: "run", pages: ["schedules", "triggers", "apitasks", "upcoming"] },
  { id: "g-queues", label: "Work queues", icon: "queue", section: "run", pages: ["queues"] },
  { id: "g-inbox", label: "Task inbox", icon: "list", section: "run", pages: ["inbox"] },
  { id: "g-my-apps", label: "My apps", icon: "grid", section: "run", pages: ["my-apps"] },
  { id: "g-runners", label: "Runners", icon: "machine", section: "run", pages: ["devices", "locks"] },
  { id: "g-chat", label: "One Chat", icon: "chat", section: "run", pages: ["chat"] },
  { id: "g-people", label: "People", icon: "people", section: "manage", pages: ["users", "roles", "teams"] },
  { id: "g-security", label: "Security", icon: "shield", section: "manage", pages: ["credentials", "policies", "audit"] },
  { id: "g-connections", label: "Connections", icon: "globe", section: "manage", pages: ["savedconn", "connections", "aliases", "outside-tools"] },
  { id: "g-data", label: "Shared data", icon: "db", section: "manage", pages: ["globals", "data"] },
  { id: "g-toolkits", label: "Agent ToolKits", icon: "sliders", section: "manage", pages: ["toolkits"] },
  { id: "g-platform", label: "Platform", icon: "gear", section: "manage", pages: ["settings", "licenses", "templates", "events"] },
  { id: "g-overview", label: "Overview", icon: "chart", section: "monitor", pages: ["status", "insights"] },
  { id: "g-operations", label: "Operations", icon: "sliders", section: "monitor", pages: ["operations", "runner-status"] },
  { id: "g-business", label: "Business", icon: "target", section: "monitor", pages: ["business"] },
  { id: "g-alerts", label: "Alerts", icon: "bell", section: "monitor", pages: ["alerts", "alert-rules"] },
  { id: "g-ai-usage", label: "AI governance", icon: "stars", section: "monitor", pages: ["governance", "ai-agents"] },
];
/** The group a page is in, or undefined. */
export const groupOf = (page: string) => MENU_GROUPS.find((g) => g.pages.includes(page));

/** What a signed-in person may see; Studio, which has no sign-in of its own, shows every page. */
export type MenuViewer = { permissions: string[]; leadsTeam?: boolean } | null;

export function canSee(page: MenuPage, viewer: MenuViewer): boolean {
  if (!viewer || !page.perm) return true;
  return page.perm.split("|").some((p) => p === "team_lead" ? !!viewer.leadsTeam : viewer.permissions.includes(p));
}
