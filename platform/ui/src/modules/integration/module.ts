import type { UiModuleInfo } from "../registry";

/** integration: what it adds to the menu (modules/registry.ts finds this file; its pages are in pages.tsx). */
export const info: UiModuleInfo = {
  id: "integration",
  menu: [
    { section: "run", after: "triggers", page: {"id": "apitasks", "label": "Agent APIs", "perm": "apitasks.manage"} },
    // 4.9b: outside MCP servers and A2A agents, beside the other connections; seeing an entry needs View on its folder
    { section: "manage", after: "aliases", page: {"id": "outside-tools", "label": "Outside tools", "perm": "repo.view"} }
  ],
};
