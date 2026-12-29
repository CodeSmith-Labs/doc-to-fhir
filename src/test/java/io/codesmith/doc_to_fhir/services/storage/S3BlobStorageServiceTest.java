package io.codesmith.doc_to_fhir.services.storage;

import io.codesmith.doc_to_fhir.config.StorageProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class S3BlobStorageServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void uploadsPdfAndPngWithAes256SseAndConfiguresLifecycle() throws Exception {
        StorageProperties props = new StorageProperties();
        props.setBucket("test-bucket");
        props.setLifecycleExpirationDays(14);
        props.setAutoConfigureLifecycle(true);

        S3Client s3 = mock(S3Client.class);
        S3BlobStorageService service = new S3BlobStorageService(props, s3);

        service.initBucketLifecycle();
        ArgumentCaptor<PutBucketLifecycleConfigurationRequest> lcCaptor =
                ArgumentCaptor.forClass(PutBucketLifecycleConfigurationRequest.class);
        verify(s3).putBucketLifecycleConfiguration(lcCaptor.capture());
        assertEquals(14, lcCaptor.getValue().lifecycleConfiguration().rules().getFirst().expiration().days());

        UUID jobId = UUID.randomUUID();
        Path pdf = tempDir.resolve("doc.pdf");
        Files.writeString(pdf, "%PDF-1.4\ntest", StandardCharsets.UTF_8);

        String pdfKey = service.putPdf("t1", jobId, "my lab.pdf", pdf, "application/pdf");
        String pngKey = service.putPagePng("t1", jobId, 2, new byte[]{1, 2, 3});

        ArgumentCaptor<PutObjectRequest> putCaptor = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3, times(2)).putObject(putCaptor.capture(), any(RequestBody.class));
        assertTrue(putCaptor.getAllValues().stream().allMatch(r -> r.serverSideEncryption() == ServerSideEncryption.AES256));
        assertEquals("tenants/t1/jobs/" + jobId + "/source/my_lab.pdf", pdfKey);
        assertEquals("tenants/t1/jobs/" + jobId + "/pages/page-0002.png", pngKey);
    }
}
