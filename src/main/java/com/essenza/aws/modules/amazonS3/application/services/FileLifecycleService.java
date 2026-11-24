package com.essenza.aws.modules.amazonS3.application.services;

import com.essenza.aws.modules.amazonS3.application.input.files_amazon.CreateFilesAmazonS3UseCase;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.CreatePresignedGetUrlUseCase;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.DeleteFileByKeyAndBucketUseCase;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.DeleteFilesAmazonS3UseCase;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.DownloadFileUseCase;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.FindFilesAmazonS3ByBucketAwsIdUseCase;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.FindFilesAmazonS3ByDocumentIdUseCase;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.FindFilesAmazonS3ByIdUseCase;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.FindFilesAmazonS3ByParentIdUseCase;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.FindFilesAmazonS3UseCase;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.FindFileReferencesUseCase;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.FindS3ObjectsByBucketAwsIdUseCase;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.LinkFileToBucketUseCase;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.ReplaceFileUseCase;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.UpdateDocumentIdUseCase;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.UpdateFilesAmazonS3UseCase;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.UploadFileUseCase;
import com.essenza.aws.modules.amazonS3.application.output.repository.BucketAwsRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.DocumentBucketAwsRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.FilesAmazonS3Repository;
import com.essenza.aws.modules.amazonS3.application.output.repository.S3ObjectRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.StoredObjectRegistry;
import com.essenza.aws.modules.amazonS3.application.output.storage.S3StorageGateway;
import com.essenza.aws.modules.amazonS3.domain.dto.bucketaws.BucketAwsDto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.CreateFilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.FilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.LinkFilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.UpdateFileMetadataDto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.UpdateFilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.s3object.S3ObjectDto;
import com.essenza.aws.modules.amazonS3.domain.exception.DuplicateContentException;
import com.essenza.aws.modules.amazonS3.domain.model.S3ObjectStream;
import com.essenza.aws.modules.amazonS3.domain.model.S3UploadResult;
import com.essenza.aws.modules.amazonS3.domain.validation.S3FolderValidator;
import com.essenza.aws.shared.config.AwsProperties;
import com.essenza.aws.shared.exceptions.AwsServiceException;
import com.essenza.aws.shared.exceptions.NotFoundException;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Vínculos entre proyectos, metadatos y borrado de archivos (v1). El objeto físico se borra de S3
 * solo cuando su última referencia desaparece (ref-count).
 */
