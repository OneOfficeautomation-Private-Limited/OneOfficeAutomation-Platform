import { noAnswer, withFix } from "./cr";
/**
 * Typed client for the Studio API. The screens call the server only through here. The base is the folder the API
 * lives in: locally Studio's own /api/ (or /studio/api/ under `ooa server`); later One CommandCenter (V2).
 */

export type ApiError = { code: string; message: string; hint?: string; suggestedFix?: string | null };

/**
 * What to show for a failure (error batch E1, 13 Nov 2026): an API failure's message already carries what to do
 * (withFix), any other error its own message, never "Error: ..." from String(e).
 */
export function errorText(e: unknown): string { return e instanceof Error ? e.message : String(e); }

/** A run's or check's error (code, message, suggested fix) as one line with what to do. */
export function runErrorText(err: { message?: string | null; suggestedFix?: string | null; code?: string } | null | undefined, otherwise = ""): string {
  if (!err?.message) return otherwise;
  return withFix({ message: err.message, suggestedFix: err.suggestedFix ?? undefined });
}

export class ApiFailure extends Error {
  constructor(readonly status: number, readonly error: ApiError) { super(withFix({ ...error, suggestedFix: error.suggestedFix ?? undefined })); }
}

export type WorkspaceNode = {
  name: string; path: string; type: "folder" | "bot" | "form" | "process" | "document" | "objects" | "skill" | "script" | "file";
  kind?: "TaskBot" | "ApiTask"; modified?: string; size?: number; platform?: "Windows" | "Any"; children?: WorkspaceNode[];
};

/** One input or output of an action, as the toolkit catalogue describes it (JSON Schema plus OOA's own keys). */
export type FieldSpec = {
  type?: string; description?: string; default?: unknown; enum?: unknown[]; examples?: unknown[]; minimum?: number; maximum?: number;
  "x-ooa-type"?: string; "x-ooa-label"?: string;
  /** Shown only when another input has one of these values, e.g. { iterator: ["while"] }. */
  "x-ooa-visible-when"?: Record<string, unknown[]>;
  /** Names the input had before it was renamed; Studio moves a value under one to the current name. */
  "x-ooa-former-names"?: string[];
  /** The value a new step gets (the safer default); saved steps keep "default". */
  "x-ooa-new-step-default"?: unknown;
  /** How a ticked Yes/No looks: danger (replaces or removes), add (creates or adds) or plain. */
  "x-ooa-tone"?: "danger" | "add" | "plain";
  /** A Text field that may also take a vault reference. */
  "x-ooa-accepts-credential"?: boolean;
};
/** A command panel's entry: a field, a choice of options each showing its own fields, or a tick box that shows its fields. */
export type PanelEntry = string | { choice: string; options: { label: string; fields: string[] }[] } | { tick: string; fields: string[] };
export type ActionManifest = {
  id: string; name: string; category?: string; description?: string;
  inputs?: { properties?: Record<string, FieldSpec>; required?: string[] };
  /** What the action gives back, by name: the toolkits' manifest lists them flat ({text: {...}}), not under "properties". */
  outputs?: Record<string, FieldSpec>;
  "x-ooa-panel"?: { main?: PanelEntry[]; more?: PanelEntry[] };
};

/**
 * An action's outputs by name. The manifest lists them flat; an older form wrapped them in "properties" (kept readable).
 * Reading only the wrapped form hid "Save results in" for every toolkit action (16 Nov 2026).
 */
export function actionOutputs(spec?: { outputs?: unknown } | null): Record<string, FieldSpec> {
  const o = spec?.outputs;
  if (!o || typeof o !== "object") return {};
  const m = o as Record<string, unknown>;
  const p = m.properties;
  const wrapped = Object.keys(m).length === 1 && !!p && typeof p === "object" && !("x-ooa-type" in (p as object)) && !("description" in (p as object));
  return (wrapped ? p : m) as Record<string, FieldSpec>;
}
export type PackageManifest = { id: string; name: string; version: string; description?: string; actions: ActionManifest[]; conditions?: ActionManifest[]; iterators?: ActionManifest[] };

/** A variable: in_out is both an input and an output; local (or none) is a working value inside the agent. */
export type FlowVariable = { name: string; type: string; direction?: "input" | "output" | "in_out" | "local"; default?: unknown; description?: string;
  required?: boolean; enum?: unknown[]; kpi?: boolean;
  /** Phase 2.12: the value is masked in logs, events, debug views and run history. */
  private?: boolean };
/** A saved connection: a connector's address and settings, with vault references (folder/credential/attribute) for its secrets. */
export type SavedConnection = { name: string; package: string; description?: string; values?: Record<string, unknown>; credentials?: Record<string, string> };
/** A custom connector made from an OpenAPI, Swagger or Postman file (in the workspace's connectors folder). */
export type ConnectorSummary = { name: string; title?: string; operations?: number; server?: string; error?: string };
export type ConnectorOperation = { id: string; name: string; method: string; path: string; tags?: string[];
  parameters?: { name: string; required?: boolean; default?: unknown }[]; body?: { example?: unknown }; result?: { binary?: boolean } };
