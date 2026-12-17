import type { EngineCall, ValueEvent, ValueHistory } from "../api";

/**
 * A document's value history on the review screen (board "DDI · Value history A", DocFlow 4.1): under each field its
 * own steps (read, read again, filled by a lookup, corrected, approved), and a view with every value of the document and
 * the engines that read it.
 */

/** When, as people read it: "1 Dec, 10:40"; unknown for a history worked out from an older reading. */
export function when(iso: string | null): string {
  if (!iso) return "Before the history was kept";
  const d = new Date(iso);
  if (isNaN(d.getTime())) return "";
  return d.toLocaleString([], { day: "numeric", month: "short", hour: "2-digit", minute: "2-digit" });
}

const pctOf = (c: number | null | undefined) => (c === null || c === undefined ? "" : `${Math.round(c * 100)}%`);

/** What happened to a value, in a few words; withBy: name the person (not where a By column says it). */
export function headline(e: ValueEvent, withBy = true): string {
  const v = e.value || "nothing";
  const by = withBy && e.by ? " by " + e.by : "";
  switch (e.event) {
    case "read": return `Read ${v}`;
    case "re-read": return `Read again: ${v}`;
    case "filled": return `Filled in as ${v}`;
    case "corrected": return `Corrected to ${v}${by}`;
    case "approved": return `Approved${by}`;
    case "rejected": return `Rejected${by}`;
    case "note": return withBy && e.by ? `Note from ${e.by}` : "Note";
    default: return e.event;
  }
}
/** Confidence says how sure a reading was; a person's decision has none. */
const READINGS = new Set(["read", "re-read", "filled"]);

/** The line under the headline: who read it and how sure, where, and a note. */
export function details(e: ValueEvent, asText = false): string {
  const parts: string[] = [];
  if (e.event === "read" || e.event === "re-read" || e.event === "filled") {
    if (e.by) parts.push(e.by);
    if (e.confidence !== null && e.confidence !== undefined) parts.push(pctOf(e.confidence));
    if (e.page) parts.push(`page ${e.page}`);
    if (e.grounded === true) parts.push(asText ? "the words are in the file" : "the words are on the page");
    if (e.grounded === false && !/not found|page image/.test(e.note ?? "")) parts.push(asText ? "not found in the file" : "not found on the page");
  }
  if (e.event === "approved" && e.value) parts.push(e.value);
  if (e.note && e.event !== "note") parts.push(e.note);
  return parts.join(" · ");
}

const DOT: Record<string, string> = { corrected: "is-fix", approved: "is-ok", rejected: "is-bad", filled: "is-fill" };

/** The History link of a field: opens its steps under it. */
export function HistoryLink({ label, open, onToggle, short = false }: { label: string; open: boolean; onToggle: () => void; short?: boolean }) {
  return <button type="button" className="df-linklike" aria-expanded={open} aria-label={(open ? "Hide the history of " : "Show the history of ") + label}
    onClick={onToggle}>{open ? "Hide history" : short ? "History" : "Show history"}</button>;
}

/** One field's steps, oldest first. */
export function FieldHistory({ label, events, asText = false }: { label: string; events: ValueEvent[]; asText?: boolean }) {
  if (!events.length) return <div className="df-small df-hist" aria-label={"History of " + label}>No steps were kept for {label}.</div>;
  return (
    <ol className="df-hist" aria-label={"History of " + label}>
      {events.map((e, i) => (
        <li key={i} className="df-hist-ev">
          <span className="df-hist-at">{when(e.at)}</span>
          <span className={`df-hist-dot ${DOT[e.event] ?? ""}`} aria-hidden="true" />
          <div>
            <div className="df-hist-what">{headline(e)}</div>
            {e.event === "corrected" && e.previous !== undefined && <div className="df-small">was <s>{e.previous || "nothing"}</s></div>}
            {details(e, asText) && <div className="df-small">{details(e, asText)}</div>}
          </div>
        </li>
      ))}
    </ol>
  );
}

