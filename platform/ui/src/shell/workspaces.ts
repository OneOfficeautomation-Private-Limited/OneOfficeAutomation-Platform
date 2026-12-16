/**
 * Workspace switching on the cloud (G4, 16 Dec 2026). Each workspace is its own address (<name>.<cloud domain>), so a
 * workspace cannot see the others. The browser remembers the workspaces it has opened on the same cloud domain, in a
 * cookie of that domain that holds only their names (never who signed in), and the account menu offers them and a
 * field to open another by name. The person signs in to each workspace on its own.
 */
const COOKIE = "ooa_workspaces";
const NAME = /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/;
const MAX = 12;

/** This address split into the workspace and the cloud domain: "acme.dev.cloud.example.com" -> acme, dev.cloud.example.com. */
export function workspaceOf(host: string): { name: string; domain: string } | null {
  const parts = host.toLowerCase().split(".");
  if (parts.length < 3 || !NAME.test(parts[0])) return null;
  return { name: parts[0], domain: parts.slice(1).join(".") };
}

/** The workspace names this browser remembers on the cloud domain, the most recent first. */
export function rememberedWorkspaces(cookie: string = document.cookie): string[] {
  const raw = cookie.split(/;\s*/).find((c) => c.startsWith(COOKIE + "="))?.slice(COOKIE.length + 1) ?? "";
  let text = "";
  try { text = decodeURIComponent(raw); } catch { return []; }
  return [...new Set(text.split(",").map((n) => n.trim()).filter((n) => NAME.test(n)))].slice(0, MAX);
}

/** Remembers this workspace first in the list (only names; for a year). */
export function rememberWorkspace(host: string = location.hostname, secure = location.protocol === "https:") {
  const here = workspaceOf(host);
  if (!here) return;
  const list = [here.name, ...rememberedWorkspaces().filter((n) => n !== here.name)].slice(0, MAX);
  document.cookie = COOKIE + "=" + encodeURIComponent(list.join(",")) + "; Domain=." + here.domain + "; Path=/; Max-Age=31536000; SameSite=Lax" + (secure ? "; Secure" : "");
}

/** Whether a typed name can be a workspace. */
export const validWorkspace = (name: string) => NAME.test(name.trim().toLowerCase());

/** A workspace's address on the same cloud domain. */
export function workspaceAddress(name: string, host: string = location.hostname, protocol: string = location.protocol): string | null {
  const here = workspaceOf(host);
  const n = name.trim().toLowerCase();
  return here && NAME.test(n) ? protocol + "//" + n + "." + here.domain + "/" : null;
}
