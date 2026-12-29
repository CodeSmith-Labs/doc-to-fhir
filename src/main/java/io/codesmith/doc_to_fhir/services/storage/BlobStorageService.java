package io.codesmith.doc_to_fhir.services.storage;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

public interface BlobStorageService {

    String putPdf(String tenantId, UUID jobId, String filename, Path pdfFile, String contentType) throws IOException;

    String putPagePng(String tenantId, UUID jobId, int pageNumber, byte[] pngBytes) throws IOException;

    void downloadToFile(String objectKey, Path destination) throws IOException;

    byte[] getObjectBytes(String objectKey) throws IOException;

    void deleteObject(String objectKey);
}
