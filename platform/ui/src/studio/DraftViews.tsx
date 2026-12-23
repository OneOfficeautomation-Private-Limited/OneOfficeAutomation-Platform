import { useEffect, useMemo, useState } from "react";
import { errorText, type DraftInfo, type EarlierSave, type Flow, type PackageManifest, type StudioApi } from "../api/client";
import { Button, Dialog, Icon, StepDiff, type DiffFlow } from "../components";
import { describeAction } from "./toolkits";

type Content = Flow | string;

/** "14:32" today, with its date on another day. */
export function whenText(iso: string, now = new Date()): string {
  const d = new Date(iso);
  return d.toDateString() === now.toDateString() ? d.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" })
    : d.toLocaleString([], { dateStyle: "medium", timeStyle: "short" });
}
const nameOf = (path: string) => path.split("/").pop()!.replace(/\.(flow|form|process|doc|objects)\.json$/i, "");

/** Above an open item: the unsaved changes from before, to put back, compare or throw away. */
export function DraftOffer({ api, draft, name, current, packages, disabled, onRestore, onDiscard, onError }: {
  api: StudioApi; draft: DraftInfo; name: string; current: Content; packages: PackageManifest[]; disabled: boolean;
  onRestore: () => Promise<void>; onDiscard: () => Promise<void>; onError: (e: unknown) => void;
}) {
  const [diff, setDiff] = useState<Content | null>(null);
  const [asking, setAsking] = useState(false);
  const from = whenText(draft.at);
  return <>
    <div className="st-ai-note st-draft-note" role="status">
      <span><strong>Unsaved changes from {from}.</strong> They were not saved when {name} was last open.
        {draft.changed && " The saved version changed after that, so compare before you restore."}</span>
      <Button kind="primary" disabled={disabled} onClick={() => onRestore().catch(onError)}>Restore</Button>
      <Button kind="secondary" onClick={() => api.draft(draft.path).then((d) => setDiff(d.content)).catch(onError)}>Compare</Button>
      <Button kind="secondary" onClick={() => setAsking(true)}>Discard</Button>
    </div>
    {diff !== null && <CompareDialog title={"Unsaved changes in " + name} a={current} b={diff} labels={["Saved", "Unsaved, " + from]} packages={packages} onClose={() => setDiff(null)} />}
    {asking && <Dialog open onClose={() => setAsking(false)} title={"Discard the unsaved changes from " + from + "?"} width={460}
      footer={<><Button kind="secondary" onClick={() => setAsking(false)}>Cancel</Button>
        <Button kind="danger" onClick={() => { setAsking(false); onDiscard().catch(onError); }}>Discard</Button></>}>
      <p>{name} stays as it was last saved. This cannot be undone.</p>
    </Dialog>}
  </>;
}

/** On the Agents page: which items have unsaved changes waiting, so nobody has to remember. */
export function DraftsStrip({ drafts, onOpen }: { drafts: DraftInfo[]; onOpen: (path: string) => void }) {
  if (!drafts.length) return null;
  const shown = drafts.slice(0, 3);
  return <div className="st-ai-note st-draft-note" role="status"><span><strong>Unsaved changes are kept for </strong>
    {shown.map((d, i) => <span key={d.path}>{i > 0 && ", "}<button type="button" className="st-link" aria-label={"Open " + nameOf(d.path)} title={d.path} onClick={() => onOpen(d.path)}>{nameOf(d.path)}</button> ({whenText(d.at)})</span>)}
    {drafts.length > shown.length && " and " + (drafts.length - shown.length) + " more"}. Open an item to restore them.</span></div>;
}

