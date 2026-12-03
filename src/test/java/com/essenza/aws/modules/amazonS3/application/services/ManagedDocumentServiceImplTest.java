package com.essenza.aws.modules.amazonS3.application.services;

import com.essenza.aws.modules.amazonS3.application.input.files_amazon.CreatePresignedGetUrlUseCase;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.DeleteFilesAmazonS3UseCase;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.DownloadFileUseCase;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.UploadFileUseCase;
import com.essenza.aws.modules.amazonS3.application.output.repository.BucketAwsRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.DocumentAuditLog;
import com.essenza.aws.modules.amazonS3.application.output.repository.DocumentRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.ManagedDocumentRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.S3ObjectRepository;
import com.essenza.aws.modules.amazonS3.domain.dto.bucketaws.BucketAwsDto;
import com.essenza.aws.modules.amazonS3.domain.dto.document.DocumentDto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.CreateFilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.FilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.CreateManagedDocumentDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.DocumentDownloadUrlDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.DocumentSearchCriteria;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.DocumentVersionDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ManagedDocumentDto;
import com.essenza.aws.modules.amazonS3.domain.dto.s3object.S3ObjectDto;
import com.essenza.aws.modules.amazonS3.domain.model.Caller;
import com.essenza.aws.modules.amazonS3.domain.model.DocumentStatus;
import com.essenza.aws.modules.amazonS3.domain.model.NewDocument;
import com.essenza.aws.modules.amazonS3.domain.model.NewDocumentVersion;
import com.essenza.aws.shared.config.AwsProperties;
import com.essenza.aws.shared.exceptions.NotFoundException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Pageable;
import org.springframework.mock.web.MockMultipartFile;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ManagedDocumentServiceImplTest {

    private static final long BUCKET_ID = 7L;
    private static final String DOC_ID = "3f2a9c1e-5b7d-4e8a-9c21-7d4e5f6a8b90";
    private static final Instant NOW = Instant.parse("2026-11-20T15:00:00Z");

    private ManagedDocumentRepository documents;
    private DocumentAuditLog auditLog;
    private DocumentEvents events;
    private BucketAwsRepository bucketCatalog;
    private DocumentRepository documentTypes;
    private S3ObjectRepository s3Objects;
    private UploadFileUseCase uploadFile;
    private DeleteFilesAmazonS3UseCase deleteFile;
    private CreatePresignedGetUrlUseCase presignFile;
    private DownloadFileUseCase downloadFile;
    private ManagedDocumentServiceImpl service;

    @BeforeEach
    void setUp() {
        documents = mock(ManagedDocumentRepository.class);
        auditLog = mock(DocumentAuditLog.class);
        events = mock(DocumentEvents.class);
        bucketCatalog = mock(BucketAwsRepository.class);
        documentTypes = mock(DocumentRepository.class);
        s3Objects = mock(S3ObjectRepository.class);
        uploadFile = mock(UploadFileUseCase.class);
        deleteFile = mock(DeleteFilesAmazonS3UseCase.class);
        presignFile = mock(CreatePresignedGetUrlUseCase.class);
        downloadFile = mock(DownloadFileUseCase.class);
        service = newService(policy(AwsProperties.S3.Authorization.Mode.OBSERVE, Optional.empty()));

        when(bucketCatalog.findById(BUCKET_ID)).thenReturn(Optional.of(
                BucketAwsDto.builder().id(BUCKET_ID).bucketName("essenza-docs").bucketFolder("subsidio/").applicationId(10).build()));
    }

    // ----------------------------------------------------------------- create

    @Test
    void crearDecideLaCarpetaYGuardaLaVersionUnoConElTipoDetectado() {
        when(documentTypes.findById(3)).thenReturn(Optional.of(DocumentDto.builder().validityDays(30).build()));
        when(uploadFile.upload(any(), eq("essenza-docs"), anyString(), any())).thenReturn(storedFile(500L, 60L));
        when(s3Objects.findById(60L)).thenReturn(Optional.of(S3ObjectDto.builder().id(60L).contentType("application/pdf").build()));
        when(documents.createWithFirstVersion(any(), any())).thenReturn(document(DocumentStatus.AVAILABLE));

        service.create(CreateManagedDocumentDto.builder().bucketAwsId(BUCKET_ID).documentTypeId(3)
                .businessEntity("AFILIADO").businessId("123").build(), pdf("C:\\Users\\ana\\cedula.pdf"));

        ArgumentCaptor<String> folder = ArgumentCaptor.forClass(String.class);
        verify(uploadFile).upload(any(), eq("essenza-docs"), folder.capture(), any(CreateFilesAmazonS3Dto.class));
        assertThat(folder.getValue()).isEqualTo("subsidio/tipo-3/2026/11");

        ArgumentCaptor<NewDocument> doc = ArgumentCaptor.forClass(NewDocument.class);
        ArgumentCaptor<NewDocumentVersion> version = ArgumentCaptor.forClass(NewDocumentVersion.class);
        verify(documents).createWithFirstVersion(doc.capture(), version.capture());
        assertThat(doc.getValue().businessId()).isEqualTo("123");
        assertThat(doc.getValue().expiresAt()).isEqualTo(NOW.plus(Duration.ofDays(30)));
        assertThat(version.getValue().fileId()).isEqualTo(500L);
        assertThat(version.getValue().mimeType()).isEqualTo("application/pdf");
        assertThat(version.getValue().originalName()).isEqualTo("cedula.pdf");
        verify(auditLog).record(DOC_ID, 1, "CREATED");
    }

    @Test
    void siFallaElRegistroDelDocumentoSeBorraLaReferenciaSubida() {
        when(uploadFile.upload(any(), anyString(), anyString(), any())).thenReturn(storedFile(500L, 60L));
        when(documents.createWithFirstVersion(any(), any())).thenThrow(new RuntimeException("db down"));

        assertThatThrownBy(() -> service.create(
                CreateManagedDocumentDto.builder().bucketAwsId(BUCKET_ID).build(), pdf("a.pdf")))
                .hasMessageContaining("db down");

        verify(deleteFile).deleteById(500L);
        verify(auditLog, never()).record(anyString(), any(), anyString());
    }

    @Test
    void crearRechazaTipoDocumentalInexistenteSinSubirNada() {
        when(documentTypes.findById(99)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(
                CreateManagedDocumentDto.builder().bucketAwsId(BUCKET_ID).documentTypeId(99).build(), pdf("a.pdf")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no existe");

        verifyNoInteractions(uploadFile);
    }

    @Test
    void crearRechazaMetadataConValoresDemasiadoLargos() {
        assertThatThrownBy(() -> service.create(CreateManagedDocumentDto.builder().bucketAwsId(BUCKET_ID)
                .metadata(Map.of("nota", "x".repeat(300))).build(), pdf("a.pdf")))
                .isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(uploadFile);
    }

    // ------------------------------------------------------------ versiones

    @Test
    void agregarVersionAUnDocumentoBorradoResponde404() {
        when(documents.findById(DOC_ID)).thenReturn(Optional.of(document(DocumentStatus.DELETED)));

        assertThatThrownBy(() -> service.addVersion(DOC_ID, pdf("b.pdf")))
                .isInstanceOf(NotFoundException.class);

        verifyNoInteractions(uploadFile);
    }

    @Test
    void agregarVersionSubeYRegistraBajoElMismoDocumento() {
        when(documents.findById(DOC_ID)).thenReturn(Optional.of(document(DocumentStatus.AVAILABLE)));
        when(uploadFile.upload(any(), eq("essenza-docs"), anyString(), any())).thenReturn(storedFile(501L, null));
        ManagedDocumentDto v2 = document(DocumentStatus.AVAILABLE);
        v2.setCurrentVersion(2);
        when(documents.addVersion(eq(DOC_ID), any())).thenReturn(v2);

        ManagedDocumentDto result = service.addVersion(DOC_ID, pdf("b.pdf"));

        assertThat(result.getCurrentVersion()).isEqualTo(2);
        verify(auditLog).record(DOC_ID, 2, "VERSION_ADDED");
    }

    // ------------------------------------------------------------- descarga

    @Test
    void urlDeDescargaUsaLaReferenciaInternaYQuedaAuditada() {
        when(documents.findById(DOC_ID)).thenReturn(Optional.of(document(DocumentStatus.AVAILABLE)));
        when(documents.findVersion(DOC_ID, null)).thenReturn(Optional.of(
                DocumentVersionDto.builder().versionNo(1).fileId(500L).originalName("cedula.pdf").build()));
        when(presignFile.createPresignedGetUrl(500L, Duration.ofMinutes(5))).thenReturn("https://firmada");

        DocumentDownloadUrlDto url = service.createDownloadUrl(DOC_ID, null, null);

        assertThat(url.url()).isEqualTo("https://firmada");
        assertThat(url.fileName()).isEqualTo("cedula.pdf");
        assertThat(url.expiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(5)));
        verify(auditLog).record(DOC_ID, 1, "DOWNLOAD_URL_ISSUED");
    }

    @Test
    void documentoDeOtroAplicativoResponde404EnModoEnforce() {
        Caller otherApp = new Caller("ana", false, Map.of("user_application_id", "99"));
        service = newService(policy(AwsProperties.S3.Authorization.Mode.ENFORCE, Optional.of(otherApp)));
        when(documents.findById(DOC_ID)).thenReturn(Optional.of(document(DocumentStatus.AVAILABLE)));

        assertThatThrownBy(() -> service.createDownloadUrl(DOC_ID, null, null))
                .isInstanceOf(NotFoundException.class);

        verifyNoInteractions(presignFile, auditLog);
    }

    // ------------------------------------------------------- documentos públicos

    @Test
    void documentoPublicoVaAlPrefijoPublicoYTieneUrlPermanente() {
        when(documentTypes.findById(5)).thenReturn(Optional.of(DocumentDto.builder().visibility("PUBLIC").build()));
        when(uploadFile.upload(any(), eq("essenza-docs"), anyString(), any())).thenAnswer(inv ->
                FilesAmazonS3Dto.builder().id(510L).key(inv.getArgument(2) + "/abc.png").sizeBytes(3L).build());
        when(documents.createWithFirstVersion(any(), any())).thenReturn(document(DocumentStatus.AVAILABLE));

        service.create(CreateManagedDocumentDto.builder().bucketAwsId(BUCKET_ID).documentTypeId(5).build(), pdf("logo.png"));

        ArgumentCaptor<String> folder = ArgumentCaptor.forClass(String.class);
        verify(uploadFile).upload(any(), eq("essenza-docs"), folder.capture(), any());
        assertThat(folder.getValue()).isEqualTo("email/imagenes/tipo-5/2026/11");
        ArgumentCaptor<NewDocumentVersion> version = ArgumentCaptor.forClass(NewDocumentVersion.class);
        verify(documents).createWithFirstVersion(any(), version.capture());
        assertThat(version.getValue().publicUrl())
                .isEqualTo("https://essenza-docs.s3.us-east-1.amazonaws.com/email/imagenes/tipo-5/2026/11/abc.png");
    }

    @Test
    void documentoPublicoQueDeduplicaContraUnArchivoPrivadoSeRechaza() {
        when(documentTypes.findById(5)).thenReturn(Optional.of(DocumentDto.builder().visibility("PUBLIC").build()));
        // La dedup devolvió un objeto que ya existía en una carpeta privada.
        when(uploadFile.upload(any(), anyString(), anyString(), any())).thenReturn(
                FilesAmazonS3Dto.builder().id(511L).key("subsidio/tipo-3/2026/10/privado.png").build());

        assertThatThrownBy(() -> service.create(
                CreateManagedDocumentDto.builder().bucketAwsId(BUCKET_ID).documentTypeId(5).build(), pdf("logo.png")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("privado");

        verify(deleteFile).deleteById(511L);
        verify(documents, never()).createWithFirstVersion(any(), any());
    }

    // ---------------------------------------------------------------- otros

    @Test
    void buscarSinBucketAwsIdSeRechaza() {
        assertThatThrownBy(() -> service.search(new DocumentSearchCriteria(null, null, null, null, null), Pageable.ofSize(20)))
                .isInstanceOf(IllegalArgumentException.class);

        verify(documents, never()).search(any(), any());
    }

    @Test
    void borrarEsLogicoEIdempotente() {
        when(documents.findById(DOC_ID)).thenReturn(Optional.of(document(DocumentStatus.DELETED)));

        ManagedDocumentDto result = service.delete(DOC_ID);

        assertThat(result.getStatus()).isEqualTo(DocumentStatus.DELETED);
        verify(documents, never()).markDeleted(anyString());
        verify(deleteFile, never()).deleteById(anyLong());
    }

    // ------------------------------------------------------------ outbox atómico

    @Test
    void siNoSePuedeEncolarElEventoSeReviertenElDocumentoYElArchivo() {
        when(uploadFile.upload(any(), anyString(), anyString(), any())).thenReturn(
                FilesAmazonS3Dto.builder().id(520L).key("subsidio/tipo-5/2026/11/a.pdf").sizeBytes(3L).build());
        when(documents.createWithFirstVersion(any(), any())).thenReturn(document(DocumentStatus.AVAILABLE));
        org.mockito.Mockito.doThrow(new RuntimeException("outbox caído")).when(events).available(any(), any());

        assertThatThrownBy(() -> service.create(
                CreateManagedDocumentDto.builder().bucketAwsId(BUCKET_ID).build(), pdf("a.pdf")))
                .hasMessageContaining("outbox caído");

        // La transacción real revierte la fila; aquí se verifica que el archivo subido se libera
        // y que no se audita un documento que no quedó.
        verify(deleteFile).deleteById(520L);
        verify(auditLog, never()).record(any(), any(), any());
    }

    // -------------------------------------------------------------- helpers

    private ManagedDocumentServiceImpl newService(FileAccessPolicy policy) {
        return new ManagedDocumentServiceImpl(documents, auditLog, events, bucketCatalog, documentTypes, s3Objects, policy,
                uploadFile, deleteFile, presignFile, downloadFile, new SimpleMeterRegistry(), properties(),
                new PublicDocuments(properties(), Clock.fixed(NOW, ZoneOffset.UTC)), Clock.fixed(NOW, ZoneOffset.UTC),
                com.essenza.aws.modules.amazonS3.application.output.transaction.TransactionRunner.direct());
    }

    private static AwsProperties properties() {
        AwsProperties properties = new AwsProperties();
        properties.setRegion("us-east-1");
        return properties;
    }

    private static FileAccessPolicy policy(AwsProperties.S3.Authorization.Mode mode, Optional<Caller> caller) {
        AwsProperties properties = new AwsProperties();
        properties.getS3().getAuthorization().setMode(mode);
        return new FileAccessPolicy(() -> caller, properties, new SimpleMeterRegistry());
    }

    private static ManagedDocumentDto document(DocumentStatus status) {
        return ManagedDocumentDto.builder().id(DOC_ID).bucketAwsId(BUCKET_ID).status(status).currentVersion(1).build();
    }

    private static FilesAmazonS3Dto storedFile(Long id, Long s3ObjectId) {
        return FilesAmazonS3Dto.builder().id(id).s3ObjectId(s3ObjectId).contentHash("a".repeat(64)).sizeBytes(3L).build();
    }

    private static MockMultipartFile pdf(String name) {
        return new MockMultipartFile("file", name, "application/pdf", new byte[]{1, 2, 3});
    }
}
