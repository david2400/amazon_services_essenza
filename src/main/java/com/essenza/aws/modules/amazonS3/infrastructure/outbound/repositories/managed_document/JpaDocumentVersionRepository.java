package com.essenza.aws.modules.amazonS3.infrastructure.outbound.repositories.managed_document;

import com.essenza.aws.modules.amazonS3.infrastructure.outbound.persistence.mysql.amazon.managed_document.DocumentVersionEntity;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface JpaDocumentVersionRepository extends JpaRepository<DocumentVersionEntity, Long> {

    List<DocumentVersionEntity> findByDocumentIdOrderByVersionNoDesc(Long documentId);

    Optional<DocumentVersionEntity> findByDocumentIdAndVersionNo(Long documentId, Integer versionNo);

    List<DocumentVersionEntity> findByStatusOrderByCreatedAtAsc(String status, Pageable pageable);

    boolean existsByFileId(Long fileId);
}
