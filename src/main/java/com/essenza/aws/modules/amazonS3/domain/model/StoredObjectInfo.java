package com.essenza.aws.modules.amazonS3.domain.model;

/** Datos de un objeto ya subido a S3 (HeadObject). {@code checksumSha256} viene en Base64. */
public record StoredObjectInfo(Long contentLength, String checksumSha256, String eTag, String contentType) {
}
