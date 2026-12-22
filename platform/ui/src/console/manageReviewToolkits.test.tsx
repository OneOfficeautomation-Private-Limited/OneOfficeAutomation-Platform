import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { CrFailure, type CrApi, type CrUser, type CustomToolkitVersion } from "../api/cr";
import { Toolkits, uploadNotice } from "./Toolkits";

/** Manage review K3-K8 (22 Dec 2026): the Agent ToolKits page. */
const admin = { id: "u1", username: "admin", display_name: "Admin", role: "admin", permissions: ["repo.view", "toolkits.manage", "repo.checkin"] } as CrUser;
afterEach(() => cleanup());

const toolkit = { id: "com.acme.k", name: "Acme K", version: "1.0.0", versions: ["1.0.0", "1.1.0", "2.0.0"], actions: 1, enabled: true, used_by: 2, publisher: "acme", custom: true };
const versions = (): CustomToolkitVersion[] => [
  { id: "tk1", toolkit_id: "com.acme.k", version: "1.0.0", publisher: "acme", sha256: "a".repeat(64), is_default: true, used_by: 1, resign: true },
  { id: "tk2", toolkit_id: "com.acme.k", version: "1.1.0", publisher: "acme", sha256: "b".repeat(64), used_by: 0 },
  { id: "tk3", toolkit_id: "com.acme.k", version: "2.0.0", publisher: "acme", sha256: "c".repeat(64), newest: true, used_by: 1 }];

function fake(over: Partial<Record<string, unknown>> = {}) {
  const calls: string[] = [];
  const api = {
    toolkits: async () => [toolkit],
    toolkitVersions: async () => ({ installed: "1.0.0", versions: ["1.0.0", "1.1.0", "2.0.0"], hidden: 3, agents: [
      { path: "Fin/Any.flow.json", version: 1, required: null, satisfied: true, resolves_to: "1.0.0", default_fits: true },
      { path: "Fin/Two.flow.json", version: 2, required: "^2.0.0", satisfied: true, resolves_to: "2.0.0", default_fits: false },
      { path: "Fin/Old.flow.json", version: 1, required: "^0.5.0", satisfied: false, resolves_to: null, default_fits: false }] }),
    customToolkits: async () => versions(),
    setToolkitDefault: async (id: string) => { calls.push("default " + id); return { default: "2.0.0" }; },
    deleteCustomToolkit: async (id: string, confirm: boolean) => {
      calls.push("delete " + id + (confirm ? " confirmed" : ""));
      if (!confirm) throw new CrFailure(409, { code: "CR.CONFIRM", message: "Agents use com.acme.k 1.0.0 now and would move to another installed version: Fin/Any.flow.json" });
      return { moved: 1 };
    },
    deleteUnusedToolkits: async (ids: string[]) => { calls.push("unused " + ids.join(",")); return ids.map((id) => ({ id, status: "deleted", version: "1.1.0" })); },
    publishers: async () => [{ publisher: "acme", public_key: "MCowBQYDK2VwAyEA", fingerprint: "AB12:CD34", versions: 3 }, { publisher: "spare", public_key: "MCowBQYDK2VwAyEB", fingerprint: "EF56:7890", versions: 0 }],
    trustPublisher: async (p: string, _k: string, replace: boolean) => {
      calls.push("trust " + p + (replace ? " replace" : ""));
      if (!replace) throw new CrFailure(409, { code: "CR.CONFIRM", message: "acme is trusted here with another key (fingerprint AB12:CD34); the new key's fingerprint is 9999:0000" });
    },
    untrustPublisher: async () => undefined,
    ...over,
  } as unknown as CrApi;
  return { api, calls };
}

