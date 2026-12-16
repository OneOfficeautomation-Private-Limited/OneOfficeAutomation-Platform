import { useEffect, useState } from "react";
import type { CrApi } from "../api/cr";
import { Button, Field, Select, TextInput } from "../components";
import { DENSITIES, HOUR_CYCLES, LOCALES, NO_PREFERENCES, TEXT_SIZES, applyPreferences, loadPreferences, savePreferences, timeZones,
  validLocale, validTimeZone, type Preferences } from "../shell/preferences";

/**
 * My account > Language and region, and Appearance (G4, 16 Dec 2026): the person's own language of dates and numbers,
 * time zone and clock; text size and row density. Each change shows at once; Save keeps it (on the server with the
 * preferences module, else in this browser), Cancel puts back what was kept.
 */
const OTHER = "__other";

export function PreferencesTab({ part, api, person, onNotice, onError }:
  { part: "region" | "appearance"; api: CrApi; person: string; onNotice: (t: string) => void; onError: (e: unknown) => void }) {
  const [kept, setKept] = useState<Preferences | null>(null);
  const [form, setForm] = useState<Preferences>(NO_PREFERENCES);
  const [onServer, setOnServer] = useState(false);
  const [otherLocale, setOtherLocale] = useState(false);
  useEffect(() => {
    loadPreferences(api, person).then((r) => {
      setKept(r.prefs); setForm(r.prefs); setOnServer(r.onServer);
      setOtherLocale(!!r.prefs.locale && !LOCALES.some(([v]) => v === r.prefs.locale));
    }, onError);
  }, [api, person]);   // eslint-disable-line react-hooks/exhaustive-deps
  // what is chosen shows at once, before it is saved
  useEffect(() => { if (kept) applyPreferences(form); }, [form, kept]);
  // leaving without saving puts back what was kept
  useEffect(() => () => { if (kept) applyPreferences(kept); }, [kept]);
  if (!kept) return <p className="st-muted" role="status">Loading…</p>;

  const set = (k: keyof Preferences, v: string) => setForm((f) => ({ ...f, [k]: v }));
  const localeOk = !form.locale || validLocale(form.locale);
  const zoneOk = !form.time_zone || validTimeZone(form.time_zone);
  const changed = (Object.keys(form) as (keyof Preferences)[]).some((k) => form[k] !== kept[k]);
  const save = () => savePreferences(api, person, form, onServer).then((p) => { setKept(p); setForm(p); onNotice("Your choices are saved."); }, onError);
  const zones = timeZones();
  const sample = new Date();
  const where = onServer ? "They follow you to any computer you sign in on." : "They are kept in this browser.";

  return <div className="cc-my-prefs">
    {part === "region" ? <>
      <p className="cc-my-note">How dates, times and numbers are shown to you. {where}</p>
      <Field label="Dates and numbers in" hint={otherLocale ? "A language tag, for example nl-NL, sv-SE or ta-IN." : undefined}>
        {(id) => <Select id={id} value={otherLocale ? OTHER : form.locale}
          onChange={(e) => { const v = e.target.value; setOtherLocale(v === OTHER); set("locale", v === OTHER ? "" : v); }}
          options={[{ value: "", label: "As this browser does" }, ...LOCALES.map(([value, label]) => ({ value, label })), { value: OTHER, label: "Other…" }]} />}
      </Field>
      {otherLocale && <Field label="Other language and region">
        {(id) => <TextInput id={id} value={form.locale} maxLength={35} placeholder="nl-NL" aria-invalid={!localeOk} onChange={(e) => set("locale", e.target.value.trim())} />}
      </Field>}
      {!localeOk && <p className="st-alert" role="alert">This browser does not know that language tag. Try a form like nl-NL.</p>}
      <Field label="Time zone">
        {(id) => zones.length
          ? <Select id={id} value={form.time_zone} onChange={(e) => set("time_zone", e.target.value)}
              options={[{ value: "", label: "This computer's (" + Intl.DateTimeFormat().resolvedOptions().timeZone + ")" }, ...zones.map((z) => ({ value: z, label: z.replace(/_/g, " ") }))]} />
          : <TextInput id={id} value={form.time_zone} placeholder="Asia/Kolkata" aria-invalid={!zoneOk} onChange={(e) => set("time_zone", e.target.value.trim())} />}
      </Field>
      {!zoneOk && <p className="st-alert" role="alert">Not a time zone this browser knows. Use a name like Europe/Berlin.</p>}
      <Field label="Clock">
        {(id) => <Select id={id} value={form.hour_cycle} onChange={(e) => set("hour_cycle", e.target.value)} options={HOUR_CYCLES.map(([value, label]) => ({ value, label }))} />}
      </Field>
      {localeOk && zoneOk && <p className="cc-my-note" aria-live="polite">Shown as: <strong>{sample.toLocaleString()}</strong></p>}
    </> : <>
      <p className="cc-my-note">How large the console's text is and how close its rows are. {where}</p>
      <Field label="Text size">
        {(id) => <Select id={id} value={form.text_size} onChange={(e) => set("text_size", e.target.value)} options={TEXT_SIZES.map(([value, label]) => ({ value, label }))} />}
      </Field>
      <Field label="Rows in lists and tables">
        {(id) => <Select id={id} value={form.density} onChange={(e) => set("density", e.target.value)} options={DENSITIES.map(([value, label]) => ({ value, label }))} />}
      </Field>
    </>}
    <div className="cc-my-actions">
      <Button kind="primary" disabled={!changed || !localeOk || !zoneOk} onClick={save}>Save changes</Button>
      <Button kind="plain" disabled={!changed} onClick={() => { setForm(kept); setOtherLocale(!!kept.locale && !LOCALES.some(([v]) => v === kept.locale)); }}>Cancel</Button>
    </div>
  </div>;
}
