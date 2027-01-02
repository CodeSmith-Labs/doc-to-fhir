package io.codesmith.doc_to_fhir.utils;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class PdfImageRendererPreflightTest {

    @Test
    void enforcesMaxPageCapAndReusesOpenDocument(@TempDir Path tempDir) throws Exception {
        Path pdf = tempDir.resolve("three-pages.pdf");
        try (PDDocument doc = new PDDocument()) {
            doc.addPage(new PDPage());
            doc.addPage(new PDPage());
            doc.addPage(new PDPage());
            doc.save(pdf.toFile());
        }

        assertEquals(3, PdfImageRenderer.preflight(pdf, 5));
        assertThrows(IOException.class, () -> PdfImageRenderer.preflight(pdf, 2));

        try (PDDocument open = org.apache.pdfbox.Loader.loadPDF(pdf.toFile())) {
            byte[] png = PdfImageRenderer.renderPageAsPngBytes(open, 2);
            assertTrue(png.length > 8);
            assertEquals((byte) 0x89, png[0]);
            assertEquals((byte) 'P', png[1]);
        }
    }
}
