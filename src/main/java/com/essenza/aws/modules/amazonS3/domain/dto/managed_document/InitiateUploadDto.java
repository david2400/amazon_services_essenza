package com.essenza.aws.modules.amazonS3.domain.dto.managed_document;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

/**
 * Solicitud de carga directa a S3. El cliente declara qué va a subir; al completar, el servicio
 * verifica en S3 que el tamaño y el SHA-256 coincidan y detecta el tipo real del contenido.
 * Para una versión nueva de un documento existente se ignoran bucketAwsId, tipo, entidad y metadata.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class InitiateUploadDto {

    @Positive
    private Long bucketAwsId;

    @Positive
    private Integer documentTypeId;

    @Pattern(regexp = "^[A-Za-z0-9_.:-]{1,100}$")
    private String businessEntity;

    @Pattern(regexp = "^[A-Za-z0-9_.:-]{1,100}$")
    private String businessId;

    @Size(max = 50)
    private Map<String, String> metadata;

    @NotBlank
    @Size(max = 255)
    private String fileName;

    @NotBlank
    @Size(max = 150)
    private String contentType;

    @NotNull
    @Positive
    private Long sizeBytes;

    /** SHA-256 del archivo en hexadecimal (64 caracteres). */
    @NotBlank
    @Pattern(regexp = "^[0-9a-fA-F]{64}$")
    private String sha256;
}
