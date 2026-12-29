package io.codesmith.doc_to_fhir.services.storage;

import io.codesmith.doc_to_fhir.config.StorageProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

/**
 * Local disk fallback encrypted at rest with AES-256-GCM (useful when MinIO/S3 is not running).
 */
@Service
@ConditionalOnProperty(name = "doc-to-fhir.storage.type", havingValue = "local")
@Slf4j
public class LocalEncryptedBlobStorageService implements BlobStorageService {

    private static final int GCM_IV_LENGTH = 12;
    private static final int GCM_TAG_BITS = 128;

    private final Path rootDir;
    private final SecretKey secretKey;
    private final SecureRandom secureRandom = new SecureRandom();

    public LocalEncryptedBlobStorageService(StorageProperties properties) throws IOException {
        this.rootDir = Path.of(properties.getLocalRootDir()).toAbsolutePath().normalize();
        Files.createDirectories(this.rootDir);
        this.secretKey = loadOrGenerateKey(properties.getLocalAesKeyBase64());
    }

    private SecretKey loadOrGenerateKey(String keyBase64) {
        if (keyBase64 != null && !keyBase64.isBlank()) {
            byte[] raw = Base64.getDecoder().decode(keyBase64.trim());
            if (raw.length != 32) {
                throw new IllegalArgumentException("local-aes-key-base64 must decode to exactly 32 bytes for AES-256");
            }
            return new SecretKeySpec(raw, "AES");
        }
        try {
            log.warn("No doc-to-fhir.storage.local-aes-key-base64 configured; generating ephemeral AES-256 key (data will not survive restarts).");
            KeyGenerator gen = KeyGenerator.getInstance("AES");
            gen.init(256);
            return gen.generateKey();
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to initialize AES-256 key", ex);
        }
    }

    @Override
    public String putPdf(String tenantId, UUID jobId, String filename, Path pdfFile, String contentType) throws IOException {
        String safeName = (filename == null || filename.isBlank())
                ? "document.pdf"
                : filename.replaceAll("[^A-Za-z0-9._-]", "_");
        String key = "tenants/%s/jobs/%s/source/%s".formatted(tenantId, jobId, safeName);
        writeEncrypted(key, Files.readAllBytes(pdfFile));
        return key;
    }

    @Override
    public String putPagePng(String tenantId, UUID jobId, int pageNumber, byte[] pngBytes) throws IOException {
        String key = "tenants/%s/jobs/%s/pages/page-%04d.png".formatted(tenantId, jobId, pageNumber);
        writeEncrypted(key, pngBytes);
        return key;
    }

    @Override
    public void downloadToFile(String objectKey, Path destination) throws IOException {
        Files.write(destination, getObjectBytes(objectKey));
    }

    @Override
    public byte[] getObjectBytes(String objectKey) throws IOException {
        Path target = resolveSafe(objectKey);
        byte[] payload = Files.readAllBytes(target);
        if (payload.length <= GCM_IV_LENGTH) {
            throw new IOException("Corrupt encrypted object: " + objectKey);
        }
        byte[] iv = new byte[GCM_IV_LENGTH];
        System.arraycopy(payload, 0, iv, 0, GCM_IV_LENGTH);
        byte[] cipherText = new byte[payload.length - GCM_IV_LENGTH];
        System.arraycopy(payload, GCM_IV_LENGTH, cipherText, 0, cipherText.length);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, secretKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
            return cipher.doFinal(cipherText);
        } catch (Exception ex) {
            throw new IOException("Failed to decrypt object: " + objectKey, ex);
        }
    }

    @Override
    public void deleteObject(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            return;
        }
        try {
            Files.deleteIfExists(resolveSafe(objectKey));
        } catch (Exception ex) {
            log.warn("Failed to delete local blob {}: {}", objectKey, ex.getMessage());
        }
    }

    private void writeEncrypted(String objectKey, byte[] plain) throws IOException {
        Path target = resolveSafe(objectKey);
        Files.createDirectories(target.getParent());
        byte[] iv = new byte[GCM_IV_LENGTH];
        secureRandom.nextBytes(iv);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] cipherText = cipher.doFinal(plain);
            byte[] out = new byte[iv.length + cipherText.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(cipherText, 0, out, iv.length, cipherText.length);
            Files.write(target, out);
        } catch (Exception ex) {
            throw new IOException("Failed to encrypt object: " + objectKey, ex);
        }
    }

    private Path resolveSafe(String objectKey) {
        Path resolved = rootDir.resolve(objectKey).normalize();
        if (!resolved.startsWith(rootDir)) {
            throw new IllegalArgumentException("Invalid object key path traversal: " + objectKey);
        }
        return resolved;
    }
}
