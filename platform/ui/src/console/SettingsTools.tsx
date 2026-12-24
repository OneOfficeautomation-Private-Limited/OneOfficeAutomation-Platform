import { useEffect, useState } from "react";
import { CrFailure, type CrApi, type SettingHistory } from "../api/cr";
import { Button, Dialog, TextInput } from "../components";
import { listTime } from "../components/time";

/**
 * Settings beyond saving (Manage review PL2, PL3, 22 Dec 2026): the confirmation a change that weakens protection needs
 * (what it exposes, your password, the other administrators told), a setting's earlier values with Put back and Reset to
 * default, and export and import between environments.
 */
const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const text = (v: unknown) => v === null || v === undefined || v === "" ? "(empty)" : String(v);

/** What a refused save exposes, when the server asks for a guarded change to be confirmed; null for any other failure. */
export function exposuresOf(e: unknown): string[] | null {
  if (!(e instanceof CrFailure) || e.code !== "CR.CONFIRM") return null;
  const d = (e.error as { details?: { guarded?: boolean; exposures?: string[] } }).details;
  return d?.guarded ? d.exposures ?? [] : null;
}

/** A guarded change, confirmed with the person's password; run saves it again with the confirmation. */
export type Guarded = { exposures: string[]; run: (confirm: { password: string }) => Promise<void> };

