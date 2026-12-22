import { useCallback, useEffect, useMemo, useState } from "react";
import type { CrApi, EventDeliveryDetail, EventDeliveryPage, EventSubscription, EventSubscriptionList, TraceExportSettings } from "../api/cr";
import { Button, Dialog, Field, HelpButton, Select, TextInput, type HelpTopic, PageError } from "../components";
import { RefreshButton, RowMenu, rowClick, when } from "./ListParts";
import { PageIntro } from "../shell/PageIntro";
import { PageTabs, PageTitle } from "../shell/PageFrame";

/**
 * Manage > Event subscriptions (gap G38; webhooks, and run logs streamed to a log platform such as
 * Splunk): addresses One CommandCenter posts its events to as they happen (runs, work items, runners, alerts, audit
 * entries, run log lines), signed with a secret shown once, with a test button and how delivery goes. Below the list,
 * the metrics token for GET /metrics (Prometheus). Needs events.manage (administrators).
 * Manage review PL8 (22 Dec 2026): each subscription's deliveries (kept on the server) with their attempts, sending one or
 * every failed one again, and Paused with Resume when a receiver failed too often in a row.
 */
const message = (e: unknown) => e instanceof Error ? e.message : String(e);

/** The event types by family, in our words, for the dialog's tick boxes. */
const GROUPS: { title: string; types: [string, string][] }[] = [
  { title: "Runs", types: [["run.queued", "Queued"], ["run.started", "Started"], ["run.finished", "Finished (any result)"], ["run.failed", "Failed"],
    ["run.paused", "Paused"], ["run.resumed", "Resumed"], ["run.log", "Run log lines"]] },
  { title: "Work items", types: [["queue.item_added", "Added"], ["queue.item_started", "Started"], ["queue.item_finished", "Finished"], ["queue.item_abandoned", "Abandoned"]] },
  { title: "Runners", types: [["runner.online", "Came online"], ["runner.offline", "Went offline"], ["runner.restarted", "Started again after it stopped"]] },
  { title: "Other", types: [["alert.raised", "Alert raised"], ["alert.cleared", "Alert cleared"], ["audit.entry", "Every audit entry"]] },
];

const HELP: HelpTopic = { title: "Event subscriptions", about: "One CommandCenter posts its events as they happen to the addresses listed here: "
  + "a webhook receiver, an integration platform, or Splunk's HTTP Event Collector. Each event is one JSON message.",
  items: [
    { name: "Events", text: "Runs (queued, started, finished, failed, paused, resumed, and their log lines), work items, runners coming online or going offline, "
      + "alerts raised, and every audit entry. A type ending in * takes a whole family, such as queue.item_*." },
    { name: "Format", text: "JSON: the event as it is, signed. Splunk: the shape Splunk's HTTP Event Collector takes, with the collector token as the secret; each run log line becomes one Splunk event." },
    { name: "Signature", text: "JSON events carry X-OOA-Signature: sha256= and the HMAC-SHA256 of the X-OOA-Timestamp value, a dot and the body, made with the secret. "
      + "The receiver makes the same and compares, and refuses old timestamps. X-OOA-Event-Id is the event's id: the same event may come twice, so keep the ids you have seen." },
    { name: "Secret", text: "Made for you and shown once when the subscription is made or when you ask for a new one. It is kept encrypted and never shown again." },
    { name: "Only for", text: "Folders or agent paths, such as Finance/. Events about other agents are not sent. Events that name no agent (runners, most audit entries) are always sent." },
    { name: "Delivery", text: "In the background, never holding up a run. Every delivery is kept on the server first, so none is lost when the server is busy or restarts. "
      + "A receiver that does not answer, or answers 408, 429 or 5xx, is tried again after 2 s, 10 s, 30 s and 2 minutes. "
      + "Failures counts deliveries that failed in a row; it goes back to 0 after one succeeds. Each event is sent once, by one One CommandCenter node." },
    { name: "Deliveries…", text: "In the row's ⋯ menu: the events sent to the receiver, newest first, with each attempt's answer. Send again sends one delivered or failed event "
      + "(with the same event id); Send all failed again does it for every failed one. Delivered and failed ones are kept for the days set in Settings." },
    { name: "Paused", text: "A subscription whose deliveries fail too often in a row (Settings: Pause a subscription after) is paused, an alert is raised, and its events wait. "
      + "Fix the receiver, then Resume: the waiting events are sent." },
    { name: "Addresses", text: "https:// addresses on the public internet. Settings > E-mail, proxy and SIEM > Event subscriptions can allow http:// (test systems), list "
      + "receivers inside your own network one by one (host names or address ranges), or allow every private address. Events go to the address that was checked, "
      + "so a name that answers differently a moment later cannot send them elsewhere." },
    { name: "Metrics", text: "GET /metrics gives One CommandCenter's figures in the Prometheus format (runs, durations, queues, runners, alerts, licence seats, memory). "
      + "Prometheus, or the OpenTelemetry Collector's Prometheus receiver, reads it with the metrics token as a bearer token. Each node answers for itself with its node label." },
    { name: "Trace export", text: "Sends each finished run's trace to an OpenTelemetry collector (OTLP over HTTP, JSON; /v1/traces is added to an address with no path): "
      + "the run, its child agents and tool runs, each step with its times, status and error code, and each AI call with its model, tokens and cost under OpenTelemetry's GenAI names. "
      + "No variable values, inputs, prompts or answers are sent. Off until you switch it on. Header values (a collector's API key) are vault references, read when sending. "
      + "A failed send is tried again for up to an hour. The address follows the same rules as event subscriptions." },
  ] };

