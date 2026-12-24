package com.oneofficeautomation.modules.lowcode;

import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.sdk.OoaException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Pattern;

/**
 * The field types this module registers (G67 and upgrade A8, 20 Dec 2026). Each says what a field of that type must
 * have at save and what a value sent for it may be. The currency of a currency field is the field's own setting (an
 * ISO 4217 code, or none); nothing assumes a country, currency or language.
 */
final class FieldTypes {
    private FieldTypes() { }

    static final Pattern EMAIL = Pattern.compile("^[^@\\s]{1,64}@[^@\\s]+\\.[^@\\s]{2,}$");
    static final Pattern PHONE = Pattern.compile("^[+]?[0-9 ().\\-/]{4,30}$");
    static final Pattern CURRENCY = Pattern.compile("^[A-Z]{3}$");

    static OoaException bad(Map<String, Object> f, String problem) {
        String label = str(f.get("label")).isEmpty() ? str(f.get("name")) : str(f.get("label"));
        return new OoaException("APP.FIELD", label + ": " + problem, "Correct the field and try again.", false, Map.of("field", str(f.get("name"))));
    }

    static String str(Object o) { return o == null ? "" : String.valueOf(o).trim(); }

    static List<String> choices(Map<String, Object> f) {
        List<String> out = new ArrayList<>();
        if (f.get("choices") instanceof List<?> l) for (Object o : l) { String s = str(o); if (!s.isEmpty() && !out.contains(s)) out.add(s); }
        return out;
    }

    record Simple(String type, String label, Check check, Value value, boolean server) implements AppFieldType {
        interface Check { void check(Map<String, Object> f); }
        interface Value { Object value(Map<String, Object> f, Object raw); }
        public void check(Map<String, Object> f) { if (check != null) check.check(f); }
        public Object value(Map<String, Object> f, Object raw) { return value == null ? raw : value.value(f, raw); }
        public boolean filledByServer() { return server; }
    }

    static Object text(Map<String, Object> f, Object raw) {
        String s = raw instanceof Map || raw instanceof List ? com.oneofficeautomation.sdk.JsonLite.write(raw) : String.valueOf(raw);
        if (s.length() > 10_000) throw bad(f, "is up to 10,000 characters");
        return s;
    }

    static BigDecimal number(Map<String, Object> f, Object raw) {
        try { return raw instanceof Number n ? new BigDecimal(n.toString()) : new BigDecimal(String.valueOf(raw).trim()); }
        catch (NumberFormatException e) { throw bad(f, "is a number"); }
    }

