import { useEffect, useRef } from "react";
import type { StudioApi } from "../api/client";

/**
 * Which file each open item was read from (upgrade review, 23 Dec 2026, item 3). The hash goes along with a save, so
 * Studio's server refuses one over a file that another window, a coding assistant or a shared folder changed; and when
 * the person comes back to this window, open items whose file changed are told to the page.
 */
export function useFileChanges(api: StudioApi, { paths, onChanged }: {
  /** The open items to look at now: not one that is being saved, loaded or run. */
  paths: () => string[];
  onChanged: (path: string, hash: string) => Promise<void>;
}) {
  const bases = useRef(new Map<string, string>());
  const told = useRef(new Map<string, string>());
  const call = useRef({ paths, onChanged }); call.current = { paths, onChanged };
  useEffect(() => {
    let busy = false;
    const look = async () => {
      if (busy || document.visibilityState === "hidden") return;
      const before = new Map(call.current.paths().filter((p) => bases.current.has(p)).map((p) => [p, bases.current.get(p)!]));
      if (!before.size) return;
      busy = true;
      try {
        const now = await api.fileHashes([...before.keys()]);
        for (const [path, hash] of Object.entries(now)) {
          // saved or read again while the question was under way, or already told
          if (hash === before.get(path) || bases.current.get(path) !== before.get(path) || told.current.get(path) === hash || !call.current.paths().includes(path)) continue;
          told.current.set(path, hash);
          await call.current.onChanged(path, hash);
        }
      } catch { /* the server is away or older: the save still checks */ } finally { busy = false; }
    };
    addEventListener("focus", look);
    document.addEventListener("visibilitychange", look);
    return () => { removeEventListener("focus", look); document.removeEventListener("visibilitychange", look); };
  }, [api]);
  return {
    base: (path: string) => bases.current.get(path),
    /** The item was read or saved, and its file has this hash. */
    note: (path: string, hash: string | undefined) => { if (hash) bases.current.set(path, hash); else bases.current.delete(path); },
    moved: (map: (path: string) => string) => { bases.current = new Map([...bases.current].map(([p, h]) => [map(p), h])); },
  };
}
