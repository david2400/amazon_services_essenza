package com.essenza.aws.modules.amazonS3.application.services;

import com.essenza.aws.modules.amazonS3.application.output.events.DocumentEventOutbox;
import com.essenza.aws.modules.amazonS3.application.output.repository.BucketAwsRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.ManagedDocumentRepository;
import com.essenza.aws.modules.amazonS3.domain.dto.bucketaws.BucketAwsDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ManagedDocumentDto;
import com.essenza.aws.modules.amazonS3.domain.model.DocumentEvent;
import com.essenza.aws.shared.config.AwsProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DocumentEventsTest {

    private static final Instant NOW = Instant.parse("2026-11-20T15:00:00Z");

    private final DocumentEventOutbox outbox = mock(DocumentEventOutbox.class);
    private final ManagedDocumentRepository documents = mock(ManagedDocumentRepository.class);
    private final BucketAwsRepository buckets = mock(BucketAwsRepository.class);
    private final AwsProperties properties = new AwsProperties();
    private final DocumentEvents events = new DocumentEvents(outbox, documents, buckets, properties, Clock.fixed(NOW, ZoneOffset.UTC));

    @BeforeEach
    void setUp() {
        properties.getS3().getEvents().setTopicArn("arn:aws:sns:us-east-1:123456789012:documentos");
    }

    @Test
    void encolaElEventoConElAplicativoDelBucketParaFiltrarSuscripciones() {
        when(buckets.findById(7L)).thenReturn(Optional.of(BucketAwsDto.builder().id(7L).applicationId(10).build()));

        events.available(ManagedDocumentDto.builder().id("doc-1").bucketAwsId(7L)
                .businessEntity("AFILIADO").businessId("123").build(), 2);

        ArgumentCaptor<DocumentEvent> event = ArgumentCaptor.forClass(DocumentEvent.class);
        verify(outbox).enqueue(event.capture());
        assertThat(event.getValue().type()).isEqualTo(DocumentEvent.AVAILABLE);
        assertThat(event.getValue().applicationId()).isEqualTo(10);
        assertThat(event.getValue().businessId()).isEqualTo("123");
        assertThat(event.getValue().versionNo()).isEqualTo(2);
        assertThat(event.getValue().occurredAt()).isEqualTo(NOW);
    }

    @Test
    void sinTopicoConfiguradoNoEncolaNada() {
        properties.getS3().getEvents().setTopicArn("");

        events.deleted(ManagedDocumentDto.builder().id("doc-1").bucketAwsId(7L).build());

        verifyNoInteractions(outbox);
    }

    @Test
    void unFalloAlEncolarSePropagaParaRevertirLaOperacion() {
        when(buckets.findById(7L)).thenReturn(Optional.empty());
        doThrow(new RuntimeException("bd caída")).when(outbox).enqueue(any());

        // Se llama dentro de la transacción del cambio: la excepción la revierte.
        assertThatCode(() -> events.deleted(ManagedDocumentDto.builder().id("doc-1").bucketAwsId(7L).build()))
                .hasMessage("bd caída");
    }
}
