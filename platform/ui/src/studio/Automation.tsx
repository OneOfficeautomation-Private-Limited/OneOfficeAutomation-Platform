import { useEffect, useMemo, useRef, useState, type DragEvent, type KeyboardEvent, type MouseEvent, type ReactNode } from "react";
import type { Blueprint, NewItemKind, RepoState, StudioApi, WorkspaceNode } from "../api/client";
import { Button, ChoiceFilter, Dialog, Field, HelpButton, Icon, IconTile, is, keyOf, Menu, choiceText, choicesOf, choiceHas, pointerOf, SidePanel, Splitter, TextInput, Tree, TreeTools, allIds, usePanelSize, usePersistent, type MenuItem, type MenuPoint, type TreeNode } from "../components";
import { AUTOMATION_HELP, PUBLIC_HELP } from "./studioHelp";
import { Analysis, ColumnsDialog, labelText, sizeText, type Column, onPhone } from "./columns";
import { CreateDialog } from "./CreateDialog";
import type { RepoRequest } from "./ControlRoom";
import type { StudioView } from "./CommandMenu";
import { ITEM_TYPES, displayName, typeLabel, type ItemType } from "./itemTypes";
import { PageIntro } from "../shell/PageIntro";
import { FolderReadme, readmeOf } from "./FolderReadme";
import { listTime } from "../components/time";

const VIEW_TITLE: Record<StudioView, [string, (n: WorkspaceNode) => boolean]> = {
  automation: ["Agents", (n) => n.type !== "folder"],
};

/** The top folder's name on both tabs (improvement list 13 Nov 2026, item 2: one name, as Public's). */
export const ROOT = "Agents";
const folderTree = (n: WorkspaceNode): TreeNode => ({ id: n.path, label: n.name, children: (n.children ?? []).filter((c) => c.type === "folder").map(folderTree) });

/** What opens in an editor here: agents and the other items; data files stay as they are. */
const OPENS: WorkspaceNode["type"][] = ["bot", "form", "process", "document", "objects", "skill", "script"];

const everything = (n: WorkspaceNode): WorkspaceNode[] => (n.children ?? []).flatMap((c) => [c, ...everything(c)]);

export function find(n: WorkspaceNode, path: string): WorkspaceNode | null {
  if (n.path === path) return n;
  for (const c of n.children ?? []) { const f = find(c, path); if (f) return f; }
  return null;
}

const parentOf = (path: string) => path.includes("/") ? path.slice(0, path.lastIndexOf("/")) : "";
const PATHS_DRAG = "application/x-ooa-paths";

/** What a found agent matched, in words: "description", "uses Open workbook"... */
const foundBy = (m: string[]) => m.map((x) => x.replace(/^uses [^/]+\/(.+)$/, (_s, a: string) => "uses " + a.replace(/_/g, " "))).join(", ");

/**
 * The Automation page, in order: pick a folder, press Create, choose the type, then name it. The table lists the
 * folder's sub-folders and items; they can be selected (Ctrl+click, Shift+click), opened, renamed, copied, cut and
 * pasted, duplicated, dragged onto a folder to move them, and moved to the trash, from the ⋮ menu, a right-click or
 * the keyboard. A search finds items by name, and agents by their description, id, actions and variables too.
 * Private is the workspace and Public is One CommandCenter agent repository (publicView).
 * Review round 2 (1 Nov 2026), in the console's look: the title with what the page is for on hover and a count, a Type
 * filter, one line per item with its kind's mark, a tick box per item, and Copy, Cut, Duplicate, Rename, Delete and
 * Paste in a bar only while items are ticked or copied (no greyed-out buttons).
 */
/** Each kind's mark, as on Create. */
const markOf = (n: WorkspaceNode) => ITEM_TYPES.find((t) => n.type === "bot" ? t.kind === (n.kind ?? "TaskBot") : t.kind === (n.type === "script" ? (/\.ps1$/i.test(n.name) ? "script-powershell" : "script-python") : n.type));
/** Check-in and check-out from the Private list (1 Nov 2026, Private workspace): each item's status and its actions. */
export type RepoHooks = { states: Record<string, RepoState>; onCheckIn: (paths: string[]) => void; onUndo: (local: string, repoPath: string) => void;
  onRevert: (local: string) => void };
/** What can be checked in: agents, workflows and forms. */
const CHECKS_IN = ["bot", "process", "form"];
export const STATUS: Record<RepoState["status"], [string, string]> = {
  new: ["New", "Not in the repository yet: Check in puts it there, in the same folder."],
  linked: ["In the repository", "A copy of an agent in the repository. Sign in to One CommandCenter to see whether it is checked out."],
  checked_out: ["Checked out", "Checked out to you, unchanged since."],
  checked_out_edited: ["Checked out · edited", "Checked out to you, with changes not checked in yet."],
  checked_in: ["Checked in", "The same as in the repository; not checked out. Check it out on the Public tab to change it."],
  edited: ["Edited, not checked out", "Changed, but not checked out: check it out on the Public tab (your changes are kept), then check it in."],
  cloned: ["Cloned", "A read-only copy of an agent in the repository; it follows the repository. Check it out on the Public tab to change it, or copy it to Private."],
};
/** The Private list's columns after the name; the repository's ones show while signed in to One CommandCenter. */
const COLUMNS: Column[] = [{ key: "type", label: "Type" }, { key: "status", label: "Status" }, { key: "platform", label: "Platform" }, { key: "version", label: "Version" },
  { key: "label", label: "Label" }, { key: "analysis", label: "Code analysis" }, { key: "size", label: "Size" }, { key: "changed", label: "Last modified" },
  { key: "by", label: "Modified by" }];
