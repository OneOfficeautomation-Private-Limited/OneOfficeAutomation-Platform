import { useState } from "react";
import { Button, IconButton } from "../../../components";
import type { DocFlowApi, Engine, EngineOption, Plugin } from "../api";
import { Chip, FilterBar, FilterSelect, Loading, SearchBox, matches, useLoad } from "../ui";
import { EngineSettings } from "./EngineSettings";
import { engineStatus } from "./EngineCatalog";

/**
 * Engines > Plug-ins (1 Dec 2026, board "DDI · Plug-ins A"): every plug-in DocFlow knows (plug-in contract 2.0), not
 * only the engines: what it does, how it runs (inside DocFlow, as its own service, or in the cloud), whether it works
 * offline, its licence, cost and state. Choosing one opens its facts beside the list: what it reads and gives, a
 * service's address and when it was last checked, who masks personal data, and how to start it.
 */
const DOES: Record<string, string> = { source: "Brings documents in", reader: "Reads files", classifier: "Recognises the type", extractor: "Reads fields",
  check: "Checks values", destination: "Sends results" };
const MEDIA: Record<string, string> = {
  "application/pdf": "PDF", "image/*": "images", "text/plain": "text", "text/csv": "CSV", "application/json": "JSON", "text/markdown": "Markdown",
  "message/rfc822": "e-mail", "application/vnd.ms-outlook": "Outlook e-mail", "text/html": "HTML",
  "application/vnd.openxmlformats-officedocument.wordprocessingml.document": "Word", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet": "Excel",
  "application/vnd.openxmlformats-officedocument.presentationml.presentation": "PowerPoint",
  "application/vnd.oneoffice.document+json": "a read document", "application/vnd.oneoffice.fields+json": "fields", "application/vnd.oneoffice.parts+json": "a file's parts and types",
};
const media = (list?: string[]) => (list ?? []).map((m) => MEDIA[m] ?? (m.startsWith("image/") ? "images" : m)).filter((m, i, all) => all.indexOf(m) === i).join(", ") || "—";

/** What a plug-in does, in words: a reader of page images reads pages; an extractor that also recognises types says so. */
export function does(p: Plugin): string {
  if (p.kind === "reader" && (p.inputs ?? []).some((m) => m === "application/pdf" || m.startsWith("image/"))) return "Reads pages";
  if (p.kind === "extractor" && p.capabilities?.includes("classify")) return "Reads fields, type";
  return DOES[p.kind] ?? p.kind;
}
/** How it runs: inside DocFlow, as its own service, in the cloud, or through One CommandCenter's AI gateway. */
export function runs(p: Plugin): string {
  if (p.runtime === "http") return "Service" + (p.endpoint && /\/\/(127\.|localhost|\[::1\])/.test(p.endpoint) ? ", this server" : "");
  if (p.masksPersonalData) return "Through One CommandCenter";
  return p.runsLocally === false ? "Cloud" : "Inside DocFlow";
}
const cost = (p: Plugin, engine?: Engine) => p.masksPersonalData ? "Per model connection"
  : engine?.price && engine.price !== "—" ? (engine.free ? "Free" : engine.price + " / 1,000 pages")
  : Object.values(p.costPerUnit ?? {}).some((n) => n > 0) ? `${Math.max(...Object.values(p.costPerUnit!))} credits a ${p.costUnit ?? "page"}` : "Free";
/** The licence's name without the manifest's notes in brackets ("MIT", "Commercial"); the whole text on hover and in the panel. */
const licenceName = (l?: string | null) => (l ?? "").split(" (")[0].split(" - ")[0].split("; ")[0] || "—";
const checked = (iso?: string | null) => { const d = new Date(iso ?? ""); return isNaN(d.getTime()) ? "not yet" : d.toLocaleString([], { day: "numeric", month: "short", hour: "2-digit", minute: "2-digit" }); };

