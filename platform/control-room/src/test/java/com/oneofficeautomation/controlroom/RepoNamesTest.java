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
        assertTrue(RepoNames.problem("Café/x.flow.json").contains("'é'"));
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
