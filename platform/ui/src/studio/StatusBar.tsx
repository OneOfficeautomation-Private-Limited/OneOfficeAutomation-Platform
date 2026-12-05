import type { CrStatus, Problem } from "../api/client";
import { Icon } from "../components";
import { countBySeverity, describeCounts } from "./ProblemsPanel";

/**
 * Studio's status bar (Phase 1.5), a thin line along the bottom of Studio on its own (the console has its own top bar,
 * so Studio inside it shows none): One CommandCenter and who is signed in, the workspace folder, how many open items
 * have unsaved changes, the open agent's problems at the last check (a click opens the Problems tab), and where runs
 * from here go: always this computer.
 */
export function StatusBar({ cr, workspace, unsaved, agent, onProblems }: {
  cr: CrStatus; workspace: string | null; unsaved: string[];
  /** The open agent's last check, or null when no agent is open. */
  agent: { problems: Problem[]; checked: boolean } | null;
  onProblems: () => void;
}) {
  const user = cr.user?.username;
  const n = agent?.problems.length ?? 0;
  // errors and warnings counted apart (Phase 2.8); schema problems are errors
  const problems = !agent ? null : !agent.checked ? "Not checked" : n ? describeCounts(agent.problems) : "No problems";
  const bad = !!agent && countBySeverity(agent.problems).error > 0;
  return (
    <footer className="st-status" aria-label="Status bar">
      <span className="st-status-item" title={cr.connected ? "Signed in to One CommandCenter" + (cr.url ? " at " + cr.url : "") : "Not signed in to One CommandCenter: the Public tab and Check in need it"}>
        <span className={"st-status-dot" + (cr.connected ? " is-on" : "")} aria-hidden="true" />
        {cr.connected ? "One CommandCenter: connected" + (user ? " as " + user : "") : "One CommandCenter: not connected"}
      </span>
      {workspace && <span className="st-status-item st-status-path" title={"Workspace folder: " + workspace}>
        <Icon name="folder" size={13} /><span className="st-status-text">{workspace}</span></span>}
      <span className={"st-status-item" + (unsaved.length ? " is-unsaved" : "")} title={unsaved.length ? "Unsaved: " + unsaved.join(", ") : "Every open item is saved"}>
        {unsaved.length ? unsaved.length + " unsaved" : "All saved"}
      </span>
      {problems && <button type="button" className={"st-status-btn" + (bad ? " is-bad" : n ? " is-warn" : "")} onClick={onProblems}
        aria-label={problems + ". Open the Problems tab"} title="Open the Problems tab">{problems}</button>}
      <span className="st-status-item st-status-end" title="Runs started in OneAgentStudio always run on this computer">Runs on: this computer</span>
    </footer>
  );
}
