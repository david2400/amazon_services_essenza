package com.essenza.aws.modules.amazonS3.application.input.managed_document;

import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.MigrationResultDto;

public interface MigrateV1FilesUseCase {

    /**
     * Crea un documento v2 por cada archivo v1 del proyecto que aún no se haya migrado.
     * Idempotente: se puede llamar varias veces hasta que {@code hasMore} sea false.
     *
     * @param businessEntity entidad de negocio que se asigna a los documentos migrados
     *                       (el {@code reference} del archivo v1 pasa a {@code businessId})
     */
    MigrationResultDto migrate(Long bucketAwsId, String businessEntity, int maxFiles);
}