const FROM_REPO = ["status", "version", "label", "analysis", "by"];
const CLASS: Record<string, string> = { type: "st-col-type", changed: "st-col-changed" };
const KINDS: [string, string][] = [["", "Type: Any"], ["folder", "Folders"], ["bot", "Agents"], ["process", "Workflows"], ["form", "Forms"], ["document", "Document types"], ["skill", "Prompt skills"], ["script", "Scripts"], ["file", "Other files"]];
/** The Agents list's view, kept while the page is away (an agent is open) so closing the agent comes back to it. */
type ListView = { folder: string; expanded: string[]; selected: string[]; kind: string };
const listViews = new WeakMap<object, ListView>();
/** The view of one Studio (one connection to its server). */
export function listViewOf(api: object): ListView {
  let v = listViews.get(api);
  if (!v) { v = { folder: "", expanded: [""], selected: [], kind: "" }; listViews.set(api, v); }
  return v;
}

/**
 * Closing an item (or "Show in the Agents list") comes back to its folder: the folder open, every folder above it
 * opened in the tree, the item selected (item 13).
 */
export function showInList(api: object, path: string) {
  const v = listViewOf(api);
  const parts = path.split("/").filter(Boolean);
  const above = parts.slice(0, -1).map((_, i) => parts.slice(0, i + 1).join("/"));
  v.folder = parts.slice(0, -1).join("/");
  v.expanded = [...new Set(["", ...v.expanded, ...above])];
  v.selected = [path];
}

