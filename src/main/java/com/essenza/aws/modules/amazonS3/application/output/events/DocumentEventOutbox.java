package com.essenza.aws.modules.amazonS3.application.output.events;

import com.essenza.aws.modules.amazonS3.domain.model.DocumentEvent;

import java.time.Instant;
import java.util.List;

/**
 * Cola persistente de eventos pendientes de publicar. Si SNS no está disponible el evento espera aquí
 * y se reintenta; no se pierde.
 */
public interface DocumentEventOutbox {

    void enqueue(DocumentEvent event);

    /**
     * Reserva hasta {@code limit} eventos listos para enviar (SKIP LOCKED: varias instancias no toman
     * los mismos). Los reservados hace más de {@code staleAfter} sin confirmar se vuelven a ofrecer.
     */
    List<PendingEvent> claim(Instant now, Instant staleBefore, int limit);

    void markSent(Long id);

    /** Registra el fallo; con {@code giveUp} el evento queda FAILED y no se reintenta más. */
    void markFailed(Long id, String error, Instant nextAttemptAt, boolean giveUp);

    /** Borra los eventos ya enviados antes de {@code before} (la tabla no crece sin límite). */
    long purgeSent(Instant before);

    record PendingEvent(Long id, String eventId, DocumentEvent event, int attempts) {
    }
}
