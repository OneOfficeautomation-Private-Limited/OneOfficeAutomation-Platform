import { useEffect, useMemo, useRef, useState } from "react";
import { Dialog } from "./Dialog";
import type { MenuItem } from "./Menu";
import { SHORTCUTS, keyEventFor, keyOf, type Shortcut } from "./shortcuts";
import { usePersistent } from "./usePersistent";
import "./menu.css";

/**
 * The command palette (UiPath parity, Phase 1.1, 3 Dec 2026): one search over every command Studio has, from the
 * shortcut list, the One CommandCenter menu, the steps toolbar's More menu and the selected step's ⋮ menu. Each command
 * shows its key (keyOf), the search is fuzzy (the letters in order), and the last 5 commands used come first (kept in
 * this browser). The editor hands its menus in with usePaletteCommands while it is open, so the palette always offers
 * what those menus offer now (Paste only while something is copied, and the like).
 */
export type PaletteCommand = {
  /** Stable, for the recent list: "key:app.save", "page:activity", "more:find", "step:copy". */
  id: string; label: string;
  /** Where the command comes from, shown on its row: Everywhere, Agent steps, Go to page, Step menu… */
  group: string; keys?: string; description?: string; run: () => void };

const MAX_RECENT = 5;
const sources = new Map<string, PaletteCommand[]>();

/** Offers commands to the palette while the component that calls it is on screen (the latest list on every render). */
export function usePaletteCommands(source: string, commands: PaletteCommand[]) {
  sources.set(source, commands);
  useEffect(() => () => { sources.delete(source); }, [source]);
}

/** The commands offered by the components on screen now. */
export const offeredCommands = (): PaletteCommand[] => [...sources.values()].flat();

/** A menu's items as commands; a submenu's items are named "Submenu: item", and items switched off are left out. */
export function fromMenu(items: MenuItem[], group: string, idPrefix: string, labelPrefix = ""): PaletteCommand[] {
  return items.flatMap((i): PaletteCommand[] => i.disabled ? []
    : i.items ? fromMenu(i.items, group, idPrefix + i.key + ".", labelPrefix + i.label + ": ")
    : i.onSelect ? [{ id: idPrefix + i.key, label: labelPrefix + i.label, group, keys: i.shortcut, description: i.description, run: i.onSelect }] : []);
}

/**
 * The shortcuts as commands: running one presses its key where the person was (`target`), so it does exactly what the
 * key does. Keys that only move the selection or work in a field are left out: they mean nothing from a list.
 */
const NOT_COMMANDS = new Set(["app.palette", "steps.next", "steps.previous", "steps.extendDown", "steps.extendUp", "steps.clear", "steps.menu", "fields.variable"]);
export function shortcutCommands(keep: (s: Shortcut) => boolean, target: (s: Shortcut) => EventTarget | null): PaletteCommand[] {
  return SHORTCUTS.filter((s) => s.app !== "console" && !NOT_COMMANDS.has(s.id) && keep(s)).map((s) => ({
    id: "key:" + s.id, label: s.label, group: s.area, keys: keyOf(s.id),
    run: () => { const t = target(s) ?? window; t.dispatchEvent(new KeyboardEvent("keydown", keyEventFor(s.id))); },
  }));
}

/**
 * How well a query matches a text, or null: every letter of the query in order. Words that start a word of the text,
 * and letters one after another, score higher; a match at the start scores highest.
 */
export function fuzzyScore(query: string, text: string): number | null {
  const q = query.trim().toLowerCase().replace(/\s+/g, " "), t = text.toLowerCase();
  if (!q) return 0;
  if (t.includes(q)) return 1000 - t.indexOf(q) + (t.startsWith(q) ? 500 : 0) + (/\W/.test(t[t.indexOf(q) - 1] ?? " ") ? 200 : 0);
  let score = 0, at = -1, run = 0;
  for (const ch of q) {
    if (ch === " ") continue;
    const next = t.indexOf(ch, at + 1);
    if (next < 0) return null;
    run = next === at + 1 ? run + 1 : 0;
    score += 1 + run * 3 + (next === 0 || /\W/.test(t[next - 1]) ? 8 : 0) - Math.min(5, next - at - 1) * 0.2;
    at = next;
  }
  return score;
}

