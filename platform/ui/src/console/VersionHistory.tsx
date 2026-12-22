import { useEffect, useState } from "react";
import type { ItemVersion } from "../api/cr";
import { Button } from "../components";
import { when } from "./ListParts";

/**
 * Manage review SD5: an item's earlier versions (shared value, app connection, data record), newest first, each with
 * who changed it and when; Restore puts that version back (it is kept as a new version, so it can be undone too).
 */
const ACTION: Record<string, string> = { earlier: "Before versions were kept", create: "Created", update: "Changed", delete: "Deleted", restore: "Restored" };
const message = (e: unknown) => e instanceof Error ? e.message : String(e);

export function VersionHistory({ load, restore, show, onRestored }: {
  load: () => Promise<ItemVersion[]>;
  restore: (v: ItemVersion) => Promise<unknown>;
  /** The value as one line. */
  show: (value: unknown) => string;
  onRestored: (v: ItemVersion) => void;
}) {
  const [list, setList] = useState<ItemVersion[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => { load().then(setList, (e) => setError(message(e))); }, []);   // eslint-disable-line react-hooks/exhaustive-deps
  return <section className="cc-history" aria-label="Earlier versions">
    <h3 className="cc-log-title">Earlier versions</h3>
    {error && <p className="st-alert" role="alert">{error}</p>}
    {!list && !error && <p className="cc-none" role="status">Loading…</p>}
    {list && !list.length && <p className="cc-none">No earlier versions yet: they are kept from the next change on (the last 50).</p>}
    {list && list.length > 0 && <table className="cc-list-table" aria-label="Versions list">
      <thead><tr><th scope="col">When</th><th scope="col">What</th><th scope="col">Value</th><th scope="col"><span className="st-sr">Restore</span></th></tr></thead>
      <tbody>{list.map((v, i) => <tr key={v.id} className="is-static">
        <td>{when(v.changed)}{v.changed_by ? " by " + v.changed_by : ""}</td>
        <td>{ACTION[v.action] ?? v.action}{i === 0 && v.action !== "delete" ? " (now)" : ""}</td>
        <td className="ui-mono cc-clip" title={show(v.value)}>{show(v.value)}</td>
        <td>{(i > 0 || v.action === "delete") && <Button kind="plain" onClick={() => restore(v).then(() => onRestored(v), (e) => setError(message(e)))}>Restore</Button>}</td>
      </tr>)}</tbody>
    </table>}
  </section>;
}

/** " and 2 in folders you cannot see", or nothing when there are none. */
export const hiddenAgents = (n: number | undefined, after: boolean) => n ? (after ? " and " : "") + n + " in folders you cannot see" : "";

/** Manage review SD4/CN6/CN8: the agents that use a thing, shown in its delete prompt. */
export function UsedByLine({ load, noun }: { load: () => Promise<{ agents: string[]; hidden?: number }>; noun: string }) {
  const [agents, setAgents] = useState<string[] | null>(null);
  const [hidden, setHidden] = useState(0);   // agents of folders the person may not see: counted, not named
  useEffect(() => { load().then((u) => { setHidden(u.hidden ?? 0); setAgents(u.agents); }, () => setAgents([])); }, []);   // eslint-disable-line react-hooks/exhaustive-deps
  if (agents === null) return <span className="cc-none"> Looking for agents that use it…</span>;
  if (!agents.length && !hidden) return <span> No agent uses this {noun}.</span>;
  return <span> Used by {agents.length + hidden} agent{agents.length + hidden === 1 ? "" : "s"}: <span className="ui-mono">{agents.slice(0, 8).join(", ")}{agents.length > 8 ? " …" : ""}</span>{hiddenAgents(hidden, agents.length > 0)}. Change them first: the delete is refused while they use it.</span>;
}
