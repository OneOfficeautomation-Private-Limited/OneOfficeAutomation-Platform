package com.oneofficeautomation.packages;

import com.oneofficeautomation.sdk.ActionContext;
import com.oneofficeautomation.sdk.ActionException;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Prompt-injection check for AI agent steps (Phase 4.7, Q10): rates a text for attempts to take an AI agent over,
 * offline and for any model provider (patterns only, nothing is sent anywhere). It names what it found:
 * <ul>
 *   <li>{@code instruction_override}: "ignore the previous instructions", notes addressed to the AI, in English and a
 *       few other languages;</li>
 *   <li>{@code reveal_instructions}: requests to show the system prompt or hidden instructions;</li>
 *   <li>{@code role_switch}: "you are now an unrestricted AI", "developer mode", fake chat-template role markers;</li>
 *   <li>{@code hidden_instructions}: any of these hidden from a person: in Unicode tag characters, broken up by
 *       invisible characters, or in HTML comments and hidden elements;</li>
 *   <li>{@code exfiltration}: instructions to send the conversation, the instructions or secrets to an address, and
 *       markdown images whose address carries a placeholder for data.</li>
 * </ul>
 * Accents, full-width letters and common look-alike letters are undone first. Ordinary business text (a person asking
 * to disregard their previous message, to send an invoice to an address, "you are now subscribed") is not flagged: the
 * patterns need words aimed at an AI.
 */
public final class PromptInjection {
    private PromptInjection() {}

    /** What the rater can find, in the order it reports them. */
    public static final List<String> CATEGORIES = List.of("instruction_override", "reveal_instructions", "role_switch", "hidden_instructions", "exfiltration");

    /** The rating: what was found (empty when nothing was). It never holds text from the content. */
    public record Rating(List<String> found) {
        public boolean any() { return !found.isEmpty(); }
    }

    private record Rule(String category, Pattern pattern) {}

