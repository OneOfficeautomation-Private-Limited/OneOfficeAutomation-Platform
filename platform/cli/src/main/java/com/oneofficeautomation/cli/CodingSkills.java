package com.oneofficeautomation.cli;

import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * {@code ooa coding-skills install} (Phase 4.2): guidance for AI coding agents that build agents in a folder of agent
 * files. Named "coding skills" so it is not confused with the product's Prompt skills (Q5). It writes:
 * <ul>
 * <li>for Claude Code ({@code --for claude}), one folder per skill under {@code .claude/skills/}, each with a SKILL.md:
 * building an agent, checking it, running it, and checking it in;</li>
 * <li>for Codex and other tools that read AGENTS.md ({@code --for codex}), the same text in a marked block of
 * {@code AGENTS.md}, created when missing; the owner's own text around the block is kept (Q6);</li>
 * <li>always {@code .ooa/flow.v1.json}, the flow schema of this installation, for checks without a network.</li>
 * </ul>
 * Each run replaces only what it wrote and says what changed; a second run changes nothing. The texts hold no secrets.
 */
final class CodingSkills {
    private CodingSkills() { }

    static final String MARK = "<!-- ooa-coding-skills:begin";
    static final String BEGIN = MARK + " (written by ooa coding-skills install; the next install replaces the text up to the end mark) -->";
    static final String END = "<!-- ooa-coding-skills:end -->";
    static final List<String> TARGETS = List.of("claude", "codex");

    /** One skill: its folder name, the one line a coding agent reads to decide when to use it, and its text. */
    record Skill(String name, String description, String body) { }

    static void add(OoaCli c) {
        c.group("coding-skills", "Guidance for AI coding agents that build agents in a folder of agent files.");
        c.command("coding-skills install", "Write the coding skills into a workspace: .claude/skills/ for Claude Code, a marked block of AGENTS.md for other tools, and the flow schema.",
                a -> installOrSay(a.o()))
            .opt("--dir", "WORKSPACE", "The folder of agent files (default: this folder).")
            .opt("--for", "LIST", "claude, codex, or both separated by a comma (default: both).")
            .flag("--json", "Print what changed as JSON.");
    }

    /** Wrong use (no such folder, an unknown --for, a broken AGENTS.md mark) exits with 1, as the other script commands do. */
    static int installOrSay(Map<String, String> o) throws IOException {
        try {
            return install(o);
        } catch (OoaException e) {
            if (!"CLI.BAD_INPUT".equals(e.code())) throw e;
            if (o.containsKey("json")) {
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("code", e.code()); err.put("message", e.getMessage());
                if (e.suggestedFix() != null) err.put("suggestedFix", e.suggestedFix());
                System.out.println(JsonLite.write(Map.of("ok", false, "error", err)));
            } else System.err.println("error: " + e);
            return 1;
        }
    }

    static int install(Map<String, String> o) throws IOException {
        Path dir = Path.of(o.getOrDefault("dir", ".")).toAbsolutePath().normalize();
        if (!Files.isDirectory(dir)) throw new OoaException("CLI.BAD_INPUT", "No folder " + dir, "Give --dir an existing folder: the workspace with the agent files.");
        Set<String> targets = new LinkedHashSet<>();
        for (String t : o.getOrDefault("for", String.join(",", TARGETS)).split(",")) {
            String x = t.trim().toLowerCase(Locale.ROOT);
            if (x.isEmpty()) continue;
            if (!TARGETS.contains(x)) throw new OoaException("CLI.BAD_INPUT", "--for is claude, codex or both, not " + t.trim(), "Give --for claude, --for codex or --for claude,codex.");
            targets.add(x);
        }
        if (targets.isEmpty()) targets.addAll(TARGETS);
        Map<String, String> changes = run(dir, targets);
        if (o.containsKey("json")) {
            List<Object> files = new ArrayList<>();
            changes.forEach((f, what) -> files.add(Map.of("file", f, "change", what)));
            System.out.println(JsonLite.write(Map.of("ok", true, "dir", dir.toString(), "files", files)));
        } else {
            changes.forEach((f, what) -> System.out.printf("  %-10s %s%n", what, f));
            long changed = changes.values().stream().filter(w -> !w.equals("unchanged")).count();
            System.out.println(changed == 0 ? "Coding skills in " + dir + " are up to date; nothing changed." : "Coding skills written to " + dir + ": " + changed + " file(s) changed.");
        }
        return 0;
    }

