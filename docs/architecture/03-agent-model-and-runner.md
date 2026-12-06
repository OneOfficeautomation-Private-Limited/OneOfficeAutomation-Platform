# 03 Agent model and runner

## What this covers / who it is for

This document describes the agent definition format (the "Flow JSON") and how the Runner engine executes it: kinds of
agent, variables and types, steps and blocks, expressions, sessions, error handling and retries, child agents, the
events a run emits, the plan hash, the debugger hooks, "Run from here" with carried-over values, and the Python
reference runner with its conformance cases. It is for developers who work on the engine or on Studio, toolkit
authors who need to know how their actions are called, and anyone who generates agent JSON by program.

## Contents

1. [Where the format is defined](#1-where-the-format-is-defined)
2. [Top-level structure](#2-top-level-structure)
3. [Variables and types](#3-variables-and-types)
4. [Steps](#4-steps)
5. [Blocks and control flow](#5-blocks-and-control-flow)
6. [Values, expressions and interpolation](#6-values-expressions-and-interpolation)
7. [Conditions](#7-conditions)
8. [Sessions and saved connections](#8-sessions-and-saved-connections)
9. [Error handling and retries](#9-error-handling-and-retries)
10. [Child agents](#10-child-agents)
11. [Run lifecycle, events and result](#11-run-lifecycle-events-and-result)
12. [Determinism: the plan hash](#12-determinism-the-plan-hash)
13. [Debugger hooks](#13-debugger-hooks)
14. [Run from here and carried-over values](#14-run-from-here-and-carried-over-values)
15. [Where the engine runs](#15-where-the-engine-runs)
16. [Python reference runner and conformance](#16-python-reference-runner-and-conformance)
17. [Related documents](#related-documents)

---

## 1. Where the format is defined

| Artefact | Role |
| --- | --- |
| `contracts/flow-schema/flow.v1.json` | JSON Schema of an agent. Checked when `adapters-jackson` is on the class path (`NetworkntFlowSchemaValidator`). |
| `runner/.../FlowValidator.java` | Semantic checks: kinds, declared variables, known actions and inputs, capability rules. Always runs. |
| `runner/.../Runner.java` | The interpreter. |
| `runner/.../CorePackage.java` | Declares the `core/*` actions (manifest only; the engine implements them). |
| `contracts/conformance/cases/*.json` | Cases every runner implementation must pass identically. |

Validation failures raise `FLOW.INVALID` with the number of problems and the first one.

## 2. Top-level structure

```json
{
  "kind": "TaskBot",
  "id": "invoice_worker",
  "name": "Invoice worker",
  "description": "Posts one invoice",
  "version": "1.0.0",
  "tags": ["finance"],
  "requires": {
    "packages": {"ooa.excel": "^1.0.0"},
    "capabilities": ["desktop"],
    "files": ["Templates/invoice.xlsx"]
  },
  "variables": [ ... ],
  "steps": [ ... ],
  "subflows": [ {"name": "Login", "steps": [ ... ]} ],
  "errorHandling": {"default": "stop", "retry": {"max": 2, "backoff": "exponential", "delayMs": 500}},
  "ui": { ... }
}
```

| Field | Meaning |
| --- | --- |
| `kind` (required) | `TaskBot` (an ordinary agent), `ApiTask` (headless agent; may not require the `desktop` capability nor use a desktop action), `Process` (a workflow), `Form`, or `Agent` (an AI agent definition with an `agent` section instead of `steps`) |
| `id`, `name` (required) | Agent id (unique in the repository) and display name |
| `requires.packages` | Toolkit id to version range: `^1.2.0`, `~1.2.0`, `>=1.2.0` or an exact `1.2.0` (`PackageRegistry.satisfies`) |
| `requires.runtime` | Runner version range, in the same syntax (`>=0.6.0`, `^0.6.0`, `~0.6.0`, `0.6.0`, `*`). The validator refuses a range it cannot read. One CommandCenter enforces it: a pool only picks runners whose version meets it, and a run sent to a named runner that does not fails with `RUN.RUNTIME_MISMATCH` when the runner claims it |
| `requires.capabilities` | `desktop`, `browser`, `network`, `filesystem`, `ai` |
| `requires.files` | Repository files the runner receives with the job, placed at the same path in its workspace |
| `errorHandling.default` | `stop` (default) or `continue` for failures outside any Try block (top level only) |
| `errorHandling.retry` | Default retry policy for every step that has none |
| `onError` | The agent's error handler: `as`, `steps`, `then` (`fail` or `succeed`), `screenshot` (section 9) |
| `agent` | For `kind: Agent`: `instructions`, `goalTemplate`, `modelConnection`, `tools`, `maxSteps`, `maxCostUsd`, `temperature`, `outputSchema` |
| `ui` | Designer layout only; ignored by the engine and left out of the plan hash |

The Java Runner refuses `kind: Agent` with `RUN.WRONG_KIND`; AI agents in the Java platform are built with the
`ooa.ai_agent/run` action inside an ordinary agent (see [08-ai-architecture.md](08-ai-architecture.md)). The
`Agent` kind with its own runtime exists in the Python reference (`reference/ooa/agents/runtime.py`).

Other workspace item types sit beside agents: forms `*.form.json`, workflows `*.process.json`, document automations
`*.doc.json`, Prompt Skills `ai-skills/*.json`, scripts `*.py`, `*.ps1`, `*.vbs`, `*.js`, and custom connectors
`connectors/*.connector.json`.

## 3. Variables and types

```json
{"name": "work_item", "type": "Dictionary", "direction": "input", "required": true, "description": "The queue item"}
{"name": "total", "type": "Number", "direction": "output", "kpi": true}
{"name": "mode", "type": "String", "direction": "input", "enum": ["fast", "safe"], "default": "safe"}
```

| Property | Values |
| --- | --- |
| `type` | `String`, `Number`, `Boolean`, `DateTime`, `List`, `Dictionary`, `Table`, `Record`, `File`, `Window`, `UIElement`, `Credential`, `Any`, `Time`, `TimeSpan`, `Image`, `Binary` (`OoaType`) |
| `direction` | `input` (supplied by the caller), `output` (returned), `in_out` (both), `local` (default) |
| `required` | For inputs: missing gives `RUN.INPUT_MISSING` |
| `default` | Starting value (deep-copied for each run) |
| `enum` | Allowed input values (`RUN.INPUT_INVALID` otherwise) |
| `kpi` | Output recorded as a business KPI after each successful run (see `Dashboards`) |
| `private` | The value is masked (`****`) in step logs, `variable.set` events, debug views, the value trail, `run.finished` outputs and run history; text of 4+ characters joins the run's secrets. Not allowed with `kpi`. Older runners ignore it |

Rules enforced by the engine (`Runner.Scope`):

- Every variable must be declared; reading or writing an undeclared one fails with `VAR.UNDECLARED`.
- Values are converted to the declared type on every assignment (`Values.coerce`). Numbers are always `BigDecimal`
  (expressions use `MathContext.DECIMAL128`), so money arithmetic is exact.
- A Table is `{"columns": [...], "rows": [[...], ...]}`.
- **Time** (`LocalTime`) is a time of day without a date or zone. It is read from `14:30`, `14:30:05`, `9:05`, `2:30 PM`
  or a DateTime (its time of day); its text and JSON form is `14:30:00`.
- **TimeSpan** (`Duration`) is a length of time and may be negative. It is read from ISO 8601 (`PT2H15M`, `P1DT3H`,
  `-PT30M`), a clock (`01:30:00`, `1.02:03:04` with days), units (`2h 15m`, `1d 3h`, `90s`, `1.5 hours`) or a number of
  seconds; its text and JSON form is ISO 8601 (`PT2H15M`, `-PT30M`, `PT0S`).
- **Binary** (`sdk.BinaryValue`) is bytes held in memory with a media type. It is read from a file path (relative paths
  from the run's working folder; at most 256 MB), Base64 text, a `data:` URI, a list of byte values (0 to 255), an Image,
  or its JSON form `{"$binary": "<Base64>", "mime": "text/plain"}`.
- **Image** (`sdk.ImageValue`) is a picture held in memory as PNG bytes with its width and height. It is read from a
  picture file (PNG, JPEG, BMP or GIF; other formats are converted to PNG once), a Binary holding a picture, Base64 text
  or `{"$binary": ...}`; its JSON form adds `"mime": "image/png", "width": w, "height": h`. An Image can be given
  directly to the `image` and `template` file fields of the Image commands (and the `image` field of the Word and PowerPoint picture commands): the runner writes it to
  a temporary PNG that is deleted when the run ends. Any other file field refuses it with `VAR.TYPE_MISMATCH`.
- Image and Binary values are never written out in full in events, logs or the debugger: `Values.safeRepr` and
  `Values.toDisplay` show `Image 640x480` or `Binary 1.2 KB`. Run outputs (`RunResult.toMap`) carry the JSON form, which
  a variable of the same type reads back unchanged. The text of an Image or Binary (`${pic}`, a String variable) is
  the same summary; use `toBase64()` for the bytes.
- Supplying an input that is not declared as `input` or `in_out` fails with `RUN.INPUT_UNKNOWN`.
- An input given as `{"$credential": "folder/credential/attribute"}` is resolved from the vault before the run starts
  and becomes a `SecureString`. A Credential variable's default may be one such reference (never the secret itself);
  it is resolved the same way when no value is given.
- `sys` and `global` are reserved names. `$sys.*` is computed at the moment of use (date, time, now, today, year …
  timestamp, os, os_version, machine, user, user_domain, home_folder, temp_folder, workspace, processors, CPU and RAM
  use, run_id, bot_id, bot_name, principal, newline, tab, empty). `$global.*` comes from the `global_values` service
  (One CommandCenter shared values, with a person's own value where the value is changeable) or `global-values.json` in
  the workspace. Both are read-only (`VAR.READ_ONLY`).

## 4. Steps

```json
{"id": "s3", "action": "ooa.excel/read_range",
 "args": {"session": "excel", "range": "A1:D20"},
 "out": {"table": "rows"},
 "retry": {"max": 3, "backoff": "exponential", "delayMs": 1000, "codes": ["EXCEL.*"]},
 "timeoutSeconds": 120,
 "connection": "finance_sharepoint",
 "continueOnError": false,
 "disabled": false,
 "description": "Read the invoice lines"}
```

| Field | Meaning |
| --- | --- |
| `id` | Unique step id; used by events, breakpoints, Run from here and error reports |
| `action` | `<toolkit id>/<action id>`, for example `ooa.excel/open`, or `core/<action>` |
| `args` | Inputs (see section 6 for value forms) |
| `out` | Map from the action's output name to a variable name |
| `children`, `else`, `elseIf`, `catch`, `finally`, `cases`, `default` | Nested step lists for blocks |
| `retry` | Step retry policy (overrides `errorHandling.retry`) |
| `timeoutSeconds` | Overrides the action's own timeout (`@Action(timeoutSeconds)`, default 60) |
| `connection` | Name of a saved connection that fills empty inputs (section 8) |
| `continueOnError` | Log a warning and go on when the step fails |
| `disabled` | Skipped entirely (no events) |

For each leaf step the engine: checks for cancel, pause and the run deadline; calls the debugger hook; notes the
value trail; emits `step.started`; resolves `args`; merges the saved connection; checks inputs against the manifest
(required, pattern, enum, min/max); calls the action on a worker thread with the timeout; stores outputs through
`out`; emits `step.finished` or `step.failed`.

## 5. Blocks and control flow

All control flow is expressed with `core/*` actions:

| Action | Behaviour |
| --- | --- |
| `core/if` | `args.condition`; `children` when true, then each `elseIf` entry `{condition, children}`, then `else` |
| `core/switch` | `args.value` is compared with each `cases` entry `{values, children}` in order; the first case with a matching value runs (no fall-through), otherwise `default`. `args.match`: `equals` (the `==` rules, so `5` matches `"5"`), `contains`, `starts_with`, `ends_with`, `regex`, or `expression` (each case value is a condition and `value` is unused); `ignore_case` for text. The log says which case ran. Break and Continue inside a case reach the enclosing loop. The validator wants at least one case, each with values, a `value` unless `match` is `expression`, and literal regex patterns that compile (`SWITCH.BAD_REGEX` at run time otherwise) |
| `core/state_machine` | `states`: `[{name, entry, transitions: [{to, when, steps}], final}]`. Starts in `args.initial` (the first state when empty) and runs its `entry` steps; a `final` state then ends the step, otherwise its `transitions` are tried in order and the first whose `when` holds (the same condition forms as `core/if`, toolkit conditions included), or that has no `when`, runs its `steps` and enters state `to`. No true transition fails with `STATE.NO_TRANSITION`; more than `args.max_transitions` (default 1,000) with `STATE.LIMIT`. The log names each state entered and each transition taken. Break and Continue inside a state reach the enclosing loop; Go to cannot jump into or out of a state's step lists. The validator wants unique state names, a start state and transition targets that exist, no transition after one without `when`, no transitions on a final state and some on every other state, every state reachable from the start, and a reachable final state |
| `core/loop` | `args.iterator`: `times` (`count`, start and step), `while` (`condition`), `list`, `dictionary`, `dictionary_keys`, `dictionary_values`, `table_rows` (`over`), or a toolkit iterator `pkg/iterator` with `iterator_args`. Options: `from_index`, `to_index`, `step`, `reverse`, `label`, `max_iterations` (default 100,000) |
| `core/break`, `core/continue` | Leave or skip the current (or labelled) loop; outside a loop the run fails with `FLOW.BAD_BREAK` |
| `core/try` | `children`, then `catch` entries `{codes, as, message_to, line_to, screenshot, continueOnError, rethrow, children}`, then `finally` (always runs) |
| `core/parallel` | Each child is a branch run on a virtual thread; `max_concurrency` default 4; the first error is raised after all branches end |
| `core/step` | A named group of steps (for structure and folding) |
| `core/set` | Assign a value to a variable |
| `core/set_many` | Assign several variables in one step, in order (`assignments`: records with `variable` and `value`); each row follows the rules of `core/set` |
| `core/log` | Log a message at a level |
| `core/delay` | Wait `seconds` (optionally random up to `random_max`; unit seconds, milliseconds or minutes) |
| `core/wait_until` | Poll a condition (`timeout_seconds` default 30, `poll_seconds` default 1, `fail_on_timeout`); output `met` |
| `core/throw` | Raise an error with `code`, `message`, `suggested_fix`, `retryable`, `details` |
| `core/stop` | End the current agent, as success or as failure (`AGENT.STOPPED`); Finally blocks still run |
| `core/pause` | Pause the run from inside, as the Pause button does |
| `core/comment` | Nothing at run time |
| `core/run_bot` | Run a child agent (section 10) |
| `core/run_subflow`, `core/exit_subflow` | Run one of the agent's subflows by name; leave the subflow being run (see below) |
| `core/label`, `core/goto` | A named place; carry on from a label (see below) |

**Subflows.** Next to `steps`, an agent may have `"subflows": [{"name": "Login", "steps": [...]}]`: named step lists
kept inside the same agent. `core/run_subflow` (`args.subflow`) runs one in the same run, with the agent's own
variables, sessions and events (no inputs or outputs of its own; for that use a child agent, section 10). A subflow
may run other subflows and itself, up to `Runner.MAX_SUBFLOW_DEPTH` (100) deep, `SUBFLOW.DEPTH` beyond. Its errors
reach the Try around the Run subflow step. `core/exit_subflow` ends the subflow (Finally blocks run on the way out) and
the caller carries on. Exit loop, Continue loop and Go to cannot leave a subflow: the check refuses them, and at run
time they fail with `FLOW.BAD_BREAK` / `FLOW.BAD_GOTO`. The check also refuses unknown subflow names, duplicate and empty
names, and Exit subflow in the main steps. Step ids are unique across the main steps and every subflow; a Catch's `line`
for a subflow step is its line within the subflow, with `subflow` naming it.

**Labels and Go to.** `core/goto` (`args.label`) carries on from the `core/label` with that `name` in the same step list
or a list around it; Finally blocks of the blocks it leaves run, and Loops it leaves end. It cannot jump into a block,
out of a Parallel branch, into or out of a state machine's step lists, or out of a subflow, and a label name may be used only once among the labels a Go to can see;
the check refuses all of these. It is a signal caught by the step list that holds the label, which continues from the
label's place. A run allows `RunOptions.maxJumps` jumps (default 10,000; child agents get the same allowance), then
fails with `GOTO.LIMIT`.

Toolkit iterators can be endless (for example the trigger loop), so range options are applied while reading.

## 6. Values, expressions and interpolation

`Expressions.resolve` turns each argument into a value:

| Form | Example | Result |
| --- | --- | --- |
| Whole reference | `"$invoice.lines[0].amount"` | The value with its type kept |
| Interpolated text | `"Dear ${customer.name}"` | Text; inside `${...}` a bare path means a variable |
| Expression object | `{"expr": "max($a, 3) * 2"}` | Evaluated result |
| Vault reference | `{"$credential": "finance/sap/password"}` | `SecureString` fetched just in time |
| Anything else | literal JSON | As written; maps and lists are resolved recursively |

The expression language is a small, sandboxed grammar implemented with a hand-written Pratt parser (`Expressions`):
literals, `$variables` with `.field` and `[index]` access, list literals, unary and binary operators (`+ - * / %`,
comparisons, `and`, `or`, `not`, `&&`, `||`, `!`) and calls to allow-listed functions only. There is no reflection
and no method call on objects. The functions (`Functions`) are:

`upper lower trim len concat contains startsWith endsWith replace substring split join toNumber toString toBoolean
indexOf left right repeat padLeft padRight titleCase normalizeSpace
round floor ceiling truncate abs power sqrt mod min max sum average clamp
now today dateAdd dateDiff formatDate parseDate coalesce isEmpty keys values get regexMatch
regexExtract jsonParse jsonStringify if guid first last union intersection base64Encode base64Decode uriEncode uriDecode
time timeSpan timeBetween totalSeconds totalMinutes totalHours totalDays
imageWidth imageHeight binaryLength toBase64 fromBase64`

Calculations (16 Nov 2026): `floor`, `ceiling` and `truncate` take an optional number of decimals (`floor(2.349, 2)` is
2.34); `power(x, y)` is exact for whole powers from 0 to 1000 and otherwise worked out as a double (`power(2, 0.5)`,
`power(2, -2)`), as is `sqrt`; `mod(a, b)` keeps the sign of `a`; `average` takes a list or several values and keeps up to
10 decimals; `clamp(x, low, high)` keeps a value inside a range. Text: `indexOf(text, find, start)` counts from 0 and
gives -1 when not found; `left`/`right` take that many characters; `padLeft`/`padRight` fill to a width with a
character (a space by default); `titleCase` starts each word with a capital; `normalizeSpace` turns every run of
spaces, tabs, line breaks and no-break spaces into one space and trims the ends.

`first`/`last` take a list, a Data Table (its rows) or a text (its characters); `union`/`intersection` keep the first
list's order without repeats; `uriEncode` encodes as JavaScript's `encodeURIComponent` (a space is `%20`) and
`uriDecode` leaves `+` as it is. Date units are seconds, minutes, hours, days and weeks. Bad syntax raises `EXPR.INVALID`.

Time and TimeSpan in expressions (the operators on the older types are unchanged):

| Expression | Result |
| --- | --- |
| `$date + $span`, `$date - $span`, `dateAdd($date, $span)` | DateTime |
| `$time + $span`, `$time - $span` | Time (wraps round midnight) |
| `$span + $span`, `$span - $span`, `$span * 2`, `$span / 4`, `-$span` | TimeSpan |
| `$span / $otherSpan` | Number |
| `$time > '12:00'`, `$span < '3h'` | Boolean (text on one side is read as a Time or TimeSpan) |
| `time('2:30 PM')`, `time(9, 5)`, `time($date)` | Time |
| `timeSpan('2h 15m')`, `timeSpan(90, 'minutes')` | TimeSpan |
| `timeBetween($start, $end)` | TimeSpan between two DateTimes or two Times (`$date - $date` stays an error) |
| `totalSeconds($span)`, `totalMinutes`, `totalHours`, `totalDays` | Number |
| `imageWidth($pic)`, `imageHeight($pic)`, `binaryLength($bytes)`, `len($bytes)` | Number |
| `toBase64($bytes)` (also an Image, or text as UTF-8), `fromBase64('aGk=', 'text/plain')` | Text, Binary |

A zero TimeSpan and an empty Binary count as false in conditions.

## 7. Conditions

A condition (used by `core/if`, `elseIf`, `while` loops and `wait_until`) may be:

- a Boolean, or a string evaluated as an expression;
- `{"all": [...]}`, `{"any": [...]}`, `{"not": ...}`;
- `{"expr": "..."}`;
- a comparison `{"op": "eq", "left": ..., "right": ...}` with `op` one of `eq ne lt le gt ge contains matches empty in
  between` and options `ignoreCase`, `trim`, `includeTime`, `ignoreLineBreaks` (`Conditions.compare`);
- a toolkit condition `{"condition": "ooa.browser/element_exists", "args": {...}}` (methods marked `@Condition`);
- any of these with `waitSeconds` and `pollSeconds`, which re-checks until true or the wait ends.

## 8. Sessions and saved connections

- **Sessions** are named objects an action opens and later steps use: a workbook, a browser, an SSH terminal. They
  live in the run's `sessions` map. `ActionContext.session(name, type)` fetches one; `sessionOrOnly` uses the only open
  session of that type when the step keeps the default name. Missing sessions raise `SESSION.NOT_FOUND`. All sessions
  that implement `AutoCloseable` are closed when the run ends, unless a child agent borrowed its parent's sessions.
- **Saved connections** hold a toolkit's address and other values plus vault references for its credentials. A step
  names one with `connection`; empty inputs are filled from it, and credentials are fetched from the vault at that
  moment. Connections come from the `connections` service (One CommandCenter table `connections`, sent with each job) or
  `connections.json` in the workspace. A connection for another toolkit gives `CONNECTION.WRONG_TOOLKIT`.

## 9. Error handling and retries

- Errors are `OoaException` (`code`, `message`, `suggestedFix`, `retryable`, `details`, `stepId`). Codes are upper
  case and dotted (`FILE.NOT_FOUND`). An unexpected Java exception inside an action becomes `ACTION.UNEXPECTED`; a
  missing class in a slim program becomes `ACTION.NOT_IN_THIS_PROGRAM`.
- **Catch matching** (`ErrorCodes.matches`): an exact code, `*`, a prefix such as `BROWSER.*`, or a kind name that cuts
  across toolkits: `NOT_FOUND`, `FILE_NOT_FOUND`, `WINDOW_NOT_FOUND`, `OBJECT_NOT_FOUND`, `TIMEOUT`, `AUTH_FAILED`,
  `RATE_LIMITED`, plus legacy names such as `SAP.ERROR`.
- A Catch can store the error as a Dictionary (`as`), its message (`message_to`) and line (`line_to`), take a
  screenshot (service `screen_capture`, else the desktop), run its body with `continueOnError`, and `rethrow`.
- **Retries** apply to leaf actions. Policy: `max` (default 0), `delayMs` (default 500), `backoff: exponential`
  (doubles each attempt) and optional `codes`. Without `codes`, only errors marked retryable (for example HTTP 429
  and 5xx in cloud toolkits, `STEP.TIMEOUT`, `WAIT.TIMEOUT`) are retried. Each retry emits `step.retry`.
- **Timeouts**: a step over its time gives `STEP.TIMEOUT` (retryable); the whole run over `maxRunSeconds` gives
  `RUN.TIMEOUT`. Run workers set 24 hours.
- **Stopping**: the cancel flag makes the next check raise `RUN.CANCELLED`, which ends the run as `stopped` and is never
  caught by a Catch block.
- **The agent's error handler** (`onError`, "On error" in OneAgentStudio): steps that run once when an error escapes
  every Try block of the main steps (`Runner.Run.handleError`).

  ```json
  "onError": {"as": "err", "then": "fail", "screenshot": false, "steps": [ ... ]}
  ```

  - It runs before sessions are closed, so its steps can still use the open browser, workbook or window (take a
    screenshot, close an application, send a mail). Sessions close after it.
  - `as` (a declared Dictionary or Any variable) receives the error as a Catch does (`code`, `message`,
    `suggestedFix`, `stepId`, `details`, `line`, `action`) plus `stack`: the agents and steps it happened in, from the
    outermost run (`[{automation, stepId}]`). `screenshot` takes a picture first (as a Catch does) into
    `screenshot`.
  - `then: fail` (the default) ends the run `failed` with the **original** error, so One CommandCenter, retries and
    parent agents see the real cause. `then: succeed` ends it `success`; a warning is logged and `run.finished`
    carries the handled error as `handledError`.
  - An error inside the handler is logged (level `error`) and the run fails with the original error; the handler never
    handles its own errors. A Stop agent step inside it ends the handler; `then` still applies.
  - It is not started by: errors a Catch handles, steps with `continueOnError` (or `errorHandling.default:
    continue`), a Stop agent step (`AGENT.STOPPED` is a deliberate end), stopping the run (`RUN.CANCELLED`), errors
    before the first step (validation, inputs) or `break`/`continue` outside a loop.
  - When the run went over its time limit (`RUN.TIMEOUT`), the handler gets 60 extra seconds.
  - A child agent has its own handler. The parent's handler sees a child's failure only when it escapes the child
    (the child had no handler, or its handler ended with `fail`), as the error of the parent's Run agent step
    (`details.childStepId`).
  - Its steps follow the main steps in line numbers (`Steps.walkFlow`), and every walker (validator, plan hash,
    toolkit and child-agent lists, code analysis) includes them; step ids are unique across both.

## 10. Child agents

`core/run_bot` runs another agent inside the same run:

| Input | Meaning |
| --- | --- |
| `automation` | The child agent's id |
| `version` | A version number, a label, or `production` (default) |
| `inputs` | The child's inputs |
| `output_map` | Child output name to parent variable |
| `repeat`, `repeat_delay_seconds` | Run it several times |
| `fail_on_error` | Default true; false records the failure in the outputs and carries on |
| `same_session` | Share the parent's open sessions (browser, workbook) |
| `timeout_seconds` | Limit for the child (`CHILD.TIMEOUT`) |

- The child gets a new variable scope with only its own inputs and outputs. Its run id is
  `<parent run>.<step id>[.<n>]`.
- The parent's secrets are added to the child's mask list, and pause, cancel and the debugger pass down.
- Nesting is limited to `Runner.MAX_CHILD_DEPTH` = 10 (`CHILD.DEPTH`).
- Child definitions come from the `repository` service (`AutomationRepository.get(id, version)`). On a runner, the
  One CommandCenter sends the production versions of all child agents with the job (collected transitively, at most 10
  levels and 100 agents).
- Toolkit actions can also start a child agent through `ChildAgents` (session key `ooa.child_agents`), for example the
  interrupt handlers that run a recovery agent when an unexpected window appears.

## 11. Run lifecycle, events and result

Each event is a `RunEvent(runId, seq, type, ts, stepId, data)`. `runId` is the run that emitted it: the run itself, or a
sub-run inside it: a child agent (`<run>.<step>`, `<run>.<step>.<n>` for a loop of them), an AI agent's tool run
(`<run>.<step>.tool-<n>`, started through the `bot_invoker` service with `BotInvoker.SubRun`) or an interrupt handler
(`<run>.handler-<id>`). Within one run `seq` increases by one per event; a runner sends the whole job's events (the
run and its sub-runs) through `EventSink.oneNumbering`, so they share one numbering and One CommandCenter, which keeps
one event per run and number, keeps them all. An event longer than its column is stored with its long values
shortened, so it stays valid JSON; an unreadable stored event is skipped when read.

| Event | Data |
| --- | --- |
| `run.started` | `automation`, `kind`, `planHash`, `depth`, `totalSteps`, `startAt`, `onlyStep`; for a sub-run `parentRunId` and `parentStep` (the run and step that started it) |
| `step.started` | `action`; `parent`: the step it sits in (a block, loop, parallel branch or subflow call; absent at the top of its run); `subRun`: the run's id when the run is a sub-run |
| `step.finished` | `action`, `durationMs` |
| `step.failed` | `action`, `durationMs`, `code`, `message`, `suggestedFix`, … |
| `step.retry` | `attempt`, `code`, `delayMs` |
| `step.healed` | `by` (the fallback locator that found the element; before the step's `step.finished` or `step.failed`) |
| `interrupt.handled` | `handler`, `beforeStep`, `times` (an interrupt handler ran) |
| `variable.set` | `name`, `value` (safe text form; `edited` or `carried` when set by the debugger or carry-over) |
| `log` | `level`, `message` (secrets replaced by `****`) |
| `run.paused`, `run.resumed` | Optional `message` and `byAgent` for `core/pause` |
| `error_handler.started` | `code`, `message`, `then` (the agent's error handler starts; step id = the failed step) |
| `error_handler.finished` | `status` (`done`, `failed` or `stopped`), `durationMs` |
| `run.finished` | `status`, `durationMs`, `error`, `outputs`; `handledError` when the error handler ended the run as succeeded |

`EventSink` implementations: an in-memory list (tests, Studio), a console printer (`ooa run`), and the run worker's
JSON-line stream to the runner, which posts batches to One CommandCenter (`run_events`).

A run's trace (console run view, Trace tab; trace export over OTLP) is built from these events when it is read, with
no spans table (`controlroom/runs/RunTrace`): `run.started` of a sub-run places it under its `parentStep`,
`step.started` under its `parent` (events from older runners, which have no `parent`, under the innermost step of
their run still open), and each AI call under the step pass of its `step_id` and `sub_run_id` (kept on `ai_calls`,
with the cost One CommandCenter works out from the connection's prices).

The `RunResult` holds `runId`, `automationId`, `status` (`success`, `failed`, `stopped`), `outputs` (all `output` and
`in_out` variables), `error`, `durationMs`, `planHash` and `stepsExecuted`. At the end of a top-level run every
`SecureString` is wiped from memory.

## 12. Determinism: the plan hash

`planHash` is the SHA-256 over three canonical JSON documents: the agent without its `ui` section, the resolved
version of every toolkit its steps use, and the inputs. The same agent, inputs and toolkit versions always give the
same hash, which lets operators compare runs, replay with confidence and tie a run to exactly what was executed.

## 13. Debugger hooks

`RunOptions.debugger(Runner.Debugger)` installs a hook called before every step, in child agents too. The hook gets a
`Frame`:

| Member | Meaning |
| --- | --- |
| `stepId()`, `action()`, `automation()` | Where the run is |
| `depth()` | 0 for the agent being run, 1 for its children, … |
| `level()` | Step nesting across agents, for step over and step out |
| `stack()` | `{automation, stepId}` for each running agent and each Run subflow call, outermost first; entries inside a subflow also have `subflow` |
| `subflow()` | The subflow the step is in, or null for the main steps |
| `variables()` | Declared variables, credentials masked |
| `setVariable(name, value)` | Change a value while stopped (converted to its type; emits `variable.set` with `edited`) |

Studio's `StudioDebugger` implements breakpoints (step ids, also in child agents), step into, step over and step out
by blocking in `beforeStep`. The runner itself has no Studio code; only this interface.

## 14. Run from here and carried-over values

`RunOptions` supports two test modes, used by Studio's step menu:

- `startAt(stepId)` – **Run from here**. Steps before the start step (in document order) are skipped and emit no
  events. Blocks that contain the start step are entered without being evaluated: an If does not check its condition,
  a Switch goes into the case (or default) holding the start step without comparing values, a State machine starts in
  the state (or on the transition) holding the start step and then carries on as usual, a Loop runs one pass
  without setting its item or index, a Parallel runs only the branch with the start step, and a
  Try keeps its Catch and Finally when the start step is in the Try part. After those blocks the run continues
  normally. An unknown step gives `RUN.START_NOT_FOUND`. A start step inside a subflow runs that subflow from the step
  to its end, as if called; the main steps do not run and the run ends with the subflow.
- `onlyStep(stepId)` – **Run this step only**. As above, then the run ends successfully after that step (for a block,
  after everything in it).
- `trail(ValueTrail)` – records the agent's variables (plain JSON copies, never credentials or secret values) when each
  step starts for the first time and at the end. `ValueTrail.before(stepId)` returns the values at that step, or the
  end values when the run failed or stopped before reaching it. `keepFrom(older)` keeps an earlier trail's values for
  the steps a partial run skipped.
- `carryOver(map)` – values to place in variables before the start step. Inputs given to the run win; credentials,
  undeclared names and values of the wrong type are left out. Carried values are logged and emitted as `variable.set`
  with `carried: true`.

Studio keeps the last trail per agent. `POST /studio/api/runs` with `start_at` or `only_step` uses it by default and
answers `carried_over: "step"` or `"end"`; `carry_over: false` starts from the defaults. These options apply to the
agent being run, not to its child agents.

## 15. Where the engine runs

```
Runner.builder(registry)
      .sink(eventSink).workDir(dir).tenant(t).principal(user)
      .service("vault", vault).service("repository", repo).service("bot_invoker", invoker)
      .service("global_values", supplier).service("model_connections", ...).service("connections", supplier)
      .schemaValidator(validator)
      .build()
      .run(flow, inputs, options)
```

| Host | How it builds the Runner |
| --- | --- |
| Studio (`StudioServer`) | In the Studio process; vault from environment variables (`EnvVault`) or the linked One CommandCenter; debugger and value trail |
| Run worker (`RunWorker`) | One JVM per job. Line protocol with the runner: stdin carries the job, then `credential` answers and `cancel`/`pause`/`resume`; stdout carries `event` lines, `credential` requests (`{id, ref}`) and the final `result`. Secrets arrive only on request and live only in memory |
| One CommandCenter (`ServerlessRuns`) | Serverless Agent APIs on the virtual runner `dev_serverless`, with a limited toolkit list, paths confined to the run's temporary workspace (`confine_paths`), 4 at once and 5 minutes each at first (Settings `serverless_parallel` up to 16, `serverless_max_minutes` up to 60) |
| Command line | `ooa run FILE` with a console sink; `ooa validate`; `ooa conformance DIR` |

## 16. Python reference runner and conformance

`reference/` holds the Python 3.12 reference implementation (`oneofficeautomation-reference` 0.1.0): SDK
(`ooa/sdk`), runner (`ooa/runner/interpreter.py`, `expressions.py`, `validate.py`, `error_codes.py`, `events.py`), a
few packages, an AI gateway and the `Agent`-kind runtime with approvals and an MCP server (`ooa/agents`). It is a design
source, not shipped.

`contracts/conformance/cases` holds 18 cases (decimal arithmetic, interpolation, if/else-if/else, loops with break and
continue, table and dictionary loops, while limits, try/catch by prefix with finally, uncaught errors, continue on
error, validation of undeclared variables and unknown inputs, required inputs, secrets never leaking, toolkit actions
and conditions, dates, loop ranges, `$sys` and `$global`). Each case gives a `flow`, `inputs`, and `expect` (`status`,
`outputs`, `errorCode`, `errorStepId`). The harness supplies an in-memory vault with `test/app/password = s3cr3t`.
Cases are additive: an existing case's expectations are never changed within `ooa.flow/v1`.

Run them with `gradlew :cli:run --args="conformance ../contracts/conformance/cases"` (Java) and the reference's
`tests/test_conformance.py` (Python).

## Related documents

- [README.md](README.md)
- [01-system-overview.md](01-system-overview.md)
- [02-components-and-modules.md](02-components-and-modules.md)
- [04-command-center-internals.md](04-command-center-internals.md) – how jobs reach the engine on runners
- [05-data-model.md](05-data-model.md)
- [06-security-architecture.md](06-security-architecture.md) – secret masking and the vault
- [07-toolkit-architecture.md](07-toolkit-architecture.md) – how actions are declared and invoked
- [08-ai-architecture.md](08-ai-architecture.md)
- [09-multi-tenant-saas-and-regions.md](09-multi-tenant-saas-and-regions.md)
- [10-extensibility-and-integration.md](10-extensibility-and-integration.md)