describe("Agent ToolKits (Manage review K3-K8)", () => {
  it("lists only agents you may see, with the version each gets and how many are hidden (K3, K7)", async () => {
    const { api } = fake();
    render(<Toolkits api={api} user={admin} onNotice={() => undefined} />);
    fireEvent.click(await screen.findByText("Acme K"));
    const table = await screen.findByRole("table", { name: "Agents using the toolkit" });
    const two = (await within(table).findByText("Two")).closest("tr")!;
    expect(within(two).getByText("2.0.0")).toBeTruthy();
    expect(within(within(table).getByText("Old").closest("tr")!).getByText("None installed")).toBeTruthy();
    expect(screen.getByText("3 more agents in folders you cannot see use it.")).toBeTruthy();
    expect(screen.getByText(/1 needs another version/)).toBeTruthy();
  });

  it("sets the default, asks before a delete that moves agents, and cleans up unused versions (K4, K5, K8)", async () => {
    const { api, calls } = fake();
    const notices: string[] = [];
    render(<Toolkits api={api} user={admin} onNotice={(t) => notices.push(t)} />);
    fireEvent.click(await screen.findByRole("button", { name: "Your toolkit versions" }));
    const d = await screen.findByRole("dialog", { name: "Your toolkit versions" });
    const t = await within(d).findByRole("table", { name: "Your toolkit versions" });
    const v1 = (await within(t).findByText("1.0.0")).closest("tr")!;
    expect(within(v1).getByText("default")).toBeTruthy();
    expect(within(v1).getByText("re-sign recommended")).toBeTruthy();
    expect(within(v1).queryByRole("button", { name: "Set as default" })).toBeNull();
    // only an unused version that is neither default nor newest can be ticked
    expect(within(t).getAllByRole("checkbox")).toHaveLength(1);
    const v3 = within(t).getByText("2.0.0").closest("tr")!;
    await act(async () => { fireEvent.click(within(v3).getByRole("button", { name: "Set as default" })); });
    expect(calls).toContain("default tk3");
    // delete: the server names the agents that would move; Delete anyway sends the confirmation
    fireEvent.click(within(within(t).getByText("1.0.0").closest("tr")!).getByRole("button", { name: "Delete…" }));
    await act(async () => { fireEvent.click(within(within(d).getByRole("alert")).getByRole("button", { name: "Delete" })); });
    await waitFor(() => expect(within(d).getByRole("alert").textContent).toContain("Fin/Any.flow.json"));
    await act(async () => { fireEvent.click(within(within(d).getByRole("alert")).getByRole("button", { name: "Delete anyway" })); });
    expect(calls).toEqual(["default tk3", "delete tk1", "delete tk1 confirmed"]);
    // Unused only, then bulk delete
    fireEvent.click(within(d).getByRole("checkbox", { name: /Unused only/ }));
    const t2 = within(d).getByRole("table", { name: "Your toolkit versions" });
    await waitFor(() => expect(within(t2).queryByText("2.0.0")).toBeNull());
    fireEvent.click(within(t2).getByRole("checkbox", { name: "Choose com.acme.k 1.1.0" }));
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Delete unused (1)" })); });
    expect(calls).toContain("unused tk2");
    expect(notices.at(-1)).toBe("Deleted 1 version.");
  });

  it("shows key fingerprints, keeps publishers with versions, and replaces a key only after showing both fingerprints (K6)", async () => {
    const { api, calls } = fake();
    render(<Toolkits api={api} user={admin} onNotice={() => undefined} />);
    fireEvent.click(await screen.findByRole("button", { name: "Trusted publishers" }));
    const d = await screen.findByRole("dialog", { name: "Trusted publishers" });
    const acme = (await within(d).findByText("acme")).closest("tr")!;
    expect(within(acme).getByText("AB12:CD34")).toBeTruthy();
    expect(within(acme).queryByRole("button", { name: "Stop trusting…" })).toBeNull();
    expect(within(within(d).getByText("spare").closest("tr")!).getByRole("button", { name: "Stop trusting…" })).toBeTruthy();
    fireEvent.change(within(d).getByLabelText("Publisher"), { target: { value: "acme" } });
    fireEvent.change(within(d).getByLabelText("Public key"), { target: { value: "MCowBQYDK2VwAyEZ" } });
    await act(async () => { fireEvent.click(within(d).getByRole("button", { name: "Trust publisher" })); });
    const alert = await within(d).findByRole("alert");
    expect(alert.textContent).toContain("AB12:CD34");
    expect(alert.textContent).toContain("9999:0000");
    expect(alert.textContent).toContain("installed versions keep the key");
    await act(async () => { fireEvent.click(within(alert).getByRole("button", { name: "Replace the key" })); });
    expect(calls).toEqual(["trust acme", "trust acme replace"]);
  });

  it("says when an upload keeps the default and warns on a major version (K5)", () => {
    expect(uploadNotice({ name: "Acme K", version: "1.0.0", default_kept: false }, "x.jar")).toBe("Installed Acme K 1.0.0.");
    expect(uploadNotice({ name: "Acme K", version: "2.0.0", default: "1.0.0", default_kept: true, major_jump: true }, "x.jar"))
      .toContain("The default stays 1.0.0; this is a new major version");
    expect(uploadNotice({ name: "Acme K", version: "1.0.0", unchanged: true }, "x.jar")).toBe("Acme K 1.0.0 is already installed.");
  });
});