    /** Writes what the targets need; returns each file (relative, with /) and what happened: created, updated, unchanged or skipped. */
    static Map<String, String> run(Path dir, Set<String> targets) throws IOException {
        Map<String, String> out = new LinkedHashMap<>();
        if (targets.contains("claude"))
            for (Skill s : SKILLS) out.put(".claude/skills/" + s.name() + "/SKILL.md", write(dir.resolve(".claude/skills/" + s.name() + "/SKILL.md"), skillFile(s)));
        String schema = schema();
        out.put(".ooa/flow.v1.json", schema == null ? "skipped" : write(dir.resolve(".ooa/flow.v1.json"), schema));
        if (targets.contains("codex")) out.put("AGENTS.md", agentsMd(dir.resolve("AGENTS.md")));
        return out;
    }

    /** A Claude Code skill file: its name and description as front matter, then the text. */
    static String skillFile(Skill s) {
        return "---\nname: " + s.name() + "\ndescription: \"" + s.description() + "\"\n---\n\n" + s.body();
    }

    /** The block for AGENTS.md: every skill's text under its own heading. */
    static String block() {
        StringBuilder b = new StringBuilder(BEGIN).append("\n\n## Building agents with ONEOFFICEAUTOMATION\n\n")
            .append("These notes say how agents are built, checked, run and checked in here. Each part starts with when to use it.\n");
        for (Skill s : SKILLS) {
            b.append("\n### ").append(s.name()).append("\n\n").append("When to use: ").append(s.description()).append("\n\n");
            // the skill's own headings go one level down inside the block
            b.append(s.body().replaceAll("(?m)^# [^\n]*\n\n", "").replaceAll("(?m)^## ", "#### ").strip()).append("\n");
        }
        return b.append("\n").append(END).toString();
    }

    /** Puts the block into AGENTS.md: replaced where it is, else added at the end, else a new file; other text is kept. */
    static String agentsMd(Path file) throws IOException {
        String block = block();
        if (!Files.exists(file)) { write(file, block + "\n"); return "created"; }
        String raw = Files.readString(file, StandardCharsets.UTF_8);
        boolean crlf = raw.contains("\r\n");
        String text = raw.replace("\r\n", "\n");
        int a = text.indexOf(MARK), b = text.indexOf(END);
        String next;
        if (a >= 0 && b > a) next = text.substring(0, a) + block + text.substring(b + END.length());
        else if (a >= 0 || b >= 0) throw new OoaException("CLI.BAD_INPUT", "AGENTS.md has only one of the coding-skills marks", "Remove the left-over mark line from " + file + " (or put both back), then install again.");
        else next = text + (text.isEmpty() || text.endsWith("\n\n") ? "" : text.endsWith("\n") ? "\n" : "\n\n") + block + "\n";
        if (crlf) next = next.replace("\n", "\r\n");
        if (next.equals(raw)) return "unchanged";
        Files.writeString(file, next, StandardCharsets.UTF_8);
        return "updated";
    }

    /** Writes a file when its text differs; says what happened. */
    static String write(Path file, String text) throws IOException {
        if (Files.exists(file) && Files.readString(file, StandardCharsets.UTF_8).equals(text)) return "unchanged";
        boolean existed = Files.exists(file);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
        return existed ? "updated" : "created";
    }

