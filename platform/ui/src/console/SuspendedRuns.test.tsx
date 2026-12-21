import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { act } from "react";
import { afterEach, describe, expect, it } from "vitest";
import { CrApi, type CrUser, type RunWait } from "../api/cr";
import { SuspendedRuns, resultOf, waitsFor } from "./SuspendedRuns";

afterEach(cleanup);

const waits: RunWait[] = [
  { id: "w1", run_id: "r1", bot_path: "Finance/Approve invoice.flow.json", version: 3, step_id: "4", kind: "callback", ref: null, status: "waiting",
    created: "2026-11-05T08:00:00Z", created_by: "ann", timeout_at: "2026-11-06T08:00:00Z", device_name: "Runner A" },
  { id: "w2", run_id: "r2", bot_path: "Ops/Nightly.flow.json", kind: "task", ref: "task_9", status: "waiting", created: "2026-11-05T09:00:00Z", created_by: "bob", run_as: "svc" }];

function server() {
  const calls: { method: string; url: string; body?: unknown }[] = [];
  let open = [...waits];
  const f = (async (url: string, init: RequestInit) => {
    calls.push({ method: init.method ?? "GET", url, body: init.body ? JSON.parse(String(init.body)) : undefined });
    if (url.startsWith("/api/run-waits?")) {   // run review R13: searched, filtered and paged by the server
      const p = new URLSearchParams(url.split("?")[1]);
      const q = (p.get("q") ?? "").toLowerCase(), kinds = (p.get("kind") ?? "").split(",").filter(Boolean);
      const rows = open.filter((w) => (!q || (w.bot_path + " " + w.run_id + " " + w.created_by).toLowerCase().includes(q)) && (!kinds.length || kinds.includes(w.kind))
        && (!p.get("soon") || !!w.timeout_at));
      return new Response(JSON.stringify({ waits: rows, total: rows.length }), { status: 200 });
    }
    if (url === "/api/run-waits/bulk" && init.method === "POST") {
      const b = JSON.parse(String(init.body)) as { ids: string[]; action: string };
      open = open.filter((w) => !b.ids.includes(w.id));
      return new Response(JSON.stringify({ changed: b.ids.length, results: b.ids.map((id) => ({ id, ok: true })) }), { status: 200 });
    }
    const m = url.match(/^\/api\/run-waits\/(\w+)\/(resume|cancel)$/);
    if (m && init.method === "POST") {
      open = open.filter((w) => w.id !== m[1]);
      return new Response(JSON.stringify(m[2] === "resume" ? { run_id: "r_next" } : { ok: true }), { status: 200 });
    }
    return new Response(JSON.stringify({ error: { code: "CR.NOT_FOUND", message: "no" } }), { status: 404 });
  }) as typeof fetch;
  return { api: new CrApi("/api/", f), calls };
}
const person = (permissions: string[]) => ({ id: "1", username: "a", display_name: "A", role: "x", permissions }) as unknown as CrUser;

