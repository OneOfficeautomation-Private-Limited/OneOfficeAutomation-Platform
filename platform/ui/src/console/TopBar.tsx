import { useEffect, useMemo, useRef, useState } from "react";
import type { ConsoleNewsEntry, CrApi, CrUser, Environment, FeedbackKinds, HelpLinksInfo } from "../api/cr";
import { Button, Dialog, Icon, is, keyOf, Menu, type MenuItem } from "../components";
import { TopBrand } from "../shell/TopBrand";
import { canSee, groupOf, MENU_SECTIONS } from "../shell/menu";
import { setHelpConfig, useHelpMenuLinks, userGuideLink } from "../shell/helpCatalogue";
import { usePersonal } from "../shell/personal";
import { WhatsNewDialog, hasUnseen, newestFirst } from "../studio/WhatsNew";
import { PhoneNotificationsDialog } from "./PhoneNotifications";
import { ApiKeysDialog } from "./ApiKeys";
import { MyAccountDialog } from "./MyAccount";
import { NotificationBell } from "./NotificationBell";
import { modulePart } from "../modules/pages";
import { settingsIndex } from "./Settings";
import { rememberWorkspace } from "../shell/workspaces";
import { SwitchWorkspaceDialog } from "./SwitchWorkspace";
import { SendFeedbackDialog } from "./SendFeedback";

/** G5: the search module's search (every source a switch); without it, the search for pages and agents below. */
const GlobalSearch = modulePart<{ api: CrApi; user: CrUser; onPage: (id: string) => void; onAction?: (id: string) => void; settings?: () => ReturnType<typeof settingsIndex> }>("global-search");

/**
 * The console's top bar (design plan, step 1: the skeleton): the product mark and name (where you are moved above the page title in Console A), one
 * search for pages and agents (Ctrl K; a run id opens that run), the notifications bell, help and the account menu. The header keeps the current location and help, and the breadcrumbs lead
 * back to the parent.
 */
const sectionName = (label: string) => label === "AI" ? "AI" : label.charAt(0) + label.slice(1).toLowerCase();
/** Up to two letters for the account badge: the first letters of the first two words ("Priya Nair" → PN), or the
 *  first two letters of a single word ("Administrator" → AD); any script, as the name is written. */
export const initials = (name: string) => {
  const words = name.trim().split(/\s+/).filter(Boolean);
  const letters = words.length > 1 ? [...words[0]].slice(0, 1).concat([...words[1]].slice(0, 1)) : [...(words[0] ?? "?")].slice(0, 2);
  return letters.join("").toLocaleUpperCase();
};
const agentName = (p: string) => p.split("/").pop()!.replace(/\.(flow|process|form)\.json$/, "");
const openTab = (url: string) => { window.open(url, "_blank", "noopener,noreferrer"); };

/**
 * Help > Copy support details (Phase 3.10, P9): what a support person asks first, as short lines: the product version,
 * the database schema, the page, the time (UTC), the browser and the person's role. The installation id is in it only
 * when the server sent it, which it does for administrators and people who manage users (as /api/license).
 */
export function supportDetails(info: HelpLinksInfo | null, user: CrUser, now = new Date(), page = location.hash, browser = navigator.userAgent): string {
  return [
    "Product: One CommandCenter " + (info?.version ?? "unknown"),
    "Database schema: " + (info?.schema ?? "unknown"),
    "Page: " + (page || "#/"),
    "Time (UTC): " + now.toISOString().replace("T", " ").replace(/\.\d+Z$/, " UTC"),
    "Browser: " + browser,
    "Role: " + (user.roles?.length ? user.roles.join(", ") : user.role),
    ...(info?.install_id ? ["Installation id: " + info.install_id] : []),
  ].join("\n");
}

