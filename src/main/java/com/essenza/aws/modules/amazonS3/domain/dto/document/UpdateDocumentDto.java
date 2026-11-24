package com.essenza.aws.modules.amazonS3.domain.dto.document;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;

/**
 * Actualización parcial: todos los campos son opcionales; los nulos se ignoran.
 */
@Data
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class UpdateDocumentDto {
    private String name;

    private String description;

    private String newDocument;

    private Integer validityDays;

    private Character isDocumentValidity;

    /** Tipos MIME aceptados, separados por comas (admite "image/*"). Vacío = cualquiera no prohibido. */
    private String allowedMimeTypes;

    /** Tamaño máximo del archivo en bytes. */
    @jakarta.validation.constraints.Positive
    private Long maxSizeBytes;

    /** PRIVATE (por defecto) o PUBLIC: los documentos v2 de un tipo PUBLIC tienen URL permanente. */
    @jakarta.validation.constraints.Pattern(regexp = "^(PRIVATE|PUBLIC)$", message = "visibility: PRIVATE o PUBLIC")
    private String visibility;
}
