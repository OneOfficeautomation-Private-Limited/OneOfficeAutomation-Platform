import type { ReactNode } from "react";
import { usePersistent } from "./usePersistent";

/**
 * One pager under every list (Phase 3.1): "1–50 of 340 · ‹ › · Rows per page 25 / 50 / 100". Rows per page is kept for
 * each list in this browser, as column widths are (decision P1); the page number is in the address (useListState).
 * Lists the server pages pass its total; a list whose server only says whether there is more (Alerts) passes more.
 */
export const ROWS_PER_PAGE = [25, 50, 100];

/** Rows per page of one list, remembered in this browser. */
export function useRowsPerPage(list: string, initial = 50): [number, (n: number) => void] {
  const [n, setN] = usePersistent<number>("rows." + list, initial);
  return [ROWS_PER_PAGE.includes(n) ? n : initial, setN];
}

/** The last page there is (at least 1). */
export const lastPage = (total: number, size: number) => Math.max(1, Math.ceil(total / Math.max(1, size)));
/** A page number that exists for this many rows. */
export const clampPage = (page: number, total: number, size: number) => Math.min(Math.max(1, page), lastPage(total, size));
/** The rows of one page of a list loaded whole. */
export const pageRows = <T,>(rows: T[], page: number, size: number) => rows.slice((clampPage(page, rows.length, size) - 1) * size, clampPage(page, rows.length, size) * size);

export function Pager({ total, page, size, onPage, onSize, more, shown, note }: {
  /** Rows in all; null when the server does not count them (then more and shown say what there is). */
  total: number | null;
  /** The page shown, from 1. */
  page: number;
  size: number;
  onPage: (n: number) => void;
  /** Without it there is no Rows per page choice. */
  onSize?: (n: number) => void;
  /** A next page exists (when total is null). */
  more?: boolean;
  /** Rows on this page (when total is null). */
  shown?: number;
  /** Words after the range, such as "refreshes every 15 seconds". */
  note?: ReactNode;
}) {
  const at = total == null ? Math.max(1, page) : clampPage(page, total, size);
  const first = (at - 1) * size + 1;
  const range = total == null ? (shown ? first + "–" + (first + shown - 1) : "0")
    : total ? first + "–" + Math.min(at * size, total) + " of " + total : "0 of 0";
  const hasNext = total == null ? !!more : at * size < total;
  return (
    <div className="cc-list-pager" role="group" aria-label="Pages">
      <span className="cc-pager-range">{range}</span>
      {note && <span className="cc-pager-note">{note}</span>}
      <span className="ov-fill" />
      <button type="button" className="cc-list-icon" aria-label="Previous page" title="Previous page" disabled={at <= 1} onClick={() => onPage(at - 1)}>‹</button>
      <button type="button" className="cc-list-icon" aria-label="Next page" title="Next page" disabled={!hasNext} onClick={() => onPage(at + 1)}>›</button>
      {onSize && <label className="cc-list-rows">Rows per page <select aria-label="Rows per page" value={size} onChange={(e) => { onSize(Number(e.target.value)); onPage(1); }}>
        {ROWS_PER_PAGE.map((n) => <option key={n} value={n}>{n}</option>)}</select></label>}
    </div>
  );
}
