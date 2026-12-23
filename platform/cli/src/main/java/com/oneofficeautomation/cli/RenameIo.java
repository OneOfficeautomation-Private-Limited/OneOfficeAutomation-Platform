package com.oneofficeautomation.cli;

import com.oneofficeautomation.runner.JsonCodec;
import com.oneofficeautomation.runner.Steps;
import com.oneofficeautomation.sdk.OoaException;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

/**
 * Renaming an agent's input or output updates its callers (Phase 2.11). A Run agent step names the agent it runs by id
 * and gives its inputs (args.inputs) and takes its outputs (args.output_map) by the agent's variable names; when one of
 * those is renamed, the keys in every caller in this workspace follow, after a preview the person ticks. Agents that are
 * only in One CommandCenter's repository are listed and never changed (P5).
 */
final class RenameIo {
    private static final String NAME = "[A-Za-z_][A-Za-z0-9_]{0,63}";
    private static final List<String> MAPS = List.of("inputs", "output_map");

    private RenameIo() {}

    /**
     * Body: path (the renamed agent, as saved), from, to; apply true with only (the caller paths to change) rewrites those
     * files. The answer always has callers (each Run agent step that maps the old name); with apply, changed and skipped.
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> run(Workspace ws, JsonCodec json, ControlRoomLink cr, Map<String, Object> b) throws IOException {
        String rel = String.valueOf(b.getOrDefault("path", "")), from = String.valueOf(b.getOrDefault("from", "")), to = String.valueOf(b.getOrDefault("to", ""));
        if (!rel.endsWith(Workspace.BOT_SUFFIX)) throw new OoaException("STUDIO.NOT_A_BOT", "Not an agent file: " + rel, "Open a .flow.json agent file.");
        if (!from.matches(NAME) || !to.matches(NAME) || from.equals(to))
            throw new OoaException("STUDIO.BAD_REQUEST", "Not a rename: " + from + " to " + to, "Give the old and the new variable name; they must differ.");
        Path self = ws.resolve(rel);
        if (!Files.isRegularFile(self)) throw new OoaException("STUDIO.NOT_FOUND", "Agent not found: " + rel, "Save the agent first.");
        String myId = String.valueOf(((Map<String, Object>) json.parse(Files.readString(self))).get("id"));
        boolean apply = Boolean.TRUE.equals(b.get("apply"));
        Set<String> only = new HashSet<>();
        if (b.get("only") instanceof List<?> l) for (Object o : l) only.add(String.valueOf(o));

        List<Map<String, Object>> callers = new ArrayList<>(), changed = new ArrayList<>(), skipped = new ArrayList<>();
        Set<String> local = new HashSet<>();
        try (Stream<Path> s = Files.walk(ws.root, 12)) {
            for (Path p : s.filter(f -> f.getFileName().toString().endsWith(Workspace.BOT_SUFFIX)).sorted().toList()) {
                String r = ws.rel(p);
                if (r.startsWith(".") || r.contains("/.")) continue;
                local.add(r);
                if (r.equals(rel)) continue;
                Map<String, Object> flow;
                try { flow = (Map<String, Object>) json.parse(Files.readString(p)); } catch (RuntimeException unreadable) { continue; }
                List<Map<String, Object>> found = new ArrayList<>();
                List<Map<String, Object>> steps = Steps.walkFlow(flow);
                for (int i = 0; i < steps.size(); i++) {
                    Map<String, Object> st = steps.get(i);
                    if (!"core/run_bot".equals(st.get("action")) || !(st.get("args") instanceof Map<?, ?> args) || !myId.equals(args.get("automation"))) continue;
                    List<Map<String, Object>> keys = new ArrayList<>();
                    for (String where : MAPS)
                        if (args.get(where) instanceof Map<?, ?> m && m.containsKey(from))
                            keys.add(Map.of("where", where, "from", from, "to", to, "clash", m.containsKey(to)));
                    if (!keys.isEmpty()) found.add(Map.of("step", String.valueOf(st.get("id")), "line", i + 1, "keys", keys));
                }
                if (found.isEmpty()) continue;
                boolean clone = cr.isClone(r);
                Map<String, Object> c = new LinkedHashMap<>();
                c.put("path", r);
                c.put("name", r.replaceAll("\\.flow\\.json$", ""));
                c.put("steps", found);
                if (clone) c.put("readOnly", "A read-only clone: check it out to change it");
                callers.add(c);
                if (!apply || !only.contains(r)) continue;
                if (clone) { skipped.add(Map.of("path", r, "why", "a read-only clone")); continue; }
                int n = 0, clashes = 0;
                for (Map<String, Object> st : steps) {
                    if (!"core/run_bot".equals(st.get("action")) || !(st.get("args") instanceof Map<?, ?> a) || !myId.equals(a.get("automation"))) continue;
                    Map<String, Object> args = (Map<String, Object>) a;
                    for (String where : MAPS) {
                        if (!(args.get(where) instanceof Map<?, ?> m) || !m.containsKey(from)) continue;
                        if (m.containsKey(to)) { clashes++; continue; }   // never overwrite a value already given for the new name
                        Map<String, Object> next = new LinkedHashMap<>();   // the same order, the key renamed in place
                        for (Map.Entry<?, ?> e : m.entrySet()) next.put(from.equals(e.getKey()) ? to : String.valueOf(e.getKey()), e.getValue());
                        args.put(where, next);
                        n++;
                    }
                }
                if (n > 0) {
                    Path tmp = p.resolveSibling("." + p.getFileName() + ".tmp");
                    Files.writeString(tmp, json.write(flow, true));
                    Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING);
                    Map<String, Object> ch = new LinkedHashMap<>();
                    ch.put("path", r);
                    ch.put("keys", n);
                    changed.add(ch);
                }
                if (clashes > 0) skipped.add(Map.of("path", r, "why", clashes + " step(s) already give a value for " + to));
            }
        }
        for (String o : only) if (callers.stream().noneMatch(c -> o.equals(c.get("path")))) skipped.add(Map.of("path", o, "why", "it does not map " + from));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("callers", callers);
        int[] hidden = {0};
        out.put("repositoryOnly", repositoryOnly(cr, rel, local, hidden));
        out.put("hiddenCallers", hidden[0]);
        if (apply) { out.put("changed", changed); out.put("skipped", skipped); }
        return out;
    }

    /** Agents in One CommandCenter's repository that run this one and have no copy in this workspace (only listed); hidden[0]: how many more, in folders the person may not see. */
    private static List<Map<String, Object>> repositoryOnly(ControlRoomLink cr, String rel, Set<String> local, int[] hidden) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (!cr.connected()) return out;
        Map<String, Object> mapping = cr.mapping();
        String repoPath = String.valueOf(mapping.getOrDefault(rel, rel));
        Set<String> here = new HashSet<>(local);
        for (Map.Entry<String, Object> e : mapping.entrySet()) if (local.contains(e.getKey())) here.add(String.valueOf(e.getValue()));
        try {
            ControlRoomLink.Callers callers = cr.calledBy(repoPath);
            hidden[0] = callers.hidden();
            for (String p : callers.paths())
                if (!here.contains(p)) out.add(Map.of("path", p, "folder", p.contains("/") ? p.substring(0, p.lastIndexOf('/')) : ""));
        } catch (OoaException notInRepository) { /* not checked in yet, or not visible to this person: nothing to list */ }
        return out;
    }
}
