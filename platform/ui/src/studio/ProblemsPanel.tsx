import { useState } from "react";
import type { CodeAnalysisReport, Problem } from "../api/client";
import { Button, Select, TextInput } from "../components";
import { helpLinks } from "../shell/helpCatalogue";
import { enumWord } from "./enumWords";

/*
 * Phase 2.8: the Problems tab. Check now finds the agent's schema problems (always errors) and runs code analysis: with
 * the folder's policy in One CommandCenter when signed in, else here with the built-in rules (and it says so). The
 * check-in gate uses the same rules, so nothing new turns up at check-in.
 */
export type Severity = "error" | "warning" | "info";
const SEVERITIES: Severity[] = ["error", "warning", "info"];
const WORD: Record<Severity, [string, string]> = { error: ["error", "errors"], warning: ["warning", "warnings"], info: ["note", "notes"] };

/** A problem's severity (schema problems carry none: they are errors). */
export const severityOf = (p: Problem): Severity => p.severity === "warning" || p.severity === "info" ? p.severity : "error";

/** Code analysis findings as problems. */
export function analysisProblems(r: CodeAnalysisReport): Problem[] {
  return (r.violations ?? []).map((v) => ({ message: v.message, rule: v.rule, severity: v.severity === "warning" || v.severity === "info" ? v.severity : "error",
    ...(v.step ? { stepId: v.step } : {}) }));
}

/** How many problems of each severity. */
export function countBySeverity(list: Problem[]): Record<Severity, number> {
  const c: Record<Severity, number> = { error: 0, warning: 0, info: 0 };
  for (const p of list) c[severityOf(p)]++;
  return c;
}

/** "2 errors, 1 warning"; empty when there are none. */
export function describeCounts(list: Problem[]): string {
  const c = countBySeverity(list);
  return SEVERITIES.filter((s) => c[s]).map((s) => c[s] + " " + WORD[s][c[s] === 1 ? 0 : 1]).join(", ");
}

/** Which rules the last check used: the policy's name, or the built-in rules when not signed in. */
export type AnalysisSource = { policy?: string; signedIn: boolean } | null;

export function ProblemsPanel({ problems, checked, checking, onCheck, source, locate, onGo }: {
  problems: Problem[]; checked: boolean; checking: boolean; onCheck: () => void; source: AnalysisSource;
  /** Where the problem's step is: a prefix for its text ("Line 3: ") and the go-to button's label, if it can be shown. */
  locate: (p: Problem) => { prefix: string; go?: string };
  onGo: (stepId: string) => void;
}) {
  const [severity, setSeverity] = useState<"all" | Severity>("all");
  const [rule, setRule] = useState("all");
  const [text, setText] = useState("");
  const counts = countBySeverity(problems);
  const rules = [...new Set(problems.map((p) => p.rule).filter((r): r is string => !!r))].sort();
  const q = text.trim().toLowerCase();
  const shown = problems.filter((p) => (severity === "all" || severityOf(p) === severity)
    && (rule === "all" || (rule === "" ? !p.rule : p.rule === rule))
    && (!q || (p.message + " " + (p.suggestedFix ?? "") + " " + (p.rule ?? "")).toLowerCase().includes(q)));
  const filtered = severity !== "all" || rule !== "all" || !!q;
  return (
    <div role="region" aria-label="Problems">
      <div className="st-pad st-row-tight st-problems-tools">
        <Button kind="secondary" onClick={onCheck} disabled={checking}>{checking ? "Checking…" : "Check now"}</Button>
        <span className="st-muted">Finds problems without saving; Save checks too.</span>
        {source && <span className="st-problems-source" title={source.signedIn ? "The code analysis policy of the agent's folder in One CommandCenter, as at check-in" : "Sign in to One CommandCenter to use your folder's policy"}>
          {source.signedIn ? "Rules: " + (source.policy || "default policy") : "Default rules: not signed in"}</span>}
      </div>
      {checked && problems.length > 0 && <div className="st-pad st-row-tight st-problems-filter">
        <span className="st-problems-counts" aria-label="Problems by severity">
          {SEVERITIES.map((s) => <span key={s} className={"st-sev is-" + s}>{counts[s] + " " + WORD[s][counts[s] === 1 ? 0 : 1]}</span>)}
        </span>
        <Select aria-label="Show severity" value={severity} onChange={(e) => setSeverity(e.target.value as typeof severity)} searchable={false}
          options={[{ value: "all", label: "Every severity" }, ...SEVERITIES.map((s) => ({ value: s, label: WORD[s][1][0].toUpperCase() + WORD[s][1].slice(1) }))]} />
        <Select aria-label="Show rule" value={rule} onChange={(e) => setRule(e.target.value)} searchable={false}
          options={[{ value: "all", label: "Every rule" }, ...(problems.some((p) => !p.rule) ? [{ value: "", label: "Agent checks (no rule)" }] : []),
            ...rules.map((r) => ({ value: r, label: enumWord(r) }))]} />
        <TextInput type="search" aria-label="Search problems" placeholder="Search problems" value={text} onChange={(e) => setText(e.target.value)} />
        {filtered && <span className="st-muted">{shown.length} of {problems.length} shown</span>}
      </div>}
      {!checked ? <p className="st-muted st-pad">Not checked yet.</p>
        : problems.length === 0 ? <p className="st-pad">No problems found at the last check.</p>
        : shown.length === 0 ? <p className="st-pad st-muted">No problems match the filter.</p>
        : <ul className="st-problem-list">{shown.map((p, i) => {
            const at = locate(p);
            const sev = severityOf(p);
            return (
              <li key={i}>
                <span className={"st-sev is-" + sev}>{WORD[sev][0].toUpperCase()}</span>
                <span>{at.prefix}{p.message}{p.suggestedFix ? ` (${p.suggestedFix})` : ""}</span>
                {p.rule && <a className="st-rule-chip" href={helpLinks("rule:" + p.rule).doc} target="_blank" rel="noopener noreferrer"
                  title={"What the rule " + enumWord(p.rule) + " checks, and how to fix it"}>{enumWord(p.rule)}</a>}
                {at.go && p.stepId && <Button kind="plain" onClick={() => onGo(p.stepId!)}>{at.go}</Button>}
              </li>
            );
          })}</ul>}
    </div>
  );
}
