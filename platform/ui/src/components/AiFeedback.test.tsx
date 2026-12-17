import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { AiFeedback } from "./AiFeedback";

afterEach(() => cleanup());

describe("feedback on an AI answer (Phase 4.13)", () => {
  it("sends the thumbs at once, then a comment with the same thumbs", async () => {
    const sent: [number, string | undefined][] = [];
    render(<AiFeedback send={async (r, c) => { sent.push([r, c]); }} />);
    expect(screen.getByText("Was this answer helpful?")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Not helpful" }));
    expect(screen.getByRole("button", { name: "Not helpful" }).getAttribute("aria-pressed")).toBe("true");
    expect(await screen.findByText("Noted.")).toBeTruthy();
    fireEvent.change(screen.getByRole("textbox", { name: "Comment (optional)" }), { target: { value: "It made up a step" } });
    fireEvent.click(screen.getByRole("button", { name: "Send comment" }));
    expect(await screen.findByText("Thanks, noted.")).toBeTruthy();
    expect(sent).toEqual([[-1, undefined], [-1, "It made up a step"]]);
  });

  it("compact shows the two buttons only, and says when sending failed", async () => {
    render(<AiFeedback compact send={async () => { throw new Error("Not allowed"); }} />);
    expect(screen.queryByText("Was this answer helpful?")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Helpful" }));
    expect((await screen.findByRole("alert")).textContent).toBe("Not allowed");
  });
});
