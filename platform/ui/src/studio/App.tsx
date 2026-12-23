import { Fragment, useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  type CrStatus, StudioApi, type AgentSummary, type Blueprint, type Breakpoint, type DebugCommand, type DebugState, type ModelConnections, type Flow, type FlowStep, type NewItemKind, type PackageManifest, type Problem, type RepoState, type RunOptions, type RunWindowSize, type StudioInfo, type WhatsNewEntry, type WorkspaceNode, errorText, runErrorText,
  ApiFailure,
} from "../api/client";
import { AgentInputs, Button, CommandPalette, Dialog, PageError, PageRetry, Field, HelpPanel, HelpProvider, Icon, Menu, pointerOf, Notice, ShortcutsDialog, TextInput, inTextField, is, keyOf, offeredCommands, shortcutCommands, uniqueCommands, usePersistent, type PaletteCommand, type Shortcut, withKey, type MenuPoint, type VaultRef, reportMinor, MinorNotices, useFullTextOnHover, changeOutline, diffFlows, firstOutline, type DiffFlow } from "../components";
import { Automation, find as findNode, showInList, STATUS as FILE_STATUS } from "./Automation";
import { FileProperties } from "./FileProperties";
import { CheckInDialog, CopyToPrivate, PublicRepository, webAddress, type CheckInDep, type RepoRequest } from "./ControlRoom";
import type { CompareHost } from "./VersionCompare";
import type { OpenTabsHost } from "./RenameCallers";
import { DocumentEditor, FormEditor, SkillEditor, TextEditor } from "./ItemEditors";
import { modulePart } from "../modules/pages";

/** The orchestration module's workflow editor (review round, 26 Nov 2026), when the module is installed. */
// eslint-disable-next-line @typescript-eslint/no-explicit-any
const WorkflowEditorPart = modulePart<any>("workflow-editor");
import { ObjectRepositoryEditor } from "./ObjectRepository";
import { displayName } from "./itemTypes";
import { CommandMenu, type StudioView } from "./CommandMenu";
import { ActionsPanel, AgentView, SHOW_PROBLEMS_EVENT, type StepsClipboard } from "./Editor";
import { StatusBar } from "./StatusBar";
import { UpdateNotice } from "./UpdateNotice";
import { useDrafts } from "./useDrafts";
import { DraftOffer, DraftsStrip, EarlierSaves, EarlierSavesButton, whenText } from "./DraftViews";
import { setLeaveGuard } from "../shell/leaveGuard";
import { useFileChanges } from "./useFileChanges";
import { TriggersOf } from "./TriggersPanel";
import { SaveConflictDialog, VersionConflictDialog, type SaveConflict, type VersionConflict } from "./Conflicts";
import { addStep, innerLists, insertAt, insertOrAdd, locateAny, newStep, pasteSteps, spotFor, swapSubflow, type Clip, type Part, type Place } from "./flowEdit";
import { SnippetsPanel } from "./Snippets";
import { isFinished, type LiveRun } from "./RunPanel";
import { breakpointsOf, compact, toggleBreakpoint as toggleBreakpointIn, withBreakpoints } from "./breakpoints";
import { DebugSettingsMenu, debugRunOptions, useDebugSettings } from "./DebugSettings";
import { aiAgentTemplate, isAiAgent } from "./aiAgent";
import { AiAgentEditor } from "./AiAgentEditor";
import { ConnectionWizard } from "./ConnectionWizard";
import { agentRows, allInstalled, describeAction } from "./toolkits";
import type { Captured } from "./capture";
import { oneStep, runOnce } from "./runOnce";
import { TopBrand } from "../shell/TopBrand";
import { helpLinks, loadHelpConfig } from "../shell/helpCatalogue";
import { HelpLinks } from "../shell/HelpLinks";
import { MENU_GROUPS, MENU_SECTIONS } from "../shell/menu";
import { upgradeRefs } from "./variables";
import { PathBrowse, isFolderField } from "./FieldKinds";
import { WhatsNewDialog, hasUnseen, newestFirst } from "./WhatsNew";

/**
 * One open agent: the flow being edited, the last saved copy (to know about unsaved changes), undo and redo
 * history, the selected step, what the last save's check found and its run. Its breakpoints are in the flow's ui block
 * (Phase 2.5), so they are saved with it; Undo and Redo leave them as they are.
 */
type AgentTab = {
  kind: "agent"; path: string; name: string; flow: Flow; saved: string; past: Flow[]; future: Flow[]; selected: string[]; problems: Problem[]; checked: boolean;
  run: LiveRun | null;
  /** The subflow whose steps are shown and edited; none (the default) for the main steps. */
  list?: string | null;
  /** Opened from a Run agent step: the way back, parent by parent (breadcrumb). */
  trail?: Trail[];
  /** Reopened at start (Phase 1.10): read-only until the toolkits are loaded and its check is back. */
  loading?: boolean;
  /** Its check at start is still running. */
  checking?: boolean;
};
type Trail = { path: string; name: string; stepId: string; line: number };
/** One open form, workflow, document type, Prompt Skill or script: its text, the saved text, and undo and redo history. */
type ItemTab = { kind: "item"; path: string; name: string; itemType: WorkspaceNode["type"]; text: string; saved: string; past: string[]; future: string[]; loading?: boolean };
type OpenTab = AgentTab | ItemTab;
const MAX_TABS = 10;
const MAX_UNDO = 100;
const EDITABLE: WorkspaceNode["type"][] = ["form", "process", "document", "objects", "skill", "script"];
const isDirty = (t: OpenTab) => t.kind === "agent" ? JSON.stringify(t.flow) !== t.saved : t.text !== t.saved;
const SCRIPT_LANGUAGE: Record<string, string> = { py: "Python script", ps1: "PowerShell script", vbs: "VBScript", js: "JavaScript" };
/** The Scripts toolkit action that runs each kind of script file. */
const SCRIPT_ACTION: Record<string, { action: string; name: string }> = { py: { action: "ooa.script/run_python", name: "Run Python" },
  ps1: { action: "ooa.script/run_powershell", name: "Run PowerShell" }, vbs: { action: "ooa.script/run_vbscript", name: "Run VBScript" }, js: { action: "ooa.script/run_javascript", name: "Run JavaScript" } };

/** The new Studio (docs/architecture/12-ui-redesign.md): One CommandCenter menu, Automation page, agents in tabs. */
/** Which tab of the Agents page is open (Automation.tsx keeps it), for the help panel's links. */
function agentsTab(): "public" | "private" {
  try { return localStorage.getItem("ooa.studio.automation.place") === '"public"' ? "public" : "private"; } catch { return "private"; }
}

/**
 * Studio inside the console's Agents page, Private tab (fix list 27 Nov, item 3b, option P1): when Studio runs on the same
 * computer as One CommandCenter, its workspace shows in the console's own frame, with no reload. Without a top bar or a
 * menu of its own: the console's are used, the editor's name and Save / Run / Check in sit in a bar above the open
 * items, and the console's menu folds while something is open (onEditing). On another computer Studio runs on its own.
 */
export type Embedded = { onPublic: () => void; onEditing: (open: boolean) => void; startNew?: boolean; request?: RepoRequest };

