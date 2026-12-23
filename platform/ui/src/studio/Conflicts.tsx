import { useState } from "react";
import { Button, Dialog } from "../components";
import type { Flow, PackageManifest } from "../api/client";
import { CompareDialog, whenText } from "./DraftViews";

/** A save that was refused because the file changed since it was opened: what is there now, and its hash. */
export type SaveConflict = { path: string; name: string; theirs: Flow | string; hash?: string };
/** A check-in that was refused because the repository has a newer version than the copy was made from. */
export type VersionConflict = { path: string; name: string; version: number; author?: string; created?: string; note?: string;
  theirs: Flow | string; mine: Flow | string; comment: string; live: boolean };

export function SaveConflictDialog({ conflict, mine, packages, onMine, onTheirs, onClose }: {
  conflict: SaveConflict; mine: Flow | string; packages: PackageManifest[]; onMine: () => void; onTheirs: () => void; onClose: () => void;
}) {
  const [compare, setCompare] = useState(false);
  return <>
    <Dialog open onClose={onClose} title={conflict.name + " was changed somewhere else"} width={560}
      footer={<><Button kind="secondary" onClick={onClose}>Cancel</Button><Button kind="secondary" onClick={() => setCompare(true)}>Compare</Button>
        <Button kind="secondary" onClick={onTheirs}>Take theirs</Button><Button kind="primary" onClick={onMine}>Keep mine</Button></>}>
      <div className="st-ask"><p>Its file changed after you opened it: in another window, by a coding assistant, or in a shared folder. Nothing is saved yet.</p>
      <ul><li><strong>Keep mine</strong> saves your version.</li><li><strong>Take theirs</strong> loads the other version here.</li></ul>
      <p>The one you do not choose stays under Earlier saves.</p></div>
    </Dialog>
    {compare && <CompareDialog title={"The two versions of " + conflict.name} a={conflict.theirs} b={mine} labels={["Theirs", "Mine"]} packages={packages} onClose={() => setCompare(false)} />}
  </>;
}

export function VersionConflictDialog({ conflict, packages, onReplace, onClose }: {
  conflict: VersionConflict; packages: PackageManifest[]; onReplace: () => Promise<void>; onClose: () => void;
}) {
  const [compare, setCompare] = useState(false);
  const [busy, setBusy] = useState(false);
  const { name, version, author, created, note } = conflict;
  return <>
    <Dialog open onClose={onClose} title={name + " has a newer version"} width={580}
      footer={<><Button kind="secondary" onClick={onClose} disabled={busy}>Cancel</Button><Button kind="secondary" onClick={() => setCompare(true)} disabled={busy}>Compare</Button>
        <Button kind="danger" disabled={busy} onClick={() => { setBusy(true); onReplace().finally(() => setBusy(false)); }}>{busy ? "Checking in…" : `Replace version ${version} with mine`}</Button></>}>
      <div className="st-ask"><p>Version {version} was checked in{author ? " by " + author : ""}{created ? ", " + whenText(created) : ""}{note ? `: “${note}”` : ""}. Your copy was made from an earlier version, so it does not have those changes. Nothing is checked in yet.</p>
      <p>To keep both, cancel, add the changes of version {version} to your copy, then check in again and replace it. Version {version} stays in the version history either way.</p></div>
    </Dialog>
    {compare && <CompareDialog title={`Version ${version} and your copy of ${name}`} a={conflict.theirs} b={conflict.mine} labels={["Version " + version, "Mine"]} packages={packages} onClose={() => setCompare(false)} />}
  </>;
}
