import { useCallback, useEffect, useState } from "react";
import { ApiFailure, errorText, type Snippet, type StudioApi } from "../api/client";
import { Button, Dialog, Field, Icon, IconTile, TextArea, TextInput } from "../components";
import type { Clip } from "./flowEdit";

/** Sent when a snippet is saved or deleted, so an open Snippets tab reads the list again. */
export const SNIPPETS_CHANGED = "ooa:snippets-changed";
const changed = () => window.dispatchEvent(new Event(SNIPPETS_CHANGED));
const countText = (n: number) => n + (n === 1 ? " step" : " steps");
const stepCount = (steps: Snippet["steps"]): number => steps.reduce((n, s) => n + 1 + stepCount([...(s.children ?? []), ...(s.else ?? []), ...(s.finally ?? []),
  ...(s.default ?? []), ...[...(s.elseIf ?? []), ...(s.catch ?? []), ...(s.cases ?? []), ...(s.handlers ?? [])].flatMap((b) => b.children ?? [])]), 0);

/**
 * The Snippets tab of the Actions panel (Phase 2.10): Studio's own snippets and the workspace's (kept in .ooa/snippets, so
 * a team sharing the workspace folder shares them). A click inserts one after the selected step, as a paste: the steps
 * get new ids and the variables they use that the agent does not have yet are added.
 */
export function SnippetsPanel({ api, onInsert, canInsert = true }: { api: StudioApi; onInsert: (clip: Clip, name: string) => void; canInsert?: boolean }) {
  const [list, setList] = useState<Snippet[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [q, setQ] = useState("");
  const [asking, setAsking] = useState<string | null>(null);   // a snippet of the workspace about to be deleted
  const load = useCallback(() => { api.snippets().then((l) => { setList(l); setError(null); }, (e) => setError(errorText(e))); }, [api]);
  useEffect(() => { load(); window.addEventListener(SNIPPETS_CHANGED, load); return () => window.removeEventListener(SNIPPETS_CHANGED, load); }, [load]);
  const f = q.trim().toLowerCase();
  const shown = (list ?? []).filter((s) => !f || (s.name + " " + (s.description ?? "")).toLowerCase().includes(f));
  const group = (title: string, items: Snippet[], own: boolean) => items.length > 0 && <li key={title}>
    <span className="st-trigger-where">{title}</span>
    <ul aria-label={title}>{items.map((s) => <li key={s.name} className="st-action-row">
      <button type="button" className="st-action" disabled={!canInsert} title={(s.description ? s.description + " " : "") + "(" + countText(stepCount(s.steps)) + ")"}
        onClick={() => onInsert({ steps: s.steps, variables: s.variables ?? [] }, s.name)}>{s.name}<span className="st-action-kit"> · {countText(stepCount(s.steps))}</span></button>
      {own && <button type="button" className="st-fav" aria-label={"Delete the snippet " + s.name} title="Delete this snippet" onClick={() => setAsking(s.name)}><Icon name="close" size={12} /></button>}
    </li>)}</ul>
  </li>;
  return (
    <div className="st-snippets">
      <div className="st-panel-search"><TextInput type="search" aria-label="Search snippets" placeholder="Search snippets" value={q} onChange={(e) => setQ(e.target.value)} /></div>
      {error && <p className="st-alert" role="alert">{error}</p>}
      {asking && <div className="st-ask" role="alert"><span>Delete the snippet {asking}? People sharing this workspace lose it too.</span>
        <Button kind="danger" onClick={() => { const n = asking; setAsking(null); api.deleteSnippet(n).then(changed, (e) => setError(errorText(e))); }}>Delete</Button>
        <Button kind="plain" onClick={() => setAsking(null)}>Cancel</Button></div>}
      {list === null && !error ? <p className="st-muted st-pad" role="status">Loading snippets…</p> : <ul className="st-groups st-group-actions">
        {group("In this workspace", shown.filter((s) => !s.builtIn), true)}
        {group("Built in", shown.filter((s) => s.builtIn), false)}
        {!shown.length && <li className="st-muted st-pad">{f ? "No snippet matches." : "No snippets yet."}</li>}
      </ul>}
      <p className="st-actions-about"><IconTile name="copy" color="#475569" size={16} /> Select steps, then choose Save as snippet in a step's ⋮ menu. A click inserts a snippet after the selected step.</p>
    </div>
  );
}

/** Save the selected steps as a snippet: a name and a description; an existing name is replaced only after asking. */
export function SaveSnippetDialog({ api, clip, onClose, onSaved }: { api: StudioApi; clip: Clip; onClose: () => void; onSaved: (name: string) => void }) {
  const [name, setName] = useState("");
  const [description, setDescription] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [exists, setExists] = useState(false);
  const [busy, setBusy] = useState(false);
  const save = async (replace: boolean) => {
    setBusy(true); setError(null);
    try {
      await api.saveSnippet({ name: name.trim(), description: description.trim(), steps: clip.steps, variables: clip.variables, ...(replace ? { replace: true } : {}) });
      changed(); onSaved(name.trim());
    } catch (e) {
      if (e instanceof ApiFailure && e.error.code === "STUDIO.SNIPPET_EXISTS") setExists(true);
      else setError(errorText(e));
    } finally { setBusy(false); }
  };
  return (
    <Dialog open onClose={onClose} title="Save as snippet" width={520}
      footer={<><Button kind="secondary" onClick={onClose}>Cancel</Button><span className="st-bar-fill" />
        {exists ? <Button kind="danger" disabled={busy} onClick={() => save(true)}>Replace {name.trim()}</Button>
          : <Button kind="primary" disabled={busy || !name.trim()} onClick={() => save(false)}>Save snippet</Button>}</>}>
      <form className="st-form" onSubmit={(e) => { e.preventDefault(); if (name.trim() && !exists) save(false); }}>
        <p className="st-muted">{countText(stepCount(clip.steps))}{clip.variables.length ? " and the " + clip.variables.length + " variable" + (clip.variables.length === 1 ? "" : "s") + " they use" : ""}.
          Kept in this workspace, so everyone who opens it can insert it from Actions, Snippets.</p>
        <Field label="Name" hint="Letters, digits, spaces, _ and -.">{(id) => <TextInput id={id} value={name} maxLength={60} autoFocus
          onChange={(e) => { setName(e.target.value); setExists(false); }} />}</Field>
        <Field label="Description" hint="What it does, shown when pointing at it.">{(id) => <TextArea id={id} rows={2} value={description} onChange={(e) => setDescription(e.target.value)} />}</Field>
        {exists && <p className="st-error" role="alert">There is already a snippet called {name.trim()}. Replace it, or choose another name.</p>}
        {error && <p className="st-error" role="alert">{error}</p>}
        <button type="submit" hidden />
      </form>
    </Dialog>
  );
}
