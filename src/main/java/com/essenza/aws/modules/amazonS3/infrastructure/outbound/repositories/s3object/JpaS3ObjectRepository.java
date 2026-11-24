package com.essenza.aws.modules.amazonS3.infrastructure.outbound.repositories.s3object;

import com.essenza.aws.modules.amazonS3.infrastructure.outbound.persistence.mysql.amazon.S3ObjectEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface JpaS3ObjectRepository extends JpaRepository<S3ObjectEntity, Long> {

    /**
     * El más antiguo con ese contenido: filas anteriores al índice único pueden estar duplicadas,
     * y un {@code Optional} simple fallaría con IncorrectResultSize.
     */
    Optional<S3ObjectEntity> findFirstByBucketAwsIdAndContentHashOrderByIdAsc(Long bucketAwsId, String contentHash);

    Page<S3ObjectEntity> findByBucketAwsId(Long bucketAwsId, Pageable pageable);

    /** {@code SELECT ... FOR UPDATE}: serializa referencias nuevas contra la liberación del objeto. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from S3ObjectEntity o where o.id = :id")
    Optional<S3ObjectEntity> findByIdForUpdate(@Param("id") Long id);
}
