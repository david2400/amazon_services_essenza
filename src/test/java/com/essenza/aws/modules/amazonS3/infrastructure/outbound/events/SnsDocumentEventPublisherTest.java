package com.essenza.aws.modules.amazonS3.infrastructure.outbound.events;

import com.essenza.aws.modules.amazonS3.domain.model.DocumentEvent;
import com.essenza.aws.shared.config.AwsProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.PublishRequest;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class SnsDocumentEventPublisherTest {

    private final SnsClient sns = mock(SnsClient.class);
    private final AwsProperties properties = new AwsProperties();
    private final SnsDocumentEventPublisher publisher = new SnsDocumentEventPublisher(
            sns, new ObjectMapper().registerModule(new JavaTimeModule()), properties, new SimpleMeterRegistry());

    private static final DocumentEvent EVENT = new DocumentEvent(DocumentEvent.AVAILABLE, "doc-1", 7L, 10,
            "AFILIADO", "123", 1, null, Instant.parse("2026-11-20T15:00:00Z"), "notif-req-0001");

    @Test
    void sinTopicoConfiguradoNoPublica() {
        publisher.publish("ev-1", EVENT);

        verify(sns, never()).publish(any(PublishRequest.class));
    }

    @Test
    void publicaConAtributosParaFiltrarPorAplicativo() {
        properties.getS3().getEvents().setTopicArn("arn:aws:sns:us-east-1:123456789012:documentos");

        publisher.publish("ev-1", EVENT);

        ArgumentCaptor<PublishRequest> request = ArgumentCaptor.forClass(PublishRequest.class);
        verify(sns).publish(request.capture());
        assertThat(request.getValue().topicArn()).isEqualTo("arn:aws:sns:us-east-1:123456789012:documentos");
        assertThat(request.getValue().messageAttributes().get("eventId").stringValue()).isEqualTo("ev-1");
        assertThat(request.getValue().messageAttributes().get("eventType").stringValue()).isEqualTo("DocumentAvailable");
        assertThat(request.getValue().messageAttributes().get("applicationId").stringValue()).isEqualTo("10");
        assertThat(request.getValue().messageAttributes().get("requestId").stringValue()).isEqualTo("notif-req-0001");
        assertThat(request.getValue().message()).contains("\"documentId\":\"doc-1\"");
    }

    @Test
    void siSnsFallaLanzaParaQueElOutboxReintente() {
        properties.getS3().getEvents().setTopicArn("arn:aws:sns:us-east-1:123456789012:documentos");
        when(sns.publish(any(PublishRequest.class))).thenThrow(new RuntimeException("sns caído"));

        assertThatThrownBy(() -> publisher.publish("ev-1", EVENT)).isInstanceOf(IllegalStateException.class);
    }
}