/** The last saves of an item on this computer: compare one with what is open, or put it back in the editor. */
export function EarlierSaves({ api, path, name, current, packages, locked, onRestore, onClose }: {
  api: StudioApi; path: string; name: string; current: Content; packages: PackageManifest[];
  /** Why the item cannot be changed now (a read-only clone), if so. */
  locked: string | null;
  onRestore: (content: Content, from: string) => void; onClose: () => void;
}) {
  const [list, setList] = useState<{ saves: EarlierSave[]; keep: number } | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [diff, setDiff] = useState<{ content: Content; from: string } | null>(null);
  useEffect(() => { api.earlierSaves(path).then(setList, (e) => setError(errorText(e))); }, [api, path]);
  const read = (s: EarlierSave, use: (c: Content) => void) => { setError(null); api.earlierSave(path, s.id).then(use, (e) => setError(errorText(e))); };
  return <>
    <Dialog open onClose={onClose} title={"Earlier saves of " + name} width={600} footer={<Button kind="secondary" onClick={onClose}>Close</Button>}>
      {error && <p className="st-alert" role="alert">{error}</p>}
      <p className="st-muted">The last {list?.keep ?? 20} saves on this computer, newest first. Versions in One CommandCenter are under Public.</p>
      {!list ? !error && <p role="status">Loading…</p> : !list.saves.length ? <p>No earlier saves yet. Each time you save, the version before it is kept here.</p>
        : <table className="st-table" aria-label="Earlier saves">
          <thead><tr><th scope="col">Saved</th><th scope="col">Size</th><th scope="col"><span className="st-sr">Actions</span></th></tr></thead>
          <tbody>{list.saves.map((s) => { const from = whenText(s.at); return <tr key={s.id}>
            <td>{from}{s.draft && " (unsaved changes)"}</td><td>{Math.max(1, Math.round(s.size / 1024)).toLocaleString()} KB</td>
            <td className="st-row-actions"><Button kind="plain" aria-label={"Compare the save from " + from} onClick={() => read(s, (content) => setDiff({ content, from }))}>Compare</Button>
              <Button kind="plain" aria-label={"Restore the save from " + from} disabled={!!locked} title={locked ?? undefined} onClick={() => read(s, (c) => onRestore(c, from))}>Restore</Button></td>
          </tr>; })}</tbody></table>}
    </Dialog>
    {diff && <CompareDialog title={name + ", save from " + diff.from} a={diff.content} b={current} labels={["Save from " + diff.from, "Open now"]} packages={packages} onClose={() => setDiff(null)} />}
  </>;
}

export function CompareDialog({ title, a, b, labels, packages, onClose }: { title: string; a: Content; b: Content; labels: [string, string]; packages: PackageManifest[]; onClose: () => void }) {
  return <Dialog open onClose={onClose} title={title} width={860} footer={<Button kind="secondary" onClick={onClose}>Close</Button>}>
    {typeof a === "string" || typeof b === "string" ? <TextDiff a={String(a)} b={String(b)} labels={labels} />
      : <StepDiff a={a as DiffFlow} b={b as DiffFlow} labels={labels} nameOf={(action) => describeAction(action, packages).name} />}
  </Dialog>;
}

export type TextChange = { line: number; removed: string[]; added: string[]; before: string[]; after: string[] };
/** The part of a text that changed: from the first to the last line that differs, with two lines around it. */
export function textChange(a: string, b: string): TextChange | null {
  if (a === b) return null;
  const x = a.split(/\r?\n/), y = b.split(/\r?\n/);
  let s = 0;
  while (s < x.length && s < y.length && x[s] === y[s]) s++;
  let e = 0;
  while (e < x.length - s && e < y.length - s && x[x.length - 1 - e] === y[y.length - 1 - e]) e++;
  return { line: s + 1, removed: x.slice(s, x.length - e), added: y.slice(s, y.length - e), before: x.slice(Math.max(0, s - 2), s), after: e ? x.slice(x.length - e, x.length - e + 2) : [] };
}
function TextDiff({ a, b, labels }: { a: string; b: string; labels: [string, string] }) {
  const c = useMemo(() => textChange(a, b), [a, b]);
  if (!c || (!c.removed.length && !c.added.length)) return <p>No differences in the text.</p>;
  const lines = (list: string[], mark: string, cls: string) => list.map((l, i) => <span key={mark + i} className={cls}>{mark} {l}{"\n"}</span>);
  return <>
    <p className="st-muted">{labels[0]} → {labels[1]}. From line {c.line}: {c.removed.length} {c.removed.length === 1 ? "line" : "lines"} before, {c.added.length} after.</p>
    <pre className="st-text-diff">{lines(c.before, " ", "")}{lines(c.removed, "−", "is-removed")}{lines(c.added, "+", "is-added")}{lines(c.after, " ", "")}</pre>
  </>;
}

/** The button beside an open item's name. */
export function EarlierSavesButton({ name, onOpen }: { name: string; onOpen: () => void }) {
  return <button type="button" className="st-crumb-edit" aria-label={"Earlier saves of " + name} title="Earlier saves on this computer" onClick={onOpen}><Icon name="clock" size={13} /></button>;
}