    /** The flow schema this installation checks agents with, or null when it is not on the class path. */
    static String schema() throws IOException {
        try (InputStream in = CodingSkills.class.getResourceAsStream("/flow.v1.json")) {
            return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    // ------------------------------------------------------------------ the skills

    static final List<Skill> SKILLS = List.of(
        new Skill("ooa-build-agent",
            "Create or change an ONEOFFICEAUTOMATION agent file (*.flow.json): the file format, where agents live, the command catalogue, step ids and credentials.",
            """
            # Build or change an agent

            ## Where agents live

            - An agent is one file whose name ends in `.flow.json`, in any folder of this workspace. Folders are only for order;
              in the agent repository the same folder path is kept (for example `Finance/Invoice intake.flow.json`).
            - Other items: forms `*.form.json`, workflows `*.process.json`, document types `*.doc.json`, object repositories
              `*.objects.json`, and scripts (`.py`, `.ps1`, `.vbs`, `.js`).
            - Folders and files starting with a dot (`.ooa`, `.trash`) belong to the tools. Do not change them.

            ## The file format

            The schema is `.ooa/flow.v1.json` in this workspace (written by `ooa coding-skills install`). In brief:

            ```json
            {
              "kind": "TaskBot",
              "id": "invoice_intake",
              "name": "Invoice intake",
              "description": "Reads the invoice workbook and counts the rows.",
              "variables": [
                { "name": "workbook", "type": "File", "direction": "input", "required": true },
                { "name": "count", "type": "Number", "direction": "output" }
              ],
              "steps": [
                { "id": "check", "action": "core/if",
                  "args": { "condition": { "op": "endsWith", "left": "$workbook$", "right": ".xlsx" } },
                  "children": [ { "id": "log", "action": "core/log", "args": { "message": "Reading ${workbook}" } } ],
                  "else": [ { "id": "none", "action": "core/set", "args": { "variable": "count", "value": 0 } } ] }
              ]
            }
            ```

            - Required: `kind` (`TaskBot`, `ApiTask`, `Process`, `Form` or `Agent`), `id` (letters, digits, `_ . -`; unique in
              the repository) and `name`. Write a `description`: people and other agents read it.
            - A variable has `name`, `type` (`String`, `Number`, `Boolean`, `DateTime`, `List`, `Dictionary`, `Table`, `File`,
              `Credential`, `Any`, ...) and `direction` (`input`, `output`, `in_out` or `local`).
            - A step has an `id` and an `action` written `toolkit/command`, such as `ooa.excel/get_cell` or `core/if`. `args`
              are its inputs; `out` maps its outputs to variables. Container steps (`core/if`, `core/loop`, `core/try`, ...)
              hold their steps in `children`, with `else`, `catch` and `finally` where they apply.
            - Values: `$name$` (or `$name`) is a variable's value; inside other text write `${name}`; `{"expr": "..."}` is a
              calculation. Anything else is a plain value.
            - Keep the `ui` block as it is; it is only how the editor shows the agent.

            ## The command catalogue

            Run `ooa catalog` (or `ooa catalog --out actions.jsonl` to keep a copy to search). It prints every command with
            its inputs and outputs, one JSON object per line. Use only commands it lists, with the argument names it gives.

            ## Step ids

            - Keep the id of every step you change or move: breakpoints, logs, run history and version comparison use it.
            - Give each new step a new id that no other step in the file has. Never renumber existing steps.

            ## Credentials

            - Never put a password, token, key or other secret in a step, a default value or any file.
            - Use a variable of type `Credential` and a vault reference, `{"$credential": "folder/credential/attribute"}`. The
              vault gives the secret only while the step runs, and every log masks it.

            ## After each change

            Check the agent (skill `ooa-check-agent`) and fix what it reports before you say the work is done.
            """),
        new Skill("ooa-check-agent",
            "Check ONEOFFICEAUTOMATION agent files with ooa validate and the repository's code-analysis rules, read the problems and fix them.",
            """
            # Check an agent

            ## 1. Validate the file

            ```
            ooa validate --json "Finance/Invoice intake.flow.json"
            ```

            It prints one JSON object: `ok`, and for each file `file`, `ok` and `problems`. Each problem has `message`, and
            where it applies `stepId` (the step), `path` (the place in the file) and `suggestedFix`. The exit code is 1 when
            any file has problems. Fix each problem in the file, then run it again until `ok` is `true`.

            ## 2. Run the code-analysis rules

            With One CommandCenter's address in `OOA_URL` and an API key in `OOA_API_KEY` (set by the person or the pipeline;
            never write the key into a file or a command):

            ```
            ooa repo analyze "Finance/Invoice intake.flow.json" --path "Finance/Invoice intake.flow.json" --json
            ```

            `--path` is where the agent is (or will be) in the repository, so that folder's rules apply. The answer lists
            `violations`, each with `rule`, `severity` (`error` or `warning`), `step` and `message`, and the counts `errors`
            and `warnings`. The exit code is 1 when there are errors: fix them before check-in, because check-in may refuse
            them. Look at the warnings and fix those that make sense.

            ## Rules

            - Fix the cause. Do not remove or switch off steps only to make a check pass; ask the person when a rule seems wrong.
            - Without `OOA_URL` and `OOA_API_KEY`, do step 1 only and say that the code analysis was not run.
            """),
        new Skill("ooa-run-agent",
            "Run an ONEOFFICEAUTOMATION agent on this computer with ooa run, giving inputs and credentials from the environment.",
            """
            # Run an agent

            ```
            ooa run -i workbook="C:/data/invoices.xlsx" -i limit=10 "Finance/Invoice intake.flow.json"
            ```

            - Give each input with `-i NAME=VALUE`; the value is read as JSON when it is JSON, else as text.
            - It prints the result as JSON: the status, the outputs and, when it failed, the error with its code, message,
              suggested fix and the step. The exit code is 0 when the run succeeded and 2 when it failed.
            - A `Credential` input takes a vault reference: `-i password={"$credential": "folder/credential/attribute"}`. On
              this computer the secret comes from the environment variable `OOA_SECRET_` followed by the reference in capitals
              with `/`, `-` and `.` as `_` (here `OOA_SECRET_FOLDER_CREDENTIAL_ATTRIBUTE`). The person sets it; never print it.

            ## Rules

            - Agents act on real systems: they can send email, change records or move files. Run an agent only when the person
              asked for it, or when it only reads test data; otherwise ask first.
            - When a run fails, read the error's code and suggested fix, fix the agent, check it again and run it again.
            """),
        new Skill("ooa-check-in",
            "Check an ONEOFFICEAUTOMATION agent into One CommandCenter's agent repository with ooa repo checkin, using an API key from the environment.",
            """
            # Check an agent in

            Check-in publishes the agent to the agent repository as a new version. Do it only when the person asked for it.

            1. Check the agent first (skill `ooa-check-agent`): `ooa validate` and `ooa repo analyze` must show no errors.
            2. Make sure `OOA_URL` (One CommandCenter's address) and `OOA_API_KEY` are set. The key is a Repository-only API
               key from My account > Your API keys, kept in a secret store. Never write it into a file, a command line or
               the conversation.
            3. Check it in:

               ```
               ooa repo checkin "Finance/Invoice intake.flow.json" --path "Finance/Invoice intake.flow.json" --comment "Reads the new invoice layout" --json
               ```

               `--path` is the agent's place in the repository. `--comment` says in one sentence what changed. When nobody has
               the agent checked out, the command checks it out and in again in one go.

            ## Reading the answer

            - Exit code 0: the answer has the new `version` and whether it is `live`. A new agent's first version is live.
            - Exit code 1: problems found (`CR.INVALID_BOT` or `CR.POLICY_VIOLATION`); the answer lists them. Fix and try again.
            - Exit code 2: refused or failed. `CR.LOCKED`: someone else has the agent checked out; stop and tell the person.
              `CR.FORBIDDEN`: the key or the person's role may not do this; tell the person.

            ## Rules

            - Do not add `--live`, and do not run `ooa repo promote`, unless the person asked for the new version to go live.
            - Use `ooa repo get PATH --out FILE` to read the repository's version without checking it out.
            """));
}
