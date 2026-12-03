package com.essenza.aws.modules.amazonS3.infrastructure.outbound.events;

import com.essenza.aws.modules.amazonS3.application.output.events.DocumentEventPublisher;
import com.essenza.aws.modules.amazonS3.domain.model.DocumentEvent;
import com.essenza.aws.shared.config.AwsProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.MessageAttributeValue;
import software.amazon.awssdk.services.sns.model.PublishRequest;

import java.util.HashMap;
import java.util.Map;

/**
 * Publica en el tópico SNS {@code aws.s3.events.topic-arn} (variable AWS_S3_EVENTS_TOPIC_ARN).
 * Sin tópico configurado no hace nada. Atributos: {@code eventId} (para descartar duplicados),
 * {@code eventType}, {@code applicationId} y {@code bucketAwsId} (para filtrar suscripciones).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SnsDocumentEventPublisher implements DocumentEventPublisher {

    private final SnsClient snsClient;
    private final ObjectMapper objectMapper;
    private final AwsProperties awsProperties;
    private final MeterRegistry meterRegistry;

    @Override
    public void publish(String eventId, DocumentEvent event) {
        String topicArn = awsProperties.getS3().getEvents().getTopicArn();
        if (topicArn == null || topicArn.isBlank()) {
            log.debug("Sin tópico de eventos configurado: {} del documento {} no se publica", event.type(), event.documentId());
            return;
        }
        try {
            Map<String, MessageAttributeValue> attributes = new HashMap<>();
            attributes.put("eventId", text(eventId));
            attributes.put("eventType", text(event.type()));
            if (event.applicationId() != null) {
                attributes.put("applicationId", text(String.valueOf(event.applicationId())));
            }
            if (event.bucketAwsId() != null) {
                attributes.put("bucketAwsId", text(String.valueOf(event.bucketAwsId())));
            }
            if (event.requestId() != null) {
                attributes.put("requestId", text(event.requestId()));
            }
            snsClient.publish(PublishRequest.builder()
                    .topicArn(topicArn.trim())
                    .subject(event.type())
                    .message(objectMapper.writeValueAsString(event))
                    .messageAttributes(attributes)
                    .build());
            meterRegistry.counter("documents.events.published", "type", event.type(), "result", "success").increment();
        } catch (Exception e) {
            meterRegistry.counter("documents.events.published", "type", event.type(), "result", "error").increment();
            // El outbox lo reintenta.
            throw new IllegalStateException("No se pudo publicar " + event.type() + " en SNS: " + e.getMessage(), e);
        }
    }

    private static MessageAttributeValue text(String value) {
        return MessageAttributeValue.builder().dataType("String").stringValue(value).build();
    }
}
