import { describe, expect, it } from "vitest";
import { movedText } from "./Repository";

describe("what moved with a folder", () => {
  it("names each kind with its number", () => {
    expect(movedText({ path: "Accounts", agents: 3, moved: { buckets: 1, entities: 2, outside_tools: 1 } }))
      .toBe("Moved 3 agents, 1 storage bucket, 2 entities and 1 outside tool to Accounts.");
    expect(movedText({ path: "Accounts", agents: 1, moved: { entities: 1 } })).toBe("Moved 1 agent and 1 entity to Accounts.");
  });
  it("says only the agents when nothing else moved, or the kind is not known here", () => {
    expect(movedText({ path: "Accounts", agents: 0, moved: {} })).toBe("Moved 0 agents to Accounts.");
    expect(movedText({ path: "Accounts", agents: 2 })).toBe("Moved 2 agents to Accounts.");
    expect(movedText({ path: "Accounts", agents: 2, moved: { something_new: 4 } })).toBe("Moved 2 agents to Accounts.");
  });
});
