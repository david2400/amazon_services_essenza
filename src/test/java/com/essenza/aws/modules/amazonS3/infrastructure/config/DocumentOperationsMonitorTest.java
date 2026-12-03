package com.essenza.aws.modules.amazonS3.infrastructure.config;

import com.essenza.aws.modules.amazonS3.application.output.monitoring.DocumentOperationsStats;
import com.essenza.aws.modules.amazonS3.application.output.monitoring.DocumentOperationsStats.Snapshot;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DocumentOperationsMonitorTest {

    private static final Instant NOW = Instant.parse("2026-12-01T15:00:00Z");

    private final DocumentOperationsStats stats = mock(DocumentOperationsStats.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final DocumentOperationsMonitor monitor = new DocumentOperationsMonitor(stats, registry, Clock.fixed(NOW, ZoneOffset.UTC));

    private double gauge(String name) {
        return registry.get(name).gauge().value();
    }

    @Test
    void publicaElEstadoComoGauges() {
        when(stats.snapshot(NOW)).thenReturn(new Snapshot(12, NOW.minus(Duration.ofMinutes(7)), 2,
                3, NOW.minus(Duration.ofMinutes(90)), 1));

        monitor.refresh();

        assertThat(gauge("documents.outbox.pending")).isEqualTo(12);
        assertThat(gauge("documents.outbox.oldest_pending_seconds")).isEqualTo(420);
        assertThat(gauge("documents.outbox.failed")).isEqualTo(2);
        assertThat(gauge("documents.scan.pending")).isEqualTo(3);
        assertThat(gauge("documents.scan.oldest_pending_seconds")).isEqualTo(5400);
        assertThat(gauge("documents.uploads.stuck")).isEqualTo(1);
    }

    @Test
    void sinPendientesLaAntiguedadEsCeroYSiLaBaseFallaConservaElUltimoValor() {
        when(stats.snapshot(any())).thenReturn(new Snapshot(0, null, 4, 0, null, 0));
        monitor.refresh();
        assertThat(gauge("documents.outbox.oldest_pending_seconds")).isZero();

        when(stats.snapshot(any())).thenThrow(new RuntimeException("bd caída"));
        monitor.refresh();

        assertThat(gauge("documents.outbox.failed")).isEqualTo(4);
    }
}