/** Where you are (Console A, 13 Nov 2026): section › page as a small line above the page title; the section leads back. */
export function Breadcrumb({ user, page, onPage }: { user: CrUser; page: string; onPage: (id: string) => void }) {
  const sec = MENU_SECTIONS.find((s) => s.pages.some((p) => p.id === page));
  const label = sec?.pages.find((p) => p.id === page)?.label;
  if (!sec || !label) return null;
  // fix list 27 Nov, item 3d (board B1): section › menu entry › page, as the menu reads; an entry of one page is named once
  const group = groupOf(page);
  const shown = group ? sec.pages.filter((p) => group.pages.includes(p.id) && canSee(p, { permissions: user.permissions, leadsTeam: user.leads_team })) : [];
  const home = group ? MENU_SECTIONS.find((s) => s.id === group.section) ?? sec : sec;
  return <nav aria-label="You are here" className="cc-here">
    <button type="button" onClick={() => onPage(home.pages.find((p) => canSee(p, user))?.id ?? "home")}>{sectionName(home.label)}</button>
    <span aria-hidden="true">›</span>
    {group && shown.length > 1 && group.label !== label ? <><button type="button" onClick={() => onPage(shown[0].id)}>{group.label}</button>
      <span aria-hidden="true">›</span><span aria-current="page">{label}</span></>
      : <span aria-current="page">{group?.label ?? label}</span>}
  </nav>;
}