export type ConnectorDef = { name: string; title?: string; server?: string; operations: ConnectorOperation[] };
/** An open window: a browser tab (with the extension's tab id, or a debugging endpoint) or an application window. */
/** A file or folder on this computer (OneAgentStudio's Browse…). */
export type FsEntry = { name: string; path: string; dir: boolean };
/** A folder's contents, its parent, and the places to start from (drives, home, the workspace). */
export type FsListing = { path?: string; parent?: string; entries: FsEntry[]; places: { name: string; path: string }[] };
/** A credential in One CommandCenter's vault the person may use: folder (locker), credential and attribute, never its value. */
export type VaultCredentialRef = { locker: string; name: string; attribute: string };
export type OpenWindow = { title?: string; url?: string; browser?: string; source?: "browser" | "application"; process?: string;
  tab_id?: number; connector?: boolean; endpoint?: string };
/** Values every agent can read: $sys.* from the platform, $global.* shared by all agents. */
export type Builtins = { sys: Record<string, unknown>; global: Record<string, unknown> };
export type FlowStep = {
  id: string; action: string; args?: Record<string, unknown>; out?: Record<string, string>; disabled?: boolean; note?: string;
  /** A saved connection that supplies the connector's address and sign-in. */
  connection?: string;
  /** If the step fails: log it and go on (C3), and trying an action again. */
  continueOnError?: boolean; retry?: RetryPolicy;
  children?: FlowStep[]; elseIf?: { condition?: unknown; children?: FlowStep[] }[]; else?: FlowStep[]; catch?: { codes?: string[]; as?: string; message_to?: string; line_to?: string; continueOnError?: boolean; screenshot?: boolean | string; rethrow?: boolean; children?: FlowStep[] }[]; finally?: FlowStep[];
  /** Switch: the cases, tried in order (a case value is a value to compare, or a condition when match is expression), and the default steps. */
  cases?: { values?: unknown[]; children?: FlowStep[] }[]; default?: FlowStep[];
  /**
   * G1: Watch for interruptions (core/interrupt_scope) and a trigger loop (core/loop over "triggers") hold
   * handlers: each with its own steps, run when its condition (when) becomes true, or for each event of its trigger.
   */
  handlers?: FlowHandler[];
  /** State machine: named states, each with entry steps and transitions tried in order (one without "when" is the default); a final state ends it. */
  states?: FlowState[];
};
/** A state of a State machine step. */
export type FlowState = { name: string; description?: string; final?: boolean; entry?: FlowStep[]; transitions?: FlowTransition[] };
/** A way out of a state: taken when its condition is true (always, without one); its steps run on the way to state `to`. */
export type FlowTransition = { to: string; when?: unknown; steps?: FlowStep[] };
/** How the agent is shown, kept apart from what it does: folded blocks (as Classic Studio keeps them). */
export type FlowUi = { collapsed?: string[]; breakpoints?: (string | Breakpoint)[]; [key: string]: unknown };
/**
 * A breakpoint with options (Phase 2.5): switched off (kept, skipped), a condition that must be true, the hit it stops
 * on, or a log message (a logpoint: writes to the run log, with $name$ filled in, and does not stop).
 */
export type Breakpoint = { step: string; enabled?: boolean; condition?: string; hitCount?: number; log?: string };
/** A named list of steps inside an agent, run by a Run subflow step; it shares the agent's variables. */
export type Subflow = { name: string; description?: string; steps: FlowStep[] };
export type Flow = { kind: string; id: string; name: string; description?: string; tags?: string[]; variables?: FlowVariable[]; steps: FlowStep[]; subflows?: Subflow[]; onError?: FlowOnError; ui?: FlowUi;
  /** Files kept in One CommandCenter that go to the runner with the agent, at the same path (F1, server files). */
  files?: string[];
  /** The agent's default when a step fails outside a Try (C3): stop or continue, and trying actions again. */
  errorHandling?: { default?: "stop" | "continue"; retry?: RetryPolicy } };
/** Trying a failed action again: up to max more times, delayMs between (doubled each time when exponential), for the codes named ("*" any; none: temporary errors). */
export type RetryPolicy = { max?: number; backoff?: "fixed" | "exponential"; delayMs?: number; codes?: string[] };

/**
 * The agent's error handler: steps that run once when an error no Try block caught ends the run, while its windows and
 * files are still open; then the run fails with that error (fail, the default) or ends as succeeded with a warning.
 */
export type FlowOnError = { as?: string; message_to?: string; line_to?: string; steps: FlowStep[]; then?: "fail" | "succeed"; screenshot?: boolean | string };

/** An agent to start from (Create > Start from): its variables and steps are copied into the new agent. */
/** One entry of Help > What's new (Phase 1.9): when, what, one line, and a docs page (a path under the docs address). */
export type WhatsNewEntry = { date: string; title: string; text: string; doc?: string };
/** Phase 2.10: a named group of steps to insert again, with the variables they use. */
export type Snippet = { name: string; description?: string; steps: FlowStep[]; variables: FlowVariable[]; builtIn?: boolean };
/** Phase 2.11: a Run agent step in a caller that maps a renamed input (inputs) or output (output_map); clash when the new name is already there. */
export type RenameIoKey = { where: "inputs" | "output_map"; from: string; to: string; clash: boolean };
export type RenameIoCaller = { path: string; name: string; steps: { step: string; line: number; keys: RenameIoKey[] }[]; readOnly?: string };
export type RenameIoResult = { callers: RenameIoCaller[]; repositoryOnly: { path: string; folder: string }[]; hiddenCallers?: number;
  changed?: { path: string; keys: number }[]; skipped?: { path: string; why: string }[] };
