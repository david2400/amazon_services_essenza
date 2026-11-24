package com.essenza.aws.modules.amazonS3.infrastructure.outbound.repositories.managed_document;

import com.essenza.aws.modules.amazonS3.infrastructure.outbound.persistence.mysql.amazon.managed_document.UploadSessionEntity;
import jakarta.persistence.LockModeType;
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
public interface JpaUploadSessionRepository extends JpaRepository<UploadSessionEntity, Long> {

    Optional<UploadSessionEntity> findByPublicId(String publicId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from UploadSessionEntity s where s.publicId = :publicId")
    Optional<UploadSessionEntity> findByPublicIdForUpdate(@Param("publicId") String publicId);

    List<UploadSessionEntity> findByStatusAndExpiresAtBeforeOrderByIdAsc(String status, Instant before, Pageable pageable);
}
