package com.essenza.aws.modules.amazonS3.domain.model;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * URL prefirmada para subir directo a S3 con PUT. El cliente DEBE enviar exactamente las
 * cabeceras de {@code headers} (tipo, checksum, cifrado): forman parte de la firma.
 */
public record PresignedUpload(String url, Map<String, List<String>> headers, Instant expiresAt) {
}
