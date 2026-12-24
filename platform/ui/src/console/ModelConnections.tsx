import { useCallback, useEffect, useMemo, useState } from "react";
import { CrFailure, type CrApi, type CrUser, type ModelAlias, type ModelConnection, type ModelConnectionUse } from "../api/cr";
import { Button, Dialog, Field, HelpButton, Pager, Select, TextInput, pageRows, usePersistent, useListState, useRowsPerPage, type HelpTopic, PageError } from "../components";
import { RefreshButton, RowMenu, rowClick, when } from "./ListParts";
import { PageIntro } from "../shell/PageIntro";
import { PageTabs, PageTitle } from "../shell/PageFrame";

/**
 * Manage > Model connections (reviewed 31 Oct
 * 2026): named connections to an AI model that agents use. Each shows its provider and model, the roles that may use
 * it, its key's vault reference, tokens used this month against the budget (limits), and its privacy
 * settings. Create in sections: model, where it runs and what it costs, key and access, privacy and safety, budget;
 * Test connection before saving.
 * Review round 2 (1 Nov 2026): one line per connection (its description and key reference in full on hover), a menu per
 * connection (Edit, Test connection, Copy the name, Delete asked first), and rows you cannot open shown as such.
 * The model catalogue (1 Dec 2026, board "DDI · Model connections A"): Runs (local or cloud, with the region), prices per
 * million tokens, Retires, a strip for models retiring soon with the model names that use them; Roles, Key and Last
 * modified under Columns.
 */
const PROVIDERS: [string, string][] = [["openai", "OpenAI"], ["azure_openai", "Azure OpenAI"], ["anthropic", "Anthropic"], ["aws_bedrock", "Amazon Bedrock"], ["google_vertex", "Google Vertex AI"],
  ["aws_bedrock_sagemaker", "Amazon SageMaker endpoint"], ["huggingface", "Hugging Face"], ["openai_compatible", "OpenAI-compatible (local or hosted)"]];
const HELP: Record<string, string> = {
  aws_bedrock: "Model id, for example anthropic.claude-sonnet-4-5 or amazon.nova-pro-v1:0. Endpoint: https://bedrock-runtime.REGION.amazonaws.com. Key: ACCESS_KEY_ID:SECRET in one credential.",
  aws_bedrock_sagemaker: "Model: the SageMaker endpoint name. Endpoint: https://runtime.sagemaker.REGION.amazonaws.com. Key: ACCESS_KEY_ID:SECRET in one credential.",
  google_vertex: "Model, for example gemini-2.5-flash. Endpoint: https://REGION-aiplatform.googleapis.com/v1/projects/PROJECT/locations/REGION. Key: a service-account JSON key or an access token.",
  azure_openai: "Model: the deployment name. Endpoint: your resource, for example https://myresource.openai.azure.com.",
  huggingface: "Model id on the Hugging Face router, or leave the endpoint set to your own TGI server.",
};
/** 4.8 (Q14): data regions offered first, as places rather than any provider's names; Other takes any name. */
export const DATA_REGIONS = ["European Union", "European Economic Area", "United Kingdom", "Switzerland", "United States", "Canada", "Brazil", "India",
  "Singapore", "Japan", "Australia", "United Arab Emirates", "Saudi Arabia", "South Africa", "On premises"];