export function App({ api: given, embedded }: { api?: StudioApi; embedded?: Embedded }) {
  // one client for the life of the page: a new one on every render would reload the data in a loop
  const [api] = useState(() => given ?? new StudioApi());
  const vaultList = useCallback(() => api.crCredentials().then((r) => r.connected ? r.credentials : Promise.reject(new Error("not connected"))), [api]);   // typed when not connected
  const [info, setInfo] = useState<StudioInfo | null>(null);
  useEffect(() => { loadHelpConfig(); }, []);   // where Docs and Video point (round 3, item 6); Studio on its own keeps the built-in addresses
  const [tree, setTree] = useState<WorkspaceNode | null>(null);
  const [packages, setPackages] = useState<PackageManifest[]>([]);
  const [clipboard, setClipboard] = useState<StepsClipboard | null>(null);   // copied steps, for every open agent
  const [blueprints, setBlueprints] = useState<Blueprint[]>([]);
  const [view, setView] = useState<StudioView>("automation");
  const [tabs, setTabs] = useState<OpenTab[]>([]);
  const [active, setActive] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  useFullTextOnHover();   // cut-off text shows in full on hover (13 Nov 2026, item 11)
  const [newFolderIn, setNewFolderIn] = useState<string | null>(null);
  const [closing, setClosing] = useState<string | null>(null);   // a tab with unsaved changes being closed
  const [search, setSearch] = useState("");
  const [asking, setAsking] = useState<{ path: string; debug: boolean; from?: RunOptions } | null>(null);   // the run dialog, for an agent with inputs
  const [deleting, setDeleting] = useState<WorkspaceNode[] | null>(null);   // items or folders waiting for "Move to trash"
  const [agents, setAgents] = useState<AgentSummary[]>([]);   // for AI agents' tools
  const [connections, setConnections] = useState<ModelConnections | null>(null);
  const [wizard, setWizard] = useState(false);
  const [asSteps, setAsSteps] = useState<string[]>([]);
  const [cr, setCr] = useState<CrStatus>({ connected: false });   // One CommandCenter sign-in, for the Public tab and Check in
  // RU-008: the console's pages open where Studio is signed in (Agents > Public), not only when they run together, so
  // after a reload "connected as admin" unlocks Document Automation, Apps, AI building blocks and Ideas in the menu
  const consoleAt = info?.controlRoom ?? (cr.connected && cr.url ? webAddress(cr.url) ?? null : null);
  const [checkingIn, setCheckingIn] = useState<string[] | null>(null);   // the items being checked in (the open agent, or ticked items)
  const [repoStates, setRepoStates] = useState<Record<string, RepoState>>({});   // each private copy's state against the repository
  const repoStatesRef = useRef(repoStates);   // isClone: the open agent is a read-only clone (item 21)
  repoStatesRef.current = repoStates;
  const [undoing, setUndoing] = useState<{ local: string; repoPath: string } | null>(null);
  const [reverting, setReverting] = useState<string | null>(null);
  const [checkInDeps, setCheckInDeps] = useState<CheckInDep[]>([]);   // the agents one checked-in agent runs, for the review
  const [simple, setSimple] = usePersistent("mode.simple", false);   // Simple mode for business users (G47)
  // the run window on the desktop while an agent runs (item 1, 21 Nov 2026): chosen beside Run, kept for the next runs
  const [runWindow, setRunWindow] = usePersistent<"hidden" | RunWindowSize>("run.window", "medium");
  const [debugSettings, setDebugSettings] = useDebugSettings();   // Phase 2.7, on the ▾ beside Debug
  const [showKeys, setShowKeys] = useState(false);
  // the command palette (Phase 1.1): open or not, and where the focus was, so a key it runs acts there
  const [palette, setPalette] = useState(false);
  const paletteFrom = useRef<Element | null>(null);
  // Help > What's new (Phase 1.9): the entries Studio carries, the newest date the person has seen, and the dialog
  // (open with the date seen before it opened, so its entries still say New)
  const [news, setNews] = useState<WhatsNewEntry[]>([]);
  const [newsSeen, setNewsSeen] = usePersistent("whatsnew.seen", "");
  const [newsFrom, setNewsFrom] = useState<string | null>(null);
  const openNews = () => { setNewsFrom(newsSeen); const top = newestFirst(news)[0]?.date; if (top && top > newsSeen) setNewsSeen(top); };
  const [askTrigger, setAskTrigger] = useState<{ kind: string; n: number } | null>(null);   // a workspace trigger picked in the command list   // AI agents shown as plain steps instead of in the AI agent editor

  const fail = (e: unknown) => setError(errorText(e));
  // Phase 1.10: the first load shows skeleton rows; when it fails, the main area says why and offers Retry (a later
  // reload that fails keeps the list and says so in the red bar)
  const [treeError, setTreeError] = useState<string | null>(null);
  const [packagesReady, setPackagesReady] = useState(false);
  const hasTree = useRef(false);
  const reloadTree = useCallback(() => {
    api.agents().then(setAgents).catch(() => setAgents([]));
    api.modelConnections().then(setConnections).catch(() => setConnections(null));
    return api.tree().then((t) => { hasTree.current = true; setTree(t); setTreeError(null); },
      (e) => { if (hasTree.current) fail(e); else setTreeError(errorText(e)); });
  }, [api]);
  const loadAll = useCallback(() => {
    setTreeError(null);
    api.info().then(setInfo).catch(fail);
    api.packages().then(setPackages).catch(fail).finally(() => setPackagesReady(true));
    api.crStatus().then(setCr).catch(() => setCr({ connected: false }));
    api.blueprints().then((b) => setBlueprints(b ?? [])).catch(() => setBlueprints([]));   // without them Create offers a blank agent only
    api.whatsNew().then(setNews, () => setNews([]));   // an older server has none: Help shows no dot
    reloadTree();
  }, [api, reloadTree]);   // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { loadAll(); }, [loadAll]);

  const current = tabs.find((t) => t.path === active) ?? null;
  useEffect(() => { document.title = current ? current.name + " · OneAgentStudio" : "One CommandCenter"; }, [current?.name]);   // eslint-disable-line react-hooks/exhaustive-deps
  const agent = current?.kind === "agent" ? current : null;
  const isClone = !!agent && repoStates[agent.path]?.status === "cloned";
  // read-only: a clone (item 21), or a tab reopened at start that is still loading (Phase 1.10); one path refuses edits
  const locked = isClone || !!current?.loading;
  const lockedWhy = (t: OpenTab) => repoStatesRef.current[t.path]?.status === "cloned"
    ? t.name + " is a read-only clone. Check it out, or copy it to Private, to change it."
    : t.loading ? t.name + " is still loading. You can change it once its toolkits and checks are ready." : null;
  const item = current?.kind === "item" ? current : null;
  // a file or folder was renamed or moved: open tabs in it follow (an item's tab takes the new name)
  const moved = (from: string, to: string) => {
    const map = (p: string) => p === from ? to : p.startsWith(from + "/") ? to + p.slice(from.length) : p;
    setTabs((all) => all.map((t) => {
      const path = map(t.path);
      if (path === t.path) return t;
      return t.kind === "item" ? { ...t, path, name: displayName({ name: path.split("/").pop()!, path, type: t.itemType }) } : { ...t, path };
    }));
    setActive((a) => a === null ? a : map(a));
    drafts.moved(map);
    files.moved(map);
  };
  const tabsRef = useRef(tabs);
  tabsRef.current = tabs;
  const patch = (path: string, change: (t: AgentTab) => AgentTab) => setTabs((all) => all.map((t) => t.path === path && t.kind === "agent" ? change(t) : t));
  const patchItem = (path: string, change: (t: ItemTab) => ItemTab) => setTabs((all) => all.map((t) => t.path === path && t.kind === "item" ? change(t) : t));

  // ---- item 3 (23 Dec 2026): nobody's work is replaced unseen: files that changed since they were opened ----
  const saving = useRef(new Map<string, Promise<boolean>>());   // one save at a time for each item
  const [conflict, setConflict] = useState<SaveConflict | null>(null);
  const files = useFileChanges(api, {
    paths: () => tabsRef.current.filter((t) => !t.loading && !saving.current.has(t.path) && !(t.kind === "agent" && t.run && !isFinished(t.run))).map((t) => t.path),
    onChanged: async (path) => {
      const now = await readFile(path), tab = tabsRef.current.find((t) => t.path === path);
      if (!tab) return;
      if (asSaved(now.content) === tab.saved) { files.note(path, now.hash); return; }   // only written in another form
      if (isDirty(tab)) { setNotice(tab.name + " was changed somewhere else while you have unsaved changes. When you save, you can compare the two and choose."); return; }
      showFile(path, now.content, now.hash);
      setNotice(tab.name + " was changed somewhere else, so it was loaded again.");
    } });
  const asSaved = (c: Flow | string) => typeof c === "string" ? c : JSON.stringify(c);
  /** An item's file as it is now. */
  const readFile = async (path: string): Promise<{ content: Flow | string; hash?: string }> => {
    if (path.endsWith(".flow.json")) { const r = await api.openBot(path); return { content: r.flow, hash: r.hash }; }
    const it = await api.item(path); return { content: it.text, hash: it.hash };
  };
  /** An agent read for a tab: its file's hash is kept for the save. */
  const readBot = async (path: string) => { const r = await api.openBot(path); files.note(path, r.hash); return r.flow; };
  /** Shows an item's file in its tab as saved; Undo goes back to what the tab showed. */
  const showFile = (path: string, content: Flow | string, hash?: string) => {
    files.note(path, hash);
    if (typeof content === "string") patchItem(path, (t) => ({ ...t, text: content, saved: content, past: [...t.past, t.text].slice(-MAX_UNDO), future: [] }));
    else patch(path, (t) => ({ ...t, flow: content, saved: JSON.stringify(content), past: [...t.past, t.flow].slice(-MAX_UNDO), future: [], list: null, checked: false,
      selected: content.steps[0] ? [content.steps[0].id] : [] }));
  };

  // ---- item 2 (23 Dec 2026): work is never lost: drafts of unsaved changes, and the last saves of each item ----
  const draftTabs = useMemo(() => tabs.map((t) => ({ path: t.path, content: t.kind === "agent" ? t.flow : t.text, dirty: isDirty(t) })), [tabs]);
  const drafts = useDrafts(api, draftTabs, { connected: cr.connected, baseOf: (p) => files.base(p),
    onFail: (e) => setError("Drafts of your unsaved changes cannot be kept, so save your work often. " + errorText(e)),
    onSetAside: (d) => setNotice("You went on editing, so the unsaved changes from " + whenText(d.at) + " are now under Earlier saves.") });
  const [earlier, setEarlier] = useState<string | null>(null);   // the item whose earlier saves are shown
  /** Puts kept content in the editor as one change: not saved yet, and Undo goes back. */
  const putBack = (path: string, content: Flow | string) => {
    if (typeof content === "string") patchItem(path, (t) => ({ ...t, text: content, past: [...t.past, t.text].slice(-MAX_UNDO), future: [] }));
    else patch(path, (t) => ({ ...t, flow: content, past: [...t.past, t.flow].slice(-MAX_UNDO), future: [], list: null, selected: content.steps[0] ? [content.steps[0].id] : [] }));
  };

  // ---- Phase 1.10: the items open when Studio was left come back at the next start (Studio on its own: in the console,
  // its Agents page starts on its list). They are read-only until the toolkits are loaded and each agent's check is back.
  const [savedTabs, setSavedTabs] = usePersistent<string[]>("tabs.open", []);
  const [savedActive, setSavedActive] = usePersistent<string | null>("tabs.active", null);
  const restored = useRef(!!embedded || !savedTabs.length);
  const [restoreDone, setRestoreDone] = useState(restored.current);
  useEffect(() => {
    if (restored.current || !tree) return;
    restored.current = true;
    const want = savedTabs.slice(0, MAX_TABS).map((p) => findNode(tree, p))
      .filter((n): n is WorkspaceNode => !!n && (n.type === "bot" || EDITABLE.includes(n.type)));
    (async () => {
      for (const n of want) {
        try {
          if (n.type === "bot") {
            const flow = await readBot(n.path);
            setTabs((t) => t.some((x) => x.path === n.path) ? t : [...t, { kind: "agent", path: n.path, name: flow.name || n.name, flow, saved: JSON.stringify(flow), past: [], future: [],
              selected: flow.steps[0] ? [flow.steps[0].id] : [], problems: [], checked: false, run: null, loading: true, checking: true }]);
            api.validate(flow).then((found) => patch(n.path, (t) => ({ ...t, problems: found, checked: true, checking: false })),
              () => patch(n.path, (t) => ({ ...t, checking: false })));
          } else {
            const it = await api.item(n.path);
            files.note(n.path, it.hash);
            setTabs((t) => t.some((x) => x.path === n.path) ? t : [...t, { kind: "item", path: n.path, name: displayName(n), itemType: it.type, text: it.text, saved: it.text, past: [], future: [], loading: true }]);
          }
        } catch { /* moved, deleted or unreadable since: not reopened */ }
      }
      if (savedActive && want.some((n) => n.path === savedActive)) setActive((a) => a ?? savedActive);
      setRestoreDone(true);
    })();
  }, [tree]);   // eslint-disable-line react-hooks/exhaustive-deps
  // ready: the toolkits are loaded, and an agent's check is back
  const ready = (t: OpenTab) => t.loading && packagesReady && !(t.kind === "agent" && t.checking);
  useEffect(() => {
    if (tabs.some(ready)) setTabs((all) => all.map((t) => ready(t) ? { ...t, loading: false } : t));
  }, [packagesReady, tabs]);   // eslint-disable-line react-hooks/exhaustive-deps
  // what is open is remembered for the next start (only when it changes)
  const openPaths = JSON.stringify(tabs.map((t) => t.path));
  useEffect(() => {
    if (!restoreDone || embedded) return;
    setSavedTabs(JSON.parse(openPaths) as string[]);
    setSavedActive(active);
  }, [openPaths, active, restoreDone]);   // eslint-disable-line react-hooks/exhaustive-deps

  // ---- editing: every change keeps the previous flow for Undo ----
  const edit = (next: Flow, select?: string[]) => {
    if (!agent || next === agent.flow) return;   // nothing changed (a drop on itself, a move past the end)
    // a clone is read-only: it is checked out, or copied to Private, to be changed; a reopened tab waits to load
    const why = lockedWhy(agent);
    if (why) { setNotice(why); return; }
    patch(agent.path, (t) => ({ ...t, flow: next, past: [...t.past, t.flow].slice(-MAX_UNDO), future: [],
      selected: select ?? t.selected }));
  };
  const editItem = (text: string) => {
    if (!item || text === item.text) return;
    const why = lockedWhy(item);
    if (why) { setNotice(why); return; }
    patchItem(item.path, (t) => ({ ...t, text, past: [...t.past, t.text].slice(-MAX_UNDO), future: [] }));
  };
  const undo = () => {
    if (agent?.past.length) patch(agent.path, (t) => ({ ...t, flow: withBreakpoints(t.past[t.past.length - 1], breakpointsOf(t.flow)), past: t.past.slice(0, -1), future: [t.flow, ...t.future] }));
    if (item?.past.length) patchItem(item.path, (t) => ({ ...t, text: t.past[t.past.length - 1], past: t.past.slice(0, -1), future: [t.text, ...t.future] }));
  };
  const redo = () => {
    if (agent?.future.length) patch(agent.path, (t) => ({ ...t, flow: withBreakpoints(t.future[0], breakpointsOf(t.flow)), future: t.future.slice(1), past: [...t.past, t.flow] }));
    if (item?.future.length) patchItem(item.path, (t) => ({ ...t, text: t.future[0], future: t.future.slice(1), past: [...t.past, t.text] }));
  };
  // a new step goes into the list shown: the main steps, or a subflow (edited as a view with its steps in front, swapped back)
  const add = (action: string) => {
    if (!agent) return;
    const list = agent.list ?? null, view = swapSubflow(agent.flow, list);
    const step = newStep(action, view, packages);
    edit(swapSubflow(addStep(view, agent.selected, step), list), [step.id]);
  };
  // an action dragged from the library onto a place in the steps
  const insert = (action: string, targetId: string | null, where: Place, part?: Part) => {
    if (!agent) return;
    const list = agent.list ?? null, view = swapSubflow(agent.flow, list);
    const step = newStep(action, view, packages);
    const next = insertAt(view, step, targetId, where, part);
    if (next !== view) edit(swapSubflow(next, list), [step.id]);
  };
  // an action picked after the "+" between two steps or Ctrl+Alt+A (Phase 1.3): at that place, else after the selection
  /** Phase 2.10: a snippet goes in after the selected step as pasted steps (new ids; the variables it uses that are missing are added). */
  const insertSnippet = (clip: Clip, name: string) => {
    if (!agent) return;
    const list = agent.list ?? null, view = swapSubflow(agent.flow, list);
    const have = new Set((view.variables ?? []).map((v) => v.name));
    const p = pasteSteps(view, clip, spotFor(view, agent.selected, false));
    edit(swapSubflow(p.flow, list), p.ids);
    const added = clip.variables.filter((v) => !have.has(v.name)).map((v) => "$" + v.name);
    setNotice("Inserted the snippet " + name + (added.length ? "; added the variable" + (added.length === 1 ? " " : "s ") + added.join(", ") : "") + ".");
  };
  const insertPicked = (action: string, targetId: string | null, where: Place) => {
    if (!agent) return;
    const list = agent.list ?? null, view = swapSubflow(agent.flow, list);
    const step = newStep(action, view, packages);
    edit(swapSubflow(insertOrAdd(view, step, targetId, where, agent.selected), list), [step.id]);
  };
  const save = (path: string): Promise<boolean> => {
    const before = saving.current.get(path), p = before ? before.then(() => saveNow(path)) : saveNow(path);
    saving.current.set(path, p);
    void p.finally(() => { if (saving.current.get(path) === p) saving.current.delete(path); });
    return p;
  };
  /** The save was refused because the file changed: asks what to do, unless it was only written in another form. */
  const changedElsewhere = async (path: string, again: boolean): Promise<boolean> => {
    const now = await readFile(path), tab = tabsRef.current.find((t) => t.path === path);
    if (!tab) return false;
    if (!again && asSaved(now.content) === tab.saved) { files.note(path, now.hash); return saveNow(path, true); }
    setConflict({ path, name: tab.name, theirs: now.content, hash: now.hash });
    return false;
  };
  const failSave = async (path: string, e: unknown, again: boolean): Promise<boolean> => {
    try { if (e instanceof ApiFailure && e.error.code === "STUDIO.CHANGED_ELSEWHERE") return await changedElsewhere(path, again); } catch (unread) { fail(unread); return false; }
    fail(e); return false;
  };
  /** again: the second try after a file only had another form; refused once more, it asks. */
  const saveNow = async (path: string, again = false): Promise<boolean> => {
    // a field still being typed in (Ctrl+S without leaving it) commits first, then the latest flow is saved
    const focused = document.activeElement as HTMLElement | null;
    if (focused?.closest?.("input, textarea, select")) { focused.blur(); await new Promise((r) => setTimeout(r, 0)); }
    const tab = tabsRef.current.find((t) => t.path === path);
    if (!tab) return false;
    if (tab.kind === "item") {
      try {
        files.note(path, (await api.saveItem(path, tab.text, files.base(path))).hash);
        drafts.saved(path, tab.text);
        patchItem(path, (t) => ({ ...t, saved: tab.text }));
        setNotice(`Saved ${tab.name}.`);
        return true;
      } catch (e) { return failSave(path, e, again); }
    }
    try {
      // item F: references are saved as $name$ (the runner reads the earlier $name and ${name} too)
      const flow = upgradeRefs(tab.flow);
      const r = await api.saveBot(path, flow, files.base(path));
      files.note(path, r.hash);
      drafts.saved(path, tab.flow);
      patch(path, (t) => ({ ...t, flow: t.flow === tab.flow ? flow : t.flow, saved: JSON.stringify(flow), problems: r.problems ?? [], checked: true }));
      setNotice(r.problems?.length ? `Saved ${tab.name}, with ${r.problems.length} problem${r.problems.length > 1 ? "s" : ""} to check.` : `Saved ${tab.name}.`);
      return true;
    } catch (e) { return failSave(path, e, again); }
  };

  // Ctrl+K goes to the workspace search, as the console's search
  const searchBox = useRef<HTMLInputElement | null>(null);
  useEffect(() => {
    if (embedded) return;   // in the console, Ctrl+K is the console's search
    const onKey = (e: KeyboardEvent) => { if (is(e, "app.search")) { e.preventDefault(); searchBox.current?.focus(); searchBox.current?.select(); } };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);   // eslint-disable-line react-hooks/exhaustive-deps
  // the keys of the shortcut list (components/shortcuts.ts): save, undo and redo (outside text fields, which keep their
  // own undo); run and debug (F5 debug or continue, Ctrl+F5 run, Shift+F5 stop, F10 step over, F11 step into,
  // Shift+F11 step out), with F6 as step over too; ? shows the Keyboard shortcuts
  const keys = useRef({ save, undo, redo, current, runKey: (_e: KeyboardEvent): boolean => false, shortcuts: () => {}, palette: () => {} });
  keys.current = { save, undo, redo, current, shortcuts: () => setShowKeys(true),
    palette: () => { paletteFrom.current = document.activeElement; setPalette(true); }, runKey: (e: KeyboardEvent) => {
    const k = !agent ? null : is(e, "run.stop") ? "run.stop" : is(e, "run.run") ? "run.run" : is(e, "run.debug") ? "run.debug"
      : is(e, "run.stepOut") ? "run.stepOut" : is(e, "run.stepInto") ? "run.stepInto" : is(e, "run.stepOver") ? "run.stepOver" : null;
    if (!agent || !k) return false;
    const run = agent.run && !isFinished(agent.run) ? agent.run : null;
    if (k === "run.stop") { if (run) stopRun(); }
    else if (k === "run.debug" || k === "run.run") { if (run?.stopped) debugCommand("continue"); else if (!run) startRun(k === "run.debug"); }
    else if (!run?.stopped) return true;   // the step keys work while the run waits at a step
    else debugCommand(k === "run.stepInto" ? "stepInto" : k === "run.stepOut" ? "stepOut" : "stepOver");
    return true;
  } };
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const { current: tab } = keys.current;
      const inField = inTextField(e);
      if (!inField && is(e, "app.shortcuts")) { e.preventDefault(); keys.current.shortcuts(); return; }
      if (is(e, "app.palette")) { e.preventDefault(); keys.current.palette(); return; }
      if (tab && keys.current.runKey(e)) { e.preventDefault(); return; }
      if (!tab) return;
      if (is(e, "app.save")) { e.preventDefault(); keys.current.save(tab.path); }
      else if (!inField && is(e, "app.undo")) { e.preventDefault(); keys.current.undo(); }
      else if (!inField && is(e, "app.redo")) { e.preventDefault(); keys.current.redo(); }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);
  /**
   * The palette's commands: the open agent's menus (the editor offers them), the shortcuts that work where the person
   * is, and the One CommandCenter menu's pages. A shortcut runs by pressing its key where the focus was before the
   * palette opened, or in the place its handler listens: the steps list, the Agents list, or the page.
   */
  const paletteCommands = (): PaletteCommand[] => {
    const from = paletteFrom.current;
    const inside = (sel: string) => from instanceof HTMLElement && !!from.closest(sel) && !from.closest("input, textarea, select") ? from : null;
    const where = (s: Shortcut): EventTarget | null => s.handler.includes("studio/Editor.tsx")
      ? inside(".st-steps") ?? document.querySelector(".st-steps .st-step.is-selected") ?? document.querySelector("section.st-steps")
      : s.handler.includes("studio/Automation.tsx") ? inside(".st-page") ?? document.querySelector("section.st-page") : document.body;
    const keep = (s: Shortcut) => s.id === "app.shortcuts" ? true : s.id === "app.search" ? !embedded
      : s.area === "Everywhere" ? !!current : s.area === "Agents list" ? !current : !!agent;
    const pages = new Map(MENU_SECTIONS.flatMap((sec) => sec.pages.map((p) => [p.id, p] as const)));
    const go = (page: string) => {
      if (page === "automation" && !embedded) { setView("automation"); setActive(null); }
      else if (embedded) window.location.hash = "#/" + page;
      else if (consoleAt) window.location.href = consoleAt + "next/#/" + page;
    };
    const nav: PaletteCommand[] = MENU_GROUPS.flatMap((g) => {
      const page = g.pages.find((p) => pages.has(p));
      return page && (embedded || page === "automation" || consoleAt) ? [{ id: "page:" + g.id, label: g.label, group: "Go to page", run: () => go(page) }] : [];
    });
    return uniqueCommands([...offeredCommands(), ...shortcutCommands(keep, where), ...nav]);
  };
  // leaving the page with unsaved changes: the browser asks first
  const anyDirty = tabs.some(isDirty);
  useEffect(() => {
    if (!anyDirty) return;
    const warn = (e: BeforeUnloadEvent) => { e.preventDefault(); };
    window.addEventListener("beforeunload", warn);
    return () => window.removeEventListener("beforeunload", warn);
  }, [anyDirty]);

  // inside the console, its menu, Back, Public and Sign out ask about unsaved changes first (shell/leaveGuard.ts)
  const guard = useRef({ save, drafts });
  guard.current = { save, drafts };
  useEffect(() => !embedded ? undefined : setLeaveGuard({
    unsaved: () => tabsRef.current.filter(isDirty).map((t) => t.name),
    save: async () => {
      for (const t of tabsRef.current.filter(isDirty)) if (!(await guard.current.save(t.path))) return false;
      return true;
    },
    keep: () => guard.current.drafts.flush(), keepsDrafts: () => guard.current.drafts.seconds > 0 }), []);   // eslint-disable-line react-hooks/exhaustive-deps

  const open = async (n: WorkspaceNode, then?: { trail?: Trail[]; select?: string }) => {
    if (n.type !== "bot" && !EDITABLE.includes(n.type)) return;
    if (!tabs.some((t) => t.path === n.path)) {
      if (tabs.length >= MAX_TABS) { setError(`Up to ${MAX_TABS} items can be open. Close one first.`); return; }
      try {
        if (n.type === "bot") {
          const flow = await readBot(n.path);
          // round 2 item 5 (13 Nov 2026): a double-click (and the name's own click) asked for the item two or three times
          // while it loaded, and each added a tab; it is added only if it is not open by now
          setTabs((t) => t.some((x) => x.path === n.path) ? t : [...t, { kind: "agent", path: n.path, name: flow.name || n.name, flow, saved: JSON.stringify(flow), past: [], future: [],
            selected: flow.steps[0] ? [flow.steps[0].id] : [], problems: [], checked: false, run: null }]);
        } else {
          const it = await api.item(n.path);
          files.note(n.path, it.hash);
          setTabs((t) => t.some((x) => x.path === n.path) ? t : [...t, { kind: "item", path: n.path, name: displayName(n), itemType: it.type, text: it.text, saved: it.text, past: [], future: [] }]);
        }
      } catch (e) { fail(e); return; }
    }
    if (then) setTabs((all) => all.map((t) => t.path !== n.path || t.kind !== "agent" ? t
      : { ...t, ...(then.trail ? { trail: then.trail } : {}), ...(then.select ? { selected: [then.select] } : {}) }));
    setActive(n.path);
  };
  /** Opens a workspace file by its path (from Dependencies and the like). */
  const openPath = (path: string) => {
    const find = (n: WorkspaceNode | null): WorkspaceNode | null => !n ? null : n.path === path ? n : (n.children ?? []).reduce<WorkspaceNode | null>((f, c) => f ?? find(c), null);
    const n = find(tree);
    if (n) open(n); else setError(path + " is not in the workspace.");
  };
  /** Run agent step: opens the agent it runs, remembering the way back to this step. */
  const openChild = (stepId: string) => {
    if (!agent) return;
    const step = locateAny(agent.flow, stepId)?.step;   // main steps or a subflow
    const id = String(step?.args?.automation ?? "");
    const child = agents.find((a) => a.id === id);
    if (!child) { setError(id ? "Agent " + id + " is not in this workspace." : "Choose the agent to run first."); return; }
    const line = agentRows(agent.flow).rows.find((r) => r.kind === "step" && r.step.id === stepId);
    const here: Trail = { path: agent.path, name: agent.flow.name || agent.name, stepId, line: line?.kind === "step" ? line.n : 0 };
    open({ name: child.path.split("/").pop()!, path: child.path, type: "bot" }, { trail: [...(agent.trail ?? []), here] });
  };
  /** Breadcrumb: back to a parent agent, at its Run agent step. */
  const backTo = (i: number) => {
    const trail = agent?.trail ?? [];
    const t = trail[i];
    if (t) open({ name: t.path.split("/").pop()!, path: t.path, type: "bot" }, { trail: trail.slice(0, i), select: t.stepId });
  };
  /** An agent that runs this one: opens it at its Run agent step for this agent. */
  const openCaller = async (path: string) => {
    const childId = agent?.flow.id;
    const flow = tabsRef.current.find((t) => t.path === path && t.kind === "agent")?.kind === "agent" ? (tabsRef.current.find((t) => t.path === path) as AgentTab).flow : await api.bot(path).catch(() => null);
    const walk = (list: FlowStep[]): FlowStep | undefined => { for (const s of list) { if (s.action === "core/run_bot" && s.args?.automation === childId) return s;
      const inner = walk(innerLists(s).flat()); if (inner) return inner; } return undefined; };
    const step = flow ? walk([...flow.steps, ...(flow.onError?.steps ?? []), ...(flow.subflows ?? []).flatMap((s) => s.steps ?? [])]) : undefined;
    open({ name: path.split("/").pop()!, path, type: "bot" }, step ? { select: step.id } : undefined);
  };
  /** A document type's extraction agent: read the document (PDF text when it can), then extract its fields with AI. */
  const makeExtraction = async (tab: ItemTab) => {
    let d: Record<string, unknown>;
    try { d = JSON.parse(tab.text); } catch { setError("Repair the document type first: it is not valid JSON."); return; }
    const fields = (Array.isArray(d.fields) ? d.fields : []) as { name: string; description?: string; type?: string; required?: boolean }[];
    if (!fields.length) { setError("Add at least one field first."); return; }
    if (isDirty(tab) && !(await save(tab.path))) return;
    const want: Record<string, string> = {};
    for (const f of fields) want[f.name] = (f.description || f.name) + (f.type && f.type !== "String" ? " (" + f.type + ")" : "") + (f.required ? "" : " (may be missing)");
    const accept = (Array.isArray(d.accept) ? d.accept : ["pdf", "txt"]) as string[];
    const usePdf = accept.includes("pdf") && packages.some((p) => p.id === "ooa.pdf" && p.actions.some((a) => a.id === "extract_text"));
    const read: FlowStep = { id: "s3", action: "ooa.file/read_text", args: { path: "$document$" }, out: { text: "text" } };
    const extract: FlowStep = { id: "s4", action: "ooa.genai/extract", args: { text: "$text$", fields: want, model: String(d.model || "gpt-4o-mini"), api_key: "$api_key$" }, out: { fields: "fields" } };
    if (d.provider && d.provider !== "openai") extract.args!.provider = d.provider;
    const steps: FlowStep[] = usePdf ? [{ id: "s1", action: "core/if", args: { condition: { op: "endsWith", left: "$document$", right: ".pdf" } },
      children: [{ id: "s2", action: "ooa.pdf/extract_text", args: { path: "$document$" }, out: { text: "text" } }], else: [read] }, extract] : [read, extract];
    try {
      const parent = tab.path.includes("/") ? tab.path.slice(0, tab.path.lastIndexOf("/")) : "";
      const path = await api.create("TaskBot", parent, (String(d.name || "") || "Document") + " extraction");
      const made = await api.bot(path);
      await api.saveBot(path, { ...made, description: "Extracts " + Object.keys(want).join(", ") + " from a document with AI. Made from " + tab.path + ".",
        variables: [{ name: "document", type: "File", direction: "input", required: true, description: "The document to read (" + accept.join(", ") + ")." },
          { name: "api_key", type: "Credential", direction: "input", description: "API key for the AI service (a vault reference)." },
          { name: "text", type: "String" }, { name: "fields", type: "Dictionary", direction: "output", description: "The extracted fields." }], steps });
      await reloadTree();
      await open({ name: path.split("/").pop()!, path, type: "bot" });
      setNotice("Made " + path + ".");
    } catch (e) { fail(e); }
  };
  const forceClose = (path: string) => {
    const rest = tabs.filter((t) => t.path !== path);
    showInList(api, path);   // item 13: back on the Agents list, its folder is open and the item selected
    setTabs(rest);
    if (active === path) setActive(rest.length ? rest[rest.length - 1].path : null);
  };
  // ---- One CommandCenter agent repository ----
  const crHome = info?.controlRoom ?? "../";
  /**
   * Check out: the repository's version becomes the private copy at the same folder path, and opens. Open my copy (an
   * agent already checked out to me, with its copy here) opens that copy as it is, so changes not checked in stay.
   */
  const checkOut = async (repoPath: string, local?: string, mine = false, version?: number) => {
    const node = local && tree ? findNode(tree, local) : null;
    if (mine && node && !version) { await open(node); return; }
    const open1 = local ? tabsRef.current.find((t) => t.path === local) : undefined;
    if (open1 && isDirty(open1)) { setError(open1.name + " has unsaved changes. Save or close it before checking out again."); return; }
    const r = await api.crCheckout(repoPath, version);
    await reloadTree();
    const flow = await readBot(r.local);
    if (tabsRef.current.some((t) => t.path === r.local))
      patch(r.local, (t) => ({ ...t, name: flow.name || t.name, flow, saved: JSON.stringify(flow), past: [], future: [], problems: [], checked: false }));
    else {
      if (tabsRef.current.length >= MAX_TABS) { setNotice(`Checked out v${r.version} into ${r.local}. Close an item to open it.`); return; }
      setTabs((t) => [...t, { kind: "agent", path: r.local, name: flow.name || r.local.split("/").pop()!, flow, saved: JSON.stringify(flow), past: [], future: [],
        selected: flow.steps[0] ? [flow.steps[0].id] : [], problems: [], checked: false, run: null }]);
    }
    setActive(r.local);
    const also = r.cloned?.length ? ` Also copied ${r.cloned.length === 1 ? "the agent" : r.cloned.length + " agents"} it runs (not checked out): ${r.cloned.join(", ")}.` : "";
    setNotice((r.kept ? `Checked out to you. Your private copy ${r.local} has changes that were not checked in, so it was kept as it is.`
        + (r.behind ? ` It was made from ${r.made_from ? "version " + r.made_from : "an earlier version"}; the latest is version ${r.behind}. Studio asks before your copy replaces it.` : "")
      : `Checked out v${r.version} into your workspace: ${r.local}.`) + also);
  };
  /** A clone or a copy just made in the workspace (item 21): the tree and states are read again, and it opens. */
  const openLocal = async (local: string, note: string) => {
    await reloadTree();
    loadStates();
    const flow = local.endsWith(".flow.json") ? await readBot(local) : null;
    if (flow && !tabsRef.current.some((t) => t.path === local)) {
      if (tabsRef.current.length >= MAX_TABS) { setNotice(note + " Close an item to open it."); return; }
      setTabs((t) => [...t, { kind: "agent", path: local, name: flow.name || local.split("/").pop()!, flow, saved: JSON.stringify(flow), past: [], future: [],
        selected: flow.steps[0] ? [flow.steps[0].id] : [], problems: [], checked: false, run: null }]);
    } else if (flow) patch(local, (t) => ({ ...t, flow, saved: JSON.stringify(flow), past: [], future: [] }));
    if (flow) setActive(local);
    setNotice(note);
  };
  // Phase 2.11: a renamed input or output changes the callers open in tabs there (one undo step, left unsaved)
  const tabsHost: OpenTabsHost = {
    agents: () => tabsRef.current.flatMap((t) => t.kind === "agent" ? [{ path: t.path, flow: t.flow }] : []),
    update: (path, next) => {
      const t = tabsRef.current.find((x) => x.path === path);
      if (!t || t.kind !== "agent" || lockedWhy(t)) return false;
      patch(path, (x) => ({ ...x, flow: next, past: [...x.past, x.flow].slice(-MAX_UNDO), future: [] }));
      return true;
    } };
  // Phase 2.9: Versions compares with the copy as it is open here (unsaved changes too) and opens a step of it
  const compareHost: CompareHost = { packages,
    openFlow: (local) => { const t = tabsRef.current.find((x) => x.path === local); return t?.kind === "agent" ? t.flow : undefined; },
    openStep: (local, stepId) => { open({ name: local.split("/").pop()!, path: local, type: "bot" }, { select: stepId }); } };
  const [repoLink, setRepoLink] = useState<RepoRequest | null>(null);   // the console agent page's Edit, Clone or Copy to Private
  // in the console the Public list is the console's, so the agent repository's part that carries out Edit, Clone and
  // Copy to Private runs out of sight, from the first such request on (its Copy dialog still shows)
  const [repoHost, setRepoHost] = useState(false);
  const [publicCount, setPublicCount] = useState("");   // the Public tab's count line, in the page's header
  useEffect(() => { if (embedded?.request) { setRepoLink(embedded.request); setRepoHost(true); } }, [embedded?.request]);   // eslint-disable-line react-hooks/exhaustive-deps
  const [copyingClone, setCopyingClone] = useState<string | null>(null);   // Copy to Private from a read-only clone
  /** Check in: saves the open agent, then sends it to the repository as a new version (live only when asked). */
  const loadStates = useCallback(() => { api.crStates().then((r) => setRepoStates(r.states), () => setRepoStates({})); }, [api]);
  useEffect(() => { loadStates(); }, [loadStates, cr.connected, tree]);
  // one agent checked in: the agents it runs, with their states, for the review in the dialog
  useEffect(() => {
    setCheckInDeps([]);
    const one = checkingIn?.length === 1 ? checkingIn[0] : null;
    if (!one?.endsWith(".flow.json")) return;
    api.deps(one).then((d) => setCheckInDeps(d.bots.filter((b) => b.path).map((b) => ({ path: b.path!,
      name: displayName({ name: b.path!.split("/").pop()!, path: b.path!, type: "bot" }), status: repoStates[b.path!]?.status ?? "new" }))), (e) => reportMinor("the state of the agents in One CommandCenter", e));
  }, [api, checkingIn]);   // eslint-disable-line react-hooks/exhaustive-deps
  // Phase 4.4: Suggest in the check-in dialog, offered only for one agent and when One CommandCenter (or, with an older
  // one, Studio's own connection) has a model the person may use; otherwise its reason shows on hover
  const [suggestInfo, setSuggestInfo] = useState<{ available: boolean; reason?: string } | null>(null);
  useEffect(() => {
    setSuggestInfo(null);
    if (!checkingIn || !cr.connected) return;
    if (checkingIn.length !== 1 || !checkingIn[0].endsWith(".flow.json")) { setSuggestInfo({ available: false, reason: "Suggest writes the note for one agent at a time." }); return; }
    let live = true;
    api.describeChangeInfo().then((i) => { if (live) setSuggestInfo(i); }, (e) => { if (live) setSuggestInfo({ available: false, reason: errorText(e) }); });
    return () => { live = false; };
  }, [api, checkingIn, cr.connected]);
  /** The note for the agent being checked in: its step diff against the latest checked-in version (names only), or "First version: …". */
  const suggestNote = async () => {
    const path = checkingIn![0];
    const tab = tabsRef.current.find((t) => t.path === path);
    const flow = (tab?.kind === "agent" ? tab.flow : await api.bot(path)) as DiffFlow;
    const state = repoStates[path];
    // a copy linked to the repository is compared with the latest version there; a new agent has none
    const base = state && state.status !== "new" ? (await api.crVersion(state.path, "latest")).flow as DiffFlow : null;
    const nameOf = (action: string) => describeAction(action, packages).name;
    const outline = base ? changeOutline(diffFlows(base, flow), nameOf) : firstOutline(flow, nameOf);
    const agent = typeof flow.name === "string" && flow.name ? flow.name : displayName({ name: path.split("/").pop()!, path, type: "bot" });
    return (await api.describeChange({ agent, first: !base, ...outline })).note;
  };
  /** Check in one item or several (any number, a whole folder too: RU-036), the agents ticked in the review first; each is saved first when it has unsaved changes. */
  const [checkInProgress, setCheckInProgress] = useState<{ done: number; total: number } | null>(null);
  const checkIn = async (comment: string, live: boolean, withDeps: string[] = []) => {
    const paths = [...withDeps.filter((p) => !(checkingIn ?? []).includes(p)), ...(checkingIn ?? [])];
    const done: string[] = [], failed: string[] = [];
    let last: Awaited<ReturnType<StudioApi["crCheckin"]>> | null = null;
    const newer: { path: string; error: unknown }[] = [];
    for (const [i, path] of paths.entries()) {
      if (paths.length > 1) setCheckInProgress({ done: i, total: paths.length });
      const tab = tabsRef.current.find((t) => t.path === path);
      if (tab && isDirty(tab) && !(await save(path))) { failed.push(path.split("/").pop() + ": not saved"); continue; }
      try { last = await api.crCheckin(path, comment, live); done.push(last.path.split("/").pop()!.replace(/\.(flow|process|form)\.json$/, "") + " v" + last.version); }
      catch (e) {
        if (e instanceof ApiFailure && ["STUDIO.CR_NEWER_VERSION", "CR.CONFLICT"].includes(e.error.code)) newer.push({ path, error: e });
        else failed.push(path.split("/").pop() + ": " + (errorText(e)));
      }
    }
    // one with a newer version in the repository: compare and choose; several: each on its own
    if (newer.length === 1) await askNewer(newer[0].path, comment, live).catch(() => failed.push(newer[0].path.split("/").pop() + ": " + errorText(newer[0].error)));
    else failed.push(...newer.map((n) => n.path.split("/").pop() + ": " + errorText(n.error)));
    if (paths.length === 1 && last) setNotice(`Checked in ${last.path} as version ${last.version}` + (last.production_request ? "; it waits for approval before it goes live."
      : last.production ? "; it is now the live version." : "; the live version is unchanged."));
    else if (done.length) setNotice("Checked in " + (done.length > 10 ? done.length + " items" : done.join(", ")) + ".");
    if (failed.length) setError("Not checked in" + (failed.length > 1 ? " (" + failed.length + ")" : "") + ": " + failed.join("; "));
    setCheckInProgress(null);
    setCheckingIn(null);
    loadStates();
  };
  // item 3: the repository has a newer version than the copy being checked in was made from
  const [newerVersion, setNewerVersion] = useState<VersionConflict | null>(null);
  const askNewer = async (path: string, comment: string, live: boolean) => {
    const repoPath = repoStates[path]?.path ?? path;
    const top = (await api.crVersions(repoPath)).reduce((a, b) => b.version > a.version ? b : a);
    const theirs = (await api.crVersion(repoPath, top.version)).flow, mine = (await readFile(path)).content;
    const isAgent = path.endsWith(".flow.json");   // others (forms, workflows) are compared as text
    setNewerVersion({ path, name: displayName({ name: path.split("/").pop()!, path, type: isAgent ? "bot" : path.endsWith(".form.json") ? "form" : "process" }),
      version: top.version, author: top.author, created: top.created, note: top.comment, comment, live,
      theirs: isAgent ? theirs : JSON.stringify(theirs, null, 2), mine: isAgent || typeof mine !== "string" ? mine : JSON.stringify(JSON.parse(mine), null, 2) });
  };
  const replaceNewer = async (c: VersionConflict) => {
    try {
      const r = await api.crCheckin(c.path, c.comment, c.live, c.version);
      setNewerVersion(null);
      setNotice(`Checked in ${r.path} as version ${r.version}, in place of version ${c.version}` + (r.production_request ? "; it waits for approval before it goes live." : r.production ? "; it is now the live version." : "; the live version is unchanged."));
    } catch (e) {
      setNewerVersion(null);
      if (e instanceof ApiFailure && e.error.code === "CR.CONFLICT") await askNewer(c.path, c.comment, c.live).catch(fail); else fail(e);   // a newer one again: asks about that one
    }
    loadStates();
  };
  /** Revert edits: the private copy goes back to the checked-out version, and an open tab shows it. */
  const revert = async (local: string) => {
    setReverting(null);
    try {
      const r = await api.crRevert(local);
      if (tabsRef.current.some((t) => t.path === local)) {
        const flow = await readBot(local);
        patch(local, (t) => t.kind === "agent" ? { ...t, flow, saved: JSON.stringify(flow), past: [], future: [], problems: [], checked: false } : t);
      }
      setNotice(`Reverted ${local} to the checked-out version ${r.version}.`);
      await reloadTree();
    } catch (e) { fail(e); }
  };

  // ---- item 2: File properties (rename, description, folder) of an open item ----
  const [propsFor, setPropsFor] = useState<string | null>(null);
  const [tabMenu, setTabMenu] = useState<string | null>(null);
  const [tabMenuAt, setTabMenuAt] = useState<MenuPoint | null>(null);   // a right-click on a tab opens its menu at the pointer
  const baseName = (path: string) => path.split("/").pop()!.replace(/\.(flow|form|process|doc|objects)\.json$/i, "").replace(/\.[^.]+$/, (e) => /\.(py|ps1|vbs|js|txt|csv|json)$/i.test(e) ? "" : e);
  const saveProps = async (path: string, next: { name: string; description: string; folder: string }) => {
    const tab = tabsRef.current.find((t) => t.path === path);
    if (!tab) return;
    const wasClean = !isDirty(tab);
    let p = path;
    try {
      if (next.name !== baseName(p)) { const to = await api.rename(p, next.name); moved(p, to); p = to; }
      const folderNow = p.includes("/") ? p.slice(0, p.lastIndexOf("/")) : "";
      if (next.folder !== folderNow) { const to = await api.move(p, next.folder); moved(p, to); p = to; }
      const target = p;
      if (tab.kind === "agent") {
        patch(target, (t) => ({ ...t, name: next.name, flow: { ...t.flow, name: next.name, ...(next.description || t.flow.description ? { description: next.description } : {}) } }));
        if (wasClean) setTimeout(() => save(target), 0);   // nothing else unsaved: keep the file as shown
      } else patchItem(target, (t) => ({ ...t, name: next.name }));
      await reloadTree();
      setNotice("Saved the file properties of " + next.name + ".");
    } catch (e) { fail(e); throw e; }
  };

  const close = (path: string) => {
    const tab = tabs.find((t) => t.path === path);
    if (tab && isDirty(tab)) setClosing(path); else forceClose(path);
  };
  const created = async (kind: NewItemKind, parent: string, name: string, from: Blueprint | null) => {
    const path = await api.create(kind, parent, name);
    if (kind === "AiAgent") await api.saveBot(path, aiAgentTemplate(await api.bot(path)));
    if (from) {
      // the new agent keeps its own id and name; the blueprint gives its description, variables, steps, subflows and error handler
      const flow = await api.bot(path);
      await api.saveBot(path, { ...flow, description: from.description, variables: structuredClone(from.variables), steps: structuredClone(from.steps),
        ...(from.subflows ? { subflows: structuredClone(from.subflows) } : {}), ...(from.onError ? { onError: structuredClone(from.onError) } : {}) });
    }
    await reloadTree();
    // the new item opens in a tab, ready to edit
    const type = ({ TaskBot: "bot", AiAgent: "bot", ApiTask: "bot", form: "form", process: "process", document: "document", objects: "objects", skill: "skill",
      "script-python": "script", "script-powershell": "script" } as const)[kind];
    await open({ name: path.split("/").pop()!, path, type });
  };

  // ---- running and debugging the open agent, on this computer ----
  const inputsOf = (f: Flow) => (f.variables ?? []).filter((v) => v.direction === "input" || v.direction === "in_out");
  const startRun = (debug: boolean) => {
    if (!agent) return;
    if (inputsOf(agent.flow).length) setAsking({ path: agent.path, debug }); else go(agent.path, {}, debug);
  };
  /** Run from here, with the last run's values or the defaults, or Run this step only, from the step menu. */
  const runFrom = (stepId: string, only: boolean, defaults: boolean, note?: string) => {
    if (!agent) return;
    const from: RunOptions = only ? { only_step: stepId } : { start_at: stepId };
    if (defaults) from.carry_over = false;
    setNotice(note ? note + "." : only ? "Running only the chosen step." : "Running from the chosen step; the steps before it are skipped" + (defaults ? ", and their variables keep their default values." : "."));
    if (inputsOf(agent.flow).length) setAsking({ path: agent.path, debug: false, from }); else go(agent.path, {}, false, from);
  };
  /** Run to here (Phase 1.6): Debug, with a one-time breakpoint on the step that goes when it is hit or the run ends. */
  const runTo = (stepId: string) => {
    if (!agent) return;
    const from: RunOptions = { run_to: stepId };
    setNotice("Debugging to the chosen step: the run stops there once, or earlier at a breakpoint.");
    if (inputsOf(agent.flow).length) setAsking({ path: agent.path, debug: true, from }); else go(agent.path, {}, true, from);
  };
  const go = async (path: string, inputs: Record<string, unknown>, debug: boolean, from: RunOptions = {}) => {
    const tab = tabsRef.current.find((t) => t.path === path);
    if (!tab || tab.kind !== "agent") return;
    try {
      const bps = breakpointsOf(tab.flow);
      const id = await api.startRun(tab.flow, inputs, debug ? { debug: true, breakpoints: bps.map(compact), stopAtStart: !bps.length && !from.run_to,
        ...(from.run_to ? { run_to: from.run_to } : {}), ...debugRunOptions(debugSettings) }
        : { ...from, run_window: runWindow === "hidden" ? false : { size: runWindow } });
      patch(path, (t) => ({ ...t, run: { id, debug, state: "running", events: [], elapsed: 0 } }));
      follow(path, id);
    } catch (e) { fail(e); }
  };
  /** Reads what the run reports until it ends: new events only, a little slower while it waits at a breakpoint. */
  const agentsRef = useRef(agents);
  agentsRef.current = agents;
  /**
   * Item 12 (21 Nov 2026): a debug run that stops inside an agent it runs (Step into on a Run agent step, or a
   * breakpoint there) opens that agent in its own tab at the line it stopped on, with the path back at the top; the
   * debug buttons there drive the same run. Back in the parent, its tab comes forward again.
   */
  const intoChild = useRef<Record<string, string | null>>({});
  const followInto = async (parentPath: string, run: LiveRun, dbg: DebugState) => {
    const child = agentsRef.current.find((a) => a.id === dbg.automation);
    if (!child) return;
    if (!tabsRef.current.some((t) => t.path === child.path)) {
      const parent = tabsRef.current.find((t) => t.path === parentPath);
      const callLine = parent && parent.kind === "agent" ? agentRows(parent.flow).rows.find((r) => r.kind === "step" && r.step.action === "core/run_bot" && r.step.args?.automation === child.id) : undefined;
      const here: Trail | null = parent && parent.kind === "agent" ? { path: parent.path, name: parent.flow.name || parent.name,
        stepId: callLine?.kind === "step" ? callLine.step.id : "", line: callLine?.kind === "step" ? callLine.n : 0 } : null;
      await open({ name: child.path.split("/").pop()!, path: child.path, type: "bot" }, here ? { trail: [...(parent?.kind === "agent" ? parent.trail ?? [] : []), here] } : undefined);
    }
    intoChild.current[parentPath] = child.path;
    patch(child.path, (t) => ({ ...t, run: { ...run, stopped: dbg } }));
    setActive(child.path);
  };
  const follow = async (path: string, id: string) => {
    let after = 0;
    for (;;) {
      try {
        const st = await api.runState(id, after);
        after = st.events.reduce((m, e) => Math.max(m, e.seq), after);
        patch(path, (t) => t.run?.id !== id ? t : { ...t, run: { ...t.run, state: st.state, events: [...t.run.events, ...st.events], result: st.result,
          stopped: st.debug, elapsed: st.elapsed_ms } });
        const parentRun = (tabsRef.current.find((t) => t.path === path) as AgentTab | undefined)?.run;
        if (st.debug && (st.debug.depth ?? 0) > 0 && parentRun) await followInto(path, { ...parentRun, state: st.state, stopped: st.debug }, st.debug);
        else if (intoChild.current[path]) {
          // left the agent it ran: its tab keeps the last state, the parent comes forward when it stops again or ends
          const childPath = intoChild.current[path]!;
          patch(childPath, (t) => t.run?.id === id ? { ...t, run: { ...t.run, stopped: undefined, state: st.state } } : t);
          if (st.debug || ["success", "failed", "cancelled", "stopped", "timeout"].includes(st.state)) { setActive(path); intoChild.current[path] = null; }
        }
        if (["success", "failed", "cancelled", "stopped", "timeout"].includes(st.state)) return;
        const tab = tabsRef.current.find((t) => t.path === path);
        if (!tab || tab.kind !== "agent" || (tab.run && tab.run.id !== id)) return;   // the agent was closed, or a newer run replaced this one
        await new Promise((r) => setTimeout(r, st.debug ? 600 : 350));
      } catch (e) { fail(e); return; }
    }
  };
  const stopRun = () => { if (agent?.run) api.runControl(agent.run.id, "stop").catch(fail); };
  const debugCommand = (c: DebugCommand) => { if (agent?.run) api.debug(agent.run.id, c).catch(fail); };
  // Phase 2.5: breakpoints live in the flow's ui block (not in Undo); a run being debugged gets the change at once
  const setBreakpointList = (next: Breakpoint[]) => {
    if (!agent) return;
    patch(agent.path, (t) => ({ ...t, flow: withBreakpoints(t.flow, next) }));
    if (agent.run?.debug && !isFinished(agent.run)) api.setBreakpoints(agent.run.id, next.map(compact)).catch(fail);   // also for the run in progress
  };
  const toggleBreakpoint = (id: string) => { if (agent) setBreakpointList(toggleBreakpointIn(breakpointsOf(agent.flow), id)); };
  const running = !!agent?.run && !isFinished(agent.run);

  const dirty = current ? isDirty(current) : false;
  const closingTab = tabs.find((t) => t.path === closing) ?? null;

  // inside the console, its menu folds while an item is open, as Studio's own does
  const isOpen = !!current;
  useEffect(() => { embedded?.onEditing(isOpen); }, [isOpen]);   // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => () => embedded?.onEditing(false), []);   // eslint-disable-line react-hooks/exhaustive-deps
  // inside the console: its help panel and its <main> are used, so Studio adds neither
  const Wrap = embedded ? Fragment : HelpProvider;
  const MainTag = embedded ? "div" : "main";
  const crumbs = (
        <nav aria-label="Breadcrumb" className="st-crumbs">
          {current?.kind === "agent" && current.trail?.length
            ? current.trail.map((t, i) => <span key={i}><button type="button" className="st-crumb-link" title={"Back to " + t.name + ", at the Run agent step (line " + t.line + ")"}
                onClick={() => backTo(i)}>{t.name} › line {t.line}</button><span aria-hidden="true"> / </span></span>)
            : current ? current.path.split("/").slice(0, -1).map((p, i) => <span key={i}>{p}<span aria-hidden="true"> › </span></span>) : null}
          <span className="st-crumb-current">{current ? current.name : "Agents"}</span>
          {/* item 2 (21 Nov 2026): rename, describe or move the open item from its name */}
          {current && <button type="button" className="st-crumb-edit" aria-label={"Rename " + current.name} title="File properties: name, description, folder"
            onClick={() => setPropsFor(current.path)}><Icon name="textAa" size={13} /></button>}
          {current && <EarlierSavesButton name={current.name} onOpen={() => setEarlier(current.path)} />}
          {current && repoStates[current.path] && <span className="st-crumb-state" title={FILE_STATUS[repoStates[current.path].status]?.[1]}>{FILE_STATUS[repoStates[current.path].status]?.[0]}</span>}
          {current?.kind === "agent" && (() => {
            const callers = agents.filter((a) => a.path !== current.path && current.flow.id && (a.runs ?? []).includes(current.flow.id));
            return callers.length ? <span className="st-crumb-callers" title="Agents in this workspace with a Run agent step for this agent"> · Run by {callers.map((a, i) =>
              <span key={a.path}>{i ? ", " : ""}<button type="button" className="st-crumb-link" onClick={() => openCaller(a.path)}>{a.name || a.id}</button></span>)}</span> : null;
          })()}
          {current && dirty && <span className="st-unsaved">Unsaved</span>}
        </nav>);
  const editActions = (
        <div className="st-top-actions">
          {/* only what works today, never faded buttons: Run and Debug join here in P3 */}
          {current && <>
                <Button kind="primary" icon="save" onClick={() => save(current.path)} disabled={locked} title={isClone ? "A clone is read-only" : current.loading ? "Still loading" : withKey("Save", "app.save")}>Save</Button>
                {!agent ? null : running
                  ? <Button kind="danger" icon="close" onClick={stopRun} title={withKey("Stop the run", "run.stop")}>Stop run</Button>
                  : <>
                      <span className="st-run-split">
                        <Button kind="run" icon="play" onClick={() => startRun(false)} title={withKey("Run the agent as it is in the editor, on this computer", "run.run")}>Run</Button>
                        <Menu label="Run window" title="Run window on the desktop" align="end" items={RUN_WINDOWS.map(([k, label, about]) => ({
                          key: k, label: (runWindow === k ? "✓ " : "") + label, description: about, onSelect: () => setRunWindow(k) }))}
                          trigger={<button type="button" className="st-run-more" aria-label={"Run window: " + RUN_WINDOWS.find(([k]) => k === runWindow)?.[1]}
                            title="Run window: whether a small window shows the run on the desktop, and its size">▾</button>} />
                      </span>
                      <span className="st-run-split">
                        <Button kind="debug" icon="bug" onClick={() => startRun(true)} title={withKey("Run and stop at breakpoints, or at the first step", "run.debug")}>Debug</Button>
                        <DebugSettingsMenu settings={debugSettings} onChange={setDebugSettings} />
                      </span>
                    </>}
                {agent && !isClone && <Button kind="light" icon="globe" onClick={() => setCheckingIn([current.path])} title="Check the agent in to One CommandCenter agent repository as a new version">Check in</Button>}
                <Button kind="plain" icon="close" className="st-top-close" onClick={() => close(current.path)}>Close</Button>
              </>}
        </div>);

  return (
    <div className={embedded ? "st-embedded" : "st-app cc-app st-studio"}>
      {!embedded && <header className="st-top">
        {/* one One CommandCenter: only the editor (the dev canvas) is OneAgentStudio */}
        <TopBrand product={current ? "OneAgentStudio" : undefined} />
        {/* the page's own header names it (Agents); the bar names only an open item, as the console's bar */}
        {current ? crumbs : <span className="st-crumbs" />}
        <label className="st-search"><Icon name="search" size={14} /><input ref={searchBox} aria-label="Search items" placeholder="Search items in the workspace" value={search}
          onChange={(e) => { setSearch(e.target.value); setActive(null); }} /><span className="st-search-kbd" aria-hidden="true">{keyOf("app.search").replace("+", " ")}</span></label>
        {/* one light theme since 27 Nov 2026 (the Display menu held light, dark and this): the shortcuts on their own */}
        <button type="button" className="st-top-icon" aria-label="Keyboard shortcuts" title={"Keyboard shortcuts (" + keyOf("app.shortcuts") + ")"}
          onClick={() => setShowKeys(true)}><Icon name="keyboard" size={16} /></button>
        {/* Phase 1.9: Help, as the console's, with What's new; a dot while there are entries not seen yet */}
        <Menu label="Help" align="end" items={[
          { key: "guide", label: "User guide", description: "How to use One CommandCenter and OneAgentStudio, step by step",
            onSelect: () => window.open(helpLinks("page:user-guide").doc, "_blank", "noopener,noreferrer") },
          { key: "news", label: "What's new" + (hasUnseen(news, newsSeen) ? " (new)" : ""), description: "What changed in this release", onSelect: openNews },
          { key: "keys", label: "Keyboard shortcuts", description: "Every key, and single-key shortcuts on or off", shortcut: keyOf("app.shortcuts"), onSelect: () => setShowKeys(true) }]}
          trigger={<button type="button" className="st-top-icon st-help-menu" aria-label={hasUnseen(news, newsSeen) ? "Help, What's new has new entries" : "Help"} title="Help">
            <Icon name="help" size={16} />{hasUnseen(news, newsSeen) && <span className="st-news-dot" aria-hidden="true" />}</button>} />
        {editActions}
      </header>}
      {propsFor && (() => {
        const t = tabs.find((x) => x.path === propsFor);
        if (!t) return null;
        const clone = repoStates[t.path]?.status === "cloned";
        return <FileProperties key={propsFor} path={t.path} name={t.kind === "agent" ? (t.flow.name || t.name) : t.name}
          description={t.kind === "agent" ? t.flow.description : undefined} tree={tree} isAgent={t.kind === "agent"}
          readOnly={clone ? "A clone is read-only: copy it to Private to rename it." : undefined}
          onSave={(next) => saveProps(t.path, next)} onClose={() => setPropsFor(null)} />;
      })()}
      {error && <Notice kind="error" text={error} onClose={() => setError(null)} />}
      {notice && !error && <Notice text={notice} onClose={() => setNotice(null)} />}
      <MinorNotices />
      {/* S1: the runner's update waits until OneAgentStudio on its own is closed */}
      {!embedded && <UpdateNotice api={api} waitingAtStart={!!info?.update_waiting} unsaved={tabs.filter(isDirty).map((t) => t.name)}
        keepDrafts={drafts.seconds > 0 ? drafts.flush : undefined} />}

      <Wrap><div className={embedded ? "st-body st-embedded-body" : "st-body"}>
        {!embedded && <CommandMenu view={current ? null : view} editing={!!current} controlRoom={consoleAt} onView={(v) => { setView(v); setActive(null); }} />}
        {agent && !(isAiAgent(agent.flow) && !asSteps.includes(agent.path)) && <ActionsPanel packages={packages} onAdd={add} onInsert={insertPicked} simple={simple} onSimple={setSimple}
            snippets={<SnippetsPanel api={api} onInsert={insertSnippet} canInsert={!locked} />} onTrigger={(kind, where) => {
          if (where === "studio") { setAskTrigger({ kind, n: Date.now() }); return; }
          // One CommandCenter's triggers start the agent checked in there: its Create trigger, for this agent
          const cr = consoleAt;
          if (!cr) { setNotice("Connect OneAgentStudio to One CommandCenter to add this trigger."); return; }
          const url = (extra: Record<string, string> = {}) => cr + "next/#/triggers?" + new URLSearchParams({ new: kind, bot: agent.path, ...extra }).toString();
          if (kind !== "mouse_clicked") { window.open(url(), "_blank", "noopener"); return; }
          // a click trigger: the element picker first (as Capture), then Create trigger with its window and element filled in.
          // The tab opens now, while the click still counts as the person's, and gets its address after the capture.
          const tab = window.open("about:blank", "_blank");
          if (tab) tab.opener = null;
          setNotice("Hover over the control the person will click (a red frame follows the pointer), then press Ctrl+Shift+C.");
          api.captureDesktop({ timeout_seconds: 60, screenshot: false, highlight: true }).then((r) => {
            const c = (r.object ?? r) as Captured;
            const prop = (n: string) => String((c.properties ?? []).find((x) => x.name === n)?.value ?? "");
            const w = typeof c.window === "object" && c.window ? c.window : {};
            const to = url({ ...(w.title ? { window: w.title } : {}), ...(w.process ? { process: w.process } : {}),
              ...(prop("Name") ? { element_name: prop("Name") } : {}), ...(prop("ControlType") ? { element_type: prop("ControlType") } : {}),
              ...(prop("AutomationId") ? { automation_id: prop("AutomationId") } : {}) });
            if (tab) tab.location.href = to; else window.open(to, "_blank", "noopener");
            setNotice("Captured " + (prop("ControlType") || "a control") + "; finish the trigger in One CommandCenter.");
          }, (e) => { tab?.close(); fail(e); });
        }} />}
        <MainTag className={embedded ? "st-main st-embedded-main" : "st-main cc-main"}>
          {embedded && current && <div className="st-editbar">{crumbs}{editActions}</div>}
          {tabs.length > 0 && (
            <div className="st-tabs" role="tablist" aria-label="Open items">
              {tabs.map((t) => (
                <div key={t.path} className={`st-tab${t.path === active ? " is-active" : ""}`} onContextMenu={(e) => { e.preventDefault(); setTabMenuAt(pointerOf(e)); setTabMenu(t.path); }}>
                  <Menu label={"Tab " + t.name + " menu"} open={tabMenu === t.path} at={tabMenuAt} onOpenChange={(o) => setTabMenu(o ? t.path : null)}
                    items={[
                      { key: "rename", label: "Rename…", onSelect: () => setPropsFor(t.path) },
                      { key: "props", label: "File properties…", onSelect: () => setPropsFor(t.path) },
                      { key: "earlier", label: "Earlier saves…", onSelect: () => setEarlier(t.path) },
                      { key: "show", label: "Show in the Agents list", onSelect: () => { showInList(api, t.path); setActive(null); } },
                      { key: "close", label: "Close", separatorBefore: true, onSelect: () => close(t.path) },
                      { key: "others", label: "Close others", onSelect: () => tabs.filter((x) => x.path !== t.path).forEach((x) => close(x.path)) },
                    ]}
                    trigger={<span className="st-tab-menu-anchor" aria-hidden="true" />} />
                  <button type="button" role="tab" aria-selected={t.path === active} onClick={() => setActive(t.path)}>
                    {t.name}{isDirty(t) && <span className="st-dot" aria-label="unsaved changes" title="Unsaved changes"> ●</span>}
                  </button>
                  <button type="button" className="st-tab-close" aria-label={"Close " + t.name} onClick={() => close(t.path)}><Icon name="close" size={12} stroke={2.6} /></button>
                </div>
              ))}
            </div>
          )}
          {current?.loading && <div className="st-loading-bar" role="status">
            <span className="st-loading-line" aria-hidden="true" />Loading… {current.name} is read-only until its toolkits and checks are ready.</div>}
          {current && drafts.offers[current.path] && (() => {
            const saved = current.kind === "agent" ? JSON.parse(current.saved) as Flow : current.saved, path = current.path, d = drafts.offers[path];
            return <DraftOffer key={"draft:" + path} api={api} draft={d} name={current.name} current={saved} packages={packages} disabled={locked} onError={fail}
              onRestore={async () => { putBack(path, await drafts.restore(path)); setNotice("Your changes from " + whenText(d.at) + " are back. Save to keep them."); }}
              onDiscard={() => drafts.discard(path)} />; })()}
          {!current && <DraftsStrip drafts={Object.values(drafts.offers)} onOpen={openPath} />}
          {agent && isAiAgent(agent.flow) && !asSteps.includes(agent.path)
            ? <AiAgentEditor key={agent.path} api={api} flow={agent.flow} onEdit={(f) => edit(f)} agents={agents} connections={connections}
                onNewConnection={() => setWizard(true)} run={agent.run} onTry={(request) => go(agent.path, { request }, false)}
                onShowSteps={() => setAsSteps([...asSteps, agent.path])} />
            : agent
            ? <>{repoStates[agent.path]?.status === "cloned" && <div className="st-ai-note st-clone-note" role="status">
                <span><strong>Read-only clone.</strong> It follows the repository. To change it, check it out or copy it.</span>
                <Button kind="secondary" onClick={() => checkOut(repoStates[agent.path].path, agent.path).catch(fail)}>Check out</Button>
                <Button kind="secondary" onClick={() => setCopyingClone(repoStates[agent.path].path)}>Copy to Private…</Button></div>}
              {isAiAgent(agent.flow) && <div className="st-ai-note"><span>This is an AI agent, shown as its steps.</span>
                <Button kind="secondary" icon="spark" onClick={() => setAsSteps(asSteps.filter((p) => p !== agent.path))}>Open in the AI agent editor</Button></div>}
              <AgentView key={agent.path} flow={agent.flow} packages={packages} selected={agent.selected} askTrigger={askTrigger}
                list={agent.list ?? null} onList={(l) => patch(agent.path, (t) => ({ ...t, list: l }))}
                onSelect={(ids) => patch(agent.path, (t) => ({ ...t, selected: ids }))} onEdit={edit} onInsert={insert}
                problems={agent.problems} checked={agent.checked} api={api} path={agent.path}
                run={agent.run} breakpoints={breakpointsOf(agent.flow).map((b) => b.step)} breakpointInfo={breakpointsOf(agent.flow)} onBreakpoints={setBreakpointList} onToggleBreakpoint={toggleBreakpoint} onStop={stopRun} onDebug={debugCommand}
                canUndo={agent.past.length > 0} canRedo={agent.future.length > 0} onUndo={undo} onRedo={redo}
                clipboard={clipboard} onClipboard={setClipboard} onRunFrom={runFrom} onRunTo={runTo} onNotice={setNotice} onError={fail}
                onOpenChild={openChild} onOpenPath={openPath} onNewConnection={() => setWizard(true)} dirty={isDirty(agent)} tabs={tabsHost}
                onChecked={(found) => patch(agent.path, (t) => ({ ...t, problems: found, checked: true }))} /></>
            : item
            ? <ItemView key={item.path} tab={item} tree={tree} onChange={editItem} canUndo={item.past.length > 0} canRedo={item.future.length > 0} onUndo={undo} onRedo={redo}
                api={api} packages={packages} onSave={() => save(item.path)} onExtraction={() => makeExtraction(item)}
                onCopyStep={(step, label) => { setClipboard({ steps: [{ id: "s1", ...step }], variables: [], system: false }); setNotice("Copied a “" + label + "” step. Open an agent and paste it (Ctrl+V or Paste)."); }} />
            : tree
              ? <Automation view={view} tree={tree} onPublic={embedded?.onPublic} startNew={embedded?.startNew}
                  publicCount={publicCount}
                  publicView={embedded ? undefined : <PublicRepository api={api} status={cr} home={crHome} onStatus={setCr} onCheckOut={checkOut} onOpenLocal={openLocal} onCount={setPublicCount}
                    request={repoLink} onRequestDone={() => setRepoLink(null)} onNotice={setNotice} onError={fail} compare={compareHost} />} onRepoLink={setRepoLink} search={search} blueprints={blueprints.filter((b) => allInstalled([...b.steps, ...(b.subflows ?? []).flatMap((s) => s.steps), ...(b.onError?.steps ?? [])], packages))} onOpen={open} onCreated={created} onNewFolder={(p) => setNewFolderIn(p)} onDelete={setDeleting}
                  repo={cr.connected ? { states: repoStates, onCheckIn: setCheckingIn, onUndo: (local, repoPath) => setUndoing({ local, repoPath }), onRevert: setReverting } : undefined}
                  api={api} onMoved={moved} onChanged={() => { loadStates(); return reloadTree(); }} onNotice={setNotice} onError={fail} />
              : treeError
              ? <PageRetry.Provider value={loadAll}><div className="st-pad"><PageError text={"The workspace could not be loaded. " + treeError} /></div></PageRetry.Provider>
              : <WorkspaceSkeleton />}
        </MainTag>
        {!embedded && <HelpPanel page={active ?? view} links={!active ? <HelpLinks k={"studio:agents-" + agentsTab()} long /> : undefined} />}
        {embedded && repoHost && <div hidden><PublicRepository api={api} status={cr} home={crHome} onStatus={setCr} onCheckOut={checkOut} onOpenLocal={openLocal}
          request={repoLink} onRequestDone={() => setRepoLink(null)} onNotice={setNotice} onError={fail} /></div>}
        {showKeys && <ShortcutsDialog app="studio" onClose={() => setShowKeys(false)} />}
        {newsFrom !== null && <WhatsNewDialog entries={news} seen={newsFrom} onClose={() => setNewsFrom(null)} />}
        {palette && <CommandPalette commands={paletteCommands()} onClose={() => setPalette(false)} />}
        {copyingClone && <CopyToPrivate api={api} path={copyingClone} onClose={() => setCopyingClone(null)}
          onCopied={(local, note) => { setCopyingClone(null); openLocal(local, note).catch(fail); }} />}
      </div></Wrap>
      {/* Phase 1.5: the status bar; inside the console its own top bar does this work */}
      {!embedded && <StatusBar cr={cr} workspace={info?.workspace ?? null} unsaved={tabs.filter(isDirty).map((t) => t.name)}
        agent={agent && !(isAiAgent(agent.flow) && !asSteps.includes(agent.path)) ? { problems: agent.problems, checked: agent.checked } : null} onProblems={() => window.dispatchEvent(new Event(SHOW_PROBLEMS_EVENT))} />}

      {checkingIn && <CheckInDialog api={api} name={checkingIn.length === 1 ? displayName({ name: checkingIn[0].split("/").pop()!, path: checkingIn[0], type: "bot" }) : checkingIn.length + " items"}
        deps={checkInDeps} progress={checkInProgress} paths={checkingIn}
        status={cr} home={crHome} onStatus={setCr} onClose={() => setCheckingIn(null)} onCheckIn={checkIn}
        onSuggest={suggestInfo?.available ? suggestNote : undefined}
        suggestOff={suggestInfo && !suggestInfo.available ? suggestInfo.reason || "The AI assistant is not available." : undefined} />}
      {undoing && <Dialog open onClose={() => setUndoing(null)} title={"Undo check-out of " + undoing.local + "?"} width={480}
        footer={<><Button kind="secondary" onClick={() => setUndoing(null)}>Cancel</Button>
          <Button kind="primary" onClick={async () => { const u = undoing; setUndoing(null);
            try { await api.crUndoCheckout(u.repoPath); setNotice("Check-out undone. Your private copy stays in the workspace."); loadStates(); } catch (e) { fail(e); } }}>Undo check-out</Button></>}>
        <p>Others can check the agent out again. Your private copy stays in the workspace; changes in it are not checked in.</p>
      </Dialog>}
      {reverting && <Dialog open onClose={() => setReverting(null)} title={"Revert edits to " + reverting + "?"} width={480}
        footer={<><Button kind="secondary" onClick={() => setReverting(null)}>Cancel</Button><Button kind="danger" onClick={() => revert(reverting)}>Revert edits</Button></>}>
        <p>The private copy goes back to the checked-out version. The copy as you last saved it stays under Earlier saves; changes you have not saved are lost.</p>
      </Dialog>}
      <NewFolderDialog parent={newFolderIn} onClose={() => setNewFolderIn(null)}
        onCreate={async (name) => { await api.createFolder(newFolderIn ?? "", name); await reloadTree(); setNewFolderIn(null); }} />

      {asking && (() => {
        const tab = tabs.find((t) => t.path === asking.path);
        return tab?.kind === "agent" ? <RunDialog api={api} name={tab.name} debug={asking.debug} inputs={inputsOf(tab.flow)} credentials={vaultList} onClose={() => setAsking(null)}
          onRun={(values) => { setAsking(null); go(tab.path, values, asking.debug, asking.from); }} /> : null;
      })()}

      {wizard && connections && <ConnectionWizard api={api} existing={connections} onClose={() => setWizard(false)}
        onSaved={(c) => setConnections(c)} />}

      {deleting && (() => {
        const inside = (t: OpenTab) => deleting.some((d) => t.path === d.path || t.path.startsWith(d.path + "/"));
        const unsaved = tabs.filter((t) => inside(t) && isDirty(t));
        const one = deleting.length === 1 ? deleting[0] : null;
        const what = !one ? deleting.length + " items" : one.type === "folder" ? "the folder " + one.name + " and everything in it" : displayName(one);
        const remove = async () => {
          try {
            for (const d of deleting) await api.remove(d.path);
            drafts.removed((p) => deleting.some((d) => p === d.path || p.startsWith(d.path + "/")));
            setTabs((all) => all.filter((t) => !inside(t)));
            if (active && tabs.some((t) => t.path === active && inside(t))) setActive(null);
            setNotice("Moved " + what + " to the workspace trash.");
          } catch (e) { fail(e); }
          await reloadTree();
          setDeleting(null);
        };
        return (
          <Dialog open onClose={() => setDeleting(null)} title={"Delete " + (!one ? deleting.length + " items" : one.type === "folder" ? "folder " + one.name : displayName(one)) + "?"} width={500}
            footer={<><Button kind="secondary" onClick={() => setDeleting(null)}>Cancel</Button><Button kind="danger" icon="trash" onClick={remove}>Move to trash</Button></>}>
            <p>This moves {what} to the workspace's .trash folder. To get it back, move it out of .trash in File Explorer.</p>
            {!one && <ul className="st-delete-list">{deleting.map((d) => <li key={d.path}>{d.type === "folder" ? d.name + " (folder, with everything in it)" : displayName(d)}</li>)}</ul>}
            <TriggersOf api={api} paths={deleting.map((d) => d.path)} />
            {unsaved.length > 0 && <p className="st-error">{unsaved.map((t) => t.name).join(", ")} {unsaved.length > 1 ? "have" : "has"} unsaved changes, which will be lost.</p>}
          </Dialog>
        );
      })()}

      {conflict && (() => {
        const t = tabs.find((x) => x.path === conflict.path);
        if (!t) return null;
        const mine = t.kind === "agent" ? t.flow : t.text;
        return <SaveConflictDialog conflict={conflict} mine={mine} packages={packages} onClose={() => setConflict(null)}
          onMine={() => { files.note(conflict.path, conflict.hash); setConflict(null); save(conflict.path); }}
          onTheirs={async () => {
            setConflict(null);
            const kept = await drafts.setAside(conflict.path, mine);
            showFile(conflict.path, conflict.theirs, conflict.hash);
            setNotice("The other version of " + conflict.name + " is loaded. " + (kept ? "Yours is under Earlier saves." : "Undo brings yours back."));
          }} />;
      })()}
      {newerVersion && <VersionConflictDialog conflict={newerVersion} packages={packages} onClose={() => setNewerVersion(null)} onReplace={() => replaceNewer(newerVersion)} />}

      {earlier && (() => {
        const t = tabs.find((x) => x.path === earlier);
        return t ? <EarlierSaves api={api} path={t.path} name={t.name} current={t.kind === "agent" ? t.flow : t.text} packages={packages} locked={lockedWhy(t)} onClose={() => setEarlier(null)}
          onRestore={(content, from) => { putBack(t.path, content); setEarlier(null); setNotice("The save from " + from + " is back in the editor. Save to keep it, or Undo to go back."); }} /> : null;
      })()}

      {closingTab && (
        <Dialog open onClose={() => setClosing(null)} title={"Save changes to " + closingTab.name + "?"} width={480}
          footer={<>
            <Button kind="secondary" onClick={() => setClosing(null)}>Cancel</Button>
            <Button kind="secondary" onClick={() => { setClosing(null); forceClose(closingTab.path); }}>Don't save</Button>
            <Button kind="primary" onClick={async () => { const ok = await save(closingTab.path); setClosing(null); if (ok) forceClose(closingTab.path); }}>Save and close</Button>
          </>}>
          <p>The agent has changes that are not saved. If you close it without saving, they are lost.</p>
        </Dialog>
      )}
    </div>
  );
}

