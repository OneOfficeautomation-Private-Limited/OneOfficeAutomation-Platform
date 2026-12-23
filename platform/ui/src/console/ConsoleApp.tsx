import { Fragment, lazy, Suspense, useEffect, useRef, useState, type FormEvent } from "react";
import { LeaveDialog, type Leaving } from "../shell/LeaveDialog";
import { commitField, keepBeforeSignOut, leaveGuard } from "../shell/leaveGuard";
import { CrApi, CrFailure, type CrUser, type Environment } from "../api/cr";
import { StudioApi } from "../api/client";
import { onSessionEnd } from "../api/sessionEnd";
import { Button, Field, HelpPanel, HelpProvider, Icon, inTextField, is, Notice, ShortcutsDialog, TextInput, MinorNotices, PageRetry, useFullTextOnHover } from "../components";
import { CommandMenu } from "../shell/CommandMenu";
import { PageFrame } from "../shell/PageFrame";
import { canSee, FIRST_PAGE, groupOf, MENU_GROUPS, MENU_SECTIONS } from "../shell/menu";
import { MODULE_PAGES } from "../modules/pages";
import { MOVED_PAGES } from "../modules/registry";
import { enableTableTools } from "./TableTools";
import { Activity } from "./Activity";
import { Audit } from "./Audit";
import { Connections } from "./Connections";
import { Devices } from "./Devices";
import { EnvironmentLocks } from "./EnvironmentLocks";
import { EventSubscriptions } from "./EventSubscriptions";
import { Globals } from "./Globals";
import { Home } from "./Home";
import { Inbox } from "./Inbox";
import { Licenses } from "./Licenses";
import { ModelConnections } from "./ModelConnections";
import { ModelNames } from "./ModelNames";
import { Queues } from "./Queues";
import { Roles } from "./Roles";
import { Schedules } from "./Schedules";
import { Settings } from "./Settings";
import { Repository, type PrivateGo } from "./Repository";
import { Teams } from "./Teams";
import { Templates } from "./Templates";
import { Toolkits } from "./Toolkits";
import { Triggers } from "./Triggers";
import { Users } from "./Users";
import { Breadcrumb, EnvironmentLabel, TopBar } from "./TopBar";
import { listKeys } from "./listKeys";
import { Vault } from "./Vault";
import { loadHelpConfig } from "../shell/helpCatalogue";
import { applyPreferences, loadPreferences, NO_PREFERENCES } from "../shell/preferences";
import { usePageBadges } from "../shell/pageBadges";
import { HelpLinks } from "../shell/HelpLinks";

