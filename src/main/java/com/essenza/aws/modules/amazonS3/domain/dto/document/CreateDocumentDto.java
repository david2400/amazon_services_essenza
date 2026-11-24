package com.essenza.aws.modules.amazonS3.domain.dto.document;

import com.essenza.aws.shared.common.domain.dto.AuditInfoDto;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;

@Data
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class CreateDocumentDto extends AuditInfoDto {
    @NotNull
    private String name;

    @NotNull
    private String description;

    @NotNull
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
