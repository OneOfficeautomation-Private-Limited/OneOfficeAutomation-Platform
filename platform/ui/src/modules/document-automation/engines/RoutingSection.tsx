import { Button, Field, Select } from "../../../components";
import { modelName, type ClaudeModels, type Engine, type Routing } from "../api";
import { HINTS } from "../help";
import { AdvancedToggle, Chip } from "../ui";
import { useState } from "react";

/** The retry thresholds offered, and the saved one when it is another (set in DocFlow), so the list shows what is saved. */
const RETRY = [0.9, 0.85, 0.8, 0.75, 0.7];
const retryOptions = (saved: number) => [
  ...[...new Set([...RETRY, ...(saved > 0 ? [saved] : [])])].sort((a, b) => b - a)
    .map((v) => ({ value: String(v), label: `${Math.round(v * 100)}% confidence${v === 0.85 ? " (recommended)" : ""}` })),
  { value: "0", label: "Never retry" },
];

/** How a page is routed (the strategy plan): free local engines first, paid cloud engines only for weak pages. */
export function RoutingSection({ routing, cloudEngines, engines = [], saved, onChange, onSave, claude }:
  { routing: Routing; cloudEngines: Engine[]; engines?: Engine[]; saved: boolean; onChange: (r: Routing) => void; onSave: () => void; claude?: ClaudeModels }) {
  const pct = Math.round(routing.retryBelow * 100);
  const [advanced, setAdvanced] = useState(false);
  const cloud = cloudEngines.find((e) => e.id === routing.cloudEngine);
  // each engine's real state from DocFlow; the built-in ones it does not list (PDF text, Rules) are always there
  const ready = (id: string) => (engines.find((e) => e.id === id)?.status ?? "ready") === "ready";
  const chip = (id: string, label: string) => ready(id) ? <Chip tone="ok">{label} · Ready</Chip> : <Chip tone="warn">{label} · Needs setting up</Chip>;
  const nameOf = (id: string) => engines.find((e) => e.id === id)?.name ?? ({ paddleocr: "PaddleOCR", tesseract: "Tesseract", "builtin-rules": "Rules" } as Record<string, string>)[id] ?? id;
  // DocFlow tries the retry engines in order (comma separated); the first is shown
  const firstRetry = routing.localRetry.split(",").map((x) => x.trim()).filter(Boolean)[0] ?? "";
  const retry = firstRetry ? nameOf(firstRetry) : "";
  const retryOn = !!firstRetry && ready(firstRetry);
  const ocr = routing.ocr || "tesseract", fields = routing.extraction || "builtin-rules";
  // engines that read pages on this server: any of them may re-read weak pages
  const localReaders = engines.filter((e) => e.runs === "server" && e.does === "Reads pages" && e.id !== "pdf-text");
  // DocFlow 4.2: read again what the rules left (absent with an older DocFlow); any engine that reads fields but the rules
  const again = routing.secondRead !== undefined;
  const secondRead = routing.secondRead ?? "";
  const againEngine = engines.find((e) => e.id === secondRead);
  const fieldReaders = engines.filter((e) => e.id !== "builtin-rules" && (e.can ? e.can.includes("extract_schema") : e.does === "Reads fields" || !!e.model));
  const steps = [
    { n: "1 · ALWAYS", title: "Text layer", text: "Digital PDFs: read directly, no OCR", chip: chip("pdf-text", "PDF text"), color: "#4b5565" },
    { n: "2 · LOCAL", title: "Read every page", text: "On this server, free", chip: chip(ocr, nameOf(ocr)), color: "#2f6fde" },
    { n: retryOn ? "3 · LOCAL" : "3 · SKIPPED", title: `Retry pages under ${pct}%`, text: routing.localRetry && !retryOn ? `${retry} is not installed on DocFlow's server, so weak pages are not retried` : "The better read wins",
      chip: firstRetry ? chip(firstRetry, retry) : <Chip tone="mute">Off</Chip>, color: "#2f6fde", off: !retryOn },
    { n: routing.cloudOptIn && routing.cloudEngine ? "4 · CLOUD" : "4 · CLOUD · SKIPPED", title: "Still weak: cloud OCR", text: "Costs per page",
      chip: !routing.cloudOptIn ? <Chip tone="mute">Off: cloud not allowed</Chip> : cloud
        ? <Chip tone={cloud.status === "ready" ? "ok" : "warn"}>{cloud.name.split(" ")[0]} · {cloud.status === "ready" ? "Ready" : "needs a key"}</Chip> : <Chip tone="mute">No engine chosen</Chip>,
      color: "#8b6ae8", off: !routing.cloudOptIn || !routing.cloudEngine },
    { n: fields === "builtin-rules" || fields === "llm-local" ? "5 · LOCAL" : "5 · FIELDS", title: "Read the fields",
      text: fields === "builtin-rules" ? "Rules from the document type" : "Unless a process chooses another engine", chip: chip(fields, nameOf(fields)), color: "#2f6fde" },
    // DocFlow 4.2 (board "DDI · Read again A"): the fields the rules left to a person, read again by an AI engine
    ...(again ? [{ n: secondRead ? `6 · ${againEngine?.runs === "cloud" ? "CLOUD AI" : "LOCAL AI"}` : "6 · SKIPPED", title: "Read again what is left",
      text: "Fields the rules left to a person, read again; taken only when found on the page",
      chip: secondRead ? chip(secondRead, nameOf(secondRead)) : <Chip tone="mute">Off</Chip>, color: "#08507c", off: !secondRead }] : []),
    { n: again ? "7 · ALWAYS" : "6 · ALWAYS", title: "Checks and review", text: "A field under its process's review level, or a failed check", chip: <a className="df-chip df-info" href="#/inbox">Inbox</a>, color: "#4b5565" },
  ];
  return (
    <section className="df-card df-pad" aria-label="How a page is routed" style={{ display: "flex", flexDirection: "column", gap: 14 }}>
      <div><h3 className="df-section-title">How a page is routed</h3>
        <p className="df-muted" style={{ margin: "2px 0 0" }}>Free local engines first. Paid cloud engines only for weak pages, and only when the client has opted in.</p></div>
      <ol className={`df-grid ${steps.length > 6 ? "df-g7" : "df-g6"}`} style={{ listStyle: "none", padding: 0, margin: 0 }}>
        {steps.map((s) => (
          <li key={s.n} className={`df-step${s.off ? " is-off" : ""}`} style={{ borderTopColor: s.color }}>
            <div className="df-step-n">{s.n}</div><b style={{ display: "block", margin: "2px 0" }}>{s.title}</b>
            <div className="df-small">{s.text}</div><div style={{ marginTop: 8 }}>{s.chip}</div>
          </li>
        ))}
      </ol>
      {claude && <p className="df-small" style={{ margin: 0 }} aria-label="Claude models">
        Processes that read fields with Claude: <b>{modelName(claude.model)}</b> reads them{claude.escalationModel
          ? <>; <b>{modelName(claude.escalationModel)}</b> re-reads a document that would otherwise go to review</> : "; no second model"}.
        {" "}Change the models in <a href="#/engines/catalog/onemind">Engines, AI reading</a>, Claude, Configure.</p>}
      <AdvancedToggle open={advanced} onToggle={() => setAdvanced(!advanced)} what={again ? "when pages and fields are read again, and by which engines" : "when weak pages are read again, and by which engines"} />
      {advanced && <div className="df-grid" style={{ gridTemplateColumns: `repeat(${again ? 4 : 3}, minmax(0, 1fr)) auto`, alignItems: "end", paddingTop: 14, borderTop: "1px solid var(--ui-divider)" }}>
        <Field label="Retry pages below" info={HINTS.retryBelow}>{(id) => <Select id={id} value={String(routing.retryBelow)} onChange={(e) => onChange({ ...routing, retryBelow: Number(e.target.value) })}
          options={retryOptions(routing.retryBelow)} />}</Field>
        <Field label="Local retry engine" info={HINTS.localRetry}>{(id) => <Select id={id} value={routing.localRetry} onChange={(e) => onChange({ ...routing, localRetry: e.target.value })}
          options={[...[...new Set([...localReaders.filter((e) => e.id !== ocr).map((e) => e.id), ...(routing.localRetry ? [routing.localRetry] : [])])]
            .map((v) => ({ value: v, label: v.split(",").map((x) => nameOf(x.trim())).join(", ") + (ready(v.split(",")[0].trim()) ? "" : " (not installed)") })), { value: "", label: "None" }]} />}</Field>
        <Field label="Cloud engine for pages still weak" info={HINTS.cloudEngine}>{(id) => <Select id={id} value={routing.cloudEngine} onChange={(e) => onChange({ ...routing, cloudEngine: e.target.value })}
          options={[{ value: "", label: "None" }, ...cloudEngines.map((e) => ({ value: e.id, label: e.name }))]} />}</Field>
        {again && <Field label="When the rules leave fields to a person, read again with" info={HINTS.secondRead}>{(id) => <Select id={id} value={secondRead}
          onChange={(e) => onChange({ ...routing, secondRead: e.target.value })}
          options={[{ value: "", label: "Off: send them to a person" }, ...[...new Set([...fieldReaders.map((e) => e.id), ...(secondRead ? [secondRead] : [])])]
            .map((v) => ({ value: v, label: nameOf(v) + (ready(v) ? "" : " (not set up)") }))]} />}</Field>}
        <Button kind="primary" onClick={onSave}>{saved ? "Saved" : "Save routing"}</Button>
      </div>}
    </section>
  );
}
