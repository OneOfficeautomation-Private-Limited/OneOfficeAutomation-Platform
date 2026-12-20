import { useCallback, useEffect, useMemo, useState } from "react";
import type { CrApi } from "../../api/cr";
import type { AppInfo } from "./consoleApi";
import { PageError, TextInput, addressQuery, setAddressKeys } from "../../components";
import { RefreshButton, rowClick, when } from "../../console/ListParts";
import { PageTabs, PageTitle } from "../../shell/PageFrame";
import { PageIntro } from "../../shell/PageIntro";
import { AppView } from "./Apps";

/**
 * Run > My apps (A16): the apps shared with the person, for people who use apps but do not make them. Only live apps
 * shared with them by name, team or role are listed (not every app an app maker may see); one opens in place, and its
 * address (#/my-apps?app=<id>) can be bookmarked.
 */
const message = (e: unknown) => e instanceof Error ? e.message : String(e);

export function MyApps({ api }: { api: CrApi }) {
  const [list, setList] = useState<AppInfo[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [q, setQ] = useState("");
  const [open, setOpen] = useState<string | null>(() => addressQuery().get("app"));
  const load = useCallback(() => api.apps(true).then((l) => { setList(l.filter((a) => a.status !== "draft")); setError(null); }, (e) => setError(message(e))), [api]);
  useEffect(() => { load(); }, [load]);
  useEffect(() => {
    const sync = () => { if (location.hash.startsWith("#/my-apps")) setOpen(addressQuery().get("app")); };
    window.addEventListener("hashchange", sync);
    return () => window.removeEventListener("hashchange", sync);
  }, []);
  const go = (id: string | null) => { setOpen(id); setAddressKeys("my-apps", { app: id, app_page: null }); };
  const shown = useMemo(() => { const w = q.trim().toLowerCase();
    return (list ?? []).filter((a) => !w || (a.name + " " + (a.description ?? "") + " " + (a.folder ?? "")).toLowerCase().includes(w)); }, [list, q]);
  if (open) return <AppView key={open} api={api} appId={open} backLabel="← My apps" onBack={() => go(null)}
    initialPage={addressQuery().get("app_page") ?? undefined} onPage={(p) => setAddressKeys("my-apps", { app_page: p })} />;
  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-myapps-title">
      <header className="cc-list-head">
        <PageTitle id="cc-myapps-title" name="My apps" /><PageIntro k="page:my-apps" />
        {list && <span className="cc-list-count">{list.length + (list.length === 1 ? " app" : " apps")}</span>}
        <span className="ov-fill" />
      </header><PageTabs />
      {error && <PageError text={error} />}
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <span className="cc-list-search"><TextInput type="search" aria-label="Search my apps" placeholder="Search my apps" value={q} onChange={(e) => setQ(e.target.value)} /></span>
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="My apps tools"><RefreshButton onClick={load} /></div>
      </div>
      <div className="cc-list-panel">
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="My apps">
            <thead><tr><th scope="col">App</th><th scope="col">What it is for</th><th scope="col">Folder</th><th scope="col">Last changed</th></tr></thead>
            <tbody>
              {shown.map((a) => <tr key={a.id} onClick={rowClick(() => go(a.id))}>
                <td><button type="button" className="cc-link" onClick={() => go(a.id)}><strong>{a.name}</strong></button></td>
                <td className="cc-clip cc-fill" title={a.description ?? undefined}>{a.description ?? ""}</td>
                <td>{a.folder || <span className="cc-none">Top level</span>}</td>
                <td>{when(a.updated)}</td></tr>)}
              {list && !shown.length && <tr className="is-static"><td colSpan={4} className="cc-none">{list.length ? "No app matches." : "No apps are shared with you yet. Ask the person who makes apps to add you."}</td></tr>}
              {!list && !error && <tr className="is-static"><td colSpan={4} className="cc-none" role="status">Loading…</td></tr>}
            </tbody>
          </table>
        </div>
      </div>
    </section>
  );
}
