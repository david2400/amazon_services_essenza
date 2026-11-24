package com.essenza.documentos.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;
import java.util.Map;

/**
 * Documento gestionado. {@code status}: PENDING_SCAN, AVAILABLE, REJECTED, DELETED, PURGED.
 * {@code version} es la versión vigente.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record Documento(String id,
                        Long bucketAwsId,
                        Integer documentTypeId,
                        String businessEntity,
                        String businessId,
                        String status,
                        Integer currentVersion,
                        VersionDocumento version,
                        Map<String, String> metadata,
                        Instant expiresAt,
                        boolean legalHold,
                        Instant createdAt,
                        Instant updatedAt) {

    public boolean disponible() {
        return "AVAILABLE".equals(status);
    }
}
