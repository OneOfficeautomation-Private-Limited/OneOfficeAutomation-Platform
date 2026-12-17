import { act, cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { StudioApi } from "../api/client";
import { UpdateNotice } from "./UpdateNotice";

afterEach(() => { cleanup(); vi.restoreAllMocks(); });

/** Studio's server: GET info (with update_waiting when the runner's update waits) and POST close. */
function server(waiting: boolean) {
  const calls: string[] = [];
  const f = (async (url: string, init: RequestInit) => {
    const route = url.replace(/^\/api\//, "");
    calls.push((init.method ?? "GET") + " " + route);
    if (route === "info") return new Response(JSON.stringify({ product: "ONEOFFICEAUTOMATION OneAgentStudio", edition: "preview", workspace: "W", controlRoom: null, ...(waiting ? { update_waiting: true } : {}) }));
    if (route === "close") return new Response(JSON.stringify({ closing: true }));
    return new Response("{}", { status: 404 });
  }) as typeof fetch;
  return { api: new StudioApi("/api/", f), calls };
}

describe("Update now (S1)", () => {
  it("shows nothing while no update waits, and the notice once Studio's next check finds one", async () => {
    const { api } = server(false);
    render(<UpdateNotice api={api} unsaved={[]} every={20} />);
    await act(async () => { await new Promise((r) => setTimeout(r, 60)); });
    expect(screen.queryByRole("alert")).toBeNull();
    cleanup();
    const later = server(true);
    render(<UpdateNotice api={later.api} unsaved={[]} every={20} />);
    expect(screen.queryByRole("alert")).toBeNull();
    expect(await screen.findByRole("alert")).toBeTruthy();
  });

  it("asks before closing when agents have unsaved changes, then closes Studio", async () => {
    const { api, calls } = server(true);
    render(<UpdateNotice api={api} unsaved={["Invoice bot"]} waitingAtStart />);
    expect((await screen.findByRole("alert")).textContent).toContain("An update is ready. Save your work, then select Update now; reopen OneAgentStudio from the Start menu afterwards.");
    const confirm = vi.spyOn(window, "confirm").mockReturnValueOnce(false).mockReturnValueOnce(true);
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Update now" })); });
    expect(confirm).toHaveBeenCalledWith(expect.stringContaining("Invoice bot"));
    expect(calls).not.toContain("POST close");
    await act(async () => { fireEvent.click(screen.getByRole("button", { name: "Update now" })); });
    expect(calls).toContain("POST close");
    expect(await screen.findByText(/closed for the update/)).toBeTruthy();
  });
});
