package com.essenza.aws.modules.amazonS3.domain.model;

/**
 * Una versión ya subida: apunta a la referencia de archivo ({@code amazon_s3_files}) que la
 * contiene, y por ella al objeto físico deduplicado.
 */
public record NewDocumentVersion(Long fileId,
                                 String originalName,
                                 String mimeType,
                                 Long sizeBytes,
                                 String sha256,
                                 VersionStatus status,
                                 String publicUrl) {

    /** Versión privada lista para descargar (subida a través del servicio o sin antivirus). */
    public NewDocumentVersion(Long fileId, String originalName, String mimeType, Long sizeBytes, String sha256) {
        this(fileId, originalName, mimeType, sizeBytes, sha256, VersionStatus.AVAILABLE, null);
    }

    /** Versión privada con estado explícito. */
    public NewDocumentVersion(Long fileId, String originalName, String mimeType, Long sizeBytes, String sha256,
                              VersionStatus status) {
        this(fileId, originalName, mimeType, sizeBytes, sha256, status, null);
    }
}