export type Blueprint = { id: string; name: string; description: string; variables: FlowVariable[]; steps: FlowStep[]; subflows?: Subflow[]; onError?: FlowOnError };

/** Something the check on save found: the step, the field, what is wrong and how to fix it. */
export type Problem = { stepId?: string; path?: string; message: string; suggestedFix?: string;
  /** Phase 2.8: the code analysis rule that found it (empty_catch, …); schema problems have none. */
  rule?: string;
  /** Phase 2.8: how serious; schema problems are errors. */
  severity?: "error" | "warning" | "info" };
/** Phase 2.8: code analysis of an agent for the Problems tab (POST cr/analyze). */
export type CodeAnalysisReport = { violations: { rule: string; severity: string; step?: string | null; message: string }[];
  /** The policy used: the folder's when signed in, else the default. */
  policy?: string;
  /** False: run here with the built-in rules, because Studio is not signed in to One CommandCenter. */
  signed_in: boolean };

/** One thing a run reported: a step started, finished or failed, a log line, a variable set, the run ended. */
export type RunEvent = { seq: number; type: string; stepId?: string | null; ts?: string; data?: Record<string, unknown> };
export type RunError = { code: string; message: string; suggestedFix?: string | null; stepId?: string };
export type FormulaPreview = { value?: unknown; text?: string; type?: string; missing?: string[]; error?: { code: string; message: string } };
export type RunResult = { status: string; outputs?: Record<string, unknown>; error?: RunError | null; durationMs?: number; stepsExecuted?: number };
/** Where a debugged run is stopped, and the values it holds there. */
export type DebugState = { stepId: string; action: string; reason?: string; variables?: Record<string, unknown>;
  /** The agent it stopped in (its id) and how deep: 0 the agent being debugged, 1 an agent it runs, and so on. */
  automation?: string; depth?: number;
  /** Stopped by Break when a step fails (Phase 2.7): the step's error, masked; the reason then starts "step failed". */
  error?: { code?: string; message?: string; fix?: string } };
export type RunState = { run_id: string; state: string; debug?: DebugState; elapsed_ms: number; events: RunEvent[]; result?: RunResult };
/** One expression worked out at a pause (Phase 2.6): its value, or why it could not be. */
export type EvalResult = { expression: string; value?: unknown; error?: { code: string; message: string } };
/**
 * How a run starts: debugging (with breakpoints), from a step (start_at) or only one step (only_step); the skipped
 * steps' variables take the values the last run here had at that step, unless carry_over is false (their defaults).
 */
/** run_window (item 1, 21 Nov 2026): the run window on the desktop for a run that is not debugged; false or absent: none. */
export type RunWindowSize = "small" | "medium" | "large";
export type RunOptions = { debug?: boolean; breakpoints?: (string | Breakpoint)[]; stopAtStart?: boolean; start_at?: string; only_step?: string; carry_over?: boolean;
  /** Debug only: a one-time breakpoint on this step (the step menu's Run to here, Phase 1.6). */
  run_to?: string;
  /** Debug settings (Phase 2.7), debug runs only: a wait before each step, outlined UI targets, a stop when a step fails. */
  step_delay_ms?: number; highlight_targets?: boolean; break_on_failure?: boolean;
  run_window?: false | { size: RunWindowSize } };
/** One handler of Watch for interruptions (when, max_times) or of a trigger loop (trigger, args, as). */
export type FlowHandler = { name?: string; when?: unknown; max_times?: number; trigger?: string; args?: Record<string, unknown>; as?: string; disabled?: boolean; children?: FlowStep[] };
export type DebugCommand = "continue" | "stepOver" | "stepInto" | "stepOut";

/** Starts an agent on its own: a file arriving in a folder, a schedule, or a call to a webhook address. */
export type Trigger = {
  id: string; name?: string; bot: string; type: "file" | "schedule" | "webhook"; enabled?: boolean;
  folder?: string; pattern?: string; every_minutes?: number; daily_at?: string; secret?: string;
  /** Why it cannot start its agent now; it starts working by itself once the reason is gone. */
  problem?: { code: string; message: string; suggested_fix?: string };
};

/** An agent of the workspace, by the id other agents and AI agents call it with. */
/** An agent of the workspace, with its variables and the agent ids its Run agent steps run. */
export type AgentSummary = { path: string; id: string; name: string; variables: FlowVariable[]; runs?: string[] };
/** What an agent needs and who uses it: one entry per item, with the step that uses it. */
export type Dependency = { path?: string; name?: string; step?: string; missing?: boolean };
export type Dependencies = { bots: Dependency[]; scripts: Dependency[]; skills: Dependency[]; files: Dependency[]; usedBy: Dependency[] };
/** Steps the assistant proposes from a description, with notes and the problems the check found. */
export type Proposal = { steps?: FlowStep[]; variables?: FlowVariable[]; notes?: string; problems?: Problem[] };
/**
 * A model connection: a provider, model and address kept in one place, used by name. The key is never in the file:
 * an environment variable name, or a vault reference {"$credential": "folder/credential/attribute"}.
 */
