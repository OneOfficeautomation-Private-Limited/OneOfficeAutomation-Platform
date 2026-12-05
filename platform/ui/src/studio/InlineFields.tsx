import { useRef, type KeyboardEvent } from "react";
import type { FieldSpec, FlowStep, PackageManifest } from "../api/client";
import { findAction, setArg } from "./flowEdit";
import { MODEL_STEPS, isWindowTitle } from "./FieldKinds";
import { pickerFor } from "./Pickers";
import { InputField, parseValue } from "./StepForm";
import { connectionInputs, shownWhen } from "./stepKinds";

/**
 * Phase 2.3: the selected step's required inputs that are still empty, edited on its card under the title. The Details
 * panel stays the full editor; a field leaves the card once it is filled, so nothing is edited in two places. Plain
 * inputs (text, number, Yes/No, a choice, a variable) are fields here, reusing the Details panel's InputField; pickers,
 * tables, code, credentials and the other special fields get "Set in Details", which opens that field there.
 */

/** At most this many required inputs on a card. */
export const MAX_INLINE = 3;

const empty = (v: unknown) => v === undefined || v === null || v === "";

/** Inputs StepForm draws with an editor of its own (StepForm.tsx field()): never inline. */
function special(action: string, name: string, props: Record<string, FieldSpec>): boolean {
  if (["object", "selector", "window", "session", "assignments", "formula", "more_conditions", "iterator_args"].includes(name)) return true;
  if (action.startsWith("core/") && ["condition", "value", "automation", "inputs", "output_map", "label", "code", "seconds", "random_max", "subflow"].includes(name)) return true;
  if (action.startsWith("ooa.datatable/") && (name === "column" || name === "return_column")) return true;
  if (/^ooa\.(browser\/(type_text|element_action)|desktop_ui\/object_action)$/.test(action) && (name === "text" || name === "value" || name === "action")) return true;
  return "object" in props && "selector" in props && name === "action";
}

/** Whether an input is edited on the card (plain) or only in Details. */
export function isPlainInput(step: FlowStep, name: string, spec: FieldSpec, props: Record<string, FieldSpec>): boolean {
  if (special(step.action, name, props)) return false;
  if (spec.enum?.length || spec.type === "boolean") return true;
  if (["time_zone", "pattern", "locale", "delimiter", "encoding", "printer", "alternatives"].includes(name) || name.endsWith("_bytes")) return false;
  if (name === "connection" && MODEL_STEPS.test(step.action)) return false;
  const t = spec["x-ooa-type"];
  if (t !== undefined && !["String", "Number", "Boolean", "Variable", "Any"].includes(t)) return false;   // DateTime, File, List, Dictionary, Table, Credential, Code…
  if (isWindowTitle(step.action, name, spec)) return false;
  return !pickerFor(step, name, props as Record<string, unknown>);
}

/** The step's required inputs that are empty now (and shown in Details now), in the catalogue's order. */
export function missingRequired(step: FlowStep, packages: PackageManifest[]): { name: string; spec: FieldSpec; label: string; plain: boolean }[] {
  const spec = findAction(step.action, packages);
  const props = spec?.inputs?.properties ?? {};
  const pkg = packages.find((p) => p.id === step.action.split("/")[0]);
  const conn = connectionInputs(pkg);
  return (spec?.inputs?.required ?? []).filter((n) => n in props && empty(step.args?.[n]) && props[n].default === undefined
    && shownWhen(props[n]["x-ooa-visible-when"], (o) => step.args?.[o] ?? props[o]?.default) && !(step.connection && conn.has(n)))
    .map((n) => ({ name: n, spec: props[n], label: String(props[n]["x-ooa-label"] ?? n.replace(/_/g, " ")), plain: isPlainInput(step, n, props[n], props) }));
}

/** Focuses the field with this label in a panel (the Details panel), or else its first field. */
export function focusField(panel: HTMLElement | null | undefined, label: string) {
  const l = [...(panel?.querySelectorAll("label") ?? [])].find((x) => (x.textContent ?? "").replace(/ \*$/, "").trim().toLowerCase() === label.toLowerCase());
  l?.scrollIntoView?.({ block: "nearest" });
  const target = (l?.control as HTMLElement | null | undefined) ?? l?.closest(".ui-field")?.querySelector<HTMLElement>("input, select, textarea, button")
    ?? panel?.querySelector<HTMLElement>(".st-step-form input, .st-step-form select, .st-step-form textarea");
  target?.focus();
}

export function InlineFields({ step, line, packages, onArg, onDetails }: { step: FlowStep; line: number; packages: PackageManifest[];
  onArg: (name: string, value: unknown) => void; onDetails: (label: string) => void }) {
  const box = useRef<HTMLDivElement>(null);
  const missing = missingRequired(step, packages);
  if (!missing.length) return null;
  const shown = missing.slice(0, MAX_INLINE);
  // a field filled with Enter leaves the card: the cursor goes on to the next one, or back to the step
  const commit = (name: string, v: unknown) => {
    onArg(name, v);
    setTimeout(() => {
      if (document.activeElement && document.activeElement !== document.body) return;   // the person moved on themselves
      const next = box.current?.querySelector<HTMLElement>("input, select, button");
      (next ?? document.querySelector<HTMLElement>(`.st-steps [data-key="${CSS.escape(step.id)}"]`))?.focus();
    }, 0);
  };
  // the steps list's keys (Enter, Space, Delete, arrows) are not the step's while a field or link here has them
  const keep = (e: KeyboardEvent) => { if (!e.ctrlKey && !e.altKey && !e.metaKey && /^(Enter| |Delete|Backspace|Arrow\w+|\[|\])$/.test(e.key)) e.stopPropagation(); };
  return (
    <div ref={box} className="st-inline-fields" role="group" aria-label={"Required settings of line " + line} onKeyDown={keep}
      onContextMenu={(e) => e.stopPropagation()}>
      {shown.map((m) => m.plain
        ? <div key={step.id + ":" + m.name} className="st-inline-field">
            <InputField action={step.action} name={m.name} label={m.label} spec={m.spec} required value={step.args?.[m.name]}
              onCommit={(v) => commit(m.name, v)} apply={(t, f) => setArg(f, step.id, m.name, parseValue(t, m.spec))} />
          </div>
        : <div key={step.id + ":" + m.name} className="st-inline-field is-details">
            <span className="st-inline-label">{m.label} *</span>
            <button type="button" className="st-link" onClick={() => onDetails(m.label)} aria-label={"Set " + m.label + " in Details"}>Set in Details</button>
          </div>)}
      {missing.length > MAX_INLINE && <button type="button" className="st-link st-inline-more" onClick={() => onDetails(missing[MAX_INLINE].label)}>
        {missing.length - MAX_INLINE} more in Details</button>}
    </div>
  );
}
