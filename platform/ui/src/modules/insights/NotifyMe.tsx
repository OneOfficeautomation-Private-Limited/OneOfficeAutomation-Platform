import { useEffect, useState } from "react";
import type { CrApi } from "../../api/cr";
import { Button, Dialog, Field, Select, TextInput } from "../../components";
import "./consoleApi";
import type { MyNotice } from "./consoleApi";

const message = (e: unknown) => (e instanceof Error ? e.message : String(e));
const WHEN = [
  { value: "failure", label: "A run fails" },
  { value: "success", label: "A run finishes successfully" },
  { value: "either", label: "A run ends, either way" },
  { value: "long", label: "A run takes longer than" },
  { value: "waiting", label: "A run waits to start longer than" },
] as const;
type On = (typeof WHEN)[number]["value"];
const minutesText = (m: number) => (m % 60 === 0 ? m / 60 + (m === 60 ? " hour" : " hours") : m + (m === 1 ? " minute" : " minutes"));
const KIND_TEXT: Record<string, string> = { run_failed: "When a run fails", run_succeeded: "When a run succeeds" };

/**
 * Notify me (29 Nov 2026): be told in the bell (in your own task inbox when the bell's list is off, N4) when this agent's runs fail, succeed or either. Anyone who may
 * see the agent can ask (monitor review AL11: also when a run takes, or waits to start, longer than some minutes); the notices already asked for this agent are listed with Remove.
 */
export function NotifyMeDialog({ api, path, onClose, onNotice }: { api: CrApi; path: string; onClose: () => void; onNotice: (t: string) => void }) {
  const name = path.split("/").pop()!.replace(/\.(flow|process)\.json$/, "");
  const [on, setOn] = useState<On>("failure");
  const [minutes, setMinutes] = useState("");
  const timed = on === "long" || on === "waiting";
  const [mine, setMine] = useState<MyNotice[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [bell, setBell] = useState(false);
  useEffect(() => { Promise.resolve().then(() => api.notificationCount()).then((c) => setBell(!!c.enabled), () => setBell(false)); }, [api]);
  const where = bell ? "in the bell" : "in your task inbox";
  const load = () => api.myNotices().then((n) => setMine(n.filter((x) => x.scope === path && x.kind !== "run_ended")), (e) => setError(message(e)));
  useEffect(() => { load(); }, [api, path]);   // eslint-disable-line react-hooks/exhaustive-deps
  const save = () => {
    const m = minutes.trim() === "" ? (on === "long" ? 60 : 15) : Number(minutes);
    if (timed && (!Number.isInteger(m) || m < 1 || m > 10080)) { setError("Give the minutes as a whole number from 1 to 10080 (7 days)."); return; }
    const what = on === "failure" ? " fails." : on === "success" ? " succeeds." : on === "either" ? " ends." : on === "long" ? " runs longer than " + minutesText(m) + "." : " waits to start longer than " + minutesText(m) + ".";
    api.notifyMe(timed ? { agent: path, on, window_minutes: m } : { agent: path, on }).then(() => { onNotice("You will be told " + where + " when " + name + what); onClose(); },
      (e) => setError(message(e)));
  };
  const said = (n: MyNotice) => KIND_TEXT[n.kind] ?? (n.kind === "run_long" ? "When a run takes longer than " : "When a run waits to start longer than ") + (n.window_minutes ? minutesText(n.window_minutes) : "");
  const remove = (id: string) => api.removeNotice(id).then(load, (e) => setError(message(e)));
  return (
    <Dialog open title={"Notify me: " + name} width={480} onClose={onClose}
      footer={<><Button kind="plain" onClick={onClose}>Cancel</Button><Button kind="primary" onClick={save}>Notify me</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <p className="st-muted" style={{ margin: 0 }}>A notice comes {where}{bell ? " (and by e-mail, as you chose in the bell's settings)" : ""}. Only you get it, and you can remove it here at any time.</p>
      <Field label="Tell me when">{(id) => <Select id={id} value={on} onChange={(e) => setOn(e.target.value as typeof on)} options={WHEN.map((w) => ({ value: w.value, label: w.label }))} />}</Field>
      {timed && <Field label="Minutes" hint={"Default " + (on === "long" ? "60" : "15") + "; up to 10080 (7 days)"}>{(id) => <TextInput id={id} inputMode="numeric" value={minutes}
        placeholder={on === "long" ? "60" : "15"} onChange={(e) => setMinutes(e.target.value)} />}</Field>}
      {!!mine?.length && <div aria-label="Your notices for this agent">
        <h3 className="cc-log-title">Already asked</h3>
        <ul className="cc-plain-list">{mine.map((n) => <li key={n.id}>{said(n)}
          {" "}<Button kind="plain" onClick={() => remove(n.id)}>Remove</Button></li>)}</ul>
      </div>}
    </Dialog>
  );
}
