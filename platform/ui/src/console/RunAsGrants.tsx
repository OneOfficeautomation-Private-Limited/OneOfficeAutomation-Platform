import { useCallback, useEffect, useMemo, useState } from "react";
import type { CrApi, RunAsGrant, RunAsUse } from "../api/cr";
import { Button, PrincipalPicker, principalDirectory, principalLabel } from "../components";
import { when } from "./ListParts";

const message = (e: unknown) => e instanceof Error ? e.message : String(e);

/**
 * Run review X2 (21 Dec 2026): who may run agents as this person. A run that runs as someone uses their vault access
 * and default runner, so they (or an administrator) say who may. Schedules and triggers that run as them are listed,
 * with whether their owner may still do so; a grant taken back stops those that relied on it.
 */
export function RunAsGrants({ api, username }: { api: CrApi; username: string }) {
  const [grants, setGrants] = useState<RunAsGrant[] | null>(null);
  const [uses, setUses] = useState<RunAsUse[]>([]);
  const [who, setWho] = useState("");
  const [error, setError] = useState<string | null>(null);
  const directory = useMemo(() => () => principalDirectory(api), [api]);
  const read = useCallback(() => api.runAs(username).then((r) => { setGrants(r.grants); setUses(r.used_by); setError(null); }, (e) => setError(message(e))), [api, username]);
  useEffect(() => { read(); }, [read]);
  const act = (fn: () => Promise<unknown>) => fn().then(read, (e) => setError(message(e)));
  return <div className="cc-agent-tab" aria-label="Run as">
    {error && <p className="st-alert" role="alert">{error}</p>}
    <p className="cc-list-hint">Runs that run as {username} use {username}'s vault access and default runner. Only the people, teams and roles here may start them;
      administrators and roles with "Start runs as anyone" always may.</p>
    <h3 className="cc-log-title">Who may run agents as {username}</h3>
    <table className="st-table" aria-label="Who may run as this person"><tbody>
      {grants?.map((g) => <tr key={g.principal}><td>{principalLabel(g.principal)}</td>
        <td className="st-muted">{g.granted_by ? "by " + g.granted_by : ""}{g.granted ? ", " + when(g.granted) : ""}</td>
        <td><Button kind="plain" onClick={() => { if (confirm("Stop " + principalLabel(g.principal) + " running agents as " + username + "? Their schedules and triggers that run as " + username + " stop starting runs.")) act(() => api.revokeRunAs(username, g.principal)); }}>Remove</Button></td></tr>)}
      {grants && !grants.length && <tr><td className="st-muted">Nobody else: only {username}, administrators and roles with "Start runs as anyone".</td></tr>}
      {!grants && !error && <tr><td className="st-muted" role="status">Loading…</td></tr>}
    </tbody></table>
    <span className="cc-inline">
      <PrincipalPicker label="Who" single source={directory} value={who} onChange={setWho} />
      <Button kind="secondary" disabled={!who.trim()} onClick={() => { const p = who.trim(); setWho(""); act(() => api.grantRunAs(username, p)); }}>Add</Button>
    </span>
    <h3 className="cc-log-title">Schedules and triggers that run as {username}</h3>
    <table className="st-table" aria-label="Runs as this person"><thead><tr><th scope="col">Name</th><th scope="col">Type</th><th scope="col">Agent</th><th scope="col">Owner</th><th scope="col">Starts runs</th></tr></thead>
      <tbody>
        {uses.map((x) => <tr key={x.type + x.id}><td>{x.name}</td>
          <td>{x.type === "schedule" ? "Schedule" : "Trigger"}</td><td>{x.bot_path}</td><td>{x.created_by}</td>
          <td>{x.allowed ? "Yes" : <span className="cc-err" title={"The owner " + x.created_by + " may not run agents as " + username}>No: the owner may not</span>}</td></tr>)}
        {!uses.length && <tr><td colSpan={5} className="st-muted">None.</td></tr>}
      </tbody></table>
  </div>;
}
