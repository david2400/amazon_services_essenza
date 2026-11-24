package com.essenza.aws.modules.amazonS3.domain.exception;

/**
 * Otro registro ya ocupa el par único (bucket_aws_id, active_hash) de {@code s3_objects}:
 * normalmente una subida concurrente del mismo contenido que ganó la carrera.
 * El servicio la resuelve reutilizando el objeto existente.
 */
public class DuplicateContentException extends RuntimeException {

    private final Long bucketAwsId;
    private final String contentHash;

    public DuplicateContentException(Long bucketAwsId, String contentHash, Throwable cause) {
        super("Ya existe un objeto con el mismo contenido en bucket_aws_id " + bucketAwsId, cause);
        this.bucketAwsId = bucketAwsId;
        this.contentHash = contentHash;
    }

    public Long getBucketAwsId() {
        return bucketAwsId;
    }

    public String getContentHash() {
        return contentHash;
    }
}
