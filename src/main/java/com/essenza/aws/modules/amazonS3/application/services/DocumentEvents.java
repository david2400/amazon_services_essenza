package com.essenza.aws.modules.amazonS3.application.services;

import com.essenza.aws.modules.amazonS3.application.output.events.DocumentEventOutbox;
import com.essenza.aws.shared.config.AwsProperties;
import com.essenza.aws.modules.amazonS3.application.output.repository.BucketAwsRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.ManagedDocumentRepository;
import com.essenza.aws.modules.amazonS3.domain.dto.bucketaws.BucketAwsDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ManagedDocumentDto;
import com.essenza.aws.modules.amazonS3.domain.model.DocumentEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;

/**
 * Arma los eventos de documentos y los deja en el outbox ({@code document_event_outbox}); una tarea
 * programada los publica en SNS con reintentos, así una caída de SNS no los pierde. Se llama después
 * de que el cambio quedó guardado. Sin tópico configurado no se encola nada.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DocumentEvents {

    private final DocumentEventOutbox outbox;
    private final ManagedDocumentRepository documents;
    private final BucketAwsRepository bucketCatalog;
    private final AwsProperties awsProperties;
    private final Clock clock;

    public void available(ManagedDocumentDto document, Integer versionNo) {
        publish(DocumentEvent.AVAILABLE, document, versionNo, null);
    }

    public void deleted(ManagedDocumentDto document) {
        publish(DocumentEvent.DELETED, document, document.getCurrentVersion(), null);
    }

    /** Para tareas programadas que solo conocen el id: carga el documento para completar el evento. */
    public void byId(String type, String documentId, Integer versionNo, String reason) {
        try {
            documents.findById(documentId).ifPresent(document -> publish(type, document, versionNo, reason));
        } catch (RuntimeException e) {
            log.warn("No se pudo preparar el evento {} del documento {}: {}", type, documentId, e.getMessage());
        }
    }

    private void publish(String type, ManagedDocumentDto document, Integer versionNo, String reason) {
        String topicArn = awsProperties.getS3().getEvents().getTopicArn();
        if (topicArn == null || topicArn.isBlank()) {
            return;
        }
        try {
            Integer applicationId = bucketCatalog.findById(document.getBucketAwsId())
                    .map(BucketAwsDto::getApplicationId)
                    .orElse(null);
            outbox.enqueue(new DocumentEvent(type, document.getId(), document.getBucketAwsId(), applicationId,
                    document.getBusinessEntity(), document.getBusinessId(), versionNo, reason, Instant.now(clock)));
        } catch (RuntimeException e) {
            log.error("No se pudo encolar el evento {} del documento {}: {}", type, document.getId(), e.getMessage());
        }
    }
}
