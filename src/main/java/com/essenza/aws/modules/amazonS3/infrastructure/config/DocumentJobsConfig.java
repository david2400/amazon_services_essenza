package com.essenza.aws.modules.amazonS3.infrastructure.config;

import com.essenza.aws.modules.amazonS3.application.services.DocumentMaintenanceService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Tareas programadas de documentos. Se desactivan con {@code AWS_S3_JOBS_ENABLED=false}
 * (por ejemplo en pruebas o si otra instancia dedicada las ejecuta).
 */
@Configuration
@EnableScheduling
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "aws.s3.retention", name = "jobs-enabled", havingValue = "true", matchIfMissing = true)
public class DocumentJobsConfig {

    private final DocumentMaintenanceService maintenance;

    /** Antivirus: cada minuto (solo actúa con AWS_S3_SCAN_MODE=guardduty). */
    @Scheduled(fixedDelayString = "${aws.s3.scan.poll-interval-ms:60000}", initialDelayString = "60000")
    public void resolvePendingScans() {
        maintenance.resolvePendingScans();
    }

    /** Cargas directas abandonadas: cada 10 minutos. */
    @Scheduled(fixedDelayString = "${aws.s3.direct-upload.cleanup-interval-ms:600000}", initialDelayString = "120000")
    public void expireAbandonedUploads() {
        maintenance.expireAbandonedUploads();
    }

    /** Eventos pendientes del outbox hacia SNS: cada 15 segundos. */
    @Scheduled(fixedDelayString = "${aws.s3.events.publish-interval-ms:15000}", initialDelayString = "30000")
    public void publishPendingEvents() {
        maintenance.publishPendingEvents();
    }

    /** Limpieza del outbox (eventos enviados hace más de 7 días): cada 6 horas. */
    @Scheduled(fixedDelayString = "${aws.s3.events.cleanup-interval-ms:21600000}", initialDelayString = "600000")
    public void purgeSentEvents() {
        maintenance.purgeSentEvents();
    }

    /** Purga física de documentos borrados: cada hora. */
    @Scheduled(fixedDelayString = "${aws.s3.retention.purge-interval-ms:3600000}", initialDelayString = "300000")
    public void purgeDeletedDocuments() {
        maintenance.purgeDeletedDocuments();
    }
}