export function Automation({ api, view, tree, search = "", blueprints = [], publicView, publicCount = "", onPublic, startNew = false, repo, onRepoLink, onOpen, onCreated, onNewFolder, onDelete, onMoved, onChanged, onNotice, onError }:
  { api: StudioApi; view: StudioView; tree: WorkspaceNode; search?: string; blueprints?: Blueprint[]; publicView?: ReactNode; publicCount?: string;
    /** Inside the console's Agents page (fix list 27 Nov, item 3b): its Public tab is the console's own page, so this page shows Private only. */
    onPublic?: () => void; startNew?: boolean; repo?: RepoHooks;
    onRepoLink?: (r: RepoRequest) => void; onOpen: (n: WorkspaceNode) => void;
    onDelete: (nodes: WorkspaceNode[]) => void; onCreated: (kind: NewItemKind, parent: string, name: string, from: Blueprint | null) => Promise<void>;
    onNewFolder: (parent: string) => void; onMoved: (from: string, to: string) => void; onChanged: () => Promise<unknown>;
    onNotice: (text: string) => void; onError: (e: unknown) => void }) {
  // item 13 (21 Nov 2026): the open folder, the open folders in the tree, the selection and the Type filter outlive the
  // page while agents are open, and closing an agent comes back to its folder with it selected
  const listView = listViewOf(api);
  const [folder, setFolderState] = useState(listView.folder);
  const [expanded, setExpandedState] = useState(() => new Set(listView.expanded));
  const setFolder = (f: string) => { listView.folder = f; setFolderState(f); };
  const setExpanded = (e: Set<string> | ((cur: Set<string>) => Set<string>)) => setExpandedState((cur) => {
    const next = typeof e === "function" ? e(cur) : e;
    listView.expanded = [...next];
    return next;
  });
  const [creating, setCreating] = useState<ItemType | null>(null);
  const [createIn, setCreateIn] = useState("");   // the folder a new item goes in: the open folder, or one chosen in the dialog
  const [foldersHidden, setFoldersHidden] = usePersistent("panel.folders.hidden", onPhone());
  const [hiddenCols, setHiddenCols] = usePersistent<string[]>("automation.private.columns.hidden", ["platform", "label", "analysis", "size", "by"]);
  const [choosingCols, setChoosingCols] = useState(false);
  const [foldersWidth, setFoldersWidth] = usePanelSize("folders");
  const foldersPanel = useRef<HTMLElement | null>(null);
  const [selected, setSelectedState] = useState<string[]>(listView.selected);
  const setSelected = (sel: string[] | ((cur: string[]) => string[])) => setSelectedState((cur) => {
    const next = typeof sel === "function" ? sel(cur) : sel;
    listView.selected = next;
    return next;
  });
  const [anchor, setAnchor] = useState<string | null>(null);
  const [clip, setClip] = useState<{ paths: string[]; cut: boolean } | null>(null);
  const [menuFor, setMenuFor] = useState<string | null>(null);
  const [menuAt, setMenuAt] = useState<MenuPoint | null>(null);   // a right-click opens a row's or a folder's menu at the pointer
  const [folderMenu, setFolderMenu] = useState(false);
  const [renaming, setRenaming] = useState<WorkspaceNode | null>(null);
  const uploadInput = useRef<HTMLInputElement | null>(null);
  const uploadTo = useRef("");
  const [found, setFound] = useState<{ path: string; matches: string[] }[]>([]);
  const [kind, setKindState] = useState(listView.kind);   // Type filter
  const setKind = (k: string) => { listView.kind = k; setKindState(k); };
  const [place, setPlace] = usePersistent<"private" | "public">("automation.place", "private");
  // Phase 1.9: a folder's README.md above its list; folded, or switched off, as the person last left it
  const [readmeOn, setReadmeOn] = usePersistent("folder.readme", true);
  const [readmeFolded, setReadmeFolded] = usePersistent("folder.readme.folded", false);
  // the console's Automation page opens this page on its Private tab (../studio/#private; #private/new: Create > Agent), as one Automation page
  // #public/checkout/<agent path>, #public/clone/<path> and #public/copy/<path>: the console agent page's Edit, Clone and Copy to Private
  useEffect(() => {
    const [h, act, ...rest] = location.hash.replace("#", "").split("/");
    if (h !== "private" && h !== "public") return;
    setPlace(h);
    if (h === "private" && act === "new") { setCreateIn(folder); setCreating(ITEM_TYPES.find((t) => t.kind === "TaskBot") ?? null); }
    if (h === "public" && (act === "checkout" || act === "clone" || act === "copy") && rest.length) onRepoLink?.({ act, path: decodeURIComponent(rest.join("/")) });
    history.replaceState(null, "", location.pathname);
  }, []);   // eslint-disable-line react-hooks/exhaustive-deps
  // in the console (#/automation/private/new: Create > New agent on Public), the Create dialog opens at once
  useEffect(() => { if (startNew) { setCreateIn(folder); setCreating(ITEM_TYPES.find((t) => t.kind === "TaskBot") ?? null); } }, [startNew]);   // eslint-disable-line react-hooks/exhaustive-deps
  const isPublic = place === "public" && !!publicView && !search.trim();   // a search looks in the workspace
  const [title, keep] = VIEW_TITLE[view];
  const folderNode = find(tree, folder) ?? tree;
  const folderName = folderNode.path ? folderNode.name : ROOT;
  const readme = readmeOf(folderNode);
  const nodes = useMemo(() => [{ ...folderTree(tree), label: ROOT }], [tree]);
  const q = search.trim().toLowerCase();
  // a search also asks the server, which reads the agents' descriptions, actions and variables
  useEffect(() => {
    if (q.length < 2) { setFound([]); return; }
    const t = setTimeout(() => { api.search(q).then(setFound, () => setFound([])); }, 250);
    return () => clearTimeout(t);
  }, [api, q]);
  // with a search, every matching item in the workspace; otherwise the chosen folder's items. Improvement list 13 Nov 2026,
  // item 2 (option A): the tree chooses the folder, so its sub-folders show once, in the tree, not again as rows
  const rows: { node: WorkspaceNode; why?: string }[] = q
    ? [...everything(tree).filter((n) => keep(n) && n.name.toLowerCase().includes(q) && !found.some((f) => f.path === n.path)).map((node) => ({ node, why: "name" })),
       ...found.flatMap((f) => { const node = find(tree, f.path); return node ? [{ node, why: foundBy(f.matches) }] : []; })]
    : (folderNode.children ?? []).filter((c) => c.type !== "folder" && keep(c)).map((node) => ({ node }));
  const listed = kind ? rows.filter((r) => choiceHas(kind, r.node.type)) : rows;
  const paths = listed.map((r) => r.node.path);
  const chosen = paths.filter((p) => selected.includes(p));
  const chosenNodes = chosen.map((p) => find(tree, p)!).filter(Boolean);
  // a new folder, search or filter clears the selection, but not when the page comes back (the closed agent stays selected)
  const firstView = useRef(true);
  useEffect(() => { if (firstView.current) { firstView.current = false; return; } setSelected([]); setAnchor(null); }, [folder, q, kind]);   // eslint-disable-line react-hooks/exhaustive-deps
  const toggle = (id: string) => setExpanded((s) => { const n = new Set(s); n.has(id) ? n.delete(id) : n.add(id); return n; });
  const openFolder = (path: string) => { setFolder(path); setExpanded((s) => { const n = new Set(s); let p = path; while (p) { n.add(p); p = parentOf(p); } n.add(""); return n; }); };
  const open = (n: WorkspaceNode) => { if (n.type === "folder") openFolder(n.path); else if (OPENS.includes(n.type)) onOpen(n); };

  /** Runs one file operation per path, in order; stops at the first refusal and says why. Then the tree is read again. */
  const each = async (list: string[], op: (path: string) => Promise<string>, done: (made: string[]) => string) => {
    const made: string[] = [];
    try { for (const p of list) made.push(await op(p)); onNotice(done(made)); }
    catch (e) { onError(e); }
    await onChanged();
    return made;
  };
  const count = (n: number) => n + (n === 1 ? " item" : " items");
  const agentCount = (n: number) => n + (n === 1 ? " agent" : " agents");
  const folderCount = (n: number) => n + (n === 1 ? " folder" : " folders");
  const act = {
    copy: (list = chosen) => { if (list.length) { setClip({ paths: list, cut: false }); onNotice("Copied " + count(list.length) + ". Paste them into a folder."); } },
    cut: (list = chosen) => { if (list.length) { setClip({ paths: list, cut: true }); onNotice("Cut " + count(list.length) + ". Paste them into a folder to move them."); } },
    paste: async (to = folder) => {
      if (!clip) return;
      const made = clip.cut
        ? await each(clip.paths, async (p) => { const n = await api.move(p, to); onMoved(p, n); return n; }, (m) => "Moved " + count(m.length) + " to " + (to || "the workspace") + ".")
        : await each(clip.paths, (p) => api.copy(p, to), (m) => "Pasted " + count(m.length) + " into " + (to || "the workspace") + ".");
      if (clip.cut) setClip(null);
      if (to === folder) setSelected(made);
    },
    duplicate: async (list = chosen) => { const made = await each(list, (p) => api.duplicate(p), (m) => "Duplicated " + count(m.length) + "."); setSelected(made); },
    move: async (list: string[], to: string) => {
      const moving = list.filter((p) => parentOf(p) !== to);
      if (moving.length) await each(moving, async (p) => { const n = await api.move(p, to); onMoved(p, n); return n; }, (m) => "Moved " + count(m.length) + " to " + (to || "the workspace") + ".");
    },
    remove: (list = chosenNodes) => { if (list.length) onDelete(list); },
    /** Files from this computer into a folder, as they are (a taken name gets " (2)"). */
    upload: (to: string) => { uploadTo.current = to; uploadInput.current?.click(); },
    /** A file, or a folder as a zip, saved by the browser. */
    download: (path: string) => { const a = document.createElement("a"); a.href = api.downloadUrl(path); a.download = ""; document.body.appendChild(a); a.click(); a.remove(); },
    reveal: async (path: string) => { try { await api.reveal(path); } catch (e) { onError(e); } },
  };
  const uploaded = async (files: FileList | null) => {
    const to = uploadTo.current;
    if (!files?.length) return;
    const made: string[] = [];
    try { for (const f of [...files]) made.push(await api.upload(to, f.name, f)); }
    catch (e) { onError(e); }
    if (made.length) { onNotice("Uploaded " + count(made.length) + " to " + (to || "the workspace") + "."); await onChanged(); setSelected(made); }
    if (uploadInput.current) uploadInput.current.value = "";
  };
  const click = (e: MouseEvent, path: string) => {
    if (e.ctrlKey || e.metaKey) { setSelected(selected.includes(path) ? selected.filter((x) => x !== path) : [...selected, path]); setAnchor(path); }
    else if (e.shiftKey && anchor && paths.includes(anchor)) { const a = paths.indexOf(anchor), b = paths.indexOf(path); setSelected(paths.slice(Math.min(a, b), Math.max(a, b) + 1)); }
    else { setSelected([path]); setAnchor(path); }
  };
  const keys = (e: KeyboardEvent) => {
    if (isPublic || (e.target as HTMLElement).closest("input, textarea, select, [role=menu]")) return;   // the workspace keys do nothing on Public
    const ev = e.nativeEvent;
    if (is(ev, "files.copy")) act.copy();
    else if (is(ev, "files.cut")) act.cut();
    else if (is(ev, "files.paste")) act.paste();
    else if (is(ev, "files.all")) setSelected(paths);
    else if (is(ev, "files.delete")) act.remove();
    else if (is(ev, "files.rename") && chosenNodes.length === 1) setRenaming(chosenNodes[0]);
    else if (is(ev, "files.clear")) setSelected([]);
    else return;
    e.preventDefault();
  };
  const dragPaths = (path: string) => selected.includes(path) ? chosen : [path];
  const dropOn = (to: string, e: DragEvent) => {
    const raw = e.dataTransfer.getData(PATHS_DRAG);
    if (raw) act.move(JSON.parse(raw) as string[], to);
  };
  const statusOf = (n: WorkspaceNode) => repo?.states[n.path]?.status ?? (CHECKS_IN.includes(n.type) ? "new" : null);
  const cols = COLUMNS.filter((c) => !hiddenCols.includes(c.key) && (!!repo || !FROM_REPO.includes(c.key)));
  /** A column's value for an item; the repository's facts come from its linked copy (empty for new items). */
  const cell = (key: string, n: WorkspaceNode, why?: string): ReactNode => {
    const st = repo?.states[n.path], s = statusOf(n);
    switch (key) {
      case "type": return n.type === "folder" ? "Folder" : typeLabel(n);
      case "status": return s && <span className={"st-pill st-status is-" + s} title={STATUS[s][1]}>{STATUS[s][0]}</span>;
      case "platform": return n.platform ?? "";
      case "version": return st?.latest_version ? "v" + st.latest_version + (st.production_version === st.latest_version ? " · live" : "") : "";
      case "label": return labelText(st?.labels);
      case "analysis": return <Analysis found={st?.analysis} />;
      case "size": return n.type === "folder" ? "" : sizeText(n.size);
      case "changed": return q ? why : listTime(n.modified);
      case "by": return s === "new" || s === "edited" || s === "checked_out_edited" ? "You" : st?.updated_by ?? "";
      default: return "";
    }
  };
  // RU-061: an edited copy of an agent nobody has checked out checks in too (Studio checks it out on the way, when the
  // copy is still based on the repository's latest version)
  const canCheckIn = (n: WorkspaceNode | null) => !!n && !!repo && CHECKS_IN.includes(n.type) && (["new", "checked_out", "checked_out_edited"].includes(statusOf(n) ?? "")
    || (statusOf(n) === "edited" && !repo.states[n.path]?.locked_by));
  /** RU-036: what checks in for these paths: the items themselves, and for a folder every item in it (sub-folders too) that can. */
  const checkInList = (paths: string[]) => [...new Set(paths.flatMap((p) => {
    const n = p === "" ? tree : find(tree, p);
    return !n ? [] : n.type === "folder" ? everything(n).filter(canCheckIn).map((c) => c.path) : canCheckIn(n) ? [n.path] : [];
  }))];
  const rowMenu = (n: WorkspaceNode): MenuItem[] => {
    const many = selected.includes(n.path) && chosen.length > 1;
    const list = many ? chosen : [n.path];
    const items: MenuItem[] = [];
    if (!many && (n.type === "folder" || OPENS.includes(n.type))) items.push({ key: "open", label: "Open", onSelect: () => open(n) });
    if (!many) items.push({ key: "rename", label: "Rename…", shortcut: keyOf("files.rename"), onSelect: () => setRenaming(n) });
    // the repository: Check in (any number at once, folders too: RU-036), Undo check-out and Revert edits, as in the Private workspace
    const st = repo?.states[n.path];
    const sending = checkInList(list);
    if (repo && sending.length) items.push({ key: "checkin", separatorBefore: true, onSelect: () => repo.onCheckIn(sending),
      label: many ? "Check in " + count(sending.length) + "…" : n.type === "folder" ? "Check in folder (" + count(sending.length) + ")…" : "Check in…" });
    if (repo && !many && st?.status.startsWith("checked_out")) items.push({ key: "undo", label: "Undo check-out…", onSelect: () => repo.onUndo(n.path, st.path) });
    if (repo && !many && st?.status === "checked_out_edited") items.push({ key: "revert", label: "Revert edits…", onSelect: () => repo.onRevert(n.path) });
    items.push(
      { key: "dup", label: "Duplicate", onSelect: () => act.duplicate(list) },
      { key: "copy", label: "Copy", shortcut: keyOf("files.copy"), separatorBefore: true, onSelect: () => act.copy(list) },
      { key: "cut", label: "Cut", shortcut: keyOf("files.cut"), onSelect: () => act.cut(list) },
    );
    if (!many && n.type === "folder") {
      if (clip) items.push({ key: "paste", label: "Paste into this folder", description: count(clip.paths.length) + (clip.cut ? " cut" : " copied"), onSelect: () => act.paste(n.path) });
      items.push({ key: "folder", label: "New folder in it", separatorBefore: true, onSelect: () => onNewFolder(n.path) });
      items.push({ key: "upload", label: "Upload files…", description: "From this computer into this folder", onSelect: () => act.upload(n.path) });
    }
    if (!many) items.push(
      { key: "download", label: n.type === "folder" ? "Download as zip" : "Download", separatorBefore: n.type !== "folder", onSelect: () => act.download(n.path) },
      { key: "reveal", label: "Show in File Explorer", onSelect: () => act.reveal(n.path) });
    items.push({ key: "delete", label: many ? "Delete " + list.length + " items" : "Delete", shortcut: keyOf("files.delete"), separatorBefore: true,
      onSelect: () => act.remove(list.map((p) => find(tree, p)!).filter(Boolean)) });
    return items;
  };
  /** A folder's menu: in the pane's header (the chosen folder), and on each folder in the tree (that folder). */
  const folderItemsFor = (path: string): MenuItem[] => {
    const node = find(tree, path) ?? tree;
    return [
      { key: "new", label: "New folder in it", onSelect: () => onNewFolder(path) },
      { key: "upload", label: "Upload files…", description: "From this computer into this folder", onSelect: () => act.upload(path) },
      { key: "download", label: "Download as zip", onSelect: () => act.download(path) },
      { key: "reveal", label: "Show in File Explorer", onSelect: () => act.reveal(path) },
      // RU-036: a whole folder (sub-folders too) checks in at once
      ...(repo && checkInList([path]).length ? [{ key: "checkin", label: "Check in folder (" + count(checkInList([path]).length) + ")…", separatorBefore: true,
        onSelect: () => repo.onCheckIn(checkInList([path])) }] : []),
      ...(clip ? [{ key: "paste", label: "Paste here", description: count(clip.paths.length) + (clip.cut ? " cut" : " copied"), onSelect: () => { act.paste(path); } }] : []),
      ...(path ? [
        { key: "rename", label: "Rename…", shortcut: keyOf("files.rename"), onSelect: () => setRenaming(node) },
        { key: "copy", label: "Copy", separatorBefore: true, onSelect: () => act.copy([path]) },
        { key: "cut", label: "Cut", onSelect: () => act.cut([path]) },
        { key: "dup", label: "Duplicate", onSelect: () => act.duplicate([path]) },
        { key: "delete", label: "Delete", separatorBefore: true, onSelect: () => onDelete([node]) },
      ] : []),
    ];
  };
  const folderItems = folderItemsFor(folder);
  const [treeMenu, setTreeMenu] = useState<string | null>(null);   // the folder whose ⋮ in the tree is open

  return (
    <section className="st-page" aria-labelledby="st-page-title" onKeyDown={keys}>
      <input ref={uploadInput} type="file" multiple hidden aria-label="Files to upload" onChange={(e) => uploaded(e.target.files)} />
      {/* fix list 27 Nov, item 3b: the console's header and tabs (Agents, Help, intro, the count line, Manage ▾ and Create ▾,
          one tab row), so Public and Private look the same in the console and in Studio */}
      <header className="cc-list-head st-agents-head">
        <h1 id="st-page-title">{title}</h1>
        <HelpButton topic={isPublic ? PUBLIC_HELP : AUTOMATION_HELP} /><PageIntro k={isPublic ? "studio:agents-public" : "studio:agents-private"} />
        {!isPublic && <span className="cc-list-count">{q ? count(rows.length) + " matching “" + search.trim() + "” in the whole workspace"
          : agentCount(everything(tree).filter((n) => n.type === "bot").length) + " · " + folderCount(everything(tree).filter((n) => n.type === "folder").length) + " in your workspace"}</span>}
        {isPublic && publicCount && <span className="cc-list-count">{publicCount}</span>}
        <span className="ov-fill" />
        {!isPublic && <>
          {/* 14 Nov usability round, item 16 kept: New folder and Upload one click from the page, now in Manage ▾ as the console's */}
          <Menu label="Manage" align="end" title={"Manage " + folderName}
            trigger={<button type="button" className="ui-btn ui-btn-secondary" aria-label="Manage">Manage ▾</button>}
            items={[{ key: "folder", label: "New folder", description: "In " + folderName, onSelect: () => onNewFolder(folder) },
              { key: "upload", label: "Upload", description: "Files from this computer into " + folderName, onSelect: () => act.upload(folder) }]} />
          <Menu label="Create" align="end" title={"Create in " + folderName}
            trigger={<button type="button" className="ui-btn ui-btn-primary" aria-label="Create">Create ▾</button>}
            items={ITEM_TYPES.map((t) => ({ key: t.kind, label: t.name, description: t.description, icon: <IconTile name={t.icon} color={t.color} size={28} />,
              onSelect: () => { setCreateIn(folder); setCreating(t); } }))} />
        </>}
      </header>
      {(publicView || onPublic) && <div className="ov-tabs cc-ins-tabs" role="tablist" aria-label="Where">
        {([["public", "Public", "One CommandCenter agent repository: agents checked in, to run"], ["private", "Private", "Your workspace on this computer: build and test"]] as const).map(([k, t, tip]) =>
          <button key={k} type="button" role="tab" className="ov-tab" aria-selected={(k === "public") === isPublic} title={tip}
            onClick={() => k === "public" && onPublic ? onPublic() : setPlace(k)}>{t}</button>)}
      </div>}
      {isPublic ? publicView : <div className="st-page-body">
        <SidePanel title="Folders" side="left" collapsed={foldersHidden} onToggle={() => setFoldersHidden(!foldersHidden)} className="st-folders"
          style={foldersWidth ? { flex: `0 0 ${foldersWidth}px` } : undefined} panelRef={(el) => { foldersPanel.current = el; }}
          actions={<>
            <button type="button" className="ui-panel-toggle" aria-label={"New folder in " + folderName} title={"New folder in " + folderName}
              onClick={() => onNewFolder(folder)}><Icon name="plus" size={14} stroke={2.6} /></button>
            <TreeTools onExpandAll={() => setExpanded(allIds(nodes))} onCollapseAll={() => setExpanded(new Set([""]))} />
            <Menu label={"Folder " + folderName + " menu"} title={folderName} items={folderItems} open={folderMenu} onOpenChange={setFolderMenu}
              trigger={<button type="button" className="ui-panel-toggle" aria-label={"Folder actions for " + folderName} title="Folder actions (right-click a folder)">
                <Icon name="more" size={14} stroke={3} /></button>} />
          </>}>
          <div className="st-folders-tree"><Tree label="Folders" nodes={nodes} selected={folder} expanded={expanded} onSelect={openFolder} onToggle={toggle}
            onMenu={(id, e) => { setMenuAt(pointerOf(e)); setTreeMenu(id); }}
            renderActions={(n) => <Menu label={"Folder " + (n.id ? n.label : ROOT) + " menu"} title={n.id ? n.label : ROOT} items={folderItemsFor(n.id)}
              open={treeMenu === n.id} at={menuAt} onOpenChange={(o) => { if (o) setMenuAt(null); setTreeMenu(o ? n.id : null); }}
              trigger={<button type="button" className="ui-tree-more" aria-label={"Actions for folder " + (n.id ? n.label : ROOT)} title="Folder actions (right-click)">
                <Icon name="more" size={14} stroke={3} /></button>} />}
            canDrag={(id) => id !== ""} onDragStart={(id, e) => { e.dataTransfer.setData(PATHS_DRAG, JSON.stringify([id])); e.dataTransfer.effectAllowed = "move"; }}
            onDrop={dropOn}
            renderIcon={(_, sel) => <span style={{ color: sel ? "#ffffff" : "#a16207", display: "inline-flex" }}>
              <svg width="15" height="15" viewBox="0 0 24 24" aria-hidden="true" fill={sel ? "#ffffff" : "#f5c451"} stroke="currentColor" strokeWidth="1.8"><path d="M3 7h6l2 2h10v10H3z" /></svg></span>} /></div>
        </SidePanel>
        {!foldersHidden && <Splitter label="Resize the folders panel" axis="x" grow={1} value={foldersWidth} min={180} max={520}
          measure={() => foldersPanel.current?.getBoundingClientRect().width ?? 260} onChange={setFoldersWidth} />}
        <div className="st-items">
          {readme && readmeOn && !q && <FolderReadme api={api} file={readme} folded={readmeFolded} onFold={setReadmeFolded} onHide={() => setReadmeOn(false)} />}
          <div className="st-items-tools" role="group" aria-label="List tools">
            <span className="st-items-count" aria-live="polite">{listed.length === rows.length ? count(rows.length) : listed.length + " of " + count(rows.length)}</span>
            <ChoiceFilter label="Type" value={choicesOf(kind)} onChange={(v) => setKind(choiceText(v))} options={KINDS.slice(1).map(([value, label]) => ({ value, label }))} />
            <span className="st-items-fill" />
            {readme && !q && <label className="cc-switch st-readme-switch" title="Show the folder's README.md above its list">
              <input type="checkbox" role="switch" aria-label="Show the folder README" checked={readmeOn} onChange={(e) => setReadmeOn(e.target.checked)} />
              <span className="cc-switch-track" aria-hidden="true" />README</label>}
            <Button kind="plain" onClick={() => setChoosingCols(true)}>Columns</Button>
            <button type="button" className="ui-icon-btn" aria-label="Refresh" title="Refresh" onClick={() => { onChanged(); }}><Icon name="loop" size={15} /></button>
          </div>
          {(chosen.length > 0 || (clip && !q)) && <div role="toolbar" aria-label="Selected items" className="st-items-bar is-chosen">
            <strong className="st-items-count">{chosen.length ? chosen.length + " selected" : count(clip!.paths.length) + (clip!.cut ? " cut" : " copied")}</strong>
            {chosen.length > 0 && <>
              <Button kind="plain" onClick={() => act.copy()} title={keyOf("files.copy")}>Copy</Button>
              <Button kind="plain" onClick={() => act.cut()} title={keyOf("files.cut")}>Cut</Button>
              <Button kind="plain" onClick={() => act.duplicate()}>Duplicate</Button>
              {/* RU-036: any number at once; a ticked folder brings what is in it */}
              {repo && checkInList(chosen).length > 0 && <Button kind="plain" onClick={() => repo.onCheckIn(checkInList(chosen))}
                title={"Check in " + count(checkInList(chosen).length) + " to One CommandCenter agent repository"}>Check in…</Button>}
              {chosenNodes.length === 1 && <Button kind="plain" onClick={() => setRenaming(chosenNodes[0])} title="F2">Rename</Button>}
              <Button kind="plain" icon="trash" onClick={() => act.remove()} title="Delete">Delete…</Button>
            </>}
            {clip && !q && <Button kind="plain" onClick={() => act.paste()} title={keyOf("files.paste")}>{"Paste " + count(clip.paths.length) + " here"}</Button>}
            <span className="st-items-fill" />
            {chosen.length > 0 ? <Button kind="plain" onClick={() => setSelected([])}>Clear selection</Button> : <Button kind="plain" onClick={() => setClip(null)}>Cancel</Button>}
          </div>}
          <table className="st-table">
            <thead><tr><th scope="col" className="st-tick"><input type="checkbox" aria-label="Select all" checked={paths.length > 0 && paths.every((p) => selected.includes(p))}
              onChange={(e) => setSelected(e.target.checked ? paths : [])} /></th><th scope="col">Name</th>{cols.map((c) => <th key={c.key} scope="col" className={CLASS[c.key]}>{c.key === "changed" && q ? "Found by" : c.label}</th>)}<th scope="col"><span className="st-sr">Actions</span></th></tr></thead>
            <tbody>
              {listed.map(({ node: n, why }) => {
                const isSel = selected.includes(n.path);
                return (
                  <tr key={n.path} className={isSel ? "is-selected" : ""} aria-selected={isSel} onClick={(e) => click(e, n.path)} onDoubleClick={() => open(n)}
                    onContextMenu={(e) => { e.preventDefault(); if (!isSel) { setSelected([n.path]); setAnchor(n.path); } setMenuAt(pointerOf(e)); setMenuFor(n.path); }}
                    draggable onDragStart={(e) => { e.dataTransfer.setData(PATHS_DRAG, JSON.stringify(dragPaths(n.path))); e.dataTransfer.effectAllowed = "move"; }}
                    onDragOver={n.type === "folder" ? (e) => e.preventDefault() : undefined} onDrop={n.type === "folder" ? (e) => { e.preventDefault(); dropOn(n.path, e); } : undefined}>
                    <td className="st-tick" onClick={(e) => e.stopPropagation()}><input type="checkbox" aria-label={"Select " + displayName(n)} checked={isSel}
                      onChange={(e) => { setSelected(e.target.checked ? [...selected, n.path] : selected.filter((x) => x !== n.path)); setAnchor(n.path); }} /></td>
                    <td><span className="st-name">{n.type === "folder"
                      ? <svg width="16" height="16" viewBox="0 0 24 24" aria-hidden="true" fill="#f5c451" stroke="#a16207" strokeWidth="1.8"><path d="M3 7h6l2 2h10v10H3z" /></svg>
                      : markOf(n) ? <IconTile name={markOf(n)!.icon} color={markOf(n)!.color} size={18} /> : <Icon name="doc" size={16} />}
                      {n.type === "folder"
                      ? <button type="button" className="st-link st-folder-link" onClick={(e) => { e.stopPropagation(); openFolder(n.path); }}>{n.name}</button>
                      : OPENS.includes(n.type)
                      ? <button type="button" className="st-link" onClick={(e) => { if (!e.ctrlKey && !e.metaKey && !e.shiftKey) { e.stopPropagation(); onOpen(n); } }}>{displayName(n)}</button>
                      : <span>{displayName(n)}</span>}</span>
                      {q && <div className="st-item-path">{parentOf(n.path) || ROOT}</div>}</td>
                    {cols.map((c) => <td key={c.key} className={CLASS[c.key]}>{cell(c.key, n, why)}</td>)}
                    <td className="st-row-actions" onClick={(e) => e.stopPropagation()}>
                      <Menu label={displayName(n) + " menu"} items={rowMenu(n)} open={menuFor === n.path} at={menuAt}
                        onOpenChange={(o) => { if (o && !isSel) { setSelected([n.path]); setAnchor(n.path); } if (o) setMenuAt(null); setMenuFor(o ? n.path : null); }}
                        trigger={<button type="button" className="ui-icon-btn st-row-more" aria-label={"Actions for " + displayName(n)} title="Actions (right-click)"><Icon name="more" size={16} stroke={3} /></button>} />
                    </td>
                  </tr>
                );
              })}
              {!listed.length && <tr><td colSpan={cols.length + 3} className="st-empty">{q || kind ? "Nothing matches." : "Nothing here yet. Press Create to make the first one in this folder."}</td></tr>}
            </tbody>
          </table>
        </div>
      </div>}
      {choosingCols && <ColumnsDialog columns={COLUMNS.filter((c) => !!repo || !FROM_REPO.includes(c.key))} hidden={hiddenCols} onChange={setHiddenCols}
        onClose={() => setChoosingCols(false)} />}
      <CreateDialog type={creating} folderPath={createIn} folders={everything(tree).filter((n) => n.type === "folder").map((n) => n.path)} blueprints={blueprints}
        onClose={() => setCreating(null)} onChangeFolder={setCreateIn}
        onCreate={async (kind, name, from) => { await onCreated(kind, createIn, name, from); setCreating(null); }} />
      {renaming && <RenameDialog node={renaming} onClose={() => setRenaming(null)} onRename={async (name) => {
        try {
          const to = await api.rename(renaming.path, name);
          onMoved(renaming.path, to);
          if (folder === renaming.path || folder.startsWith(renaming.path + "/")) setFolder(to + folder.slice(renaming.path.length));
          setSelected([to]); setRenaming(null);
          onNotice("Renamed to " + to.split("/").pop() + ".");
          await onChanged();
        } catch (e) { onError(e); }
      }} />}
    </section>
  );
}