/** Currencies offered first; any other three-letter code can be typed. */
const CURRENCIES = ["USD", "EUR", "GBP", "INR", "JPY", "AUD", "CAD", "CHF", "SGD", "AED", "SAR", "CNY"];
const OTHER = "other";
/** The page's own Help topic (HELP above is the hint for each provider). */
const PAGE_HELP: HelpTopic = { title: "Model connections", about: "Named connections to AI models that agents and services use through prompt skills, "
  + "AI agents, generative AI actions and model names. Keys stay in the Credential vault; agents receive only the reference.",
  items: [
    { name: "Create connection", text: "Name the connection, pick the provider and model, give the vault reference of its API key, "
      + "and set where it runs, its prices, privacy and budget. Use Test connection to check it answers before you save." },
    { name: "Retiring", text: "A strip lists the connections whose model the provider retires soon, and the model names that use them, "
      + "so you can move to another model before the date." },
    { name: "Runs", text: "Local: an OpenAI-compatible model on this computer or your own network, so nothing leaves it. Cloud: a provider's "
      + "service, with the region you gave for where it keeps and processes the data." },
    { name: "Price per million tokens", text: "What the provider charges for a million tokens sent in and a million tokens answered, in the "
      + "connection's currency, as providers publish it. Each call's cost is worked out from it (Monitor > AI governance)." },
    { name: "Retires", text: "The date the provider stops the model. It is marked Retiring ahead of the date (Settings: warn before a model retires). "
      + "From the date on, runs use the connection's fallback when it has one; without one it keeps working." },
    { name: "Fallback connection", text: "Another connection runs use when this one fails for a reason worth retrying elsewhere (no answer in time, provider errors, "
      + "too many requests, a refused key, an unknown model, the budget or call limit used up), from its retirement date on, or when the folder does not allow its data region. "
      + "A fallback can have its own, up to three in a row; the run's roles and the folder's AI guardrails must allow it." },
    { name: "Data region", text: "Where the provider keeps the data, such as European Union or India. A folder's AI guardrails policy can allow only some data regions; "
      + "a connection outside them goes to its fallback in an allowed region, or the step stops." },
    { name: "Tokens this month", text: "Tokens used in and out this month, against the monthly budget when one is set. "
      + "When it is used up, AI steps fail until the next month or a higher budget." },
    { name: "Privacy", text: "Masks personal data when a Microsoft Presidio analyzer is set, so the model never sees names, places and ids; "
      + "Checks answers when the provider's moderation check is on." },
    { name: "Columns", text: "Roles (who may use it), Key (where the API key is kept in the Credential vault) and Last modified can be shown; "
      + "your choice is kept for next time." },
    { name: "Actions (⋯)", text: "Edit, test the connection, copy its name to choose it on an AI step, or delete it. "
      + "AI steps that use a deleted connection fail until another is chosen." },
  ] };
/**
 * Starting points for a new connection (S6, 25 Nov 2026): OneChat's flow assistant, the model server in the OneChat
 * repository that writes agent steps for Studio's assistant (contract section 16). Only fills in the form.
 */
const PRESETS: { id: string; label: string; fill: { provider: string; model: string; base: string; key: string; description: string } }[] = [
  { id: "onechat", label: "OneChat flow assistant", fill: { provider: "openai_compatible", model: "ooa-flow-assistant", base: "http://127.0.0.1:8765/v1",
    key: "onechat/model/token", description: "OneChat flow assistant: writes agent steps for Studio's assistant. Not for other AI steps." } },
];
/** The columns that can be hidden (Connection always shows); Roles, Key and Last modified are hidden at first. */
const COLUMNS: { key: string; label: string }[] = [{ key: "model", label: "Model" }, { key: "runs", label: "Runs" }, { key: "price", label: "Price per million tokens" },
  { key: "retires", label: "Retires" }, { key: "tokens", label: "Tokens this month" }, { key: "privacy", label: "Privacy" }, { key: "roles", label: "Roles" },
  { key: "key", label: "Key" }, { key: "updated", label: "Last modified" }];

const providerName = (p: string) => PROVIDERS.find(([k]) => k === p)?.[1] ?? p;
const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const pct = (c: ModelConnection) => c.monthly_tokens ? Math.min(100, Math.round(100 * (c.tokens_this_month ?? 0) / c.monthly_tokens)) : 0;
/** A price per 1,000 tokens as the price per million (how providers publish it). */
const perMillion = (p: number | null | undefined) => p == null ? null : Math.round(Number(p) * 1000 * 1e6) / 1e6;
const money = (n: number) => n.toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 4 });
/** "USD 0.40 / 1.60", "Free", or "Not set". */
export function priceText(c: Pick<ModelConnection, "price_in_per_1k" | "price_out_per_1k" | "currency">): string {
  const i = perMillion(c.price_in_per_1k), o = perMillion(c.price_out_per_1k);
  if (i == null && o == null) return "Not set";
  if (!i && !o) return "Free";
  return `${c.currency ? c.currency + " " : ""}${i == null ? "—" : money(i)} / ${o == null ? "—" : money(o)}`;
}
/** A calendar date (YYYY-MM-DD) as 15 Jan 2027, the same in every time zone. */
export const day = (d: string) => new Date(d + "T00:00:00Z").toLocaleDateString(undefined, { day: "numeric", month: "short", year: "numeric", timeZone: "UTC" });
/** The server's rule for a local model (AiGateway.local): an OpenAI-compatible model at a local or private address. */
export function isLocal(provider: string, base: string): boolean {
  if (provider !== "openai_compatible" || !base.trim()) return false;
  let h: string;
  try { h = new URL(base.trim()).hostname; } catch { return false; }
  return h === "localhost" || h.startsWith("127.") || h === "[::1]" || h.startsWith("10.") || h.startsWith("192.168.") || /^172\.(1[6-9]|2\d|3[01])\./.test(h)
    || h.endsWith(".local") || h.endsWith(".internal") || !h.includes(".");
}

