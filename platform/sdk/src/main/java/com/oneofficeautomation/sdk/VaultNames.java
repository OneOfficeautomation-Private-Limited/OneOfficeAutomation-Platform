package com.oneofficeautomation.sdk;

import java.util.regex.Pattern;

/**
 * The one naming rule for the credential vault (real-user test RU-028, RU-060): vault folder, credential and attribute
 * names use letters, digits, dot, underscore and hyphen, 1 to 80 of them, and no spaces. One CommandCenter, the runner,
 * the local vault on a PC, the vault toolkit and validate all use this class, so a name that works in one place works
 * in every place, and a name that does not is refused with the same words wherever it is first typed.
 */
public final class VaultNames {
    private VaultNames() { }

    /** One part of a reference: a vault folder, a credential or an attribute name. */
    public static final Pattern PART = Pattern.compile("^[A-Za-z0-9_.-]{1,80}$");

    /** The rule in words, for hints and messages. */
    public static final String RULE = "Vault folder, credential and attribute names use letters, digits, . _ and - (no spaces, at most 80)";

    /** True when the name follows the rule. */
    public static boolean ok(String name) { return name != null && PART.matcher(name).matches(); }

    /**
     * The problem with a reference folder/credential[/attribute], or null when it is right. min and max are how many
     * parts it may have (3 and 3 for a value; 2 and 3 where the whole credential is meant).
     */
    public static String problem(String ref, int min, int max) {
        if (ref == null || ref.isBlank()) return "The vault reference is empty";
        String[] p = ref.strip().split("/", -1);
        if (p.length < min || p.length > max)
            return "'" + ref + "' needs " + (min == max ? min : min + " or " + max) + " parts: " + (max == 3 ? "vault folder/credential/attribute" : "vault folder/credential");
        for (String x : p) {
            if (x.isEmpty()) return "'" + ref + "' has an empty part";
            if (!ok(x)) return "'" + x + "' in '" + ref + "' breaks the name rule" + (x.contains(" ") ? " (it has a space)" : "");
        }
        return null;
    }

    /** How to put it right, for an error's suggested fix. */
    public static String fix() { return RULE + ", for example Finance-team/sap-login/password."; }

    /** Throws VAULT.BAD_REF when the reference breaks the rule; otherwise returns its parts. */
    public static String[] check(String ref, int min, int max) {
        String why = problem(ref, min, max);
        if (why != null) throw new ActionException("VAULT.BAD_REF", why, fix());
        return ref.strip().split("/");
    }
}
