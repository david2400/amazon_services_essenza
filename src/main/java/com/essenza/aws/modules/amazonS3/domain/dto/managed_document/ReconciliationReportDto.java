package com.essenza.aws.modules.amazonS3.domain.dto.managed_document;

import java.util.List;

/**
 * Comparación S3 ↔ base de datos de un proyecto (solo lectura: no borra nada).
 *
 * @param orphanKeys  en S3 sin registro activo en s3_objects (y con más de 24 h): candidatos a borrar
 * @param missingKeys registrados en s3_objects pero ausentes en S3: referencias rotas a revisar
 * @param truncated   se alcanzó el límite de objetos: el reporte es parcial
 */
public record ReconciliationReportDto(Long bucketAwsId,
                                      String prefix,
                                      int objectsInS3,
                                      int objectsInDatabase,
                                      List<String> orphanKeys,
                                      long orphanBytes,
                                      List<String> missingKeys,
                                      boolean truncated) {
}
