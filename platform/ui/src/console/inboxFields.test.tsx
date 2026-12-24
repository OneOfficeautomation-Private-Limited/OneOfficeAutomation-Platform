import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { FormField } from "./Inbox";
import { FormEditor } from "../studio/ItemEditors";

afterEach(cleanup);

describe("full product test L4-09: a password field of a form", () => {
  const pin = { id: "pin", type: "password", label: "Approval PIN", help: "The PIN of your card" };
  it("is hidden while typed in the Task inbox, with its help text", () => {
    render(<FormField field={pin} value="1234" disabled={false} onChange={() => {}} />);
    expect((screen.getByLabelText("Approval PIN") as HTMLInputElement).type).toBe("password");
    expect(screen.getByText("The PIN of your card")).toBeTruthy();
  });
  it("is a kind of field the form editor knows, and keeps no default value", () => {
    render(<FormEditor data={{ name: "F", fields: [pin] }} onChange={() => {}} />);
    const row = screen.getByRole("button", { name: /Approval PIN/ });
    expect(row.textContent).toContain("Password (hidden while typed)");
    row.click();
    return screen.findByLabelText("Type").then((type) => {
      expect((type as HTMLInputElement).value).toBe("Password (hidden while typed)");
      expect(screen.queryByLabelText("Default value")).toBeNull();
    });
  });
});