export type ModelConnection = { name: string; provider: string; model?: string; base_url?: string; api_key_env?: string; api_key?: { $credential: string }; description?: string };
export type ModelConnections = { default: string; connections: ModelConnection[] };
/** An outside tool (MCP server or A2A agent) in One CommandCenter's registry, as Studio's picker gets it: no address. */
export type OutsideToolEntry = { name: string; kind: string; folder: string | null; description?: string | null; enabled: boolean };

/** One CommandCenter link: signed in or not, and when Studio and One CommandCenter run together, the browser's own sign-in. */
export type CrStatus = { connected: boolean; url?: string | null; user?: { username: string; /** False: this person may not replace a live version (and no approval is asked for instead). */ may_replace_live?: boolean } | null; sameServer?: boolean };
/** An agent in One CommandCenter agent repository (the public one): its latest version, and who has it checked out. */
/** The repository's facts for a list's columns (the Public list): labels, code analysis, platform, size, who changed it last. */
export type RepoFacts = { labels?: { label: string; version: number }[]; analysis?: { errors: number; warnings: number }; platform?: "Windows" | "Any";
  size?: number; updated?: string; updated_by?: string };
export type RepoAgent = { path: string; latest_version: number; production_version?: number | null; locked_by?: string | null } & RepoFacts;
/** A private copy's state against the repository (statuses, 1 Nov 2026). "linked": signed out, so the locks are not known. */
export type RepoState = { status: "new" | "linked" | "checked_out" | "checked_out_edited" | "checked_in" | "edited" | "cloned"; path: string; locked_by?: string;
  latest_version?: number; production_version?: number | null } & RepoFacts;
/** A file kept in One CommandCenter's repository. */
export type RepoFile = { path: string; folder?: string; size?: number; updated?: string; updated_by?: string; version?: number };
export type RepoVersion = { version: number; author: string; created: string; comment?: string };
/**
 * Phase 4.4: what Suggest sends for a "What changed" note: steps, variables and settings by name (a step also by its
 * command, a changed one with its changed fields' names), never a value.
 */
export type ChangeOutline = {
  steps: { change: "added" | "removed" | "moved" | "changed"; name: string; action: string; fields?: string[] }[];
  variables: { change: "added" | "removed" | "changed"; name: string; fields?: string[] }[];
  settings: string[];
};
/** A check-in: the new version, and whether it became live or waits for approval first. */
export type CheckIn = { path: string; version: number; local: string; production: boolean; production_request?: unknown };

/** update_waiting (S1): this computer's runner has an update ready that waits until OneAgentStudio is closed. */
/** Unsaved changes kept from before: the item, when, and whether its saved file changed since (item 2, 23 Dec 2026). */
export type DraftInfo = { path: string; at: string; changed?: boolean };
/** One of the last saves of an item on this computer; draft: unsaved changes that were set aside. */
export type EarlierSave = { id: string; at: string; size: number; draft?: boolean };

export type StudioInfo = { product: string; edition: string; workspace: string; controlRoom: string | null; update_waiting?: boolean };

/** The kinds of item that "Create" makes, as the Studio API names them. */
/** AiAgent is an agent file made from the AI agent template (one Run AI agent step); see studio/aiAgent.ts. */
export type NewItemKind = "TaskBot" | "AiAgent" | "ApiTask" | "form" | "process" | "document" | "objects" | "skill" | "script-python" | "script-powershell";
/** An element of a shared object repository (G42), used by a step in place of its own captured object. */
export type ObjectRef = { repository: string; element: string };
/** Every object repository in the workspace with its elements ("Application/Screen/Element"). */
export type RepoCatalogue = { path: string; name: string; elements: { element: string; description: string; technology: string }[] }[];

export function defaultBase(href = location.href): string {
  // the new Studio is served at <base>/ (the preview was at <base>/next/), its API at <base>/api/
  const folder = new URL(".", href);
  return new URL(folder.pathname.endsWith("/next/") ? "../api/" : "api/", folder).toString();
}

export class StudioApi {
  constructor(private readonly base = defaultBase(), private readonly fetcher: typeof fetch = (...a) => fetch(...a)) {}

  private async call<T>(method: string, route: string, body?: unknown): Promise<T> {
    let res: Response;
    try {
      res = await this.fetcher(this.base + route, {
        method, credentials: "same-origin",
        headers: body === undefined ? undefined : { "Content-Type": "application/json" },
        body: body === undefined ? undefined : JSON.stringify(body),
      });
    } catch { throw new ApiFailure(0, noAnswer("OneAgentStudio", 0)); }
    const text = await res.text();
    let data: { error?: ApiError } = {};
    try { data = text ? JSON.parse(text) : {}; }
    catch { throw new ApiFailure(res.status, res.ok ? { code: "HTTP.NOT_JSON", message: "OneAgentStudio answered with a page instead of data", suggestedFix: "Reload the page; if it keeps happening, check the address you use." } : noAnswer("OneAgentStudio", res.status, res.statusText)); }
    if (!res.ok) throw new ApiFailure(res.status, data.error ?? noAnswer("OneAgentStudio", res.status, res.statusText));
    return data as T;
  }

