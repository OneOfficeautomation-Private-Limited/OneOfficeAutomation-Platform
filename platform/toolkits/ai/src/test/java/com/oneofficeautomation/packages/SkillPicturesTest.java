package com.oneofficeautomation.packages;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** B29 (21 Dec 2026): a Prompt Skill's "image" inputs are sent with the prompt as pictures. */
class SkillPicturesTest {
    @Test @SuppressWarnings("unchecked")
    void imageInputsBecomePicturePartsOfTheMessage() throws Exception {
        Path png = Files.createTempFile("photo", ".png");
        Files.write(png, new byte[] {(byte) 0x89, 'P', 'N', 'G'});
        Map<String, Object> skill = Map.of("inputs", List.of(Map.of("name", "photo", "type", "image"), Map.of("name", "note", "type", "text")));
        assertEquals("Describe it", AiSkillsPackage.withPictures(skill, Map.of("note", "x"), "Describe it"), "no picture: the prompt alone");
        Object content = AiSkillsPackage.withPictures(skill, Map.of("photo", png.toString(), "note", "x"), "Describe it");
        List<Map<String, Object>> parts = (List<Map<String, Object>>) content;
        assertEquals(Map.of("type", "text", "text", "Describe it"), parts.get(0));
        assertEquals("image", parts.get(1).get("type"));
        assertEquals("image/png", parts.get(1).get("media_type"));
        Path txt = Files.createTempFile("notes", ".txt");
        assertThrows(com.oneofficeautomation.sdk.ActionException.class, () -> AiSkillsPackage.withPictures(skill, Map.of("photo", txt.toString()), "p"), "only pictures");
    }
}