/** The commands for a query: with none, the recent ones first, then the rest in order; else the best matches first. */
export function rankCommands(all: PaletteCommand[], query: string, recent: string[]): PaletteCommand[] {
  const rank = (c: PaletteCommand) => { const i = recent.indexOf(c.id); return i < 0 ? 0 : MAX_RECENT - i; };
  if (!query.trim()) {
    const first = recent.map((id) => all.find((c) => c.id === id)).filter((c): c is PaletteCommand => !!c);
    return [...first, ...all.filter((c) => !first.includes(c))];
  }
  return all.map((c) => ({ c, s: Math.max(fuzzyScore(query, c.label) ?? -1, (fuzzyScore(query, c.group + " " + c.label) ?? -1) - 50) }))
    .filter((x) => x.s >= 0).sort((a, b) => (b.s + rank(b.c) * 40) - (a.s + rank(a.c) * 40)).map((x) => x.c);
}

/**
 * One command per id, and no command twice: a key that a menu item already runs (Copy, Ctrl+C) and an item that two
 * menus share (Move up) are listed once. The first wins, so the editor's own menu items come before the plain keys.
 */
export function uniqueCommands(all: PaletteCommand[]): PaletteCommand[] {
  const ids = new Set<string>(), keys = new Set<string>(), same = new Set<string>();
  return all.filter((c) => {
    const both = c.label + "|" + (c.keys ?? "");
    if (ids.has(c.id) || same.has(both) || (c.keys && c.id.startsWith("key:") && keys.has(c.keys))) return false;
    ids.add(c.id); same.add(both); if (c.keys) keys.add(c.keys);
    return true;
  });
}

export function CommandPalette({ commands, onClose }: { commands: PaletteCommand[]; onClose: () => void }) {
  const [query, setQuery] = useState("");
  const [recent, setRecent] = usePersistent<string[]>("palette.recent", []);
  const shown = useMemo(() => rankCommands(commands, query, recent), [commands, query, recent]);
  const [hi, setHi] = useState(0);
  useEffect(() => setHi(0), [query]);
  const list = useRef<HTMLUListElement>(null);
  useEffect(() => { list.current?.querySelector<HTMLElement>("[aria-selected=true]")?.scrollIntoView?.({ block: "nearest" }); }, [hi]);
  const choose = (c: PaletteCommand) => {
    setRecent([c.id, ...recent.filter((id) => id !== c.id)].slice(0, MAX_RECENT));
    onClose();
    // after the dialog has closed and given the focus back, so the command acts where the person was
    setTimeout(c.run, 0);
  };
  const isRecent = (c: PaletteCommand) => !query.trim() && recent.includes(c.id);
  return (
    <Dialog open title="Commands" width={600} className="ui-palette" onClose={onClose}
      footer={<span className="ui-palette-hint">Up and Down move, Enter runs the command, Esc closes.</span>}>
      <input className="ui-input" type="text" role="combobox" aria-label="Find a command" placeholder="Type a command, a page or a key" value={query}
        aria-expanded="false" aria-controls="ui-palette-list" aria-autocomplete="list" aria-activedescendant={shown[hi] ? "ui-palette-" + hi : undefined}
        onChange={(e) => setQuery(e.target.value)}
        onKeyDown={(e) => {
          if (e.key === "ArrowDown") { e.preventDefault(); setHi((h) => Math.min(shown.length - 1, h + 1)); }
          else if (e.key === "ArrowUp") { e.preventDefault(); setHi((h) => Math.max(0, h - 1)); }
          else if (e.key === "PageDown") { e.preventDefault(); setHi((h) => Math.min(shown.length - 1, h + 10)); }
          else if (e.key === "PageUp") { e.preventDefault(); setHi((h) => Math.max(0, h - 10)); }
          else if (e.key === "Enter") { e.preventDefault(); if (shown[hi]) choose(shown[hi]); }
        }} />
      {shown.length ? <ul className="ui-palette-list" id="ui-palette-list" role="listbox" aria-label="Commands" ref={list}>
        {shown.map((c, i) => <li key={c.id} id={"ui-palette-" + i} role="option" aria-selected={i === hi} className={"ui-palette-row" + (i === hi ? " is-hi" : "")}
          title={c.description} onMouseMove={() => { if (i !== hi) setHi(i); }} onClick={() => choose(c)}>
          <span className="ui-palette-label">{c.label}</span>
          <span className="ui-palette-group">{isRecent(c) ? "Recent" : c.group}</span>
          {c.keys && <kbd className="ui-menu-key">{c.keys}</kbd>}
        </li>)}
      </ul> : <p className="ui-palette-none" role="status">No command matches “{query.trim()}”.</p>}
    </Dialog>
  );
}
