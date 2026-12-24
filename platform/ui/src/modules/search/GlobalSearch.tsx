import { useEffect, useMemo, useRef, useState } from "react";
import type { CrApi, CrUser } from "../../api/cr";
import { Icon, is, keyOf } from "../../components";
import { helpLinks } from "../../shell/helpCatalogue";
import { FALLBACK, findActions, findDocs, findErrorCode, findPages, findSettings, grouped, placeholderOf, type SearchConfig, type SearchGroup, type SearchItem } from "./sources";

/**
 * The top bar's search (G5, 17 Dec 2026; the search module). Ctrl K puts the cursor in it. Empty, it shows the
 * person's recent items; typed, every source switched on (Manage > Settings > Search), in groups. Arrow keys move,
 * Enter opens, Escape closes. A run id opens that run. Without the search module on the server it searches pages and
 * agents, as before.
 */
export type SettingEntry = { key: string; label: string; section: string; sectionTitle: string; tab?: string };

export function GlobalSearch({ api, user, onPage, onAction, settings }: { api: CrApi; user: CrUser; onPage: (id: string) => void; onAction?: (id: string) => void;
  /** Every setting by name (the console's Settings page gives them), for the settings source. */ settings?: () => SettingEntry[] }) {
  const [config, setConfig] = useState<SearchConfig | null>(null);
  const [q, setQ] = useState("");
  const [open, setOpen] = useState(false);
  const [server, setServer] = useState<SearchGroup[]>([]);
  const [recent, setRecent] = useState<SearchItem[]>([]);
  const [agents, setAgents] = useState<string[] | null>(null);   // without the module: the agents, read once
  const [active, setActive] = useState(0);
  const box = useRef<HTMLInputElement>(null);
  const withModule = config !== null && config !== FALLBACK;

  // what the search finds (Manage > Settings > Search); read again each time the search is opened, so a change there
  // shows without reloading the console (a failed read keeps what was there)
  const loadConfig = () => {
    if (typeof api.request !== "function") { setConfig(FALLBACK); return; }   // (an older console API: as before)
    api.request<SearchConfig>("GET", "search/config").then(setConfig, () => setConfig((cur) => cur ?? FALLBACK));
  };
  useEffect(loadConfig, [api]);   // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => {   // Ctrl K (or Cmd K) puts the cursor in the search
    const on = (e: KeyboardEvent) => { if (is(e, "app.search")) { e.preventDefault(); box.current?.focus(); } };
    addEventListener("keydown", on); return () => removeEventListener("keydown", on);
  }, []);

  const c = config ?? FALLBACK;
  const t = q.trim().toLowerCase();
  const on = (s: string) => !!c.sources[s]?.on;

  // the server's sources, a moment after the typing stops
  useEffect(() => {
    if (!withModule || t.length < 2) { setServer([]); return; }
    const id = setTimeout(() => {
      api.request<{ groups: { source: string; label: string; items: Omit<SearchItem, "source">[] }[] }>("GET", "search?q=" + encodeURIComponent(q.trim()))
        .then((r) => setServer(r.groups.map((g) => ({ source: g.source, label: g.label, items: g.items.map((i) => ({ ...i, source: g.source })) }))), () => setServer([]));
    }, 180);
    return () => clearTimeout(id);
  }, [t, withModule]);   // eslint-disable-line react-hooks/exhaustive-deps

  const loadRecent = () => {
    if (withModule && c.recent) api.request<{ items: SearchItem[] }>("GET", "search/recent").then((r) => setRecent(r.items ?? []), () => setRecent([]));
    if (!withModule && agents == null && on("agents") && user.permissions.includes("repo.view")) api.agents().then((a) => setAgents(a.map((x) => x.path)), () => setAgents([]));
  };

  const run = /^run_[a-z0-9]+$/i.test(q.trim()) ? q.trim() : null;
  const groups: SearchGroup[] = useMemo(() => {
    if (!t) return recent.length ? [{ source: "recent", label: "Recent", items: recent }] : [];
    const local: SearchItem[] = [];
    if (run) local.push({ source: "runs", ref: run, label: "Open the run " + run, detail: "", open: "#/activity?run=" + encodeURIComponent(run) });
    // the pages that match, also for their help pages when the Pages source is off
    const matching = on("pages") || on("docs") ? findPages(t, user, c.words) : [];
    if (on("pages")) local.push(...matching);
    if (on("actions")) local.push(...findActions(t, user));
    if (on("settings") && settings) local.push(...findSettings(t, user, settings()));
    if (on("error_codes")) local.push(...findErrorCode(q));
    if (on("docs")) local.push(...findDocs(matching));
    if (!withModule && on("agents")) local.push(...(agents ?? []).filter((p) => p.toLowerCase().includes(t)).slice(0, 6).map((p) => {
      const name = p.slice(p.lastIndexOf("/") + 1).replace(/\.flow\.json$/, "");
      return { source: "agents", ref: p, label: name, detail: p.includes("/") ? p.slice(0, p.lastIndexOf("/")) : "", open: "#/automation?q=" + encodeURIComponent(name) };
    }));
    const all = grouped(c, local);
    // the server's groups in their place among the sources
    const order = Object.keys(c.sources);
    return [...all, ...server].sort((a, b) => order.indexOf(a.source) - order.indexOf(b.source));
  }, [t, q, run, user, c, server, recent, agents, withModule]);   // eslint-disable-line react-hooks/exhaustive-deps
  const flat = groups.flatMap((g) => g.items);
  useEffect(() => { setActive(0); }, [t, groups.length]);

  const close = () => { setQ(""); setOpen(false); box.current?.blur(); };
  const choose = (i: SearchItem) => {
    close();
    if (i.open.startsWith("action:")) { onAction?.(i.open.slice(7)); return; }
    if (i.open.startsWith("doc:")) { const href = helpLinks(i.open.slice(4)).doc; if (href) window.open(href, "_blank", "noopener,noreferrer"); }
    else if (i.open.startsWith("#/")) {
      const page = i.open.slice(2).split(/[?/]/)[0];
      if (i.open === "#/" + page) onPage(page); else location.hash = i.open;
    }
    // remembered for the empty search (only places and docs; actions are always at hand)
    if (withModule && c.recent && i.source !== "recent" && i.source !== "actions")
      api.request("POST", "search/recent", { source: i.source, ref: i.ref, label: i.label, detail: i.detail, open: i.open }).catch(() => {});
  };

  const placeholder = placeholderOf(c);
  const listId = "cc-search-list";
  let n = -1;
  return (
    <div className="cc-search" onBlur={(e) => { if (!e.currentTarget.contains(e.relatedTarget as Node)) setOpen(false); }}>
      <Icon name="search" size={15} />
      <input ref={box} type="search" role="combobox" aria-label={placeholder} placeholder={placeholder} value={q}
        aria-expanded={open && flat.length > 0} aria-controls={listId} aria-autocomplete="list"
        aria-activedescendant={open && flat[active] ? "cc-search-opt-" + active : undefined}
        onFocus={() => { setOpen(true); loadConfig(); loadRecent(); }} onChange={(e) => { setQ(e.target.value); setOpen(true); }}
        onKeyDown={(e) => {
          if (e.key === "Escape") { close(); return; }
          if (e.key === "ArrowDown") { e.preventDefault(); setOpen(true); setActive((a) => flat.length ? (a + 1) % flat.length : 0); }
          if (e.key === "ArrowUp") { e.preventDefault(); setActive((a) => flat.length ? (a - 1 + flat.length) % flat.length : 0); }
          if (e.key === "Enter" && flat[active]) { e.preventDefault(); choose(flat[active]); }
        }} />
      <kbd className="cc-kbd">{keyOf("app.search").replace("+", " ")}</kbd>
      {open && (t || groups.length > 0) && <div className="cc-search-results" id={listId} role="listbox" aria-label="Search results">
        {groups.map((g) => <div key={g.source} role="group" aria-label={g.label}>
          <div className="cc-search-head cc-gs-head">{g.label}
            {g.source === "recent" && <button type="button" className="cc-search-clear" onMouseDown={(e) => e.preventDefault()}
              onClick={() => api.request("DELETE", "search/recent").then(() => setRecent([]), () => {})}>Clear</button>}</div>
          {g.items.map((i) => { n++; const idx = n; return (
            <button key={g.source + ":" + i.ref} id={"cc-search-opt-" + idx} type="button" role="option" aria-selected={idx === active}
              className={"cc-gs-opt" + (idx === active ? " is-active" : "")} onMouseEnter={() => setActive(idx)} onMouseDown={(e) => e.preventDefault()} onClick={() => choose(i)}>
              {i.label}{i.detail && <span>{i.detail}</span>}
            </button>); })}
        </div>)}
        {t && !flat.length && <p>Nothing matches “{q.trim()}”.</p>}
      </div>}
    </div>
  );
}
