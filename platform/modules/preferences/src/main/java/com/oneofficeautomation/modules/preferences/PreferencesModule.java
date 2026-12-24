package com.oneofficeautomation.modules.preferences;

import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.CommandCenterModule;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.OoaException;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.*;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * A person's own choices for how the console looks and reads (G4, 16 Dec 2026), kept on the server so they follow the
 * person to any browser: text size, row density, the language of dates and numbers, the time zone and the clock (12 or
 * 24 hours). Each person reads and changes only their own; an empty value is "as this browser does".
 *
 * <p>What it adds: table person_preferences, GET and PUT /api/preferences (signed in). Without this module the console
 * keeps the same choices in the browser. It calls no other module; new kinds of choice are one line in {@link #CHOICES}.
 */
public final class PreferencesModule implements CommandCenterModule {
    public static final String VERSION = "1.0.0";
    static final Pattern LOCALE = Pattern.compile("[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8}){0,3}");

    /** Each choice and what it may be (empty is always allowed: as the browser does). */
    public static final Map<String, Predicate<String>> CHOICES = new LinkedHashMap<>();
    static {
        CHOICES.put("text_size", v -> Set.of("small", "normal", "large", "larger").contains(v));
        CHOICES.put("density", v -> Set.of("compact", "standard", "roomy").contains(v));
        CHOICES.put("locale", v -> LOCALE.matcher(v).matches());   // any language and region: en-GB, de-DE, hi-IN, pt-BR...
        CHOICES.put("time_zone", v -> { try { ZoneId.of(v); return true; } catch (DateTimeException e) { return false; } });
        CHOICES.put("hour_cycle", v -> Set.of("h12", "h23").contains(v));
    }

    private ModuleContext ctx;

    public String id() { return "preferences"; }
    public String name() { return "Personal preferences"; }
    public String version() { return VERSION; }

    public List<List<String>> schema() {
        return List.of(List.of("CREATE TABLE person_preferences (username VARCHAR(80) NOT NULL, name VARCHAR(40) NOT NULL, choice VARCHAR(100) NOT NULL, "
                + "updated TIMESTAMP NOT NULL, PRIMARY KEY (username, name))"));
    }

    public void start(ModuleContext ctx) {
        this.ctx = ctx;
        ctx.provide(PreferencesModule.class, this);
        ctx.route("preferences", (ex, u, m, route, ip) -> {
            if (!route.isEmpty()) throw ModuleContext.notFound("The route /api/preferences/" + route);
            Object out;
            if (m.equals("GET")) out = mine(u);
            else if (m.equals("PUT")) out = save(u, ctx.jsonBody(ex));
            else throw ModuleContext.notFound("The route /api/preferences");
            ctx.sendJson(ex, 200, out);
        });
    }

    /** The person's choices: every name, empty when not chosen. */
    public Map<String, Object> mine(User u) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String k : CHOICES.keySet()) out.put(k, "");
        for (Map<String, Object> r : ctx.db().query("SELECT name, choice FROM person_preferences WHERE username = ?", u.username()))
            if (CHOICES.containsKey((String) r.get("name"))) out.put((String) r.get("name"), r.get("choice"));
        return Map.of("preferences", out);
    }

    /** Changes the choices sent (others stay); an empty value goes back to the browser's. */
    public Map<String, Object> save(User u, Map<String, Object> body) {
        Map<String, String> clean = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : body.entrySet()) {
            Predicate<String> ok = CHOICES.get(e.getKey());
            if (ok == null) throw new OoaException("CR.BAD_INPUT", "Unknown preference " + e.getKey(), "Choices: " + String.join(", ", CHOICES.keySet()));
            String v = e.getValue() == null ? "" : String.valueOf(e.getValue()).trim();
            if (!v.isEmpty() && !ok.test(v)) throw new OoaException("CR.BAD_INPUT", "Not a value for " + e.getKey() + ": " + v, "Choose one of the offered values, or leave it empty.");
            clean.put(e.getKey(), v);
        }
        for (Map.Entry<String, String> e : clean.entrySet()) {
            ctx.db().update("DELETE FROM person_preferences WHERE username = ? AND name = ?", u.username(), e.getKey());
            if (!e.getValue().isEmpty())
                ctx.db().update("INSERT INTO person_preferences (username, name, choice, updated) VALUES (?,?,?,?)", u.username(), e.getKey(), e.getValue(), ControlRoom.now());
        }
        return mine(u);
    }
}
