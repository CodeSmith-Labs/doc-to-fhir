package io.codesmith.doc_to_fhir.services.storage;

import io.codesmith.doc_to_fhir.config.StorageProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class LocalEncryptedBlobStorageServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void encryptsAndDecryptsPdfAndPngAtRestWithAes256Gcm() throws Exception {
        StorageProperties props = new StorageProperties();
        props.setType("local");
        props.setLocalRootDir(tempDir.resolve("blobs").toString());
        props.setLocalAesKeyBase64(Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8)));

        LocalEncryptedBlobStorageService storage = new LocalEncryptedBlobStorageService(props);
        UUID jobId = UUID.randomUUID();
        byte[] pdfBytes = "%PDF-1.4\nsecret clinical content".getBytes(StandardCharsets.UTF_8);
        Path srcPdf = tempDir.resolve("input.pdf");
        Files.write(srcPdf, pdfBytes);

        String pdfKey = storage.putPdf("tenant-1", jobId, "report.pdf", srcPdf, "application/pdf");
        byte[] onDisk = Files.readAllBytes(tempDir.resolve("blobs").resolve(pdfKey));
        assertFalse(java.util.Arrays.equals(pdfBytes, onDisk));

        Path downloaded = tempDir.resolve("out.pdf");
        storage.downloadToFile(pdfKey, downloaded);
        assertArrayEquals(pdfBytes, Files.readAllBytes(downloaded));

        byte[] pngBytes = new byte[]{1, 2, 3, 4, 5, 6};
        String pngKey = storage.putPagePng("tenant-1", jobId, 1, pngBytes);
        assertArrayEquals(pngBytes, storage.getObjectBytes(pngKey));

        storage.deleteObject(pngKey);
        assertFalse(Files.exists(tempDir.resolve("blobs").resolve(pngKey)));
    }

    @Test
    void rejectsPathTraversalKeys() throws Exception {
        StorageProperties props = new StorageProperties();
        props.setLocalRootDir(tempDir.resolve("blobs").toString());
        LocalEncryptedBlobStorageService storage = new LocalEncryptedBlobStorageService(props);
        assertThrows(IllegalArgumentException.class, () -> storage.getObjectBytes("../outside.pdf"));
    }
}
