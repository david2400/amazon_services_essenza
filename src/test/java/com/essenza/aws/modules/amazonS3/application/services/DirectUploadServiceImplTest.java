package com.essenza.aws.modules.amazonS3.application.services;

import com.essenza.aws.modules.amazonS3.application.input.files_amazon.DeleteFilesAmazonS3UseCase;
import com.essenza.aws.modules.amazonS3.application.output.repository.BucketAwsRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.DocumentAuditLog;
import com.essenza.aws.modules.amazonS3.application.output.repository.DocumentRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.ManagedDocumentRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.S3ObjectRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.StoredObjectRegistry;
import com.essenza.aws.modules.amazonS3.application.output.repository.UploadSessionRepository;
import com.essenza.aws.modules.amazonS3.application.output.storage.S3StorageGateway;
import com.essenza.aws.modules.amazonS3.domain.dto.bucketaws.BucketAwsDto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.FilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.InitiateUploadDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ManagedDocumentDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.UploadTicketDto;
import com.essenza.aws.modules.amazonS3.domain.dto.s3object.S3ObjectDto;
import com.essenza.aws.modules.amazonS3.domain.exception.DocumentNotReadyException;
import com.essenza.aws.modules.amazonS3.domain.model.DocumentStatus;
import com.essenza.aws.modules.amazonS3.domain.model.NewDocumentVersion;
import com.essenza.aws.modules.amazonS3.domain.model.PresignedUpload;
import com.essenza.aws.modules.amazonS3.domain.model.StoredObjectInfo;
import com.essenza.aws.modules.amazonS3.domain.model.UploadSession;
import com.essenza.aws.shared.config.AwsProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DirectUploadServiceImplTest {

    private static final long BUCKET_ID = 7L;
    private static final String BUCKET = "essenza-docs";
    private static final String UPLOAD_ID = "11111111-2222-3333-4444-555555555555";
    private static final String DOC_ID = "3f2a9c1e-5b7d-4e8a-9c21-7d4e5f6a8b90";
    private static final String KEY = "subsidio/tipo-3/2026/11/abc.pdf";
    private static final String SHA = "a".repeat(64);
    private static final Instant NOW = Instant.parse("2026-11-20T15:00:00Z");

    private UploadSessionRepository sessions;
    private ManagedDocumentRepository documents;
    private DocumentAuditLog auditLog;
    private BucketAwsRepository bucketCatalog;
    private DocumentRepository documentTypes;
    private S3ObjectRepository s3Objects;
    private StoredObjectRegistry objectRegistry;
    private S3StorageGateway storage;
    private DeleteFilesAmazonS3UseCase deleteFile;
    private String detectedType;
    private DirectUploadServiceImpl service;

    @BeforeEach
    void setUp() {
        sessions = mock(UploadSessionRepository.class);
        documents = mock(ManagedDocumentRepository.class);
        auditLog = mock(DocumentAuditLog.class);
        bucketCatalog = mock(BucketAwsRepository.class);
        documentTypes = mock(DocumentRepository.class);
        s3Objects = mock(S3ObjectRepository.class);
        objectRegistry = mock(StoredObjectRegistry.class);
        storage = mock(S3StorageGateway.class);
        deleteFile = mock(DeleteFilesAmazonS3UseCase.class);
        detectedType = "application/pdf";
        AwsProperties properties = new AwsProperties();
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        UploadContentValidator validator = new UploadContentValidator((in, name) -> detectedType, documentTypes, properties, meters);
        FileAccessPolicy policy = new FileAccessPolicy(Optional::empty, properties, meters);
        service = new DirectUploadServiceImpl(sessions, documents, auditLog, mock(DocumentEvents.class), bucketCatalog, documentTypes, s3Objects,
                objectRegistry, storage, validator, policy, deleteFile, properties,
                new PublicDocuments(properties, Clock.fixed(NOW, ZoneOffset.UTC)), meters, Clock.fixed(NOW, ZoneOffset.UTC));

        when(bucketCatalog.findById(BUCKET_ID)).thenReturn(Optional.of(
                BucketAwsDto.builder().id(BUCKET_ID).bucketName(BUCKET).bucketFolder("subsidio").build()));
        when(sessions.transition(anyString(), anyString(), anyString(), any())).thenReturn(true);
        when(storage.readPrefix(eq(BUCKET), anyString(), anyInt())).thenReturn(new byte[]{1, 2, 3});
        when(s3Objects.findByBucketAwsIdAndContentHash(anyLong(), anyString())).thenReturn(Optional.empty());
    }

    // ---------------------------------------------------------------- initiate

    @Test
    void iniciarCreaLaSesionConClaveDelServicioYFirmaElPut() {
        when(sessions.create(any())).thenAnswer(inv -> withId(inv.getArgument(0)));
        when(storage.presignPut(eq(BUCKET), anyString(), eq("application/pdf"), eq(3L), eq(SHA), any()))
                .thenReturn(new PresignedUpload("https://put", Map.of("x-amz-checksum-sha256", List.of("x")), NOW.plusSeconds(900)));

        UploadTicketDto ticket = service.initiate(request().sha256(SHA.toUpperCase()).build());

        assertThat(ticket.uploadId()).isEqualTo(UPLOAD_ID);
        assertThat(ticket.method()).isEqualTo("PUT");
        assertThat(ticket.url()).isEqualTo("https://put");
        ArgumentCaptor<UploadSession> saved = ArgumentCaptor.forClass(UploadSession.class);
        verify(sessions).create(saved.capture());
        assertThat(saved.getValue().objectKey()).matches("subsidio/general/2026/11/[0-9a-f-]{36}\\.pdf");
        assertThat(saved.getValue().sha256()).isEqualTo(SHA);
        assertThat(saved.getValue().expiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(15)));
    }

    @Test
    void iniciarRechazaTiposProhibidosSinCrearSesion() {
        assertThatThrownBy(() -> service.initiate(request().contentType("application/x-msdownload").build()))
                .isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(sessions, storage);
    }

    // ---------------------------------------------------------------- complete

    @Test
    void completarSinArchivoEnS3Responde409YDejaLaSesionPendiente() {
        when(sessions.findById(UPLOAD_ID)).thenReturn(Optional.of(session(UploadSession.PENDING, null)));
        when(storage.head(BUCKET, KEY)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.complete(UPLOAD_ID)).isInstanceOf(DocumentNotReadyException.class);

        verify(sessions).transition(UPLOAD_ID, UploadSession.PROCESSING, UploadSession.PENDING, null);
        verify(storage, never()).delete(anyString(), anyString());
    }

    @Test
    void completarConTamanoDistintoRechazaYBorraLoSubido() {
        when(sessions.findById(UPLOAD_ID)).thenReturn(Optional.of(session(UploadSession.PENDING, null)));
        when(storage.head(BUCKET, KEY)).thenReturn(Optional.of(new StoredObjectInfo(999L, checksum(), "\"e\"", "application/pdf")));

        assertThatThrownBy(() -> service.complete(UPLOAD_ID))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tamaño");

        verify(sessions).transition(UPLOAD_ID, UploadSession.PROCESSING, UploadSession.REJECTED, null);
        verify(storage).delete(BUCKET, KEY);
        verifyNoInteractions(objectRegistry, documents);
    }

    @Test
    void completarRechazaEjecutableDetectadoPorContenido() {
        detectedType = "application/x-msdownload";
        when(sessions.findById(UPLOAD_ID)).thenReturn(Optional.of(session(UploadSession.PENDING, null)));
        when(storage.head(BUCKET, KEY)).thenReturn(Optional.of(new StoredObjectInfo(3L, checksum(), "\"e\"", "application/pdf")));

        assertThatThrownBy(() -> service.complete(UPLOAD_ID)).isInstanceOf(IllegalArgumentException.class);

        verify(storage).delete(BUCKET, KEY);
        verifyNoInteractions(objectRegistry, documents);
    }

    @Test
    void completarRegistraObjetoReferenciaYDocumento() {
        when(sessions.findById(UPLOAD_ID)).thenReturn(Optional.of(session(UploadSession.PENDING, null)));
        when(storage.head(BUCKET, KEY)).thenReturn(Optional.of(new StoredObjectInfo(3L, checksum(), "\"e\"", "application/pdf")));
        when(objectRegistry.registerNewObject(any(), any())).thenReturn(FilesAmazonS3Dto.builder().id(500L).build());
        when(documents.createWithFirstVersion(any(), any())).thenReturn(
                ManagedDocumentDto.builder().id(DOC_ID).status(DocumentStatus.AVAILABLE).currentVersion(1).build());

        ManagedDocumentDto result = service.complete(UPLOAD_ID);

        assertThat(result.getId()).isEqualTo(DOC_ID);
        ArgumentCaptor<NewDocumentVersion> version = ArgumentCaptor.forClass(NewDocumentVersion.class);
        verify(documents).createWithFirstVersion(any(), version.capture());
        assertThat(version.getValue().fileId()).isEqualTo(500L);
        assertThat(version.getValue().mimeType()).isEqualTo("application/pdf");
        verify(sessions).transition(UPLOAD_ID, UploadSession.PROCESSING, UploadSession.COMPLETED, DOC_ID);
        verify(storage, never()).delete(anyString(), anyString());
    }

    @Test
    void completarConContenidoYaExistenteReutilizaElObjetoYBorraLaCopia() {
        when(sessions.findById(UPLOAD_ID)).thenReturn(Optional.of(session(UploadSession.PENDING, null)));
        when(storage.head(BUCKET, KEY)).thenReturn(Optional.of(new StoredObjectInfo(3L, checksum(), "\"e\"", "application/pdf")));
        when(s3Objects.findByBucketAwsIdAndContentHash(BUCKET_ID, SHA)).thenReturn(Optional.of(
                S3ObjectDto.builder().id(60L).bucketAwsId(BUCKET_ID).objectKey("subsidio/otro.pdf").contentHash(SHA).build()));
        when(objectRegistry.addReference(eq(60L), any())).thenReturn(Optional.of(FilesAmazonS3Dto.builder().id(501L).build()));
        when(documents.createWithFirstVersion(any(), any())).thenReturn(
                ManagedDocumentDto.builder().id(DOC_ID).status(DocumentStatus.AVAILABLE).currentVersion(1).build());

        service.complete(UPLOAD_ID);

        verify(storage).delete(BUCKET, KEY);
        verify(objectRegistry, never()).registerNewObject(any(), any());
    }

    @Test
    void completarDosVecesDevuelveElMismoDocumentoSinTocarS3() {
        when(sessions.findById(UPLOAD_ID)).thenReturn(Optional.of(session(UploadSession.COMPLETED, DOC_ID)));
        when(documents.findById(DOC_ID)).thenReturn(Optional.of(ManagedDocumentDto.builder().id(DOC_ID).build()));

        assertThat(service.complete(UPLOAD_ID).getId()).isEqualTo(DOC_ID);

        verifyNoInteractions(storage, objectRegistry);
        verify(sessions, never()).transition(anyString(), anyString(), anyString(), isNull());
    }

    @Test
    void completarUnaCargaVencidaLaMarcaYBorraLoSubido() {
        UploadSession expired = new UploadSession(UPLOAD_ID, BUCKET_ID, null, null, null, null, Map.of(), KEY,
                "a.pdf", "application/pdf", 3L, SHA, UploadSession.PENDING, NOW.minusSeconds(1), null);
        when(sessions.findById(UPLOAD_ID)).thenReturn(Optional.of(expired));

        assertThatThrownBy(() -> service.complete(UPLOAD_ID))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("venció");

        verify(sessions).transition(UPLOAD_ID, UploadSession.PENDING, UploadSession.EXPIRED, null);
        verify(storage).delete(BUCKET, KEY);
    }

    // ---------------------------------------------------------------- helpers

    private static InitiateUploadDto.InitiateUploadDtoBuilder request() {
        return InitiateUploadDto.builder().bucketAwsId(BUCKET_ID).fileName("cedula.pdf")
                .contentType("application/pdf").sizeBytes(3L).sha256(SHA);
    }

    private static UploadSession withId(UploadSession s) {
        return new UploadSession(UPLOAD_ID, s.bucketAwsId(), s.documentId(), s.documentTypeId(), s.businessEntity(),
                s.businessId(), s.metadata(), s.objectKey(), s.originalName(), s.declaredContentType(), s.sizeBytes(),
                s.sha256(), s.status(), s.expiresAt(), null);
    }

    private static UploadSession session(String status, String resultDocumentId) {
        return new UploadSession(UPLOAD_ID, BUCKET_ID, null, null, null, null, Map.of(), KEY, "cedula.pdf",
                "application/pdf", 3L, SHA, status, NOW.plusSeconds(600), resultDocumentId);
    }

    private static String checksum() {
        return Base64.getEncoder().encodeToString(HexFormat.of().parseHex(SHA));
    }
}
