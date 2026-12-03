package com.essenza.aws.modules.amazonS3.application.input.managed_document;

import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.OrphanCleanupResultDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ReconciliationReportDto;

import java.util.List;

public interface ReconcileStorageUseCase {

    ReconciliationReportDto reconcile(Long bucketAwsId, int maxObjects);

    /**
     * Borra de S3 las claves indicadas solo si siguen siendo huérfanas (se verifica cada una de nuevo).
     * Con {@code dryRun} no borra nada: informa lo que haría.
     */
    OrphanCleanupResultDto deleteOrphans(Long bucketAwsId, List<String> keys, boolean dryRun);
}
