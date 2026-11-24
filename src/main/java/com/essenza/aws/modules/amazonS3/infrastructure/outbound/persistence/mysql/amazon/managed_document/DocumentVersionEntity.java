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

/**
 * Versión de un documento. El contenido vive en la referencia {@code amazon_s3_files.file_id},
 * que a su vez apunta al objeto físico deduplicado en {@code s3_objects}.
 */
@Data
@EqualsAndHashCode(callSuper = false)
@NoArgsConstructor
@Entity
@Table(name = "document_versions",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_document_versions_number", columnNames = {"document_id", "version_no"}),
                @UniqueConstraint(name = "uk_document_versions_file", columnNames = "file_id")
        },
        indexes = {
                @Index(name = "idx_document_versions_document", columnList = "document_id"),
                @Index(name = "idx_document_versions_status", columnList = "status, created_at")
        })
public class DocumentVersionEntity extends AuditInfo {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id_document_version")
    private Long id;

    @Column(name = "document_id", nullable = false)
    private Long documentId;

    @Column(name = "version_no", nullable = false)
    private Integer versionNo;

    /** Referencia en amazon_s3_files (id_files_amazon_s3). */
    @Column(name = "file_id", nullable = false)
    private Long fileId;

    @Column(name = "original_name", length = 255)
    private String originalName;

    @Column(name = "mime_type", length = 150)
    private String mimeType;

    @Column(name = "size_bytes")
    private Long sizeBytes;

    @Column(name = "sha256", length = 64)
    private String sha256;

    /** URL permanente si el documento es público (tipo documental PUBLIC); NULL si es privado. */
    @Column(name = "public_url", length = 2048)
    private String publicUrl;

    /** VersionStatus como texto. NULL en filas anteriores a la fase 4 = AVAILABLE. */
    @Column(name = "status", length = 20)
    private String status;
}
