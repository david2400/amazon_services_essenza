package com.essenza.aws.modules.amazonS3.application.services;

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
        StorageReconciliationService service = new StorageReconciliationService(buckets, objects, storage,
                new FileAccessPolicy(Optional::empty, new AwsProperties(), new SimpleMeterRegistry()),
                new SimpleMeterRegistry(), Clock.fixed(NOW, ZoneOffset.UTC));

        ReconciliationReportDto report = service.reconcile(7L, 10_000);

        // "subiendo.pdf" tiene menos de 24 h: puede ser una carga directa en curso.
        assertThat(report.orphanKeys()).containsExactly("docs/huerfano.pdf");
        assertThat(report.orphanBytes()).isEqualTo(25L);
        assertThat(report.missingKeys()).containsExactly("docs/perdido.pdf");
        assertThat(report.truncated()).isFalse();
        verify(storage, never()).delete(any(), any());
    }
}
