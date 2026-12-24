import { useEffect, useState } from "react";
import type { CrApi, NotificationChannel, NotificationChoice, NotificationDefaults, NotificationPrefs, SummaryEvery } from "../api/cr";
import { Button, Dialog, Field, Select, Tabs, TabPanel } from "../components";

/**
 * The bell's cog (G2 N2, 16 Dec 2026; docs/design/notifications-architecture.md): for each event, how this person is
 * told: in the app, by e-mail at once, in the e-mail summary. Administrators also set the defaults for everyone or
 * for a role, and may lock an event so people cannot change it. A change is saved at once.
 */
const CHANNEL_NAME: Record<NotificationChannel, string> = { in_app: "In the app", email_now: "E-mail at once", summary: "In the summary" };
const FROM_NAME: Record<NotificationChoice["from"], string> = { default: "Default", workspace: "Set for everyone", role: "Set for your role", person: "Your choice" };

export function NotificationPreferences({ api, onClose }: { api: CrApi; onClose: () => void }) {
  const [mine, setMine] = useState<NotificationPrefs | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [tab, setTab] = useState<"mine" | "everyone">("mine");
  const fail = (e: unknown) => setError(e instanceof Error ? e.message : String(e));
  useEffect(() => { api.notificationPrefs().then(setMine, fail); }, [api]);

  const set = (event: string, b: Partial<Record<NotificationChannel, boolean>> & { reset?: boolean }) => {
    setError(null);
    api.setNotificationPref({ event, ...b }).then(setMine, fail);
  };

  const mineTable = mine && <table className="st-table cc-nprefs" aria-label="How you are told">
    <thead><tr><th scope="col">Event</th>{mine.channels.map((c) => <th key={c} scope="col">{CHANNEL_NAME[c]}</th>)}<th scope="col">Set by</th></tr></thead>
    <tbody>{mine.events.map((e) => <tr key={e.event}>
      <th scope="row">{e.label}</th>
      {mine.channels.map((c) => <td key={c}><input type="checkbox" checked={e[c]} disabled={e.locked} aria-label={e.label + ": " + CHANNEL_NAME[c]}
        onChange={(x) => set(e.event, { [c]: x.target.checked })} /></td>)}
      <td>{e.locked ? "Your administrator (locked)" : FROM_NAME[e.from]}
        {e.from === "person" && <> · <button type="button" className="cc-notify-link" onClick={() => set(e.event, { reset: true })} aria-label={"Back to the default for " + e.label}>Back to default</button></>}</td>
    </tr>)}</tbody>
  </table>;

  return (
    <Dialog open onClose={onClose} title="Notification settings" width={720} footer={<Button onClick={onClose}>Close</Button>}>
      {error && <p role="alert" className="cc-notify-none">{error}</p>}
      {!mine && !error && <p className="cc-notify-none">Loading…</p>}
      {mine && <MailLine mine={mine} onChange={(v) => { setError(null); api.setNotificationPref({ summary_every: v }).then(setMine, fail); }} />}
      {mine && !mine.may_set_defaults && mineTable}
      {mine && mine.may_set_defaults && <Tabs value={tab} onChange={(v) => setTab(v as typeof tab)} label="Whose settings"
        tabs={[{ value: "mine", label: "Mine" }, { value: "everyone", label: "For everyone" }]}>
        <TabPanel value="mine">{mineTable}</TabPanel>
        <TabPanel value="everyone"><Defaults api={api} onError={fail} onChanged={() => api.notificationPrefs().then(setMine, fail)} /></TabPanel>
      </Tabs>}
    </Dialog>
  );
}

