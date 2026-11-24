package com.essenza.aws.modules.amazonS3.domain.dto.managed_document;

import com.essenza.aws.modules.amazonS3.domain.model.DocumentStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Map;

/**
 * Documento gestionado (API v2). El consumidor solo guarda {@code id}: nombre, tamaño, tipo y
 * versiones se consultan aquí, y el contenido se pide con una URL temporal.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ManagedDocumentDto {

    /** Identificador público (UUID): no enumerable. */
    private String id;
    private Long bucketAwsId;
    private Integer documentTypeId;
    private String businessEntity;
    private String businessId;
    private DocumentStatus status;
    private Integer currentVersion;
    private DocumentVersionDto version;
    private Map<String, String> metadata;
    private Instant expiresAt;
    private boolean legalHold;
    private Integer createdBy;
    private Instant createdAt;
    private Instant updatedAt;
}
