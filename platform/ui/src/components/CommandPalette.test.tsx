import { act, cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { CommandPalette, fromMenu, fuzzyScore, rankCommands, shortcutCommands, uniqueCommands, type PaletteCommand } from "./CommandPalette";
import { keyEventFor, is } from "./shortcuts";

afterEach(() => { cleanup(); localStorage.clear(); vi.useRealTimers(); });

const cmd = (id: string, label: string, group = "Everywhere", keys?: string): PaletteCommand => ({ id, label, group, keys, run: vi.fn() });

describe("the command palette (Phase 1.1)", () => {
  it("finds a command by the letters of its name in order, best matches first", () => {
    expect(fuzzyScore("fia", "Find in this agent")).not.toBeNull();
    expect(fuzzyScore("xyz", "Find in this agent")).toBeNull();
    expect(fuzzyScore("save", "Save the open item")!).toBeGreaterThan(fuzzyScore("save", "Unsaved agents")!);
    const all = [cmd("a", "Move up"), cmd("b", "Find in this agent"), cmd("c", "Find and replace…")];
    expect(rankCommands(all, "find rep", []).map((c) => c.id)).toEqual(["c"]);
    expect(rankCommands(all, "fin", []).map((c) => c.id)).toEqual(["b", "c"]);
  });

  it("puts the last commands used first", () => {
    const all = [cmd("a", "Move up"), cmd("b", "Find in this agent"), cmd("c", "Find and replace…")];
    expect(rankCommands(all, "", ["c", "gone"]).map((c) => c.id)).toEqual(["c", "a", "b"]);
    expect(rankCommands(all, "fin", ["c"]).map((c) => c.id)[0]).toBe("c");
  });

  it("takes a menu's items, submenus by name, and leaves out items switched off", () => {
    const go = vi.fn();
    const cmds = fromMenu([
      { key: "cut", label: "Cut", shortcut: "Ctrl+X", onSelect: go },
      { key: "off", label: "Run this step only", disabled: true, onSelect: go },
      { key: "shared", label: "Shared clipboard", items: [{ key: "share", label: "Copy to shared clipboard", onSelect: go }] },
    ], "Step menu", "step:");
    expect(cmds.map((c) => [c.id, c.label, c.keys])).toEqual([["step:cut", "Cut", "Ctrl+X"], ["step:shared.share", "Shared clipboard: Copy to shared clipboard", undefined]]);
  });

  it("lists a command once: a key a menu item runs, or an item two menus share", () => {
    const all = uniqueCommands([cmd("step:cut", "Cut", "Step menu", "Ctrl+X"), cmd("more:up", "Move up", "More", "Alt+↑"), cmd("step:up", "Move up", "Step menu", "Alt+↑"),
      cmd("key:steps.cut", "Cut", "Agent steps", "Ctrl+X"), cmd("key:app.save", "Save the open item", "Everywhere", "Ctrl+S")]);
    expect(all.map((c) => c.id)).toEqual(["step:cut", "more:up", "key:app.save"]);
  });

  it("runs a shortcut by pressing its key where the person was", () => {
    const target = document.createElement("div");
    document.body.appendChild(target);
    const seen: string[] = [];
    target.addEventListener("keydown", (e) => { if (is(e, "steps.find")) seen.push("find"); if (is(e, "app.shortcuts")) seen.push("keys"); });
    const cmds = shortcutCommands((s) => s.id === "steps.find" || s.id === "app.shortcuts", () => target);
    expect(cmds.map((c) => c.id)).toEqual(["key:app.shortcuts", "key:steps.find"]);
    cmds.forEach((c) => c.run());
    expect(seen).toEqual(["keys", "find"]);
    expect(keyEventFor("steps.find")).toMatchObject({ key: "F", ctrlKey: true, shiftKey: true });
    // keys that only move the selection are not commands
    expect(shortcutCommands(() => true, () => null).some((c) => c.id === "key:steps.next" || c.id === "key:app.palette")).toBe(false);
    target.remove();
  });

  it("shows each command's key, runs the highlighted one with Enter and remembers it", () => {
    vi.useFakeTimers();
    const all = [cmd("a", "Move up", "Step menu", "Alt+↑"), cmd("b", "Find in this agent", "More step actions", "Ctrl+Shift+F")];
    const onClose = vi.fn();
    render(<CommandPalette commands={all} onClose={onClose} />);
    const box = screen.getByRole("combobox", { name: "Find a command" });
    expect(screen.getAllByRole("option").map((o) => o.textContent)).toEqual(["Move upStep menuAlt+↑", "Find in this agentMore step actionsCtrl+Shift+F"]);
    fireEvent.change(box, { target: { value: "find" } });
    expect(screen.getAllByRole("option")).toHaveLength(1);
    fireEvent.keyDown(box, { key: "Enter" });
    expect(onClose).toHaveBeenCalled();
    act(() => { vi.runAllTimers(); });
    expect(all[1].run).toHaveBeenCalledTimes(1);
    expect(JSON.parse(localStorage.getItem("ooa.studio.palette.recent")!)).toEqual(["b"]);
    cleanup();
    render(<CommandPalette commands={all} onClose={() => {}} />);
    expect(screen.getAllByRole("option")[0].textContent).toBe("Find in this agentRecentCtrl+Shift+F");
    fireEvent.change(screen.getByRole("combobox"), { target: { value: "qqq" } });
    expect(screen.getByRole("status").textContent).toContain("No command matches");
  });
});
