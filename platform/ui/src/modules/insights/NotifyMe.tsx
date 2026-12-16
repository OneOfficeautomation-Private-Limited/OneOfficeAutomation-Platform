import { useEffect, useState } from "react";
import type { CrApi } from "../../api/cr";
import { Button, Dialog, Field, Select } from "../../components";
import "./consoleApi";
import type { MyNotice } from "./consoleApi";

const message = (e: unknown) => (e instanceof Error ? e.message : String(e));
const WHEN = [
  { value: "failure", label: "A run fails" },
  { value: "success", label: "A run finishes successfully" },
  { value: "either", label: "A run ends, either way" },
] as const;

/**
 * Notify me (29 Nov 2026): be told in the bell (in your own task inbox when the bell's list is off, N4) when this agent's runs fail, succeed or either. Anyone who may
 * see the agent can ask; the notices already asked for this agent are listed with Remove.
 */
export function NotifyMeDialog({ api, path, onClose, onNotice }: { api: CrApi; path: string; onClose: () => void; onNotice: (t: string) => void }) {
  const name = path.split("/").pop()!.replace(/\.(flow|process)\.json$/, "");
  const [on, setOn] = useState<"failure" | "success" | "either">("failure");
  const [mine, setMine] = useState<MyNotice[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [bell, setBell] = useState(false);
  useEffect(() => { Promise.resolve().then(() => api.notificationCount()).then((c) => setBell(!!c.enabled), () => setBell(false)); }, [api]);
  const where = bell ? "in the bell" : "in your task inbox";
  const load = () => api.myNotices().then((n) => setMine(n.filter((x) => x.scope === path && x.kind !== "run_ended")), (e) => setError(message(e)));
  useEffect(() => { load(); }, [api, path]);   // eslint-disable-line react-hooks/exhaustive-deps
  const save = () => api.notifyMe({ agent: path, on }).then(() => { onNotice("You will be told " + where + " when " + name + (on === "failure" ? " fails." : on === "success" ? " succeeds." : " ends.")); onClose(); },
    (e) => setError(message(e)));
  const remove = (id: string) => api.removeNotice(id).then(load, (e) => setError(message(e)));
  return (
    <Dialog open title={"Notify me: " + name} width={480} onClose={onClose}
      footer={<><Button kind="plain" onClick={onClose}>Cancel</Button><Button kind="primary" onClick={save}>Notify me</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <p className="st-muted" style={{ margin: 0 }}>A notice comes {where}{bell ? " (and by e-mail, as you chose in the bell's settings)" : ""}. Only you get it, and you can remove it here at any time.</p>
      <Field label="Tell me when">{(id) => <Select id={id} value={on} onChange={(e) => setOn(e.target.value as typeof on)} options={WHEN.map((w) => ({ value: w.value, label: w.label }))} />}</Field>
      {!!mine?.length && <div aria-label="Your notices for this agent">
        <h3 className="cc-log-title">Already asked</h3>
        <ul className="cc-plain-list">{mine.map((n) => <li key={n.id}>{n.kind === "run_failed" ? "When a run fails" : "When a run succeeds"}
          {" "}<Button kind="plain" onClick={() => remove(n.id)}>Remove</Button></li>)}</ul>
      </div>}
    </Dialog>
  );
}
