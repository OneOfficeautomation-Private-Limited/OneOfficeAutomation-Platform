import { useEffect, useState } from "react";
import { type StudioApi, type Trigger, errorText } from "../api/client";
import { Button, Field, Icon, Menu, PathRow, Select, TextInput } from "../components";
import { PathBrowse } from "./FieldKinds";

const KINDS = [
  { value: "schedule", label: "On a schedule" },
  { value: "file", label: "When a file arrives in a folder" },
  { value: "webhook", label: "When a web address is called (webhook)" },
];

/** What a trigger does, in words. */
export function triggerText(t: Trigger): string {
  if (t.type === "schedule") return t.every_minutes ? `Every ${t.every_minutes} minute${t.every_minutes === 1 ? "" : "s"}` : `Every day at ${t.daily_at}`;
  if (t.type === "file") return `A file${t.pattern && t.pattern !== "*" ? " matching " + t.pattern : ""} arrives in ${t.folder}`;
  return "The webhook address is called";
}

/** A secret for a new webhook: 24 random characters, more than the 16 the server asks for. */
function newSecret(): string {
  const bytes = crypto.getRandomValues(new Uint8Array(18));
  return btoa(String.fromCharCode(...bytes)).replace(/[+/=]/g, "x");
}

/**
 * The triggers that start this agent on their own. The workspace keeps one list of triggers for every agent; this
 * panel shows this agent's, and the ones of other agents that cannot work (their agent may be gone, so no other place
 * would show them). Each change saves one trigger; the others are not touched.
 */
