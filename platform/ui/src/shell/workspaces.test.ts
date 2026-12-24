import { describe, expect, it } from "vitest";
import { rememberedWorkspaces, validWorkspace, workspaceAddress, workspaceOf } from "./workspaces";

describe("workspace switching on the cloud (G4)", () => {
  it("reads the workspace and the cloud domain from the address", () => {
    expect(workspaceOf("acme.dev.cloud.example.com")).toEqual({ name: "acme", domain: "dev.cloud.example.com" });
    expect(workspaceOf("localhost")).toBeNull();
    expect(workspaceOf("127.0.0.1")?.name).toBe("127");   // never used: only a tenant (cloud) shows switching
  });
  it("opens another workspace on the same cloud domain only, by a valid name", () => {
    expect(workspaceAddress("Beta", "acme.dev.cloud.example.com", "https:")).toBe("https://beta.dev.cloud.example.com/");
    expect(workspaceAddress("evil.com/x", "acme.dev.cloud.example.com", "https:")).toBeNull();
    expect(validWorkspace("-bad")).toBe(false);
    expect(validWorkspace("new-customer")).toBe(true);
  });
  it("remembers names only, dropping anything that is not a name", () => {
    expect(rememberedWorkspaces("x=1; ooa_workspaces=" + encodeURIComponent("acme,beta,acme,<script>"))).toEqual(["acme", "beta"]);
    expect(rememberedWorkspaces("")).toEqual([]);
  });
});
