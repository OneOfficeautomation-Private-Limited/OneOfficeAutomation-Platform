package com.oneofficeautomation.modules.ai;

import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * What each model connection's model can do (AI building blocks upgrade B28 and B30, 21 Dec 2026), as data: the
 * built-in catalogue model-capabilities.json, with the entries an administrator adds in Settings > ai_model_catalogue
 * first. A new model needs a line of data, not a release. Also says whether a connection runs on the organisation's own
 * network (a local or private address), where prompts and answers never leave it (B30).
 */
final class ModelCatalogue {
    private final ModuleContext ctx;
    private final List<Map<String, Object>> builtIn;

    @SuppressWarnings("unchecked")
    ModelCatalogue(ModuleContext ctx) {
        this.ctx = ctx;
        try (InputStream in = ModelCatalogue.class.getResourceAsStream("model-capabilities.json")) {
            Map<String, Object> m = (Map<String, Object>) JsonLite.parse(new String(Objects.requireNonNull(in).readAllBytes(), StandardCharsets.UTF_8));
            builtIn = List.copyOf((List<Map<String, Object>>) m.get("models"));
        } catch (IOException | NullPointerException e) { throw new IllegalStateException("model-capabilities.json is missing", e); }
    }

    /** The entries an administrator added (the setting's JSON list), checked as the setting is saved. */
    static List<Map<String, Object>> check(String value) {
        if (value == null || value.isBlank()) return List.of();
        Object v;
        try { v = JsonLite.parse(value); } catch (RuntimeException e) { throw new OoaException("CR.BAD_INPUT", "Setting 'ai_model_catalogue' is not JSON", "Give a list such as [{\"match\": \"my-model\", \"vision\": true, \"context\": 32000}]."); }
        if (!(v instanceof List<?> l) || l.size() > 500) throw new OoaException("CR.BAD_INPUT", "Setting 'ai_model_catalogue' is a list of up to 500 models", "Such as [{\"match\": \"my-model\", \"vision\": true}].");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object o : l) {
            if (!(o instanceof Map<?, ?> m) || !(m.get("match") instanceof String s) || s.isBlank() || s.length() > 100)
                throw new OoaException("CR.BAD_INPUT", "Each model in 'ai_model_catalogue' has a match: part of the model's name", "Such as {\"match\": \"my-model\", \"vision\": true}.");
            for (String k : List.of("vision", "json", "tools", "embeddings")) if (m.get(k) != null && !(m.get(k) instanceof Boolean))
                throw new OoaException("CR.BAD_INPUT", "In 'ai_model_catalogue', " + k + " is true or false");
            if (m.get("context") != null && !(m.get("context") instanceof Number)) throw new OoaException("CR.BAD_INPUT", "In 'ai_model_catalogue', context is a number of tokens");
            @SuppressWarnings("unchecked") Map<String, Object> e = (Map<String, Object>) m;
            out.add(e);
        }
        return out;
    }

    /** What the model can do: {vision, json, tools, context, known}; known false when no entry matches. */
    Map<String, Object> of(String model) {
        String n = model == null ? "" : model.toLowerCase(Locale.ROOT);
        List<Map<String, Object>> all = new ArrayList<>();
        try { all.addAll(check(ctx.setting("ai_model_catalogue") == null ? null : String.valueOf(ctx.setting("ai_model_catalogue")))); } catch (OoaException e) { /* a bad setting is refused when saved */ }
        all.addAll(builtIn);
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map<String, Object> e : all)
            if (!n.isEmpty() && n.contains(String.valueOf(e.get("match")).toLowerCase(Locale.ROOT))) {
                out.put("vision", Boolean.TRUE.equals(e.get("vision"))); out.put("json", Boolean.TRUE.equals(e.get("json")));
                out.put("tools", Boolean.TRUE.equals(e.get("tools"))); out.put("context", e.get("context"));
                out.put("known", true);
                return out;
            }
        out.put("known", false);
        return out;
    }

    /** B30: whether the address is this machine or a private network (prompts and answers stay inside). */
    static boolean onOwnNetwork(Object baseUrl) {
        if (!(baseUrl instanceof String u) || u.isBlank()) return false;
        try {
            String host = URI.create(u.strip()).getHost();
            if (host == null) return false;
            if (host.equalsIgnoreCase("localhost") || host.endsWith(".local") || host.endsWith(".internal") || host.endsWith(".lan")) return true;
            if (!host.matches("[0-9.]+|\\[?[0-9a-fA-F:]+\\]?")) return false;   // a name: not resolved here
            InetAddress a = InetAddress.getByName(host.replace("[", "").replace("]", ""));
            return a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress() || (a.getAddress().length == 16 && (a.getAddress()[0] & 0xfe) == 0xfc);
        } catch (IllegalArgumentException | IOException e) { return false; }
    }
}
