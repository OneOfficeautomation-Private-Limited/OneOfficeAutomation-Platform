import type { SummaryPart } from "./toolkits";

/**
 * Parts of a step card in the List view (Phase 2.2), kept out of Editor.tsx: the summary as pills, and the thin End row
 * that closes a block.
 */

/** Pills shown for a step's inputs; more are counted, and the whole summary is in the tooltip and for screen readers. */
const MAX_PILLS = 3;

/**
 * The step's summary on its card: each named input as a pill (its name, then its value), at most three, then where the
 * outputs are kept; a sentence (a condition, a loop, the step's note) stays text. Screen readers read the text form.
 */
export function SummaryPills({ parts, text }: { parts: SummaryPart[]; text: string }) {
  if (!parts.length) return <span className="st-step-sum" />;
  const ins = parts.filter((p) => !p.out), outs = parts.filter((p) => p.out);
  const shown = ins.slice(0, MAX_PILLS);
  return (
    <span className="st-step-sum st-sum-pills" title={text}>
      <span className="ui-sr">{text}</span>
      {shown.map((p, i) => p.name
        ? <span key={i} className="st-sum-pill" aria-hidden="true"><span className="st-sum-k">{p.name}</span><span className="st-sum-v">{p.value}</span></span>
        : <span key={i} className="st-sum-text" aria-hidden="true">{p.value}</span>)}
      {ins.length > MAX_PILLS && <span className="st-sum-more" aria-hidden="true">+{ins.length - MAX_PILLS}</span>}
      {outs.map((p, i) => <span key={"o" + i} className="st-sum-pill is-out" aria-hidden="true"><span className="st-sum-v">{p.value}</span></span>)}
    </span>
  );
}

/**
 * The thin closing row of an If, Loop, While, Try or Switch ("End If"). It is not a step: it has no line number, cannot
 * be selected, moved or given a breakpoint, and is not in the Tab order (the block is). Clicking it selects the block.
 */
export function EndRow({ label, line, depth, blockSelected, onSelectBlock }:
  { label: string; line: number; depth: number; blockSelected: boolean; onSelectBlock: () => void }) {
  return (
    <li className="st-end-row">
      <button type="button" tabIndex={-1} className={"st-step-end" + (blockSelected ? " is-block-selected" : "")}
        aria-label={label + ": the end of the block on line " + line + ". Selects the block."} title={"The end of the block on line " + line + ": click to select the block"}
        onClick={onSelectBlock}>
        <span className="st-step-end-n" aria-hidden="true" />
        <span className="st-fold-slot" aria-hidden="true" />
        <span className="st-guides" style={{ width: `calc(${depth} * var(--st-indent))` }} />
        <span className="st-step-end-mark" aria-hidden="true" />
        <span className="st-step-end-label">{label}</span>
      </button>
    </li>
  );
}
