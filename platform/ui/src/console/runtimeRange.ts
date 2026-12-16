/**
 * The runner versions an agent needs (requires.runtime), checked as One CommandCenter checks them
 * (PackageRegistry.satisfies): ^1.2.0, ~1.2.0, >=1.2.0, an exact 1.2.0, or * for any.
 */
const parse = (v: string): number[] | null => { const m = /^(\d+)\.(\d+)\.(\d+)/.exec(v.trim()); return m ? [+m[1], +m[2], +m[3]] : null; };
const cmp = (a: number[], b: number[]) => a[0] - b[0] || a[1] - b[1] || a[2] - b[2];

/** Whether a runner's version meets the range; an unknown version or a range that cannot be read does not. */
export function runtimeMet(version: string | null | undefined, range: string | null | undefined): boolean {
  const r = (range ?? "").trim();
  if (!r || r === "*" || r === "latest") return true;
  const v = parse(version ?? "");
  if (!v) return false;
  const exact = (s: string) => /^\d+\.\d+\.\d+$/.test(s.trim()) ? parse(s) : null;
  if (r.startsWith("^")) { const b = exact(r.slice(1)); return !!b && cmp(v, b) >= 0 && cmp(v, b[0] > 0 ? [b[0] + 1, 0, 0] : [0, b[1] + 1, 0]) < 0; }
  if (r.startsWith("~")) { const b = exact(r.slice(1)); return !!b && cmp(v, b) >= 0 && cmp(v, [b[0], b[1] + 1, 0]) < 0; }
  if (r.startsWith(">=")) { const b = exact(r.slice(2)); return !!b && cmp(v, b) >= 0; }
  const b = exact(r);
  return !!b && cmp(v, b) === 0;
}

/** The warning shown before a run on a runner that is too old for the agent, or null when it is fine. */
export function runtimeWarning(range: string | null | undefined, runner: { name: string; agent_version?: string | null } | undefined): string | null {
  if (!runner || runtimeMet(runner.agent_version, range)) return null;
  return "This agent needs runner version " + range + ", and " + runner.name + " has " + (runner.agent_version || "an unknown version")
    + ". The run will fail before it starts. Update the runner (Runners > Update), or choose another runner.";
}
