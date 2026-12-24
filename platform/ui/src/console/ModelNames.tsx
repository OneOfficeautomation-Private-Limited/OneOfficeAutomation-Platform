import { useCallback, useEffect, useMemo, useState } from "react";
import type { AliasAfterDelete, CrApi, CrUser, ModelAlias, ModelConnection, ModelDefault } from "../api/cr";
import { Button, Field, HelpButton, IconButton, Select, TextInput, type HelpTopic, PageError, useListState } from "../components";
import { RefreshButton, rowClick, when } from "./ListParts";
import { PageIntro } from "../shell/PageIntro";
import { PageTabs, PageTitle } from "../shell/PageFrame";

/**
 * Manage > Connections > Model names (1 Dec 2026, board "DDI · Model names A"): the names services ask the AI gateway for
 * (model aliases, ADR-002), each mapped to a model connection and up to five fallbacks tried in order when one is over
 * its budget or failing. The default connection serves any name not set here. Each name shows this month's calls,
 * tokens, cost and which connections took them. Changing needs connections.manage.
 */
const MAX_FALLBACKS = 5;
const NAME = /^[a-z0-9][a-z0-9._-]{0,59}$/;
const PAGE_HELP: HelpTopic = { title: "Model names", about: "Services such as Document Automation ask for a model by name (document-extract, "
  + "document-classify), not by connection. Point a name at another model connection here and every process that uses it follows.",
  items: [
    { name: "Default connection", text: "Used for any name not set here, and for services that name no model. Empty: the first model connection by name." },
    { name: "First choice, then fallbacks", text: "The connection tried first, then up to five more in order when one is over its monthly budget, "
      + "times out, cannot be reached, refuses its key, is busy or has a server error." },
    { name: "Runs", text: "Whether each connection in the name is a model on this computer or network (Local) or a provider's service (Cloud). "
      + "A local model last in the list keeps documents moving when the cloud is out of reach." },
    { name: "Asked for by", text: "The services that called the AI gateway with this name this month." },
    { name: "This month", text: "Calls, tokens and cost through the name since the 1st, and how many calls went to each connection (fallbacks "
      + "and failed attempts included). Every call is in Monitor > AI governance with its document, process and cost." },
  ] };
const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const money = (n: number) => n.toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 });
const costText = (cost: Record<string, number> | undefined) => Object.entries(cost ?? {}).map(([cur, n]) => (cur ? cur + " " : "") + money(n)).join(" + ") || "no cost recorded";