function NewFolderDialog({ parent, onClose, onCreate }: { parent: string | null; onClose: () => void; onCreate: (name: string) => Promise<void> }) {
  const [name, setName] = useState("");
  const [error, setError] = useState<string | null>(null);
  if (parent === null) return null;
  const submit = () => {
    if (!name.trim()) { setError("Give the folder a name."); return; }
    onCreate(name.trim()).catch((e) => setError(errorText(e)));
  };
  return (
    <Dialog open onClose={onClose} title="New folder" width={460}
      footer={<><Button kind="secondary" onClick={onClose}>Cancel</Button><Button kind="primary" onClick={submit}>Create folder</Button></>}>
      <form onSubmit={(e) => { e.preventDefault(); submit(); }} className="st-form">
        <Field label="Name" hint={"In " + (parent || "Workspace")}>{(id) => <TextInput id={id} autoFocus value={name} onChange={(e) => setName(e.target.value)} />}</Field>
        {error && <p role="alert" className="st-error">{error}</p>}
      </form>
    </Dialog>
  );
}

/**
 * The agent's inputs for one run: one field each with its type word, description and default; Lists, Dictionaries
 * and Tables get their own editors and a Credential is chosen from the connected vault (usability round, 14 Nov 2026).
 * Empty means "use the default".
 */
