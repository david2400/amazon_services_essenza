package com.essenza.aws.modules.amazonS3.infrastructure.outbound.persistence.mysql.amazon.managed_document;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;

/** Evento pendiente de publicar en SNS (patrón outbox). PENDING → SENDING → SENT | FAILED. */
@Data
@NoArgsConstructor
@Entity
@Table(name = "document_event_outbox",
        indexes = @Index(name = "idx_document_event_outbox_due", columnList = "status, next_attempt_at"))
public class DocumentEventOutboxEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id_document_event")
    private Long id;

    /** UUID que viaja en el mensaje para que el consumidor descarte duplicados. */
    @Column(name = "event_id", nullable = false, length = 36, updatable = false)
    private String eventId;

    @Column(name = "event_type", nullable = false, length = 40, updatable = false)
    private String eventType;

    @Column(name = "document_public_id", length = 36, updatable = false)
    private String documentPublicId;

    @Column(name = "payload_json", nullable = false, columnDefinition = "TEXT", updatable = false)
    private String payloadJson;

    @Column(name = "status", nullable = false, length = 10)
    private String status;

    @Column(name = "attempts", nullable = false)
    private int attempts;

    @Column(name = "next_attempt_at", nullable = false)
    private Instant nextAttemptAt;

    @Column(name = "claimed_at")
    private Instant claimedAt;

    @Column(name = "sent_at")
    private Instant sentAt;

    @Column(name = "last_error", length = 500)
    private String lastError;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