/** "Read by Tesseract (2 pages) and qwen3:8b on this server (1 page, no cost)": the engines that read the document. */
export function enginesLine(calls: EngineCall[]): string {
  const by = new Map<string, { pages: number; credits: number; local: boolean }>();
  for (const c of calls) {
    const name = c.model ? c.model : c.engine;
    const cur = by.get(name) ?? { pages: 0, credits: 0, local: c.local };
    cur.pages = Math.max(cur.pages, c.pages ?? 0);
    cur.credits += c.credits ?? 0;
    by.set(name, cur);
  }
  if (!by.size) return "";
  const parts = [...by].map(([name, s]) => {
    const where = s.local ? " on this server" : " in the cloud";
    const cost = s.credits ? `${+s.credits.toFixed(2)} credits` : "no cost";
    return `${name}${where} (${s.pages} page${s.pages === 1 ? "" : "s"}, ${cost})`;
  });
  return "Read by " + (parts.length < 2 ? parts[0] : parts.slice(0, -1).join(", ") + " and " + parts[parts.length - 1]);
}

/** Every value of the document, oldest first, and the engines that read it (the History of every value view). */
export function DocumentHistory({ history, labels }: { history: ValueHistory; labels: Record<string, string> }) {
  const label = (f: string | null) => (f === null ? "Whole document" : labels[f] ?? f);
  return (
    <>
      {history.derived && <div className="df-panel-note" role="note">This document was read before its history was kept: what it was read
        as and what the reviewer did are worked out from it, without times.</div>}
      <div className="df-small" style={{ fontWeight: 700 }}>EVERY VALUE, OLDEST FIRST</div>
      {history.values.length ? (
        <div style={{ overflowX: "auto" }}>
          <table className="df-table" aria-label="Every value">
            <thead><tr><th scope="col">When</th><th scope="col">Field</th><th scope="col">What happened</th><th scope="col">By</th><th scope="col" className="df-right">Confidence</th></tr></thead>
            <tbody>
              {history.values.map((e, i) => (
                <tr key={i}>
                  <td style={{ whiteSpace: "nowrap" }}>{when(e.at)}</td>
                  <td>{label(e.field)}</td>
                  <td>{headline(e, false)}{e.event === "corrected" && e.previous !== undefined && <> <span className="df-small">(was <s>{e.previous || "nothing"}</s>)</span></>}
                    {e.event === "note" && e.note && <div className="df-small">{e.note}</div>}</td>
                  <td>{e.by}</td>
                  <td className="df-right df-num">{READINGS.has(e.event) ? pctOf(e.confidence) : ""}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ) : <span className="df-small">No values were kept for this document.</span>}
      <div className="df-small" style={{ fontWeight: 700, marginTop: 4 }}>ENGINES THAT READ IT</div>
      {history.calls.length ? (
        <div style={{ overflowX: "auto" }}>
          <table className="df-table" aria-label="Engines that read it">
            <thead><tr><th scope="col">When</th><th scope="col">Step</th><th scope="col">Engine</th><th scope="col">Model</th><th scope="col" className="df-right">Pages</th><th scope="col">Runs</th><th scope="col" className="df-right">Cost</th></tr></thead>
            <tbody>
              {history.calls.map((c, i) => (
                <tr key={i}>
                  <td style={{ whiteSpace: "nowrap" }}>{when(c.at)}</td><td>{c.step}</td><td>{c.engine}</td><td>{c.model ?? "—"}</td>
                  <td className="df-right df-num">{c.pages ?? "—"}</td><td>{c.local ? "On this server" : "In the cloud"}</td>
                  <td className="df-right df-num">{c.credits ? `${+c.credits.toFixed(2)} credits` : "0 credits"}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ) : <span className="df-small">No engine calls were recorded.</span>}
    </>
  );
}
