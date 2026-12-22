package com.oneofficeautomation.modules.insights;

import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.Vault;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Monitor review AL2/AL10: an alert rule's webhook, kept encrypted with the vault's key in alert_rules.webhook_vault
 * (bound to alert-rule:ID): either an address typed in, or a vault reference (vault:FOLDER/CREDENTIAL/ATTRIBUTE, read
 * when an alert is sent, as Teams addresses are), and the secret its posts are signed with. Nobody reads the address
 * back: the rules list says only whether a rule has a webhook. Rules saved before this kept the address in plain text
 * (webhook_url); it moves here the first time the rule is read or saved. A master-key rotation encrypts the values
 * again (registered through ModuleContext.onVaultRotation); a tenant move knows the column (TenantMove.SECRETS).
 */
public final class AlertSecrets {
    /** The webhook of one rule: an address or a vault reference, and the signing secret. */
    public record Webhook(String url, String ref, String secret) { }

    private final ModuleContext ctx;
    private final Db db;

    public AlertSecrets(ModuleContext ctx) { this.ctx = ctx; this.db = ctx.db(); }

    static String bound(Object ruleId) { return "alert-rule:" + ruleId; }

    /** Re-encrypts every rule's webhook with the next key, inside a key rotation's transaction. */
    public static final ModuleContext.VaultRewrap ROTATION = (Db db, Vault current, Vault next) -> {
        int n = 0;
        for (Map<String, Object> r : db.query("SELECT id, webhook_vault FROM alert_rules WHERE webhook_vault IS NOT NULL")) {
            if (!(r.get("webhook_vault") instanceof String v) || v.isEmpty()) continue;
            db.update("UPDATE alert_rules SET webhook_vault = ? WHERE id = ?", next.encrypt(current.decrypt(v, bound(r.get("id"))), bound(r.get("id"))), r.get("id"));
            n++;
        }
        return n;
    };

    /** Stores (or with url and ref both null, removes) a rule's webhook; keeps the secret unless a new one is asked for. Returns the secret. */
    public String store(String ruleId, String url, String ref, boolean newSecret) {
        if (url == null && ref == null) {
            db.update("UPDATE alert_rules SET webhook_vault = NULL, webhook_url = NULL WHERE id = ?", ruleId);
            return null;
        }
        Webhook old = stored(ruleId);   // not read(): a plain address being moved would come back here
        String secret = !newSecret && old != null && old.secret() != null ? old.secret() : ModuleContext.secureToken(24);
        Map<String, Object> v = new LinkedHashMap<>();
        if (url != null) v.put("url", url);
        if (ref != null) v.put("ref", ref);
        v.put("secret", secret);
        try (Vault.Held held = ctx.vault().hold()) {   // no key rotation between encrypt and store
            db.update("UPDATE alert_rules SET webhook_vault = ?, webhook_url = NULL WHERE id = ?", ctx.vault().encrypt(JsonLite.write(v), bound(ruleId)), ruleId);
        }
        return secret;
    }

    /** A new signing secret for the rule's webhook (the address stays); returns it, or null when the rule has no webhook. */
    public String newSecret(String ruleId) {
        Webhook w = read(ruleId);
        return w == null ? null : store(ruleId, w.url(), w.ref(), true);
    }

    /** Moves a plain address kept by an earlier release into the vault; true when the rule has a webhook. */
    public boolean migrate(Map<String, Object> rule) {
        if (rule.get("webhook_vault") instanceof String v && !v.isEmpty()) return true;
        if (!(rule.get("webhook_url") instanceof String url) || url.isBlank()) return false;
        store((String) rule.get("id"), url.trim(), null, false);
        rule.put("webhook_url", null);
        ctx.audit("system", "alert.rule.webhook_moved", "alert_rule", (String) rule.get("id"), "the webhook address moved into the vault", "ok", null);
        return true;
    }

    /** The rule's webhook, or null when it has none. */
    @SuppressWarnings("unchecked")
    public Webhook read(String ruleId) {
        Map<String, Object> r = db.one("SELECT id, webhook_url, webhook_vault FROM alert_rules WHERE id = ?", ruleId);
        if (r == null) return null;
        if (!migrate(new LinkedHashMap<>(r))) return null;
        return stored(ruleId);
    }

    /** The webhook kept in the vault, or null (a plain address of an earlier release is not read here). */
    @SuppressWarnings("unchecked")
    Webhook stored(String ruleId) {
        Map<String, Object> again = db.one("SELECT webhook_vault FROM alert_rules WHERE id = ?", ruleId);
        if (again == null || !(again.get("webhook_vault") instanceof String enc) || enc.isEmpty()) return null;
        Map<String, Object> v = (Map<String, Object>) JsonLite.parse(ctx.vault().decrypt(enc, bound(ruleId)));
        return new Webhook((String) v.get("url"), (String) v.get("ref"), (String) v.get("secret"));
    }

    /** The address to post to: the typed one, or the vault value the reference names (an https address). */
    public String address(Webhook w) {
        if (w.url() != null) return w.url();
        String v = ctx.systemCredential(w.ref());
        if (v == null || !v.trim().matches("https?://\\S{1,990}"))
            throw new OoaException("ALERT.WEBHOOK_REF", "The vault value " + w.ref() + " is not a web address", "Keep the webhook's http or https address in that vault credential.");
        return v.trim();
    }
}
