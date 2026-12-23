import { useState } from "react";
import { Button, Dialog } from "../components";
import { leaveGuard } from "./leaveGuard";

/** What the person was about to do when unsaved changes were found. */
export type Leaving = { names: string[]; keepsDrafts: boolean; go: () => void };

export function LeaveDialog({ leaving, onStay }: { leaving: Leaving; onStay: () => void }) {
  const [busy, setBusy] = useState(false);
  const { names, keepsDrafts, go } = leaving;
  const one = names.length === 1;
  const saveAndLeave = async () => {
    setBusy(true);
    const ok = await (leaveGuard()?.save() ?? Promise.resolve(true)).catch(() => false);
    setBusy(false);
    onStay();   // closes the question; the page says why when something could not be saved
    if (ok) go();
  };
  return (
    <Dialog open onClose={onStay} title={one ? "Save changes to " + names[0] + "?" : "Save changes to " + names.length + " items?"} width={520}
      footer={<><Button kind="secondary" onClick={onStay} disabled={busy}>Stay</Button>
        <Button kind="secondary" onClick={() => { onStay(); go(); }} disabled={busy}>Leave without saving</Button>
        <Button kind="primary" onClick={saveAndLeave} disabled={busy}>{busy ? "Saving…" : "Save and leave"}</Button></>}>
      {!one && <ul>{names.map((n) => <li key={n}>{n}</li>)}</ul>}
      <p>{keepsDrafts
        ? "If you leave without saving, the changes are kept as a draft on this computer. You are offered the draft when you open " + (one ? "the item" : "an item") + " again."
        : "If you leave without saving, the changes are lost."}</p>
    </Dialog>
  );
}
