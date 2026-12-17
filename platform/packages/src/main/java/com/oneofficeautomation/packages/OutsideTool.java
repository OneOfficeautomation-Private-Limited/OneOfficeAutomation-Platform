package com.oneofficeautomation.packages;

import com.oneofficeautomation.runner.CredentialVault;
import com.oneofficeautomation.sdk.*;

import java.util.*;
import java.util.function.Function;

/**
 * An entry of One CommandCenter's registry of outside tools (Manage > Outside tools, Phase 4.9a), as a running agent
 * gets it: One CommandCenter hands it over only when the agent's folder is the entry's folder or below it and the entry
 * is switched on. Its token comes as a vault reference and is read here through the run's vault, so the run's user
 * must use the token's vault folder, as for any credential. Used by the A2A toolkit and the AI agent step.
 */
record OutsideTool(String name, String kind, String url, SecureString token, List<String> tools, List<String> approvalTools, String description) {

    /** Asks One CommandCenter for the entry named; outside One CommandCenter there is no registry. */
    @SuppressWarnings("unchecked")
    static OutsideTool resolve(ActionContext ctx, String name) {
        if (name == null || name.isBlank()) throw new ActionException("OUTSIDE.NO_NAME", "Give the outside tool's name", "Use a name from Manage > Outside tools.");
        Function<Map<String, Object>, Map<String, Object>> cc;
        try { cc = ctx.service("command_center", Function.class); }
        catch (OoaException e) { cc = null; }
        if (cc == null) throw new ActionException("OUTSIDE.NOT_AVAILABLE", "Outside tools from the registry work only when the agent runs from One CommandCenter",
                "Check the agent in and run it from One CommandCenter, or give the address and token on the step instead.");
        Map<String, Object> e = cc.apply(Map.of("call", "outside_tool", "args", Map.of("name", name.strip())));
        SecureString token = null;
        if (e.get("token") instanceof Map<?, ?> t && t.get("$credential") instanceof String ref) {
            CredentialVault vault;
            try { vault = ctx.service("vault", CredentialVault.class); }
            catch (OoaException x) { vault = null; }
            if (vault == null) throw new ActionException("OUTSIDE.NO_VAULT", "No vault is available for the token of the outside tool " + name.strip(),
                    "Run the agent from One CommandCenter, where the vault is available.");
            token = vault.getSecret(ref, null);
        }
        return new OutsideTool(String.valueOf(e.get("name")), String.valueOf(e.get("kind")), String.valueOf(e.get("url")), token,
                strings(e.get("tools")), strings(e.get("approval_tools")), e.get("description") == null ? "" : String.valueOf(e.get("description")));
    }

    /** The token as text for the outside system, or null. */
    String bearer() { return token == null ? null : token.reveal(); }

    /** Whether a tool of this entry is offered to agents (an empty list offers every tool). */
    boolean offers(String tool) { return tools.isEmpty() || tools.contains(tool); }

    /** Whether a tool of this entry needs a person's approval (named, or "*" for every tool). */
    boolean needsApproval(String tool) { return approvalTools.contains("*") || approvalTools.contains(tool); }

    private static List<String> strings(Object v) {
        List<String> out = new ArrayList<>();
        if (v instanceof List<?> l) for (Object o : l) if (o != null && !String.valueOf(o).isBlank()) out.add(String.valueOf(o).strip());
        return List.copyOf(out);
    }
}
