import { useEffect, useState } from "react";
import type { StudioApi } from "../api/client";
import { Button } from "../components";

/**
 * Update now (Studio step S1): this computer's runner has an update ready that waits until OneAgentStudio (on its own,
 * from the Start menu) is closed, because the update replaces Studio's program files too. Known from the info Studio
 * loads at start, then asked again every minute; Studio never closes by itself. Update now asks first when agents have unsaved changes, then closes Studio.
 */
export function UpdateNotice({ api, unsaved, keepDrafts, waitingAtStart = false, every = 60_000 }:
  { api: StudioApi; unsaved: string[]; /** writes drafts of the unsaved changes; none when drafts are off */ keepDrafts?: () => Promise<unknown>; /** update_waiting of the info Studio loaded at start (asked once only) */ waitingAtStart?: boolean; every?: number }) {
  const [waiting, setWaiting] = useState(waitingAtStart);
  useEffect(() => { if (waitingAtStart) setWaiting(true); }, [waitingAtStart]);
  const [closed, setClosed] = useState(false);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    let live = true;
    const ask = () => api.info().then((i) => { if (live) setWaiting(!!i.update_waiting); }, () => { /* asked again next time */ });
    const t = setInterval(ask, every);
    return () => { live = false; clearInterval(t); };
  }, [api, every]);
  if (closed) return <p className="st-alert" role="note">OneAgentStudio is closed for the update. Reopen it from the Start menu in a minute.</p>;
  if (!waiting) return null;
  const updateNow = () => {
    if (unsaved.length && !window.confirm("Unsaved changes in " + unsaved.join(", ") + (keepDrafts ? " are kept as drafts." : " will be lost.") + " Close OneAgentStudio for the update anyway?")) return;
    (keepDrafts?.() ?? Promise.resolve()).then(() => api.close()).then(() => setClosed(true), (e) => setError(e instanceof Error ? e.message : String(e)));
  };
  return (
    <div className="st-alert" role="alert">
      An update is ready. Save your work, then select Update now; reopen OneAgentStudio from the Start menu afterwards.{" "}
      <Button kind="primary" onClick={updateNow}>Update now</Button>
      {error && <> {error}</>}
    </div>
  );
}
