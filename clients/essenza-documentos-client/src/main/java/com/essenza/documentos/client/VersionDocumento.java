package com.essenza.documentos.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;

/**
 * Una versión de un documento. {@code publicUrl} solo viene en documentos públicos (p. ej. imágenes
 * de correo): es permanente y se puede pegar en un HTML. Los privados se descargan con
 * {@link DocumentosClient#urlDescarga}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record VersionDocumento(Integer versionNo,
                               String originalName,
                               String mimeType,
                               Long sizeBytes,
                               String sha256,
                               String status,
                               String publicUrl,
                               Instant createdAt) {
}
