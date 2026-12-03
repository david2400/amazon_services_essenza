package com.essenza.aws.modules.amazonS3.infrastructure.outbound.monitoring;

import com.essenza.aws.modules.amazonS3.application.output.monitoring.DocumentOperationsStats;
import com.essenza.aws.modules.amazonS3.domain.model.UploadSession;
import com.essenza.aws.modules.amazonS3.domain.model.VersionStatus;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;

/** Conteos con los índices existentes (status + fecha); cada consulta toca solo filas en curso. */
@Component
@RequiredArgsConstructor
public class JpaDocumentOperationsStats implements DocumentOperationsStats {

    static final Duration STUCK_UPLOAD = Duration.ofMinutes(15);

    private final EntityManager entityManager;

    @Override
    @Transactional(readOnly = true)
    public Snapshot snapshot(Instant now) {
        Object[] pending = (Object[]) entityManager.createQuery("""
                        select count(e), min(e.createdAt) from DocumentEventOutboxEntity e where e.status = 'PENDING'
                        """).getSingleResult();
        long failed = entityManager.createQuery("""
                        select count(e) from DocumentEventOutboxEntity e where e.status = 'FAILED'
                        """, Long.class).getSingleResult();
        Object[] scans = (Object[]) entityManager.createQuery("""
                        select count(v), min(v.createdAt) from DocumentVersionEntity v where v.status = :status
                        """).setParameter("status", VersionStatus.PENDING_SCAN.name()).getSingleResult();
        long stuck = entityManager.createQuery("""
                        select count(s) from UploadSessionEntity s where s.status = :status and s.updatedAt < :before
                        """, Long.class)
                .setParameter("status", UploadSession.PROCESSING)
                .setParameter("before", now.minus(STUCK_UPLOAD))
                .getSingleResult();
        return new Snapshot(count(pending[0]), (Instant) pending[1], failed, count(scans[0]), (Instant) scans[1], stuck);
    }

    private static long count(Object value) {
        return value == null ? 0 : ((Number) value).longValue();
    }
}
