package com.essenza.aws.modules.amazonS3.infrastructure.outbound.persistence.mysql.amazon.managed_document;

import com.essenza.aws.shared.common.domain.entity.AuditInfo;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * Documento gestionado (API v2): agrupa las versiones de un mismo documento de negocio.
 * Tabla nueva; no reemplaza {@code documents} (que sigue siendo el catálogo de tipos documentales).
 */
@Data
@EqualsAndHashCode(callSuper = false)
@NoArgsConstructor
@Entity
@Table(name = "managed_documents",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_managed_documents_public_id", columnNames = "public_id"),
                // Una migración por archivo v1 (varios NULL permitidos para documentos nacidos en v2).
                @UniqueConstraint(name = "uk_managed_documents_source_file", columnNames = "source_file_id")
        },
        indexes = {
                @Index(name = "idx_managed_documents_business", columnList = "bucket_aws_id, business_entity, business_id"),
                @Index(name = "idx_managed_documents_type", columnList = "bucket_aws_id, document_type_id, created_at"),
                @Index(name = "idx_managed_documents_status", columnList = "bucket_aws_id, status"),
                @Index(name = "idx_managed_documents_purge", columnList = "status, deleted_at")
        })
public class ManagedDocumentEntity extends AuditInfo {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id_managed_document")
    private Long id;

    /** Identificador público (UUID) que usa la API; el id numérico nunca sale. */
    @Column(name = "public_id", nullable = false, length = 36, updatable = false)
    private String publicId;

    @Column(name = "bucket_aws_id", nullable = false)
    private Long bucketAwsId;

    @Column(name = "document_type_id")
    private Integer documentTypeId;

    @Column(name = "business_entity", length = 100)
    private String businessEntity;

    @Column(name = "business_id", length = 100)
    private String businessId;

    /** DocumentStatus como texto. */
    @Column(name = "status", nullable = false, length = 20)
    private String status;

    @Column(name = "current_version", nullable = false)
    private Integer currentVersion;

    @Column(name = "metadata_json", columnDefinition = "TEXT")
    private String metadataJson;

    @Column(name = "expires_at")
    private Instant expiresAt;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    /** Retención legal: mientras sea true el documento no se purga (aunque esté borrado). */
    @Column(name = "legal_hold")
    private Boolean legalHold;

    @Column(name = "purged_at")
    private Instant purgedAt;

    /** Referencia v1 (amazon_s3_files) de la que se migró este documento. NULL si nació en v2. */
    @Column(name = "source_file_id")
    private Long sourceFileId;

    /** Bloqueo optimista para cambios de metadatos concurrentes. */
    @Version
    @Column(name = "row_version")
    private Long rowVersion;
}
