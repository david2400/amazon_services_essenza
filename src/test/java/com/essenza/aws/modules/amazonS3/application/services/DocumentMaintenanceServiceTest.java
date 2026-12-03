package com.essenza.aws.modules.amazonS3.application.services;

import com.essenza.aws.modules.amazonS3.application.input.files_amazon.DeleteFilesAmazonS3UseCase;
import com.essenza.aws.modules.amazonS3.application.output.events.DocumentEventOutbox;
import com.essenza.aws.modules.amazonS3.application.output.events.DocumentEventPublisher;
import com.essenza.aws.modules.amazonS3.domain.model.DocumentEvent;
import com.essenza.aws.modules.amazonS3.application.output.repository.BucketAwsRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.DocumentAuditLog;
import com.essenza.aws.modules.amazonS3.application.output.repository.FilesAmazonS3Repository;
import com.essenza.aws.modules.amazonS3.application.output.repository.ManagedDocumentRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.ManagedDocumentRepository.PendingScan;
import com.essenza.aws.modules.amazonS3.application.output.repository.S3ObjectRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.UploadSessionRepository;
import com.essenza.aws.modules.amazonS3.application.output.storage.S3StorageGateway;
import com.essenza.aws.modules.amazonS3.domain.dto.bucketaws.BucketAwsDto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.FilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.s3object.S3ObjectDto;
import com.essenza.aws.modules.amazonS3.domain.model.UploadSession;
import com.essenza.aws.shared.config.AwsProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DocumentMaintenanceServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-20T15:00:00Z");
    private static final String DOC_ID = "3f2a9c1e-5b7d-4e8a-9c21-7d4e5f6a8b90";

    private ManagedDocumentRepository documents;
    private UploadSessionRepository sessions;
    private FilesAmazonS3Repository files;
    private S3ObjectRepository s3Objects;
    private BucketAwsRepository bucketCatalog;
    private S3StorageGateway storage;
    private DeleteFilesAmazonS3UseCase deleteFile;
    private DocumentAuditLog auditLog;
    private AwsProperties properties;
    private DocumentEventOutbox outbox;
    private DocumentEventPublisher publisher;
    private DocumentMaintenanceService service;

    @BeforeEach
    void setUp() {
        documents = mock(ManagedDocumentRepository.class);
        sessions = mock(UploadSessionRepository.class);
        files = mock(FilesAmazonS3Repository.class);
        s3Objects = mock(S3ObjectRepository.class);
        bucketCatalog = mock(BucketAwsRepository.class);
        storage = mock(S3StorageGateway.class);
        deleteFile = mock(DeleteFilesAmazonS3UseCase.class);
        auditLog = mock(DocumentAuditLog.class);
        properties = new AwsProperties();
        outbox = mock(DocumentEventOutbox.class);
        publisher = mock(DocumentEventPublisher.class);
        service = new DocumentMaintenanceService(documents, sessions, files, s3Objects, bucketCatalog, storage,
                deleteFile, auditLog, mock(DocumentEvents.class), outbox, publisher, properties, new SimpleMeterRegistry(), Clock.fixed(NOW, ZoneOffset.UTC),
                com.essenza.aws.modules.amazonS3.application.output.transaction.TransactionRunner.direct());
        when(bucketCatalog.findById(7L)).thenReturn(Optional.of(BucketAwsDto.builder().id(7L).bucketName("b").build()));
    }

    @Test
    void purgaLiberaLasReferenciasDeLosDocumentosBorradosHaceMasDe30Dias() {
        when(documents.findPurgeCandidates(eq(NOW.minus(Duration.ofDays(30))), anyInt())).thenReturn(List.of(DOC_ID));
        when(documents.markPurged(DOC_ID)).thenReturn(List.of(500L, 501L));

        assertThat(service.purgeDeletedDocuments()).isEqualTo(1);

        verify(deleteFile).deleteById(500L);
        verify(deleteFile).deleteById(501L);
        verify(auditLog).record(DOC_ID, null, "PURGED");
    }

    @Test
    void purgaNoTocaDocumentosConRetencionLegal() {
        when(documents.findPurgeCandidates(any(), anyInt())).thenReturn(List.of(DOC_ID));
        // markPurged devuelve vacío cuando el documento tiene retención legal o ya no está DELETED.
        when(documents.markPurged(DOC_ID)).thenReturn(List.of());

        assertThat(service.purgeDeletedDocuments()).isZero();

        verifyNoInteractions(deleteFile);
    }

    @Test
    void antivirusApagadoNoConsultaNada() {
        assertThat(service.resolvePendingScans()).isZero();

        verifyNoInteractions(storage);
        verify(documents, never()).findPendingScans(anyInt());
    }

    @Test
    void antivirusLimpioDejaLaVersionDisponible() {
        properties.getS3().getScan().setMode(AwsProperties.S3.Scan.Mode.GUARDDUTY);
        pending();
        when(storage.tags("b", "docs/x.pdf")).thenReturn(Map.of("GuardDutyMalwareScanStatus", "NO_THREATS_FOUND"));

        assertThat(service.resolvePendingScans()).isEqualTo(1);

        verify(documents).resolveScan(9L, true);
        verify(deleteFile, never()).deleteById(anyLong());
    }

    @Test
    void antivirusConAmenazaRechazaYLiberaLaReferencia() {
        properties.getS3().getScan().setMode(AwsProperties.S3.Scan.Mode.GUARDDUTY);
        pending();
        when(storage.tags("b", "docs/x.pdf")).thenReturn(Map.of("GuardDutyMalwareScanStatus", "THREATS_FOUND"));

        service.resolvePendingScans();

        verify(documents).resolveScan(9L, false);
        verify(deleteFile).deleteById(500L);
        verify(auditLog).record(DOC_ID, 1, "SCAN_THREAT");
    }

    @Test
    void antivirusSinResultadoTodaviaNoDecide() {
        properties.getS3().getScan().setMode(AwsProperties.S3.Scan.Mode.GUARDDUTY);
        pending();
        when(storage.tags("b", "docs/x.pdf")).thenReturn(Map.of());

        assertThat(service.resolvePendingScans()).isZero();

        verify(documents, never()).resolveScan(anyLong(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void cargasVencidasSeMarcanYSeBorraLoSubido() {
        UploadSession expired = new UploadSession("u-1", 7L, null, null, null, null, Map.of(), "docs/tmp.pdf",
                "a.pdf", "application/pdf", 3L, "a".repeat(64), UploadSession.PENDING, NOW.minusSeconds(60), null);
        when(sessions.findExpired(eq(NOW), anyInt())).thenReturn(List.of(expired));
        when(sessions.transition("u-1", UploadSession.PENDING, UploadSession.EXPIRED, null)).thenReturn(true);

        assertThat(service.expireAbandonedUploads()).isEqualTo(1);

        verify(storage).delete("b", "docs/tmp.pdf");
    }

    @Test
    void outboxPublicaYMarcaEnviado() {
        DocumentEvent event = new DocumentEvent(DocumentEvent.AVAILABLE, DOC_ID, 7L, 10, null, null, 1, null, NOW);
        when(outbox.claim(eq(NOW), any(), anyInt())).thenReturn(List.of(new DocumentEventOutbox.PendingEvent(1L, "ev-1", event, 0)));

        assertThat(service.publishPendingEvents()).isEqualTo(1);

        verify(publisher).publish("ev-1", event);
        verify(outbox).markSent(1L);
    }

    @Test
    void outboxReintentaConEsperaExponencialYSeRindeAlIntento20() {
        DocumentEvent event = new DocumentEvent(DocumentEvent.AVAILABLE, DOC_ID, 7L, 10, null, null, 1, null, NOW);
        when(outbox.claim(eq(NOW), any(), anyInt())).thenReturn(List.of(
                new DocumentEventOutbox.PendingEvent(1L, "ev-1", event, 2),
                new DocumentEventOutbox.PendingEvent(2L, "ev-2", event, 19)));
        org.mockito.Mockito.doThrow(new IllegalStateException("sns caído")).when(publisher).publish(anyString(), any());

        assertThat(service.publishPendingEvents()).isZero();

        // Tercer intento fallido: espera 4 minutos.
        verify(outbox).markFailed(eq(1L), anyString(), eq(NOW.plus(Duration.ofMinutes(4))), eq(false));
        // Vigésimo intento fallido: FAILED.
        verify(outbox).markFailed(eq(2L), anyString(), any(), eq(true));
        verify(outbox, never()).markSent(anyLong());
    }

    private void pending() {
        when(documents.findPendingScans(anyInt())).thenReturn(List.of(new PendingScan(9L, DOC_ID, 1, 500L, NOW.minusSeconds(60))));
        when(files.findById(500L)).thenReturn(Optional.of(FilesAmazonS3Dto.builder().id(500L).bucketAwsId(7L).s3ObjectId(60L).build()));
        when(s3Objects.findById(60L)).thenReturn(Optional.of(S3ObjectDto.builder().id(60L).bucketAwsId(7L).objectKey("docs/x.pdf").build()));
        when(storage.tags(anyString(), anyString())).thenReturn(Map.of());
    }
}
