import "./consoleApi";
import { useCallback, useEffect, useState } from "react";
import type { CrApi } from "../../api/cr";
import type { AppInfo, MyAppsPage } from "./consoleApi";
import { Button, FilterSummary, HelpButton, type HelpTopic, PageError, Pager, Select, TextInput, addressQuery, chipsOf, setAddressKeys, useListState, useRowsPerPage } from "../../components";
import { RefreshButton, rowClick, when } from "../../console/ListParts";
import { PageTabs, PageTitle } from "../../shell/PageFrame";
import { PageIntro } from "../../shell/PageIntro";
import { AppView } from "./Apps";
import { AppSubmissionsList } from "./AppSubmissions";

const HELP: HelpTopic = { title: "My apps", about: "The apps shared with you. Open one to fill it in, press its buttons and see its results.",
  items: [
    { name: "Views", text: "All your apps, your favourites, the ones you opened lately, and My submissions: what you sent from each app and what came of it." },
    { name: "Star", text: "Keeps an app under Favourites." },
  ] };

/**
 * Run > My apps (A16): the apps shared with the person, for people who use apps but do not make them. Only live apps
 * shared with them by name, team or role are listed; one opens in place, and its address (#/my-apps?app=<id>) can be
 * bookmarked. Run review M9 (21 Dec 2026): searched, filtered by folder and paged on the server (the address keeps
 * q, folder, view and page), with favourites and recently opened apps; M3: My submissions, across apps (view=submissions)
 * or of the open app (subs=1).
 */
const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const VIEWS = [["all", "All"], ["favourites", "Favourites"], ["recent", "Recent"], ["submissions", "My submissions"]] as const;