@Slf4j
@RequiredArgsConstructor
@Service
public class FileLifecycleService implements
        LinkFileToBucketUseCase, UpdateDocumentIdUseCase, UpdateFilesAmazonS3UseCase, DeleteFilesAmazonS3UseCase,
        DeleteFileByKeyAndBucketUseCase {

    private final FileServiceSupport support;
    private final FilesAmazonS3Repository repository;
    private final StoredObjectRegistry objectRegistry;
    private final BucketAwsRepository bucketCatalog;
    private final S3StorageGateway storageGateway;
    private final FileAccessPolicy accessPolicy;
    private final MeterRegistry meterRegistry;

    @Override
    public FilesAmazonS3Dto update(Long id, UpdateFileMetadataDto input) {
        FilesAmazonS3Dto file = support.loadFile(id);
        support.authorizeFile(file, "update");
        support.validateDocumentAllowed(file.getBucketAwsId(), input.getDocumentId());
        UpdateFilesAmazonS3Dto upd = new UpdateFilesAmazonS3Dto();
        upd.setParentId(input.getParentId());
        upd.setDocumentId(input.getDocumentId());
        upd.setReference(input.getReference());
        upd.setExpirationDate(input.getExpirationDate());
        return repository.update(id, upd);
    }

    @Override
    public boolean deleteById(Long id) {
        FilesAmazonS3Dto file = repository.findById(id).orElse(null);
        if (file == null) {
            return false;
        }
        support.authorizeFile(file, "delete");
        boolean deleted = repository.deleteById(id);
        if (deleted) {
            support.releaseObject(file.getS3ObjectId());
        }
        return deleted;
    }

    @Override
    public FilesAmazonS3Dto link(Long fileId, Long targetBucketAwsId, LinkFilesAmazonS3Dto input) {
        FilesAmazonS3Dto source = support.loadFile(fileId);
        BucketAwsDto target = bucketCatalog.findById(targetBucketAwsId)
                .orElseThrow(() -> new IllegalArgumentException("bucket_aws_id " + targetBucketAwsId + " no está registrado"));
        support.authorizeFile(source, "link-source");
        accessPolicy.checkBucket(target, "link-target");
        Integer documentId = input.getDocumentId() != null ? input.getDocumentId() : source.getDocumentId();
        support.validateDocumentAllowed(targetBucketAwsId, documentId);

        // Idempotente: el mismo objeto físico solo tiene una referencia por bucket.
        if (source.getS3ObjectId() != null) {
            Optional<FilesAmazonS3Dto> existing = repository.findByS3ObjectId(source.getS3ObjectId()).stream()
                    .filter(ref -> Objects.equals(ref.getBucketAwsId(), targetBucketAwsId))
                    .findFirst();
            if (existing.isPresent()) {
                return existing.get();
            }
        }

        CreateFilesAmazonS3Dto meta = CreateFilesAmazonS3Dto.builder()
                .fileName(source.getFileName())
                .key(source.getKey())
                .eTag(source.getETag())
                .s3Url(source.getS3Url())
                .route(source.getRoute())
                .documentId(documentId)
                .parentId(input.getParentId() != null ? input.getParentId() : source.getParentId())
                .reference(input.getReference() != null ? input.getReference() : source.getReference())
                .expirationDate(input.getExpirationDate() != null ? input.getExpirationDate() : source.getExpirationDate())
                .bucketAwsId(targetBucketAwsId)
                .s3ObjectId(source.getS3ObjectId())
                .contentHash(source.getContentHash())
                .sizeBytes(source.getSizeBytes())
                .build();

        FilesAmazonS3Dto linked;
        if (source.getS3ObjectId() != null) {
            // Bajo bloqueo: si el objeto se liberó mientras tanto, no se crea una referencia rota.
            linked = objectRegistry.addReference(source.getS3ObjectId(), meta)
                    .orElseThrow(() -> new NotFoundException("El archivo " + fileId + " ya no existe en Amazon S3"));
        } else {
            linked = repository.create(meta);
        }
        meterRegistry.counter("s3.files.link", "result", "success").increment();
        log.info("File {} linked to bucket_aws_id {} as reference {} (s3_object {})",
                fileId, targetBucketAwsId, linked.getId(), source.getS3ObjectId());
        return linked;
    }

    @Override
    public List<FilesAmazonS3Dto> linkAll(Long fileId, List<Long> targetBucketAwsIds, LinkFilesAmazonS3Dto input) {
        return targetBucketAwsIds.stream()
                .distinct()
                .map(targetId -> link(fileId, targetId, input))
                .toList();
    }

    @Override
    public FilesAmazonS3Dto updateDocumentId(Long id, Integer documentId) {
        FilesAmazonS3Dto file = support.loadFile(id);
        support.authorizeFile(file, "update-document");
        support.validateDocumentAllowed(file.getBucketAwsId(), documentId);
        UpdateFilesAmazonS3Dto upd = new UpdateFilesAmazonS3Dto();
        upd.setDocumentId(documentId);
        return repository.update(id, upd);
    }

    /**
     * Borra las referencias de esa clave en ese bucket. El objeto físico se borra de S3 solo si
     * ninguna otra referencia lo usa (por ejemplo, vínculos del mismo archivo en otros proyectos).
     */
    @Override
    public FilesAmazonS3Dto deleteByKeyAndBucket(String key, Long bucketAwsId) {
        List<FilesAmazonS3Dto> refs = repository.findByKeyAndBucketAwsId(key, bucketAwsId);
        if (refs.isEmpty()) {
            throw new NotFoundException(
                    "No se encontró archivo con key " + key + " y bucketAwsId " + bucketAwsId);
        }
        BucketAwsDto bucket = support.loadBucket(bucketAwsId);
        accessPolicy.checkBucket(bucket, "delete");

        refs.forEach(ref -> repository.deleteById(ref.getId()));

        Set<Long> objectIds = new LinkedHashSet<>();
        boolean legacyRows = false;
        for (FilesAmazonS3Dto ref : refs) {
            if (ref.getS3ObjectId() != null) {
                objectIds.add(ref.getS3ObjectId());
            } else {
                legacyRows = true;
            }
        }
        objectIds.forEach(support::releaseObject);
        if (legacyRows && objectIds.isEmpty()) {
            // Filas históricas sin s3_object: se mantiene el comportamiento anterior (borrar la clave).
            storageGateway.delete(bucket.getBucketName(), key);
        }

        meterRegistry.counter("s3.files.delete", "result", "success").increment();
        log.info("References deleted for s3://{}/{} ({} referencias)", bucket.getBucketName(), key, refs.size());
        return refs.get(0);
    }
}
