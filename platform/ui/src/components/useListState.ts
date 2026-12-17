import { useCallback, useEffect, useRef, useState } from "react";

/**
 * One list standard (Phase 3.1): a list's filters, tab, grouping and page number live in the address, for example
 * #/activity?tab=completed&status=failed&period=24h&group=agent&page=2, so Back, reload, bookmarks and shared links keep
 * them (decision P1). The hook reads them from the address when the page opens and writes each change back in place
 * (history.replaceState: no new history entry per change). Text boxes are written 300 ms after typing stops.
 *
 * Keys the list does not own (an open run, queue or runner: run, queue, runner, ...) are kept as they are. A key with
 * several values (a filter with several ticks) is written once per value: status=failed&status=stopped.
 */

/** The page an address names: "#/activity?run=r1" is "activity" ("" for none). */
export const pageOfHash = (hash: string) => hash.replace(/^#\/?/, "").split("?")[0].split("/")[0];
/** The query part of the address (after ?). */
export const addressQuery = () => new URLSearchParams(location.hash.split("?")[1] ?? "");

/** The address part of a list link, from its keys (empty values left out): status=failed&period=24h (Phase 3.6). */
export const listQuery = (keys: Record<string, string | undefined>) =>
  new URLSearchParams(Object.entries(keys).filter((e): e is [string, string] => !!e[1])).toString();
/** A link that opens a list already filtered: listHref("activity", { tab: "completed", status: "failed" }) (Phase 3.6). */
export const listHref = (page: string, keys: Record<string, string | undefined> = {}) => {
  const q = listQuery(keys);
  return "#/" + page + (q ? "?" + q : "");
};
/** True while the address is on this page (or names no page, as when a page is shown on its own). */
const onPage = (page: string) => { const id = pageOfHash(location.hash); return id === page || id === ""; };
const pathFor = (page: string) => { const p = location.hash.split("?")[0]; return p.startsWith("#/") ? p : "#/" + page; };
const put = (path: string, q: URLSearchParams) => {
  const qs = q.toString(), next = path + (qs ? "?" + qs : "");
  if (next !== location.hash) history.replaceState(history.state, "", next);
};

/** Changes some keys of the address in place, keeping the others; null or "" removes a key. Only while on the page. */
export function setAddressKeys(page: string, patch: Record<string, string | null | undefined>) {
  if (!onPage(page)) return;
  const q = addressQuery();
  for (const [k, v] of Object.entries(patch)) { if (v) q.set(k, v); else q.delete(k); }
  put(pathFor(page), q);
}

/** Writes the list's keys (in their order, leaving out defaults), then every other key as it was. */
function writeList(page: string, keys: readonly string[], values: Record<string, string>, defaults: Partial<Record<string, string>>) {
  if (!onPage(page)) return;
  const old = addressQuery(), out = new URLSearchParams();
  for (const k of keys) {
    const v = values[k] ?? "";
    if (v && v !== (defaults[k] ?? "")) for (const part of v.split("\n")) if (part) out.append(k, part);
  }
  old.forEach((v, k) => { if (!keys.includes(k)) out.append(k, v); });
  put(pathFor(page), out);
}

export type ListOptions = {
  /** The page in the address (#/<page>); the list writes only while the address is on it. */
  page: string;
  /** The keys the list keeps, in the order they are written: filters, then tab, group and page as the list has them. */
  keys: readonly string[];
  /** A key's value when none is chosen; not written to the address. "" when not given. */
  defaults?: Partial<Record<string, string>>;
  /** Values to start with when the address names none, such as a tab remembered in this browser. */
  initial?: Partial<Record<string, string>>;
  /** Text boxes: written to the address 300 ms after typing stops. */
  text?: readonly string[];
  /** False while the list does not own the address (another view of the page does): kept in memory only. */
  active?: boolean;
};

export type ListState = {
  /** Every key's value, its default when none is chosen ("" when it has none). Several values are kept one per line. */
  values: Record<string, string>;
  /** Changes some keys ("" or null: back to the default). Any change but the page or the grouping goes back to the first page. */
  set: (patch: Record<string, string | null | undefined>) => void;
  /** Every key back to its default, except those kept (such as the tab). */
  reset: (keep?: readonly string[]) => void;
  /** True when a key has its default value. */
  isDefault: (key: string) => boolean;
  /** The page number, from 1. */
  page: number;
  setPage: (n: number) => void;
};

export const TEXT_WAIT_MS = 300;

export function useListState(options: ListOptions): ListState {
  const opts = useRef(options);
  opts.current = options;
  const read = (fromAddress: boolean) => {
    const { keys, defaults = {}, initial = {} } = opts.current;
    const q = fromAddress ? addressQuery() : new URLSearchParams();
    return Object.fromEntries(keys.map((k) => [k, q.getAll(k).filter(Boolean).join("\n") || initial[k] || defaults[k] || ""]));
  };
  const [values, setValues] = useState<Record<string, string>>(() => read(options.active !== false && onPage(options.page)));
  const latest = useRef(values);
  const timer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  const write = () => { const o = opts.current; if (o.active !== false) writeList(o.page, o.keys, latest.current, o.defaults ?? {}); };

  const apply = useCallback((next: Record<string, string>, wait: boolean) => {
    latest.current = next;
    setValues(next);
    clearTimeout(timer.current);
    timer.current = undefined;
    if (opts.current.active === false) return;
    if (wait) timer.current = setTimeout(() => { timer.current = undefined; write(); }, TEXT_WAIT_MS);
    else write();
  }, []);   // eslint-disable-line react-hooks/exhaustive-deps

  const set = useCallback((patch: Record<string, string | null | undefined>) => {
    const { keys, defaults = {}, text = [] } = opts.current;
    const cur = latest.current, next = { ...cur }, changed: string[] = [];
    for (const [k, v] of Object.entries(patch)) {
      if (!keys.includes(k)) continue;
      const nv = v || defaults[k] || "";
      if (nv !== cur[k]) { next[k] = nv; changed.push(k); }
    }
    if (!changed.length) return;
    // a new filter or tab starts at the first page; grouping keeps the page shown
    if (!("page" in patch) && keys.includes("page") && changed.some((k) => k !== "group")) next.page = defaults.page || "";
    apply(next, changed.every((k) => text.includes(k)));
  }, [apply]);

  const reset = useCallback((keep: readonly string[] = []) => {
    const { keys, defaults = {} } = opts.current;
    const cur = latest.current;
    const next = Object.fromEntries(keys.map((k) => [k, keep.includes(k) ? cur[k] : defaults[k] || ""]));
    if (keys.some((k) => next[k] !== cur[k])) apply(next, false);
  }, [apply]);

  // the address shows the list as it opens (a remembered tab, say), and again when the list takes the address back
  useEffect(() => { write(); }, [options.active]);   // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => () => clearTimeout(timer.current), []);
  // an address typed or pasted for this page while it is open
  useEffect(() => {
    const on = () => {
      const o = opts.current;
      if (o.active === false || pageOfHash(location.hash) !== o.page) return;
      const next = read(true);
      if (o.keys.some((k) => next[k] !== latest.current[k])) { clearTimeout(timer.current); latest.current = next; setValues(next); }
    };
    addEventListener("hashchange", on);
    return () => removeEventListener("hashchange", on);
  }, []);   // eslint-disable-line react-hooks/exhaustive-deps

  const isDefault = (k: string) => (values[k] ?? "") === (opts.current.defaults?.[k] ?? "");
  const page = Math.max(1, Math.floor(Number(values.page) || 1));
  const setPage = useCallback((n: number) => set({ page: n > 1 ? String(n) : "" }), [set]);
  return { values, set, reset, isDefault, page, setPage };
}