  info() { return this.call<StudioInfo>("GET", "info"); }
  /** Update now (S1): OneAgentStudio on its own closes, so the runner's waiting update can go in. */
  close() { return this.call<{ closing: boolean }>("POST", "close"); }
  async tree() { return (await this.call<{ tree: WorkspaceNode }>("GET", "tree")).tree; }
  async packages() { return (await this.call<{ packages: PackageManifest[] }>("GET", "packages")).packages; }
  async bot(path: string) { return (await this.call<{ flow: Flow }>("GET", "bot?path=" + encodeURIComponent(path))).flow; }
  /** Saves an agent; the server checks it and returns what it found (an empty list when nothing is wrong). */
  /** An agent with its file's hash, for a tab: the hash goes back with the save (item 3, 23 Dec 2026). */
  openBot(path: string) { return this.call<{ flow: Flow; hash?: string }>("GET", "bot?path=" + encodeURIComponent(path)); }
  /** The hash of each item's file now; one that is gone is left out. */
  async fileHashes(paths: string[]) { return (await this.call<{ hashes?: Record<string, string> }>("POST", "files/hashes", { paths })).hashes ?? {}; }
  /** With base (the hash it was read with), refused with STUDIO.CHANGED_ELSEWHERE when the file is another one by now. */
  async saveBot(path: string, flow: Flow, base?: string) { return this.call<{ saved: string; problems: Problem[]; hash?: string }>("PUT", "bot?path=" + encodeURIComponent(path) + (base ? "&base=" + encodeURIComponent(base) : ""), flow); }
  /** Drafts of unsaved changes: how often to keep one (0: off) and those waiting from before. */
  drafts() { return this.call<{ seconds: number; drafts: DraftInfo[] }>("GET", "drafts"); }
  draft(path: string) { return this.call<DraftInfo & { content: Flow | string }>("GET", "drafts/item?path=" + encodeURIComponent(path)); }
  saveDraft(path: string, content: Flow | string, base?: string) { return this.call<{ path: string; at: string }>("PUT", "drafts/item?path=" + encodeURIComponent(path), { content, base }); }
  discardDraft(path: string) { return this.call<unknown>("DELETE", "drafts/item?path=" + encodeURIComponent(path)); }
  /** Moves a draft to the earlier saves, before new changes to the item would replace it. */
  setDraftAside(path: string) { return this.call<unknown>("POST", "drafts/set-aside?path=" + encodeURIComponent(path)); }
  earlierSaves(path: string) { return this.call<{ saves: EarlierSave[]; keep: number }>("GET", "history?path=" + encodeURIComponent(path)); }
  async earlierSave(path: string, id: string) { return (await this.call<{ content: Flow | string }>("GET", "history?path=" + encodeURIComponent(path) + "&id=" + encodeURIComponent(id))).content; }
  /** Runs the flow as it is in the editor (saved or not), on this computer. */
  async startRun(flow: Flow, inputs: Record<string, unknown>, options: RunOptions = {}) {
    return (await this.call<{ run_id: string }>("POST", "runs", { flow, inputs, ...options })).run_id;
  }
  runState(id: string, after: number) { return this.call<RunState>("GET", "runs/" + id + "?after=" + after); }
  runControl(id: string, what: "stop" | "pause" | "resume") { return this.call<{ ok: boolean }>("POST", "runs/" + id + "/" + what); }
  debug(id: string, command: DebugCommand) { return this.call<{ ok: boolean }>("POST", "runs/" + id + "/debug", { command }); }
  setBreakpoints(id: string, ids: (string | Breakpoint)[]) { return this.call<{ ok: boolean }>("POST", "runs/" + id + "/breakpoints", { ids }); }
  /** Phase 2.6: works out expressions at the pause, read-only; values come masked as Debug values are. */
  async evaluate(id: string, expressions: string[]) { return (await this.call<{ results: EvalResult[] }>("POST", "runs/" + id + "/evaluate", { expressions })).results; }
  /** Changes a variable while the debugged run is stopped (credentials are refused). */
  setDebugVariable(id: string, name: string, value: unknown) { return this.call<{ ok: boolean }>("POST", "runs/" + id + "/variable", { name, value }); }
  async triggers() { return (await this.call<{ triggers: Trigger[] }>("GET", "triggers")).triggers; }
  /** Adds or changes one trigger and leaves the others (the server checks it: agent, folder, schedule, secret); answers with all of them. */
  async saveTrigger(t: Trigger) { return (await this.call<{ triggers: Trigger[] }>("PUT", "triggers/" + t.id, { ...t, problem: undefined })).triggers; }
  async deleteTrigger(id: string) { return (await this.call<{ triggers: Trigger[] }>("DELETE", "triggers/" + id)).triggers; }
  runTrigger(id: string) { return this.call<{ result: RunResult }>("POST", "triggers/" + id + "/run"); }

  /** A form, workflow, document type, Prompt Skill or script, as its text (JSON items are checked on save). */
  item(path: string) { return this.call<{ path: string; type: WorkspaceNode["type"]; text: string; hash?: string }>("GET", "item?path=" + encodeURIComponent(path)); }
  saveItem(path: string, text: string, base?: string) { return this.call<{ saved: string; hash?: string }>("PUT", "item?path=" + encodeURIComponent(path) + (base ? "&base=" + encodeURIComponent(base) : ""), { text }); }

