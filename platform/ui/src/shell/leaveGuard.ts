import { flushSync } from "react-dom";

/**
 * Asks before a page with unsaved work is left (upgrade review, 23 Dec 2026, item 2). A page that can hold unsaved work
 * registers itself while it shows; the console asks it before every way out: the menu, Back, Public, signing out and
 * changing the password. The page keeps drafts when nobody can be asked (signed out for being idle, an ended session).
 */
export type LeaveGuard = {
  /** The names of the items with unsaved changes. */
  unsaved: () => string[];
  /** Saves them all; false when one could not be saved (the page says why). */
  save: () => Promise<boolean>;
  /** Writes drafts of what is unsaved now. */
  keep: () => Promise<unknown>;
  /** Whether drafts are kept, so the question can say what happens to the changes. */
  keepsDrafts: () => boolean;
};

let current: LeaveGuard | null = null;

/** Registers a page's guard; returns the function that takes it away again. */
export function setLeaveGuard(g: LeaveGuard): () => void {
  current = g;
  return () => { if (current === g) current = null; };
}
export const leaveGuard = () => current;

/** A field still being typed in commits its text when it loses the focus; done at once, so the check sees the latest. */
export function commitField() {
  const f = document.activeElement as HTMLElement | null;
  if (f?.closest?.("input, textarea, select, [contenteditable=true]")) flushSync(() => f.blur());
}

/** Before a sign-out nobody asked for: keeps drafts, but never holds the sign-out for more than two seconds. */
export async function keepBeforeSignOut(): Promise<void> {
  const g = current;
  if (!g) return;
  commitField();
  await Promise.race([g.keep().catch(() => { /* the drafts written so far stay */ }), new Promise((r) => setTimeout(r, 2000))]);
}
