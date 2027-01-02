package io.codesmith.doc_to_fhir.services.storage;

import io.codesmith.doc_to_fhir.config.StorageProperties;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.*;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

@Service
@ConditionalOnProperty(name = "doc-to-fhir.storage.type", havingValue = "s3", matchIfMissing = true)
@Slf4j
public class S3BlobStorageService implements BlobStorageService {

    private final StorageProperties properties;
    private final S3Client s3Client;

    @Autowired
    public S3BlobStorageService(StorageProperties properties) {
        this.properties = properties;
        this.s3Client = buildClient(properties);
    }

    S3BlobStorageService(StorageProperties properties, S3Client s3Client) {
        this.properties = properties;
        this.s3Client = s3Client;
    }

    private static S3Client buildClient(StorageProperties props) {
        S3ClientBuilder builder = S3Client.builder()
                .region(Region.of(props.getRegion()))
                .serviceConfiguration(S3Configuration.builder()
                        .pathStyleAccessEnabled(props.isPathStyleAccess())
                        .build());

        if (props.getEndpoint() != null && !props.getEndpoint().isBlank()) {
            builder.endpointOverride(URI.create(props.getEndpoint().trim()));
        }

        if (props.getAccessKey() != null && !props.getAccessKey().isBlank()
                && props.getSecretKey() != null && !props.getSecretKey().isBlank()) {
            builder.credentialsProvider(StaticCredentialsProvider.create(
                    AwsBasicCredentials.create(props.getAccessKey(), props.getSecretKey())));
        } else {
            builder.credentialsProvider(DefaultCredentialsProvider.builder().build());
        }
        return builder.build();
    }

    @PostConstruct
    void initBucketLifecycle() {
        if (!properties.isAutoConfigureLifecycle()) {
            return;
        }
        try {
            ensureBucketExists();
            LifecycleRule expirationRule = LifecycleRule.builder()
                    .id("doc-to-fhir-expiration")
                    .status(ExpirationStatus.ENABLED)
                    .filter(LifecycleRuleFilter.builder().prefix("tenants/").build())
                    .expiration(LifecycleExpiration.builder()
                            .days(properties.getLifecycleExpirationDays())
                            .build())
                    .build();

            s3Client.putBucketLifecycleConfiguration(PutBucketLifecycleConfigurationRequest.builder()
                    .bucket(properties.getBucket())
                    .lifecycleConfiguration(BucketLifecycleConfiguration.builder()
                            .rules(expirationRule)
                            .build())
                    .build());
            log.info("Configured S3 lifecycle expiration ({} days) on bucket {}",
                    properties.getLifecycleExpirationDays(), properties.getBucket());
        } catch (Exception ex) {
            log.warn("Could not auto-configure S3 bucket/lifecycle on '{}' (will retry on upload): {}",
                    properties.getBucket(), ex.getMessage());
        }
    }

    private void ensureBucketExists() {
        try {
            s3Client.headBucket(HeadBucketRequest.builder().bucket(properties.getBucket()).build());
        } catch (NoSuchBucketException ex) {
            s3Client.createBucket(CreateBucketRequest.builder().bucket(properties.getBucket()).build());
            log.info("Created S3 bucket '{}'", properties.getBucket());
        }
    }

    @Override
    public String putPdf(String tenantId, UUID jobId, String filename, Path pdfFile, String contentType) {
        String safeName = sanitizeFilename(filename);
        String key = "tenants/%s/jobs/%s/source/%s".formatted(tenantId, jobId, safeName);
        PutObjectRequest request = PutObjectRequest.builder()
                .bucket(properties.getBucket())
                .key(key)
                .contentType(contentType == null || contentType.isBlank() ? "application/pdf" : contentType)
                .serverSideEncryption(ServerSideEncryption.AES256)
                .build();
        s3Client.putObject(request, RequestBody.fromFile(pdfFile));
        return key;
    }

    @Override
    public String putPagePng(String tenantId, UUID jobId, int pageNumber, byte[] pngBytes) {
        String key = "tenants/%s/jobs/%s/pages/page-%04d.png".formatted(tenantId, jobId, pageNumber);
        PutObjectRequest request = PutObjectRequest.builder()
                .bucket(properties.getBucket())
                .key(key)
                .contentType("image/png")
                .serverSideEncryption(ServerSideEncryption.AES256)
                .build();
        s3Client.putObject(request, RequestBody.fromBytes(pngBytes));
        return key;
    }

    @Override
    public void downloadToFile(String objectKey, Path destination) throws IOException {
        GetObjectRequest request = GetObjectRequest.builder()
                .bucket(properties.getBucket())
                .key(objectKey)
                .build();
        try (ResponseInputStream<GetObjectResponse> in = s3Client.getObject(request)) {
            Files.copy(in, destination, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    @Override
    public byte[] getObjectBytes(String objectKey) throws IOException {
        GetObjectRequest request = GetObjectRequest.builder()
                .bucket(properties.getBucket())
                .key(objectKey)
                .build();
        try (ResponseInputStream<GetObjectResponse> in = s3Client.getObject(request)) {
            return in.readAllBytes();
        }
    }

    @Override
    public void deleteObject(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            return;
        }
        try {
            s3Client.deleteObject(DeleteObjectRequest.builder()
                    .bucket(properties.getBucket())
                    .key(objectKey)
                    .build());
        } catch (Exception ex) {
            log.warn("Failed to delete S3 object {}: {}", objectKey, ex.getMessage());
        }
    }

    private String sanitizeFilename(String filename) {
        if (filename == null || filename.isBlank()) {
            return "document.pdf";
        }
        return filename.replaceAll("[^A-Za-z0-9._-]", "_");
    }
}
