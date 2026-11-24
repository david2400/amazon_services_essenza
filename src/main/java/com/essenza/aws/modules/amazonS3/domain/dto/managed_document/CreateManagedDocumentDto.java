package com.essenza.aws.modules.amazonS3.domain.dto.managed_document;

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
 * Datos de negocio para crear un documento. El consumidor NO envía bucket, carpeta ni clave:
 * el servicio los deriva del proyecto ({@code bucketAwsId}) y del tipo documental.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CreateManagedDocumentDto {

    /** Proyecto/aplicativo registrado dueño del documento. */
    @NotNull
    @Positive
    private Long bucketAwsId;

    /** Tipo documental (tabla documents). Opcional. */
    @Positive
    private Integer documentTypeId;

    /** Entidad de negocio a la que pertenece, p. ej. CLIENTE, AFILIADO, SOLICITUD. */
    @Pattern(regexp = "^[A-Za-z0-9_.:-]{1,100}$", message = "businessEntity: letras, dígitos y _ . : - (máx. 100)")
    private String businessEntity;

    /** Id del registro de negocio en el aplicativo consumidor. */
    @Pattern(regexp = "^[A-Za-z0-9_.:-]{1,100}$", message = "businessId: letras, dígitos y _ . : - (máx. 100)")
    private String businessId;

    /** Metadatos libres (máx. 50 pares; clave máx. 64 y valor máx. 255 caracteres). */
    @Size(max = 50)
    private Map<String, String> metadata;
}
