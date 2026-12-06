package com.oneofficeautomation.cli;

import com.oneofficeautomation.sdk.JsonLite;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;

/**
 * AGENTS.md for coding agents (Phase 1.8): AI coding assistants (Claude Code, Copilot, Codex, Cursor) read AGENTS.md at
 * the top of a folder to learn how the work there is done. Studio writes one into a workspace that has none, with a short
 * CLAUDE.md that points to it. A file that is there already (the person's own) is never overwritten, and nothing is ever
 * removed. A customer's workspace holds no copy of the repository, so the flow schema is described here in brief.
 *
 * Off with {@code ooa studio --no-agents-md}, or by One CommandCenter's setting studio_agents_md (0). Studio reads that
 * setting when it signs in (GET auth/me) and remembers the last answer in .ooa/agents-md.json for its next start.
 */
final class AgentsMd {
    static final String AGENTS = "AGENTS.md", CLAUDE = "CLAUDE.md";
    private static final String STATE = "agents-md.json";

    private AgentsMd() {}

    /** Writes AGENTS.md and CLAUDE.md where they are missing; returns the files written (none when both exist). */
    static java.util.List<String> write(Path root) throws IOException {
        java.util.List<String> made = new java.util.ArrayList<>();
        if (create(root.resolve(AGENTS), agentsText())) made.add(AGENTS);
        if (create(root.resolve(CLAUDE), claudeText())) made.add(CLAUDE);
        return made;
    }

    /** One CommandCenter's answer at the last sign-in: false when it switched AGENTS.md off; true when on or not known. */
    static boolean lastKnownOn(Path root) {
        try {
            Path f = root.resolve(".ooa").resolve(STATE);
            if (!Files.exists(f)) return true;
            return !(JsonLite.parse(Files.readString(f, StandardCharsets.UTF_8)) instanceof Map<?, ?> m && Boolean.FALSE.equals(m.get("studio_agents_md")));
        } catch (Exception e) { return true; }
    }

    /** Keeps One CommandCenter's answer for the next start (Studio on its own starts before it signs in). */
    static void remember(Path root, boolean on) throws IOException {
        Path dir = Files.createDirectories(root.resolve(".ooa"));
        Files.writeString(dir.resolve(STATE), JsonLite.write(Map.of("studio_agents_md", on)), StandardCharsets.UTF_8);
    }

    private static boolean create(Path file, String text) throws IOException {
        if (Files.exists(file)) return false;
        try { Files.writeString(file, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW); return true; }
        catch (FileAlreadyExistsException e) { return false; }   // made by someone else meanwhile: theirs stays
    }

    static String claudeText() {
        return """
                # CLAUDE.md

                This is an ONEOFFICEAUTOMATION workspace. Read AGENTS.md in this folder first: it says how agents are
                built, checked and run here, and the rules to follow.
                """;
    }

    static String agentsText() {
        return """
                # AGENTS.md

                This folder is an ONEOFFICEAUTOMATION workspace, opened in OneAgentStudio. These notes are for AI coding
                assistants. OneAgentStudio wrote this file because there was none; it never changes it again, so edit it
                as you like.

                ## Where agents live

                - An agent is one file whose name ends in `.flow.json`, in any folder. The folder is only for order.
                - Other items: forms `*.form.json`, workflows `*.process.json`, document types `*.doc.json`, object
                  repositories `*.objects.json`, Prompt Skills `ai-skills/*.json`, and scripts (`.py`, `.ps1`, `.vbs`, `.js`).
                - Folders and files starting with a dot (`.ooa`, `.trash`) belong to Studio. Do not change them.
                - A folder's `README.md` shows above its list in Studio: use it to say what the folder's agents are for.

                ## The flow file (schema `flow.v1.json`)

                The schema is `contracts/flow-schema/flow.v1.json` in the platform's repository
                (`https://schemas.oneofficeautomation.com/flow/v1.json`). In brief:

                ```json
                {
                  "kind": "TaskBot",
                  "id": "invoice_intake",
                  "name": "Invoice intake",
                  "description": "What it does; agents and assistants read this.",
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

                - Required: `kind` (`TaskBot`, `ApiTask`, `Process`, `Form` or `Agent`), `id` (letters, digits, `_ . -`;
                  unique) and `name`. Also used: `description`, `variables`, `steps`, `subflows`, `onError`, `requires`.
                - A variable has `name`, `type` (`String`, `Number`, `Boolean`, `DateTime`, `List`, `Dictionary`, `Table`,
                  `File`, `Credential`, `Any`, …) and `direction` (`input`, `output`, `in_out` or `local`).
                - A step has a unique `id` and an `action` written `toolkit/command`, such as `ooa.excel/get_cell` or `core/if`.
                  `args` are its inputs; `out` maps its outputs to variables. Container steps (`core/if`, `core/loop`,
                  `core/try`, …) hold their steps in `children`, with `else`, `catch` and `finally` where they apply.
                - Values: `$name$` (or `$name`) is a variable's value; inside other text write `${name}`, as in
                  `"Invoice ${number} is due"`; `{"expr": "..."}` is a calculation. Anything else is a plain value.
                - Keep `ui` (Studio's layout) as it is; it does not change what the agent does.

                ## Find the commands

                ```
                ooa catalog
                ```

                prints every toolkit command with its inputs and outputs (JSON Lines). Use only commands it lists, with the
                argument names it gives.

                ## Check and run

                ```
                ooa validate "My Agents/Invoice intake.flow.json"
                ooa run -i workbook="C:/data/invoices.xlsx" -i limit=10 "My Agents/Invoice intake.flow.json"
                ```

                - `ooa validate` checks files against the schema and the toolkits' commands. Run it after every change and
                  fix what it reports.
                - `ooa run` runs an agent on this computer and prints the result. Give each input with `-i NAME=VALUE`
                  (JSON, or else text).
                - On Windows the program is `bin\\ooa.bat` in the installation folder.
                - For fuller guidance (skills for Claude Code, a marked block here for other tools, the schema offline), run
                  `ooa coding-skills install` in this folder.

                ## Rules

                - Never put a password, token, key or other secret in a step, a default value or any file here. Use a
                  variable of type `Credential` and a vault reference (`folder/credential/attribute`): the Vault gives the
                  secret only while the step runs, and every log masks it.
                - Keep step ids stable when you change a step: breakpoints, logs and run history use them.
                - Change agents in this workspace only. One CommandCenter gets them by Check in from Studio, where a person
                  reviews them.
                """;
    }
}
