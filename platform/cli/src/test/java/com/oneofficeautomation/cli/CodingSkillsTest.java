package com.oneofficeautomation.cli;

import com.oneofficeautomation.sdk.JsonLite;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 4.2: ooa coding-skills install writes four Claude Code skills, the flow schema and a marked block of AGENTS.md;
 * the owner's own AGENTS.md text is kept, a second run changes nothing, and --for picks the tools.
 */
class CodingSkillsTest {
    final OoaCli cli = OoaCli.full();
    static final List<String> SKILLS = List.of("ooa-build-agent", "ooa-check-agent", "ooa-run-agent", "ooa-check-in");

    Object[] ooa(String... args) {
        String[] out = new String[1];
        int code = OoaCliTest.capture(() -> cli.execute(args), out);
        return new Object[] { code, out[0] };
    }

    /** Every file under the folder with its bytes, to see that a second run changes nothing. */
    static Map<String, String> snapshot(Path dir) throws Exception {
        Map<String, String> m = new TreeMap<>();
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.filter(Files::isRegularFile).toList())
                m.put(dir.relativize(p).toString().replace('\\', '/'), Files.readString(p, StandardCharsets.UTF_8) + "@" + Files.getLastModifiedTime(p).toMillis());
        }
        return m;
    }

    @SuppressWarnings("unchecked")
    @Test void installsIntoAnEmptyFolderAndASecondRunChangesNothing() throws Exception {
        Path dir = Files.createTempDirectory("ooa-skills-empty");
        Object[] r = ooa("coding-skills", "install", "--dir", dir.toString());
        assertEquals(0, r[0], String.valueOf(r[1]));
        for (String s : SKILLS) {
            String text = Files.readString(dir.resolve(".claude/skills/" + s + "/SKILL.md"));
            assertTrue(text.startsWith("---\nname: " + s + "\ndescription: \""), text);
            assertTrue(text.contains("\n---\n\n# "), "front matter, then the skill's text");
        }
        assertTrue(Files.readString(dir.resolve(".claude/skills/ooa-check-agent/SKILL.md")).contains("ooa validate --json"));
        assertTrue(Files.readString(dir.resolve(".claude/skills/ooa-check-agent/SKILL.md")).contains("ooa repo analyze"));
        assertTrue(Files.readString(dir.resolve(".claude/skills/ooa-run-agent/SKILL.md")).contains("OOA_SECRET_"));
        assertTrue(Files.readString(dir.resolve(".claude/skills/ooa-check-in/SKILL.md")).contains("ooa repo checkin"));
        assertEquals(CodingSkills.schema(), Files.readString(dir.resolve(".ooa/flow.v1.json")), "the installation's own flow schema");
        assertTrue(JsonLite.parse(Files.readString(dir.resolve(".ooa/flow.v1.json"))) instanceof Map);
        String agents = Files.readString(dir.resolve("AGENTS.md"));
        assertTrue(agents.startsWith(CodingSkills.BEGIN) && agents.strip().endsWith(CodingSkills.END), agents);
        for (String s : SKILLS) assertTrue(agents.contains("### " + s), s);
        // plain guidance: no other products named, nothing that looks like a key
        String all = String.join("\n", snapshot(dir).values());
        for (String banned : List.of("UiPath", "Automation Anywhere", "Blue Prism", "Power Automate", "Copilot", "ooak_"))
            assertFalse(all.contains(banned), banned);
        assertTrue(String.valueOf(r[1]).contains("created") && String.valueOf(r[1]).contains("AGENTS.md"), String.valueOf(r[1]));

        Map<String, String> before = snapshot(dir);
        Thread.sleep(20);
        Object[] again = ooa("coding-skills", "install", "--dir", dir.toString(), "--json");
        assertEquals(0, again[0], String.valueOf(again[1]));
        assertEquals(before, snapshot(dir), "a second run writes nothing");
        String line = String.valueOf(again[1]).lines().filter(l -> l.startsWith("{")).reduce((a, b) -> b).orElseThrow();
        for (Object f : (List<Object>) ((Map<String, Object>) JsonLite.parse(line)).get("files"))
            assertEquals("unchanged", ((Map<String, Object>) f).get("change"), String.valueOf(f));
    }

    @Test void keepsTheOwnersAgentsMdText() throws Exception {
        Path dir = Files.createTempDirectory("ooa-skills-own");
        String own = "# AGENTS.md\r\n\r\nOur team's rules: name agents as Verb Noun.\r\n";
        Files.writeString(dir.resolve("AGENTS.md"), own);
        assertEquals(0, ooa("coding-skills", "install", "--dir", dir.toString(), "--for", "codex")[0]);
        String after = Files.readString(dir.resolve("AGENTS.md"));
        assertTrue(after.startsWith(own), "the owner's text stays first, as it was");
        assertTrue(after.contains(CodingSkills.BEGIN) && after.contains(CodingSkills.END));
        assertFalse(after.replace("\r\n", "").contains("\n"), "the file's own line endings (CRLF) are kept");
        assertFalse(Files.exists(dir.resolve(".claude")), "--for codex writes no Claude Code skills");
        assertTrue(Files.exists(dir.resolve(".ooa/flow.v1.json")));

        // the owner adds text after the block and changes text inside it: the next run puts the block back, keeps the rest
        String edited = after.replace("### ooa-run-agent", "### changed by hand") + "\r\nMore of our own notes.\r\n";
        Files.writeString(dir.resolve("AGENTS.md"), edited);
        Object[] r = ooa("coding-skills", "install", "--dir", dir.toString(), "--for", "codex");
        assertTrue(String.valueOf(r[1]).contains("updated"), String.valueOf(r[1]));
        String fixed = Files.readString(dir.resolve("AGENTS.md"));
        assertTrue(fixed.startsWith(own) && fixed.endsWith("\r\nMore of our own notes.\r\n"), fixed);
        assertTrue(fixed.contains("### ooa-run-agent") && !fixed.contains("changed by hand"));
        Map<String, String> before = snapshot(dir);
        Thread.sleep(20);
        assertEquals(0, ooa("coding-skills", "install", "--dir", dir.toString(), "--for", "codex")[0]);
        assertEquals(before, snapshot(dir), "running it twice changes nothing");

        // --for claude: the skills only; AGENTS.md is left alone
        Path other = Files.createTempDirectory("ooa-skills-claude");
        assertEquals(0, ooa("coding-skills", "install", "--dir", other.toString(), "--for", "claude")[0]);
        assertTrue(Files.exists(other.resolve(".claude/skills/ooa-build-agent/SKILL.md")));
        assertFalse(Files.exists(other.resolve("AGENTS.md")));
        // wrong use
        assertEquals(1, ooa("coding-skills", "install", "--dir", other.toString(), "--for", "somethingelse")[0]);
        assertEquals(1, ooa("coding-skills", "install", "--dir", other.resolve("missing").toString())[0]);
    }
}
