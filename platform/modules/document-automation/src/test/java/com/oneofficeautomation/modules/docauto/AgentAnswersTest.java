package com.oneofficeautomation.modules.docauto;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** What an agent gets for a document (Document Automation test, 28 Nov 2026): a batch's parts, a part's batch, why it failed. */
class AgentAnswersTest {

    @Test void aMixedBatchListsItsDocuments() {
        Map<String, Object> batch = new LinkedHashMap<>(Map.of("id", "b1", "status", "split", "flowId", "mail", "file_name", "post.pdf",
                "children", List.of(Map.of("id", "p1", "status", "validation", "doctype_id", "invoice", "file_name", "post_1-invoice.pdf"),
                        Map.of("id", "p2", "status", "success", "doctype_id", "receipt", "file_name", "post_2-receipt.pdf"))));
        Map<String, Object> out = DocFlowProxy.result(batch);
        assertEquals("split", out.get("status"));
        assertEquals(List.of(Map.of("document_id", "p1", "status", "validation", "doc_type", "invoice", "file_name", "post_1-invoice.pdf"),
                Map.of("document_id", "p2", "status", "success", "doc_type", "receipt", "file_name", "post_2-receipt.pdf")), out.get("parts"));
    }

    @Test void aPartSaysWhichBatchItCameFromAndADocumentHasNoParts() {
        Map<String, Object> part = new LinkedHashMap<>(Map.of("id", "p1", "status", "success", "doctype_id", "invoice", "batch_id", "b1",
                "fields", Map.of("invoice_number", "INV-1")));
        Map<String, Object> out = DocFlowProxy.result(part);
        assertEquals("b1", out.get("batch_id"));
        assertNull(out.get("parts"));
        assertEquals(Map.of("invoice_number", "INV-1"), out.get("fields"));
    }

    @Test void whyADocumentFailedInPlainWords() {
        assertEquals(" (Failed to load document (PDFium: Incorrect password error).)",
                DocFlowProxy.failure(Map.of("code", "INTERNAL", "message", "Failed to load document (PDFium: Incorrect password error).")));
        assertEquals(" (broken file)", DocFlowProxy.failure("broken file"));
        assertEquals("", DocFlowProxy.failure(null));
        assertTrue(DocFlowProxy.CALLBACK_MISSING.contains("DOCAUTO_PLATFORM_URL"));
    }
}
