package com.essenza.aws.modules.amazonS3.domain.model;

import java.time.Instant;
import java.util.Map;

/** Carga directa en curso. {@code id} es el uploadId público. */
public record UploadSession(String id,
                            Long bucketAwsId,
                            String documentId,
                            Integer documentTypeId,
                            String businessEntity,
                            String businessId,
                            Map<String, String> metadata,
                            String objectKey,
                            String originalName,
                            String declaredContentType,
                            Long sizeBytes,
                            String sha256,
                            String status,
                            Instant expiresAt,
                            String resultDocumentId) {

    public static final String PENDING = "PENDING";
    /** Una petición de "complete" la reclamó y la está verificando. */
    public static final String PROCESSING = "PROCESSING";
    public static final String COMPLETED = "COMPLETED";
    public static final String REJECTED = "REJECTED";
    public static final String EXPIRED = "EXPIRED";
}