/** Rename a file or folder: the name without its type ending, which is kept (Invoice stays an agent, form or workflow). */
function RenameDialog({ node, onClose, onRename }: { node: WorkspaceNode; onClose: () => void; onRename: (name: string) => Promise<void> }) {
  const [name, setName] = useState(node.type === "folder" ? node.name : displayName(node));
  const what = node.type === "folder" ? "folder" : typeLabel(node).toLowerCase();
  return (
    <Dialog open onClose={onClose} title={"Rename " + (node.type === "folder" ? node.name : displayName(node))} width={480}
      footer={<><Button kind="secondary" onClick={onClose}>Cancel</Button><span className="st-bar-fill" />
        <Button kind="primary" onClick={() => onRename(name.trim())} disabled={!name.trim()}>Rename</Button></>}>
      <form className="st-form" onSubmit={(e) => { e.preventDefault(); if (name.trim()) onRename(name.trim()); }}>
        <Field label="New name" hint={node.type === "folder" ? "Open agents in it follow the folder." : "It stays " + (/^[aeiou]/.test(what) ? "an " : "a ") + what + "; an open tab follows it."}>{(id) =>
          <TextInput id={id} value={name} onChange={(e) => setName(e.target.value)} />}</Field>
        <button type="submit" hidden />
      </form>
    </Dialog>
  );
}
