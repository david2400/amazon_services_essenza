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
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * Carga directa a S3 en curso: el servicio firmó un PUT y espera que el cliente lo complete.
 * Guarda lo declarado (tamaño, hash, tipo) para verificarlo contra lo que realmente llegó a S3.
 */
@Data
@EqualsAndHashCode(callSuper = false)
@NoArgsConstructor
@Entity
@Table(name = "upload_sessions",
        uniqueConstraints = @UniqueConstraint(name = "uk_upload_sessions_public_id", columnNames = "public_id"),
        indexes = @Index(name = "idx_upload_sessions_status_expires", columnList = "status, expires_at"))
public class UploadSessionEntity extends AuditInfo {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id_upload_session")
    private Long id;

    @Column(name = "public_id", nullable = false, length = 36, updatable = false)
    private String publicId;

    @Column(name = "bucket_aws_id", nullable = false)
    private Long bucketAwsId;

    /** Documento existente al que se agrega una versión; NULL si la carga crea un documento nuevo. */
    @Column(name = "document_public_id", length = 36)
    private String documentPublicId;

    @Column(name = "document_type_id")
    private Integer documentTypeId;

    @Column(name = "business_entity", length = 100)
    private String businessEntity;

    @Column(name = "business_id", length = 100)
    private String businessId;

    @Column(name = "metadata_json", columnDefinition = "TEXT")
    private String metadataJson;

    @Column(name = "object_key", nullable = false, length = 1024)
    private String objectKey;

    @Column(name = "original_name", length = 255)
    private String originalName;

    @Column(name = "declared_content_type", length = 150)
    private String declaredContentType;

    @Column(name = "size_bytes", nullable = false)
    private Long sizeBytes;

    @Column(name = "sha256", nullable = false, length = 64)
    private String sha256;

    /** PENDING, COMPLETED, REJECTED, EXPIRED. */
    @Column(name = "status", nullable = false, length = 20)
    private String status;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    /** UploadId de S3 si es una carga por partes (archivos grandes); NULL = un solo PUT. */
    @Column(name = "multipart_upload_id", length = 1024)
    private String multipartUploadId;

    @Column(name = "part_size_bytes")
    private Long partSizeBytes;

    /** Documento resultante (al completar). */
    @Column(name = "result_document_public_id", length = 36)
    private String resultDocumentPublicId;
}
