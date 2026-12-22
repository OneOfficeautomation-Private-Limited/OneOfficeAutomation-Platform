import { useEffect, useState, type ReactNode } from "react";
import { Select } from "./Field";
import { groupRows, type GroupChoice } from "./groupRows";

/**
 * Group by in a list's toolbar, and the table's rows under a header row per group (Phase 3.1): the value and its count,
 * with a button that folds the group. On a list the server pages, only the page shown is grouped, and the header says
 * so ("on this page", decision P2).
 */
export function GroupBy<T>({ choices, value, onChange }: { choices: readonly GroupChoice<T>[]; value: string; onChange: (key: string) => void }) {
  return (
    <span className={"cc-chip cc-groupby" + (value ? " is-on" : "")}>
      <Select aria-label="Group by" value={value} onChange={(e) => onChange(e.target.value)}
        options={[{ value: "", label: "Group by: None" }, ...choices.map((c) => ({ value: c.key, label: "Group by: " + c.label }))]} />
    </span>
  );
}

/** The folded groups of a list, kept while the page is open; all open again when the grouping changes. */
export function useFolded(by: string): [Set<string>, (key: string) => void] {
  const [folded, setFolded] = useState<{ by: string; keys: Set<string> }>({ by, keys: new Set() });
  useEffect(() => { if (folded.by !== by) setFolded({ by, keys: new Set() }); }, [by, folded.by]);
  const keys = folded.by === by ? folded.keys : new Set<string>();
  const toggle = (key: string) => setFolded((f) => {
    const next = new Set(f.by === by ? f.keys : []);
    if (next.has(key)) next.delete(key); else next.add(key);
    return { by, keys: next };
  });
  return [keys, toggle];
}

/**
 * The rows of a table body: as they are, or under a header row per group when a choice is given. Folded groups show
 * their header only. span is the table's number of columns.
 */
export function groupedRows<T>({ rows, choice, folded, onFold, span, row, onPage = false }: {
  rows: readonly T[]; choice: GroupChoice<T> | null; folded: Set<string>; onFold: (key: string) => void; span: number;
  row: (r: T) => ReactNode; onPage?: boolean;
}): ReactNode[] {
  if (!choice) return rows.map(row);
  const out: ReactNode[] = [];
  for (const g of groupRows(rows, choice.value)) {
    const open = !folded.has(g.key);
    out.push(<tr key={"group:" + g.key} className="cc-group-row is-static">
      <td colSpan={span}>
        <button type="button" className="cc-group-btn" aria-expanded={open} onClick={() => onFold(g.key)}
          aria-label={choice.label + ": " + g.value + ", " + g.rows.length + (onPage ? " on this page" : "") + (open ? ". Fold" : ". Unfold")}>
          <span className="cc-group-chev" aria-hidden="true">{open ? "▾" : "▸"}</span>
          <span className="cc-group-name">{choice.label}:</span> <strong>{g.value}</strong>
          <span className="cc-group-n">{g.rows.length}{onPage ? " on this page" : ""}</span>
        </button>
      </td>
    </tr>);
    if (open) for (const r of g.rows) out.push(row(r));
  }
  return out;
}
