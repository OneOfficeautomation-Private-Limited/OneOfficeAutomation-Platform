import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { EditorView } from "@codemirror/view";
import { afterEach, describe, expect, it, vi } from "vitest";
import { CodeEditor, CodeField, languageOfFile } from "./CodeEditor";
import { codeLanguageOf } from "../studio/codeFields";
import { CodeInput } from "../studio/CodeInput";

describe("the code editor (Phase 2.10)", () => {
  afterEach(() => { cleanup(); vi.useRealTimers(); });

  it("knows a script file's language by its extension", () => {
    expect(["a.py", "b.PS1", "c.js", "d.vbs", "e.cs", "f.vb", "g.sql", "h.json", "i.txt", "noext"].map(languageOfFile))
      .toEqual(["python", "powershell", "javascript", "vbscript", "csharp", "vbnet", "sql", "json", "text", "text"]);
  });

  it("opens only the code inputs of steps in the code editor, with their language", () => {
    expect(codeLanguageOf("ooa.script/run_python", "script")).toBe("python");
    expect(codeLanguageOf("ooa.script/run_powershell", "script")).toBe("powershell");
    expect(codeLanguageOf("ooa.script/run_javascript_function", "script")).toBe("javascript");
    expect(codeLanguageOf("ooa.script/run_vbscript", "script")).toBe("vbscript");
    expect(codeLanguageOf("ooa.script/run_in_session", "script")).toBe("text");
    expect(codeLanguageOf("ooa.dotnet/run_csharp", "code")).toBe("csharp");
    expect(codeLanguageOf("ooa.dotnet/run_vbnet", "code")).toBe("vbnet");
    expect(codeLanguageOf("ooa.coded/run_python_agent", "code")).toBe("python");
    expect(codeLanguageOf("ooa.script/run_python", "file")).toBeNull();
    expect(codeLanguageOf("core/log", "message")).toBeNull();
  });

  it("loads CodeMirror on first use, with the accessible name, and reports what is typed", async () => {
    const onChange = vi.fn();
    const { container } = render(<CodeEditor value={"print('hi')\n"} onChange={onChange} language="python" label="Script" />);
    // until the engine is there, the same text is in a plain text box with the same name, so typing never waits
    const plain = screen.queryByRole("textbox", { name: "Script" }) as HTMLTextAreaElement | null;
    if (plain) { fireEvent.change(plain, { target: { value: "x = 1" } }); expect(onChange).toHaveBeenLastCalledWith("x = 1"); }
    await waitFor(() => expect(container.querySelector(".ui-code.is-ready .cm-editor")).toBeTruthy());
    const content = container.querySelector(".cm-content")!;
    expect(content.getAttribute("aria-label")).toBe("Script");
    expect(content.textContent).toContain("print('hi')");
    expect(container.querySelector(".cm-lineNumbers")).toBeTruthy();
    expect(container.querySelector(".ui-code-plain")).toBeNull();
  });

  it("shows the language and opens the same text larger", async () => {
    render(<CodeField value="return 1;" onChange={() => {}} language="csharp" label="Code" />);
    expect(screen.getByText("C#")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Open Code larger" }));
    const dialog = await screen.findByRole("dialog", { name: "Code (C#)" });
    await waitFor(() => expect(dialog.querySelector(".cm-content")?.textContent).toContain("return 1;"));
    fireEvent.click(screen.getByRole("button", { name: "Done" }));
    expect(screen.queryByRole("dialog")).toBeNull();
  });

  it("keeps a step's code after a pause or when left, not on every key", async () => {
    const onCommit = vi.fn();
    const { container } = render(<CodeInput label="Script" language="python" value="" onCommit={onCommit} />);
    await waitFor(() => expect(container.querySelector(".cm-editor")).toBeTruthy());
    const view = EditorView.findFromDOM(container.querySelector(".cm-editor") as HTMLElement)!;
    const type = (text: string) => act(() => { view.dispatch({ changes: { from: 0, to: view.state.doc.length, insert: text } }); });
    vi.useFakeTimers();
    type("a");
    type("ab");
    expect(onCommit).not.toHaveBeenCalled();
    act(() => { vi.advanceTimersByTime(800); });
    expect(onCommit).toHaveBeenCalledTimes(1);
    expect(onCommit).toHaveBeenLastCalledWith("ab");
    type("");
    fireEvent.focusOut(container.querySelector(".cm-content")!);
    expect(onCommit).toHaveBeenLastCalledWith(undefined);   // emptied: back to not set
    expect(onCommit).toHaveBeenCalledTimes(2);
  });
});
