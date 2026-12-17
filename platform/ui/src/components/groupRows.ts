/**
 * Group by for every list (Phase 3.1): the rows under a header per value, each with its count. Each list names its
 * choices as data (a key for the address, a label, and how to read a row's value), so another choice is one line.
 * Groups keep the list's own order (the group of the first row first); rows with no value come last, as "(none)".
 */
export type GroupChoice<T> = { key: string; label: string; value: (row: T) => string | null | undefined };
export type RowGroup<T> = { key: string; value: string; rows: T[] };
export const NO_VALUE = "(none)";

export function groupRows<T>(rows: readonly T[], value: (row: T) => string | null | undefined): RowGroup<T>[] {
  const groups = new Map<string, RowGroup<T>>();
  for (const r of rows) {
    const v = String(value(r) ?? "").trim() || NO_VALUE;
    let g = groups.get(v);
    if (!g) { g = { key: v, value: v, rows: [] }; groups.set(v, g); }
    g.rows.push(r);
  }
  const out = [...groups.values()];
  const none = out.findIndex((g) => g.key === NO_VALUE);
  if (none >= 0) out.push(...out.splice(none, 1));
  return out;
}

/** The choice a list's group key names, if any. */
export const groupChoice = <T,>(choices: readonly GroupChoice<T>[], key: string | null | undefined) => choices.find((c) => c.key === key) ?? null;
