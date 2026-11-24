package com.essenza.aws.modules.amazonS3.infrastructure.outbound.repositories.managed_document;

import com.essenza.aws.modules.amazonS3.application.output.events.DocumentEventOutbox;
import com.essenza.aws.modules.amazonS3.domain.model.DocumentEvent;
import com.essenza.aws.modules.amazonS3.infrastructure.outbound.persistence.mysql.amazon.managed_document.DocumentEventOutboxEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class DocumentEventOutboxAdapter implements DocumentEventOutbox {

    static final String PENDING = "PENDING";
    static final String SENDING = "SENDING";
    static final String SENT = "SENT";
    static final String FAILED = "FAILED";

    private final JpaDocumentEventOutboxRepository outbox;
    private final ObjectMapper objectMapper;

    @Override
    @Transactional
    public void enqueue(DocumentEvent event) {
        DocumentEventOutboxEntity entity = new DocumentEventOutboxEntity();
        entity.setEventId(UUID.randomUUID().toString());
        entity.setEventType(event.type());
        entity.setDocumentPublicId(event.documentId());
        entity.setPayloadJson(toJson(event));
        entity.setStatus(PENDING);
        entity.setAttempts(0);
        entity.setNextAttemptAt(event.occurredAt() != null ? event.occurredAt() : Instant.now());
        outbox.save(entity);
    }

    @Override
    @Transactional
    public List<PendingEvent> claim(Instant now, Instant staleBefore, int limit) {
        List<PendingEvent> claimed = new ArrayList<>();
        for (DocumentEventOutboxEntity entity : outbox.findDue(now, staleBefore, PageRequest.of(0, limit))) {
            entity.setStatus(SENDING);
            entity.setClaimedAt(now);
            outbox.save(entity);
            claimed.add(new PendingEvent(entity.getId(), entity.getEventId(), fromJson(entity.getPayloadJson()),
                    entity.getAttempts()));
        }
        return claimed;
    }

    @Override
    @Transactional
    public void markSent(Long id) {
        outbox.findById(id).ifPresent(entity -> {
            entity.setStatus(SENT);
            entity.setSentAt(Instant.now());
            entity.setLastError(null);
            outbox.save(entity);
        });
    }

    @Override
    @Transactional
    public void markFailed(Long id, String error, Instant nextAttemptAt, boolean giveUp) {
        outbox.findById(id).ifPresent(entity -> {
            entity.setAttempts(entity.getAttempts() + 1);
            entity.setStatus(giveUp ? FAILED : PENDING);
            entity.setNextAttemptAt(nextAttemptAt);
            entity.setClaimedAt(null);
            entity.setLastError(error == null ? null : error.substring(0, Math.min(500, error.length())));
            outbox.save(entity);
        });
    }

    @Override
    @Transactional
    public long purgeSent(Instant before) {
        return outbox.deleteByStatusAndSentAtBefore(SENT, before);
    }

    private String toJson(DocumentEvent event) {
        try {
            return objectMapper.writeValueAsString(event);
        } catch (IOException e) {
            throw new IllegalStateException("No se pudo serializar el evento " + event.type(), e);
        }
    }

    private DocumentEvent fromJson(String json) {
        try {
            return objectMapper.readValue(json, DocumentEvent.class);
        } catch (IOException e) {
            throw new IllegalStateException("Evento inválido en document_event_outbox", e);
        }
    }
}