/** The state in words, from DocFlow's own reason (the reason itself shows on hover and in the panel). */
export function status(p: Plugin, engine?: Engine): { tone: "ok" | "mute" | "warn"; label: string } {
  if (p.available) return { tone: "ok", label: "Ready" };
  if (engine?.status === "optin") return engineStatus(engine);
  const why = p.reason ?? "";
  if (/option pack .* not enabled/i.test(why)) return { tone: "mute", label: "Not switched on" };
  if (/does not answer|unreachable|connect/i.test(why)) return { tone: "warn", label: "Not running" };
  if (/key|credential|token/i.test(why)) return { tone: "warn", label: "Needs a key" };
  return { tone: "warn", label: "Not ready" };
}

export function PluginsSection({ api, options, onChanged }: { api: DocFlowApi; options: EngineOption[]; onChanged?: () => void }) {
  const [list, reload] = useLoad(() => api.plugins(), [api]);
  const [q, setQ] = useState("");
  const [kind, setKind] = useState("all");
  const [where, setWhere] = useState<"all" | "inside" | "service" | "cloud">("all");
  const [offline, setOffline] = useState<"all" | "yes">("all");
  const [open, setOpen] = useState<string | null>(null);
  const [tested, setTested] = useState<Record<string, { ok: boolean; message: string } | "running">>({});
  const [configuring, setConfiguring] = useState<Engine | null>(null);
  if (!list) return <Loading />;
  const engines = new Map(options.flatMap((o) => o.engines).map((e) => [e.id, e]));
  const rows = list.filter((p) => matches(q, p.name, p.id, does(p)) && (kind === "all" || p.kind === kind)
    && (where === "all" || (where === "service" ? p.runtime === "http" : where === "cloud" ? runs(p) === "Cloud" : p.runtime !== "http" && runs(p) !== "Cloud"))
    && (offline === "all" || p.offline));
  const chosen = list.find((p) => p.id === open) ?? null;
  const test = (id: string) => {
    setTested((t) => ({ ...t, [id]: "running" }));
    api.testEngine(id).then((r) => setTested((t) => ({ ...t, [id]: r })), (e) => setTested((t) => ({ ...t, [id]: { ok: false, message: e instanceof Error ? e.message : String(e) } })));
  };
  return (
    <div className="df-stack">
      <section className="df-card" aria-label="Plug-ins" style={{ overflow: "hidden" }}>
        <FilterBar count={`${rows.length} of ${list.length} plug-ins`} onClear={() => { setQ(""); setKind("all"); setWhere("all"); setOffline("all"); }}
          actions={<Button onClick={reload}>Check services again</Button>}>
          <SearchBox value={q} onChange={setQ} placeholder="Search plug-ins" />
          <FilterSelect label="Does" value={kind} onChange={setKind} options={[{ value: "all", label: "Does anything" },
            ...Object.entries(DOES).map(([value, label]) => ({ value, label }))]} />
          <FilterSelect label="Runs" value={where} onChange={setWhere} options={[{ value: "all", label: "Runs anywhere" }, { value: "inside", label: "Inside DocFlow" },
            { value: "service", label: "As a service" }, { value: "cloud", label: "In the cloud" }]} />
          <FilterSelect label="Offline" value={offline} onChange={setOffline} options={[{ value: "all", label: "Offline or not" }, { value: "yes", label: "Works offline" }]} />
        </FilterBar>
        <div className="df-plugins">
          <div className="df-table-wrap">
            <table className="df-table" aria-label="Plug-ins list" style={{ minWidth: 760 }}>
              <thead><tr><th>Plug-in</th><th>Does</th><th>Runs</th><th>Offline</th><th>Licence</th><th>Cost</th><th>Status</th></tr></thead>
              <tbody>
                {rows.map((p) => {
                  const st = status(p, engines.get(p.id));
                  return (
                    <tr key={p.id} className={open === p.id ? "is-selected" : undefined}>
                      <td><button type="button" className="df-linklike" style={{ fontSize: 13.5 }} aria-pressed={open === p.id} onClick={() => setOpen(open === p.id ? null : p.id)}>{p.name}</button></td>
                      <td>{does(p)}</td><td>{runs(p)}</td><td>{p.offline ? "Yes" : "No"}</td><td title={p.license ?? undefined}>{licenceName(p.license)}</td><td>{cost(p, engines.get(p.id))}</td>
                      <td title={p.available ? undefined : p.reason}><Chip tone={st.tone}>{st.label}</Chip></td>
                    </tr>
                  );
                })}
                {!rows.length && <tr><td colSpan={7} className="df-muted">No plug-in matches these filters.</td></tr>}
              </tbody>
            </table>
          </div>
          {chosen && (
            <aside className="df-plugin-side" aria-label={chosen.name}>
              <div className="df-head-row" style={{ padding: "10px 14px", borderBottom: "1px solid var(--ui-border)" }}>
                <b style={{ fontSize: 15 }}>{chosen.name}</b><Chip tone={status(chosen, engines.get(chosen.id)).tone}>{status(chosen, engines.get(chosen.id)).label}</Chip>
                <span className="df-grow" /><IconButton icon="close" label="Close" onClick={() => setOpen(null)} />
              </div>
              <dl className="df-plugin-facts">
                <dt>Does</dt><dd>{does(chosen)} <span className="df-small">({chosen.kind}{chosen.contractVersion ? ", plug-in contract " + chosen.contractVersion : ""})</span></dd>
                <dt>Reads</dt><dd>{media(chosen.inputs)}</dd>
                <dt>Gives</dt><dd>{media(chosen.outputs)}</dd>
                <dt>Runs</dt><dd>{runs(chosen)}{chosen.endpoint && <><br /><code className="df-code">{chosen.endpoint}</code></>}</dd>
                <dt>Offline</dt><dd>{chosen.offline ? "Yes" : "No"}</dd>
                <dt>Licence</dt><dd>{chosen.license || "—"}</dd>
                <dt>Cost</dt><dd>{cost(chosen, engines.get(chosen.id))}</dd>
                <dt>Personal data</dt><dd>{chosen.masksPersonalData ? "Masked by it (the AI gateway): DocFlow does not mask before it"
                  : "Not masked here; DocFlow masks before any AI engine that does not mask itself"}</dd>
                {(chosen.version || chosen.vendor) && <><dt>Version</dt><dd>{[chosen.version, chosen.vendor].filter(Boolean).join(" · ")}</dd></>}
                <dt>Checked</dt><dd>{checked(chosen.checkedAt)}{chosen.runtime === "http" ? "; checked again when this list opens, at most every 30 seconds" : ""}
                  {chosen.reason && <div className="df-small">{chosen.reason}</div>}</dd>
                {chosen.notes && <><dt>Start it</dt><dd>{chosen.notes}</dd></>}
              </dl>
              {tested[chosen.id] && <div className={`df-small df-pad ${tested[chosen.id] === "running" ? "" : (tested[chosen.id] as { ok: boolean }).ok ? "df-text-ok" : "df-text-bad"}`} role="status">
                {tested[chosen.id] === "running" ? "Testing…" : (tested[chosen.id] as { message: string }).message}</div>}
              <div className="df-head-row" style={{ padding: "10px 14px", borderTop: "1px solid var(--ui-border)", gap: 8 }}>
                <Button disabled={tested[chosen.id] === "running"} onClick={() => test(chosen.id)}>Test</Button>
                {engines.get(chosen.id) && <Button kind="plain" onClick={() => setConfiguring(engines.get(chosen.id)!)}>Settings</Button>}
              </div>
            </aside>
          )}
        </div>
      </section>
      {configuring && <EngineSettings key={configuring.id} api={api} engine={configuring} onClose={() => setConfiguring(null)} onSaved={() => { onChanged?.(); reload(); }} />}
    </div>
  );
}
