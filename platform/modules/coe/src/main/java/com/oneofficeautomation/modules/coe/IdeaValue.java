package com.oneofficeautomation.modules.coe;

import com.oneofficeautomation.controlroom.module.ModuleContext;

import java.util.*;

import static com.oneofficeautomation.modules.coe.IdeaConfig.*;

/**
 * What an idea is worth (C3, C6, C11, C15): the departments people choose from (a managed list; "Other" lets a person
 * type one), the default cost of an hour of the manual work and its currency (empty: Settings' hourly cost and
 * currency, as before), a cost per department when it differs, and how far below its expected hours a live idea may
 * fall before it is flagged. Each idea's money saved a year = hours a year x the cost of an hour (the idea's own, else
 * its department's, else the default).
 */
public final class IdeaValue {
    private final ModuleContext ctx;
    private final IdeaConfig config;

    public IdeaValue(ModuleContext ctx, IdeaConfig config) {
        this.ctx = ctx;
        this.config = config;
        config.part("departments", List.of(), IdeaValue::checkDepartments);
        Map<String, Object> money = new LinkedHashMap<>();
        money.put("hourly_cost", null);
        money.put("currency", "");
        money.put("flag_below_percent", 25);
        config.part("money", money, IdeaValue::checkMoney);
    }

    static Object checkDepartments(Object raw) {
        List<Map<String, Object>> out = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (Object o : listOf(raw, "the departments", 200)) {
            Map<String, Object> m = o instanceof String s ? new HashMap<>(Map.of("name", s)) : mapOf(o, "a department");
            String name = str(m.get("name"), "each department a name", 120, true);
            if (!names.add(name.toLowerCase(Locale.ROOT))) throw bad("The department " + name + " is listed twice");
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("name", name);
            d.put("hourly_cost", intIn(m.get("hourly_cost"), "the cost of an hour in " + name, 0, 100_000, false));
            out.add(d);
        }
        return out;
    }

    static Object checkMoney(Object raw) {
        Map<String, Object> in = mapOf(raw, "the money settings");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("hourly_cost", intIn(in.get("hourly_cost"), "the default cost of an hour", 0, 100_000, false));
        String currency = str(in.get("currency"), "the currency", 3, false).toUpperCase(Locale.ROOT);
        if (!currency.isEmpty() && !currency.matches("[A-Z]{3}")) throw bad("The currency is a three-letter code, such as one from ISO 4217");
        out.put("currency", currency);
        Integer flag = intIn(in.get("flag_below_percent"), "the flag level", 0, 100, false);
        out.put("flag_below_percent", flag == null ? 25 : flag);
        return out;
    }

    public List<Map<String, Object>> departments() { return config.list("departments"); }

    /** The currency money is shown in: this module's, else Settings' (empty when neither is set). */
    public String currency() {
        String c = String.valueOf(config.map("money").getOrDefault("currency", ""));
        if (!c.isEmpty()) return c;
        Object s = ctx.setting("currency");
        return s == null ? "" : String.valueOf(s);
    }

    /** The cost of an hour for an idea: its own, its department's, this module's default, else Settings' (0: none). */
    public int hourlyCost(Integer own, String department) {
        if (own != null) return own;
        if (department != null)
            for (Map<String, Object> d : departments())
                if (department.equalsIgnoreCase(String.valueOf(d.get("name"))) && d.get("hourly_cost") instanceof Number n) return n.intValue();
        if (config.map("money").get("hourly_cost") instanceof Number n) return n.intValue();
        return ctx.intSetting("hourly_cost");
    }

    /** A live idea is flagged when the hours saved in 30 days are below this share of the hours expected a month. */
    public int flagBelowPercent() { return ((Number) config.map("money").getOrDefault("flag_below_percent", 25)).intValue(); }
}