export function TopBar({ api, user, onPage, onSignOut, onShortcuts, onChangePassword, onTwoStep, studio }: { api: CrApi; user: CrUser; page: string; onChangePassword: () => void; onTwoStep: () => void;
  onPage: (id: string) => void; onSignOut: () => void; onShortcuts: () => void; /** OneAgentStudio served here (for My devices, S1) */ studio?: boolean }) {
  const [phone, setPhone] = useState(false);
  const [keys, setKeys] = useState(false);
  const [account, setAccount] = useState<"profile" | "devices" | null>(null);
  // G4: on the cloud, other workspaces this browser has opened, and the person's account on the company website
  const [switching, setSwitching] = useState(false);
  useEffect(() => { if (user.tenant) rememberWorkspace(); }, [user.tenant]);
  // Phase 3.10: the Help menu's addresses and support details (for this person), and What's new with what they have seen
  const [info, setInfo] = useState<HelpLinksInfo | null>(null);
  const [news, setNews] = useState<ConsoleNewsEntry[]>([]);
  const [newsSeen, setNewsSeen] = usePersonal(user.id, "whatsnew.seen", "");
  const [newsFrom, setNewsFrom] = useState<string | null>(null);
  const [copied, setCopied] = useState<{ text: string; ok: boolean } | null>(null);
  const [showDetails, setShowDetails] = useState(false);
  // G3: Send feedback as a form when the server has the support portal's key; null: open the feedback address
  const [feedbackKinds, setFeedbackKinds] = useState<FeedbackKinds | null>(null);
  const [feedback, setFeedback] = useState(false);
  const links = useHelpMenuLinks();
  useEffect(() => {
    api.helpLinks().then((h) => { setInfo(h); setHelpConfig(h); }, () => {});
    api.whatsNew().then(setNews, () => setNews([]));   // an older server has none: no dot
  }, [api]);
  useEffect(() => { if (!copied?.ok || showDetails) return; const t = setTimeout(() => setCopied(null), 8000); return () => clearTimeout(t); }, [copied, showDetails]);
  const unseen = hasUnseen(news, newsSeen);
  const openNews = () => { setNewsFrom(newsSeen); const top = newestFirst(news)[0]?.date; if (top && top > newsSeen) setNewsSeen(top); };
  const copyDetails = async () => {
    const text = supportDetails(info, user);
    try { await navigator.clipboard.writeText(text); setCopied({ text, ok: true }); }
    catch { setCopied({ text, ok: false }); setShowDetails(true); }   // no clipboard here (an http address): show it to copy by hand
  };
  useEffect(() => {
    if (typeof api.feedbackForm !== "function") return;
    api.feedbackForm().then((f) => setFeedbackKinds(f.form && f.kinds && Object.keys(f.kinds).length ? f.kinds : null), () => setFeedbackKinds(null));
  }, [api]);
  const guide = userGuideLink();
  const helpItems: MenuItem[] = [
    // 14 Nov usability round, item 9: the user guide from the ? menu, not only from each page
    ...(guide ? [{ key: "guide", label: "User guide", description: "How to use One CommandCenter and OneAgentStudio, step by step", onSelect: () => openTab(guide) }] : []),
    { key: "news", label: "What's new", description: unseen ? "New entries since you last looked" : "What changed in this release", badge: unseen ? "new" as const : undefined, onSelect: openNews },
    ...(links.releaseNotes ? [{ key: "notes", label: "Release notes", description: "Every change in this version, on the release page", onSelect: () => openTab(links.releaseNotes!) }] : []),
    { key: "keys", label: "Keyboard shortcuts", description: "Every key, and single-key shortcuts on or off", shortcut: keyOf("app.shortcuts"), onSelect: onShortcuts },
    ...(links.support ? [{ key: "support", label: "Get support", description: "Help pages and how to reach the support team", separatorBefore: true, onSelect: () => openTab(links.support!) }] : []),
    ...(feedbackKinds || links.feedback ? [{ key: "feedback", label: "Send feedback", description: "Tell us what to fix or add", separatorBefore: !links.support,
      onSelect: () => { if (feedbackKinds) setFeedback(true); else openTab(links.feedback!); } }] : []),
    { key: "details", label: "Copy support details", description: "Version, page, time and browser, to paste into a support request", separatorBefore: !links.support && !links.feedback && !feedbackKinds, onSelect: () => { copyDetails(); } }];
  return (
    <header className="st-top cc-top">
      <TopBrand />
      {user.environment && <EnvironmentLabel env={user.environment} />}
      {GlobalSearch ? <GlobalSearch api={api} user={user} onPage={onPage} settings={settingsIndex} onAction={(id) => {
        if (id === "my-account") setAccount("profile"); else if (id === "change-password") onChangePassword(); else if (id === "two-step") onTwoStep();
        else if (id === "api-keys") setKeys(true); else if (id === "phone") setPhone(true); else if (id === "shortcuts") onShortcuts();
      }} /> : <Search api={api} user={user} onPage={onPage} />}
      <div className="st-top-actions">
        <NotificationBell api={api} user={user} />
        {copied?.ok && <span className="cc-copied" role="status">Support details copied · <button type="button" onClick={() => setShowDetails(true)}>Show</button></span>}
        <Menu label="Help" align="end" items={helpItems}
          trigger={<button type="button" className="st-top-icon st-help-menu" aria-label={unseen ? "Help, What's new has new entries" : "Help"} title="Help">
            <Icon name="help" size={16} />{unseen && <span className="st-news-dot" aria-hidden="true" />}</button>} />
        <Menu label="Your account" align="end" title={user.display_name + " · " + (user.roles?.length ? user.roles.join(", ") : user.role)}
          // round 3, item 9 (the user menu): My account holds the profile, sessions, API keys, password, two-step
          // sign-in and phone notifications; My devices the runners you work with
          items={[{ key: "account", label: "My account", description: "Your profile, roles, license seat and where you are signed in", onSelect: () => setAccount("profile") },
            { key: "devices", label: "My devices", description: "Your default runner and the runners you work with", onSelect: () => setAccount("devices") },
            ...(user.tenant ? [{ key: "switch", label: "Switch workspace", description: "Open another workspace you use", separatorBefore: true, onSelect: () => setSwitching(true) },
              ...(user.account_url ? [{ key: "website", label: "Your OneOfficeAutomation account", description: "Your workspaces, sign-in and details on the company website", onSelect: () => openTab(user.account_url!) }] : [])] : []),
            { key: "out", label: "Sign out", separatorBefore: true, onSelect: onSignOut }]} trigger={<button type="button" className="cc-user" aria-label={"Account: " + user.display_name} title={user.display_name}>
          {/* item 1 (A2): the person's initials in a round badge, then their name (the name gives way on narrow screens) */}
          <span className="cc-user-badge" aria-hidden="true">{initials(user.display_name)}</span><span className="cc-user-name" aria-hidden="true">{user.display_name}</span></button>} />
      </div>
      {newsFrom !== null && <WhatsNewDialog entries={news} seen={newsFrom} onClose={() => setNewsFrom(null)} />}
      {showDetails && copied && <Dialog open title="Support details" width={560} onClose={() => { setShowDetails(false); setCopied(null); }} footer={<>
        <Button kind="secondary" onClick={() => { navigator.clipboard?.writeText(copied.text).then(() => setCopied({ ...copied, ok: true }), () => {}); }}>Copy</Button>
        <Button kind="primary" onClick={() => { setShowDetails(false); setCopied(null); }}>Close</Button></>}>
        <p className="cc-list-hint">{copied.ok ? "Copied. Read it, then paste it into your support request." : "Copying did not work here: select the text and copy it."}</p>
        <pre className="cc-codes" aria-label="Support details text">{copied.text}</pre>
      </Dialog>}
      {switching && <SwitchWorkspaceDialog current={user.tenant ?? ""} accountUrl={user.account_url} onClose={() => setSwitching(false)} />}
      {feedback && feedbackKinds && <SendFeedbackDialog api={api} kinds={feedbackKinds} onClose={() => setFeedback(false)} />}
      {phone && <PhoneNotificationsDialog api={api} onClose={() => setPhone(false)} />}
      {keys && <ApiKeysDialog api={api} onClose={() => setKeys(false)} />}
      {account && <MyAccountDialog api={api} startTab={account} studio={studio} user={user} onClose={() => setAccount(null)} onApiKeys={() => { setAccount(null); setKeys(true); }}
        onPassword={() => { setAccount(null); onChangePassword(); }} onTwoStep={() => { setAccount(null); onTwoStep(); }} onPhone={() => { setAccount(null); setPhone(true); }} />}
    </header>
  );
}

