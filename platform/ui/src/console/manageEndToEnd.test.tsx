import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { CrApi } from "../api/cr";
import { wordsOf } from "./Audit";
import { EventSubscriptions } from "./EventSubscriptions";
import { usedText } from "./ModelConnections";
import { UsedByLine } from "./VersionHistory";

afterEach(cleanup);

/** The end-to-end check of the Manage pages (23 Dec 2026): the pages' share of what it found. */
describe("Manage end-to-end fixes", () => {
  it("names an action's area in plain words", () => {
    expect(wordsOf("app.create")).toBe("Created an app");
    expect(wordsOf("chat.propose")).toBe("Asked in OneChat to start work");
    expect(wordsOf("chat.rate_limited")).toBe("OneChat: rate limited");
    expect(wordsOf("some_new.thing_done")).toBe("Some new: thing done");
  });

  it("counts the agents of folders the person may not see", async () => {
    render(<UsedByLine noun="value" load={async () => ({ agents: ["Ops/A.flow.json"], hidden: 2 })} />);
    expect((await screen.findByText(/Used by 3 agents/)).textContent).toContain("Ops/A.flow.json and 2 in folders you cannot see");
    cleanup();
    render(<UsedByLine noun="value" load={async () => ({ agents: [], hidden: 1 })} />);
    expect((await screen.findByText(/Used by 1 agent:/)).textContent).toContain("1 in folders you cannot see");
    expect(usedText({ model_names: [], fallback_of: [], default: false, agents: [], hidden: 2 })).toContain("2 agents in folders you cannot see");
  });

  it("names the button that makes a subscription", async () => {
    const f = (async (url: string) => new Response(JSON.stringify(url.includes("otlp") || url.includes("trace") ? { enabled: false, headers: [] } : { subscriptions: [], events: [], metrics_token: false }), { status: 200 })) as unknown as typeof fetch;
    render(<EventSubscriptions api={new CrApi("/api/", f)} onNotice={() => undefined} />);
    expect(await screen.findByText("No subscriptions yet. Press Create subscription to make one.")).toBeTruthy();
    expect(screen.getByRole("button", { name: "Create subscription" })).toBeTruthy();
  });
});