    static void register(AppRegistry r, DataStore data, Db db) {
        r.fieldType(new Simple("text", "Text", null, FieldTypes::text, false));
        r.fieldType(new Simple("textarea", "Long text", null, FieldTypes::text, false));
        r.fieldType(new Simple("number", "Number", null, FieldTypes::number, false));
        r.fieldType(new Simple("date", "Date", null, (f, v) -> {
            String s = String.valueOf(v).trim();
            try { return LocalDate.parse(s.length() > 10 ? s.substring(0, 10) : s).toString(); } catch (DateTimeParseException e) { throw bad(f, "is a date"); }
        }, false));
        r.fieldType(new Simple("boolean", "Yes/no", null, (f, v) -> {
            if (v instanceof Boolean b) return b;
            String s = String.valueOf(v).trim().toLowerCase(Locale.ROOT);
            if (List.of("true", "yes", "1").contains(s)) return true;
            if (List.of("false", "no", "0").contains(s)) return false;
            throw bad(f, "is yes or no");
        }, false));
        r.fieldType(new Simple("choice", "Choice", f -> {
            if (choices(f).isEmpty()) throw new OoaException("CR.BAD_INPUT", "The choice field " + f.get("name") + " needs its choices");
        }, (f, v) -> {
            String s = str(v);
            if (!choices(f).contains(s) && !Boolean.TRUE.equals(f.get("allow_other"))) throw bad(f, "is one of " + String.join(", ", choices(f)));
            return s;
        }, false));
        r.fieldType(new Simple("multi_choice", "Several choices", f -> {
            if (choices(f).isEmpty()) throw new OoaException("CR.BAD_INPUT", "The field " + f.get("name") + " needs its choices");
        }, (f, v) -> {
            List<String> out = new ArrayList<>();
            for (Object o : v instanceof List<?> l ? l : List.of(String.valueOf(v).split(","))) {
                String s = str(o);
                if (s.isEmpty()) continue;
                if (!choices(f).contains(s) && !Boolean.TRUE.equals(f.get("allow_other"))) throw bad(f, "'" + s + "' is not one of its choices");
                if (!out.contains(s)) out.add(s);
            }
            return out;
        }, false));
        r.fieldType(new Simple("email", "E-mail address", null, (f, v) -> {
            String s = str(v);
            if (!EMAIL.matcher(s).matches()) throw bad(f, "is an e-mail address, such as name@example.com");
            return s;
        }, false));
        r.fieldType(new Simple("phone", "Phone number", null, (f, v) -> {
            String s = str(v);
            if (!PHONE.matcher(s).matches()) throw bad(f, "is a phone number (digits, spaces, + ( ) - . /)");
            return s;
        }, false));
        r.fieldType(new Simple("currency", "Amount of money", f -> {
            String c = str(f.get("currency"));
            if (!c.isEmpty() && !CURRENCY.matcher(c).matches()) throw new OoaException("CR.BAD_INPUT", "The currency of " + f.get("name") + " is a three-letter code, such as EUR");
        }, FieldTypes::number, false));
        r.fieldType(new Simple("entity_choice", "Choice from a data store entity", f -> {
            Map<String, Object> e = data.entity(str(f.get("entity")));
            String field = str(f.get("field"));
            if (field.isEmpty()) throw new OoaException("CR.BAD_INPUT", "The field " + f.get("name") + " needs the entity's field to choose from");
            if (!fieldNames(e).contains(field)) throw new OoaException("CR.BAD_INPUT", "The entity " + e.get("name") + " has no field '" + field + "'");
        }, (f, v) -> {
            String s = str(v);
            if (!entityValues(data, f, 5000).contains(s)) throw bad(f, "'" + s + "' is not one of its choices");
            return s;
        }, false));
        r.fieldType(new Simple("file", "File upload", f -> data.bucket(str(f.get("bucket"))), (f, v) -> {
            String s = str(v);
            if (!s.startsWith("apps/")) throw bad(f, "takes a file uploaded with this app");
            return DataStore.filePath(s);
        }, false));
        r.fieldType(new Simple("user", "Person", null, (f, v) -> {
            String s = str(v);
            if (db.one("SELECT username FROM users WHERE username = ? AND enabled = TRUE", s) == null) throw bad(f, "is a person of this One CommandCenter");
            return s;
        }, false));
        r.fieldType(new Simple("hidden", "Hidden value", null, FieldTypes::text, false));
        r.fieldType(new Simple("calculated", "Calculated", null, null, true));
        r.fieldType(new Simple("readonly", "Read-only value", null, null, true));
    }

    @SuppressWarnings("unchecked")
    static List<String> fieldNames(Map<String, Object> entity) {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> f : (List<Map<String, Object>>) com.oneofficeautomation.sdk.JsonLite.parse((String) entity.get("fields"))) out.add((String) f.get("name"));
        return out;
    }

    /** The values of an entity field a choice offers, sorted, at most max. */
    @SuppressWarnings("unchecked")
    static List<String> entityValues(DataStore data, Map<String, Object> f, int max) {
        Map<String, Object> e = data.entity(str(f.get("entity")));
        String field = str(f.get("field"));
        TreeSet<String> out = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (Object o : (List<Object>) data.query(e, List.of(), null, false, DataStore.MAX_QUERY, 0, null).get("records")) {
            Object v = ((Map<String, Object>) ((Map<String, Object>) o).get("data")).get(field);
            if (v != null && !String.valueOf(v).isBlank()) out.add(String.valueOf(v));
            if (out.size() >= max) break;
        }
        return new ArrayList<>(out);
    }
}
