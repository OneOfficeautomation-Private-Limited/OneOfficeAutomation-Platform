import { useEffect, useState } from "react";
import { errorText, type Flow, type RenameIoCaller, type RenameIoResult, type StudioApi } from "../api/client";
import { Button, Dialog } from "../components";
import { allSteps } from "./flowEdit";
import { agentRows } from "./toolkits";
import { renameIoKeys } from "./variables";

/**
 * The agents open in Studio's tabs (Phase 2.11): a caller open in a tab is changed there, with undo, and left unsaved,
 * instead of in its file, so nothing typed in it is lost.
 */
export type OpenTabsHost = {
  /** The open agents' paths with their flows as they are in the tabs. */
  agents: () => { path: string; flow: Flow }[];
  /** Changes an open agent in its tab (one undo step); false when it cannot be changed (a read-only clone). */
  update: (path: string, next: Flow) => boolean;
};

type Row = RenameIoCaller & { open?: boolean };
const WHERE: Record<string, string> = { inputs: "input", output_map: "output" };
const shortName = (p: string) => p.replace(/\.flow\.json$/, "");

/**
 * After an agent's input or output is renamed (Phase 2.11): the Run agent steps in other agents that give that input or
 * take that output by its old name, each with its line and old → new name; the ticked ones are changed. Agents only in
 * One CommandCenter's repository are listed and not changed. Nothing shows when no other agent uses the name.
 */
export function RenameCallers({ api, path, agentId, from, to, tabs, onDone, onClose }: {
  api: StudioApi; path: string; agentId: string; from: string; to: string; tabs?: OpenTabsHost;
  onDone: (text: string) => void; onClose: () => void;
}) {
  const [found, setFound] = useState<{ rows: Row[]; repo: RenameIoResult["repositoryOnly"]; hidden: number } | null>(null);
  const [ticked, setTicked] = useState<Set<string>>(new Set());
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    let live = true;
    const open = (tabs?.agents() ?? []).filter((t) => t.path !== path);
    // a caller open in a tab is read from the tab (unsaved changes too), the others from their files
    const fromTabs: Row[] = open.flatMap((t) => {
      const rows = agentRows(t.flow).rows;
      const steps: Row["steps"] = [];
      for (const s of allSteps(t.flow)) {
        if (s.action !== "core/run_bot" || s.args?.automation !== agentId) continue;
        const k = (["inputs", "output_map"] as const).filter((w) => { const m = s.args?.[w]; return !!m && typeof m === "object" && from in (m as object); })
          .map((w) => ({ where: w, from, to, clash: to in (s.args![w] as object) }));
        const line = rows.find((r) => r.kind === "step" && r.step.id === s.id);
        if (k.length) steps.push({ step: s.id, line: line?.kind === "step" ? line.n : 0, keys: k });
      }
      return steps.length ? [{ path: t.path, name: shortName(t.path), steps, open: true }] : [];
    });
    api.renameIo({ path, from, to }).then((r) => {
      if (!live) return;
      const openPaths = new Set(open.map((t) => t.path));
      const rows = [...r.callers.filter((c) => !openPaths.has(c.path)), ...fromTabs].sort((a, b) => a.path.localeCompare(b.path));
      if (!rows.length && !r.repositoryOnly.length && !r.hiddenCallers) { onClose(); return; }   // no other agent uses the name: nothing to ask
      setFound({ rows, repo: r.repositoryOnly, hidden: r.hiddenCallers ?? 0 });
      setTicked(new Set(rows.filter((c) => !c.readOnly).map((c) => c.path)));
    }, () => { if (live) onClose(); });   // a new agent not saved yet, or an older server: no callers to update
    return () => { live = false; };
  }, []);   // eslint-disable-line react-hooks/exhaustive-deps
  if (!found) return null;
  const change = async () => {
    setBusy(true); setError(null);
    try {
      const pick = found.rows.filter((c) => ticked.has(c.path));
      const files = pick.filter((c) => !c.open).map((c) => c.path);
      const done: string[] = [], notDone: string[] = [];
      if (files.length) {
        const r = await api.renameIo({ path, from, to, apply: true, only: files });
        done.push(...(r.changed ?? []).map((c) => shortName(c.path)));
        notDone.push(...(r.skipped ?? []).map((s) => shortName(s.path) + " (" + s.why + ")"));
      }
      for (const c of pick.filter((x) => x.open)) {
        const t = tabs?.agents().find((x) => x.path === c.path);
        const next = t ? renameIoKeys(t.flow, agentId, from, to) : null;
        if (next?.keys && tabs!.update(c.path, next.flow)) done.push(shortName(c.path) + " (open, not saved yet)");
        else notDone.push(shortName(c.path) + " (could not be changed in its tab)");
      }
      onDone((done.length ? "Updated $" + from + " to $" + to + " in " + done.join(", ") + "." : "No other agent was changed.")
        + (notDone.length ? " Not changed: " + notDone.join("; ") + "." : ""));
    } catch (e) { setError(errorText(e)); setBusy(false); }
  };
  const toggle = (p: string, on: boolean) => { const n = new Set(ticked); if (on) n.add(p); else n.delete(p); setTicked(n); };
  return (
    <Dialog open onClose={onClose} title={"Update the agents that use $" + from + "?"} width={640}
      footer={<><Button kind="secondary" onClick={onClose}>Leave them</Button><span className="st-bar-fill" />
        <Button kind="primary" disabled={busy || !ticked.size} onClick={change}>Change {ticked.size} agent{ticked.size === 1 ? "" : "s"}</Button></>}>
      <p className="st-muted">These agents run this one and give or take <span className="ui-mono">{from}</span> by name. Tick the ones to change
        to <span className="ui-mono">{to}</span>. An agent open in a tab is changed there and not saved.</p>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {found.rows.length > 0 && <table className="st-table" aria-label="Agents that use the old name">
        <thead><tr><th scope="col"><span className="st-sr">Change</span></th><th scope="col">Agent</th><th scope="col">Where</th></tr></thead>
        <tbody>{found.rows.map((c) => <tr key={c.path} className="is-static">
          <td><input type="checkbox" aria-label={"Change " + c.name} checked={ticked.has(c.path)} disabled={!!c.readOnly} onChange={(e) => toggle(c.path, e.target.checked)} /></td>
          <td>{c.name}{c.open && <span className="st-pill">open</span>}{c.readOnly && <div className="st-muted">{c.readOnly}</div>}</td>
          <td>{c.steps.map((s) => s.keys.map((k) => <div key={s.step + k.where}>Line {s.line}: {WHERE[k.where]} <span className="ui-mono">{k.from}</span> → <span className="ui-mono">{k.to}</span>
            {k.clash && <span className="st-error"> (already gives {k.to}: left as it is)</span>}</div>))}</td>
        </tr>)}</tbody>
      </table>}
      {found.repo.length > 0 && <>
        <h3 className="st-sub">In One CommandCenter only, not changed</h3>
        <ul className="st-plain-list" aria-label="In One CommandCenter only">{found.repo.map((r) => <li key={r.path}>{shortName(r.path.split("/").pop()!)} <span className="st-muted">in {r.folder || "(top)"}</span></li>)}</ul>
        <p className="st-muted">Check them out and change their Run agent steps, or they keep giving the old name.</p>
      </>}
      {found.hidden > 0 && <p className="st-muted">{found.hidden} {found.hidden === 1 ? "agent" : "agents"} in folders you cannot see also {found.hidden === 1 ? "runs" : "run"} this one. An administrator can say which.</p>}
    </Dialog>
  );
}
