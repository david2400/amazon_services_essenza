package com.essenza.aws.modules.amazonS3.application.services;

import com.essenza.aws.modules.amazonS3.application.output.transaction.TransactionRunner;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.DeleteFilesAmazonS3UseCase;
import com.essenza.aws.modules.amazonS3.application.output.events.DocumentEventOutbox;
import com.essenza.aws.modules.amazonS3.application.output.events.DocumentEventPublisher;
import com.essenza.aws.modules.amazonS3.application.output.repository.BucketAwsRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.DocumentAuditLog;
import com.essenza.aws.modules.amazonS3.application.output.repository.FilesAmazonS3Repository;
import com.essenza.aws.modules.amazonS3.application.output.repository.ManagedDocumentRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.ManagedDocumentRepository.PendingScan;
import com.essenza.aws.modules.amazonS3.application.output.repository.S3ObjectRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.UploadSessionRepository;
import com.essenza.aws.modules.amazonS3.application.output.storage.S3StorageGateway;
import com.essenza.aws.modules.amazonS3.domain.dto.bucketaws.BucketAwsDto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.FilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.s3object.S3ObjectDto;
import com.essenza.aws.modules.amazonS3.domain.model.DocumentEvent;
import com.essenza.aws.modules.amazonS3.domain.model.UploadSession;
import com.essenza.aws.shared.config.AwsProperties;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Mantenimiento de documentos. Cada método procesa un lote y es idempotente: se puede ejecutar en
 * varias instancias a la vez (las transiciones usan bloqueo de fila y verifican el estado).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentMaintenanceService {

    static final int SCAN_BATCH = 100;
    static final int SESSION_BATCH = 200;
    static final int EVENT_BATCH = 100;
    static final int EVENT_MAX_ATTEMPTS = 20;
    static final Duration EVENT_CLAIM_TIMEOUT = Duration.ofMinutes(5);
    static final Duration EVENT_RETENTION = Duration.ofDays(7);

    private final ManagedDocumentRepository documents;
    private final UploadSessionRepository sessions;
    private final FilesAmazonS3Repository files;
    private final S3ObjectRepository s3Objects;
    private final BucketAwsRepository bucketCatalog;
    private final S3StorageGateway storage;
    private final DeleteFilesAmazonS3UseCase deleteFile;
    private final DocumentAuditLog auditLog;
    private final DocumentEvents events;
    private final DocumentEventOutbox outbox;
    private final DocumentEventPublisher publisher;
    private final AwsProperties awsProperties;
    private final MeterRegistry meterRegistry;
    private final Clock clock;
    private final TransactionRunner transactions;

    /**
     * Purga física: documentos borrados hace más de {@code purge-after-days} y sin retención legal.
     * Libera las referencias de sus versiones; el objeto se borra de S3 solo si nadie más lo usa.
     *
     * @return documentos purgados
     */
    public int purgeDeletedDocuments() {
        AwsProperties.S3.Retention config = awsProperties.getS3().getRetention();
        Instant before = Instant.now(clock).minus(Duration.ofDays(config.getPurgeAfterDays()));
        int purged = 0;
        for (String documentId : documents.findPurgeCandidates(before, config.getBatchSize())) {
            try {
                List<Long> fileIds = transactions.inTransaction(() -> {
                    List<Long> released = documents.markPurged(documentId);
                    if (!released.isEmpty()) {
                        events.byId(DocumentEvent.PURGED, documentId, null, null);
                    }
                    return released;
                });
                if (fileIds.isEmpty()) {
                    continue;
                }
                // Fuera de la transacción: puede borrar objetos en S3.
                fileIds.forEach(this::releaseQuietly);
                auditLog.record(documentId, null, "PURGED");
                purged++;
            } catch (RuntimeException e) {
                log.error("No se pudo purgar el documento {}: {}", documentId, e.getMessage(), e);
            }
        }
        if (purged > 0) {
            meterRegistry.counter("documents.purged").increment(purged);
            log.info("Purga: {} documentos borrados físicamente", purged);
        }
        return purged;
    }

    /**
     * Antivirus (modo GUARDDUTY): lee la etiqueta que GuardDuty escribe en el objeto. Limpio →
     * la versión queda disponible; amenaza o sin resultado tras el tiempo límite → se rechaza y su
     * referencia se libera.
     *
     * @return versiones resueltas
     */
    public int resolvePendingScans() {
        AwsProperties.S3.Scan config = awsProperties.getS3().getScan();
        if (config.getMode() != AwsProperties.S3.Scan.Mode.GUARDDUTY) {
            return 0;
        }
        int resolved = 0;
        for (PendingScan pending : documents.findPendingScans(SCAN_BATCH)) {
            try {
                Optional<String> verdict = scanVerdict(pending.fileId(), config.getTagKey());
                boolean clean = verdict.filter(config.getCleanValue()::equals).isPresent();
                boolean threat = verdict.filter(v -> config.getRejectValues() != null && config.getRejectValues().contains(v)).isPresent();
                boolean timedOut = pending.createdAt() != null
                        && pending.createdAt().plus(config.getTimeout()).isBefore(Instant.now(clock));
                if (clean) {
                    transactions.inTransaction(() -> {
                        documents.resolveScan(pending.versionId(), true);
                        events.byId(DocumentEvent.AVAILABLE, pending.documentId(), pending.versionNo(), null);
                    });
                    auditLog.record(pending.documentId(), pending.versionNo(), "SCAN_CLEAN");
                } else if (threat || timedOut) {
                    transactions.inTransaction(() -> {
                        documents.resolveScan(pending.versionId(), false);
                        events.byId(DocumentEvent.REJECTED, pending.documentId(), pending.versionNo(),
                                threat ? "malware" : "scan-timeout");
                    });
                    // Fuera de la transacción: puede borrar el objeto en S3.
                    releaseQuietly(pending.fileId());
                    auditLog.record(pending.documentId(), pending.versionNo(), threat ? "SCAN_THREAT" : "SCAN_TIMEOUT");
                    meterRegistry.counter("documents.scan.rejected", "reason", threat ? "threat" : "timeout").increment();
                    log.warn("Versión {} del documento {} rechazada por antivirus ({})",
                            pending.versionNo(), pending.documentId(), verdict.orElse("sin resultado"));
                } else {
                    continue;
                }
                resolved++;
            } catch (RuntimeException e) {
                log.error("No se pudo resolver el antivirus de la versión {}: {}", pending.versionId(), e.getMessage(), e);
            }
        }
        return resolved;
    }

    /**
     * Cargas directas abandonadas: sesiones PENDING vencidas. Se marcan EXPIRED y se borra de S3
     * lo que el cliente haya alcanzado a subir (la clave es exclusiva de la sesión).
     *
     * @return sesiones vencidas
     */
    public int expireAbandonedUploads() {
        int expired = 0;
        for (UploadSession session : sessions.findExpired(Instant.now(clock), SESSION_BATCH)) {
            try {
                if (!sessions.transition(session.id(), UploadSession.PENDING, UploadSession.EXPIRED, null)) {
                    continue;
                }
                bucketCatalog.findById(session.bucketAwsId()).ifPresent(bucket -> {
                    try {
                        if (session.multipart()) {
                            // Partes sueltas de una carga por partes abandonada (cuestan almacenamiento).
                            storage.abortMultipartUpload(bucket.getBucketName(), session.objectKey(), session.multipartUploadId());
                        }
                        storage.delete(bucket.getBucketName(), session.objectKey());
                    } catch (RuntimeException e) {
                        log.warn("No se pudo borrar s3://{}/{}: {}", bucket.getBucketName(), session.objectKey(), e.getMessage());
                    }
                });
                expired++;
            } catch (RuntimeException e) {
                log.error("No se pudo vencer la carga {}: {}", session.id(), e.getMessage(), e);
            }
        }
        return expired;
    }

    /**
     * Publica los eventos pendientes del outbox. Fallo → reintento con espera exponencial (1 min, 2, 4...
     * hasta 1 h); tras {@value #EVENT_MAX_ATTEMPTS} intentos queda FAILED para revisión manual.
     * Entrega "al menos una vez": los consumidores descartan duplicados por {@code eventId}.
     *
     * @return eventos enviados
     */
    public int publishPendingEvents() {
        Instant now = Instant.now(clock);
        int sent = 0;
        for (DocumentEventOutbox.PendingEvent pending : outbox.claim(now, now.minus(EVENT_CLAIM_TIMEOUT), EVENT_BATCH)) {
            try {
                publisher.publish(pending.eventId(), pending.event());
                outbox.markSent(pending.id());
                sent++;
            } catch (RuntimeException e) {
                int attempt = pending.attempts() + 1;
                boolean giveUp = attempt >= EVENT_MAX_ATTEMPTS;
                long delayMinutes = Math.min(60, 1L << Math.min(attempt - 1, 6));
                outbox.markFailed(pending.id(), e.getMessage(), now.plus(Duration.ofMinutes(delayMinutes)), giveUp);
                meterRegistry.counter("documents.events.outbox", "result", giveUp ? "failed" : "retry").increment();
                log.warn("Evento {} no publicado (intento {}): {}", pending.eventId(), attempt, e.getMessage());
            }
        }
        return sent;
    }

    /** Borra del outbox los eventos enviados hace más de 7 días. */
    public long purgeSentEvents() {
        return outbox.purgeSent(Instant.now(clock).minus(EVENT_RETENTION));
    }

    /** Valor de la etiqueta del antivirus sobre el objeto físico de la referencia. */
    private Optional<String> scanVerdict(Long fileId, String tagKey) {
        Optional<FilesAmazonS3Dto> file = files.findById(fileId);
        if (file.isEmpty()) {
            return Optional.empty();
        }
        String key = file.get().getKey();
        Long bucketAwsId = file.get().getBucketAwsId();
        if (file.get().getS3ObjectId() != null) {
            Optional<S3ObjectDto> object = s3Objects.findById(file.get().getS3ObjectId());
            if (object.isPresent()) {
                key = object.get().getObjectKey();
                bucketAwsId = object.get().getBucketAwsId();
            }
        }
        Optional<BucketAwsDto> bucket = bucketCatalog.findById(bucketAwsId);
        if (bucket.isEmpty() || key == null) {
            return Optional.empty();
        }
        Map<String, String> tags = storage.tags(bucket.get().getBucketName(), key);
        return Optional.ofNullable(tags.get(tagKey));
    }

    private void releaseQuietly(Long fileId) {
        try {
            deleteFile.deleteById(fileId);
        } catch (RuntimeException e) {
            log.warn("No se pudo liberar la referencia {}: {}", fileId, e.getMessage());
        }
    }
}
