package com.essenza.aws.modules.amazonS3.infrastructure.outbound.repositories.managed_document;

import com.essenza.aws.modules.amazonS3.infrastructure.outbound.persistence.mysql.amazon.managed_document.DocumentEventOutboxEntity;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;

@Repository
public interface JpaDocumentEventOutboxRepository extends JpaRepository<DocumentEventOutboxEntity, Long> {

    /** lock.timeout = -2 → Hibernate genera "FOR UPDATE SKIP LOCKED" (MySQL 8). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
    @Query("""
            select e from DocumentEventOutboxEntity e
            where (e.status = 'PENDING' and e.nextAttemptAt <= :now)
               or (e.status = 'SENDING' and e.claimedAt < :staleBefore)
            order by e.id
            """)
    long deleteByStatusAndSentAtBefore(String status, Instant before);

    List<DocumentEventOutboxEntity> findDue(@Param("now") Instant now,
                                           @Param("staleBefore") Instant staleBefore,
                                           Pageable pageable);
}
