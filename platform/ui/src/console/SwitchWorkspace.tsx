import { useState } from "react";
import { Button, Dialog, Field, TextInput } from "../components";
import { rememberedWorkspaces, validWorkspace, workspaceAddress } from "../shell/workspaces";

/**
 * Switch workspace (G4, cloud only): the workspaces this browser has opened on this cloud, and one typed by name. Each
 * opens at its own address, where the person signs in to it; this one stays signed in.
 */
export function SwitchWorkspaceDialog({ current, accountUrl, onClose }: { current: string; accountUrl?: string; onClose: () => void }) {
  const [name, setName] = useState("");
  const others = rememberedWorkspaces().filter((n) => n !== current);
  const go = (n: string) => { const a = workspaceAddress(n); if (a) window.open(a, "_blank", "noopener,noreferrer"); };
  const ok = validWorkspace(name) && name.trim().toLowerCase() !== current;
  return <Dialog open title="Switch workspace" width={480} onClose={onClose} footer={<Button kind="primary" onClick={onClose}>Close</Button>}>
    <p className="cc-list-hint">You are in <strong>{current}</strong>. Another workspace opens in a new tab, where you sign in to it.</p>
    {others.length > 0 ? <ul className="cc-ws-list" aria-label="Workspaces you have opened in this browser">
      {others.map((n) => <li key={n}><span>{n}</span><Button kind="secondary" onClick={() => go(n)}>Open</Button></li>)}
    </ul> : <p className="st-muted">No other workspace has been opened in this browser yet.</p>}
    <div className="cc-ws-open">
      <Field label="Open a workspace by name" hint="The first part of its address, for example acme for acme.cloud…">
        {(id) => <TextInput id={id} value={name} maxLength={63} placeholder="acme" onChange={(e) => setName(e.target.value)}
          onKeyDown={(e) => { if (e.key === "Enter" && ok) go(name); }} />}
      </Field>
      <Button kind="secondary" disabled={!ok} onClick={() => go(name)}>Open</Button>
    </div>
    {accountUrl && <p className="cc-list-hint">Every workspace you belong to is listed in <a href={accountUrl} target="_blank" rel="noopener noreferrer">your OneOfficeAutomation account</a>.</p>}
  </Dialog>;
}