/** Which One CommandCenter this is (Settings > General), so nobody changes production thinking it is test. */
export function EnvironmentLabel({ env }: { env: Environment }) {
  return <span className={"cc-env cc-env-" + env.colour} title="This environment">{env.label}</span>;
}

/** One search for the pages a person may open and the agents they may see; a run id goes straight to that run. */
function Search({ api, user, onPage }: { api: CrApi; user: CrUser; onPage: (id: string) => void }) {
  const [q, setQ] = useState("");
  const [open, setOpen] = useState(false);
  const [agents, setAgents] = useState<string[] | null>(null);
  const box = useRef<HTMLInputElement>(null);
  useEffect(() => {   // Ctrl K (or Cmd K) puts the cursor in the search
    const on = (e: KeyboardEvent) => { if (is(e, "app.search")) { e.preventDefault(); box.current?.focus(); } };
    addEventListener("keydown", on); return () => removeEventListener("keydown", on);
  }, []);
  const loadAgents = () => { if (agents == null && user.permissions.includes("repo.view")) api.agents().then((a) => setAgents(a.map((x) => x.path)), () => setAgents([])); };
  const t = q.trim().toLowerCase();
  const pages = useMemo(() => !t ? [] : MENU_SECTIONS.flatMap((s) => s.pages.filter((p) => canSee(p, user) && p.label.toLowerCase().includes(t))
    .map((p) => ({ id: p.id, label: p.label, where: sectionName(s.label) }))).slice(0, 8), [t, user]);
  const found = !t ? [] : (agents ?? []).filter((p) => p.toLowerCase().includes(t)).slice(0, 6);
  const run = /^run_[a-z0-9]+$/i.test(q.trim()) ? q.trim() : null;
  const go = (hash: string) => { setQ(""); setOpen(false); location.hash = hash; };
  return (
    <div className="cc-search" onBlur={(e) => { if (!e.currentTarget.contains(e.relatedTarget as Node)) setOpen(false); }}>
      <Icon name="search" size={15} />
      <input ref={box} type="search" aria-label="Search pages and agents" placeholder="Search pages and agents" value={q}
        onFocus={() => { setOpen(true); loadAgents(); }} onChange={(e) => { setQ(e.target.value); setOpen(true); }}
        onKeyDown={(e) => { if (e.key === "Escape") { setQ(""); setOpen(false); } if (e.key === "Enter" && run) go("#/activity?run=" + encodeURIComponent(run)); }} />
      <kbd className="cc-kbd">{keyOf("app.search").replace("+", " ")}</kbd>
      {open && t && <div className="cc-search-results" role="group" aria-label="Search results">
        {run && <a href={"#/activity?run=" + encodeURIComponent(run)} onClick={() => { setQ(""); setOpen(false); }}>Open the run {run}</a>}
        {pages.length > 0 && <><div className="cc-search-head">Pages</div>{pages.map((p) =>
          <button key={p.id} type="button" onClick={() => { setQ(""); setOpen(false); onPage(p.id); }}>{p.label}<span>{p.where}</span></button>)}</>}
        {found.length > 0 && <><div className="cc-search-head">Agents</div>{found.map((p) =>
          <a key={p} href={"#/automation?q=" + encodeURIComponent(agentName(p))} onClick={() => go("#/automation?q=" + encodeURIComponent(agentName(p)))}>{agentName(p)}<span>{p.includes("/") ? p.slice(0, p.lastIndexOf("/")) : ""}</span></a>)}</>}
        {!run && !pages.length && !found.length && <p>Nothing matches “{q.trim()}”.</p>}
      </div>}
    </div>
  );
}
