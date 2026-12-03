package com.essenza.aws.modules.amazonS3.application.services;

import com.essenza.aws.modules.amazonS3.application.input.managed_document.ReconcileStorageUseCase;
import com.essenza.aws.modules.amazonS3.application.output.repository.BucketAwsRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.FilesAmazonS3Repository;
import com.essenza.aws.modules.amazonS3.application.output.repository.S3ObjectRepository;
import com.essenza.aws.modules.amazonS3.application.output.storage.S3StorageGateway;
import com.essenza.aws.modules.amazonS3.domain.dto.bucketaws.BucketAwsDto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.FilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.OrphanCleanupResultDto;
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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Concilia S3 con la base bajo la carpeta del proyecto. Un objeto está "en uso" si tiene fila activa en
 * {@code s3_objects} o en {@code amazon_s3_files} (los archivos v1 anteriores a la deduplicación no tienen
 * {@code s3_objects}). Los objetos de menos de 24 h nunca son huérfanos: pueden ser cargas directas en curso.
 * <p>
 * {@link #reconcile} solo reporta. {@link #deleteOrphans} borra las claves que una persona eligió del
 * reporte, volviendo a verificar cada una justo antes; por defecto en simulación.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StorageReconciliationService implements ReconcileStorageUseCase {

    static final int MAX_OBJECTS = 100_000;
    static final int REPORT_LIMIT = 1_000;
    static final Duration GRACE = Duration.ofHours(24);

    static final int MAX_DELETE = 1_000;

    private final BucketAwsRepository bucketCatalog;
    private final S3ObjectRepository s3Objects;
    private final FilesAmazonS3Repository files;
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

        Set<String> registered = registeredKeys(bucketAwsId);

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

    @Override
    public OrphanCleanupResultDto deleteOrphans(Long bucketAwsId, List<String> keys, boolean dryRun) {
        BucketAwsDto bucket = bucketCatalog.findById(bucketAwsId)
                .orElseThrow(() -> new IllegalArgumentException("bucket_aws_id " + bucketAwsId + " no está registrado"));
        accessPolicy.checkBucket(bucket, "reconcile-delete");
        if (keys == null || keys.isEmpty() || keys.size() > MAX_DELETE) {
            throw new IllegalArgumentException("Indique entre 1 y " + MAX_DELETE + " claves");
        }
        String prefix = prefixOf(bucket.getBucketFolder());
        if (prefix == null) {
            // Sin carpeta no hay forma de acotar el borrado al proyecto.
            throw new IllegalArgumentException("El proyecto " + bucketAwsId + " no tiene carpeta (bucket_folder): "
                    + "no se borran huérfanos en la raíz del bucket");
        }
        Set<String> registered = registeredKeys(bucketAwsId);
        Instant cutoff = Instant.now(clock).minus(GRACE);
        List<String> deleted = new ArrayList<>();
        Map<String, String> skipped = new LinkedHashMap<>();
        for (String key : new LinkedHashSet<>(keys)) {
            String reason = rejectReason(bucket, prefix, registered, cutoff, key);
            if (reason != null) {
                skipped.put(String.valueOf(key), reason);
                continue;
            }
            if (!dryRun) {
                try {
                    storage.delete(bucket.getBucketName(), key);
                } catch (RuntimeException e) {
                    skipped.put(key, "error al borrar: " + e.getMessage());
                    continue;
                }
                log.warn("[conciliacion] Huérfano borrado: s3://{}/{} (bucket_aws_id {})", bucket.getBucketName(), key, bucketAwsId);
            }
            deleted.add(key);
        }
        if (!dryRun && !deleted.isEmpty()) {
            meterRegistry.counter("s3.reconciliation.orphans_deleted").increment(deleted.size());
        }
        log.info("Limpieza de huérfanos bucket_aws_id {}{}: {} {}, {} omitidos", bucketAwsId, dryRun ? " (simulación)" : "",
                deleted.size(), dryRun ? "se borrarían" : "borrados", skipped.size());
        return new OrphanCleanupResultDto(bucketAwsId, dryRun, deleted, skipped);
    }

    /** null si la clave es un huérfano borrable; si no, el motivo para no tocarla. */
    private String rejectReason(BucketAwsDto bucket, String prefix, Set<String> registered, Instant cutoff, String key) {
        if (key == null || key.isBlank() || key.contains("..")) {
            return "clave inválida";
        }
        if (!key.startsWith(prefix)) {
            return "fuera de la carpeta del proyecto (" + prefix + ")";
        }
        if (registered.contains(key)) {
            return "en uso";
        }
        Optional<StoredObjectSummary> inS3 = storage.list(bucket.getBucketName(), key, 10).stream()
                .filter(object -> key.equals(object.key()))
                .findFirst();
        if (inS3.isEmpty()) {
            return "no existe en S3";
        }
        if (inS3.get().lastModified() == null || !inS3.get().lastModified().isBefore(cutoff)) {
            return "tiene menos de 24 h (puede ser una carga en curso)";
        }
        return null;
    }

    /** Claves con fila activa en s3_objects o en amazon_s3_files (las filas borradas no cuentan). */
    private Set<String> registeredKeys(Long bucketAwsId) {
        Set<String> registered = new HashSet<>();
        int page = 0;
        Page<S3ObjectDto> objects;
        do {
            objects = s3Objects.findByBucketAwsId(bucketAwsId, PageRequest.of(page++, 1000));
            objects.forEach(object -> registered.add(object.getObjectKey()));
        } while (objects.hasNext() && registered.size() < MAX_OBJECTS);
        page = 0;
        Page<FilesAmazonS3Dto> references;
        do {
            references = files.findByBucketAwsId(bucketAwsId, PageRequest.of(page++, 1000));
            references.forEach(file -> {
                if (file.getKey() != null) {
                    registered.add(file.getKey());
                }
            });
        } while (references.hasNext() && registered.size() < 2 * MAX_OBJECTS);
        return registered;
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
