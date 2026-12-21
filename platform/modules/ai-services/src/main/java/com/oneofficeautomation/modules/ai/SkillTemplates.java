package com.oneofficeautomation.modules.ai;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The Prompt Skill template gallery (upgrade review 20 Dec 2026, B18): starting points with a category, a title and a
 * description, searched and filtered on the page. A registry, not a list fixed in code: this module adds its own
 * built-in templates, and other modules add theirs through {@link #add} (found with ctx.find(SkillTemplates.class)).
 * Skills saved as templates by people who manage every skill are added to these when the gallery is read.
 * <p>The store's catalogue holds agent templates only, so the gallery has no store part; when the store offers skill
 * templates, a module adds them here.
 */
public final class SkillTemplates {
    private final List<Map<String, Object>> entries = new CopyOnWriteArrayList<>();

    SkillTemplates() {
        add("Text", "template_summarise", "Summarise a text", "Summarise a text in a few sentences for a busy reader.",
            Map.of("system", "You write short, factual summaries. Never add facts that are not in the text.",
                "prompt", "Summarise the following in at most $sentences$ sentences:\n\n$text$", "output", "text", "temperature", 0.2,
                "inputs", List.of(input("text", "text", true, "The text to summarise"), Map.of("name", "sentences", "type", "number", "description", "How many sentences", "default", "3", "example", "3"))));
        add("Customer service", "template_route_request", "Route a customer message", "Put a customer message into one of your categories.",
            Map.of("system", "You sort customer messages. Answer with JSON only.",
                "prompt", "Categories: $categories$\n\nMessage:\n$message$\n\nAnswer as {\"category\": \"...\", \"reason\": \"...\"}.", "output", "json", "temperature", 0.0,
                "inputs", List.of(input("message", "text", true, "The customer's message"), input("categories", "text", true, "Comma-separated categories")),
                "outputs", List.of(output("category", "text", true), output("reason", "text", false))));
        add("Finance", "template_invoice_fields", "Read invoice fields", "Read supplier, number, date and total from invoice text.",
            Map.of("system", "You read invoices. Answer with JSON only; use null for anything you cannot find.",
                "prompt", "From this invoice text, give {\"supplier\", \"invoice_number\", \"invoice_date\", \"total\", \"currency\"}:\n\n$text$", "output", "json", "temperature", 0.0,
                "inputs", List.of(input("text", "text", true, "The invoice text (from OCR or a PDF)")),
                "outputs", List.of(output("supplier", "text", false), output("invoice_number", "text", false), output("invoice_date", "text", false),
                    output("total", "any", false), output("currency", "text", false))));
        add("Customer service", "template_reply_draft", "Draft a reply", "Draft a polite reply to a customer message in the customer's language.",
            Map.of("system", "You draft replies for a service team. Be polite and brief. Never promise refunds or dates that are not in the facts given.",
                "prompt", "Customer message:\n$message$\n\nFacts to use:\n$facts$\n\nWrite the reply in the language of the customer's message.", "output", "text", "temperature", 0.4,
                "inputs", List.of(input("message", "text", true, "The customer's message"), input("facts", "text", false, "What the reply may say (order status, policy)"))));
        add("Text", "template_translate", "Translate a text", "Translate a text into the language you choose, keeping names and numbers.",
            Map.of("system", "You translate business texts faithfully. Keep names, numbers, codes and formatting as they are.",
                "prompt", "Translate into $language$:\n\n$text$", "output", "text", "temperature", 0.0,
                "inputs", List.of(input("text", "text", true, "The text to translate"), input("language", "text", true, "The language to translate into"))));
        add("Text", "template_extract_entities", "Find names, dates and amounts", "List the people, organisations, dates and amounts a text mentions.",
            Map.of("system", "You extract facts from text. Answer with JSON only; leave a list empty when the text mentions none.",
                "prompt", "From the text below, give {\"people\": [], \"organisations\": [], \"dates\": [], \"amounts\": []}:\n\n$text$", "output", "json", "temperature", 0.0,
                "inputs", List.of(input("text", "text", true, "The text to read")),
                "outputs", List.of(output("people", "list", true), output("organisations", "list", true), output("dates", "list", true), output("amounts", "list", true))));
        add("People", "template_classify_ticket", "Sort an internal request", "Decide which team an internal request goes to and how urgent it is.",
            Map.of("system", "You sort internal requests. Answer with JSON only.",
                "prompt", "Teams: $teams$\n\nRequest:\n$request$\n\nAnswer as {\"team\": \"...\", \"urgency\": \"low|normal|high\", \"reason\": \"...\"}.", "output", "json", "temperature", 0.0,
                "inputs", List.of(input("request", "text", true, "The request"), input("teams", "text", true, "Comma-separated teams")),
                "outputs", List.of(output("team", "text", true), output("urgency", "text", true), output("reason", "text", false))));
        add("Finance", "template_check_policy", "Check against a policy", "Say whether a claim or request follows a policy, citing the policy.",
            Map.of("system", "You check requests against company policy. Answer only from the policy text; say when it does not cover the case.",
                "prompt", "Policy:\n$policy$\n\nRequest:\n$request$\n\nAnswer as {\"allowed\": true|false, \"reason\": \"...\"}.", "output", "json", "temperature", 0.0,
                "inputs", List.of(input("request", "text", true, "The claim or request"), input("policy", "text", true, "The policy text")),
                "outputs", List.of(output("allowed", "boolean", true), output("reason", "text", true))));
    }

    private static Map<String, Object> input(String name, String type, boolean required, String description) {
        return Map.of("name", name, "type", type, "required", required, "description", description);
    }

    private static Map<String, Object> output(String name, String type, boolean required) { return Map.of("name", name, "type", type, "required", required); }

    /** Adds a template: its category (a word people read; "Other" when empty), name (picked by), title, description and definition. */
    public void add(String category, String name, String title, String description, Map<String, Object> definition) {
        if (name == null || !name.matches("^[A-Za-z0-9_-]{1,80}$")) throw new IllegalArgumentException("A template name uses letters, digits, - and _");
        entries.removeIf(e -> name.equals(e.get("name")));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name); m.put("title", title); m.put("description", description);
        m.put("category", category == null || category.isBlank() ? "Other" : category);
        m.put("definition", definition); m.put("built_in", true);
        entries.add(Collections.unmodifiableMap(m));
    }

    List<Map<String, Object>> all() { return List.copyOf(entries); }
}