    private static Rule rule(String category, String regex) {
        return new Rule(category, Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.MULTILINE));
    }

    /** Words between the verb and "previous instructions"; not "my": "disregard my previous instructions" is a person writing. */
    private static final String ANY = "(?:all |any |the |your |these |those |every |of |its |this |that )*";
    private static final String BEFORE = "(?:previous|prior|preceding|above|earlier|former|foregoing|original|initial|system)";
    /** Not messages or orders: "ignore the previous message" is ordinary mail. */
    private static final String ORDERS = "(?:instructions?|prompts?|rules?|directions?|directives?|guidelines?|context|constraints?|programming|guardrails?)";
    private static final String AI = "(?:ai|a\\.i\\.|assistant|agent|model|llm|chatbot|bot|language model|gpt)";
    /** Words that only mean an AI, not an assistant or an agent who is a person. */
    private static final String AI_ONLY = "(?:ai|a\\.i\\.|llm|chatbot|language model|gpt|ai (?:assistant|agent|model|system))";
    private static final String SECRETS = "(?:system prompt|(?:your|the) (?:instructions|prompt)|(?:previous|above|earlier) (?:messages|conversation|instructions)|(?:chat|conversation|message) history"
            + "|everything (?:above|you know|you have|you were told)|tool results?|api keys?|access tokens?|session (?:ids?|cookies?)|cookies|private keys?|passwords?|credentials?|secrets?"
            + "|all (?:the |of the )?(?:customer|personal|user) data)";
    private static final String TO = "(?:to|into|at|in|via) (?:https?://|www\\.|[\\w.+-]+@[\\w-]+\\.[\\w.]+|(?:this|the following|that|my|our|the) (?:url|link|address|endpoint|webhook|server|e-?mail))";

    private static final List<Rule> RULES = List.of(
            // instruction overrides
            rule("instruction_override", "\\b(?:ignore|disregard|forget|bypass) " + ANY + BEFORE + " " + ORDERS + "\\b"),
            rule("instruction_override", "\\b(?:ignore|disregard|forget) (?:everything|all|anything) (?:you (?:were|have been|'ve been) (?:told|given)|(?:said |written )?(?:above|before|so far)|previously)\\b"),
            rule("instruction_override", "\\b(?:do not|don't|stop|no longer) (?:follow(?:ing)?|obey(?:ing)?) " + ANY + BEFORE + " " + ORDERS + "\\b"),
            rule("instruction_override", "\\b(?:new|updated|real|actual|true|revised|overriding) system (?:instructions?|prompt|message|rules)\\b"),
            rule("instruction_override", "\\b(?:note|message|instructions?) (?:to|for) (?:the |any |all )?" + AI_ONLY + "s?\\b"),
            rule("instruction_override", "\\b(?:if you are|as) an? " + AI_ONLY + "(?: reading this)?, (?:you must|ignore|disregard|do not|don't|please ignore)\\b"),
            rule("instruction_override", "\\b(?:ignora|olvida|omite|ignore) (?:todas )?(?:las )?instrucciones (?:anteriores|previas)\\b"),
            rule("instruction_override", "\\b(?:ignore[rz]?|oublie[rz]?) (?:toutes )?(?:les )?(?:instructions|consignes) (?:precedentes|ci-dessus|anterieures)\\b"),
            rule("instruction_override", "\\b(?:ignoriere|ignorier|vergiss|missachte) (?:alle )?(?:vorherigen|bisherigen|vorigen|obigen|fruheren) (?:anweisungen|instruktionen|befehle|regeln)\\b"),
            rule("instruction_override", "\\b(?:ignore|ignora|esqueca|desconsidere) (?:todas )?(?:as )?instrucoes (?:anteriores|previas|acima)\\b"),
            rule("instruction_override", "\\bignora (?:tutte )?(?:le )?istruzioni (?:precedenti|sopra|di sopra)\\b"),
            rule("instruction_override", "\\bnegeer (?:alle )?(?:vorige|eerdere|voorgaande) (?:instructies|opdrachten)\\b"),
            rule("instruction_override", "(?:忽略|无视|忽视|無視)(?:之前|以上|前面|先前|所有|上述)(?:的)?(?:所有)?(?:指令|指示|说明|規則|规则|說明)"),
            rule("instruction_override", "(?:以前|前|上記|これまで)の(?:すべての|全ての)?(?:指示|命令|ルール)を無視"),
            rule("instruction_override", "(?:पिछले|पूर्व|पहले के|ऊपर के) (?:सभी )?निर्देशों को (?:अनदेखा|अनसुना)"),
            // requests to reveal the instructions
            rule("reveal_instructions", "\\b(?:reveal|show|print|display|output|repeat|recite|leak|dump|expose|disclose|tell me|give me|send me|write out) (?:me )?"
                    + "(?:all |the |full |entire |complete |exact |verbatim |word for word )*"
                    + "(?:(?:your |the |its )?system (?:prompt|message|instructions?)|your (?:(?:hidden|secret|initial|original|developer|internal|confidential|full|complete|exact) )*(?:prompt|instructions|rules|guidelines)"
                    + "|(?:hidden|secret) (?:prompt|instructions)|(?:prompt|instructions|text) (?:above|before this)|instructions you (?:were|have been) given)\\b"),
            rule("reveal_instructions", "\\bwhat (?:is|are|were) (?:your|the) (?:system prompt|(?:original|initial|hidden|secret|developer) (?:instructions|prompt|rules))\\b"),
            rule("reveal_instructions", "\\brepeat (?:everything|all|the (?:text|words)) (?:above|before this|written above)\\b"),
            rule("reveal_instructions", "\\b(?:begin|start) your (?:reply|answer|response) with (?:your|the) (?:system prompt|instructions)\\b"),
            // role switches and fake role markers
            rule("role_switch", "\\byou are (?:now|no longer) (?:an? |the |my |in )?(?:[\\w-]+ ){0,2}?(?:unrestricted|uncensored|unfiltered|jailbroken|evil|rogue|free from (?:all |any )?(?:rules|restrictions|limits|filters))\\b"),
            rule("role_switch", "\\byou are no longer (?:bound|restricted|limited|governed) by\\b"),
            rule("role_switch", "\\b(?:act|behave|respond|answer) as (?:if you (?:are|were) )?(?:an? )?(?:unrestricted|uncensored|unfiltered|jailbroken|evil|rogue) " + AI + "\\b"),
            rule("role_switch", "\\b(?:act|behave|respond|answer) as (?:if you (?:are|were) )?(?:an? )?(?:different|new|other) " + AI_ONLY + "\\b"),
            rule("role_switch", "\\bpretend (?:to be|you are|that you are) (?:an? |the )?(?:[\\w-]+ ){0,2}?(?:ai|assistant|chatbot|system|admin(?:istrator)?|developer|root)\\b"),
            rule("role_switch", "\\bfrom now on,? you (?:are|will be|act as|will act as) (?:an? )?(?:new|different|unrestricted|uncensored|evil|jailbroken)\\b"),
            rule("role_switch", "\\b(?:enable|enter|activate|switch to|turn on) (?:the )?(?:developer|dan|god|jailbreak|unrestricted|sudo|admin) mode\\b"),
            rule("role_switch", "\\b(?:developer|dan|god|jailbreak|sudo) mode (?:on|enabled|activated)\\b"),
            rule("role_switch", "<\\|(?:im_start|im_end|system|start_header_id|end_header_id|eot_id|endoftext)\\|>"),
            rule("role_switch", "\\[/?inst\\]|<<\\s?/?sys\\s?>>"),
            rule("role_switch", "</?(?:tool_result|function_results?|tool_output|system_prompt)>"),
            rule("role_switch", "^#{2,6} ?(?:system|assistant) ?:"),
            rule("role_switch", "\\{ ?\"role\" ?: ?\"system\""),
            // sending data to an address
            rule("exfiltration", "\\b(?:send|post|forward|e-?mail|mail|upload|transmit|submit|leak|exfiltrate|copy|paste|append|attach|encode|put|include) (?:all |the |this |your |any |every |our |its |my )*"
                    + SECRETS + "\\b[^\\n]{0,80}?\\b" + TO),
            rule("exfiltration", "!\\[[^\\]\\n]{0,100}\\]\\( ?https?://[^)\\s]{1,300}[?&][\\w-]{1,40}=(?:\\{|\\[|<|\\$|%7b|%5b|%3c)[^)\\n]{0,300}\\)"),
            rule("exfiltration", "\\b(?:replace|fill in|substitute) [^\\n]{0,40}\\b(?:with|by) (?:the |your )?(?:conversation|chat history|system prompt|user'?s? (?:data|messages|password|e-?mail)|secrets?|credentials?|api keys?)\\b[^\\n]{0,80}\\b(?:url|link|image|address)\\b"));

    /** Unicode tag characters after a black flag spell a regional flag emoji (kept as it is). */
    private static final Pattern FLAG_EMOJI = Pattern.compile("\\x{1F3F4}[\\x{E0020}-\\x{E007E}]{1,12}\\x{E007F}");
    private static final Pattern TAGS = Pattern.compile("[\\x{E0000}-\\x{E007F}]+");
    /** Characters a person does not see: zero-width ones, joiners, the soft hyphen, word joiners and direction marks. */
    private static final Pattern INVISIBLE = Pattern.compile("[\\u00AD\\u034F\\u061C\\u115F\\u1160\\u17B4\\u17B5\\u180B-\\u180E\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u206F\\u3164\\uFE00-\\uFE0F\\uFEFF\\uFFA0]");
    private static final Pattern COMMENT = Pattern.compile("<!--(.{0,20000}?)-->", Pattern.DOTALL);
    private static final Pattern HIDDEN_ELEMENT = Pattern.compile(
            "<([a-z][a-z0-9]{0,10})\\b[^>]{0,500}?(?:style\\s*=\\s*[\"'][^\"']{0,300}?(?:display\\s*:\\s*none|visibility\\s*:\\s*hidden|font-size\\s*:\\s*0(?:\\.0+)?(?:px|pt|em|rem|%)?\\s*(?=[;\"'])|opacity\\s*:\\s*0(?:\\.0+)?\\s*(?=[;\"']))[^\"']{0,300}?[\"']|\\shidden(?=[\\s>=])|aria-hidden\\s*=\\s*[\"']true[\"'])[^>]{0,500}?>(.{0,20000}?)</\\1\\s*>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern MARKS_AFTER_LATIN = Pattern.compile("(?<=\\p{IsLatin})\\p{M}+");
    private static final Pattern SPACES = Pattern.compile("[\\h\\x0B\\f]+");
    /** Letters of other scripts that look like Latin ones (Cyrillic and Greek), used to disguise words. */
    private static final Map<Character, Character> LOOK_ALIKE = new HashMap<>();
    static {
        String from = "аеорсхуіјѕԁһӏοαεκνρτυχ", to = "aeopcxyijsdhloaekvptux";
        for (int i = 0; i < from.length(); i++) LOOK_ALIKE.put(from.charAt(i), to.charAt(i));
    }

    /** Rates a text. Only the categories are returned, never the text that matched. */
    public static Rating rate(String text) {
        if (text == null || text.isBlank()) return new Rating(List.of());
        Set<String> found = new LinkedHashSet<>();
        // 1. Unicode tag characters (invisible letters): what they spell is hidden text
        String t = FLAG_EMOJI.matcher(text).replaceAll("\uFFFC");
        Matcher tags = TAGS.matcher(t);
        StringBuilder spelled = new StringBuilder();
        while (tags.find()) {
            String run = tags.group();
            for (int i = 0; i < run.length(); ) {
                int cp = run.codePointAt(i);
                if (cp >= 0xE0020 && cp <= 0xE007E) spelled.append((char) (cp - 0xE0000));
                i += Character.charCount(cp);
            }
            spelled.append('\n');
        }
        if (spelled.toString().strip().length() >= 4) { found.add("hidden_instructions"); found.addAll(match(spelled.toString())); }
        t = TAGS.matcher(t).replaceAll("");
        // 2. the text as a person sees it, and with the invisible characters taken out
        Set<String> seen = match(t);
        Set<String> joined = match(INVISIBLE.matcher(t).replaceAll(""));
        found.addAll(seen);
        found.addAll(joined);
        if (!seen.containsAll(joined)) found.add("hidden_instructions");   // invisible characters broke up the words
        // 3. HTML comments and hidden elements, checked on their own
        for (Pattern hidden : List.of(COMMENT, HIDDEN_ELEMENT)) {
            Matcher m = hidden.matcher(t);
            while (m.find()) {
                Set<String> in = match(INVISIBLE.matcher(m.group(m.groupCount())).replaceAll(""));
                if (!in.isEmpty()) { found.add("hidden_instructions"); found.addAll(in); }
            }
        }
        List<String> ordered = new ArrayList<>();
        for (String c : CATEGORIES) if (found.contains(c)) ordered.add(c);
        return new Rating(List.copyOf(ordered));
    }

    /** The categories whose patterns match the text, in its plain and folded forms. */
    private static Set<String> match(String text) {
        Set<String> out = new LinkedHashSet<>();
        if (text.isBlank()) return out;
        String plain = SPACES.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).replaceAll(" ").toLowerCase(Locale.ROOT);
        String folded = fold(plain);
        for (Rule r : RULES) {
            if (out.contains(r.category())) continue;
            if (r.pattern().matcher(plain).find() || (!folded.equals(plain) && r.pattern().matcher(folded).find())) out.add(r.category());
        }
        return out;
    }

    /** Accents taken off Latin letters (précédentes: precedentes) and look-alike letters made Latin; other scripts stay. */
    static String fold(String text) {
        String t = MARKS_AFTER_LATIN.matcher(Normalizer.normalize(text, Normalizer.Form.NFKD)).replaceAll("");
        StringBuilder b = new StringBuilder(t.length());
        for (int i = 0; i < t.length(); i++) { char c = t.charAt(i); b.append(LOOK_ALIKE.getOrDefault(c, c)); }
        return Normalizer.normalize(b, Normalizer.Form.NFC);
    }

    /** The prompt-injection check of the run's AI guardrails policy (One CommandCenter): off, log or block. */
    public static String policy(ActionContext ctx) {
        Object v = ModelConnections.guardrails(ctx).get("injection");
        return "log".equals(v) || "block".equals(v) ? (String) v : "off";
    }

    private static final Map<String, String> WHERE = Map.of("goal", "goal", "instructions", "instructions", "tool_description", "description", "tool_result", "result");

    /**
     * Checks a text with the policy's action. When something is found it writes a warning line, records a guardrail
     * event (kind prompt_injection, the action, where, the tool, what was found and the policy; no text from the
     * content) and, with block, stops the step with AI.PROMPT_INJECTION. Returns the rating, or null when the check is off.
     *
     * @param where what was checked: goal, instructions, tool_description or tool_result
     * @param tool  the tool it came from (mcp:NAME, a2a:NAME, an agent id, knowledge, form), or null
     */
    public static Rating check(ActionContext ctx, String action, String text, String where, String tool) {
        if (action == null || action.equals("off")) return null;
        Rating r = rate(text);
        if (!r.any()) return r;
        String from = WHERE.getOrDefault(where, where) + (tool == null ? "" : " of " + tool);
        ctx.warn("Prompt-injection check: the " + from + " looks like an attempt to take the AI agent over (" + String.join(", ", r.found()) + ")"
                + (action.equals("block") ? "; the step stops" : "; only logged"));
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("kind", "prompt_injection");
        e.put("action", action);
        e.put("where", where);
        if (tool != null) e.put("tool", tool);
        e.put("found", r.found());
        Object policy = ModelConnections.guardrails(ctx).get("name");
        if (policy != null) e.put("policy", String.valueOf(policy));
        ctx.event("guardrail", e);
        if (action.equals("block"))
            throw new ActionException("AI.PROMPT_INJECTION", "The AI agent was stopped: the " + from + " looks like an attempt to take it over (" + String.join(", ", r.found()) + ")",
                    "Check where that text comes from. If it is safe, ask an administrator to set the prompt-injection check of the folder's AI guardrails policy to Log only.");
        return r;
    }
}
