package com.essenza.aws.modules.amazonS3.application.input.managed_document;

import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ReconciliationReportDto;

public interface ReconcileStorageUseCase {

    ReconciliationReportDto reconcile(Long bucketAwsId, int maxObjects);
}
