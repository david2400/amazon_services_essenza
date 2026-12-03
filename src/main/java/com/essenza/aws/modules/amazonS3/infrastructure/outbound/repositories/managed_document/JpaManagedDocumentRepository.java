package com.essenza.aws.modules.amazonS3.infrastructure.outbound.repositories.managed_document;

import com.essenza.aws.modules.amazonS3.infrastructure.outbound.persistence.mysql.amazon.managed_document.ManagedDocumentEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public interface JpaManagedDocumentRepository extends JpaRepository<ManagedDocumentEntity, Long> {

    Optional<ManagedDocumentEntity> findByPublicId(String publicId);

    boolean existsBySourceFileId(Long sourceFileId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from ManagedDocumentEntity d where d.publicId = :publicId")
    Optional<ManagedDocumentEntity> findByPublicIdForUpdate(@Param("publicId") String publicId);

    @Query("""
            select d from ManagedDocumentEntity d
            where d.bucketAwsId = :bucketAwsId
              and d.status = :status
              and (:businessEntity is null or d.businessEntity = :businessEntity)
              and (:businessId is null or d.businessId = :businessId)
              and (:documentTypeId is null or d.documentTypeId = :documentTypeId)
            """)
    Page<ManagedDocumentEntity> search(@Param("bucketAwsId") Long bucketAwsId,
                                       @Param("status") String status,
                                       @Param("businessEntity") String businessEntity,
                                       @Param("businessId") String businessId,
                                       @Param("documentTypeId") Integer documentTypeId,
                                       Pageable pageable);

    @Query("""
            select d.publicId from ManagedDocumentEntity d
            where d.status = :status
              and d.deletedAt < :before
              and (d.legalHold is null or d.legalHold = false)
            order by d.id
            """)
    List<String> findPurgeCandidates(@Param("status") String status, @Param("before") Instant before, Pageable pageable);
}
