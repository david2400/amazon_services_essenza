package com.essenza.aws.modules.amazonS3.domain.model;

import java.time.Instant;
import java.util.Map;

/** Datos de un documento nuevo, ya validados por el servicio. */
public record NewDocument(Long bucketAwsId,
                          Integer documentTypeId,
                          String businessEntity,
                          String businessId,
                          Map<String, String> metadata,
                          Instant expiresAt) {
}