export function TriggersPanel({ api, path, kind: asked }: { api: StudioApi; path: string; kind?: string }) {
  const [all, setAll] = useState<Trigger[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [kind, setKind] = useState<Trigger["type"]>("schedule");
  useEffect(() => { if (asked && KINDS.some((k) => k.value === asked)) setKind(asked as Trigger["type"]); }, [asked]);   // chosen in the command list
  const [every, setEvery] = useState("60");
  const [daily, setDaily] = useState("");
  const [folder, setFolder] = useState("");
  const [pattern, setPattern] = useState("*");
  const [shownSecret, setShownSecret] = useState<string | null>(null);

  useEffect(() => {   // path: a rename changes its triggers too; coming back to the window: a folder or agent may be back
    const load = () => { api.triggers().then(setAll).catch((e) => setError(msg(e))); };
    load();
    addEventListener("focus", load);
    return () => removeEventListener("focus", load);
  }, [api, path]);
  const mine = (all ?? []).filter((t) => t.bot === path);
  const lost = (all ?? []).filter((t) => t.problem && t.bot !== path);
  const [asking, setAsking] = useState<Trigger | null>(null);   // review round 2: a trigger to delete, asked first (it is saved at once, with no undo)
  const save = async (change: Promise<Trigger[]>) => {
    try { setAll(await change); setError(null); return true; } catch (e) { setError(msg(e)); return false; }
  };
  const add = async () => {
    const id = "t" + Date.now().toString(36);
    const t: Trigger = { id, bot: path, type: kind, enabled: true };
    if (kind === "schedule") { if (daily) t.daily_at = daily; else t.every_minutes = Number(every); }
    if (kind === "file") { t.folder = folder.trim(); t.pattern = pattern.trim() || "*"; }
    if (kind === "webhook") t.secret = newSecret();
    if (await save(api.saveTrigger(t)) && t.secret) setShownSecret(t.secret);
  };

  if (all === null) return <p className="st-muted st-pad">{error ?? "Loading triggers…"}</p>;
  const remove = async (t: Trigger) => { setAsking(null); await save(api.deleteTrigger(t.id)); };
  return (
    <div className="st-triggers">
      <p className="st-pad st-muted">Start this agent on its own, on this computer, while OneAgentStudio is running.</p>
      {asking && <div className="st-ask" role="alert"><span>Delete the trigger “{triggerText(asking)}”? It stops starting this agent.</span>
        <Button kind="danger" onClick={() => { remove(asking); }}>Delete</Button><Button kind="plain" onClick={() => setAsking(null)}>Cancel</Button></div>}
      <ul className="st-trigger-list">
        {mine.map((t) => (
          <li key={t.id}>
            <div><strong>{triggerText(t)}</strong>{!t.enabled && <span className="st-badge">OFF</span>}<Why t={t} /></div>
            <Menu label={"Trigger " + triggerText(t) + " menu"} align="end" items={[
              ...(t.problem ? [] : [
                { key: "run", label: "Run now", onSelect: () => { api.runTrigger(t.id).catch((e) => setError(msg(e))); } },
                { key: "switch", label: t.enabled ? "Switch off" : "Switch on", onSelect: () => { save(api.saveTrigger({ ...t, enabled: !t.enabled })); } }]),
              { key: "delete", label: "Delete…", separatorBefore: !t.problem, onSelect: () => setAsking(t) },
            ]} trigger={<button type="button" className="st-tool" aria-label={"Actions for trigger: " + triggerText(t)} title="Actions"><Icon name="more" size={16} stroke={3} /></button>} />
          </li>
        ))}
        {!mine.length && <li className="st-muted">No triggers yet.</li>}
      </ul>
      {lost.length > 0 && <>
        <h3 className="st-prop-section">Triggers of other agents that do not work</h3>
        <ul className="st-trigger-list" aria-label="Triggers of other agents that do not work">
          {lost.map((t) => (
            <li key={t.id}>
              <div><strong>{triggerText(t)}</strong><Why t={t} /></div>
              <Menu label={"Trigger " + triggerText(t) + " menu"} align="end" items={[
                ...(t.problem!.code === "TRIGGER.BAD_BOT" ? [{ key: "here", label: "Start this agent instead", onSelect: () => { save(api.saveTrigger({ ...t, bot: path })); } }] : []),
                { key: "delete", label: "Delete…", separatorBefore: t.problem!.code === "TRIGGER.BAD_BOT", onSelect: () => setAsking(t) },
              ]} trigger={<button type="button" className="st-tool" aria-label={"Actions for trigger: " + triggerText(t)} title="Actions"><Icon name="more" size={16} stroke={3} /></button>} />
            </li>
          ))}
        </ul>
      </>}
      {shownSecret && <p className="st-secret" role="status">Webhook secret, shown once: <code>{shownSecret}</code>. Callers send it in the X-OOA-Secret header.</p>}
      <form className="st-var-form" onSubmit={(e) => { e.preventDefault(); add(); }}>
        <h3 className="st-prop-section">New trigger</h3>
        <Field label="Start it" layout="beside">{(id) => <Select id={id} value={kind} onChange={(e) => setKind(e.target.value as Trigger["type"])} options={KINDS} />}</Field>
        {kind === "schedule" && <>
          <Field label="Every (minutes)" layout="beside">{(id) => <TextInput id={id} type="number" min={1} value={every} onChange={(e) => setEvery(e.target.value)} disabled={!!daily} />}</Field>
          <Field label="Or daily at" layout="beside" hint="Use a time such as 08:30 instead of minutes.">{(id) => <TextInput id={id} type="time" value={daily} onChange={(e) => setDaily(e.target.value)} />}</Field>
        </>}
        {kind === "file" && <>
          <Field label="Folder" layout="beside">{(id) => <PathRow><TextInput id={id} value={folder} placeholder="C:\\Inbox or a workspace folder" onChange={(e) => setFolder(e.target.value)} />
            <PathBrowse api={api} folder repo={false} start={folder} onPick={(p) => setFolder(p)} /></PathRow>}</Field>
          <Field label="Files" layout="beside">{(id) => <TextInput id={id} value={pattern} placeholder="*.pdf" onChange={(e) => setPattern(e.target.value)} />}</Field>
        </>}
        {error && <p role="alert" className="st-error">{error}</p>}
        <Button kind="secondary" type="submit">Add trigger</Button>
      </form>
    </div>
  );
}

/** Why a trigger does not work, in words, and what helps. */
function Why({ t }: { t: Trigger }) {
  if (!t.problem) return null;
  const agent = t.bot.split("/").pop()!.replace(/\.flow\.json$/, "");
  return <p className="st-error">{t.problem.code === "TRIGGER.BAD_BOT" ? `Not working: the agent “${agent}” is no longer at ${t.bot}. Put it back, or let the trigger start another agent.`
    : t.problem.code === "TRIGGER.BAD_FOLDER" ? `Not working: the folder ${t.folder} cannot be found. It works again when the folder is back.`
    : "Not working: " + t.problem.message + ". " + (t.problem.suggested_fix ?? "")}</p>;
}

/** In the question before agents or folders are deleted: the triggers that start them. Nothing when there are none. */
export function TriggersOf({ api, paths }: { api: StudioApi; paths: string[] }) {
  const [all, setAll] = useState<Trigger[]>([]);
  useEffect(() => { let on = true; api.triggers().then((l) => { if (on) setAll(l); }, () => {}); return () => { on = false; }; }, [api]);
  const hit = all.filter((t) => t.enabled && !t.problem && paths.some((p) => t.bot === p || t.bot.startsWith(p + "/")));
  if (!hit.length) return null;
  return <div role="status"><p>{hit.length === 1 ? "This trigger stops working:" : "These triggers stop working:"}</p>
    <ul>{hit.map((t) => <li key={t.id}>{triggerText(t)}{paths.includes(t.bot) && paths.length === 1 ? "" : " (" + t.bot.split("/").pop()!.replace(/\.flow\.json$/, "") + ")"}</li>)}</ul></div>;
}

const msg = errorText;
