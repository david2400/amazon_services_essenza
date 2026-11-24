package com.essenza.aws.modules.amazonS3.infrastructure.outbound.persistence.mysql.amazon.managed_document;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;

/** Bitácora append-only: sin soft delete ni actualizaciones. */
@Data
@NoArgsConstructor
@Entity
@Table(name = "document_audit",
        indexes = {
                @Index(name = "idx_document_audit_document", columnList = "document_public_id, occurred_at"),
                @Index(name = "idx_document_audit_user", columnList = "user_id, occurred_at")
        })
public class DocumentAuditEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id_document_audit")
    private Long id;

    @Column(name = "document_public_id", nullable = false, length = 36, updatable = false)
    private String documentPublicId;

    @Column(name = "version_no", updatable = false)
    private Integer versionNo;

    /** CREATED, VERSION_ADDED, DOWNLOAD_URL_ISSUED, CONTENT_STREAMED, DELETED. */
    @Column(name = "action", nullable = false, length = 40, updatable = false)
    private String action;

    @Column(name = "user_id", updatable = false)
    private Integer userId;

    @Column(name = "subject", length = 150, updatable = false)
    private String subject;

    @Column(name = "application", length = 150, updatable = false)
    private String application;

    @CreationTimestamp
    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;
}