export function ModelConnections({ api, user, onNotice }: { api: CrApi; user: CrUser; onNotice: (t: string) => void }) {
  const [list, setList] = useState<ModelConnection[] | null>(null);
  const [aliases, setAliases] = useState<ModelAlias[]>([]);
  const [error, setError] = useState<string | null>(null);
  // manage review CN9: the filters and page in the address
  const filters = useListState({ page: "connections", keys: ["q", "provider", "runs", "retiring", "page"], text: ["q"] });
  const q = filters.values.q ?? "", provider = filters.values.provider ?? "", runs = (filters.values.runs ?? "") as "" | "local" | "cloud", retiringOnly = filters.values.retiring === "yes";
  const setQ = (x: string) => filters.set({ q: x }), setProvider = (x: string) => filters.set({ provider: x }), setRuns = (x: string) => filters.set({ runs: x }),
    setRetiringOnly = (x: boolean) => filters.set({ retiring: x ? "yes" : "" });
  const [size, setSize] = useRowsPerPage("connections", 50);
  const [use, setUse] = useState<ModelConnectionUse | null>(null);   // CN6: what uses the connection asked about
  const [hidden, setHidden] = usePersistent<string[]>("connections.hidden.v1", ["roles", "key", "updated"]);
  const [choosing, setChoosing] = useState(false);
  const [dialog, setDialog] = useState<null | { c: ModelConnection | null }>(null);
  const [ask, setAsk] = useState<ModelConnection | null>(null);   // a connection to delete, asked first
  const manage = user.permissions.includes("connections.manage");
  useEffect(() => { setUse(null); if (ask) api.modelConnectionUsedBy(ask.name).then(setUse, () => setUse(null)); }, [api, ask]);
  const load = useCallback(async () => {
    try { setList(await api.modelConnections()); setError(null); } catch (e) { setError(message(e)); }
    // the model names that use each connection, for the retiring strip (a page without them still works)
    try { setAliases((await api.modelAliases()).aliases); } catch { setAliases([]); }
  }, [api]);
  useEffect(() => { load(); }, [load]);
  const shown = useMemo(() => (list ?? []).filter((c) => (!provider || c.provider === provider) && (!runs || (runs === "local") === !!c.local) && (!retiringOnly || c.retiring)
    && (!q.trim() || (c.name + " " + (c.model ?? "") + " " + (c.description ?? "") + " " + (c.region ?? "") + " " + (c.data_region ?? "")).toLowerCase().includes(q.trim().toLowerCase()))), [list, q, provider, runs, retiringOnly]);
  const page = pageRows(shown, filters.page, size);
  const retiring = (list ?? []).filter((c) => c.retiring);
  const usedBy = (name: string) => aliases.filter((a) => a.connection === name || a.fallbacks.includes(name))
    .map((a) => (a.connection === name ? "the first choice of " : "a fallback of ") + a.alias);
  const show = (k: string) => !hidden.includes(k);
  const cols = 1 + COLUMNS.filter((c) => show(c.key)).length + 1;
  /** Test a saved connection as it is, from its row. */
  const test = (c: ModelConnection) => api.testModelConnection({ name: c.name, provider: c.provider, model_type: c.model_type ?? "standard", model: c.model ?? null, base_url: c.base_url ?? null,
    key_ref: c.key_ref ?? null }).then((r) => r.ok ? onNotice(c.name + ": connected in " + r.ms + " ms" + (r.answer ? ": " + r.answer : "") + ".") : setError(c.name + ": " + (r.message ?? "the test failed")),
    (e) => setError(message(e)));
  const copy = (c: ModelConnection) => (navigator.clipboard?.writeText(c.name) ?? Promise.reject(new Error("no clipboard")))
    .then(() => onNotice("Copied " + c.name + "."), () => setError("Copying is not allowed here: choose " + c.name + " on the AI step."));
  const del = (c: ModelConnection) => api.deleteModelConnection(c.name).then(() => { onNotice("Deleted the model connection " + c.name + "."); setAsk(null); load(); }, (e) => setError(message(e)));
  const rowMenu = (c: ModelConnection) => [
    ...(manage ? [{ key: "edit", label: "Edit", onSelect: () => setDialog({ c }) }, { key: "test", label: "Test connection", onSelect: () => { test(c); } }] : []),
    { key: "copy", label: "Copy the name", onSelect: () => { copy(c); } },
    ...(manage ? [{ key: "delete", label: "Delete…", separatorBefore: true, onSelect: () => setAsk(c) }] : []),
  ];

  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-mc-title">
      <header className="cc-list-head">
        <PageTitle id="cc-mc-title" name="Model connections" />
        <HelpButton topic={PAGE_HELP} /><PageIntro k="page:connections" />
        {list && <span className="cc-list-count">{list.length} model connection{list.length === 1 ? "" : "s"}</span>}
        <span className="ov-fill" />
        {manage && <Button kind="primary" onClick={() => setDialog({ c: null })}>Create connection</Button>}
      </header><PageTabs />
      {error && <PageError text={error} />}
      {retiring.length > 0 && (
        <div className="cc-mc-strip" role="status" aria-label="Models retiring soon">
          <span className="cc-pill is-pending">{retiring.length} retiring</span>
          <span>{retiring.map((c, i) => {
            const uses = usedBy(c.name);
            return <span key={c.name}>{i > 0 ? "; " : ""}<b>{c.name}</b> retires on {day(c.retires_on!)}{uses.length ? " (" + uses.join(", ") + ")" : ""}</span>;
          })}.</span>
          <span className="ov-fill" />
          {aliases.length > 0 && <a href="#/aliases">Open Model names</a>}
        </div>
      )}
      <div className="cc-list-tools">
      <div className="cc-list-filters" role="group" aria-label="Filters">
        <span className="cc-list-search"><TextInput type="search" aria-label="Search model connections" placeholder="Search connections and models" value={q} onChange={(e) => setQ(e.target.value)} /></span>
        <span className="cc-chip"><Select aria-label="Provider" value={provider} onChange={(e) => setProvider(e.target.value)} options={[{ value: "", label: "Every provider" }, ...PROVIDERS.map(([value, label]) => ({ value, label }))]} /></span>
        <span className="cc-chip"><Select aria-label="Where it runs" value={runs} onChange={(e) => setRuns(e.target.value as typeof runs)}
          options={[{ value: "", label: "Runs: anywhere" }, { value: "local", label: "Local only" }, { value: "cloud", label: "Cloud only" }]} /></span>
        <span className="cc-chip"><Select aria-label="Retiring" value={retiringOnly ? "yes" : ""} onChange={(e) => setRetiringOnly(e.target.value === "yes")}
          options={[{ value: "", label: "Retiring: any" }, { value: "yes", label: "Retiring soon" }]} /></span>
      </div>
      <div className="cc-list-right" role="toolbar" aria-label="List tools"><Button kind="plain" onClick={() => setChoosing(true)}>Columns</Button><RefreshButton onClick={load} /></div>
      </div>
      <div className="cc-list-panel">
        {ask && <div className="cc-list-bulk" role="alert"><span>Delete the model connection {ask.name}? AI steps that use it fail until another is chosen.
          {use ? usedText(use) : " Looking for what uses it…"}</span>
          <Button kind="danger" onClick={() => del(ask)}>Delete</Button><Button kind="plain" onClick={() => setAsk(null)}>Cancel</Button></div>}
        <div className="cc-list-scroll">
        <table className="cc-list-table" aria-label="Model connections list">
          <thead><tr><th scope="col">Connection</th>
            {show("model") && <th scope="col">Model</th>}{show("runs") && <th scope="col">Runs</th>}
            {show("price") && <th scope="col" title="Per million tokens, sent in / answered">Price per million</th>}{show("retires") && <th scope="col">Retires</th>}
            {show("tokens") && <th scope="col">Tokens this month</th>}{show("privacy") && <th scope="col">Privacy</th>}
            {show("roles") && <th scope="col">Roles</th>}{show("key") && <th scope="col">Key</th>}{show("updated") && <th scope="col">Last modified</th>}
            <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
          <tbody>
            {page.map((c) => (
              <tr key={c.name} onClick={rowClick(() => { if (manage) setDialog({ c }); })} className={manage ? undefined : "is-static"}>
                <td className="cc-clip" title={c.description || undefined}>{c.name}</td>
                {show("model") && <td>{c.model ?? ""} <span className="cc-mc-dim">· {providerName(c.provider)}</span>{c.model_type === "fine_tuned" && <span className="cc-tag">fine-tuned</span>}</td>}
                {show("runs") && <td><span className={"cc-pill" + (c.local ? " is-success" : "")}>{c.local ? "Local" : "Cloud"}</span> {c.data_region ?? c.region ?? (c.local ? "this network" : "")}
                  {c.fallback && <span className="cc-mc-dim"> · falls back to {c.fallback}</span>}</td>}
                {show("price") && <td className={priceText(c) === "Not set" ? "cc-mc-dim" : undefined}>{priceText(c)}</td>}
                {show("retires") && <td>{c.retires_on ? <>{c.retiring && <span className="cc-pill is-pending">Retiring</span>} {day(c.retires_on)}</> : <span className="cc-mc-dim">No date</span>}</td>}
                {show("tokens") && <td>{(c.tokens_this_month ?? 0).toLocaleString()}{c.monthly_tokens ? " of " + c.monthly_tokens.toLocaleString() : ""}
                  {c.monthly_tokens ? <span className="cc-meter" role="img" aria-label={pct(c) + "% of the budget"}><span className={pct(c) >= 100 ? "is-full" : pct(c) >= 80 ? "is-high" : ""} style={{ width: pct(c) + "%" }} /></span> : null}</td>}
                {show("privacy") && <td>{[c.pii_analyzer_url ? "Masks personal data" : "", c.content_check === "moderation" ? "Checks answers" : ""].filter(Boolean).join(", ") || (c.local ? "Stays on this network" : "None")}</td>}
                {show("roles") && <td>{(c.allowed_roles ?? []).join(", ") || "Every role"}</td>}
                {show("key") && <td className="ui-mono cc-clip" title={c.key_ref ?? undefined}>{c.hidden ? <span className="cc-none">Hidden</span> : c.key_ref ?? "None"}</td>}
                {show("updated") && <td>{when(c.updated)}{c.updated_by ? " by " + c.updated_by : ""}</td>}
                <td className="cc-list-menu"><RowMenu label={"Actions for " + c.name} items={rowMenu(c)} /></td>
              </tr>
            ))}
            {list && !shown.length && <tr className="is-static"><td colSpan={cols} className="cc-none">{list.length ? "No connections match." : "No model connections yet. Press Create connection to connect an AI model (OpenAI, Azure OpenAI, Anthropic, a local model) for AI steps."}</td></tr>}
            {!list && !error && <tr className="is-static"><td colSpan={cols} className="cc-none" role="status">Loading…</td></tr>}
          </tbody>
        </table>
      </div>
        {list && <Pager total={shown.length} page={filters.page} size={size} onPage={filters.setPage} onSize={setSize} />}</div>
      <p className="cc-list-hint">Runs: Local when the endpoint is on this computer or network, else Cloud with the region you gave. Prices as providers publish them, per million tokens; each call's cost is worked out from them and shown in Monitor › AI governance.</p>
      {choosing && (
        <Dialog open title="Columns" width={360} onClose={() => setChoosing(false)} footer={<Button kind="primary" onClick={() => setChoosing(false)}>Done</Button>}>
          <div className="cc-cols" role="group" aria-label="Columns shown">
            <label className="st-check-line"><input type="checkbox" checked disabled /> Connection</label>
            {COLUMNS.map((c) => (
              <label key={c.key} className="st-check-line"><input type="checkbox" checked={show(c.key)}
                onChange={(e) => setHidden(e.target.checked ? hidden.filter((k) => k !== c.key) : [...hidden, c.key])} /> {c.label}</label>
            ))}
          </div>
        </Dialog>
      )}
      {dialog && <ConnectionForm key={dialog.c?.name ?? "new"} api={api} c={dialog.c} others={(list ?? []).filter((x) => x.name !== dialog.c?.name)} onClose={() => setDialog(null)} onSaved={(t) => { onNotice(t); setDialog(null); load(); }} />}
    </section>
  );
}

