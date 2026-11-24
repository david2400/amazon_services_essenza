package com.essenza.aws.modules.amazonS3.domain.dto.managed_document;

import com.essenza.aws.modules.amazonS3.domain.model.DocumentStatus;

/** Filtros de búsqueda. {@code bucketAwsId} es obligatorio: no hay listados globales en v2. */
public record DocumentSearchCriteria(Long bucketAwsId,
                                     String businessEntity,
                                     String businessId,
                                     Integer documentTypeId,
                                     DocumentStatus status) {
}
