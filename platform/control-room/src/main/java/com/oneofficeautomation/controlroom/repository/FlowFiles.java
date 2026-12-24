package com.oneofficeautomation.controlroom.repository;

/**
 * The kinds of file in the agent repository, by name: agents (.flow.json), workflows (.process.json, run by the
 * orchestration module) and forms (.form.json, a workflow's human tasks). All are checked in and versioned alike.
 */
public final class FlowFiles {
    private FlowFiles() { }

    public static boolean isWorkflow(String path) { return path != null && path.endsWith(".process.json"); }
    public static boolean isForm(String path) { return path != null && path.endsWith(".form.json"); }
    /** A workflow or a form: no toolkits, its own rules at check-in. */
    public static boolean isDefinition(String path) { return isWorkflow(path) || isForm(path); }

    /** The id a workflow or form is kept under, made from its path: at most 100 characters, a long path ends in a code of its own. */
    public static String definitionId(String path) {
        String id = (isForm(path) || path.contains(".form.json ") ? "form:" : "workflow:") + path.replaceAll("\\.(process|form)\\.json$", "");
        if (id.length() <= 100) return id;
        try {
            byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(path.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            int end = Character.isHighSurrogate(id.charAt(78)) ? 78 : 79;
            return id.substring(0, end) + "~" + java.util.HexFormat.of().formatHex(h, 0, 10);
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
