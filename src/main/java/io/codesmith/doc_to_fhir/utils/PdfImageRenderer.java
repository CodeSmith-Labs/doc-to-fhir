package io.codesmith.doc_to_fhir.utils;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Iterator;

/**
 * Author: subramanyamadimulam
 * Date: 23/12/26
 */

public class PdfImageRenderer {

    private static final float DEFAULT_DPI = 180f;
    private static final float JPEG_QUALITY = 0.85f;

    /**
     * Renders a single 1-based page from a PDF into a Spring Resource (JPEG).
     */
    public static Resource renderPageAsResource(byte[] pdfBytes, int pageNumber) throws IOException {
        byte[] jpegBytes = renderPageAsJpeg(pdfBytes, pageNumber, DEFAULT_DPI, JPEG_QUALITY);
        return new ByteArrayResource(jpegBytes) {
            @Override
            public String getFilename() {
                return "page-" + pageNumber + ".jpg";
            }
        };
    }

    /**
     * Renders a single 1-based page from a PDF into JPEG bytes.
     */
    public static byte[] renderPageAsJpeg(byte[] pdfBytes, int pageNumber, float dpi, float quality)
            throws IOException {
        try (PDDocument document = Loader.loadPDF(pdfBytes)) {
            int pageIndex = pageNumber - 1;
            if (pageIndex < 0 || pageIndex >= document.getNumberOfPages()) {
                throw new IllegalArgumentException(
                        "Invalid pageNumber %d for PDF with %d pages"
                                .formatted(pageNumber, document.getNumberOfPages()));
            }

            PDFRenderer renderer = new PDFRenderer(document);
            // Use RGB (not ARGB) because JPEG does not support an alpha channel
            BufferedImage image = renderer.renderImageWithDPI(pageIndex, dpi, ImageType.RGB);
            return encodeJpeg(image, quality);
        }
    }

    /**
     * Validates a PDF before processing: rejects encrypted/empty PDFs and enforces a page-count cap.
     * Returns the verified page count.
     */
    public static int preflight(Path pdfFile, int maxPages) throws IOException {
        try (PDDocument document = Loader.loadPDF(pdfFile.toFile())) {
            if (document.isEncrypted()) {
                throw new IOException("PDF is password-protected or encrypted.");
            }
            int pages = document.getNumberOfPages();
            if (pages <= 0) {
                throw new IOException("PDF contains no pages.");
            }
            if (maxPages > 0 && pages > maxPages) {
                throw new IOException("PDF exceeds maximum allowed page count (%d > %d)."
                        .formatted(pages, maxPages));
            }
            return pages;
        }
    }

    /**
     * Renders a single 1-based page from an already-open PDDocument into PNG bytes.
     * Callers must synchronize access if multiple threads share the same PDDocument.
     */
    public static byte[] renderPageAsPngBytes(PDDocument document, int pageNumber) throws IOException {
        int pageIndex = pageNumber - 1;
        if (pageIndex < 0 || pageIndex >= document.getNumberOfPages()) {
            throw new IllegalArgumentException(
                    "Invalid pageNumber %d for PDF with %d pages"
                            .formatted(pageNumber, document.getNumberOfPages()));
        }
        PDFRenderer renderer = new PDFRenderer(document);
        BufferedImage image = renderer.renderImageWithDPI(pageIndex, DEFAULT_DPI, ImageType.RGB);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(image, "png", baos);
        return baos.toByteArray();
    }

    /**
     * Renders a single 1-based page from a PDF file on disk into PNG bytes.
     */
    public static byte[] renderPageAsPngBytes(Path pdfFile, int pageNumber) throws IOException {
        try (PDDocument document = Loader.loadPDF(pdfFile.toFile())) {
            return renderPageAsPngBytes(document, pageNumber);
        }
    }

    public static int getPageCount(byte[] pdfBytes) throws IOException {
        try (PDDocument document = Loader.loadPDF(pdfBytes)) {
            return document.getNumberOfPages();
        }
    }

    public static int getPageCount(Path pdfFile) throws IOException {
        try (PDDocument document = Loader.loadPDF(pdfFile.toFile())) {
            return document.getNumberOfPages();
        }
    }

    private static byte[] encodeJpeg(BufferedImage image, float quality) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) {
            throw new IllegalStateException("No JPEG ImageWriter available");
        }
        ImageWriter writer = writers.next();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(baos)) {
            writer.setOutput(ios);
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(quality);
            }
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
        return baos.toByteArray();
    }
}
