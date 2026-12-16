import { describe, expect, it } from "vitest";
import { noRunnerWords } from "./MyAccount";

describe("My account (G4)", () => {
  it("says what to do with no runner by what the person may do", () => {
    expect(noRunnerWords(["devices.manage"], false)).toContain("Manage > Users");
    expect(noRunnerWords(["devices.register_own"], false)).toContain("Connect to my computer");
    expect(noRunnerWords([], true)).toContain("Connect to my computer");
    expect(noRunnerWords(["agents.view"], false)).toContain("Ask an administrator");
  });
});