export function ModelNames({ api, user, onNotice }: { api: CrApi; user: CrUser; onNotice: (t: string) => void }) {
  const [aliases, setAliases] = useState<ModelAlias[] | null>(null);
  const [def, setDef] = useState<ModelDefault | null>(null);
  const [conns, setConns] = useState<ModelConnection[]>([]);
  const [error, setError] = useState<string | null>(null);
  // manage review CN9: the search in the address
  const filters = useListState({ page: "aliases", keys: ["q"], text: ["q"] });
  const q = filters.values.q ?? "", setQ = (x: string) => filters.set({ q: x });
  const [open, setOpen] = useState<string | null>(null);   // a name's panel, or "" for a new one
  const manage = user.permissions.includes("connections.manage");
  const load = useCallback(async () => {
    try {
      const [a, c] = await Promise.all([api.modelAliases(), api.modelConnections()]);
      setAliases(a.aliases); setDef(a.default); setConns(c); setError(null);
    } catch (e) { setError(message(e)); }
  }, [api]);
  useEffect(() => { load(); }, [load]);
  const byName = useMemo(() => new Map(conns.map((c) => [c.name, c])), [conns]);
  const shown = (aliases ?? []).filter((a) => !q.trim() || (a.alias + " " + a.connection + " " + a.fallbacks.join(" ") + " " + (a.description ?? "")).toLowerCase().includes(q.trim().toLowerCase()));
  const current = open === null ? null : open === "" ? null : (aliases ?? []).find((a) => a.alias === open) ?? null;
  const chain = (a: ModelAlias) => [a.connection, ...a.fallbacks];
  /** Local or Cloud for each connection of the name, in order, without repeats next to each other ("Cloud, then Local"). */
  const places = (a: ModelAlias) => chain(a).map((n) => byName.get(n)?.local ? "Local" : "Cloud").filter((p, i, all) => i === 0 || all[i - 1] !== p);
  const saveDefault = (connection: string) => api.saveModelDefault(connection).then((d) => {
    setDef(d); onNotice(connection ? "Names not set here now use " + connection + "." : "Names not set here now use the first connection by name (" + (d.defaultConnection ?? "none") + ").");
  }, (e) => setError(message(e)));

  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-mn-title">
      <header className="cc-list-head">
        <PageTitle id="cc-mn-title" name="Model names" />
        <HelpButton topic={PAGE_HELP} /><PageIntro k="page:aliases" />
        {aliases && <span className="cc-list-count">{aliases.length} model name{aliases.length === 1 ? "" : "s"}</span>}
        <span className="ov-fill" />
        {manage && <Button kind="primary" onClick={() => setOpen("")}>New model name</Button>}
      </header><PageTabs />
      {error && <PageError text={error} />}
      <div className="cc-mn-default">
        <label htmlFor="cc-mn-default" style={{ fontWeight: 600 }}>Default connection</label>
        <span style={{ minWidth: 260 }}><Select id="cc-mn-default" disabled={!manage || !def} value={def?.chosen ?? ""} onChange={(e) => saveDefault(e.target.value)}
          options={[{ value: "", label: "The first by name" + (def && !def.chosen && def.defaultConnection ? " (" + def.defaultConnection + ")" : "") },
            ...conns.map((c) => ({ value: c.name, label: c.name + (c.local ? " · local" : c.region ? " · " + c.region : "") }))]} /></span>
        <span className="cc-mc-dim">used for any name not set here</span>
      </div>
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <span className="cc-list-search"><TextInput type="search" aria-label="Search model names" placeholder="Search model names" value={q} onChange={(e) => setQ(e.target.value)} /></span>
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="List tools"><RefreshButton onClick={load} /></div>
      </div>
      <div className="cc-mn-split">
        <div className="cc-list-panel">
          <div className="cc-list-scroll">
            <table className="cc-list-table" aria-label="Model names">
              <thead><tr><th scope="col">Model name</th><th scope="col">First choice, then fallbacks in order</th><th scope="col">Runs</th><th scope="col">Asked for by</th><th scope="col">Calls this month</th></tr></thead>
              <tbody>
                {shown.map((a) => (
                  <tr key={a.alias} onClick={rowClick(() => setOpen(a.alias))} className={open === a.alias ? "is-selected" : undefined}>
                    <td><b>{a.alias}</b>{a.missing && <> <span className="cc-pill is-failed">Connection missing</span></>}
                      {a.unavailable && <> <span className="cc-pill is-disabled">Unavailable</span></>}
                      {chain(a).some((n) => byName.get(n)?.retiring) && <> <span className="cc-pill is-pending">Retiring</span></>}</td>
                    <td><span className="cc-mn-chain">{chain(a).map((n, i) => <span key={n}>{i > 0 && <span className="cc-mn-then" aria-label="then">› </span>}{i === 0 ? <b>{n}</b> : n}</span>)}</span></td>
                    <td>{places(a).map((p, i) => <span key={i}>{i > 0 && " then "}<span className={"cc-pill" + (p === "Local" ? " is-success" : "")}>{p}</span></span>)}</td>
                    <td>{a.thisMonth?.askedBy.length ? a.thisMonth.askedBy.join(", ") : <span className="cc-mc-dim">no calls yet</span>}</td>
                    <td>{(a.thisMonth?.calls ?? 0).toLocaleString()}</td>
                  </tr>
                ))}
                {aliases && !shown.length && <tr className="is-static"><td colSpan={5} className="cc-none">{aliases.length ? "No model names match."
                  : "No model names yet: every service uses the default connection. Press New model name to send a service's name (for example document-extract) to a connection of your choice, with fallbacks."}</td></tr>}
                {!aliases && !error && <tr className="is-static"><td colSpan={5} className="cc-none" role="status">Loading…</td></tr>}
              </tbody>
            </table>
          </div>
          {aliases && <div className="cc-list-pager"><span>{shown.length} of {aliases.length}</span></div>}
        </div>
        {open !== null && <NamePanel key={open} api={api} alias={current} conns={conns} manage={manage} onClose={() => setOpen(null)}
          onSaved={(t, name) => { onNotice(t); setOpen(name); load(); }} />}
      </div>
      <p className="cc-list-hint">When a connection is over its monthly budget, times out, cannot be reached, refuses its key, is busy or has a server error, the next one is tried. Every call is recorded in Monitor › AI governance with the document, the process and its cost.</p>
    </section>
  );
}

