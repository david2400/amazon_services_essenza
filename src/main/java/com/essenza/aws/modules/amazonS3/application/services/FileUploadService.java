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
 * Subida y reemplazo de archivos (v1): validación de contenido, deduplicación por SHA-256 y
 * registro atómico objeto + referencia. Las llamadas a S3 quedan fuera de las transacciones.
 */
@Slf4j
@RequiredArgsConstructor
@Service
public class FileUploadService implements
        UploadFileUseCase, ReplaceFileUseCase, CreateFilesAmazonS3UseCase {

    private final FileServiceSupport support;
    private final FilesAmazonS3Repository repository;
    private final S3ObjectRepository s3ObjectRepository;
    private final StoredObjectRegistry objectRegistry;
    private final S3StorageGateway storageGateway;
    private final FileAccessPolicy accessPolicy;
    private final UploadContentValidator contentValidator;
    private final MeterRegistry meterRegistry;

    @Override
    public FilesAmazonS3Dto create(CreateFilesAmazonS3Dto input) {
        accessPolicy.checkBucket(support.loadBucket(input.getBucketAwsId()), "create");
        return repository.create(input);
    }

    @Override
    public FilesAmazonS3Dto upload(MultipartFile file,
                                   String bucket,
                                   String folder,
                                   CreateFilesAmazonS3Dto meta) {
        return support.timed("upload", () -> doUpload(file, bucket, folder, meta));
    }

    private FilesAmazonS3Dto doUpload(MultipartFile file,
                                      String bucket,
                                      String folder,
                                      CreateFilesAmazonS3Dto meta) {
        S3FolderValidator.validate(folder);
        BucketAwsDto registered = support.validateBucketMatchesRegistry(bucket, meta.getBucketAwsId());
        accessPolicy.checkBucket(registered, "upload");
        support.validateDocumentAllowed(meta.getBucketAwsId(), meta.getDocumentId());
        // Tipo real por contenido (no por extensión) + política del tipo documental.
        String contentType = contentValidator.validate(file, meta.getDocumentId());
        support.recordSize(file);

        String contentHash = support.sha256(file);

        // Dedup por contenido dentro del mismo bucket registrado: cero bytes transferidos.
        Optional<FilesAmazonS3Dto> deduplicated = referenceExistingContent(meta, contentHash, file);
        if (deduplicated.isPresent()) {
            return deduplicated.get();
        }

        String fileName = support.buildFileName(file);
        String key = support.buildObjectKey(folder, fileName);

        S3UploadResult uploadResult;
        try (InputStream content = file.getInputStream()) {
            uploadResult = storageGateway.upload(
                    bucket,
                    key,
                    contentType,
                    content,
                    file.getSize(),
                    contentHash
            );
        } catch (IOException e) {
            meterRegistry.counter("s3.files.upload", "result", "error").increment();
            throw new AwsServiceException("Failed to read file content for upload to S3", "S3_IO_ERROR", e);
        }

        S3ObjectDto object = S3ObjectDto.builder()
                .bucketAwsId(meta.getBucketAwsId())
                .objectKey(key)
                .contentHash(contentHash)
                .sizeBytes(file.getSize())
                .contentType(contentType)
                .eTag(uploadResult.getETag())
                .s3Url(uploadResult.getUrl())
                .build();
        meta.setFileName(fileName);
        meta.setKey(key);
        meta.setETag(uploadResult.getETag());
        meta.setS3Url(uploadResult.getUrl());
        meta.setContentHash(contentHash);
        meta.setSizeBytes(file.getSize());

        try {
            // Objeto + referencia en UNA transacción: si falla, no queda ni la fila ni la referencia.
            FilesAmazonS3Dto saved = objectRegistry.registerNewObject(object, meta);
            meterRegistry.counter("s3.files.upload", "result", "success").increment();
            log.info("File uploaded to s3://{}/{} (id={})", bucket, key, saved.getId());
            return saved;
        } catch (DuplicateContentException e) {
            // Una subida concurrente del mismo contenido ganó: se usa su objeto y se borra el nuestro.
            support.deleteQuietly(bucket, key);
            return referenceExistingContent(meta, contentHash, file)
                    .orElseThrow(() -> new AwsServiceException(
                            "No se pudo registrar el archivo: conflicto de contenido duplicado", "S3_DEDUP_CONFLICT", e));
        } catch (RuntimeException e) {
            // Compensación: si la persistencia falla, no dejar el objeto huérfano en S3.
            support.deleteQuietly(bucket, key);
            meterRegistry.counter("s3.files.upload", "result", "error").increment();
            throw e;
        }
    }

    /**
     * Si el contenido ya existe en el bucket, crea la referencia contra ese objeto (bajo bloqueo).
     * Vacío si no existe o si se liberó entre la búsqueda y el bloqueo.
     */
    private Optional<FilesAmazonS3Dto> referenceExistingContent(CreateFilesAmazonS3Dto meta,
                                                                String contentHash,
                                                                MultipartFile file) {
        Optional<S3ObjectDto> existing =
                s3ObjectRepository.findByBucketAwsIdAndContentHash(meta.getBucketAwsId(), contentHash);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        S3ObjectDto object = existing.get();
        support.fillMetaFromObject(meta, object, file);
        Optional<FilesAmazonS3Dto> saved = objectRegistry.addReference(object.getId(), meta);
        saved.ifPresent(ref -> {
            meterRegistry.counter("s3.files.upload", "result", "deduplicated").increment();
            log.info("Upload deduplicated: reference {} points to existing s3_object {} ({})",
                    ref.getId(), object.getId(), object.getObjectKey());
        });
        return saved;
    }

    @Override
    public FilesAmazonS3Dto replace(Long id, MultipartFile file) {
        return support.timed("replace", () -> doReplace(id, file));
    }

    private FilesAmazonS3Dto doReplace(Long id, MultipartFile file) {
        FilesAmazonS3Dto current = support.loadFile(id);
        BucketAwsDto bucket = support.loadBucket(current.getBucketAwsId());
        accessPolicy.checkBucket(bucket, "replace");
        String contentType = contentValidator.validate(file, current.getDocumentId());
        support.recordSize(file);
        String bucketName = bucket.getBucketName();
        String folder = bucket.getBucketFolder() != null ? bucket.getBucketFolder() : "";

        String contentHash = support.sha256(file);

        // Dedup también en el reemplazo: si el contenido ya existe, solo se repunta la referencia.
        Optional<FilesAmazonS3Dto> repointed = repointToExistingContent(id, current.getBucketAwsId(), contentHash, file);
        FilesAmazonS3Dto updated;
        if (repointed.isPresent()) {
            updated = repointed.get();
        } else {
            String newName = support.buildFileName(file);
            String newKey = support.buildObjectKey(folder, newName);
            S3UploadResult uploadResult;
            try (InputStream content = file.getInputStream()) {
                // Primero se sube el nuevo objeto: si falla, el archivo anterior sigue intacto.
                uploadResult = storageGateway.upload(
                        bucketName,
                        newKey,
                        contentType,
                        content,
                        file.getSize(),
                        contentHash
                );
            } catch (IOException e) {
                meterRegistry.counter("s3.files.replace", "result", "error").increment();
                throw new AwsServiceException("Failed to read file content for replace in S3", "S3_IO_ERROR", e);
            }

            S3ObjectDto object = S3ObjectDto.builder()
                    .bucketAwsId(current.getBucketAwsId())
                    .objectKey(newKey)
                    .contentHash(contentHash)
                    .sizeBytes(file.getSize())
                    .contentType(contentType)
                    .eTag(uploadResult.getETag())
                    .s3Url(uploadResult.getUrl())
                    .build();
            UpdateFilesAmazonS3Dto upd = new UpdateFilesAmazonS3Dto();
            upd.setFileName(newName);
            upd.setKey(newKey);
            upd.setETag(uploadResult.getETag());
            upd.setS3Url(uploadResult.getUrl());
            upd.setContentHash(contentHash);
            upd.setSizeBytes(file.getSize());

            try {
                // Objeto nuevo + repunte de la referencia en UNA transacción.
                updated = objectRegistry.registerNewObjectForReference(id, object, upd);
            } catch (DuplicateContentException e) {
                support.deleteQuietly(bucketName, newKey);
                updated = repointToExistingContent(id, current.getBucketAwsId(), contentHash, file)
                        .orElseThrow(() -> new AwsServiceException(
                                "No se pudo reemplazar el archivo: conflicto de contenido duplicado", "S3_DEDUP_CONFLICT", e));
            } catch (RuntimeException e) {
                // Compensación: si la referencia no se actualizó, el objeto nuevo no debe quedar en S3.
                support.deleteQuietly(bucketName, newKey);
                meterRegistry.counter("s3.files.replace", "result", "error").increment();
                throw e;
            }
        }

        // El objeto anterior queda libre solo después de que la referencia se actualizó.
        if (!Objects.equals(current.getS3ObjectId(), updated.getS3ObjectId())) {
            support.releaseObject(current.getS3ObjectId());
        }
        meterRegistry.counter("s3.files.replace", "result", "success").increment();
        log.info("File {} replaced (dedup={})", id, repointed.isPresent());
        return updated;
    }

    /** Repunta la referencia a un objeto existente con el mismo contenido, bajo bloqueo. */
    private Optional<FilesAmazonS3Dto> repointToExistingContent(Long fileId,
                                                                Long bucketAwsId,
                                                                String contentHash,
                                                                MultipartFile file) {
        Optional<S3ObjectDto> existing = s3ObjectRepository.findByBucketAwsIdAndContentHash(bucketAwsId, contentHash);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        S3ObjectDto object = existing.get();
        UpdateFilesAmazonS3Dto upd = new UpdateFilesAmazonS3Dto();
        upd.setFileName(support.fileName(file));
        upd.setKey(object.getObjectKey());
        upd.setETag(object.getETag());
        upd.setS3Url(object.getS3Url());
        upd.setContentHash(object.getContentHash());
        upd.setSizeBytes(object.getSizeBytes());
        return objectRegistry.repointReference(fileId, object.getId(), upd);
    }
}
