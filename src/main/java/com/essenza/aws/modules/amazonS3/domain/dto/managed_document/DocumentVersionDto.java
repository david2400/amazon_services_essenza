package com.essenza.aws.modules.amazonS3.domain.dto.managed_document;

import com.essenza.aws.modules.amazonS3.domain.model.VersionStatus;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

/** Versión de un documento. No expone bucket, clave ni URL de S3. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DocumentVersionDto {

    private Integer versionNo;
    private String originalName;
    private String mimeType;
    private Long sizeBytes;
    private String sha256;
    private VersionStatus status;

    /** URL permanente (solo documentos públicos). Los privados se descargan con download-url. */
    private String publicUrl;
    private Integer createdBy;
    private Instant createdAt;

    /** Referencia interna en amazon_s3_files: nunca sale en la API. */
    @JsonIgnore
    private Long fileId;
}