/** One model name in the side panel: its description, first choice and fallbacks in order, and this month's use. */
function NamePanel({ api, alias, conns, manage, onClose, onSaved }: { api: CrApi; alias: ModelAlias | null; conns: ModelConnection[]; manage: boolean;
  onClose: () => void; onSaved: (t: string, name: string | null) => void }) {
  const [name, setName] = useState(alias?.alias ?? "");
  const [description, setDescription] = useState(alias?.description ?? "");
  const [first, setFirst] = useState(alias?.connection ?? conns[0]?.name ?? "");
  const [fallbacks, setFallbacks] = useState<string[]>(alias?.fallbacks ?? []);
  const [error, setError] = useState<string | null>(null);
  const [asking, setAsking] = useState(false);
  const [saving, setSaving] = useState(false);
  const byName = new Map(conns.map((c) => [c.name, c]));
  const label = (n: string) => { const c = byName.get(n); return c ? n + " · " + (c.local ? "local" : (c.region || "cloud")) + (c.retiring ? " · retiring" : "") : n + " (missing)"; };
  const options = (keep: string) => [...conns.map((c) => ({ value: c.name, label: label(c.name) })), ...(keep && !byName.has(keep) ? [{ value: keep, label: label(keep) }] : [])];
  const move = (i: number, by: number) => { const f = [...fallbacks]; [f[i], f[i + by]] = [f[i + by], f[i]]; setFallbacks(f); };
  const unused = conns.map((c) => c.name).find((n) => n !== first && !fallbacks.includes(n));
  const nameOk = NAME.test(name.trim());
  const save = async () => {
    setSaving(true);
    try {
      const n = name.trim();
      await api.saveModelAlias(n, { connection: first, fallbacks: fallbacks.filter((f) => f && f !== first), description });
      onSaved("Saved the model name " + n + ".", n);
    } catch (e) { setError(message(e)); } finally { setSaving(false); }
  };
  const remove = () => api.deleteModelAlias(alias!.alias).then(() => onSaved("Deleted the model name " + alias!.alias + ": services asking for it now use the default connection.", null), (e) => setError(message(e)));
  // manage review CN7: where callers of a deleted name would go (the default's place and region), and Unavailable instead
  const [after, setAfter] = useState<AliasAfterDelete | null>(null);
  useEffect(() => { if (asking && alias) api.aliasAfterDelete(alias.alias).then(setAfter, () => setAfter(null)); }, [api, asking, alias]);
  const unavailable = (on: boolean) => api.setAliasUnavailable(alias!.alias, on).then(() => onSaved(on ? "Made " + alias!.alias + " unavailable: services asking for it get an error." : alias!.alias + " is available again.", alias!.alias), (e) => setError(message(e)));
  const month = alias?.thisMonth;
  return (
    <section className="cc-mn-side" aria-label={alias ? alias.alias : "New model name"}>
      <div className="cc-mn-side-head"><b style={{ fontSize: 15 }}>{alias ? alias.alias : "New model name"}</b>
        {month?.askedBy.map((s) => <span key={s} className="cc-pill">{s}</span>)}
        <span className="ov-fill" /><IconButton icon="close" label="Close" onClick={onClose} /></div>
      <div className="cc-mn-side-body">
        {error && <p className="st-alert" role="alert">{error}</p>}
        {asking && <div className="st-alert" role="alert"><span>Delete {alias!.alias}? Services asking for it then use the default connection{after?.defaultConnection
          ? <>, <b>{after.defaultConnection}</b> ({after.local ? "on this network" : "cloud" + (after.data_region || after.region ? ", " + (after.data_region || after.region) : ", region not given")})</> : " (there is none: their calls fail)"}.
          To stop their calls instead, make the name unavailable.</span>
          <Button kind="danger" onClick={remove}>Delete</Button><Button kind="secondary" onClick={() => unavailable(true)}>Make unavailable</Button><Button kind="plain" onClick={() => setAsking(false)}>Cancel</Button></div>}
        {alias?.unavailable && <div className="st-note" role="status"><span>This name is unavailable: services asking for it get an error.</span>
          {manage && <Button kind="secondary" onClick={() => unavailable(false)}>Make available</Button>}</div>}
        {!alias && <Field label="Name services ask for (a-z, 0-9, . _ -)">{(id) => <TextInput id={id} value={name} placeholder="document-extract" onChange={(e) => setName(e.target.value)} />}</Field>}
        <Field label="Description">{(id) => <TextInput id={id} value={description} disabled={!manage} placeholder="Reads fields from documents" onChange={(e) => setDescription(e.target.value)} />}</Field>
        <Field label="First choice">{(id) => <Select id={id} value={first} disabled={!manage} onChange={(e) => setFirst(e.target.value)} options={options(first)} />}</Field>
        <div>
          <div className="ui-field-label">Then try, in order</div>
          <div style={{ display: "flex", flexDirection: "column", gap: 6, marginTop: 4 }}>
            {fallbacks.map((f, i) => (
              <div key={i} className="cc-mn-fallback">
                <span className="cc-mn-n">{i + 1}</span>
                <select className="ui-input ui-select" aria-label={"Fallback " + (i + 1)} value={f} disabled={!manage}
                  onChange={(e) => setFallbacks(fallbacks.map((x, j) => (j === i ? e.target.value : x)))}>
                  {options(f).map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
                </select>
                {manage && <>
                  <IconButton icon="up" label={"Move " + f + " up"} disabled={i === 0} onClick={() => move(i, -1)} />
                  <IconButton icon="down" label={"Move " + f + " down"} disabled={i === fallbacks.length - 1} onClick={() => move(i, 1)} />
                  <IconButton icon="close" label={"Remove " + f} onClick={() => setFallbacks(fallbacks.filter((_, j) => j !== i))} />
                </>}
              </div>
            ))}
            {!fallbacks.length && <span className="cc-mc-dim">No fallback: when {first || "the first choice"} fails, the call fails.</span>}
          </div>
          {manage && <div style={{ marginTop: 8, display: "flex", alignItems: "center", gap: 8 }}>
            <Button kind="secondary" disabled={fallbacks.length >= MAX_FALLBACKS || !unused} onClick={() => unused && setFallbacks([...fallbacks, unused])}>Add a fallback</Button>
            <span className="cc-mc-dim">up to {MAX_FALLBACKS}</span></div>}
        </div>
        {alias && <div className="cc-mn-facts">
          <b>This month</b>
          <span>{(month?.calls ?? 0).toLocaleString()} call{month?.calls === 1 ? "" : "s"} · {(month?.tokens ?? 0).toLocaleString()} tokens · {costText(month?.cost)}</span>
          {month && Object.keys(month.byConnection).length > 0 && <span>Calls per connection: {Object.entries(month.byConnection).map(([c, n]) => c + " " + n.toLocaleString()).join(" · ")}</span>}
          {alias.updated && <span className="cc-mc-dim">Changed {when(alias.updated)}{alias.updated_by ? " by " + alias.updated_by : ""}</span>}
        </div>}
        <p className="cc-list-hint" style={{ margin: 0 }}>A local model last in the list keeps documents moving when the cloud is out of reach.</p>
      </div>
      {manage && <div className="cc-mn-side-foot">
        {alias && <Button kind="danger" onClick={() => setAsking(true)}>Delete</Button>}
        <span className="ov-fill" /><Button kind="plain" onClick={onClose}>Cancel</Button>
        <Button kind="primary" disabled={saving || !first || (!alias && !nameOk)} onClick={save}>Save</Button>
      </div>}
    </section>
  );
}
