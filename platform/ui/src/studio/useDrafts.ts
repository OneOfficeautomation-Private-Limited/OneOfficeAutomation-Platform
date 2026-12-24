import { useCallback, useEffect, useRef, useState } from "react";
import type { DraftInfo, Flow, StudioApi } from "../api/client";

/** An open item as the drafts see it: its content now, and whether that differs from what is saved. */
export type DraftTab = { path: string; content: Flow | string; dirty: boolean };

/**
 * Keeps a draft of every open item with unsaved changes (upgrade review, 23 Dec 2026, item 2). A draft is written a few
 * seconds after a change (One CommandCenter's setting), at once when the window is hidden or Studio is left, and goes
 * when the item is saved, closed without saving, or back to what was saved. A draft from before is offered, and is never
 * written over: when the person edits on without choosing, it moves to the earlier saves first.
 */
export function useDrafts(api: StudioApi, tabs: DraftTab[], { connected, baseOf, onFail, onSetAside }:
  { connected: boolean; /** the hash of the file an item was read from, so a draft knows when the file changed after that */ baseOf?: (path: string) => string | undefined; onFail: (e: unknown) => void; onSetAside: (d: DraftInfo) => void }) {
  const [seconds, setSeconds] = useState(0);
  const [offers, setOffers] = useState<Record<string, DraftInfo>>({});
  const latest = useRef(tabs); latest.current = tabs;
  const call = useRef({ baseOf, onFail, onSetAside }); call.current = { baseOf, onFail, onSetAside };
  const offered = useRef(offers); offered.current = offers;
  const every = useRef(seconds); every.current = seconds;
  const kept = useRef(new Map<string, Flow | string>());      // the content of each draft written here
  const settled = useRef(new Map<string, Flow | string>());   // content just saved, before the page shows it as saved
  const timers = useRef(new Map<string, ReturnType<typeof setTimeout>>());
  const queue = useRef(new Map<string, Promise<void>>());     // one request at a time for each item, in order
  const failed = useRef(false);

  const then = useCallback((path: string, work: () => Promise<unknown>) => {
    const p = (queue.current.get(path) ?? Promise.resolve()).then(work).then(() => {}, (e) => {
      kept.current.delete(path);
      if (!failed.current) { failed.current = true; call.current.onFail(e); }   // said once, not every few seconds
    });
    queue.current.set(path, p);
    return p;
  }, []);
  const stop = (path: string) => { clearTimeout(timers.current.get(path)); timers.current.delete(path); };
  const write = useCallback((path: string) => {
    stop(path);
    const t = latest.current.find((x) => x.path === path);
    if (!t?.dirty || !every.current || kept.current.get(path) === t.content || settled.current.get(path) === t.content) return;
    kept.current.set(path, t.content);
    then(path, () => api.saveDraft(path, t.content, call.current.baseOf?.(path)).then(() => { failed.current = false; }));
  }, [api, then]);
  const forget = useCallback((path: string) => {
    stop(path);
    if (kept.current.delete(path)) then(path, () => api.discardDraft(path));
  }, [api, then]);
  const clearOffer = (path: string) => {
    offered.current = Object.fromEntries(Object.entries(offered.current).filter(([p]) => p !== path));
    setOffers(offered.current);
  };

  useEffect(() => {
    let live = true;
    api.drafts().then((r) => {
      if (!live) return;
      setSeconds(r.seconds ?? 0);
      setOffers(Object.fromEntries((r.drafts ?? []).filter((d) => !kept.current.has(d.path)).map((d) => [d.path, d])));
    }, () => { /* an older server keeps no drafts */ });
    return () => { live = false; };
  }, [api, connected]);

  const seen = useRef(new Set<string>());
  useEffect(() => {
    for (const t of tabs) {
      if (!t.dirty) { settled.current.delete(t.path); forget(t.path); continue; }
      const old = offered.current[t.path];
      if (old) { clearOffer(t.path); then(t.path, () => api.setDraftAside(t.path)); call.current.onSetAside(old); }
      if (seconds && !timers.current.has(t.path) && kept.current.get(t.path) !== t.content && settled.current.get(t.path) !== t.content)
        timers.current.set(t.path, setTimeout(() => write(t.path), seconds * 1000));
    }
    const now = new Set(tabs.map((t) => t.path));
    seen.current.forEach((p) => { if (!now.has(p)) { settled.current.delete(p); forget(p); } });   // closed, or it has another path now
    seen.current = now;
  }, [tabs, seconds, offers]);   // eslint-disable-line react-hooks/exhaustive-deps

  /** Writes what is not written yet, now; resolves when it is on the disk. */
  const flush = useCallback(() => {
    latest.current.forEach((t) => write(t.path));
    return Promise.all(queue.current.values());
  }, [write]);
  useEffect(() => {
    const hidden = () => { if (document.visibilityState === "hidden") void flush(); };
    const leaving = () => { void flush(); };   // sent while the browser asks its own question about leaving the page
    document.addEventListener("visibilitychange", hidden);
    addEventListener("beforeunload", leaving);
    return () => { document.removeEventListener("visibilitychange", hidden); removeEventListener("beforeunload", leaving); void flush(); };
  }, [flush]);

  return {
    seconds, offers, flush,
    /** The item was saved with this content: its draft goes. */
    saved: (path: string, content: Flow | string) => { settled.current.set(path, content); forget(path); },
    /** Keeps content the person gave up for another version under Earlier saves; false when drafts are off. */
    setAside: async (path: string, content: Flow | string) => {
      if (!every.current) return false;
      stop(path); kept.current.delete(path); settled.current.set(path, content);
      let ok = true;
      await then(path, () => api.saveDraft(path, content).then(() => api.setDraftAside(path)).catch((e) => { ok = false; throw e; }));
      return ok;
    },
    /** Reads the offered draft; the page puts it in the editor, and the draft on the disk stays until it is saved. */
    restore: async (path: string) => {
      const d = await api.draft(path);
      kept.current.set(path, d.content);
      clearOffer(path);
      return d.content;
    },
    discard: async (path: string) => { await api.discardDraft(path); clearOffer(path); },
    /** An item or folder was renamed or moved: the offers follow (the server moves the drafts). */
    moved: (map: (path: string) => string) => setOffers((o) => Object.fromEntries(Object.values(o).map((d) => { const p = map(d.path); return [p, { ...d, path: p }]; }))),
    /** Items or folders were deleted: their drafts are gone. */
    removed: (gone: (path: string) => boolean) => setOffers((o) => Object.fromEntries(Object.entries(o).filter(([p]) => !gone(p)))),
  };
}
