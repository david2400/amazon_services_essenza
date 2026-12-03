package com.essenza.aws.modules.amazonS3.domain.dto.managed_document;

import java.util.List;
import java.util.Map;

/**
 * Resultado de borrar huérfanos.
 *
 * @param dryRun  true = simulación: {@code deleted} lista lo que se borraría
 * @param deleted claves borradas (o que se borrarían)
 * @param skipped claves que no se tocaron y por qué (en uso, fuera de la carpeta, recientes, no existen…)
 */
public record OrphanCleanupResultDto(Long bucketAwsId, boolean dryRun, List<String> deleted, Map<String, String> skipped) {
}
