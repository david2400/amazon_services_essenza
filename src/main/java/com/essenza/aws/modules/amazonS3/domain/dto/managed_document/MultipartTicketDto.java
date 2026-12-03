package com.essenza.aws.modules.amazonS3.domain.dto.managed_document;

import com.essenza.aws.modules.amazonS3.domain.model.PresignedPart;

import java.util.List;

/**
 * Carga por partes (archivos grandes). El cliente corta el archivo en trozos de {@code partSizeBytes}
 * (el último puede ser menor), hace {@code PUT} de cada trozo a su URL, guarda el {@code ETag} de cada
 * respuesta y al final llama a {@code complete} con la lista de partes.
 */
public record MultipartTicketDto(long partSizeBytes, int partCount, List<PresignedPart> parts) {
}
