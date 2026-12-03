package com.essenza.aws.modules.amazonS3.infrastructure.config;

import com.essenza.aws.modules.amazonS3.application.output.monitoring.DocumentOperationsStats;
import com.essenza.aws.modules.amazonS3.application.output.monitoring.DocumentOperationsStats.Snapshot;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.ToDoubleFunction;

/**
 * Publica como métricas (gauges) el estado de los procesos en segundo plano, para poder alertar cuando
 * algo se atasca sin que nadie lo note. Se recalcula cada minuto en cada réplica (consultas baratas);
 * si la base falla, conserva el último valor y lo registra.
 * <ul>
 *   <li>{@code documents.outbox.pending} / {@code documents.outbox.oldest_pending_seconds}</li>
 *   <li>{@code documents.outbox.failed}</li>
 *   <li>{@code documents.scan.pending} / {@code documents.scan.oldest_pending_seconds}</li>
 *   <li>{@code documents.uploads.stuck}</li>
 * </ul>
 * Umbrales sugeridos en {@code docs/OBSERVABILIDAD.md}.
 */
@Slf4j
@Component
public class DocumentOperationsMonitor {

    private final DocumentOperationsStats stats;
    private final Clock clock;
    private final AtomicReference<Snapshot> last = new AtomicReference<>(Snapshot.EMPTY);
    private final AtomicReference<Instant> lastAt = new AtomicReference<>();

    public DocumentOperationsMonitor(DocumentOperationsStats stats, MeterRegistry registry, Clock clock) {
        this.stats = stats;
        this.clock = clock;
        gauge(registry, "documents.outbox.pending", "Eventos esperando publicarse en SNS", Snapshot::outboxPending);
        gauge(registry, "documents.outbox.oldest_pending_seconds", "Antigüedad del evento pendiente más viejo",
                s -> ageSeconds(s.oldestPendingEvent()));
        gauge(registry, "documents.outbox.failed", "Eventos que agotaron los reintentos", Snapshot::outboxFailed);
        gauge(registry, "documents.scan.pending", "Versiones esperando el antivirus", Snapshot::scansPending);
        gauge(registry, "documents.scan.oldest_pending_seconds", "Antigüedad de la versión pendiente más vieja",
                s -> ageSeconds(s.oldestPendingScan()));
        gauge(registry, "documents.uploads.stuck", "Cargas directas en PROCESSING hace más de 15 minutos",
                Snapshot::uploadsStuck);
    }

    @Scheduled(fixedDelayString = "${aws.s3.monitoring.interval-ms:60000}", initialDelayString = "20000")
    public void refresh() {
        try {
            Instant now = Instant.now(clock);
            last.set(stats.snapshot(now));
            lastAt.set(now);
        } catch (RuntimeException e) {
            log.warn("No se pudo leer el estado operativo de documentos: {}", e.getMessage());
        }
    }

    Snapshot current() {
        return last.get();
    }

    private void gauge(MeterRegistry registry, String name, String description, ToDoubleFunction<Snapshot> value) {
        Gauge.builder(name, this, monitor -> value.applyAsDouble(monitor.last.get()))
                .description(description)
                .register(registry);
    }

    /** Antigüedad respecto de la última lectura (0 si no hay pendientes). */
    private double ageSeconds(Instant since) {
        Instant at = lastAt.get();
        return since == null || at == null ? 0 : Math.max(0, Duration.between(since, at).toSeconds());
    }
}
