# ADR-001 Editions: one product, switched by licence

Status: accepted on 1 Dec 2026 when phase 1 was merged (not built yet); proposed in phase 0, 29 Nov 2026. Requirements: PKG-1, PKG-3, PKG-4.

## Context

The product owner decided that Document and Data Intelligence is built inside One CommandCenter and also sold on its
own. Today every edition ships every module, and the decision of 7 Nov 2026 in
[13-modules.md](../../architecture/13-modules.md) ("Turn modules on and off by licence: not now") kept it that way.
That decision said the contract would allow it later; the product decision of 29 Nov 2026 makes "later" now.

What exists:

- Licence files carry `edition` (Community, Standard, Enterprise), `seats` by type and `features`
  (`workflows`, `ai_agents`, `event_subscriptions`, `git_sync`, `insights_business`, `sso`). A licence without a
  features list has all of them (`License.FEATURES`, `Licensing.has`).
- The kernel holds sign-in, users, roles, vault, audit, settings, licensing, tenants, schedules, triggers, the Task
  inbox and run dispatch. Feature modules reach it only through the module contract, and tests enforce that
  (`ArchitectureTest`).
- The document-automation module depends only on the kernel. DocFlow is a separate service started by the server
  (`DocFlowLauncher`) or run on its own address.

## Decision

1. **Products in the licence.** A licence gains `products`: any of `documents`, `web` and `rpa`. A licence without
   `products` has all three, so every existing licence keeps working unchanged. `features` stay as they are and
   apply inside the licensed products.
2. **The kernel decides what starts.** At start-up the kernel reads `products` and gives each module its answer
   through the contract (`ModuleContext.licensed(product)`). A module whose product is not licensed does not
   register its menus, routes, triggers or background work:
   - `rpa`: Studio, runner management, agents, workflows, the server-side runner, and the Build > Agents menus;
   - `documents`: the document-automation module, DocFlow start-up, document triggers and MCP document tools;
   - `web` (phase 4): web robots and monitors. They need a runner to drive the browser, so a `documents` + `web`
     licence starts a headless runner for robots only, not for agents.
   Shared kernel parts (sign-in, roles, vault, audit, Task inbox, schedules and triggers, Model connections, the AI
   gateway of ADR-002) always run.
3. **One build, one upgrade path.** All editions are the same build. A Documents customer who buys RPA installs a new
   licence file; nothing is reinstalled or moved, and the database is the same.
4. **A lighter installer.** The Windows installer, the containers and the Helm chart gain a "Documents only" choice
   that leaves out the runner service and Studio files and always includes DocFlow. It only saves disk space; the
   licence still decides what runs.
5. **Usage.** Documents usage is counted in the usage ledger by pages processed (the pricing unit itself is still
   the product owner's open decision). A seat type `reviewer` is proposed for people who only review documents; it
   waits for the pricing decision.

## Consequences

- Kernel: `License.products`, `Licensing.hasProduct`, `ModuleContext.licensed`; the console hides menus of products
  not licensed; the licence tools (`ooa license issue`) accept `--products`. Tests: a Documents-only licence starts
  no runner work and shows no RPA menus; a licence without `products` behaves exactly as today.
- Documentation: functional/13-licensing-and-editions.md and architecture/13-modules.md change the "not now" row.
- No database change for existing installations.
- Risk: a kernel part that silently assumes RPA (for example a dashboard that counts runners) shows empty values in a
  Documents-only installation. Phase 1 walks every console page with a Documents-only licence.

## Alternatives considered

- **Two products with their own users, vault and audit** (DocFlow with its own UI): two of everything to build and
  keep in step; rejected on 29 Nov 2026.
- **Separate builds per edition** (modules left off the class path): smaller downloads, but an upgrade becomes a
  reinstall and every edition needs its own CI run. The installer choice in point 4 gives most of the size benefit.
