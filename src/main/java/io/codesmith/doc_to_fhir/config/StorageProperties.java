package io.codesmith.doc_to_fhir.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "doc-to-fhir.storage")
@Getter
@Setter
public class StorageProperties {
    private String type = "s3";
    private String bucket = "doc-to-fhir-artifacts";
    private String region = "us-east-1";
    private String endpoint = "";
    private String accessKey = "";
    private String secretKey = "";
    private boolean pathStyleAccess = true;
    private int lifecycleExpirationDays = 30;
    private boolean autoConfigureLifecycle = true;
    private String localRootDir = "./data/blobs";
    private String localAesKeyBase64 = "";
}
