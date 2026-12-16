import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import type { FlowStep, PackageManifest } from "../api/client";
import { InlineFields, isPlainInput, missingRequired } from "./InlineFields";

afterEach(cleanup);

const packages = [{ id: "ooa.mail", name: "Mail", version: "1.0.0", actions: [{ id: "send", name: "Send mail", inputs: {
  required: ["to", "subject", "format", "attachment", "password", "urgent", "body"],
  properties: {
    to: { "x-ooa-type": "String", "x-ooa-label": "To" }, subject: { "x-ooa-type": "String" }, format: { type: "string", enum: ["text", "html"] },
    attachment: { "x-ooa-type": "File" }, password: { "x-ooa-type": "Credential" }, urgent: { type: "boolean", "x-ooa-type": "Boolean" },
    body: { "x-ooa-type": "String", default: "Hello" }, cc: { "x-ooa-type": "String" },
  } } }] }] as unknown as PackageManifest[];

describe("required inputs on the card (Phase 2.3)", () => {
  it("lists the empty required inputs, plain ones inline and the rest for Details", () => {
    const step: FlowStep = { id: "s", action: "ooa.mail/send", args: { subject: "" } };
    const m = missingRequired(step, packages);
    // body has a default, cc is not required
    expect(m.map((x) => [x.name, x.plain])).toEqual([["to", true], ["subject", true], ["format", true], ["attachment", false], ["password", false], ["urgent", true]]);
    expect(m[0].label).toBe("To");
    // a filled input leaves the list
    expect(missingRequired({ ...step, args: { to: "a@b.c", subject: "Hi" } }, packages).map((x) => x.name)).toEqual(["format", "attachment", "password", "urgent"]);
    // special editors stay in Details: a condition, a captured element
    expect(isPlainInput({ id: "i", action: "core/if" }, "condition", {}, {})).toBe(false);
    expect(isPlainInput({ id: "b", action: "ooa.browser/element_action" }, "object", { "x-ooa-type": "Dictionary" }, {})).toBe(false);
  });

  it("shows at most three, saves what is typed, and sends the others to Details", () => {
    const saved: [string, unknown][] = [];
    const details: string[] = [];
    const step: FlowStep = { id: "s", action: "ooa.mail/send", args: { to: "a@b.c", subject: "Hi" } };
    render(<InlineFields step={step} line={4} packages={packages} onArg={(n, v) => saved.push([n, v])} onDetails={(l) => details.push(l)} />);
    const group = screen.getByRole("group", { name: "Required settings of line 4" });
    expect(group.querySelectorAll(".st-inline-field")).toHaveLength(3);
    fireEvent.change(screen.getByLabelText("format *"), { target: { value: "html" } });
    expect(saved).toEqual([["format", "html"]]);
    fireEvent.click(screen.getByRole("button", { name: "Set attachment in Details" }));
    fireEvent.click(screen.getByRole("button", { name: "1 more in Details" }));
    expect(details).toEqual(["attachment", "urgent"]);
  });

  it("shows nothing when every required input is filled", () => {
    const step: FlowStep = { id: "s", action: "ooa.mail/send", args: { to: "a", subject: "b", format: "text", attachment: "c", password: "d", urgent: true } };
    const { container } = render(<InlineFields step={step} line={1} packages={packages} onArg={() => {}} onDetails={() => {}} />);
    expect(container.innerHTML).toBe("");
  });
});