describe("Suspended runs", () => {
  it("says what each run waits for", () => {
    expect(waitsFor(waits[0])).toBe("A call to its callback URL");
    expect(waitsFor(waits[1])).toBe("Task task_9 to be done");
    expect(waitsFor({ ...waits[1], kind: "queue_item", ref: "item_1" })).toBe("Work item item_1 to end");
  });

  it("lists suspended runs, opens a run on click, and has no buttons without the permission", async () => {
    const { api } = server();
    const opened: string[] = [];
    render(<SuspendedRuns api={api} user={person(["runs.view"])} onNotice={() => {}} onOpen={(id) => opened.push(id)} />);
    const table = await screen.findByRole("table", { name: "Suspended runs" });
    expect(await within(table).findByText("Approve invoice")).toBeTruthy();
    expect(within(table).getByText("A call to its callback URL")).toBeTruthy();
    expect(within(table).getByText("bob as svc")).toBeTruthy();
    expect(within(table).getByText("Never")).toBeTruthy();
    expect(within(table).queryByRole("button", { name: /Resume/ })).toBeNull();
    fireEvent.click(within(table).getByText("Approve invoice"));
    expect(opened).toEqual(["r1"]);
    fireEvent.change(screen.getByLabelText("Search suspended runs"), { target: { value: "nightly" } });
    await waitFor(() => expect(within(table).queryByText("Approve invoice")).toBeNull());
    expect(within(table).getByText("Nightly")).toBeTruthy();
    expect(within(table).queryByRole("checkbox")).toBeNull();   // nothing to select without the permission
  });

  it("resumes a run now and stops another, asked first", async () => {
    const { api, calls } = server();
    const notices: string[] = [];
    render(<SuspendedRuns api={api} user={person(["runs.view", "runs.stop"])} onNotice={(t) => notices.push(t)} onOpen={() => {}} />);
    fireEvent.click(await screen.findByRole("button", { name: "Resume Approve invoice now" }));
    expect(screen.getByRole("alert").textContent).toContain("A new run carries on from the waiting step");
    fireEvent.click(screen.getByRole("button", { name: "Resume now" }));
    expect(await screen.findByRole("button", { name: "Stop the suspended run of Nightly" })).toBeTruthy();
    expect(calls.some((c) => c.method === "POST" && c.url === "/api/run-waits/w1/resume")).toBe(true);
    await waitFor(() => expect(notices[0]).toContain("as run r_next"));
    fireEvent.click(screen.getByRole("button", { name: "Stop the suspended run of Nightly" }));
    fireEvent.click(screen.getByRole("button", { name: "Stop" }));
    expect(await screen.findByText("No run is suspended now.")).toBeTruthy();
    expect(calls.some((c) => c.method === "POST" && c.url === "/api/run-waits/w2/cancel")).toBe(true);
  });

  it("resumes with a result, filters by what runs wait for and by time-out, and acts on several at once (R13)", async () => {
    const { api, calls } = server();
    const notices: string[] = [];
    render(<SuspendedRuns api={api} user={person(["runs.view", "runs.stop"])} onNotice={(t) => notices.push(t)} onOpen={() => {}} />);
    fireEvent.click(await screen.findByRole("button", { name: "Resume Approve invoice now" }));
    const box = screen.getByLabelText("Result for the wait (optional JSON)");
    fireEvent.change(box, { target: { value: "[1]" } });
    expect(screen.getByRole("note").textContent).toContain("JSON object");
    expect((screen.getByRole("button", { name: "Resume now" }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.change(box, { target: { value: '{"approved": true}' } });
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Resume now" })); });
    expect(calls.find((c) => c.url === "/api/run-waits/w1/resume")?.body).toEqual({ result: { approved: true } });
    // filters are asked of the server
    fireEvent.click(screen.getByLabelText("Times out within 24 hours"));
    await waitFor(() => expect(calls.some((c) => c.url.includes("soon=24") && c.url.includes("sort=soon"))).toBe(true));
    fireEvent.click(screen.getByLabelText("Times out within 24 hours"));
  });

  it("stops several selected suspended runs in one call (R13)", async () => {
    const { api, calls } = server();
    const notices: string[] = [];
    render(<SuspendedRuns api={api} user={person(["runs.view", "runs.stop"])} onNotice={(t) => notices.push(t)} onOpen={() => {}} />);
    const table = await screen.findByRole("table", { name: "Suspended runs" });
    await within(table).findByText("Approve invoice");
    fireEvent.click(within(table).getByLabelText("Select all"));
    fireEvent.click(within(screen.getByRole("toolbar", { name: "Suspended run actions" })).getByRole("button", { name: "Stop" }));
    expect(screen.getByRole("alert").textContent).toContain("Their waits are cancelled");
    await act(async () => { fireEvent.click(within(screen.getByRole("alert")).getByRole("button", { name: "Stop" })); });
    expect(calls.find((c) => c.url === "/api/run-waits/bulk")?.body).toEqual({ ids: ["w1", "w2"], action: "stop" });
    await waitFor(() => expect(notices.at(-1)).toBe("Stopped 2 of 2 suspended runs."));
    expect(await screen.findByText("No run is suspended now.")).toBeTruthy();
  });

  it("reads a typed result", () => {
    expect(resultOf("")).toEqual({ value: null });
    expect(resultOf('{"a": 1}')).toEqual({ value: { a: 1 } });
    expect("error" in resultOf("nope")).toBe(true);
  });
});