/** How the list names a type: "Run failed", "Work item added", "Run log lines". */
const typeLabel = (t: string) => {
  if (t === "run.log") return "Run log lines";
  if (t.endsWith("*")) return t;
  for (const g of GROUPS) for (const [k, l] of g.types) if (k === t) return g.title === "Other" ? l : g.title.replace(/s$/, "") + " " + l.toLowerCase();
  return t;
};
const eventsText = (events: string[]) => events.map(typeLabel).join(", ");

export function EventSubscriptions({ api, onNotice }: { api: CrApi; onNotice: (t: string) => void }) {
  const [data, setData] = useState<EventSubscriptionList | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [q, setQ] = useState("");
  const [editing, setEditing] = useState<EventSubscription | "new" | null>(null);
  const [deleting, setDeleting] = useState<EventSubscription | null>(null);
  const [shown, setShown] = useState<{ what: string; value: string } | null>(null);   // a secret or token, shown once
  const [traces, setTraces] = useState<TraceExportSettings | null>(null);
  const [tracesOpen, setTracesOpen] = useState(false);
  const [deliveriesOf, setDeliveriesOf] = useState<EventSubscription | null>(null);
  const load = useCallback(async () => {
    try { setData(await api.eventSubscriptions()); setError(null); } catch (e) { setError(message(e)); }
    api.traceExport().then(setTraces, () => setTraces(null));
  }, [api]);
  useEffect(() => { load(); }, [load]);
  const list = useMemo(() => (data?.subscriptions ?? []).filter((s) => !q.trim()
    || [s.name, s.url, s.events.join(" "), s.filters.join(" ")].join(" ").toLowerCase().includes(q.trim().toLowerCase())), [data, q]);
  const fail = (e: unknown) => setError(message(e));
  // after an action: the list again, keeping any message the action left
  const reload = () => { api.eventSubscriptions().then(setData, fail); };
  const toggle = (s: EventSubscription) => api.setEventSubscriptionEnabled(s.id, !s.enabled)
    .then(() => { onNotice((s.enabled ? "Turned off " : "Turned on ") + s.name + "."); load(); }, fail);
  const test = (s: EventSubscription) => api.testEventSubscription(s.id).then((r) => {
    if (r.ok) onNotice("The receiver of " + s.name + " accepted the test event (HTTP " + r.status + ").");
    else setError("The test event to " + s.name + " was not accepted: " + (r.error ?? "no answer"));
    reload();
  }, fail);
  const remove = (s: EventSubscription) => api.deleteEventSubscription(s.id)
    .then(() => { onNotice("Deleted " + s.name + "."); setDeleting(null); load(); }, (e) => { setDeleting(null); fail(e); });
  const resume = (s: EventSubscription) => api.resumeEventSubscription(s.id)
    .then(() => { onNotice("Resumed " + s.name + "; its waiting events are being sent."); load(); }, fail);
  const menu = (s: EventSubscription) => [
    { key: "edit", label: "Edit", onSelect: () => setEditing(s) },
    { key: "deliveries", label: "Deliveries…", onSelect: () => setDeliveriesOf(s) },
    ...(s.paused_at ? [{ key: "resume", label: "Resume", onSelect: () => { resume(s); } }] : []),
    { key: "test", label: "Send a test event", onSelect: () => { test(s); } },
    { key: "toggle", label: s.enabled ? "Turn off" : "Turn on", onSelect: () => { toggle(s); } },
    { key: "delete", label: "Delete…", separatorBefore: true, onSelect: () => setDeleting(s) },
  ];
  const origin = typeof window !== "undefined" ? window.location.origin : "";
  const makeToken = () => api.makeMetricsToken().then((r) => { setShown({ what: "Metrics token", value: r.token }); load(); }, fail);
  const dropToken = () => api.deleteMetricsToken().then(() => { onNotice("Removed the metrics token; scrapes with it are refused."); load(); }, fail);
  const testTraces = () => api.testTraceExport().then((r) => {
    if (r.ok) onNotice("The collector accepted the test trace (HTTP " + r.status + ").");
    else setError("The test trace was not accepted: " + (r.error ?? "no answer"));
    load();
  }, fail);
  const tn = traces?.this_node;

  return (
    <section className="st-page cc-home cc-list" aria-labelledby="cc-events-title">
      <header className="cc-list-head">
        <PageTitle id="cc-events-title" name="Event subscriptions" />
        <HelpButton topic={HELP} /><PageIntro k="page:events" />
        {data && <span className="cc-list-count">{data.subscriptions.length + (data.subscriptions.length === 1 ? " subscription" : " subscriptions")}</span>}
        <span className="ov-fill" />
        <Button kind="primary" onClick={() => setEditing("new")}>Create subscription</Button>
      </header><PageTabs />
      {error && <PageError text={error} />}
      {shown && <div className="cc-list-bulk" role="status">
        <span>{shown.what}, shown this once: copy it now.</span>
        <TextInput readOnly mono aria-label={shown.what} value={shown.value} onFocus={(e) => e.currentTarget.select()} />
        <Button kind="plain" onClick={() => setShown(null)}>Done</Button>
      </div>}
      <div className="cc-list-tools">
        <div className="cc-list-filters" role="group" aria-label="Filters">
          <span className="cc-list-search"><TextInput type="search" aria-label="Search subscriptions" placeholder="Search subscriptions" value={q} onChange={(e) => setQ(e.target.value)} /></span>
          {data && (data.allow_http || data.allow_private) && <span className="cc-tag">Settings allow {[data.allow_http && "http://", data.allow_private && "private addresses"].filter(Boolean).join(" and ")}</span>}
        </div>
        <div className="cc-list-right" role="toolbar" aria-label="List tools"><RefreshButton onClick={load} /></div>
      </div>
      <div className="cc-list-panel">
        {deleting && <div className="cc-list-bulk" role="alert"><span>Delete the subscription {deleting.name}? Its receiver gets no more events.</span>
          <Button kind="danger" onClick={() => remove(deleting)}>Delete</Button><Button kind="plain" onClick={() => setDeleting(null)}>Cancel</Button></div>}
        <div className="cc-list-scroll">
          <table className="cc-list-table" aria-label="Event subscriptions list">
            <thead><tr>{["Status", "Name", "Receiver", "Events", "Last delivery", "Failures in a row"].map((h) => <th key={h} scope="col">{h}</th>)}
              <th scope="col" className="cc-list-menu"><span className="st-sr">Actions</span></th></tr></thead>
            <tbody>
              {list.map((s) => (
                <tr key={s.id} onClick={rowClick(() => setEditing(s))}>
                  <td>{s.enabled && s.paused_at
                    ? <span className="cc-pill is-failed" title={s.paused_reason ?? undefined}><span className="cc-pill-dot" />Paused</span>
                    : <span className={"cc-pill is-" + (s.enabled ? "active" : "disabled")}><span className="cc-pill-dot" />{s.enabled ? "On" : "Off"}</span>}</td>
                  <td>{s.name}{s.format === "splunk" && <span className="cc-tag">Splunk</span>}</td>
                  <td className="cc-clip" title={s.url}>{s.url}</td>
                  <td className="cc-clip" title={eventsText(s.events) + (s.filters.length ? "\nOnly for " + s.filters.join(", ") : "")}>
                    {eventsText(s.events)}{s.filters.length ? " · only " + s.filters.join(", ") : ""}</td>
                  <td className="cc-clip" title={s.last_error ?? undefined}>{s.last_delivery ? (s.failures ? "Failed" : "Delivered") + (s.last_status && s.last_status !== "error" ? " (" + s.last_status + ")" : "") + " " + when(s.last_delivery) : "Nothing sent yet"}</td>
                  <td>{s.failures ? <span className="cc-err" title={s.last_error ?? undefined}>{s.failures}</span> : 0}
                    {s.deliveries?.waiting ? <span className="cc-none"> · {s.deliveries.waiting} waiting</span> : null}</td>
                  <td className="cc-list-menu"><RowMenu label={"Actions for " + s.name} items={menu(s)} /></td>
                </tr>
              ))}
              {data && !list.length && <tr className="is-static"><td colSpan={7} className="cc-none">{data.subscriptions.length ? "No subscriptions match." : "No subscriptions yet. Press Create subscription to make one."}</td></tr>}
              {!data && !error && <tr className="is-static"><td colSpan={7} className="cc-none" role="status">Loading…</td></tr>}
            </tbody>
          </table>
        </div>
      </div>
      <div className="cc-list-panel cc-panel-text cc-gap" aria-labelledby="cc-metrics-title" role="region">
        <h2 id="cc-metrics-title" className="cc-log-title">Metrics for Prometheus</h2>
        <p>Address <code>{origin}/metrics</code>, read with the metrics token as a bearer token ({data?.metrics_token ? "a token is set" : "no token yet"}).
          The OpenTelemetry Collector reads it with its Prometheus receiver.</p>
        <p>
          <Button kind="secondary" onClick={makeToken}>{data?.metrics_token ? "Make a new token" : "Make a metrics token"}</Button>{" "}
          {data?.metrics_token && <Button kind="plain" onClick={dropToken}>Remove the token</Button>}
        </p>
      </div>
      <div className="cc-list-panel cc-panel-text cc-gap" aria-labelledby="cc-traces-title" role="region">
        <h2 id="cc-traces-title" className="cc-log-title">Trace export (OpenTelemetry)</h2>
        <p>Sends each finished run's trace to an OpenTelemetry collector: steps, times, statuses, AI models, tokens and cost. No values, prompts or answers.</p>
        <p>{traces?.enabled ? <><strong>On</strong>, to <code>{traces.url}</code></> : traces?.url ? <><strong>Off</strong> (address <code>{traces.url}</code>)</> : <strong>Off</strong>}
          {traces?.headers?.length ? " · headers " + traces.headers.map((h) => h.name).join(", ") : ""}
          {tn && (tn.sent || tn.failed || tn.waiting || tn.last_status) ? " · this node: " + tn.sent + " sent, " + tn.failed + " failed" + (tn.waiting ? ", " + tn.waiting + " waiting" : "")
            + (tn.dropped ? ", " + tn.dropped + " dropped (queue full)" : "") + (tn.last_status ? ", last answer " + tn.last_status : "") : ""}
          {tn?.last_error && <span className="cc-err"> · {tn.last_error}</span>}</p>
        <p>
          <Button kind="secondary" onClick={() => setTracesOpen(true)}>Set up trace export</Button>{" "}
          {traces?.url && <Button kind="plain" onClick={testTraces}>Send a test trace</Button>}
        </p>
      </div>
      {deliveriesOf && <DeliveriesDialog api={api} sub={deliveriesOf} onNotice={onNotice} onClose={() => { setDeliveriesOf(null); reload(); }} />}
      {tracesOpen && <TraceExportDialog api={api} value={traces} onClose={() => setTracesOpen(false)}
        onSaved={(t) => { setTraces(t); setTracesOpen(false); onNotice(t.enabled ? "Trace export is on." : "Trace export is off."); }} />}
      {editing && <SubscriptionDialog api={api} sub={editing === "new" ? null : editing} onClose={() => setEditing(null)}
        onSaved={(t, secret) => { onNotice(t); setEditing(null); if (secret) setShown({ what: "Signing secret", value: secret }); load(); }} />}
    </section>
  );
}

