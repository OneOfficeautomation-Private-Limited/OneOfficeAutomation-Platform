package com.oneofficeautomation.modules.coe;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

import static com.oneofficeautomation.modules.coe.IdeaConfig.*;

/**
 * Start building (C10): turns an approved idea into work. It checks in a first version of a new agent in the repository
 * (in the folder Settings names, default Ideas; the folder is made by the check-in), named after the idea, with the
 * idea's description and its inputs as the agent's input variables and no steps yet, through ModuleContext's
 * storeAgentVersion, so every check-in rule applies (the person needs Check in agents and edit rights on the folder).
 * The idea is then linked to the agent. Switch: Settings > Features > Start building.
 */
public final class IdeaBuilder {
    private final ModuleContext ctx;
    private final IdeaConfig config;

    public IdeaBuilder(ModuleContext ctx, IdeaConfig config) {
        this.ctx = ctx;
        this.config = config;
        config.part("build", new LinkedHashMap<>(Map.of("folder", "Ideas")), IdeaBuilder::check);
    }

    static Object check(Object raw) {
        Map<String, Object> in = mapOf(raw, "the build settings");
        String folder = str(in.get("folder"), "the folder", 200, false).replace('\\', '/').replaceAll("^/+|/+$", "");
        if (folder.isEmpty()) folder = "Ideas";
        if (folder.contains("..") || !folder.matches("[/" + com.oneofficeautomation.controlroom.repository.RepoNames.NAME_CHARS + "]+")) throw bad("The folder is letters, digits, spaces and . _ ( ) -, with / between folders");
        return new LinkedHashMap<>(Map.of("folder", folder));
    }

    /** A name the repository accepts: letters, digits, spaces and . _ ( ) -. */
    static String fileName(String title) {
        String n = com.oneofficeautomation.controlroom.repository.RepoNames.composed(title).replaceAll("[^" + com.oneofficeautomation.controlroom.repository.RepoNames.NAME_CHARS + "]+", " ").replaceAll("\\s+", " ").trim().replaceAll("^[.]+", "");
        if (n.isEmpty()) n = "Idea";
        return n.length() > 80 ? n.substring(0, 80).trim() : n;
    }

    /** Input names from the idea's list (comma-separated), as variable names. */
    static List<String> inputs(String list) {
        List<String> out = new ArrayList<>();
        if (list == null) return out;
        for (String raw : list.split("[,\\n]")) {
            String v = raw.trim().replaceAll("[^A-Za-z0-9_]+", "_").replaceAll("^_+|_+$", "");
            if (v.isEmpty()) continue;
            if (Character.isDigit(v.charAt(0))) v = "in_" + v;
            if (!out.contains(v) && out.size() < 30) out.add(v.length() > 60 ? v.substring(0, 60) : v);
        }
        return out;
    }

    /** Makes the agent and returns its path. */
    public String build(User by, Map<String, Object> idea, String ip) {
        if (idea.get("bot_path") != null && !String.valueOf(idea.get("bot_path")).isBlank())
            throw new OoaException("CR.CONFLICT", "This idea already has its agent: " + idea.get("bot_path"), "Open the agent, or remove the link first.");
        String folder = String.valueOf(config.map("build").get("folder"));
        String base = folder + "/" + fileName(String.valueOf(idea.get("title")));
        String path = base + ".flow.json";
        for (int i = 2; ctx.db().one("SELECT path FROM bots WHERE path = ?", path) != null; i++) {
            if (i > 50) throw new OoaException("CR.CONFLICT", "There are already many agents named " + base, "Rename the idea first.");
            path = base + " (" + i + ").flow.json";
        }
        List<Map<String, Object>> vars = new ArrayList<>();
        for (String v : inputs((String) idea.get("inputs"))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", v); m.put("type", "String"); m.put("direction", "input");
            vars.add(m);
        }
        Map<String, Object> flow = new LinkedHashMap<>();
        flow.put("kind", "TaskBot");
        flow.put("id", "idea_" + String.valueOf(idea.get("id")).replaceAll("[^A-Za-z0-9_]", "_"));
        flow.put("name", fileName(String.valueOf(idea.get("title"))));
        String d = idea.get("description") == null ? "" : String.valueOf(idea.get("description"));
        String about = "From the automation idea " + idea.get("title") + (d.isBlank() ? "." : ": " + d);
        flow.put("description", about.length() > 2000 ? about.substring(0, 2000) : about);
        flow.put("variables", vars);
        flow.put("steps", new ArrayList<>());
        ctx.storeAgentVersion(by, path, flow, "Started from the automation idea " + idea.get("title"), false, ip);
        return path;
    }
}