export function MyApps({ api }: { api: CrApi }) {
  const [data, setData] = useState<MyAppsPage | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [open, setOpen] = useState<string | null>(() => addressQuery().get("app"));
  const [subs, setSubs] = useState(() => addressQuery().get("subs") === "1");
  const [openName, setOpenName] = useState("");
  const filters = useListState({ page: "my-apps", keys: ["q", "folder", "view", "status", "page"], text: ["q"], active: !open });
  const [size, setSize] = useRowsPerPage("my-apps", 50);
  const { q, folder, view, status } = filters.values;
  const load = useCallback(() => {
    if (view === "submissions") return;
    api.myApps({ q: q.trim() || undefined, folder: folder || undefined, view: view || undefined, offset: (filters.page - 1) * size, limit: size })
      .then((d) => { setData(d); setError(null); }, (e) => setError(message(e)));
  }, [api, q, folder, view, filters.page, size]);
  useEffect(() => { if (!open) load(); }, [load, open]);
  useEffect(() => {
    const sync = () => { if (!location.hash.startsWith("#/my-apps")) return; const a = addressQuery(); setOpen(a.get("app")); setSubs(a.get("subs") === "1"); };
    window.addEventListener("hashchange", sync);
    return () => window.removeEventListener("hashchange", sync);
  }, []);
  const go = (id: string | null, name = "") => { setOpen(id); setSubs(false); setOpenName(name); setAddressKeys("my-apps", { app: id, app_page: null, subs: null }); };
  const showSubs = (on: boolean) => { setSubs(on); setAddressKeys("my-apps", { subs: on ? "1" : null }); };
  const [subPage, setSubPage] = useState(1);
  const [subStatus, setSubStatus] = useState("");
  const star = (a: AppInfo) => api.favouriteApp(a.id, !a.favourite).then(load, (e) => setError(message(e)));

  if (open && subs) return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-mysubs-title">
      <header className="cc-list-head">
        <Button kind="plain" onClick={() => showSubs(false)}>{"← " + (openName || "The app")}</Button>
        <h1 id="cc-mysubs-title">My submissions</h1><span className="ov-fill" />
      </header>
      <AppSubmissionsList api={api} appId={open} status={subStatus} onStatus={(s) => { setSubStatus(s); setSubPage(1); }} page={subPage} onPage={setSubPage} />
    </section>);
  if (open) return <AppView key={open} api={api} appId={open} backLabel="← My apps" onBack={() => go(null)} onSubmissions={() => showSubs(true)} onLoaded={(a) => setOpenName(a.name)}
    keepDraft initialPage={addressQuery().get("app_page") ?? undefined} onPage={(p) => setAddressKeys("my-apps", { app_page: p })} />;

  const counts = data?.counts;
  const label = (k: string, l: string) => l + (counts && k !== "submissions" ? " (" + (counts as Record<string, number>)[k] + ")" : "");
  const list = data?.apps ?? null;
  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-myapps-title">
      <header className="cc-list-head">
        <PageTitle id="cc-myapps-title" name="My apps" /><HelpButton topic={HELP} /><PageIntro k="page:my-apps" />
        {counts && <span className="cc-list-count">{counts.all + (counts.all === 1 ? " app" : " apps")}</span>}
        <span className="ov-fill" />
      </header><PageTabs />
      <div className="cc-inline" role="tablist" aria-label="Views">
        {VIEWS.map(([k, l]) => <Button key={k} kind={(view || "all") === k ? "secondary" : "plain"} role="tab" aria-selected={(view || "all") === k}
          onClick={() => filters.set({ view: k === "all" ? "" : k })}>{label(k, l)}</Button>)}
      </div>
      {error && <PageError text={error} />}
      {view === "submissions" ? <AppSubmissionsList api={api} appId={null} status={status} onStatus={(s) => filters.set({ status: s })} page={filters.page} onPage={filters.setPage} /> : <>
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <span className="cc-list-search"><TextInput type="search" aria-label="Search my apps" placeholder="Search my apps" value={q} onChange={(e) => filters.set({ q: e.target.value })} /></span>
          {data && data.folders.length > 0 && <Select aria-label="Folder" value={folder} onChange={(e) => filters.set({ folder: e.target.value })}
            options={[{ value: "", label: "Any folder" }, { value: "/", label: "Top level" }, ...data.folders.map((f) => ({ value: f, label: f }))]} />}
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="My apps tools"><RefreshButton onClick={load} /></div>
      </div>
      <div className="cc-list-panel">
        <FilterSummary table="My apps" shown={data?.total ?? null} noun={["app", "apps"]} onClear={() => filters.reset(["view"])}
          chips={chipsOf(filters, [{ key: "q", label: "Search", text: (v) => v }, { key: "folder", label: "Folder", text: (v) => v === "/" ? "Top level" : v }])} />
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="My apps">
            <thead><tr><th scope="col" className="cc-list-menu"><span className="st-sr">Favourite</span></th><th scope="col">App</th><th scope="col">What it is for</th>
              <th scope="col">Folder</th><th scope="col">{view === "recent" ? "Last opened" : "Last changed"}</th></tr></thead>
            <tbody>
              {(list ?? []).map((a) => <tr key={a.id} onClick={rowClick(() => go(a.id, a.name))}>
                <td className="cc-list-menu"><button type="button" className="cc-link" aria-pressed={!!a.favourite}
                  aria-label={(a.favourite ? "Remove " : "Add ") + a.name + (a.favourite ? " from favourites" : " to favourites")} title={a.favourite ? "Favourite" : "Add to favourites"}
                  onClick={() => star(a)}>{a.favourite ? "★" : "☆"}</button></td>
                <td><button type="button" className="cc-link" onClick={() => go(a.id, a.name)}><strong>{a.name}</strong></button>
                  {a.acts_as_active === false && <span className="cc-tag" title="Ask the app's maker to name a new owner">not working: its owner is switched off</span>}</td>
                <td className="cc-clip cc-fill" title={a.description ?? undefined}>{a.description ?? ""}</td>
                <td>{a.folder || <span className="cc-none">Top level</span>}</td>
                <td>{when(view === "recent" ? a.last_opened ?? undefined : a.updated)}</td></tr>)}
              {list && !list.length && <tr className="is-static"><td colSpan={5} className="cc-none">{counts?.all
                ? view === "favourites" ? "No favourites yet. Mark an app with ☆ to keep it here." : view === "recent" ? "No apps opened yet." : "No app matches."
                : "No apps are shared with you yet. Ask the person who makes apps to add you."}</td></tr>}
              {!list && !error && <tr className="is-static"><td colSpan={5} className="cc-none" role="status">Loading…</td></tr>}
            </tbody>
          </table>
        </div>
        {data && <Pager total={data.total} page={filters.page} size={size} onPage={filters.setPage} onSize={setSize} />}
      </div></>}
    </section>
  );
}
