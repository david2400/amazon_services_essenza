package com.essenza.aws.modules.amazonS3.domain.dto.managed_document;

/**
 * Resultado de un lote de migración v1 → v2.
 *
 * @param scanned  archivos v1 revisados
 * @param migrated documentos v2 creados
 * @param skipped  ya migrados o sin objeto físico (filas históricas sin s3_object_id)
 * @param failed   errores (ver log)
 * @param hasMore  quedan archivos por revisar: volver a llamar
 */
public record MigrationResultDto(int scanned, int migrated, int skipped, int failed, boolean hasMore) {
}
