import { useEffect, useState } from "react";
import type { StudioApi, WorkspaceNode } from "../api/client";
import { Icon, Markdown } from "../components";

/** A folder's README.md (any case), when it has one. */
export const readmeOf = (folder: WorkspaceNode): WorkspaceNode | null =>
  (folder.children ?? []).find((c) => c.type !== "folder" && c.name.toLowerCase() === "readme.md") ?? null;

/**
 * A folder's README above its list (Phase 1.9): an agent is one file, not a folder, so a folder's README.md is where a
 * team says what its agents are for. Shown as simple Markdown; the header folds it, and the switch in the list tools
 * (README) turns it off everywhere. It is read again when the file changes (its modified time).
 */
export function FolderReadme({ api, file, folded, onFold, onHide }:
  { api: StudioApi; file: WorkspaceNode; folded: boolean; onFold: (folded: boolean) => void; onHide: () => void }) {
  const [text, setText] = useState<string | null>(null);
  const [failed, setFailed] = useState(false);
  useEffect(() => {
    let live = true;
    setText(null); setFailed(false);
    api.item(file.path).then((r) => { if (live) setText(r.text); }, () => { if (live) setFailed(true); });
    return () => { live = false; };
  }, [api, file.path, file.modified]);
  const bodyId = "st-readme-" + file.path.replace(/[^A-Za-z0-9]+/g, "-");
  return (
    <section className={"st-readme" + (folded ? " is-folded" : "")} aria-label={"README of this folder"}>
      <div className="st-readme-head">
        <button type="button" className="st-readme-fold" aria-expanded={!folded} aria-controls={bodyId}
          title={folded ? "Show the README" : "Fold the README"} onClick={() => onFold(!folded)}>
          <Icon name={folded ? "chevronRight" : "chevronDown"} size={14} stroke={2.6} /><span>{file.name}</span>
        </button>
        <span className="st-items-fill" />
        <button type="button" className="ui-panel-toggle" aria-label="Turn off folder READMEs" title="Turn off folder READMEs (switch README in the list tools to show them again)"
          onClick={onHide}><Icon name="close" size={13} stroke={2.6} /></button>
      </div>
      {!folded && <div id={bodyId} className="st-readme-body">
        {failed ? <p className="st-muted">The README could not be read.</p>
          : text === null ? <p className="st-muted" aria-busy="true">Loading the README…</p>
          : <Markdown text={text} />}
      </div>}
    </section>
  );
}
