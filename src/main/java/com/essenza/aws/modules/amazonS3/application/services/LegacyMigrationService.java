package com.essenza.aws.modules.amazonS3.application.services;

import com.essenza.aws.modules.amazonS3.application.input.managed_document.MigrateV1FilesUseCase;
import com.essenza.aws.modules.amazonS3.application.output.repository.BucketAwsRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.DocumentAuditLog;
import com.essenza.aws.modules.amazonS3.application.output.repository.FilesAmazonS3Repository;
import com.essenza.aws.modules.amazonS3.application.output.repository.ManagedDocumentRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.S3ObjectRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.StoredObjectRegistry;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.DeleteFilesAmazonS3UseCase;
import com.essenza.aws.modules.amazonS3.domain.dto.bucketaws.BucketAwsDto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.CreateFilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.FilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ManagedDocumentDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.MigrationResultDto;
import com.essenza.aws.modules.amazonS3.domain.dto.s3object.S3ObjectDto;
import com.essenza.aws.modules.amazonS3.domain.model.DocumentKeys;
import com.essenza.aws.modules.amazonS3.domain.model.NewDocument;
import com.essenza.aws.modules.amazonS3.domain.model.NewDocumentVersion;
import com.essenza.aws.modules.amazonS3.domain.model.VersionStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Migración v1 → v2. Por cada referencia de {@code amazon_s3_files} crea un documento v2 con una
 * versión que apunta a una referencia NUEVA sobre el mismo objeto físico (sin copiar bytes en S3).
 * Así v1 y v2 quedan independientes: borrar en v1 no rompe el documento v2 y la purga de v2 no
 * borra el archivo que usa el consumidor v1 (el objeto vive mientras alguna de las dos lo use).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LegacyMigrationService implements MigrateV1FilesUseCase {

    static final int PAGE_SIZE = 100;
    static final int MAX_BATCH = 5000;

    private final FilesAmazonS3Repository files;
    private final S3ObjectRepository s3Objects;
    private final StoredObjectRegistry objectRegistry;
    private final ManagedDocumentRepository documents;
    private final BucketAwsRepository bucketCatalog;
    private final DeleteFilesAmazonS3UseCase deleteFile;
    private final FileAccessPolicy accessPolicy;
    private final DocumentAuditLog auditLog;
    private final PublicDocuments publicDocuments;

    @Override
    public MigrationResultDto migrate(Long bucketAwsId, String businessEntity, int maxFiles) {
        BucketAwsDto bucket = bucketCatalog.findById(bucketAwsId)
                .orElseThrow(() -> new IllegalArgumentException("bucket_aws_id " + bucketAwsId + " no está registrado"));
        accessPolicy.checkBucket(bucket, "migrate-v1");
        int limit = Math.max(1, Math.min(maxFiles, MAX_BATCH));

        int scanned = 0;
        int migrated = 0;
        int skipped = 0;
        int failed = 0;
        int page = 0;
        boolean hasMore = true;
        while (scanned < limit && hasMore) {
            Page<FilesAmazonS3Dto> batch = files.findByBucketAwsId(bucketAwsId,
                    PageRequest.of(page++, PAGE_SIZE, Sort.by("id")));
            hasMore = batch.hasNext();
            for (FilesAmazonS3Dto file : batch.getContent()) {
                if (scanned >= limit) {
                    hasMore = true;
                    break;
                }
                scanned++;
                try {
                    if (migrateOne(bucket, file, businessEntity)) {
                        migrated++;
                    } else {
                        skipped++;
                    }
                } catch (RuntimeException e) {
                    failed++;
                    log.error("No se pudo migrar el archivo v1 {}: {}", file.getId(), e.getMessage(), e);
                }
            }
        }
        log.info("Migración v1→v2 bucket_aws_id {}: {} revisados, {} migrados, {} omitidos, {} fallidos",
                bucketAwsId, scanned, migrated, skipped, failed);
        return new MigrationResultDto(scanned, migrated, skipped, failed, hasMore);
    }

    /** @return true si creó el documento; false si ya estaba migrado o no se puede migrar. */
    private boolean migrateOne(BucketAwsDto bucket, FilesAmazonS3Dto file, String businessEntity) {
        // Las versiones v2 también son filas de amazon_s3_files: esas no se migran.
        if (file.getS3ObjectId() == null || documents.isVersionFile(file.getId()) || documents.isMigrated(file.getId())) {
            return false;
        }
        Optional<S3ObjectDto> object = s3Objects.findById(file.getS3ObjectId());
        if (object.isEmpty()) {
            return false;
        }
        // Referencia propia de v2 sobre el mismo objeto físico (bajo bloqueo del objeto).
        CreateFilesAmazonS3Dto reference = CreateFilesAmazonS3Dto.builder()
                .bucketAwsId(file.getBucketAwsId())
                .documentId(file.getDocumentId())
                .fileName(file.getFileName())
                .key(file.getKey())
                .eTag(file.getETag())
                .s3Url(file.getS3Url())
                .contentHash(file.getContentHash())
                .sizeBytes(file.getSizeBytes())
                .expirationDate(file.getExpirationDate())
                .build();
        Optional<FilesAmazonS3Dto> v2Reference = objectRegistry.addReference(file.getS3ObjectId(), reference);
        if (v2Reference.isEmpty()) {
            return false;
        }

        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("origen", "v1");
        metadata.put("v1FileId", String.valueOf(file.getId()));
        if (file.getParentId() != null) {
            metadata.put("v1ParentId", String.valueOf(file.getParentId()));
        }
        NewDocument document = new NewDocument(bucket.getId(), file.getDocumentId(), businessEntity,
                file.getReference() != null ? String.valueOf(file.getReference()) : null, metadata,
                file.getExpirationDate());
        NewDocumentVersion version = new NewDocumentVersion(v2Reference.get().getId(),
                DocumentKeys.originalName(file.getFileName()), object.get().getContentType(),
                file.getSizeBytes() != null ? file.getSizeBytes() : object.get().getSizeBytes(),
                file.getContentHash() != null ? file.getContentHash() : object.get().getContentHash(),
                VersionStatus.AVAILABLE,
                // Imágenes de correo: se conserva la URL exacta que ya está pegada en los correos enviados.
                publicDocuments.isPublicKey(file.getKey())
                        ? (file.getS3Url() != null ? file.getS3Url() : publicDocuments.url(bucket.getBucketName(), file.getKey()))
                        : null);
        try {
            ManagedDocumentDto created = documents.createMigrated(document, version, file.getId());
            auditLog.record(created.getId(), 1, "MIGRATED_FROM_V1");
            return true;
        } catch (RuntimeException e) {
            // Otra ejecución lo migró a la vez (índice único) o falló la BD: se libera la referencia nueva.
            deleteFile.deleteById(v2Reference.get().getId());
            if (documents.isMigrated(file.getId())) {
                return false;
            }
            throw e;
        }
    }
}