/** The pages this console shows itself so far; every other page opens in today's console. */
/** The kernel's pages this console shows itself, and every module page (modules/<id>/pages.tsx); other pages open in today's console. */
const LOCAL = new Set<string>(["status", "activity", "audit", "aliases", "automation", "connections", "credentials", "devices", "events", "globals", "inbox", "licenses", "locks", "queues", "roles", "savedconn", "schedules", "settings", "teams", "templates", "toolkits", "triggers", "users"].concat(Object.keys(MODULE_PAGES)));
/** Pages that became tabs of another page (insights: item 7, 1 Nov 2026): their old addresses open the tab, so links keep working. */
const MOVED = MOVED_PAGES;
/** The page in the address (#/activity, or #/activity?run=<id> for one run), so a page can be linked to and the browser's Back works. */
const pageOf = (hash: string) => {
  const [path, query] = hash.replace(/^#\/?/, "").split("?");
  const id = path.split("/")[0];   // #/automation/private: the Agents page on its Private tab
  const moved = MOVED[id];
  if (moved) { const q = new URLSearchParams(query ?? ""); q.set("tab", moved[1]); history.replaceState(null, "", "#/" + moved[0] + "?" + q.toString()); return moved[0]; }
  return LOCAL.has(id) ? id : "home";
};
/** Which tab of Agents the address opens (fix list 27 Nov, item 3b): #/automation/private, #/automation/private/new (Create > New agent). */
const agentsTabOf = (hash: string) => { const p = hash.replace(/^#\/?/, "").split("?")[0].split("/"); return p[0] === "automation" && p[1] === "private" ? (p[2] === "new" ? "new" : "private") : "public"; };
/** Studio's workspace, shown on the Private tab when Studio runs on this computer (option P1): loaded only when opened. */
const StudioApp = lazy(() => import("../studio/App").then((m) => ({ default: m.App })));
/** Today's console, which this one is served beside (at <base>/next/). */

/**
 * The rebuilt One CommandCenter console (C0, docs/architecture/12-ui-redesign.md): sign-in, the menu by task shared with
 * Studio, and Home. A page that is not rebuilt yet opens in today's console from the menu, so nothing here is a
 * placeholder; both consoles share the session, so no second sign-in is needed.
 */
export function ConsoleApp({ api: given }: { api?: CrApi }) {
  // one client for the life of the page: a new one on each render would re-run every effect that depends on it
  const [api] = useState(() => given ?? new CrApi());
  const [user, setUser] = useState<CrUser | null | undefined>(undefined);   // undefined: still asking
  const [page, setPageState] = useState(() => pageOf(location.hash));
  const [agentsTab, setAgentsTab] = useState(() => agentsTabOf(location.hash));
  const [editing, setEditing] = useState(false);   // an item open in the Private workspace: the menu folds, as Studio's
  const [studioApi] = useState(() => new StudioApi(new URL("../studio/api/", location.href).toString()));
  useEffect(() => { if (user) loadHelpConfig(); }, [user]);   // where Docs and Video point (round 3, item 6)
  // G4: the person's text size, density, language of dates, time zone and clock; signed out, the browser's own
  useEffect(() => {
    if (!user) { applyPreferences(NO_PREFERENCES); return; }
    if (typeof api.request !== "function") return;
    loadPreferences(api, user.id).then((r) => applyPreferences(r.prefs), () => {});
  }, [user?.id]);   // eslint-disable-line react-hooks/exhaustive-deps
  const badgeOf = usePageBadges(user?.id ?? null, page);   // New and Preview in the menu, per person (Phase 3.10)
  // 14 Nov 2026: a click in the menu always opens the page fresh, at its list, even when it is the page already open
  // with an agent, a run or a person shown (it used to stay on that view, which felt stuck)
  const [visit, setVisit] = useState(0);
  // item 2 (23 Dec 2026): every way out of a page with unsaved work asks first (shell/leaveGuard.ts)
  const [leaving, setLeaving] = useState<Leaving | null>(null);
  const place = useRef(location.hash);   // the address shown, to stay on when Back or a link is refused
  const guarded = (go: () => void) => {
    const g = leaveGuard();
    if (g) commitField();
    const names = g?.unsaved() ?? [];
    if (names.length) setLeaving({ names, keepsDrafts: g!.keepsDrafts(), go }); else go();
  };
  const goTo = (id: string) => { location.hash = id === "home" ? "" : "/" + id; place.current = location.hash; setPageState(id); setAgentsTab("public"); setVisit((n) => n + 1); };
  const setPage = (id: string) => guarded(() => goTo(id));
  const [repoRequest, setRepoRequest] = useState<PrivateGo["request"] | null>(null);   // an agent's Edit, Clone or Copy to Private
  const openPrivate = (go: PrivateGo = {}) => {
    location.hash = "/automation/private" + (go.startNew ? "/new" : "");
    setAgentsTab(go.startNew ? "new" : "private"); setRepoRequest(go.request ?? null);
  };
  const openPublic = () => guarded(() => { location.hash = "/automation"; place.current = location.hash; setAgentsTab("public"); });
  useEffect(() => {
    const show = (hash: string) => { place.current = hash; setPageState(pageOf(hash)); setAgentsTab(agentsTabOf(hash)); };
    const on = () => {
      const to = location.hash, g = leaveGuard();
      const stays = pageOf(to) === "automation" && agentsTabOf(to) !== "public";   // still the workspace
      if (g && !stays && to !== place.current) {
        commitField();
        if (g.unsaved().length) {
          history.pushState(null, "", place.current || location.pathname + location.search);   // Back or a link: the page stays until the person has chosen
          guarded(() => { place.current = to; location.hash = to; show(to); });
          return;
        }
      }
      show(to);
    };
    addEventListener("hashchange", on); return () => removeEventListener("hashchange", on);
  }, []);   // eslint-disable-line react-hooks/exhaustive-deps
  const [notice, setNotice] = useState<string | null>(null);
  useFullTextOnHover();   // cut-off text shows in full on hover (13 Nov 2026, item 11)
  const [reloads, setReloads] = useState(0);   // Retry on a page that could not load mounts it again (E2b)
  const [showKeys, setShowKeys] = useState(false);   // ? or Help > Keyboard shortcuts
  useEffect(() => {
    const on = (e: KeyboardEvent) => {
      if (!inTextField(e) && is(e, "app.shortcuts")) { e.preventDefault(); setShowKeys(true); }
      // / from the menu, the top bar or nowhere in particular: the page's own list search (inside the page, listKeys does it)
      else if (!e.defaultPrevented && !inTextField(e) && is(e, "list.search") && !document.querySelector("[role=dialog]")) {
        const box = document.querySelector<HTMLInputElement>(".cc-main .cc-list-search input, .cc-main input[aria-label^='Search']");
        if (box) { e.preventDefault(); box.focus(); box.select(); }
      }
    };
    addEventListener("keydown", on); return () => removeEventListener("keydown", on);
  }, []);
  const [studio, setStudio] = useState(false);
  // 26 Nov 2026: no Home; an address with no page opens Build > Agents, or the first page the person may see
  useEffect(() => {
    if (!user || (page !== "home" && page !== "setup")) return;   // #/setup: the install guide left the console (16 Dec 2026)
    const viewer = { permissions: user.permissions, leadsTeam: user.leads_team };
    const pages = MENU_SECTIONS.flatMap((s) => s.pages).filter((p) => LOCAL.has(p.id) && canSee(p, viewer));
    const to = pages.find((p) => p.id === FIRST_PAGE)?.id ?? pages[0]?.id ?? "status";
    history.replaceState(null, "", "#/" + to);
    setPageState(to);
  }, [user, page]);
  useEffect(() => enableTableTools(), []);   // widen, narrow and filter the columns of every table
  useEffect(() => {
    api.me().then(setUser, () => setUser(null));
    api.studio().then(setStudio, () => setStudio(false));
  }, [api]);
  // Settings: sign out after idle_minutes without a key press, click, scroll or touch in this console (pages that refresh
  // themselves keep the server's session alive, so the browser decides what idle is)
  const [idleOut, setIdleOut] = useState(0);
  const idle = user ? user.idle_minutes ?? 0 : 0;
  useEffect(() => {
    if (!idle) return;
    let last = Date.now();
    const seen = () => { last = Date.now(); };
    const kinds = ["keydown", "pointerdown", "wheel", "touchstart"];
    kinds.forEach((k) => addEventListener(k, seen, { passive: true }));
    let going = false;
    const timer = setInterval(() => {
      if (going || Date.now() - last < idle * 60_000) return;
      going = true;
      // nobody is there to ask: unsaved work in the workspace is kept as drafts, then the session ends
      const out = () => { api.logout().catch(() => { /* already signed out */ }); setLeaving(null); setIdleOut(idle); setUser(null); };
      if (leaveGuard()) void keepBeforeSignOut().then(out); else out();
    }, 15_000);
    return () => { kinds.forEach((k) => removeEventListener(k, seen)); clearInterval(timer); };
  }, [api, idle]);
  // RU-058: a session that ended (timed out on the server, or signed out elsewhere) shows the sign-in page for every page
  // alike, with why, instead of old data and "Account: …"; after signing in the same page opens again, fresh
  const [ended, setEnded] = useState(false);
  const signedIn = useRef(false);
  signedIn.current = !!user;
  useEffect(() => onSessionEnd(() => {
    if (!signedIn.current) return;
    const out = () => { setLeaving(null); setEnded(true); setUser(null); };
    if (leaveGuard()) void keepBeforeSignOut().then(out); else out();
  }), []);
  // coming back to the tab: ask once whether the session is still there (a refusal ends it as above)
  useEffect(() => {
    if (!user) return;
    let asked = 0;
    const check = () => {
      if (document.visibilityState !== "visible" || Date.now() - asked < 30_000) return;
      asked = Date.now();
      api.me().catch(() => { /* an ended session is announced by the client; anything else is for the page */ });
    };
    addEventListener("focus", check); document.addEventListener("visibilitychange", check);
    return () => { removeEventListener("focus", check); document.removeEventListener("visibilitychange", check); };
  }, [api, !!user]);   // eslint-disable-line react-hooks/exhaustive-deps
  const [changing, setChanging] = useState(false);   // changing one's password (before it expires, or from Your account)
  const [twoStep, setTwoStep] = useState(false);   // turning on two-step sign-in from Your account

  if (user === undefined) return <div className="cc-loading" role="status">Loading…</div>;
  if (user === null) return <SignIn api={api} onIn={(u) => { setIdleOut(0); setEnded(false); setUser(u); }}
    note={idleOut ? "Signed out after " + idleOut + " minutes without activity." : ended ? "Your session has ended. Sign in again to go on where you were." : null} />;
  // the steps a sign-in may still need, before anything else: a new password, then two-step sign-in
  if (user.must_change) return <ChangePassword api={api} onDone={setUser} />;
  if (changing) return <ChangePassword api={api} onDone={(u) => { setChanging(false); setUser(u); setNotice("Your password is changed."); }} onCancel={() => setChanging(false)} />;
  if (user.mfa_setup_required) return <TwoStepSetup api={api} onDone={setUser} />;
  if (twoStep) return <TwoStepSetup api={api} onDone={(u) => { setTwoStep(false); setUser(u); setNotice("Two-step sign-in is on."); }} />;

  const signOut = () => guarded(() => { void (async () => {
    if (leaveGuard()) await keepBeforeSignOut();   // Leave without saving keeps the drafts, as leaving for another page does
    try { await api.logout(); } catch { /* already signed out */ }
    setUser(null); goTo("home");
  })(); });
  const hrefFor = (id: string) => "#/" + id;
  // a menu entry of several pages (board B1): its pages are the tab row, so a page's own views show as a switch
  const entry = groupOf(page);
  const inGroup = !!entry && MENU_SECTIONS.flatMap((s) => s.pages).filter((p) => entry.pages.includes(p.id) && canSee(p, { permissions: user.permissions, leadsTeam: user.leads_team })).length > 1;   // every page is the console's own (the classic console is gone, 13 Nov 2026)

  return (
    <div className="st-app cc-app">
      <TopBar api={api} user={user} page={page} onPage={setPage} onSignOut={signOut} onShortcuts={() => setShowKeys(true)} onChangePassword={() => guarded(() => setChanging(true))} onTwoStep={() => guarded(() => setTwoStep(true))} studio={studio} />
      {showKeys && <ShortcutsDialog app="console" onClose={() => setShowKeys(false)} />}
      {leaving && <LeaveDialog leaving={leaving} onStay={() => setLeaving(null)} />}
      {user.announcement && <div className="st-notice" role="status"><span>{user.announcement}</span></div>}
      {user.license_banner && <div className="st-alert" role="alert"><span>{user.license_banner}</span></div>}
      {user.password_expires_in_days !== undefined && <div className="st-notice" role="status">
        <span>Your password must be changed {user.password_expires_in_days === 0 ? "today" : "within " + user.password_expires_in_days + " day" + (user.password_expires_in_days === 1 ? "" : "s")}.</span>
        <Button kind="secondary" onClick={() => guarded(() => setChanging(true))}>Change it now</Button></div>}
      {notice && <Notice text={notice} onClose={() => setNotice(null)} />}
      <MinorNotices />
      <HelpProvider><div className="st-body">
        <CommandMenu sections={MENU_SECTIONS} current={page} local={LOCAL} onLocal={setPage} hrefFor={hrefFor} editing={editing}
          viewer={{ permissions: user.permissions, leadsTeam: user.leads_team }} console groups={MENU_GROUPS} badgeOf={badgeOf} />
        <main className={"st-main cc-main" + (inGroup ? " cc-in-group" : "")} onKeyDown={listKeys}>
          <Breadcrumb user={user} page={page} onPage={setPage} />
          {/* fix list 27 Nov, items 3d and 3e (board B1): the page's title is its menu entry's name, and the entry's
              pages are its one tab row under the header (each page draws <PageTitle> and <PageTabs />) */}
          <PageFrame.Provider value={{ entry: groupOf(page)?.label ?? null, tabs: <GroupTabs page={page} user={user} onPage={setPage} hrefFor={hrefFor} /> }}>
          <PageRetry.Provider value={() => setReloads((n) => n + 1)}><Fragment key={page + ":" + reloads + ":" + visit}>
          {page === "status" && <Home api={api} user={user} pageHref={hrefFor} />}
          {MODULE_PAGES[page]?.({ api, user, onNotice: setNotice, setPage, studio })}
          {page === "activity" && <Activity api={api} user={user} onNotice={setNotice} />}
          {page === "devices" && <Devices api={api} user={user} onNotice={setNotice} />}
          {page === "locks" && <EnvironmentLocks api={api} user={user} onNotice={setNotice} />}
          {page === "users" && <Users api={api} user={user} onNotice={setNotice} />}
          {page === "roles" && <Roles api={api} onNotice={setNotice} />}
          {page === "teams" && <Teams api={api} user={user} onNotice={setNotice} />}
          {page === "credentials" && <Vault api={api} user={user} onNotice={setNotice} />}
          {page === "audit" && <Audit api={api} onNotice={setNotice} permissions={user.permissions} />}
          {page === "events" && <EventSubscriptions api={api} onNotice={setNotice} />}
          {page === "licenses" && <Licenses api={api} user={user} onNotice={setNotice} />}
          {page === "settings" && <Settings api={api} onNotice={setNotice} />}
          {page === "inbox" && <Inbox api={api} user={user} onNotice={setNotice} />}
          {page === "schedules" && <Schedules api={api} user={user} onNotice={setNotice} />}
          {page === "triggers" && <Triggers api={api} user={user} onNotice={setNotice} />}
          {page === "queues" && <Queues api={api} user={user} onNotice={setNotice} />}
          {page === "globals" && <Globals api={api} user={user} onNotice={setNotice} />}
          {page === "savedconn" && <Connections api={api} user={user} onNotice={setNotice} />}
          {page === "toolkits" && <Toolkits api={api} user={user} onNotice={setNotice} />}
          {page === "connections" && <ModelConnections api={api} user={user} onNotice={setNotice} />}
          {page === "aliases" && <ModelNames api={api} user={user} onNotice={setNotice} />}
          {page === "automation" && (agentsTab !== "public" && studio && user.permissions.includes("repo.checkin")
            ? <Suspense fallback={<p className="st-pad">Loading your workspace…</p>}>
                <StudioApp api={studioApi} embedded={{ onPublic: openPublic, onEditing: setEditing, startNew: agentsTab === "new", request: repoRequest ?? undefined }} /></Suspense>
            : <Repository api={api} user={user} onNotice={setNotice} studio={studio} onPrivate={openPrivate} />)}
          {page === "templates" && <Templates api={api} user={user} onNotice={setNotice} />}
          </Fragment></PageRetry.Provider>
          </PageFrame.Provider>
        </main>
        <HelpPanel page={page} links={<HelpLinks k={"page:" + page} long />} />
      </div></HelpProvider>
    </div>
  );
}

/**
 * The pages of the current page's group (option B, 8 Nov 2026) as tabs above it: Start agents shows Schedules,
 * Triggers, Agent APIs and Upcoming runs; each tab is its own page and address. Only pages the person may see; none for a group of one.
 */
function GroupTabs({ page, user, onPage, hrefFor }: { page: string; user: CrUser; onPage: (id: string) => void; hrefFor: (id: string) => string }) {
  const group = groupOf(page);
  if (!group) return null;
  const pages = MENU_SECTIONS.flatMap((s) => s.pages).filter((p) => group.pages.includes(p.id) && canSee(p, { permissions: user.permissions, leadsTeam: user.leads_team }));
  pages.sort((a, b) => group.pages.indexOf(a.id) - group.pages.indexOf(b.id));
  if (pages.length < 2) return null;
  return <nav className="cc-group-tabs ov-tabs cc-ins-tabs" aria-label={group.label}>
    {pages.map((p) => LOCAL.has(p.id)
      ? <button key={p.id} type="button" className="cc-group-tab ov-tab" aria-current={p.id === page ? "page" : undefined} onClick={() => onPage(p.id)}>{p.label}</button>
      : <a key={p.id} className="cc-group-tab ov-tab" href={hrefFor(p.id)}>{p.label}</a>)}
  </nav>;
}

/**
 * Sign in with a user name and password, then a code when two-step sign-in is on; or with the organisation's identity
 * provider (OpenID Connect or SAML, when set up), which brings the person back to this page. Local accounts, such as
 * the administrator, can always sign in with their password, so a broken single sign-on never locks everyone out.
 */
function SignIn({ api, onIn, note }: { api: CrApi; onIn: (u: CrUser) => void; note?: string | null }) {
  const [sso, setSso] = useState<{ oidc: string | null; saml: string | null; notice: { text: string; accept: boolean } | null; environment: Environment | null; directory: boolean }>({ oidc: null, saml: null, notice: null, environment: null, directory: false });
  // the sign-in notice (Settings): shown above the form, and ticked before signing in when it must be accepted
  const [accepted, setAccepted] = useState(false);
  const mustAccept = !!sso.notice?.accept && !accepted;
  useEffect(() => { api.ssoInfo().then(setSso, () => {}); }, [api]);
  const back = location.pathname + location.hash;
  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");
  const [code, setCode] = useState("");
  const [mfaToken, setMfaToken] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true); setError(null);
    try {
      const r = mfaToken ? await api.loginCode(mfaToken, code.trim()) : await api.login(username.trim(), password, accepted);
      setPassword("");
      if (r.mfa_required && r.mfa_token) { setMfaToken(r.mfa_token); return; }
      onIn(r.user ?? await api.me());
    } catch (err) {
      if (err instanceof CrFailure && err.code === "CR.MFA_EXPIRED") { setMfaToken(null); setCode(""); }
      setError(err instanceof Error ? err.message : String(err));
    } finally { setBusy(false); }
  };
  return (
    <div className="cc-signin cc-app">
      <form className="cc-signin-card" onSubmit={submit} aria-label="Sign in">
        <img className="cc-signin-logo" src="/logo-full.png" alt="ONEOFFICEAUTOMATION" /><div className="st-brand cc-signin-brand">One CommandCenter</div>
        {note && <p className="cc-signin-note" role="status">{note}</p>}
        {sso.environment && <div className="cc-signin-env"><EnvironmentLabel env={sso.environment} /></div>}
        {sso.directory && !mfaToken && <p className="cc-signin-note">Your Windows (directory) user name and password work here.</p>}
        {sso.notice && !mfaToken && <div className="cc-signin-notice" role="note" aria-label="Sign-in notice">
          <p>{sso.notice.text}</p>
          {sso.notice.accept && <label className="st-check-line"><input type="checkbox" checked={accepted} onChange={(e) => setAccepted(e.target.checked)} /> I have read and accept this</label>}
        </div>}
        {mfaToken
          ? <Field label="Code from your authenticator app">{(id) => <TextInput id={id} autoFocus value={code} inputMode="numeric" autoComplete="one-time-code" onChange={(e) => setCode(e.target.value)} />}</Field>
          : <>
            <Field label="User name">{(id) => <TextInput id={id} autoFocus value={username} autoComplete="username" onChange={(e) => setUsername(e.target.value)} />}</Field>
            <Field label="Password">{(id) => <TextInput id={id} type="password" value={password} autoComplete="current-password" onChange={(e) => setPassword(e.target.value)} />}</Field>
          </>}
        {error && <p className="cc-error" role="alert">{error}</p>}
        <Button kind="primary" type="submit" disabled={busy || (mfaToken ? !code.trim() : !username.trim() || !password || mustAccept)}>{busy ? "Signing in…" : mfaToken ? "Continue" : "Sign in"}</Button>
        {mfaToken && <Button kind="plain" type="button" onClick={() => { setMfaToken(null); setCode(""); setError(null); }}>Back</Button>}
        {!mfaToken && (sso.oidc || sso.saml) && <>
          <div className="cc-or" aria-hidden="true">or</div>
          {sso.oidc && !mustAccept && <a className="ui-btn ui-btn-secondary cc-sso" href={api.ssoStart("oidc", back)}><Icon name="person" size={14} />{sso.oidc}</a>}
          {sso.saml && !mustAccept && <a className="ui-btn ui-btn-secondary cc-sso" href={api.ssoStart("saml", back)}><Icon name="person" size={14} />{sso.saml}</a>}
          {mustAccept && <p className="cc-none">Accept the notice above to sign in with your organisation account.</p>}
        </>}
        <p className="cc-signin-alt">Forgot your password? An administrator can reset it.</p>
      </form>
    </div>
  );
}

/** The first sign-in with a password an administrator set, or after a reset: the person chooses their own. */
function ChangePassword({ api, onDone, onCancel }: { api: CrApi; onDone: (u: CrUser) => void; onCancel?: () => void }) {
  const [current, setCurrent] = useState("");
  const [next, setNext] = useState("");
  const [again, setAgain] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (next !== again) { setError("The new passwords do not match."); return; }
    setBusy(true); setError(null);
    try { await api.changePassword(current, next); setCurrent(""); setNext(""); setAgain(""); onDone(await api.me()); }
    catch (err) { setError(err instanceof Error ? err.message : String(err)); }
    finally { setBusy(false); }
  };
  return (
    <div className="cc-signin cc-app">
      <form className="cc-signin-card" onSubmit={submit} aria-label="Choose your password">
        <img className="cc-signin-logo" src="/logo-full.png" alt="ONEOFFICEAUTOMATION" /><div className="st-brand cc-signin-brand">One CommandCenter</div>
        <p>{onCancel ? "Choose a new password." : "Choose your own password before you go on."}</p>
        <Field label="Current password">{(id) => <TextInput id={id} type="password" value={current} autoComplete="current-password" onChange={(e) => setCurrent(e.target.value)} />}</Field>
        <Field label="New password">{(id) => <TextInput id={id} type="password" value={next} autoComplete="new-password" onChange={(e) => setNext(e.target.value)} />}</Field>
        <Field label="New password again">{(id) => <TextInput id={id} type="password" value={again} autoComplete="new-password" onChange={(e) => setAgain(e.target.value)} />}</Field>
        {error && <p className="cc-error" role="alert">{error}</p>}
        <Button kind="primary" type="submit" disabled={busy || !current || !next || !again}>{busy ? "Saving..." : "Save and continue"}</Button>
        {onCancel && <Button kind="plain" type="button" onClick={onCancel}>Not now</Button>}
      </form>
    </div>
  );
}

