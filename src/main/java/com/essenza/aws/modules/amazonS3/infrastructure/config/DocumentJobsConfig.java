package com.essenza.aws.modules.amazonS3.infrastructure.config;

import com.essenza.aws.modules.amazonS3.application.services.DocumentMaintenanceService;
import com.essenza.aws.shared.web.RequestIds;
import lombok.RequiredArgsConstructor;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Tareas programadas de documentos. Se desactivan con {@code AWS_S3_JOBS_ENABLED=false}
 * (por ejemplo en pruebas o si otra instancia dedicada las ejecuta).
 * <p>
 * Cada tarea toma un bloqueo de ShedLock ({@link com.essenza.aws.shared.scheduling.SchedulerLockConfig}):
 * con varias réplicas solo una la ejecuta en cada turno. {@code lockAtLeastFor} evita que otra réplica la
 * repita apenas termina; {@code lockAtMostFor} libera el bloqueo si la réplica que lo tenía muere.
 * Es un {@code @Component} (no {@code @Configuration}) para que el proxy de ShedLock envuelva los métodos.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "aws.s3.retention", name = "jobs-enabled", havingValue = "true", matchIfMissing = true)
public class DocumentJobsConfig {

    private final DocumentMaintenanceService maintenance;

    /** Antivirus: cada minuto (solo actúa con AWS_S3_SCAN_MODE=guardduty). */
    @Scheduled(fixedDelayString = "${aws.s3.scan.poll-interval-ms:60000}", initialDelayString = "60000")
    @SchedulerLock(name = "documents-resolve-scans", lockAtMostFor = "PT10M", lockAtLeastFor = "PT20S")
    public void resolvePendingScans() {
        RequestIds.runAsJob("resolve-scans", maintenance::resolvePendingScans);
    }

    /** Cargas directas abandonadas: cada 10 minutos. */
    @Scheduled(fixedDelayString = "${aws.s3.direct-upload.cleanup-interval-ms:600000}", initialDelayString = "120000")
    @SchedulerLock(name = "documents-expire-uploads", lockAtMostFor = "PT15M", lockAtLeastFor = "PT1M")
    public void expireAbandonedUploads() {
        RequestIds.runAsJob("expire-uploads", maintenance::expireAbandonedUploads);
    }

    /**
     * Eventos pendientes del outbox hacia SNS: cada 15 segundos. Ya era seguro en paralelo (SKIP LOCKED);
     * el bloqueo solo evita que varias réplicas consulten la tabla a la vez sin necesidad.
     */
    @Scheduled(fixedDelayString = "${aws.s3.events.publish-interval-ms:15000}", initialDelayString = "30000")
    @SchedulerLock(name = "documents-publish-events", lockAtMostFor = "PT5M", lockAtLeastFor = "PT5S")
    public void publishPendingEvents() {
        RequestIds.runAsJob("publish-events", maintenance::publishPendingEvents);
    }

    /** Limpieza del outbox (eventos enviados hace más de 7 días): cada 6 horas. */
    @Scheduled(fixedDelayString = "${aws.s3.events.cleanup-interval-ms:21600000}", initialDelayString = "600000")
    @SchedulerLock(name = "documents-purge-sent-events", lockAtMostFor = "PT1H", lockAtLeastFor = "PT5M")
    public void purgeSentEvents() {
        RequestIds.runAsJob("purge-sent-events", maintenance::purgeSentEvents);
    }

    /** Purga física de documentos borrados: cada hora. */
    @Scheduled(fixedDelayString = "${aws.s3.retention.purge-interval-ms:3600000}", initialDelayString = "300000")
    @SchedulerLock(name = "documents-purge-deleted", lockAtMostFor = "PT1H", lockAtLeastFor = "PT5M")
    public void purgeDeletedDocuments() {
        RequestIds.runAsJob("purge-deleted", maintenance::purgeDeletedDocuments);
    }
}
