package com.essenza.aws.modules.amazonS3.application.services;

import com.essenza.aws.modules.amazonS3.application.output.repository.FilesAmazonS3Repository;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.FilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.OrphanCleanupResultDto;
import org.springframework.data.domain.Page;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.essenza.aws.modules.amazonS3.application.output.repository.BucketAwsRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.S3ObjectRepository;
import com.essenza.aws.modules.amazonS3.application.output.storage.S3StorageGateway;
import com.essenza.aws.modules.amazonS3.domain.dto.bucketaws.BucketAwsDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ReconciliationReportDto;
import com.essenza.aws.modules.amazonS3.domain.dto.s3object.S3ObjectDto;
import com.essenza.aws.modules.amazonS3.domain.model.StoredObjectSummary;
import com.essenza.aws.shared.config.AwsProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StorageReconciliationServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-20T15:00:00Z");

    private static StorageReconciliationService service(BucketAwsRepository buckets, S3ObjectRepository objects,
                                                        FilesAmazonS3Repository files, S3StorageGateway storage) {
        return new StorageReconciliationService(buckets, objects, files, storage,
                new FileAccessPolicy(Optional::empty, new AwsProperties(), new SimpleMeterRegistry()),
                new SimpleMeterRegistry(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void archivosV1SinS3ObjectNoSonHuerfanos() {
        BucketAwsRepository buckets = mock(BucketAwsRepository.class);
        S3ObjectRepository objects = mock(S3ObjectRepository.class);
        FilesAmazonS3Repository files = mock(FilesAmazonS3Repository.class);
        S3StorageGateway storage = mock(S3StorageGateway.class);
        when(buckets.findById(7L)).thenReturn(Optional.of(BucketAwsDto.builder().id(7L).bucketName("b").bucketFolder("docs").build()));
        when(storage.list(eq("b"), eq("docs/"), anyInt())).thenReturn(List.of(
                new StoredObjectSummary("docs/legado.pdf", 10L, NOW.minus(Duration.ofDays(400)))));
        when(objects.findByBucketAwsId(eq(7L), any())).thenReturn(Page.empty());
        // Archivo v1 anterior a la deduplicación: está en amazon_s3_files pero no en s3_objects.
        when(files.findByBucketAwsId(eq(7L), any())).thenReturn(new PageImpl<>(List.of(
                FilesAmazonS3Dto.builder().id(1L).key("docs/legado.pdf").build())));

        ReconciliationReportDto report = service(buckets, objects, files, storage).reconcile(7L, 10_000);

        assertThat(report.orphanKeys()).isEmpty();
    }

    @Test
    void borrarHuerfanosVerificaCadaClaveYPorDefectoSoloSimula() {
        BucketAwsRepository buckets = mock(BucketAwsRepository.class);
        S3ObjectRepository objects = mock(S3ObjectRepository.class);
        FilesAmazonS3Repository files = mock(FilesAmazonS3Repository.class);
        S3StorageGateway storage = mock(S3StorageGateway.class);
        when(buckets.findById(7L)).thenReturn(Optional.of(BucketAwsDto.builder().id(7L).bucketName("b").bucketFolder("docs/").build()));
        when(objects.findByBucketAwsId(eq(7L), any())).thenReturn(new PageImpl<>(List.of(
                S3ObjectDto.builder().objectKey("docs/en-uso.pdf").build())));
        when(files.findByBucketAwsId(eq(7L), any())).thenReturn(Page.empty());
        when(storage.list(eq("b"), eq("docs/viejo.pdf"), anyInt())).thenReturn(List.of(
                new StoredObjectSummary("docs/viejo.pdf", 5L, NOW.minus(Duration.ofDays(3))),
                new StoredObjectSummary("docs/viejo.pdf.bak", 5L, NOW.minus(Duration.ofDays(3)))));
        when(storage.list(eq("b"), eq("docs/nuevo.pdf"), anyInt())).thenReturn(List.of(
                new StoredObjectSummary("docs/nuevo.pdf", 5L, NOW.minus(Duration.ofHours(1)))));
        when(storage.list(eq("b"), eq("docs/ya-no-esta.pdf"), anyInt())).thenReturn(List.of());
        StorageReconciliationService service = service(buckets, objects, files, storage);
        List<String> keys = List.of("docs/viejo.pdf", "docs/en-uso.pdf", "docs/nuevo.pdf", "otro/x.pdf",
                "docs/ya-no-esta.pdf", "docs/../otro/y.pdf");

        OrphanCleanupResultDto simulation = service.deleteOrphans(7L, keys, true);

        assertThat(simulation.deleted()).containsExactly("docs/viejo.pdf");
        assertThat(simulation.skipped()).containsOnlyKeys("docs/en-uso.pdf", "docs/nuevo.pdf", "otro/x.pdf",
                "docs/ya-no-esta.pdf", "docs/../otro/y.pdf");
        verify(storage, never()).delete(any(), any());

        OrphanCleanupResultDto real = service.deleteOrphans(7L, keys, false);

        assertThat(real.deleted()).containsExactly("docs/viejo.pdf");
        verify(storage).delete("b", "docs/viejo.pdf");
        verify(storage, never()).delete("b", "docs/en-uso.pdf");
    }

    @Test
    void sinCarpetaDelProyectoNoSeBorraNada() {
        BucketAwsRepository buckets = mock(BucketAwsRepository.class);
        S3StorageGateway storage = mock(S3StorageGateway.class);
        when(buckets.findById(7L)).thenReturn(Optional.of(BucketAwsDto.builder().id(7L).bucketName("b").build()));

        assertThatThrownBy(() -> service(buckets, mock(S3ObjectRepository.class), mock(FilesAmazonS3Repository.class), storage)
                .deleteOrphans(7L, List.of("x.pdf"), false))
                .isInstanceOf(IllegalArgumentException.class);
        verify(storage, never()).delete(any(), any());
    }

    @Test
    void reportaHuerfanosViejosYRegistrosSinObjetoSinBorrarNada() {
        BucketAwsRepository buckets = mock(BucketAwsRepository.class);
        S3ObjectRepository objects = mock(S3ObjectRepository.class);
        S3StorageGateway storage = mock(S3StorageGateway.class);
        when(buckets.findById(7L)).thenReturn(Optional.of(BucketAwsDto.builder().id(7L).bucketName("b").bucketFolder("docs").build()));
        when(storage.list(eq("b"), eq("docs/"), anyInt())).thenReturn(List.of(
                new StoredObjectSummary("docs/registrado.pdf", 10L, NOW.minus(Duration.ofDays(3))),
                new StoredObjectSummary("docs/huerfano.pdf", 25L, NOW.minus(Duration.ofDays(3))),
                new StoredObjectSummary("docs/subiendo.pdf", 99L, NOW.minus(Duration.ofMinutes(5)))));
        when(objects.findByBucketAwsId(eq(7L), any())).thenReturn(new PageImpl<>(List.of(
                S3ObjectDto.builder().objectKey("docs/registrado.pdf").build(),
                S3ObjectDto.builder().objectKey("docs/perdido.pdf").build()), PageRequest.of(0, 1000), 2));
        FilesAmazonS3Repository files = mock(FilesAmazonS3Repository.class);
        when(files.findByBucketAwsId(eq(7L), any())).thenReturn(Page.empty());
        StorageReconciliationService service = service(buckets, objects, files, storage);

        ReconciliationReportDto report = service.reconcile(7L, 10_000);

        // "subiendo.pdf" tiene menos de 24 h: puede ser una carga directa en curso.
        assertThat(report.orphanKeys()).containsExactly("docs/huerfano.pdf");
        assertThat(report.orphanBytes()).isEqualTo(25L);
        assertThat(report.missingKeys()).containsExactly("docs/perdido.pdf");
        assertThat(report.truncated()).isFalse();
        verify(storage, never()).delete(any(), any());
    }
}
