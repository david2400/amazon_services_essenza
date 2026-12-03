package com.essenza.aws.modules.amazonS3.domain.dto.managed_document;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;

/** Claves a borrar, tomadas de {@code orphanKeys} del reporte de conciliación (máximo 1.000 por llamada). */
public record OrphanCleanupRequestDto(@NotEmpty @Size(max = 1000) List<String> keys) {
}