/** CN6: what uses a connection, as the delete prompt says it (the delete is refused while anything does). */
export function usedText(u: ModelConnectionUse) {
  const parts = [...u.fallback_of.map((n) => "the fallback of " + n), ...u.model_names.map((n) => "model name " + n), ...(u.default ? ["the default connection"] : []),
    ...(u.agents.length ? [u.agents.length + " agent" + (u.agents.length === 1 ? "" : "s") + " (" + u.agents.slice(0, 5).join(", ") + (u.agents.length > 5 ? " …" : "") + ")"] : []),
    ...(u.hidden ? [u.hidden + " agent" + (u.hidden === 1 ? "" : "s") + " in folders you cannot see"] : [])];
  return parts.length ? " It is used by " + parts.join(", ") + ": choose another connection for them first; the delete is refused until then." : " Nothing uses it.";
}

/** A number for the form: the price per million tokens, as typed. */
const priceField = (p: number | null | undefined) => { const m = perMillion(p); return m == null ? "" : String(m); };

/** A model connection in sections: model, where it runs and what it costs, key and access, privacy and safety, budget; tested before saving. */
function ConnectionForm({ api, c, others, onClose, onSaved }: { api: CrApi; c: ModelConnection | null; others: ModelConnection[]; onClose: () => void; onSaved: (t: string) => void }) {
  const knownCurrency = !c?.currency || CURRENCIES.includes(c.currency);
  const knownRegion = !c?.data_region || DATA_REGIONS.includes(c.data_region);
  const [v, setV] = useState({ name: c?.name ?? "", provider: c?.provider ?? "openai", type: c?.model_type ?? "standard", model: c?.model ?? "", base: c?.base_url ?? "", key: c?.key_ref ?? "",
    description: c?.description ?? "", roles: (c?.allowed_roles ?? []).join(", "), monthly: c?.monthly_tokens ? String(c.monthly_tokens) : "", perMinute: c?.calls_per_minute ? String(c.calls_per_minute) : "",
    perRun: c?.calls_per_run ? String(c.calls_per_run) : "", analyzer: c?.pii_analyzer_url ?? "", check: c?.content_check === "moderation" ? "moderation" : "none",
    region: c?.region ?? "", currency: knownCurrency ? (c?.currency ?? "USD") : OTHER, otherCurrency: knownCurrency ? "" : c?.currency ?? "",
    priceIn: priceField(c?.price_in_per_1k), priceOut: priceField(c?.price_out_per_1k), retires: c?.retires_on ?? "",
    dataRegion: knownRegion ? (c?.data_region ?? "") : OTHER, otherRegion: knownRegion ? "" : c?.data_region ?? "", fallback: c?.fallback ?? "" });
  const [test, setTest] = useState<{ ok: boolean; text: string } | null>(null);
  const [preset, setPreset] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [confirm, setConfirm] = useState(false);
  // manage review CN1: the key going to another host is confirmed first
  const [hostChange, setHostChange] = useState<string | null>(null);
  const save = (confirmHost: boolean) => api.saveModelConnection(v.name.trim(), { ...body(), ...(confirmHost ? { confirm_host_change: true } : {}) })
    .then(() => onSaved("Saved the model connection " + v.name.trim() + "."), (e) => { if (e instanceof CrFailure && e.code === "CR.CONFIRM") { setHostChange(e.error.message); setError(null); } else setError(message(e)); });
  const set = (k: keyof typeof v) => (e: { target: { value: string } }) => setV({ ...v, [k]: e.target.value });
  const local = isLocal(v.provider, v.base);
  /** A price per million tokens as typed, sent per 1,000 tokens (as the gateway works it out); empty is no price. */
  const per1k = (s: string) => s.trim() === "" ? null : String(Number(s) / 1000);
  const body = () => ({ provider: v.provider, model_type: v.type, model: v.model.trim() || null, base_url: v.base.trim() || null, key_ref: v.key.trim() || null, description: v.description,
    allowed_roles: v.roles.split(",").map((x) => x.trim()).filter(Boolean), monthly_tokens: Number(v.monthly || 0), calls_per_minute: Number(v.perMinute || 0), calls_per_run: Number(v.perRun || 0),
    pii_analyzer_url: v.analyzer.trim() || null, content_check: v.check, region: v.region.trim() || null,
    currency: (v.currency === OTHER ? v.otherCurrency.trim().toUpperCase() : v.currency) || null, price_in_per_1k: per1k(v.priceIn), price_out_per_1k: per1k(v.priceOut),
    retires_on: v.retires || null, data_region: (v.dataRegion === OTHER ? v.otherRegion.trim() : v.dataRegion) || null, fallback: v.fallback || null });
  return (
    <Dialog open title={c ? "Model connection " + c.name : "Create model connection"} width={760} onClose={onClose} footer={<>
      {c && <Button kind="danger" onClick={() => setConfirm(true)}>Delete</Button>}
      <Button kind="secondary" onClick={() => { setTest({ ok: true, text: "Testing…" }); api.testModelConnection({ name: v.name.trim(), ...body() })
        .then((r) => setTest({ ok: r.ok, text: r.ok ? "Connected in " + r.ms + " ms" + (r.answer ? ": " + r.answer : "") : r.message ?? "Failed" }), (e) => setTest({ ok: false, text: message(e) })); }}>Test connection</Button>
      <span className="st-bar-fill" /><Button kind="plain" onClick={onClose}>Cancel</Button>
      <Button kind="primary" disabled={!v.name.trim()} onClick={() => save(false)}>
        {c ? "Save changes" : "Create connection"}</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {hostChange && <div className="st-alert" role="alert"><span>{hostChange}.</span>
        <Button kind="danger" onClick={() => { setHostChange(null); save(true); }}>Send the key to the new host</Button><Button kind="plain" onClick={() => setHostChange(null)}>Cancel</Button></div>}
      {test && <p className={test.ok ? "st-notice" : "st-alert"} role="status">{test.text}</p>}
      {confirm && <div className="st-alert" role="alert"><span>Delete {c!.name}? AI steps that use it fail until another is chosen.
        {c!.fallback_of?.length ? " It is the fallback of " + c!.fallback_of.join(", ") + ": choose another for them first." : ""}</span>
        <Button kind="danger" onClick={() => api.deleteModelConnection(c!.name).then(() => onSaved("Deleted the model connection " + c!.name + "."), (e) => setError(message(e)))}>Delete</Button>
        <Button kind="plain" onClick={() => setConfirm(false)}>Cancel</Button></div>}
      <h3 className="cc-log-title">Model</h3>
      {!c && <Field label="Start from">{(id) => <Select id={id} value={preset} onChange={(e) => { const p = PRESETS.find((x) => x.id === e.target.value);
        setPreset(e.target.value);
        if (p) setV({ ...v, ...p.fill, name: v.name || (p.id === "onechat" ? "onechat-flow" : v.name) }); }}
        options={[{ value: "", label: "Fill in yourself" }, ...PRESETS.map((p) => ({ value: p.id, label: p.label }))]} />}</Field>}
      {v.provider === "openai_compatible" && /^ooa-(flow-)?assistant/.test(v.model) && <p className="st-muted" role="note">A OneChat model: it only writes agent steps,
        so keep it out of the default connection. Studio's assistant offers Auto, Fast, Smart and Ultra for it; give the server's token in the vault.</p>}
      <div className="cc-grid2">
        <Field label="Name">{(id) => <TextInput id={id} value={v.name} disabled={!!c} placeholder="company-gpt" onChange={set("name")} />}</Field>
        <Field label="Provider">{(id) => <Select id={id} value={v.provider} onChange={set("provider")} options={PROVIDERS.map(([value, label]) => ({ value, label }))} />}</Field>
        <Field label="Model or deployment">{(id) => <TextInput id={id} value={v.model} onChange={set("model")} />}</Field>
        <Field label="Type">{(id) => <Select id={id} value={v.type} onChange={set("type")} options={[{ value: "standard", label: "Standard model" }, { value: "fine_tuned", label: "Fine-tuned model" }]} />}</Field>
      </div>
      {HELP[v.provider] && <p className="st-muted">{HELP[v.provider]}</p>}
      <Field label="Endpoint (optional)">{(id) => <TextInput id={id} value={v.base} placeholder="https://..." onChange={set("base")} />}</Field>
      <h3 className="cc-log-title">Where it runs and what it costs</h3>
      <p className="cc-mc-runs"><span>Runs</span><span className={"cc-pill" + (local ? " is-success" : "")}>{local ? "Local" : "Cloud"}</span>
        <span className="cc-mc-dim">worked out from the provider and endpoint: an OpenAI-compatible model on this computer or your network counts as Local</span></p>
      <div className="cc-grid2">
        <Field label="Data region: where the provider keeps the data">{(id) => <Select id={id} value={v.dataRegion} onChange={set("dataRegion")}
          options={[{ value: "", label: "Not set" }, ...DATA_REGIONS.map((x) => ({ value: x, label: x })), { value: OTHER, label: "Other…" }]} />}</Field>
        {v.dataRegion === OTHER && <Field label="Data region name">{(id) => <TextInput id={id} value={v.otherRegion} maxLength={60} placeholder="Region Ile-de-France" onChange={set("otherRegion")} />}</Field>}
        <Field label="Provider region: the provider's own name for it">{(id) => <TextInput id={id} value={v.region} placeholder="West Europe, eu-central-1" onChange={set("region")} />}</Field>
        <Field label="Currency of the prices">{(id) => <Select id={id} value={v.currency} onChange={set("currency")}
          options={[...CURRENCIES.map((x) => ({ value: x, label: x })), { value: OTHER, label: "Other…" }]} />}</Field>
        {v.currency === OTHER && <Field label="Currency code (three letters)">{(id) => <TextInput id={id} value={v.otherCurrency} maxLength={3} placeholder="ZAR" onChange={set("otherCurrency")} />}</Field>}
        <Field label="Price per million tokens in">{(id) => <TextInput id={id} type="number" min={0} step="any" value={v.priceIn} placeholder="not set" onChange={set("priceIn")} />}</Field>
        <Field label="Price per million tokens out">{(id) => <TextInput id={id} type="number" min={0} step="any" value={v.priceOut} placeholder="not set" onChange={set("priceOut")} />}</Field>
        <Field label="Retires on: the date the provider stops the model (empty: none announced)">{(id) => <TextInput id={id} type="date" value={v.retires} onChange={set("retires")} />}</Field>
        <Field label="Fallback connection">{(id) => <Select id={id} value={v.fallback} onChange={set("fallback")}
          options={[{ value: "", label: "None" }, ...others.map((o) => ({ value: o.name, label: o.name + (o.data_region ? " (" + o.data_region + ")" : "") }))]} />}</Field>
      </div>
      <p className="st-muted">Runs use the fallback when this connection fails for a reason worth retrying elsewhere, from its retirement date on (without a fallback it keeps
        working), or when the folder's AI guardrails do not allow its data region. Once an AI agent step moves to the fallback, it stays on it for the rest of the step.</p>
      <p className="st-muted">Each call's cost is tokens in × price in + tokens out × price out. Without prices, calls are still recorded, without a cost.
        A model is marked Retiring ahead of its date (Settings: warn before a model retires), and the model names that use it show it too.</p>
      <h3 className="cc-log-title">Key and access</h3>
      <div className="cc-grid2">
        <Field label="API key from the Credential vault (folder/credential/attribute)">{(id) => <TextInput id={id} value={v.key} placeholder="ai/openai/key" onChange={set("key")} />}</Field>
        <Field label="Roles that may use it (separated by commas; empty: every role)">{(id) => <TextInput id={id} value={v.roles} onChange={set("roles")} />}</Field>
      </div>
      <Field label="Description">{(id) => <TextInput id={id} value={v.description} onChange={set("description")} />}</Field>
      <h3 className="cc-log-title">Privacy and safety</h3>
      <div className="cc-grid2">
        <Field label="Microsoft Presidio analyzer: masks names, places and ids before the model sees them">{(id) => <TextInput id={id} value={v.analyzer} placeholder="https://presidio-analyzer.internal" onChange={set("analyzer")} />}</Field>
        <Field label="Content check">{(id) => <Select id={id} value={v.check} onChange={set("check")} options={[{ value: "none", label: "No content check" }, { value: "moderation", label: "Check answers with the provider's moderation endpoint" }]} />}</Field>
      </div>
      <h3 className="cc-log-title">Budget and limits</h3>
      <div className="cc-grid2">
        <Field label={"Tokens a month (in and out)" + (c?.tokens_this_month ? "; " + c.tokens_this_month.toLocaleString() + " used this month" : "")}>{(id) => <TextInput id={id} type="number" min={0} value={v.monthly} placeholder="no limit" onChange={set("monthly")} />}</Field>
        <Field label="Calls a minute, per run (more calls wait)">{(id) => <TextInput id={id} type="number" min={0} value={v.perMinute} placeholder="no limit" onChange={set("perMinute")} />}</Field>
        <Field label="Calls a run (more calls fail)">{(id) => <TextInput id={id} type="number" min={0} value={v.perRun} placeholder="no limit" onChange={set("perRun")} />}</Field>
      </div>
      <p className="cc-list-hint">When the month's tokens are used up, AI steps fail with AI.BUDGET_REACHED until the next month or a higher budget. Runners read the key from the vault only while an agent runs, and only for agents whose owner may use that vault folder.</p>
    </Dialog>
  );
}
