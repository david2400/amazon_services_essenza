package com.essenza.aws.modules.amazonS3.domain.dto.managed_document;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Lo que el cliente necesita para subir directo a S3: hacer {@code PUT url} con exactamente estas
 * {@code headers} y el archivo como cuerpo, y luego llamar a {@code POST /v2/documents/uploads/{uploadId}/complete}.
 */
public record UploadTicketDto(String uploadId,
                              String method,
                              String url,
                              Map<String, List<String>> headers,
                              Instant expiresAt,
                              MultipartTicketDto multipart) {

    /** Carga con un solo PUT ({@code multipart} vacío). */
    public UploadTicketDto(String uploadId, String method, String url, Map<String, List<String>> headers, Instant expiresAt) {
        this(uploadId, method, url, headers, expiresAt, null);
    }
}
