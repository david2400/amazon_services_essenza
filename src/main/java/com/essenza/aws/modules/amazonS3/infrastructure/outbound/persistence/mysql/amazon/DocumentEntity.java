package com.essenza.aws.modules.amazonS3.infrastructure.outbound.persistence.mysql.amazon;

import com.essenza.aws.shared.common.domain.entity.AuditInfo;
import jakarta.persistence.*;
import lombok.Data;

@Data
@Entity
@Table(name = "documents",
        indexes = @Index(name = "idx_documents_name", columnList = "name"))
public class DocumentEntity extends AuditInfo {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Column(name = "id_document", nullable = false)
  private Integer id;

  @Column(name = "name", nullable = false, length = 100)
  private String name;

  @Lob
  @Column(name = "description", nullable = false)
  private String description;

  @Column(name = "new_document", nullable = false)
  private String newDocument;

  @Column(name = "validity_days")
  private Integer validityDays;

  @Column(name = "is_document_validity")
  private Character isDocumentValidity;

  /** Tipos MIME aceptados, separados por comas (admite "image/*"). NULL = cualquiera no prohibido. */
  @Column(name = "allowed_mime_types", length = 500)
  private String allowedMimeTypes;

  /** Tamaño máximo del archivo en bytes. NULL = el límite general del multipart. */
  @Column(name = "max_size_bytes")
  private Long maxSizeBytes;

  /**
   * PRIVATE (por defecto, NULL) o PUBLIC. Los documentos v2 de un tipo PUBLIC se guardan bajo el prefijo
   * público y tienen una URL permanente (imágenes de correo).
   */
  @Column(name = "visibility", length = 10)
  private String visibility;

}