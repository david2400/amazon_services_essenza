package com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3;

import jakarta.validation.constraints.Positive;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * Metadatos de negocio que un consumidor puede cambiar en una referencia de archivo.
 *
 * <p>No incluye campos técnicos (key, bucketAwsId, s3ObjectId, contentHash, eTag, s3Url,
 * sizeBytes): esos los decide el servicio al subir o reemplazar. Aceptarlos permitiría
 * repuntar una referencia al archivo de otro proyecto y descargarlo, o romper el conteo
 * de referencias de la deduplicación. Jackson ignora en silencio cualquier otro campo
 * que el cliente envíe (compatibilidad con clientes que mandan el DTO completo).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UpdateFileMetadataDto {

    @Positive
    private Long parentId;

    @Positive
    private Integer documentId;

    private Integer reference;

    private Instant expirationDate;
}