/**
 * Two-step sign-in when the administrator requires it: a key for an authenticator app, a code to turn it on, then
 * the recovery codes, shown once.
 */
function TwoStepSetup({ api, onDone }: { api: CrApi; onDone: (u: CrUser) => void }) {
  const [key, setKey] = useState<{ secret: string; otpauth_uri: string } | null>(null);
  const [code, setCode] = useState("");
  const [recovery, setRecovery] = useState<string[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => { api.mfaSetup().then(setKey, (e) => setError(e instanceof Error ? e.message : String(e))); }, [api]);
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    try { setRecovery((await api.mfaEnable(code.trim())).recovery_codes); }
    catch (err) { setError(err instanceof Error ? err.message : String(err)); }
  };
  return (
    <div className="cc-signin cc-app">
      {recovery ? (
        <div className="cc-signin-card" role="region" aria-label="Recovery codes">
          <img className="cc-signin-logo" src="/logo-full.png" alt="ONEOFFICEAUTOMATION" /><div className="st-brand cc-signin-brand">One CommandCenter</div>
          <p>Two-step sign-in is on. Keep these recovery codes somewhere safe: each one signs you in once if you lose your phone. They are shown only now.</p>
          <pre className="cc-codes">{recovery.join("\n")}</pre>
          <Button kind="primary" onClick={async () => onDone(await api.me())}>I have saved them</Button>
        </div>
      ) : (
        <form className="cc-signin-card" onSubmit={submit} aria-label="Set up two-step sign-in">
          <img className="cc-signin-logo" src="/logo-full.png" alt="ONEOFFICEAUTOMATION" /><div className="st-brand cc-signin-brand">One CommandCenter</div>
          <p>Your administrator requires a code from an authenticator app as well as your password.</p>
          <p>1. In an authenticator app (Microsoft Authenticator, Google Authenticator or another time-based app), add an account with this key:</p>
          {key ? <><code className="cc-key">{key.secret}</code><a className="cc-signin-alt" href={key.otpauth_uri}>On a phone: open it in the app</a></> : !error && <p className="st-muted" role="status">Loading...</p>}
          <Field label="2. The 6-digit code the app shows">{(id) => <TextInput id={id} value={code} inputMode="numeric" autoComplete="one-time-code" maxLength={6} onChange={(e) => setCode(e.target.value)} />}</Field>
          {error && <p className="cc-error" role="alert">{error}</p>}
          <Button kind="primary" type="submit" disabled={!key || code.trim().length < 6}>Turn on</Button>
        </form>
      )}
    </div>
  );
}
