package com.essenza.aws.modules.amazonS3.application.services;

import com.essenza.aws.modules.amazonS3.application.input.files_amazon.DeleteFilesAmazonS3UseCase;
import com.essenza.aws.modules.amazonS3.application.output.repository.BucketAwsRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.DocumentAuditLog;
import com.essenza.aws.modules.amazonS3.application.output.repository.FilesAmazonS3Repository;
import com.essenza.aws.modules.amazonS3.application.output.repository.ManagedDocumentRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.S3ObjectRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.StoredObjectRegistry;
import com.essenza.aws.modules.amazonS3.domain.dto.bucketaws.BucketAwsDto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.FilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ManagedDocumentDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.MigrationResultDto;
import com.essenza.aws.modules.amazonS3.domain.dto.s3object.S3ObjectDto;
import com.essenza.aws.modules.amazonS3.domain.model.NewDocument;
import com.essenza.aws.modules.amazonS3.domain.model.NewDocumentVersion;
import com.essenza.aws.shared.config.AwsProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LegacyMigrationServiceTest {

    private static final long BUCKET_ID = 7L;

    private FilesAmazonS3Repository files;
    private S3ObjectRepository s3Objects;
    private StoredObjectRegistry objectRegistry;
    private ManagedDocumentRepository documents;
    private DeleteFilesAmazonS3UseCase deleteFile;
    private LegacyMigrationService service;

    @BeforeEach
    void setUp() {
        files = mock(FilesAmazonS3Repository.class);
        s3Objects = mock(S3ObjectRepository.class);
        objectRegistry = mock(StoredObjectRegistry.class);
        documents = mock(ManagedDocumentRepository.class);
        deleteFile = mock(DeleteFilesAmazonS3UseCase.class);
        BucketAwsRepository buckets = mock(BucketAwsRepository.class);
        when(buckets.findById(BUCKET_ID)).thenReturn(Optional.of(BucketAwsDto.builder().id(BUCKET_ID).bucketName("b").build()));
        FileAccessPolicy policy = new FileAccessPolicy(Optional::empty, new AwsProperties(), new SimpleMeterRegistry());
        service = new LegacyMigrationService(files, s3Objects, objectRegistry, documents, buckets, deleteFile, policy,
                mock(DocumentAuditLog.class), new PublicDocuments(new AwsProperties(), java.time.Clock.systemUTC()));
        when(s3Objects.findById(60L)).thenReturn(Optional.of(
                S3ObjectDto.builder().id(60L).contentType("application/pdf").sizeBytes(3L).contentHash("a".repeat(64)).build()));
    }

    @Test
    void migraCadaArchivoConUnaReferenciaPropiaSobreElMismoObjeto() {
        FilesAmazonS3Dto v1 = FilesAmazonS3Dto.builder().id(5L).bucketAwsId(BUCKET_ID).s3ObjectId(60L)
                .fileName("cedula.pdf").key("docs/uuid.pdf").reference(123).documentId(3).build();
        page(v1);
        when(objectRegistry.addReference(eq(60L), any())).thenReturn(Optional.of(FilesAmazonS3Dto.builder().id(900L).build()));
        when(documents.createMigrated(any(), any(), eq(5L))).thenReturn(ManagedDocumentDto.builder().id("doc-1").build());

        MigrationResultDto result = service.migrate(BUCKET_ID, "AFILIADO", 500);

        assertThat(result.migrated()).isEqualTo(1);
        assertThat(result.hasMore()).isFalse();
        ArgumentCaptor<NewDocument> document = ArgumentCaptor.forClass(NewDocument.class);
        ArgumentCaptor<NewDocumentVersion> version = ArgumentCaptor.forClass(NewDocumentVersion.class);
        verify(documents).createMigrated(document.capture(), version.capture(), eq(5L));
        assertThat(document.getValue().businessEntity()).isEqualTo("AFILIADO");
        assertThat(document.getValue().businessId()).isEqualTo("123");
        assertThat(document.getValue().metadata()).containsEntry("v1FileId", "5");
        // La versión usa la referencia NUEVA (900), no la de v1 (5): borrar en una no afecta a la otra.
        assertThat(version.getValue().fileId()).isEqualTo(900L);
    }

    @Test
    void imagenesDeCorreoConservanLaUrlQueYaEstaEnLosCorreos() {
        String url = "https://b.s3.us-east-1.amazonaws.com/email/imagenes/2026/10/logo.png";
        page(FilesAmazonS3Dto.builder().id(7L).bucketAwsId(BUCKET_ID).s3ObjectId(60L)
                .fileName("logo.png").key("email/imagenes/2026/10/logo.png").s3Url(url).build());
        when(objectRegistry.addReference(eq(60L), any())).thenReturn(Optional.of(FilesAmazonS3Dto.builder().id(901L).build()));
        when(documents.createMigrated(any(), any(), eq(7L))).thenReturn(ManagedDocumentDto.builder().id("doc-2").build());

        service.migrate(BUCKET_ID, "CORREO", 500);

        ArgumentCaptor<NewDocumentVersion> version = ArgumentCaptor.forClass(NewDocumentVersion.class);
        verify(documents).createMigrated(any(), version.capture(), eq(7L));
        assertThat(version.getValue().publicUrl()).isEqualTo(url);
    }

    @Test
    void omiteArchivosYaMigradosYVersionesV2() {
        FilesAmazonS3Dto yaMigrado = FilesAmazonS3Dto.builder().id(5L).bucketAwsId(BUCKET_ID).s3ObjectId(60L).build();
        FilesAmazonS3Dto versionV2 = FilesAmazonS3Dto.builder().id(6L).bucketAwsId(BUCKET_ID).s3ObjectId(60L).build();
        page(yaMigrado, versionV2);
        when(documents.isMigrated(5L)).thenReturn(true);
        when(documents.isVersionFile(6L)).thenReturn(true);

        MigrationResultDto result = service.migrate(BUCKET_ID, null, 500);

        assertThat(result.skipped()).isEqualTo(2);
        verify(objectRegistry, never()).addReference(anyLong(), any());
    }

    @Test
    void siFallaElRegistroLiberaLaReferenciaNueva() {
        page(FilesAmazonS3Dto.builder().id(5L).bucketAwsId(BUCKET_ID).s3ObjectId(60L).fileName("a.pdf").build());
        when(objectRegistry.addReference(eq(60L), any())).thenReturn(Optional.of(FilesAmazonS3Dto.builder().id(900L).build()));
        when(documents.createMigrated(any(), any(), eq(5L))).thenThrow(new RuntimeException("db down"));

        MigrationResultDto result = service.migrate(BUCKET_ID, null, 500);

        assertThat(result.failed()).isEqualTo(1);
        verify(deleteFile).deleteById(900L);
    }

    private void page(FilesAmazonS3Dto... content) {
        when(files.findByBucketAwsId(eq(BUCKET_ID), any()))
                .thenReturn(new PageImpl<>(List.of(content), PageRequest.of(0, 100), content.length));
    }
}
