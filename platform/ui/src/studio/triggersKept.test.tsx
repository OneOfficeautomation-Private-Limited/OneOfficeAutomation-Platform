import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { StudioApi, Trigger } from "../api/client";
import { TriggersOf, TriggersPanel } from "./TriggersPanel";

const gone = { code: "TRIGGER.BAD_BOT", message: "agent not found", suggested_fix: "Choose an agent." };
const list = (): Trigger[] => [
  { id: "a", bot: "Mail.flow.json", type: "schedule", every_minutes: 5, enabled: true },
  { id: "b", bot: "Mail.flow.json", type: "file", folder: "C:/In", enabled: true, problem: { code: "TRIGGER.BAD_FOLDER", message: "folder not found" } },
  { id: "c", bot: "Finance/Old name.flow.json", type: "schedule", daily_at: "08:00", enabled: true, problem: gone },
  { id: "d", bot: "Finance/Check.flow.json", type: "schedule", daily_at: "09:00", enabled: true },
];
function server() {
  let all = list();
  const saveTrigger = vi.fn(async (t: Trigger) => (all = all.some((x) => x.id === t.id) ? all.map((x) => x.id === t.id ? { ...t, problem: undefined } : x) : [...all, t]));
  const deleteTrigger = vi.fn(async (id: string) => (all = all.filter((x) => x.id !== id)));
  return { saveTrigger, deleteTrigger, api: { triggers: async () => all, saveTrigger, deleteTrigger } as unknown as StudioApi };
}
const menu = async (name: string, item: string) => {
  fireEvent.keyDown(await screen.findByRole("button", { name: "Actions for trigger: " + name }), { key: "Enter" });
  fireEvent.click(await screen.findByRole("menuitem", { name: item }));
};
afterEach(cleanup);

describe("triggers one at a time", () => {
  it("says why a trigger does not work, and shows the ones whose agent is gone", async () => {
    const s = server();
    render(<TriggersPanel api={s.api} path="Mail.flow.json" />);
    expect(await screen.findByText(/the folder C:\/In cannot be found/)).toBeTruthy();
    const others = screen.getByRole("list", { name: "Triggers of other agents that do not work" });
    expect(others.textContent).toContain("the agent “Old name” is no longer at Finance/Old name.flow.json");
    expect(within(others).getAllByRole("listitem")).toHaveLength(1);   // a working one of another agent is not shown
    await menu("Every day at 08:00", "Start this agent instead");
    await waitFor(() => expect(screen.queryByRole("list", { name: "Triggers of other agents that do not work" })).toBeNull());
    expect(s.saveTrigger.mock.calls[0][0]).toMatchObject({ id: "c", bot: "Mail.flow.json" });
  });

  it("saves only the trigger that is changed, added or deleted", async () => {
    const s = server();
    render(<TriggersPanel api={s.api} path="Mail.flow.json" />);
    await menu("Every 5 minutes", "Switch off");
    await screen.findByText("OFF");
    expect(s.saveTrigger.mock.calls).toEqual([[expect.objectContaining({ id: "a", enabled: false })]]);
    fireEvent.click(screen.getByRole("button", { name: "Add trigger" }));
    await screen.findByText("Every 60 minutes");
    expect(s.saveTrigger).toHaveBeenCalledTimes(2);
    await menu("Every 60 minutes", "Delete…");
    fireEvent.click(screen.getByRole("button", { name: "Delete" }));
    await waitFor(() => expect(screen.queryByText("Every 60 minutes")).toBeNull());
    expect(s.deleteTrigger).toHaveBeenCalledTimes(1);
  });

  it("names the triggers of what is about to be deleted, and says nothing when there are none", async () => {
    const s = server();
    const { rerender } = render(<TriggersOf api={s.api} paths={["Finance"]} />);
    expect((await screen.findByRole("status")).textContent).toContain("Every day at 09:00 (Check)");
    rerender(<TriggersOf api={s.api} paths={["Other"]} />);
    expect(screen.queryByRole("status")).toBeNull();
  });
});
