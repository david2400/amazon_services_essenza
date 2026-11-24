package com.essenza.aws.modules.amazonS3.application.services;

import com.essenza.aws.modules.amazonS3.application.input.managed_document.ReconcileStorageUseCase;
import com.essenza.aws.modules.amazonS3.application.output.repository.BucketAwsRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.S3ObjectRepository;
import com.essenza.aws.modules.amazonS3.application.output.storage.S3StorageGateway;
import com.essenza.aws.modules.amazonS3.domain.dto.bucketaws.BucketAwsDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ReconciliationReportDto;
import com.essenza.aws.modules.amazonS3.domain.dto.s3object.S3ObjectDto;
import com.essenza.aws.modules.amazonS3.domain.model.StoredObjectSummary;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Concilia S3 con {@code s3_objects} bajo la carpeta del proyecto. Solo reporta: decidir qué borrar
 * queda en manos de una persona (o de una regla de lifecycle). Los objetos de menos de 24 h se ignoran
 * como huérfanos porque pueden ser cargas directas en curso.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StorageReconciliationService implements ReconcileStorageUseCase {

    static final int MAX_OBJECTS = 100_000;
    static final int REPORT_LIMIT = 1_000;
    static final Duration GRACE = Duration.ofHours(24);

    private final BucketAwsRepository bucketCatalog;
    private final S3ObjectRepository s3Objects;
    private final S3StorageGateway storage;
    private final FileAccessPolicy accessPolicy;
    private final MeterRegistry meterRegistry;
    private final Clock clock;

    @Override
    public ReconciliationReportDto reconcile(Long bucketAwsId, int maxObjects) {
        BucketAwsDto bucket = bucketCatalog.findById(bucketAwsId)
                .orElseThrow(() -> new IllegalArgumentException("bucket_aws_id " + bucketAwsId + " no está registrado"));
        accessPolicy.checkBucket(bucket, "reconcile");
        int limit = Math.max(1, Math.min(maxObjects, MAX_OBJECTS));
        String prefix = prefixOf(bucket.getBucketFolder());

        List<StoredObjectSummary> inS3 = storage.list(bucket.getBucketName(), prefix, limit);
        boolean truncated = inS3.size() >= limit;

        Set<String> registered = new HashSet<>();
        int page = 0;
        Page<S3ObjectDto> batch;
        do {
            batch = s3Objects.findByBucketAwsId(bucketAwsId, PageRequest.of(page++, 1000));
            batch.forEach(object -> registered.add(object.getObjectKey()));
        } while (batch.hasNext() && registered.size() < MAX_OBJECTS);

        Instant cutoff = Instant.now(clock).minus(GRACE);
        Set<String> s3Keys = new HashSet<>();
        List<String> orphans = new ArrayList<>();
        long orphanBytes = 0;
        for (StoredObjectSummary object : inS3) {
            s3Keys.add(object.key());
            boolean old = object.lastModified() == null || object.lastModified().isBefore(cutoff);
            if (!registered.contains(object.key()) && old) {
                orphanBytes += object.sizeBytes() != null ? object.sizeBytes() : 0;
                if (orphans.size() < REPORT_LIMIT) {
                    orphans.add(object.key());
                }
            }
        }
        List<String> missing = new ArrayList<>();
        if (!truncated) {
            // Solo es fiable con el listado completo del prefijo.
            for (String key : registered) {
                if ((prefix == null || key.startsWith(prefix)) && !s3Keys.contains(key) && missing.size() < REPORT_LIMIT) {
                    missing.add(key);
                }
            }
        }
        meterRegistry.counter("s3.reconciliation.orphans_found").increment(orphans.size());
        log.info("Conciliación bucket_aws_id {}: {} en S3, {} en BD, {} huérfanos ({} bytes), {} ausentes{}",
                bucketAwsId, inS3.size(), registered.size(), orphans.size(), orphanBytes, missing.size(),
                truncated ? " (parcial)" : "");
        return new ReconciliationReportDto(bucketAwsId, prefix, inS3.size(), registered.size(), orphans, orphanBytes,
                missing, truncated);
    }

    private static String prefixOf(String folder) {
        if (folder == null || folder.isBlank()) {
            return null;
        }
        String trimmed = folder.trim();
        while (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1);
        }
        return trimmed.endsWith("/") ? trimmed : trimmed + "/";
    }
}
