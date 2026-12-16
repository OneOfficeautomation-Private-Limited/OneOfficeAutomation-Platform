import { useEffect, useRef, type ReactNode } from "react";
import type { Evidence, TextView } from "../api";

/** Text with its [start, end) part marked; the whole text when the words were not found in it. */
export function marked(text: string, mark: [number, number] | null | undefined, on: boolean): ReactNode {
  if (!on) return text;
  const [a, b] = mark ?? [0, text.length];
  return <>{text.slice(0, a)}<mark>{text.slice(a, b)}</mark>{text.slice(b)}</>;
}

/**
 * A file without page images (Word, Excel, PowerPoint, HTML, e-mail, text files), as a document (1 Dec 2026, board
 * "DDI · Files without pages A"): numbered lines, headings, tables as tables, and the chosen value's words marked and
 * scrolled into view. Open the original gives the file as it came in.
 */
export function TextDoc({ view, name, chosen, fileUrl, trail }: { view: TextView; name: string; chosen: Evidence | null; fileUrl?: string; trail: string }) {
  const scroller = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const s = scroller.current;
    if (!s || !chosen) return;
    // element ids are letters, digits and dots (p1.l14, p1.t0.r5c3): safe inside a quoted attribute selector
    const find = (id: string) => /^[A-Za-z0-9._-]+$/.test(id) ? s.querySelector<HTMLElement>(`[data-id="${id}"]`) : null;
    const el = (chosen.cellId ? find(chosen.cellId) : null) ?? find(chosen.lineId);
    if (!el) return;
    const r = el.getBoundingClientRect(), v = s.getBoundingClientRect();
    s.scrollTo?.({ top: s.scrollTop + r.top - v.top - (v.height - r.height) / 2, behavior: "smooth" });
  }, [chosen]);
  return (
    <>
      <div className="df-review-tools">
        <span className="df-kind">{view.fileKind}</span>
        <span className="df-muted">read as a file: no page image, the text and tables as they are in it</span>
        <span className="df-grow" />
        {fileUrl && <a className="ui-btn ui-btn-secondary" href={fileUrl} target="_blank" rel="noreferrer">Open the original</a>}
        <span className="df-muted">{trail}</span>
      </div>
      <div className="df-page-view" ref={scroller}>
        <div className="df-text" role="document" aria-label={"Text of " + name}>
          {view.blocks.map((b) => b.kind === "line" ? (
            <div key={b.id} data-id={b.id} className={"df-text-line" + (chosen?.lineId === b.id ? " is-chosen" : "")}>
              <span className="df-text-no">{b.no}</span>
              <span className={"df-text-x" + (b.heading ? " is-heading" : "")} dir="auto">{marked(b.text, chosen?.mark, chosen?.lineId === b.id)}</span>
            </div>
          ) : (
            <div key={b.id} data-id={b.id} className={"df-text-line" + (chosen?.cellId && b.rows.some((r) => r.cells.some((c) => c.id === chosen.cellId)) ? " is-chosen" : "")}>
              <span className="df-text-no">{b.from === b.to ? b.from : `${b.from}–${b.to}`}</span>
              <div className="df-text-x">
                <table className="df-text-table" aria-label={"Table, lines " + b.from + " to " + b.to}>
                  <tbody>
                    {b.rows.map((r) => (
                      <tr key={r.id}>{r.cells.map((c) => c.header
                        ? <th key={c.id} data-id={c.id} scope="col" dir="auto">{marked(c.text, chosen?.cellMark, chosen?.cellId === c.id)}</th>
                        : <td key={c.id} data-id={c.id} dir="auto">{marked(c.text, chosen?.cellMark, chosen?.cellId === c.id)}</td>)}</tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>
          ))}
          {!view.blocks.length && <p className="df-muted" style={{ padding: 12, margin: 0 }}>Nothing was read from this file.</p>}
        </div>
      </div>
    </>
  );
}
