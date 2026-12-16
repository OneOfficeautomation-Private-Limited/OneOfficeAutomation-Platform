import { useState } from "react";
import { Button, Dialog, Select } from "../../components";
import type { DocFlowApi, HeldFile } from "./api";
import { when } from "./review/History";
import { Chip, dfHash, reportError } from "./ui";

/** A file's size in words: 412 KB, 1.2 MB. */
export function sizeText(bytes: number): string {
  if (bytes < 1024) return `${bytes} bytes`;
  if (bytes < 1024 * 1024) return `${Math.round(bytes / 1024)} KB`;
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`;
}

/** A short label for why a file was held (DocFlow 4.1's reasons); DocFlow's own words go under it. */
const SHORT: Record<string, string> = {
  executable: "A program", type_mismatch: "Not what its name says", macros: "Office macros", archive_bomb: "Archive bomb",
  nested_archive: "Archive inside", password: "Password", active_content: "PDF with JavaScript", malware: "Antivirus found something",
  scan_failed: "Not checked by the antivirus",
};
const DANGER = new Set(["executable", "malware", "archive_bomb"]);

/**
 * Inbox, Held at intake (board "DDI · Held files A", DocFlow 4.1): files DocFlow held before reading them, with why, and
 * Release (after the person confirms they know the sender) or Delete; and the files released or deleted, with who did it.
 */
export function HeldFiles({ api, files, onChanged }: { api: DocFlowApi; files: HeldFile[]; onChanged: () => void }) {
  const [show, setShow] = useState<"held" | "decided">("held");
  const [releasing, setReleasing] = useState<HeldFile | null>(null);
  const [deleting, setDeleting] = useState<HeldFile | null>(null);
  const [known, setKnown] = useState(false);
  const [busy, setBusy] = useState(false);
  const held = files.filter((f) => f.status === "held");
  const decided = files.filter((f) => f.status !== "held");
  const act = async (what: () => Promise<unknown>) => {
    setBusy(true);
    try { await what(); setReleasing(null); setDeleting(null); onChanged(); } catch (e) { reportError(e); } finally { setBusy(false); }
  };

  return (
    <div style={{ display: "flex", flexDirection: "column", gap: 8 }}>
      <div style={{ display: "flex", alignItems: "center", gap: 10, flexWrap: "wrap" }}>
        <div className="df-panel-note" role="note" style={{ flex: 1, minWidth: 260 }}>
          <span><b>Not read yet.</b> These files came in but were held before anything read them. Release one only when you know where it came
            from; Delete removes the file and keeps a record.</span>
        </div>
        <span style={{ display: "inline-flex", alignItems: "center", gap: 8 }}>
          <label className="df-small" htmlFor="df-held-show" style={{ whiteSpace: "nowrap" }}>Show files</label>
          <Select id="df-held-show" value={show} style={{ width: "auto" }} onChange={(e) => setShow(e.target.value as "held" | "decided")}
            options={[{ value: "held", label: `Held now (${held.length})` }, { value: "decided", label: `Released or deleted (${decided.length})` }]} />
        </span>
      </div>
      {show === "held" ? (held.length ? (
        <div style={{ overflowX: "auto" }}>
          <table className="df-table cc-no-filter" aria-label="Files held at intake">
            <thead><tr><th scope="col">File</th><th scope="col">Process</th><th scope="col">Came in</th><th scope="col">Why it was held</th>
              <th scope="col" className="df-right">Size</th><th scope="col"><span className="sr-only">Actions</span></th></tr></thead>
            <tbody>{held.map((f) => (
              <tr key={f.id}>
                <td><b>{f.fileName}</b></td>
                <td>{f.processId ? <a href={dfHash() + "process/" + encodeURIComponent(f.processId)}>{f.processName}</a> : <span className="df-muted">No process (the API)</span>}</td>
                <td>{f.cameIn}<div className="df-small">{when(f.at)}</div></td>
                <td><Chip tone={DANGER.has(f.reason) ? "bad" : "warn"}>{SHORT[f.reason] ?? f.reasonText}</Chip><div className="df-small">{f.message}</div></td>
                <td className="df-right df-num" style={{ whiteSpace: "nowrap" }}>{sizeText(f.size)}</td>
                <td className="df-right" style={{ whiteSpace: "nowrap" }}>
                  {f.canRelease && <Button onClick={() => { setKnown(false); setReleasing(f); }}>Release…</Button>}{" "}
                  <Button kind="danger" onClick={() => setDeleting(f)}>Delete</Button>
                </td>
              </tr>))}</tbody>
          </table>
        </div>
      ) : <span className="df-small">Nothing is held right now.</span>) : (decided.length ? (
        <div style={{ overflowX: "auto" }}>
          <table className="df-table cc-no-filter" aria-label="Files released or deleted">
            <thead><tr><th scope="col">File</th><th scope="col">Process</th><th scope="col">Why it was held</th><th scope="col">What was done</th></tr></thead>
            <tbody>{decided.map((f) => (
              <tr key={f.id}>
                <td><b>{f.fileName}</b><div className="df-small">{f.cameIn}, {when(f.at)}</div></td>
                <td>{f.processName ?? <span className="df-muted">No process (the API)</span>}</td>
                <td>{SHORT[f.reason] ?? f.reasonText}</td>
                <td>{f.status === "released" ? <Chip tone="ok">Released</Chip> : <Chip tone="mute">Deleted</Chip>}
                  <div className="df-small">{[f.decidedBy ? "by " + f.decidedBy : "", f.decidedAt ? when(f.decidedAt) : ""].filter(Boolean).join(", ")}
                    {f.documentId && <> · <a href={dfHash() + "review/" + encodeURIComponent(f.documentId)}>open the document</a></>}</div></td>
              </tr>))}</tbody>
          </table>
        </div>
      ) : <span className="df-small">No held file was released or deleted.</span>)}

      <Dialog open={!!releasing} onClose={() => setReleasing(null)} title={`Release ${releasing?.fileName ?? ""}?`} width={500}
        footer={<><Button onClick={() => setReleasing(null)}>Cancel</Button>
          <Button kind="primary" disabled={!known || busy} onClick={() => releasing && act(() => api.releaseHeld!(releasing.id))}>Release</Button></>}>
        <p style={{ margin: 0 }}>It goes to <b>{releasing?.processName ?? "Document Automation"}</b> as it came in, and is read like any other document.
          {releasing?.reason === "macros" ? " Its macros are not run: Document Automation only reads the text." : ""}</p>
        <p className="df-small" style={{ margin: 0 }}>Held because: {releasing?.message}</p>
        <label style={{ display: "flex", gap: 8, alignItems: "flex-start" }}>
          <input type="checkbox" checked={known} onChange={(e) => setKnown(e.target.checked)} style={{ width: 18, height: 18, marginTop: 1 }} />
          <span>I know who sent this file and expected it</span>
        </label>
      </Dialog>
      <Dialog open={!!deleting} onClose={() => setDeleting(null)} title={`Delete ${deleting?.fileName ?? ""}?`} width={480}
        footer={<><Button onClick={() => setDeleting(null)}>Cancel</Button>
          <Button kind="danger" disabled={busy} onClick={() => deleting && act(() => api.deleteHeld!(deleting.id))}>Delete</Button></>}>
        <p style={{ margin: 0 }}>The file is deleted and cannot be brought back. A record of who deleted it, and why it was held, stays.</p>
      </Dialog>
    </div>
  );
}