/** The run window choices beside Run (item 1, design A): its size, or none. */
const RUN_WINDOWS: ["hidden" | RunWindowSize, string, string][] = [
  ["hidden", "Hidden", "No window: follow the run in the Output panel"],
  ["small", "Small", "The agent and a progress bar"],
  ["medium", "Medium", "Also the line being run and the time"],
  ["large", "Large", "Also the last lines of the run"],
];

function RunDialog({ api, name, debug, inputs, credentials, onRun, onClose }:
  { api: StudioApi; name: string; debug: boolean; inputs: Flow["variables"] & object; credentials: () => Promise<VaultRef[]>; onRun: (values: Record<string, unknown>) => void; onClose: () => void }) {
  const [values, setValues] = useState<Record<string, unknown>>({});
  const [bad, setBad] = useState<string | null>(null);
  const run = () => { if (!bad) onRun(values); };
  return (
    <Dialog open onClose={onClose} title={(debug ? "Debug " : "Run ") + name} width={620}
      footer={<><Button kind="secondary" onClick={onClose}>Cancel</Button>
        <Button kind={debug ? "debug" : "run"} icon={debug ? "bug" : "play"} disabled={!!bad} onClick={run}>{debug ? "Debug" : "Run"}</Button></>}>
      <form className="st-form" onSubmit={(e) => { e.preventDefault(); run(); }}>
        <p className="st-muted">The agent runs on this computer, as it is in the editor (saved or not).</p>
        <AgentInputs inputs={inputs} value={values} onChange={setValues} credentials={credentials} onJsonError={setBad}
          browse={(input, current, use) => <PathBrowse api={api} folder={isFolderField("", input.name)} repo={false} start={current.trim().startsWith("$") ? "" : current} onPick={(p) => use(p)} />} />
        <button type="submit" hidden />
      </form>
    </Dialog>
  );
}