export function GuardDialog({ g, onClose }: { g: Guarded; onClose: () => void }) {
  const [password, setPassword] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const go = async () => {
    setBusy(true);
    try { await g.run({ password }); onClose(); } catch (e) { setError(message(e)); } finally { setBusy(false); }
  };
  return (
    <Dialog open title="Confirm a change that weakens protection" width={560} onClose={onClose} footer={<>
      <Button kind="plain" onClick={onClose}>Cancel</Button>
      <Button kind="danger" disabled={busy} onClick={go}>Confirm and save</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <p>This change exposes One CommandCenter:</p>
      <ul>{g.exposures.map((x) => <li key={x}>{x}</li>)}</ul>
      <p className="cc-list-hint">The other administrators are told, and the audit trail records it. If you sign in through single sign-on, a sign-in in the last 15 minutes stands in for the password.</p>
      <label htmlFor="cc-guard-pw">Your password</label>
      <TextInput id="cc-guard-pw" type="password" autoComplete="current-password" value={password} onChange={(e) => setPassword(e.target.value)} />
    </Dialog>
  );
}

/** A setting's earlier values from the audit trail; Put back and Reset to default go through the normal save (guards apply). */
export function HistoryDialog({ api, name, label, show, onClose, onChanged, onGuard }: { api: CrApi; name: string; label: string; show: (v: unknown) => string;
  onClose: () => void; onChanged: (t: string) => void; onGuard: (g: Guarded) => void }) {
  const [h, setH] = useState<SettingHistory | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => { api.settingHistory(name).then(setH, (e) => setError(message(e))); }, [api, name]);
  const put = (to: { default: true } | { value: string | number | null }, what: string) => api.resetSetting(name, to).then(() => { onChanged(label + ": " + what + "."); onClose(); }, (e) => {
    const exp = exposuresOf(e);
    if (exp) onGuard({ exposures: exp, run: async (c) => { await api.resetSetting(name, to, c); onChanged(label + ": " + what + "."); onClose(); } });
    else setError(message(e));
  });
  return (
    <Dialog open title={"History of " + label} width={640} onClose={onClose} footer={<>
      <Button kind="plain" onClick={onClose}>Close</Button>
      {h && String(h.value) !== String(h.default) && <Button kind="secondary" onClick={() => put({ default: true }, "reset to its default")}>Reset to default ({show(h.default)})</Button>}</>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {h && <p className="cc-list-hint">Now: <strong>{show(h.value)}</strong> · default: {show(h.default)} · <code>{name}</code></p>}
      <table className="st-table" aria-label={"Changes to " + label}>
        <thead><tr><th scope="col">When</th><th scope="col">By</th><th scope="col">Was</th><th scope="col">Became</th><th scope="col"><span className="st-sr">Actions</span></th></tr></thead>
        <tbody>
          {(h?.history ?? []).map((r, i) => <tr key={i}><td>{listTime(r.at)}</td><td>{r.by}</td><td>{show(r.was)}</td><td>{show(r.now)}</td>
            <td>{String(r.was) !== String(h!.value) && <Button kind="plain" onClick={() => put({ value: r.was as string | number | null }, "put back to " + show(r.was))}>Put back</Button>}</td></tr>)}
          {h && !h.history.length && <tr><td colSpan={5} className="st-muted">Never changed here; it has its default or the value set before the audit trail began.</td></tr>}
          {!h && !error && <tr><td colSpan={5} className="st-muted" role="status">Loading…</td></tr>}
        </tbody>
      </table>
    </Dialog>
  );
}

/** Downloads the settings as a file for another environment. */
export async function exportSettings(api: CrApi) {
  const f = await api.exportSettings();
  const url = URL.createObjectURL(new Blob([JSON.stringify(f, null, 2)], { type: "application/json" }));
  const a = document.createElement("a");
  a.href = url; a.download = "ooa-settings-" + f.exported.slice(0, 10) + ".json";
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

/** Imports a settings file: the changes are listed first (a dry run), then saved as one change. */
export function ImportDialog({ api, onClose, onDone, onGuard }: { api: CrApi; onClose: () => void; onDone: (t: string) => void; onGuard: (g: Guarded) => void }) {
  const [file, setFile] = useState<Record<string, unknown> | null>(null);
  const [plan, setPlan] = useState<Awaited<ReturnType<CrApi["importSettings"]>> | null>(null);
  const [error, setError] = useState<string | null>(null);
  const read = async (f: File | undefined) => {
    setPlan(null); setError(null);
    if (!f) return;
    try { const json = JSON.parse(await f.text()); setFile(json); setPlan(await api.importSettings(json, true)); }
    catch (e) { setFile(null); setError(e instanceof SyntaxError ? "The file is not a settings export." : message(e)); }
  };
  const done = () => onDone("Imported " + plan!.changes.length + " setting" + (plan!.changes.length === 1 ? "" : "s") + ".");
  const save = () => api.importSettings(file!, false).then(done, (e) => {
    const exp = exposuresOf(e);
    if (exp) onGuard({ exposures: exp, run: async (c) => { await api.importSettings(file!, false, c); done(); } });
    else setError(message(e));
  });
  return (
    <Dialog open title="Import settings" width={720} onClose={onClose} footer={<>
      <Button kind="plain" onClick={onClose}>Cancel</Button>
      <Button kind="primary" disabled={!plan || !plan.changes.length} onClick={save}>Import {plan?.changes.length ?? 0} change{plan?.changes.length === 1 ? "" : "s"}</Button></>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <p className="cc-list-hint">A file made with Export settings in another environment. This install's own address and folders are never imported. You see the changes before anything is saved.</p>
      <input type="file" accept=".json,application/json" aria-label="Settings file" onChange={(e) => read(e.target.files?.[0])} />
      {plan && <>
        {plan.exposures.length > 0 && <p className="st-alert">Some changes weaken protection; you confirm them with your password: {plan.exposures.join(" ")}</p>}
        <table className="st-table" aria-label="Settings to import">
          <thead><tr><th scope="col">Setting</th><th scope="col">Now</th><th scope="col">Becomes</th></tr></thead>
          <tbody>
            {plan.changes.map((c) => <tr key={c.name}><td className="ui-mono">{c.name}</td><td>{text(c.was)}</td><td>{text(c.now)}</td></tr>)}
            {!plan.changes.length && <tr><td colSpan={3} className="st-muted">Every setting in the file is already the same here.</td></tr>}
          </tbody>
        </table>
        {plan.skipped.length > 0 && <p className="cc-list-hint">Left out: {plan.skipped.join(", ")}.</p>}
      </>}
    </Dialog>
  );
}
