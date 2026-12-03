package com.essenza.aws.modules.amazonS3.domain.model;

/** Parte ya subida de una carga por partes: el ETag que S3 devolvió en el PUT de esa parte. */
public record UploadedPart(int partNumber, String eTag) {
}
