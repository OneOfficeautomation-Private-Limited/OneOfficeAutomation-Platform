import type { CodeLanguage } from "../components";

/**
 * The step inputs that hold code (Phase 2.10), with the language they are in: a Scripts command's script, Run C# and
 * Run VB.NET code, and a coded agent's module. They open in the code editor instead of a one-line box. Null for any other
 * input.
 */
export function codeLanguageOf(action: string, input: string): CodeLanguage | null {
  if (action.startsWith("ooa.script/") && input === "script") {
    const id = action.slice("ooa.script/".length);
    return id.startsWith("run_python") ? "python" : id.startsWith("run_powershell") ? "powershell" : id.startsWith("run_javascript") ? "javascript"
      : id.startsWith("run_vbscript") ? "vbscript" : "text";   // a script session's language is set where it is opened
  }
  if (action === "ooa.dotnet/run_csharp" && input === "code") return "csharp";
  if (action === "ooa.dotnet/run_vbnet" && input === "code") return "vbnet";
  if (action === "ooa.coded/run_python_agent" && input === "code") return "python";
  return null;
}
