import { readPersonal, writePersonal } from "./personal";

/**
 * A person's own choices for how the console looks and reads (G4, 16 Dec 2026): text size, row density, the language
 * of dates and numbers, the time zone and the clock. Kept on the server (module preferences, /api/preferences) so they
 * follow the person; without that module, in this browser. Empty means "as this browser does".
 *
 * Appearance is drawn by CSS from two attributes on the page (data-text-size, data-density: console.css). Region is
 * applied to every date the console shows: Date's toLocale*String get this language, time zone and clock when the
 * caller does not give its own.
 */
export type Preferences = { text_size: string; density: string; locale: string; time_zone: string; hour_cycle: string };
export const NO_PREFERENCES: Preferences = { text_size: "", density: "", locale: "", time_zone: "", hour_cycle: "" };

export const TEXT_SIZES: [string, string][] = [["small", "Small"], ["", "Standard"], ["large", "Large"], ["larger", "Larger"]];
export const DENSITIES: [string, string][] = [["compact", "Compact"], ["", "Standard"], ["roomy", "Roomy"]];
export const HOUR_CYCLES: [string, string][] = [["", "As the language does"], ["h12", "12 hours (2:30 PM)"], ["h23", "24 hours (14:30)"]];
/** Languages of dates and numbers offered first; any other is typed (Other). */
export const LOCALES: [string, string][] = [["en-US", "English (United States)"], ["en-GB", "English (United Kingdom)"], ["en-IN", "English (India)"],
  ["de-DE", "German (Germany)"], ["fr-FR", "French (France)"], ["es-ES", "Spanish (Spain)"], ["pt-BR", "Portuguese (Brazil)"], ["ja-JP", "Japanese (Japan)"],
  ["hi-IN", "Hindi (India)"], ["zh-CN", "Chinese (China)"], ["ar-SA", "Arabic (Saudi Arabia)"]];

/** Whether a language tag works here ("en-GB", "pt-BR"); a wrong one would make every date fail. */
export function validLocale(tag: string): boolean {
  if (!/^[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8}){0,3}$/.test(tag)) return false;
  try { return Intl.DateTimeFormat.supportedLocalesOf([tag]).length > 0; } catch { return false; }
}
/** Whether a time zone works here ("Asia/Kolkata"). */
export function validTimeZone(tz: string): boolean {
  try { new Intl.DateTimeFormat("en", { timeZone: tz }); return true; } catch { return false; }
}
/** Every time zone this browser knows, for the list (an older browser: none, the field is typed). */
export function timeZones(): string[] {
  const i = Intl as unknown as { supportedValuesOf?: (k: string) => string[] };
  try { return i.supportedValuesOf ? i.supportedValuesOf("timeZone") : []; } catch { return []; }
}

// ---------------- applying ----------------

const ZOOM: Record<string, string> = { small: "0.92", large: "1.1", larger: "1.25" };

/** Text size and density on the page (the console's own page; Studio is not changed). */
export function applyAppearance(p: Pick<Preferences, "text_size" | "density">, root: HTMLElement = document.documentElement) {
  if (p.text_size && ZOOM[p.text_size]) root.setAttribute("data-text-size", p.text_size); else root.removeAttribute("data-text-size");
  if (p.density && p.density !== "standard") root.setAttribute("data-density", p.density); else root.removeAttribute("data-density");
}

type Region = { locale?: string; timeZone?: string; hourCycle?: "h12" | "h23" };
let region: Region = {};
const original = {
  toLocaleString: Date.prototype.toLocaleString,
  toLocaleDateString: Date.prototype.toLocaleDateString,
  toLocaleTimeString: Date.prototype.toLocaleTimeString,
};

/** The caller's options with the person's time zone and clock added where the caller set none. */
function withRegion(options: Intl.DateTimeFormatOptions | undefined, time: boolean): Intl.DateTimeFormatOptions | undefined {
  if (!region.timeZone && !region.hourCycle) return options;
  const o: Intl.DateTimeFormatOptions = { ...(options ?? {}) };
  if (region.timeZone && !o.timeZone) o.timeZone = region.timeZone;
  // the clock only matters where a time is shown, and never overrides a caller's own hour12 or hourCycle
  if (region.hourCycle && time && o.hour12 === undefined && o.hourCycle === undefined) o.hourCycle = region.hourCycle;
  return o;
}
const showsTime = (o?: Intl.DateTimeFormatOptions) => !o || o.hour !== undefined || o.timeStyle !== undefined
  || (o.weekday === undefined && o.year === undefined && o.month === undefined && o.day === undefined && o.dateStyle === undefined);

let patched = false;
/** Puts the person's language, time zone and clock on every date shown; empty values give the browser's own. */
export function applyRegion(p: Pick<Preferences, "locale" | "time_zone" | "hour_cycle">) {
  region = {
    locale: p.locale && validLocale(p.locale) ? p.locale : undefined,
    timeZone: p.time_zone && validTimeZone(p.time_zone) ? p.time_zone : undefined,
    hourCycle: p.hour_cycle === "h12" || p.hour_cycle === "h23" ? p.hour_cycle : undefined,
  };
  if (patched) return;
  patched = true;
  const lang = (locales: Intl.LocalesArgument) => locales === undefined ? region.locale : locales;
  Date.prototype.toLocaleString = function (locales?: Intl.LocalesArgument, options?: Intl.DateTimeFormatOptions) {
    return original.toLocaleString.call(this, lang(locales), withRegion(options, showsTime(options)));
  };
  Date.prototype.toLocaleDateString = function (locales?: Intl.LocalesArgument, options?: Intl.DateTimeFormatOptions) {
    return original.toLocaleDateString.call(this, lang(locales), withRegion(options, false));
  };
  Date.prototype.toLocaleTimeString = function (locales?: Intl.LocalesArgument, options?: Intl.DateTimeFormatOptions) {
    return original.toLocaleTimeString.call(this, lang(locales), withRegion(options, true));
  };
}

/** Back to the browser's own way (tests; signing out). */
export function resetRegion() {
  region = {};
  if (!patched) return;
  Date.prototype.toLocaleString = original.toLocaleString;
  Date.prototype.toLocaleDateString = original.toLocaleDateString;
  Date.prototype.toLocaleTimeString = original.toLocaleTimeString;
  patched = false;
}

/** Both at once. */
export function applyPreferences(p: Preferences) { applyAppearance(p); applyRegion(p); }

// ---------------- keeping ----------------

type Api = { request: <T>(method: string, path: string, body?: unknown) => Promise<T> };

/** The person's choices: the server's, or this browser's when the server has no preferences module. */
export async function loadPreferences(api: Api, person: string): Promise<{ prefs: Preferences; onServer: boolean }> {
  try {
    const r = await api.request<{ preferences: Partial<Preferences> }>("GET", "preferences");
    return { prefs: { ...NO_PREFERENCES, ...r.preferences }, onServer: true };
  } catch {
    return { prefs: { ...NO_PREFERENCES, ...readPersonal<Partial<Preferences>>(person, "preferences", {}) }, onServer: false };
  }
}

/** Saves the choices where they are kept, and applies them. */
export async function savePreferences(api: Api, person: string, prefs: Preferences, onServer: boolean): Promise<Preferences> {
  let kept = prefs;
  if (onServer) kept = { ...NO_PREFERENCES, ...(await api.request<{ preferences: Partial<Preferences> }>("PUT", "preferences", prefs)).preferences };
  else writePersonal(person, "preferences", prefs);
  applyPreferences(kept);
  return kept;
}
