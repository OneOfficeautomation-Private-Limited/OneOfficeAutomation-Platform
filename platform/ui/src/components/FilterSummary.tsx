import { choicesOf } from "./ChoiceFilter";
import { RANGE_NAMES, rangeLabel, type DateRangeValue } from "./rangeRules";
import type { ListState } from "./useListState";

/** A period in a chip: its name ("Last 24 hours"), or the dates when chosen. */
export const periodChip = (v: DateRangeValue) => v.key === "custom" ? rangeLabel(v) : RANGE_NAMES[v.key];

/**
 * One summary line above every list (Phase 3.1): "Showing 25 of 340 runs · Status: Failed × · Period: Last 24 hours ×
 * · Clear all". × takes one filter off; Clear all resets the list. The quick filters set in column headers (TableTools)
 * are drawn in the same line, so everything that narrows the list is in one place; they stay in memory (P1).
 * The line shows only while something narrows the list.
 */
export type FilterChip = { key: string; label: string; onRemove: () => void };

/** How a filter reads in the line: its name, and its value(s) in words (choice labels when options are given). */
export type ChipDef = { key: string; label: string; options?: readonly { value: string; label: string }[]; text?: (value: string) => string;
  /** Other keys taken off with it (a period's own dates). */
  also?: readonly string[] };

/** The chips of the filters that are set (not at their default), from a list's state. */
export function chipsOf(list: ListState, defs: readonly ChipDef[]): FilterChip[] {
  return defs.filter((d) => list.values[d.key] && !list.isDefault(d.key)).map((d) => {
    const v = list.values[d.key];
    const words = d.text ? d.text(v) : choicesOf(v).map((x) => d.options?.find((o) => o.value === x)?.label ?? x).join(", ");
    return { key: d.key, label: d.label + ": " + words, onRemove: () => list.set(Object.fromEntries([d.key, ...(d.also ?? [])].map((k) => [k, ""]))) };
  });
}

export function FilterSummary({ table, shown, total, noun, chips, onClear }: {
  /** The table's aria-label: its column filters are drawn in this line. */
  table: string;
  /** Rows the filters find, and rows in all when the list knows (lists the server pages give only what it finds). */
  shown?: number | null;
  total?: number | null;
  /** What the rows are: ["run", "runs"]. */
  noun?: readonly [string, string];
  chips: FilterChip[];
  onClear: () => void;
}) {
  const any = chips.length > 0;
  const count = shown == null ? null : "Showing " + shown + (total != null && total !== shown ? " of " + total : "") + (noun ? " " + noun[(total ?? shown) === 1 ? 0 : 1] : "");
  return (
    <div className={"cc-fsum" + (any ? "" : " is-empty")} data-for={table} role="group" aria-label="Filters in use">
      {any && count && <span className="cc-fsum-count">{count}</span>}
      {chips.map((c) => <span key={c.key} className="cc-fsum-chip">{c.label}
        <button type="button" className="cc-fsum-x" aria-label={"Remove " + c.label} title={"Remove " + c.label} onClick={c.onRemove}>×</button></span>)}
      <span className="cc-fsum-cols" />
      {any && <button type="button" className="cc-link cc-fsum-clear" onClick={onClear}>Clear all</button>}
    </div>
  );
}
