package com.essenza.aws.modules.amazonS3.infrastructure.outbound.repositories.managed_document;

import com.essenza.aws.modules.amazonS3.infrastructure.outbound.persistence.mysql.amazon.managed_document.DocumentAuditEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface JpaDocumentAuditRepository extends JpaRepository<DocumentAuditEntity, Long> {
}
