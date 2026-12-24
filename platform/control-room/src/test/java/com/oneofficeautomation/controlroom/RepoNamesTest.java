package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.repository.RepoNames;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** RU-080: a refused agent path says which character the repository does not take. */
class RepoNamesTest {

    @Test void namesTheRefusedCharacters() {
        assertNull(RepoNames.problem("Finance/Invoice approval (v2).flow.json"));
        assertTrue(RepoNames.problem("Support/Order desk's knowledge base.flow.json").contains("' (apostrophe)"));
        String two = RepoNames.problem("A&B/Sales, north.flow.json");
        assertTrue(two.contains("& (ampersand)") && two.contains(", (comma)"), two);
        assertTrue(RepoNames.problem("Finance/x.txt").contains(".flow.json"));
        assertTrue(RepoNames.problem("a/b/c/d/e/f/g/h/i/j.flow.json").contains("8 deep"));
        assertTrue(RepoNames.problem("Finance//x.flow.json").contains("empty"));
        assertTrue(RepoNames.problem("Finance/x\u202Egnp.flow.json").startsWith("The repository does not take"), "a hidden character that turns the text around");
    }

    @Test void takesLettersAndDigitsOfAnyLanguage() {
        for (String p : new String[] { "Büro/Prüfung.flow.json", "総務部/請求書 2026.flow.json", "المالية/فواتير.flow.json", "वित्त/चालान.flow.json", "Đơn hàng/x.process.json", "𠮷野/x.form.json" })
            assertNull(RepoNames.problem(p), p);
        assertEquals("Bu\u0308ro".length() - 1, RepoNames.composed("Bu\u0308ro").length(), "an accent typed as its own character joins its letter");
        assertEquals("Invoice_check", RepoNames.idFrom("Invoice check"));
        String a = RepoNames.idFrom("請求書"), b = RepoNames.idFrom("注文書");
        assertNotEquals(a, b, "two names without English letters get ids of their own");
        assertTrue(a.matches("[A-Za-z0-9_.-]+") && b.matches("[A-Za-z0-9_.-]+"), a + " " + b);
        assertEquals("attachment; filename=\"a.csv\"", RepoNames.attachment("a.csv"));
        assertEquals("attachment; filename=\"B_ro.csv\"; filename*=UTF-8''B%C3%BCro.csv", RepoNames.attachment("Büro.csv"));
    }

    @Test void refusesNewNamesAComputerCannotKeep() {
        for (String bad : new String[] { "CON", "nul", "Com1.flow.json", "aux .x", ".hidden", "name.", "x".repeat(81) }) assertNotNull(RepoNames.newNameProblem(bad, 80), bad);
        for (String good : new String[] { "Console", "CON 2", "Nullable.flow.json", "Common", "v1.2", "x".repeat(80) }) assertNull(RepoNames.newNameProblem(good, 80), good);
    }

    @Test void saysWhichTextIsTooLong() {
        assertEquals("The display name is too long to save: at most 200 characters fit", Db.tooLong("Value too long for column \"DISPLAY_NAME CHARACTER VARYING(200)\": \"'xx' (300)\"").getMessage());
        assertEquals("The description is too long to save", Db.tooLong("String or binary data would be truncated in table 'ooa.dbo.roles', column 'description'. Truncated value: 'dd'.").getMessage());
        assertEquals("Some of the text is too long to save", Db.tooLong("value too long for type character varying(200)").getMessage());
    }

    @Test void foldersAndAgentsInAnyLanguageLiveLikeOthers() throws Exception {
        Path data = Files.createTempDirectory("ooa-repo-names");
        Db db = Db.embedded(data);
        try {
            ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
            ControlRoom.User admin = RepositoryLifecycleTest.boot(cr);
            cr.folders.create(admin, "Büro/総務部", "", null);
            cr.checkin(admin, "Büro/総務部/請求書.flow.json", RepositoryLifecycleTest.flow("a1"), "v1", true, null);
            OoaException e = assertThrows(OoaException.class, () -> cr.checkin(admin, "Bu\u0308ro/総務部/請求書.flow.json", RepositoryLifecycleTest.flow("a1"), "v2", true, null));
            assertEquals("CR.NOT_CHECKED_OUT", e.code(), "the other way to type the accent finds the same agent");
            assertEquals(1, db.query("SELECT path FROM bots").size(), "one agent, not two");
            assertEquals("Büro/総務部/請求書.flow.json", db.one("SELECT path FROM bots").get("path"));
        } finally { db.close(); }
    }

    @Test void checkInRefusalNamesTheApostrophe() throws Exception {
        Path data = Files.createTempDirectory("ooa-repo-names");
        Db db = Db.embedded(data);
        try {
            ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
            ControlRoom.User admin = RepositoryLifecycleTest.boot(cr);
            OoaException e = assertThrows(OoaException.class, () ->
                    cr.checkin(admin, "Support/Order desk's knowledge base.flow.json", RepositoryLifecycleTest.flow("kb"), "v1", true, null));
            assertEquals("CR.BAD_PATH", e.code());
            assertTrue(e.getMessage().contains("apostrophe"), e.getMessage());
        } finally { db.close(); }
    }
}