  async builtins() { const b = await this.call<Partial<Builtins>>("GET", "builtins"); return { sys: b.sys ?? {}, global: b.global ?? {} }; }
  /** The workspace's shared clipboard: steps copied here can be pasted in any agent, in any Studio window. */
  sharedClipboard() { return this.call<{ steps: FlowStep[]; variables?: FlowVariable[] }>("GET", "clipboard"); }
  async putSharedClipboard(steps: FlowStep[], variables: FlowVariable[]) { await this.call("PUT", "clipboard", { steps, variables }); }
  /** Saved connections of the workspace (the address and vault references a connector uses). */
  async connections() { return (await this.call<{ connections?: SavedConnection[] }>("GET", "connections")).connections ?? []; }
  /** Saves a connection (a new one, or the same name again); secrets are only vault references, never values. */
  async saveConnection(c: SavedConnection) {
    await this.call("PUT", "connections/" + encodeURIComponent(c.name), { package: c.package, description: c.description, values: c.values ?? {}, credentials: c.credentials ?? {} });
  }
  async deleteConnection(name: string) { await this.call("DELETE", "connections/" + encodeURIComponent(name)); }
  /** Custom connectors: list, one with its operations, import from an API description file, delete. */
  async customConnectors() { return (await this.call<{ connectors?: ConnectorSummary[] }>("GET", "connectors")).connectors ?? []; }
  async customConnector(name: string) { return (await this.call<{ connector: ConnectorDef }>("GET", "connectors/" + encodeURIComponent(name))).connector; }
  async importConnector(text: string, name?: string, server?: string) {
    return (await this.call<{ connector: ConnectorDef }>("POST", "connectors/import", { text, name: name || undefined, server: server || undefined })).connector;
  }
  async deleteConnector(name: string) { await this.call("DELETE", "connectors/" + encodeURIComponent(name)); }
  /** Checks a condition with the given values for the variables it uses: true or false, or why it could not be checked. */
  testCondition(condition: unknown, variables: { name: string; type: string; value?: unknown }[]) {
    return this.call<{ result?: boolean; error?: { message?: string } | string }>("POST", "condition/test", { condition, variables });
  }
  /** The problems the server finds in an agent, without saving it. */
  async validate(flow: Flow) { return (await this.call<{ problems?: Problem[] }>("POST", "validate", flow)).problems ?? []; }
  /** Phase 2.8: code analysis of an agent, under its folder's policy when signed in (path: where it is in the workspace). */
  analyze(flow: Flow, path?: string) { return this.call<CodeAnalysisReport>("POST", "cr/analyze", path ? { flow, path } : { flow }); }
  /** A formula's result with the given variable values (Calculate, Set Yes/No); variables it needs that have no value are listed instead. */
  formulaPreview(expr: string, variables: Record<string, unknown>) {
    return this.call<FormulaPreview>("POST", "formula/preview", { expr, variables });
  }
  /** Shows the file or folder in File Explorer (Windows). */
  async reveal(path: string) { await this.call("POST", "files/reveal", { path }); }
  /** Uploads a file into a folder as it is (a taken name gets " (2)"); gives where it went. */
  async upload(parent: string, name: string, data: Blob) {
    const res = await this.fetcher(this.base + "files/upload?parent=" + encodeURIComponent(parent) + "&name=" + encodeURIComponent(name),
      { method: "POST", credentials: "same-origin", headers: { "Content-Type": "application/octet-stream" }, body: data });
    const text = await res.text();
    const r = text ? JSON.parse(text) : {};
    if (!res.ok) throw new ApiFailure(res.status, r.error ?? { code: "HTTP." + res.status, message: res.statusText || "Upload failed" });
    return String(r.path ?? "");
  }
  /** Where a file downloads from (a folder comes as a zip). */
  downloadUrl(path: string) { return this.base + "files/download?path=" + encodeURIComponent(path); }
  /** Windows open on this computer now, for the window editor. */
  /** This computer's folders for Browse…: a folder's contents, or the places to start from when path is empty. */
  fsList(path: string) { return this.call<FsListing>("GET", "fs/list?path=" + encodeURIComponent(path)); }
  /** Windows' own Open / Select folder dialog on this computer (item 4); fails when Studio is used from elsewhere. */
  fsPick(folder: boolean, start: string) { return this.call<{ path?: string; cancelled?: boolean }>("POST", "fs/pick", { folder, start }); }
  /** The files a File field's name rules match now (the preview under the rules). */
  fsMatch(selection: unknown) { return this.call<{ count: number; files: string[]; described: string }>("POST", "fs/match", selection); }
  /** The vault credentials of the connected One CommandCenter the person may use (none when not connected). */
  crCredentials() { return this.call<{ connected: boolean; credentials: VaultCredentialRef[] }>("GET", "cr/credentials"); }
  async windows() { return (await this.call<{ windows?: OpenWindow[] }>("GET", "windows")).windows ?? []; }
  /** The printers of this computer (G2: printer fields choose from them). */
  printers() { return this.call<{ printers: string[]; default_printer: string }>("GET", "printers"); }
  /** Capture: the person clicks an element in a browser (a new page at url, or an open tab); gives its object and selector. */
  capture(req: { url?: string; browser?: string; tab_id?: number; endpoint?: string; tab_title?: string; tab_url?: string }) {
    return this.call<{ selector?: string; element?: { tag?: string; type?: string; text?: string }; object?: Record<string, unknown> }>("POST", "capture", req);
  }
  /** Opens the page and outlines every element the captured object matches; gives how many match. */
  captureTest(url: string, object: unknown) { return this.call<{ count?: number }>("POST", "capture/test", { url, object, browser: "edge" }); }
  /** A control in a Windows application: the person hovers it and presses Ctrl+Shift+C. */
  /** A point in a window: the person points and presses Ctrl+Shift+C (M1); x and y are measured from the window's corner. */
  pickPoint(req: { timeout_seconds?: number } = {}) {
    return this.call<{ x: number; y: number; screen_x: number; screen_y: number; window: string; window_width?: number; window_height?: number }>("POST", "pick-point", req);
  }
  captureDesktop(req: { timeout_seconds?: number; screenshot?: boolean; highlight?: boolean } = {}) {
    return this.call<{ object?: Record<string, unknown> } & Record<string, unknown>>("POST", "capture-desktop", req);
  }
  /** Records actions until the person stops (or Cancel); gives the recorded steps. */
  record(req: { target?: "desktop"; url?: string; browser?: string; tab_id?: number; endpoint?: string; tab_title?: string; tab_url?: string; window_title?: string; process?: string }) {
    return this.call<{ steps?: FlowStep[]; cancelled?: boolean }>("POST", "record", req);
  }
  recordProgress() { return this.call<{ recording: boolean; count: number }>("GET", "record/progress"); }
  recordCancel() { return this.call<{ ok: boolean }>("POST", "record/cancel", {}); }
  deps(path: string) { return this.call<Dependencies>("GET", "deps?path=" + encodeURIComponent(path)); }
  async objectCatalogue() { return (await this.call<{ repositories: RepoCatalogue }>("GET", "objects/catalogue")).repositories; }
  addToRepository(b: { repository: string; application: string; screen: string; name: string; description?: string; object: unknown; replace?: boolean }) {
    return this.call<ObjectRef>("POST", "objects/add", b);
  }
  assistantBuild(prompt: string, connection: string, flow: Flow, mode?: string) { return this.call<Proposal>("POST", "assistant/build", { prompt, connection, flow, ...(mode ? { mode } : {}) }); }
  /** S6: signed in, whether One CommandCenter's Studio assistant uses a OneChat model and the mode it starts on. */
  assistantInfo() { return this.call<{ via: "cc" | "studio"; onechat_model?: boolean; mode?: string; connection?: string | null }>("GET", "assistant/info"); }
  /** S6: what the person did with a suggestion; One CommandCenter passes it to the OneChat model only when its Settings allow. */
  assistantFeedback(request: string, verdict: "inserted" | "discarded", p: Proposal) {
    return this.call<{ sent: boolean; reason?: string }>("POST", "assistant/feedback", { request, verdict, variables: p.variables ?? [], steps: p.steps ?? [] });
  }
  /** Phase 4.4: whether Suggest may be offered in the check-in dialog, and why not (One CommandCenter's answer while signed in). */
  describeChangeInfo() { return this.call<{ available: boolean; reason?: string; via?: "cc" | "studio" }>("GET", "assistant/describe-change"); }
  /** Phase 4.4: one or two sentences (at most 300 characters) for "What changed", from the change's outline. */
  describeChange(o: ChangeOutline & { agent: string; first: boolean }) { return this.call<{ note: string; via?: "cc" | "studio" }>("POST", "assistant/describe-change", o); }
  /** Phase 4.13: thumbs up or down on the assistant's suggestion; One CommandCenter keeps it while Studio is signed in. */
  aiFeedback(b: { rating: 1 | -1; comment?: string; ref: string; question?: string; answer?: string }) {
    return this.call<{ sent: boolean; reason?: string }>("POST", "ai/feedback", b);
  }
  async agents() { return (await this.call<{ agents: AgentSummary[] }>("GET", "agents")).agents; }
  modelConnections() { return this.call<ModelConnections>("GET", "model-connections"); }
  saveModelConnections(c: ModelConnections) { return this.call<ModelConnections>("PUT", "model-connections", c); }

