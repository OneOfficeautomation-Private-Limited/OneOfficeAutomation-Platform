import { cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { CrApi, type AuditRecord } from "../api/cr";
import { Audit, changesOf, detailsText, valueText } from "./Audit";

afterEach(cleanup);

const settingsChange = JSON.stringify({
  trigger_max_failures: { was: 0, now: 3 },
  announcement: { was: "", now: "Upgrade on Friday" },
  session_hours: { was: 8, now: 8 },
});
const records: AuditRecord[] = [
  { seq: 7, ts: new Date().toISOString(), actor: "admin", action: "settings.update", object_type: "settings", details: settingsChange, result: "ok" },
  { seq: 6, ts: new Date().toISOString(), actor: "admin", action: "run.start", object_type: "run", object_id: "r1", details: JSON.stringify({ bot: "Ops/Nightly.flow.json" }), result: "ok" },
];

function server() {
  const f = (async (url: string) => {
    if (url.startsWith("/api/audit?")) return new Response(JSON.stringify(url.includes("action=audit.checkpoint") ? { records: [], total: 0 } : { records, total: records.length }), { status: 200 });
    return new Response(JSON.stringify({ error: { code: "CR.NOT_FOUND", message: "no" } }), { status: 404 });
  }) as typeof fetch;
  return new CrApi("/api/", f);
}

describe("Audit Trail: old and new values (Phase 0.1)", () => {
  it("reads was/now details and keeps only the values that changed", () => {
    expect(changesOf(settingsChange)).toEqual([
      { key: "trigger_max_failures", was: 0, now: 3 },
      { key: "announcement", was: "", now: "Upgrade on Friday" }]);
    expect(changesOf(JSON.stringify({ bot: "a" }))).toBeNull();
    expect(changesOf("not json")).toBeNull();
    expect(changesOf(null)).toBeNull();
  });

  it("says how many settings changed in the Details column", () => {
    expect(detailsText(settingsChange, "settings.update")).toBe("2 settings changed");
    expect(detailsText(JSON.stringify({ rules: { was: {}, now: { a: 1 } } }), "analysis.policy")).toBe("1 value changed");
    expect(detailsText(JSON.stringify({ x: { was: 1, now: 1 } }), "settings.update")).toBe("Saved with no changes");
    expect(detailsText(JSON.stringify({ bot: "a", version: 2 }), "run.start")).toBe("bot: a; version: 2");
    expect(valueText("")).toBe("(empty)");
    expect(valueText(["a", "b"])).toBe('["a","b"]');
  });

  it("shows a was → now row per changed setting in the side panel", async () => {
    render(<Audit api={server()} onNotice={() => {}} />);
    fireEvent.click(await screen.findByText("Changed settings"));
    const panel = await screen.findByRole("dialog", { name: "Audit record 7" });
    const table = within(panel).getByRole("table");
    expect(within(table).getAllByRole("columnheader").map((h) => h.textContent)).toEqual(["Name", "Was", "Now"]);
    const rows = within(table).getAllByRole("row").slice(1);
    expect(rows.map((r) => r.textContent)).toEqual(["trigger_max_failures0→ 3", "announcement(empty)→ Upgrade on Friday"]);
    expect(within(panel).queryByText("session_hours")).toBeNull();
  });

  it("keeps the plain name/value table for other records", async () => {
    render(<Audit api={server()} onNotice={() => {}} />);
    fireEvent.click(await screen.findByText("Started a run"));
    const panel = await screen.findByRole("dialog", { name: "Audit record 6" });
    expect(within(panel).queryByRole("columnheader", { name: "Was" })).toBeNull();
    expect(within(panel).getByText("Agent")).toBeTruthy();
  });
});
