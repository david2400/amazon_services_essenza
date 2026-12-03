package com.essenza.aws.modules.amazonS3.domain.model;

import java.time.Instant;

/**
 * Evento de dominio publicado en SNS para que los aplicativos reaccionen sin consultar.
 *
 * @param type          DocumentAvailable, DocumentRejected, DocumentDeleted o DocumentPurged
 * @param applicationId bucket_aws.application_id del proyecto dueño (para filtrar suscripciones)
 * @param reason        motivo del rechazo (solo DocumentRejected)
 * @param requestId     X-Request-Id de la petición (o id de la tarea programada) que causó el evento
 */
public record DocumentEvent(String type,
                            String documentId,
                            Long bucketAwsId,
                            Integer applicationId,
                            String businessEntity,
                            String businessId,
                            Integer versionNo,
                            String reason,
                            Instant occurredAt,
                            String requestId) {

    public DocumentEvent(String type, String documentId, Long bucketAwsId, Integer applicationId,
                         String businessEntity, String businessId, Integer versionNo, String reason,
                         Instant occurredAt) {
        this(type, documentId, bucketAwsId, applicationId, businessEntity, businessId, versionNo, reason,
                occurredAt, null);
    }

    public static final String AVAILABLE = "DocumentAvailable";
    public static final String REJECTED = "DocumentRejected";
    public static final String DELETED = "DocumentDeleted";
    public static final String PURGED = "DocumentPurged";
}