  async blueprints() { return (await this.call<{ blueprints: Blueprint[] }>("GET", "blueprints")).blueprints; }
  async whatsNew() { return (await this.call<{ entries: WhatsNewEntry[] }>("GET", "whats-new")).entries ?? []; }
  /** Moves an item or folder to the workspace's .trash folder (it can be moved back); returns where it went. */
  async remove(path: string) { return (await this.call<{ path: string }>("POST", "files/delete", { path })).path; }
  /** Renames a file or folder; an item keeps its type (Invoice stays Invoice.form.json). Gives the new path. */
  async rename(path: string, name: string) { return (await this.call<{ path: string }>("POST", "files/rename", { path, name })).path; }
  /** Moves a file or folder into a folder (never into itself). Gives the new path. */
  async move(path: string, to: string) { return (await this.call<{ path: string }>("POST", "files/move", { path, to })).path; }
  /** Copies a file or folder into a folder; a taken name becomes "name - Copy". Gives the copy's path. */
  async copy(path: string, to: string) { return (await this.call<{ path: string }>("POST", "files/copy", { path, to })).path; }
  async duplicate(path: string) { return (await this.call<{ path: string }>("POST", "files/duplicate", { path })).path; }
  /** Agents whose name, description, id, actions or variables match, with what matched. */
  async search(q: string) { return (await this.call<{ results: { path: string; matches: string[] }[] }>("GET", "search?q=" + encodeURIComponent(q))).results; }
  // ---- One CommandCenter agent repository: sign in, check out, check in ----
  crStatus() { return this.call<CrStatus>("GET", "cr/status"); }
  crConnect(url: string, username: string, password: string, code: string, accepted = false) {
    return this.call<CrStatus>("POST", "cr/connect", accepted ? { url, username, password, code, accepted } : { url, username, password, code });
  }
  crDisconnect() { return this.call<CrStatus>("POST", "cr/disconnect"); }
  /** The repository's agents (matching q), and which workspace file is the private copy of which repository agent. */
  /** The repository's folders, empty ones too; an older One CommandCenter without them gives none. */
  /** The outside tools in One CommandCenter the person may see, for the AI agent step's picker; none when not signed in. */
  async crOutsideTools(): Promise<OutsideToolEntry[]> {
    const r = await this.call<{ tools?: OutsideToolEntry[] }>("GET", "cr/outside-tools").catch(() => ({ tools: [] as OutsideToolEntry[] }));
    return r.tools ?? [];
  }
  async crFolders(): Promise<string[]> {
    const r = await this.call<{ folders?: { path: string }[] }>("GET", "cr/folders").catch(() => ({ folders: [] as { path: string }[] }));
    return (r.folders ?? []).map((f) => f.path).filter(Boolean);
  }
  async crRepo(q = "") { const r = await this.call<{ bots?: RepoAgent[]; mapping?: Record<string, string> }>("GET", "cr/repo?q=" + encodeURIComponent(q)); return { agents: r.bots ?? [], mapping: r.mapping ?? {} }; }
  async crVersions(path: string) { return (await this.call<{ versions?: RepoVersion[] }>("GET", "cr/versions?path=" + encodeURIComponent(path))).versions ?? []; }
  /**
   * Phase 2.11: an agent's input or output renamed. Without apply, the callers' Run agent steps that map the old name;
   * with apply, those in `only` are rewritten and saved (open tabs are left to the editor).
   */
  renameIo(body: { path: string; from: string; to: string; apply?: boolean; only?: string[] }) {
    return this.call<RenameIoResult>("POST", "refactor/rename-io", body);
  }
  /** Phase 2.10: the snippets that ship with Studio (builtIn), then the workspace's own (.ooa/snippets). */
  async snippets() { return (await this.call<{ snippets?: Snippet[] }>("GET", "snippets")).snippets ?? []; }
  /** Saves a snippet in the workspace; one with the same name is replaced only with replace. */
  saveSnippet(s: Snippet & { replace?: boolean }) { return this.call<{ saved: string }>("PUT", "snippets", s); }
  deleteSnippet(name: string) { return this.call<{ deleted: string }>("DELETE", "snippets?name=" + encodeURIComponent(name)); }
  /** One version's file from the repository, read only (Phase 2.9: versions compared step by step). */
  crVersion(path: string, version: number | "latest" | "production") {
    return this.call<{ path: string; version: number; flow: Flow }>("GET", "cr/version?path=" + encodeURIComponent(path) + "&version=" + encodeURIComponent(String(version)));
  }
  crCheckout(path: string, version?: number) {
    return this.call<{ local: string; path: string; version: number; kept?: boolean; cloned?: string[]; /** a kept copy older than this latest version */ behind?: number; made_from?: number }>("POST", "cr/checkout", version ? { path, version } : { path });
  }
  /** The files kept in One CommandCenter that the person may see (F1: server files). */
  async crFiles() { return (await this.call<{ files?: RepoFile[] }>("GET", "cr/files")).files ?? []; }
  /** Clone: a read-only private copy that follows the repository; check it out to change it. */
  crClone(path: string) { return this.call<{ local: string; path: string; version: number }>("POST", "cr/clone", { path }); }
  /** Copy to Private: the agent's latest version becomes a new agent of your own at "to". */
  crCopy(path: string, to: string) { return this.call<{ local: string; from: string; version: number; cloned?: string[] }>("POST", "cr/copy", { path, to }); }
  /** Each private copy linked to the repository, with its state (checked out, edited, checked in …); unlinked items are new. */
  crStates() { return this.call<{ states: Record<string, RepoState>; connected: boolean }>("GET", "cr/states"); }
  /** Revert edits: the private copy goes back to the version that was checked out. */
  crRevert(local: string) { return this.call<{ local: string; path: string; version: number }>("POST", "cr/revert", { local }); }
  crUndoCheckout(path: string) { return this.call<{ ok: boolean }>("POST", "cr/undo-checkout", { path }); }
  /** Refused with STUDIO.CR_NEWER_VERSION when the copy is older than the latest version; replaces: that version, once the person chose to replace it. */
  crCheckin(local: string, comment: string, production: boolean, replaces?: number) { return this.call<CheckIn>("POST", "cr/checkin", { local, comment, production, ...(replaces ? { replaces } : {}) }); }

  async createFolder(parent: string, name: string) { return (await this.call<{ path: string }>("POST", "files/folder", { parent, name })).path; }

  /** Creates an item in a folder and returns its path. */
  async create(kind: NewItemKind, parent: string, name: string) {
    const r = kind === "TaskBot" || kind === "ApiTask" || kind === "AiAgent"
      ? await this.call<{ path: string }>("POST", "files/bot", { parent, name, kind: kind === "ApiTask" ? "ApiTask" : "TaskBot" })
      : await this.call<{ path: string }>("POST", "files/item", { parent, name, type: kind });
    return r.path;
  }
}