/**
 * A form, workflow, document type, Prompt Skill or script in its editor. JSON items are edited as data and written
 * back with two-space indents (as the server writes them); a file that is not valid JSON opens as text to repair.
 */
function ItemView({ tab, tree, onChange, canUndo, canRedo, onUndo, onRedo, api, packages, onSave, onExtraction, onCopyStep }:
  { tab: ItemTab; tree: WorkspaceNode | null; onChange: (text: string) => void; canUndo: boolean; canRedo: boolean; onUndo: () => void; onRedo: () => void;
    api: StudioApi; packages: PackageManifest[]; onSave: () => Promise<boolean>; onExtraction: () => void; onCopyStep: (step: Omit<FlowStep, "id">, label: string) => void }) {
  const [scriptRun, setScriptRun] = useState<{ busy: boolean; status?: string; output?: string; error?: string; exit?: unknown } | null>(null);
  const loadAgents = useCallback(() => api.agents(), [api]);
  let data: Record<string, unknown> | null = null;
  if (tab.itemType !== "script") { try { data = JSON.parse(tab.text); } catch { data = null; } }
  const set = (d: Record<string, unknown>) => onChange(JSON.stringify(d, null, 2));
  const ext = tab.path.split(".").pop()?.toLowerCase() ?? "";
  const cmd = tab.itemType === "script" ? SCRIPT_ACTION[ext] : undefined;
  const runnable = !!cmd && packages.some((p) => p.id === cmd.action.split("/")[0] && p.actions.some((a) => a.id === cmd.action.split("/")[1]));
  /** Runs the saved script once, as an agent's script step would, and shows what it printed. */
  const runScript = async () => {
    if (!cmd) return;
    if (tab.text !== tab.saved && !(await onSave())) return;
    setScriptRun({ busy: true });
    try {
      const r = await runOnce(api, oneStep(cmd.action, { file: tab.path, fail_on_error: false }, { output: "output", error_output: "error_output", exit_code: "exit_code" }), {}, 120000);
      setScriptRun({ busy: false, status: r.status, output: String(r.outputs?.output ?? ""), error: runErrorText(r.error, String(r.outputs?.error_output ?? "")), exit: r.outputs?.exit_code });
    } catch (e) { setScriptRun({ busy: false, status: "failed", error: errorText(e) }); }
  };
  return (
    <div className="st-item-wrap">
      <div role="toolbar" aria-label="Edit" className="st-edit-bar st-item-bar">
        <button type="button" className="st-tool" aria-label="Undo" title={withKey("Undo", "app.undo")} disabled={!canUndo} onClick={onUndo}><Icon name="undo" size={16} /></button>
        <button type="button" className="st-tool" aria-label="Redo" title={withKey("Redo", "app.redo")} disabled={!canRedo} onClick={onRedo}><Icon name="redo" size={16} /></button>
        {cmd && <>
          <span className="st-bar-gap" />
          {runnable && <Button kind="run" icon="play" onClick={runScript} disabled={scriptRun?.busy}>{scriptRun?.busy ? "Running…" : "Run script"}</Button>}
          <Button kind="plain" onClick={() => onCopyStep({ action: cmd.action, args: { file: tab.path } }, cmd.name)}>Copy as an agent step</Button>
        </>}
        {tab.itemType === "document" && <><span className="st-bar-gap" /><Button kind="secondary" onClick={onExtraction}
          title="An agent that reads a document and extracts these fields with AI">Create extraction agent</Button></>}
        <span className="st-steps-meta">{{ form: "Form", process: "Workflow", document: "Document type", objects: "Object repository", skill: "Prompt Skill", script: SCRIPT_LANGUAGE[ext] ?? "Script" }[tab.itemType as string] ?? "File"}</span>
      </div>
      {tab.itemType === "script" || !data
        ? <>{!data && tab.itemType !== "script" && <p className="st-alert" role="alert">This file is not valid JSON, so it opens as text. Repair it and save.</p>}
            <TextEditor text={tab.text} onChange={onChange} path={tab.path} language={tab.itemType === "script" ? SCRIPT_LANGUAGE[ext] ?? "Script" : "Text"} />
            {scriptRun && !scriptRun.busy && <section className="st-card st-script-out" aria-label="Script output">
              <h2>Output <span className={"st-run-state is-" + (scriptRun.status === "success" ? "success" : "failed")}>{scriptRun.status === "success" ? "Done" : scriptRun.status}</span>
                {scriptRun.exit !== undefined && <span className="st-muted"> exit code {String(scriptRun.exit)}</span>}</h2>
              <pre>{scriptRun.output || "(nothing printed)"}</pre>
              {scriptRun.error && <pre className="st-error">{scriptRun.error}</pre>}
            </section>}</>
        : tab.itemType === "form" ? <FormEditor data={data} onChange={set} />
        : tab.itemType === "process" ? (WorkflowEditorPart ? <WorkflowEditorPart data={data} onChange={set} tree={tree} agents={loadAgents}
            readItem={(p: string) => api.item(p).then((x) => x.text)} evaluate={(e: string, v: Record<string, unknown>) => api.formulaPreview(e, v)} />
          : <p className="st-alert" role="alert">Workflows are a module that is not installed here, so this file opens as text only. Install the Orchestration module to design workflows.</p>)
        : tab.itemType === "document" ? <DocumentEditor data={data} onChange={set} />
        : tab.itemType === "objects" ? <ObjectRepositoryEditor data={data} onChange={set} />
        : <SkillEditor data={data} onChange={set} name={tab.path.split("/").pop()!.replace(/\.json$/i, "")} />}
    </div>
  );
}

/**
 * While the workspace loads (Phase 1.10): the Agents page's shape in grey bars, a folder tree on the left and rows on
 * the right, instead of a blank page. Busy for screen readers, with a hidden "Loading the workspace" label.
 */
function WorkspaceSkeleton() {
  const bar = (w: string, i: number) => <span key={i} className="st-skel-bar" style={{ width: w }} />;
  return (
    <section className="st-page st-skel" aria-busy="true" aria-label="Loading the workspace">
      <span className="st-sr">Loading the workspace</span>
      <div className="st-skel-head" aria-hidden="true">{bar("120px", 0)}</div>
      <div className="st-page-body" aria-hidden="true">
        <div className="st-skel-tree">{["70%", "55%", "62%", "48%", "66%"].map((w, i) => <div key={i} className="st-skel-row" style={{ paddingLeft: 10 + (i % 3) * 14 }}>{bar(w, i)}</div>)}</div>
        <div className="st-skel-list">{[0, 1, 2, 3, 4, 5, 6].map((i) => <div key={i} className="st-skel-row">{bar(["38%", "52%", "30%", "46%", "41%", "34%", "49%"][i], 0)}{bar("14%", 1)}{bar("18%", 2)}</div>)}</div>
      </div>
    </section>
  );
}