/** N3: whether e-mail can reach the person, and how often their summary comes. */
function MailLine({ mine, onChange }: { mine: NotificationPrefs; onChange: (v: SummaryEvery) => void }) {
  const m = mine.mail;
  const why = !m ? null : !m.ready ? "No e-mail is sent yet: an administrator picks the mail account in Settings › General › Notification e-mails."
    : !m.has_address ? "Add your e-mail address in My account to get e-mails." : null;
  return <div className="cc-nprefs-mail">
    {m && <div className="cc-nprefs-who"><Field label="Summary e-mail">{(id) => <Select id={id} value={m.summary_every} onChange={(e) => onChange(e.target.value as SummaryEvery)}
      options={[{ value: "daily", label: "Every day at " + String(m.summary_hour).padStart(2, "0") + ":00" }, { value: "hourly", label: "Every hour" }, { value: "off", label: "Off" }]} />}</Field></div>}
    <p className="cc-nprefs-note">{why ?? "The summary lists what you chose for it since the last one, and comes only when there is something."} Turning everything off for an event stops it reaching you.</p>
  </div>;
}

/** Administrators: the defaults for everyone or for a role, each event with its lock. */
function Defaults({ api, onError, onChanged }: { api: CrApi; onError: (e: unknown) => void; onChanged: () => void }) {
  const [d, setD] = useState<NotificationDefaults | null>(null);
  const [roles, setRoles] = useState<string[]>([]);
  const [who, setWho] = useState("");   // "" = everyone, else a role
  useEffect(() => { api.notificationDefaults().then(setD, onError); api.roles().then((r) => setRoles(r.map((x) => x.name)), () => {}); }, [api]);   // eslint-disable-line react-hooks/exhaustive-deps
  if (!d) return <p className="cc-notify-none">Loading…</p>;
  const scope = who ? "role" as const : "workspace" as const;
  const rowOf = (event: string) => d.rows.find((r) => r.event === event && r.scope === scope && (scope === "workspace" || r.role === who));
  const everyoneOf = (event: string) => d.rows.find((r) => r.event === event && r.scope === "workspace");
  const save = (event: string, b: Partial<Record<NotificationChannel, boolean>> & { locked?: boolean; reset?: boolean }, base: NotificationChoice) => {
    const full = b.reset ? b : { in_app: base.in_app, email_now: base.email_now, summary: base.summary, locked: base.locked, ...b };
    api.setNotificationDefault({ scope, ...(who ? { role: who } : {}), event, ...full }).then((r) => { setD(r); onChanged(); }, onError);
  };
  return <>
    <div className="cc-nprefs-who"><Field label="Settings for">{(id) => <Select id={id} value={who} onChange={(x) => setWho(x.target.value)}
      options={[{ value: "", label: "Everyone" }, ...roles.map((r) => ({ value: r, label: "Role: " + r }))]} />}</Field></div>
    <table className="st-table cc-nprefs" aria-label={who ? "Defaults for the role " + who : "Defaults for everyone"}>
      <thead><tr><th scope="col">Event</th>{d.channels.map((c) => <th key={c} scope="col">{CHANNEL_NAME[c]}</th>)}<th scope="col">Locked</th><th scope="col">From</th></tr></thead>
      <tbody>{d.events.map((e) => {
        const own = rowOf(e.event);
        // what applies when this level sets nothing: a role falls back to everyone's, everyone's to the product's
        const base: NotificationChoice = own ?? (scope === "role" ? everyoneOf(e.event) : undefined) ?? e.catalogue;
        return <tr key={e.event}>
          <th scope="row">{e.label}</th>
          {d.channels.map((c) => <td key={c}><input type="checkbox" checked={base[c]} aria-label={e.label + ": " + CHANNEL_NAME[c]} onChange={(x) => save(e.event, { [c]: x.target.checked }, base)} /></td>)}
          <td><input type="checkbox" checked={!!own?.locked} aria-label={e.label + ": locked"} onChange={(x) => save(e.event, { locked: x.target.checked }, base)} /></td>
          <td>{own ? <>Set here · <button type="button" className="cc-notify-link" onClick={() => save(e.event, { reset: true }, base)} aria-label={"Remove this setting for " + e.label}>Remove</button></>
            : scope === "role" && everyoneOf(e.event) ? "Everyone's" : "Product default"}</td>
        </tr>;
      })}</tbody>
    </table>
    <p className="cc-nprefs-note">A locked event cannot be changed by people. For a person with more than one role, a way of being told is on when any of their roles turns it on.</p>
  </>;
}
