import { useState } from "react";
import { type Flow, type PackageManifest, type RepoAgent, type RepoVersion, type StudioApi } from "../api/client";
import { Button, Dialog, StepDiff, type DiffFlow } from "../components";
import { describeAction } from "./toolkits";
import { listTime } from "../components/time";

/**
 * What the Public tab's Versions dialog needs from the editor (Phase 2.9): the toolkits, for the steps' names; the open,
 * maybe unsaved, agent of a private copy; and a way to open one of its steps in the editor.
 */
export type CompareHost = {
  packages: PackageManifest[];
  /** The agent open in a tab at this workspace path, with changes not saved yet; none when it is not open. */
  openFlow: (local: string) => Flow | undefined;
  /** Opens the private copy at this path in the editor, with this step selected. */
  openStep: (local: string, stepId: string) => void;
};

const shortName = (p: string) => p.replace(/\.(flow|process|form)\.json$/, "");
const message = (e: unknown) => e instanceof Error ? e.message : String(e);

/**
 * An agent's versions in the repository (Phase 2.9): tick two and Compare shows them step by step; with a private copy,
 * Compare with my copy compares the ticked version with the copy as it is in the editor, unsaved changes included.
 */
export function VersionsDialog({ api, agent, list, local, host, onClose }: {
  api: StudioApi; agent: RepoAgent; list: RepoVersion[];
  /** The private copy of this agent in the workspace, if there is one. */
  local?: string;
  host?: CompareHost; onClose: () => void;
}) {
  const [picks, setPicks] = useState<number[]>([]);
  const [diff, setDiff] = useState<null | { a: DiffFlow; b: DiffFlow; labels: [string, string]; mine: boolean }>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const nameOf = (action: string) => describeAction(action, host?.packages ?? []).name;
  const read = (v: number) => api.crVersion(agent.path, v).then((r) => r.flow as DiffFlow);
  const compare = async () => {
    const [x, y] = [...picks].sort((m, n) => m - n);
    setBusy(true); setError(null);
    try { const [a, b] = await Promise.all([read(x), read(y)]); setDiff({ a, b, labels: ["v" + x, "v" + y], mine: false }); }
    catch (e) { setError(message(e)); }
    finally { setBusy(false); }
  };
  const withMine = async () => {
    if (!local) return;
    const v = picks[picks.length - 1] ?? agent.latest_version;
    setBusy(true); setError(null);
    try {
      const open = host?.openFlow(local);
      const [a, b] = await Promise.all([read(v), open ? Promise.resolve(open as DiffFlow) : api.bot(local).then((f) => f as DiffFlow)]);
      setDiff({ a, b, labels: ["v" + v, open ? "Your copy (as open)" : "Your copy (saved)"], mine: true });
    } catch (e) { setError(message(e)); }
    finally { setBusy(false); }
  };
  const canOpen = !!local && !!host;
  return <>
    <Dialog open onClose={onClose} title={"Versions of " + shortName(agent.path)} width={680}
      footer={<><span className="st-muted">{local ? "Tick two to compare them, or one to compare with your copy." : "Tick two versions to compare them."}</span>
        {local && <Button kind="secondary" disabled={busy || picks.length > 1} onClick={withMine}
          title={"The ticked version (or the latest) against " + local + " as it is in the editor"}>Compare with my copy</Button>}
        <Button kind="secondary" disabled={busy || picks.length !== 2} onClick={compare}>Compare</Button>
        <Button kind="secondary" onClick={onClose}>Close</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <table className="st-table" aria-label="Versions">
        <thead><tr><th scope="col"><span className="st-sr">Tick</span></th><th scope="col">Version</th><th scope="col">By</th><th scope="col">When</th><th scope="col">What changed</th></tr></thead>
        <tbody>{list.map((v) => (
          <tr key={v.version}>
            <td><input type="checkbox" aria-label={"Tick v" + v.version} checked={picks.includes(v.version)}
              onChange={(e) => setPicks(e.target.checked ? [...picks, v.version].slice(-2) : picks.filter((x) => x !== v.version))} /></td>
            <td>v{v.version}{v.version === agent.production_version && <strong> · live</strong>}</td><td>{v.author}</td>
            <td>{listTime(v.created)}</td><td>{v.comment}</td></tr>))}</tbody>
      </table>
    </Dialog>
    {diff && <Dialog open onClose={() => setDiff(null)} title={diff.labels[0] + " to " + diff.labels[1] + " of " + shortName(agent.path)} width={860}
      footer={<Button kind="secondary" onClick={() => setDiff(null)}>Close</Button>}>
      {/* a step opens in the private copy; a step only in the repository's version (removed in the copy) cannot */}
      <StepDiff a={diff.a} b={diff.b} labels={diff.labels} nameOf={nameOf} openable={(_id, side) => side === "b" || !diff.mine}
        onOpenStep={canOpen ? (id) => { host!.openStep(local!, id); setDiff(null); onClose(); } : undefined} />
    </Dialog>}
  </>;
}
