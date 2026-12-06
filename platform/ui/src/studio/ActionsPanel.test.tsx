import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { PackageManifest, StudioApi } from "../api/client";
import { act } from "react";
import { ActionsPanel } from "./Editor";
import { SnippetsPanel } from "./Snippets";

const PACKAGES: PackageManifest[] = [
  { id: "ooa.application", name: "Application", version: "1.0.0", actions: [
    { id: "open_file", name: "Open file", description: "Open a document with its default application." },
    { id: "open_program_file", name: "Open program/file", description: "Open a program with its parameters, or a file in its application." },
    { id: "start_program", name: "Start program" }] },
  { id: "ooa.desktop", name: "Desktop", version: "1.0.0", actions: [{ id: "type_text", name: "Type text" }] },
];

describe("the action library (usage review item 26)", () => {
  afterEach(() => { cleanup(); localStorage.clear(); });

  it("adds one step for a double-click on an action, as for a click (follow-up B3)", () => {
    const onAdd = vi.fn();
    render(<ActionsPanel packages={PACKAGES} onAdd={onAdd} onTrigger={() => {}} />);
    fireEvent.click(screen.getByRole("button", { name: "Expand all toolkits" }));
    const action = screen.getByRole("button", { name: "Start program" });
    fireEvent.click(action, { detail: 1 });
    fireEvent.click(action, { detail: 2 });   // a double-click is a click with detail 1, then one with detail 2
    fireEvent.doubleClick(action);
    expect(onAdd).toHaveBeenCalledTimes(1);
    fireEvent.click(action, { detail: 0 });   // Enter or Space on the button
    expect(onAdd).toHaveBeenCalledTimes(2);
  });

  it("keeps starred actions in Favourites and the last 10 added in Recent, at the top above the toolkits (Phase 1.4)", () => {
    const onAdd = vi.fn();
    const { unmount } = render(<ActionsPanel packages={PACKAGES} onAdd={onAdd} onTrigger={() => {}} />);
    const groupNames = () => screen.getAllByRole("button").filter((b) => b.classList.contains("st-group")).map((g) => g.dataset.name);
    expect(groupNames()).toEqual(["Triggers", "Application", "Desktop"]);   // nothing starred or added yet: no empty groups
    fireEvent.click(screen.getByRole("button", { name: "Expand all toolkits" }));
    fireEvent.click(screen.getByRole("button", { name: "Add Type text to favourites" }));
    fireEvent.click(screen.getByRole("button", { name: "Start program" }));
    expect(onAdd).toHaveBeenCalledWith("ooa.application/start_program");
    expect(groupNames()).toEqual(["Favourites", "Recent", "Triggers", "Application", "Desktop"]);
    expect(screen.getAllByRole("button", { name: "Remove Type text from favourites" })[0].getAttribute("aria-pressed")).toBe("true");
    unmount();
    // kept in this browser
    render(<ActionsPanel packages={PACKAGES} onAdd={onAdd} onTrigger={() => {}} />);
    const fav = screen.getAllByRole("button").find((b) => b.dataset.name === "Favourites")!;
    fireEvent.click(fav);
    const favList = fav.parentElement!.querySelector("ul")!;
    expect([...favList.querySelectorAll(".st-action")].map((b) => b.textContent)).toEqual(["Type text · Desktop"]);
    expect(JSON.parse(localStorage.getItem("ooa.studio.actions.recent")!)).toEqual(["ooa.application/start_program"]);
    // adding from Favourites counts as recent too, newest first
    fireEvent.click([...favList.querySelectorAll<HTMLButtonElement>(".st-action")][0]);
    expect(JSON.parse(localStorage.getItem("ooa.studio.actions.recent")!)).toEqual(["ooa.desktop/type_text", "ooa.application/start_program"]);
    const rec = screen.getAllByRole("button").find((b) => b.dataset.name === "Recent")!;
    fireEvent.click(rec);
    expect([...rec.parentElement!.querySelectorAll(".st-action")].map((b) => b.textContent)).toEqual(["Type text · Desktop", "Start program · Application"]);
    // a search hides them (it lists every match), and unstarring empties Favourites
    fireEvent.change(screen.getByRole("textbox", { name: "Search actions" }), { target: { value: "type" } });
    expect(groupNames()).not.toContain("Favourites");
    fireEvent.change(screen.getByRole("textbox", { name: "Search actions" }), { target: { value: "" } });
    fireEvent.click(screen.getAllByRole("button", { name: "Remove Type text from favourites" })[0]);
    expect(groupNames()).not.toContain("Favourites");
  });

  it("keeps the last 10 actions added, newest first, and leaves out actions no longer installed (Phase 1.4)", () => {
    localStorage.setItem("ooa.studio.actions.recent", JSON.stringify(Array.from({ length: 10 }, (_, i) => "gone.kit/a" + i)));
    render(<ActionsPanel packages={PACKAGES} onAdd={() => {}} />);
    expect(screen.getAllByRole("button").some((b) => b.dataset.name === "Recent")).toBe(false);   // none of them is installed
    fireEvent.click(screen.getByRole("button", { name: "Expand all toolkits" }));
    fireEvent.click(screen.getByRole("button", { name: "Type text" }));
    const kept = JSON.parse(localStorage.getItem("ooa.studio.actions.recent")!);
    expect(kept).toHaveLength(10);
    expect(kept[0]).toBe("ooa.desktop/type_text");
    expect(kept).not.toContain("gone.kit/a9");
  });

  it("no longer offers Open file, which Open program/file replaces", () => {
    render(<ActionsPanel packages={PACKAGES} onAdd={() => {}} />);
    fireEvent.change(screen.getByRole("textbox", { name: "Search actions" }), { target: { value: "open" } });
    const names = screen.getAllByRole("button").filter((b) => b.classList.contains("st-action")).map((b) => b.textContent);
    expect(names).toContain("Open program/file");
    expect(names).not.toContain("Open file");
  });

  it("finds an action by its AA command name, on one line, with the matched name in the tooltip (item 5)", () => {
    render(<ActionsPanel packages={PACKAGES} onAdd={() => {}} />);
    fireEvent.change(screen.getByRole("textbox", { name: "Search actions" }), { target: { value: "simulate keystrokes" } });
    const action = screen.getAllByRole("button").find((b) => b.classList.contains("st-action"))!;
    expect(action.textContent).toBe("Type text");
    expect(action.getAttribute("title")).toContain("Found by: Simulate keystrokes");
    expect(screen.queryByText(/Also called/)).toBeNull();
  });

  it("opens and closes every toolkit with Expand all and Collapse all (fix list 27 Nov round 2, 3e)", () => {
    render(<ActionsPanel packages={PACKAGES} onAdd={() => {}} />);
    const groups = () => screen.getAllByRole("button").filter((b) => b.classList.contains("st-group"));
    expect(groups().map((g) => g.getAttribute("aria-expanded"))).toEqual(["false", "false"]);
    fireEvent.click(screen.getByRole("button", { name: "Expand all toolkits" }));
    expect(groups().map((g) => g.getAttribute("aria-expanded"))).toEqual(["true", "true"]);
    expect(screen.getByRole("button", { name: "Type text" })).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Collapse all toolkits" }));
    expect(groups().map((g) => g.getAttribute("aria-expanded"))).toEqual(["false", "false"]);
    // a click still opens one toolkit and closes the others
    fireEvent.click(groups()[0]);
    fireEvent.click(groups()[1]);
    expect(groups().map((g) => g.getAttribute("aria-expanded"))).toEqual(["false", "true"]);
  });

  it("Down and Enter in the search add the highlighted result (AA's Quick add)", () => {
    const onAdd = vi.fn();
    render(<ActionsPanel packages={PACKAGES} onAdd={onAdd} />);
    const box = screen.getByRole("textbox", { name: "Search actions" });
    fireEvent.change(box, { target: { value: "t" } });
    const results = screen.getAllByRole("button").filter((b) => b.classList.contains("st-action"));
    expect(results.length).toBeGreaterThan(1);
    fireEvent.keyDown(box, { key: "ArrowDown" });
    expect(results[1].classList.contains("is-hi")).toBe(true);
    fireEvent.keyDown(box, { key: "Enter" });
    expect(onAdd).toHaveBeenCalledTimes(1);
  });

  it("adds the next action at the place the + between two steps asked for, once, and Esc forgets the place (Phase 1.3)", () => {
    const onAdd = vi.fn(), onInsert = vi.fn();
    render(<ActionsPanel packages={PACKAGES} onAdd={onAdd} onInsert={onInsert} />);
    const ask = () => act(() => { window.dispatchEvent(new CustomEvent("ooa:add-step", { detail: { targetId: "s4", where: "before", label: "before line 3" } })); });
    ask();
    expect(screen.getByRole("status").textContent).toBe("The next action goes before line 3.");
    const box = screen.getByRole("textbox", { name: "Search actions" });
    fireEvent.change(box, { target: { value: "type" } });
    fireEvent.keyDown(box, { key: "Enter" });
    expect(onInsert).toHaveBeenCalledWith("ooa.desktop/type_text", "s4", "before");
    // used once: the next one goes after the selection
    fireEvent.click(screen.getByRole("button", { name: "Type text" }));
    expect(onAdd).toHaveBeenCalledWith("ooa.desktop/type_text");
    ask();
    fireEvent.change(box, { target: { value: "" } });
    fireEvent.keyDown(box, { key: "Escape" });
    expect(screen.queryByText(/The next action goes/)).toBeNull();
    // "+ Add step" on a step asks with no place
    ask();
    act(() => { window.dispatchEvent(new Event("ooa:add-step")); });
    expect(screen.queryByText(/The next action goes/)).toBeNull();
  });

  it("a letter typed on the toolkit list jumps to the next toolkit starting with it, not to commands (item 6)", () => {
    render(<ActionsPanel packages={PACKAGES} onAdd={() => {}} />);
    const groups = screen.getAllByRole("button").filter((b) => b.classList.contains("st-group"));
    groups[0].focus();
    const letter = (groups[groups.length - 1].dataset.name ?? "x")[0];
    fireEvent.keyDown(groups[0], { key: letter });
    expect((document.activeElement as HTMLElement).dataset.name?.toLowerCase().startsWith(letter.toLowerCase())).toBe(true);
    expect(document.activeElement?.classList.contains("st-group")).toBe(true);
  });

  it("has a Snippets tab beside the toolkits that lists, searches, inserts and deletes snippets (Phase 2.10)", async () => {
    const step = { id: "s1", action: "core/comment", args: { text: "x" } };
    let saved = [{ name: "Mine", description: "Our header", steps: [step] }];
    const api = {
      snippets: vi.fn(async () => [...saved, { name: "Try and log the error", description: "Logs it", steps: [step, step], builtIn: true }]),
      deleteSnippet: vi.fn(async (n: string) => { saved = saved.filter((s) => s.name !== n); }),
    } as unknown as StudioApi;
    const onInsert = vi.fn();
    render(<ActionsPanel packages={PACKAGES} onAdd={() => {}} onTrigger={() => {}} snippets={<SnippetsPanel api={api} onInsert={onInsert} />} />);
    expect(screen.getByRole("tab", { name: "Toolkits" }).getAttribute("aria-selected")).toBe("true");
    fireEvent.click(screen.getByRole("tab", { name: "Snippets" }));
    expect(await screen.findByRole("list", { name: "In this workspace" })).toBeTruthy();
    expect(screen.getByRole("list", { name: "Built in" }).textContent).toContain("Try and log the error");
    expect(screen.queryByRole("button", { name: "Delete the snippet Try and log the error" })).toBeNull();   // built-ins stay
    fireEvent.change(screen.getByRole("searchbox", { name: "Search snippets" }), { target: { value: "header" } });
    expect(screen.queryByRole("list", { name: "Built in" })).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: /^Mine/ }));
    expect(onInsert).toHaveBeenCalledWith({ steps: [step], variables: [] }, "Mine");
    fireEvent.click(screen.getByRole("button", { name: "Delete the snippet Mine" }));
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Delete" })); });
    expect(api.deleteSnippet).toHaveBeenCalledWith("Mine");
    expect(await screen.findByText("No snippet matches.")).toBeTruthy();
    // the tab chosen is kept for next time
    cleanup();
    render(<ActionsPanel packages={PACKAGES} onAdd={() => {}} onTrigger={() => {}} snippets={<SnippetsPanel api={api} onInsert={onInsert} />} />);
    expect(screen.getByRole("tab", { name: "Snippets" }).getAttribute("aria-selected")).toBe("true");
    await screen.findByRole("list", { name: "Built in" });
  });
});
