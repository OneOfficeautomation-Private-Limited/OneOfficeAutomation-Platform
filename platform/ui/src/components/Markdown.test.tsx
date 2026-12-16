import { cleanup, render } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { Markdown } from "./Markdown";

afterEach(cleanup);

describe("Markdown (Phase 1.9)", () => {
  it("renders headings, lists, quotes, code and inline marks, and never HTML", () => {
    const { container } = render(<Markdown text={[
      "## Setup", "", "Run `ooa validate` *first*.", "continued line", "", "1. One", "2. Two", "", "> A quote", "", "```", "<b>raw</b>", "```", "", "---", "",
      "<script>alert(1)</script> [mail](mailto:a@b.c)"].join("\r\n")} />);
    const md = container.firstElementChild!;
    expect(md.querySelector("h4")?.textContent).toBe("Setup");   // ## sits two levels under the panel's own heading
    expect(md.querySelector("p code")?.textContent).toBe("ooa validate");
    expect(md.querySelector("p em")?.textContent).toBe("first");
    expect(md.querySelector("p")?.textContent).toBe("Run ooa validate first. continued line");
    expect([...md.querySelectorAll("ol li")].map((li) => li.textContent)).toEqual(["One", "Two"]);
    expect(md.querySelector("blockquote p")?.textContent).toBe("A quote");
    expect(md.querySelector("pre code")?.textContent).toBe("<b>raw</b>");
    expect(md.querySelector("hr")).toBeTruthy();
    expect(md.querySelector("script, b")).toBeNull();
    expect(md.querySelector("a")?.getAttribute("href")).toBe("mailto:a@b.c");
  });
});