/** Trace export's settings: on or off, the collector's address, and headers whose values are vault references. */
function TraceExportDialog({ api, value, onClose, onSaved }: { api: CrApi; value: TraceExportSettings | null; onClose: () => void; onSaved: (t: TraceExportSettings) => void }) {
  const [enabled, setEnabled] = useState(!!value?.enabled);
  const [url, setUrl] = useState(value?.url ?? "");
  const [headers, setHeaders] = useState<{ name: string; ref: string }[]>(value?.headers ?? []);
  const [error, setError] = useState<string | null>(null);
  const set = (i: number, k: "name" | "ref", v: string) => setHeaders(headers.map((h, j) => j === i ? { ...h, [k]: v } : h));
  const save = () => api.saveTraceExport({ enabled, url: url.trim(), headers: headers.filter((h) => h.name.trim() || h.ref.trim()).map((h) => ({ name: h.name.trim(), ref: h.ref.trim() })) })
    .then(onSaved, (e) => setError(message(e)));
  return (
    <Dialog open title="Trace export (OpenTelemetry)" width={640} onClose={onClose}
      footer={<><Button kind="plain" onClick={onClose}>Cancel</Button><Button kind="primary" disabled={enabled && !url.trim()} onClick={save}>Save</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <label className="st-check-line"><input type="checkbox" checked={enabled} onChange={(e) => setEnabled(e.target.checked)} /> Send each finished run's trace</label>
      <Field label="Collector address" hint="OTLP over HTTP, such as https://otel.example.com:4318 (/v1/traces is added when the address has no path)">
        {(id) => <TextInput id={id} type="url" value={url} maxLength={1000} placeholder="https://" onChange={(e) => setUrl(e.target.value)} />}</Field>
      <h3 className="cc-log-title" id="cc-traces-headers">Headers</h3>
      <p className="st-muted">For a collector that needs a key. The value is a vault reference (vault folder/credential/attribute), read when sending; it is never shown here.</p>
      <div role="group" aria-labelledby="cc-traces-headers">
        {headers.map((h, i) => <div key={i} className="cc-grid2">
          <Field label={"Header " + (i + 1) + " name"}>{(id) => <TextInput id={id} value={h.name} maxLength={100} placeholder="x-api-key" onChange={(e) => set(i, "name", e.target.value)} />}</Field>
          <Field label={"Header " + (i + 1) + " value (vault reference)"}>{(id) => <span className="cc-inline">
            <TextInput id={id} value={h.ref} maxLength={300} placeholder="Observability/collector/key" onChange={(e) => set(i, "ref", e.target.value)} />
            <Button kind="plain" onClick={() => setHeaders(headers.filter((_, j) => j !== i))}>Remove</Button></span>}</Field>
        </div>)}
        {headers.length < 10 && <Button kind="plain" onClick={() => setHeaders([...headers, { name: "", ref: "" }])}>Add a header</Button>}
      </div>
    </Dialog>
  );
}

/** Making or changing a subscription: where, which events, which format, which agents, and its secret. */
function SubscriptionDialog({ api, sub, onClose, onSaved }: { api: CrApi; sub: EventSubscription | null; onClose: () => void; onSaved: (t: string, secret?: string) => void }) {
  const [v, setV] = useState({ name: sub?.name ?? "", url: sub?.url ?? "", format: sub?.format ?? "json", events: sub?.events ?? ["run.finished"],
    filters: (sub?.filters ?? []).join(", "), secret: "", rotate: false });
  const [error, setError] = useState<string | null>(null);
  const has = (t: string) => v.events.includes(t);
  const tick = (t: string, on: boolean) => setV({ ...v, events: on ? [...v.events, t] : v.events.filter((x) => x !== t) });
  const save = () => api.saveEventSubscription(sub?.id ?? null, { name: v.name.trim(), url: v.url.trim(), format: v.format, events: v.events,
    filters: v.filters.split(",").map((x) => x.trim()).filter(Boolean), enabled: sub?.enabled ?? true,
    ...(v.secret.trim() ? { secret: v.secret.trim() } : {}), ...(v.rotate ? { rotate_secret: true } : {}) })
    .then((r) => onSaved((sub ? "Saved " : "Made ") + v.name.trim() + ".", r.secret), (e) => setError(message(e)));
  const splunk = v.format === "splunk";
  return (
    <Dialog open title={sub ? "Event subscription " + sub.name : "New event subscription"} width={680} onClose={onClose}
      footer={<><Button kind="plain" onClick={onClose}>Cancel</Button>
        <Button kind="primary" disabled={!v.name.trim() || !v.url.trim() || !v.events.length} onClick={save}>{sub ? "Save" : "Make the subscription"}</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <div className="cc-grid2">
        <Field label="Name">{(id) => <TextInput id={id} value={v.name} maxLength={120} placeholder="Run results to ServiceNow" onChange={(e) => setV({ ...v, name: e.target.value })} />}</Field>
        <Field label="Format">{(id) => <Select id={id} value={v.format} onChange={(e) => setV({ ...v, format: e.target.value as "json" | "splunk", rotate: false })}
          options={[{ value: "json", label: "JSON, signed" }, { value: "splunk", label: "Splunk HTTP Event Collector" }]} />}</Field>
      </div>
      <Field label="Receiver address" hint={splunk ? "The collector's address, such as https://splunk.example.com:8088/services/collector/event" : "Each event is posted here as JSON"}>
        {(id) => <TextInput id={id} type="url" value={v.url} maxLength={1000} placeholder="https://" onChange={(e) => setV({ ...v, url: e.target.value })} />}</Field>
      <h3 className="cc-log-title" id="cc-events-pick">Events</h3>
      <div role="group" aria-labelledby="cc-events-pick">
        <div className="cc-grid2">
          {GROUPS.map((g) => <div key={g.title} role="group" aria-label={g.title} className="cc-ev-types">
            <strong>{g.title}</strong>
            {g.types.map(([t, l]) => <label key={t} className="st-check-line"><input type="checkbox" checked={has(t)} onChange={(e) => tick(t, e.target.checked)} /> {l}</label>)}
          </div>)}
        </div>
      </div>
      <Field label="Only for these folders or agents" hint="Paths separated by commas, such as Finance/. Empty: every agent.">
        {(id) => <TextInput id={id} value={v.filters} placeholder="Finance/, HR/Payroll.flow.json" onChange={(e) => setV({ ...v, filters: e.target.value })} />}</Field>
      <Field label={splunk ? "Collector token" : "Signing secret"}
        hint={splunk ? (sub?.has_secret ? "Kept. Paste a new token to change it." : "The HTTP Event Collector token from Splunk.")
          : sub ? "Kept. Paste your own to change it, or make a new one below." : "Leave empty and one is made for you, shown once."}>
        {(id) => <TextInput id={id} type="password" autoComplete="new-password" value={v.secret} onChange={(e) => setV({ ...v, secret: e.target.value })} />}</Field>
      {sub && !splunk && <label className="st-check-line"><input type="checkbox" checked={v.rotate} onChange={(e) => setV({ ...v, rotate: e.target.checked })} /> Make a new signing secret (the old one stops working)</label>}
    </Dialog>
  );
}

const STATUS_PILL: Record<string, [string, string]> = { pending: ["Waiting", "pending"], delivered: ["Delivered", "success"], failed: ["Failed", "failed"] };
const PAGE = 50;

/**
 * A subscription's deliveries (PL8), newest first and paged on the server: status, event, attempts and the receiver's last
 * answer. A row opens its attempts and the event it carries; Send again sends one delivered or failed event, and Send all
 * failed again every failed one.
 */
export function DeliveriesDialog({ api, sub, onClose, onNotice }: { api: CrApi; sub: EventSubscription; onClose: () => void; onNotice: (t: string) => void }) {
  const [status, setStatus] = useState("");
  const [offset, setOffset] = useState(0);
  const [page, setPage] = useState<EventDeliveryPage | null>(null);
  const [open, setOpen] = useState<EventDeliveryDetail | null>(null);
  const [error, setError] = useState<string | null>(null);
  const read = useCallback(() => api.eventDeliveries(sub.id, { status, offset, limit: PAGE }).then((p) => { setPage(p); setError(null); }, (e) => setError(message(e))),
    [api, sub.id, status, offset]);
  useEffect(() => { read(); }, [read]);
  const again = (id: string) => api.redeliverEvent(sub.id, id).then(() => { onNotice("The event is being sent again to " + sub.name + "."); setOpen(null); read(); }, (e) => setError(message(e)));
  const allFailed = () => api.redeliverFailedEvents(sub.id).then((r) => { onNotice(r.redelivered + " failed " + (r.redelivered === 1 ? "event is" : "events are") + " being sent again."); read(); },
    (e) => setError(message(e)));
  const show = (id: string) => api.eventDelivery(sub.id, id).then(setOpen, (e) => setError(message(e)));
  const c = page?.counts;
  const total = page?.total ?? 0;
  return (
    <Dialog open title={"Deliveries of " + sub.name} width={980} onClose={onClose}
      footer={<><Button kind="plain" onClick={onClose}>Close</Button>
        <Button kind="secondary" disabled={!c?.failed} onClick={allFailed}>Send all failed again{c?.failed ? " (" + c.failed + ")" : ""}</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {sub.paused_at && <p className="st-alert">Paused {when(sub.paused_at)}: {sub.paused_reason ?? "its deliveries failed too often in a row"}. Its events wait until it is resumed.</p>}
      <div className="cc-list-filters" role="group" aria-label="Delivery filters">
        <span className="cc-chip"><Select aria-label="Status" value={status} onChange={(e) => { setStatus(e.target.value); setOffset(0); }}
          options={[{ value: "", label: "Any status" }, { value: "pending", label: "Waiting" + (c ? " (" + c.pending + ")" : "") },
            { value: "delivered", label: "Delivered" + (c ? " (" + c.delivered + ")" : "") }, { value: "failed", label: "Failed" + (c ? " (" + c.failed + ")" : "") }]} /></span>
        <span className="ov-fill" />
        <RefreshButton onClick={read} />
      </div>
      {open && <div className="cc-list-bulk" role="region" aria-label="Delivery details">
        <span><strong>{open.event_type}</strong> <span className="ui-mono">{open.event_id}</span> · {open.attempts} attempt{open.attempts === 1 ? "" : "s"}:{" "}
          {open.attempts_log.map((a) => when(a.at) + " " + (a.status ?? "") + (a.error ? " – " + a.error : "")).join(" · ") || "none yet"}</span>
        {open.status !== "pending" && <Button kind="secondary" onClick={() => again(open.id)}>Send again</Button>}
        <Button kind="plain" onClick={() => setOpen(null)}>Close</Button></div>}
      <div className="cc-list-scroll">
        <table className="cc-list-table" aria-label="Deliveries list">
          <thead><tr><th scope="col">Status</th><th scope="col">Event</th><th scope="col">Happened</th><th scope="col" className="cc-num">Attempts</th>
            <th scope="col">Last answer</th><th scope="col"><span className="st-sr">Actions</span></th></tr></thead>
          <tbody>
            {(page?.deliveries ?? []).map((d) => { const [label, pill] = STATUS_PILL[d.status] ?? [d.status, "pending"]; return (
              <tr key={d.id} onClick={rowClick(() => show(d.id))}>
                <td><span className={"cc-pill is-" + pill}><span className="cc-pill-dot" />{label}</span></td>
                <td>{typeLabel(d.event_type)} <span className="cc-none ui-mono" title="Event id">{d.event_id}</span></td>
                <td>{when(d.created)}</td>
                <td className="cc-num">{d.attempts}</td>
                <td className="cc-clip" title={d.last_error ?? undefined}>{d.last_status ? (d.last_status === "error" ? "No answer" : "HTTP " + d.last_status) : "–"}{d.last_error ? " · " + d.last_error : ""}</td>
                <td>{d.status !== "pending" && <Button kind="plain" onClick={() => again(d.id)}>Send again</Button>}</td>
              </tr>); })}
            {page && !page.deliveries.length && <tr className="is-static"><td colSpan={6} className="cc-none">No deliveries{status ? " with this status" : " yet"}.</td></tr>}
            {!page && !error && <tr className="is-static"><td colSpan={6} className="cc-none" role="status">Loading…</td></tr>}
          </tbody>
        </table>
      </div>
      <div className="cc-list-pager">
        <span>{total ? (offset + 1) + "–" + Math.min(offset + PAGE, total) + " of " + total : "0"}{page?.keep_days ? " · delivered and failed ones are kept " + page.keep_days + " days" : ""}</span>
        <Button kind="plain" disabled={offset === 0} onClick={() => setOffset(Math.max(0, offset - PAGE))}>Previous</Button>
        <Button kind="plain" disabled={offset + PAGE >= total} onClick={() => setOffset(offset + PAGE)}>Next</Button>
      </div>
    </Dialog>
  );
}
