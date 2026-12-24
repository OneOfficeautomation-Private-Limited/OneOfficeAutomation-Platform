/**
 * RU-080: the agent repository's name rule, told before check-in. One CommandCenter keeps agents at paths of letters and
 * digits of any language, spaces and . _ ( ) -, at most 8 folders deep (the same rule as its check-in, RepoNames.java); Studio's
 * workspace takes more (an apostrophe), so the check-in dialog names what the repository will refuse.
 */
const NAMES: Record<string, string> = {
  "'": "apostrophe", "’": "curly apostrophe", "‘": "curly apostrophe", '"': "quotation mark", "“": "quotation mark", "”": "quotation mark",
  "&": "ampersand", ",": "comma", ":": "colon", ";": "semicolon", "\\": "backslash", "#": "hash", "%": "percent sign", "+": "plus sign",
  "–": "long dash", "—": "long dash",
};
const ALLOWED = /^[\p{L}\p{M}\p{N} _.()-]$/u;   // letters and digits of any language

/** A character as a person reads it: itself and, for the easily missed ones, its name. */
export const describeCharacter = (c: string) => NAMES[c] ? c + " (" + NAMES[c] + ")" : "'" + c + "'";

/** Why the repository would refuse this path, in a sentence; null when it takes it. */
export function repoPathProblem(path: string): string | null {
  if (!/\.(flow|process|form)\.json$/.test(path)) return null;   // only agents, workflows and forms check in
  if (path.includes("..")) return "the repository does not take two dots in a row (..)";
  const parts = path.split("/");
  if (parts.length > 9) return "folders go at most 8 deep in the repository";
  const bad = [...new Set([...path].filter((c) => c !== "/" && !ALLOWED.test(c)))];
  return bad.length ? "the repository does not take " + bad.map(describeCharacter).join(", ") + " in names" : null;
}
