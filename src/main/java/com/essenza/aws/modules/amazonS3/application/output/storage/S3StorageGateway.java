package com.essenza.aws.modules.amazonS3.application.output.storage;

import com.essenza.aws.modules.amazonS3.domain.model.PresignedPart;
import com.essenza.aws.modules.amazonS3.domain.model.PresignedUpload;
import com.essenza.aws.modules.amazonS3.domain.model.UploadedPart;
import com.essenza.aws.modules.amazonS3.domain.model.S3ObjectStream;
import com.essenza.aws.modules.amazonS3.domain.model.StoredObjectInfo;
import com.essenza.aws.modules.amazonS3.domain.model.StoredObjectSummary;
import com.essenza.aws.modules.amazonS3.domain.model.S3UploadResult;

import java.io.InputStream;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface S3StorageGateway {

    /**
     * @param sha256Hex SHA-256 del contenido en hexadecimal (opcional). Si se envía, S3 verifica
     *                  la integridad al recibir y rechaza la subida si los bytes llegaron alterados.
     */
    S3UploadResult upload(String bucket, String key, String contentType, InputStream content, long contentLength,
                          String sha256Hex);

    S3ObjectStream download(String bucket, String key);

    void delete(String bucket, String key);

    String createPresignedGetUrl(String bucket, String key, Duration ttl);

    /**
     * URL para subir directo a S3 con PUT. La firma fija el tipo, el tamaño, el checksum SHA-256 y,
     * si está configurado, el cifrado SSE-KMS: S3 rechaza un PUT que no los cumpla.
     */
    PresignedUpload presignPut(String bucket, String key, String contentType, long contentLength,
                               String sha256Hex, Duration ttl);

    /**
     * Inicia una carga por partes con el tipo, Cache-Control y cifrado SSE-KMS que correspondan.
     *
     * @return el UploadId de S3
     */
    String createMultipartUpload(String bucket, String key, String contentType);

    /** URLs para subir las partes 1..{@code partCount} con PUT (sin cabeceras firmadas extra). */
    List<PresignedPart> presignUploadParts(String bucket, String key, String uploadId, int partCount, Duration ttl);

    /** Une las partes en el objeto final. Las partes deben ir en orden ascendente. */
    void completeMultipartUpload(String bucket, String key, String uploadId, List<UploadedPart> parts);

    /** Descarta una carga por partes y sus partes ya subidas (no falla si ya no existe). */
    void abortMultipartUpload(String bucket, String key, String uploadId);

    /** SHA-256 (hex) del objeto, leyéndolo entero en streaming. Para cargas por partes. */
    String sha256Hex(String bucket, String key);

    /** Metadatos del objeto (HeadObject). Vacío si no existe. */
    Optional<StoredObjectInfo> head(String bucket, String key);

    /** Primeros {@code maxBytes} del objeto (GET con Range), para detectar su tipo real. */
    byte[] readPrefix(String bucket, String key, int maxBytes);

    /** Lista hasta {@code maxKeys} objetos bajo {@code prefix} (paginando ListObjectsV2). */
    List<StoredObjectSummary> list(String bucket, String prefix, int maxKeys);

    /** Etiquetas del objeto (p. ej. el resultado del antivirus de GuardDuty). */
    Map<String, String> tags(String bucket, String key);
}
