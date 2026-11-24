package com.essenza.aws.modules.amazonS3.domain.model;

import java.time.Instant;

/** Objeto listado en S3 (ListObjectsV2). */
public record StoredObjectSummary(String key, Long sizeBytes, Instant lastModified) {
}
