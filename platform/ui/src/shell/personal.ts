import { useState } from "react";

/**
 * Small things kept per person in this browser (Phase 3.10): the What's new entries they have seen and the pages they
 * have opened (for the New badge). Keyed by the person's id, so two people sharing a browser each keep their own; the
 * server keeps nothing. Without storage (private windows that refuse it) the values last until the page closes.
 */
const keyOf = (person: string, key: string) => "ooa.console." + person + "." + key;

export function readPersonal<T>(person: string, key: string, fallback: T): T {
  try { const raw = localStorage.getItem(keyOf(person, key)); return raw === null ? fallback : (JSON.parse(raw) as T); }
  catch { return fallback; }
}

export function writePersonal<T>(person: string, key: string, value: T) {
  try { localStorage.setItem(keyOf(person, key), JSON.stringify(value)); } catch { /* not remembered; still works */ }
}

/** The same as state: read once for the person, written on each change. */
export function usePersonal<T>(person: string, key: string, fallback: T): [T, (v: T) => void] {
  const [value, setValue] = useState<T>(() => readPersonal(person, key, fallback));
  return [value, (v: T) => { setValue(v); writePersonal(person, key, v); }];
}
