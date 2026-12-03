package com.essenza.aws.modules.amazonS3.application.output.monitoring;

import java.time.Instant;

/** Estado operativo de los procesos en segundo plano, leído de la base (para métricas y alertas). */
public interface DocumentOperationsStats {

    Snapshot snapshot(Instant now);

    /**
     * @param outboxPending      eventos esperando publicarse en SNS
     * @param oldestPendingEvent creación del evento pendiente más viejo (null si no hay)
     * @param outboxFailed       eventos que agotaron los reintentos (requieren revisión)
     * @param scansPending       versiones esperando el antivirus
     * @param oldestPendingScan  creación de la versión pendiente más vieja (null si no hay)
     * @param uploadsStuck       cargas directas en PROCESSING hace más de 15 minutos
     */
    record Snapshot(long outboxPending, Instant oldestPendingEvent, long outboxFailed,
                    long scansPending, Instant oldestPendingScan, long uploadsStuck) {

        public static final Snapshot EMPTY = new Snapshot(0, null, 0, 0, null, 0);
    }
}
