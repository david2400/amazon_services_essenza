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
 * Consultas, descargas y URLs prefirmadas de archivos (v1), siempre tras la autorización por aplicativo.
 */
@Slf4j
@RequiredArgsConstructor
@Service
public class FileQueryService implements
        DownloadFileUseCase, CreatePresignedGetUrlUseCase, FindFilesAmazonS3ByIdUseCase, FindFilesAmazonS3UseCase,
        FindFilesAmazonS3ByDocumentIdUseCase, FindFilesAmazonS3ByBucketAwsIdUseCase, FindFilesAmazonS3ByParentIdUseCase,
        FindFileReferencesUseCase, FindS3ObjectsByBucketAwsIdUseCase {

    private final FileServiceSupport support;
    private final FilesAmazonS3Repository repository;
    private final S3ObjectRepository s3ObjectRepository;
    private final BucketAwsRepository bucketCatalog;
    private final S3StorageGateway storageGateway;
    private final FileAccessPolicy accessPolicy;
    private final MeterRegistry meterRegistry;

    @Override
    @Transactional(readOnly = true)
    public Optional<FilesAmazonS3Dto> findById(Long id) {
        Optional<FilesAmazonS3Dto> file = repository.findById(id);
        file.ifPresent(f -> support.authorizeFile(f, "find"));
        return file;
    }

    @Override
    @Transactional(readOnly = true)
    public Page<FilesAmazonS3Dto> findAll(Pageable pageable) {
        accessPolicy.checkUnscopedListing("list-all");
        return repository.findAll(pageable);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<FilesAmazonS3Dto> findByDocumentId(Integer documentId, Pageable pageable) {
        accessPolicy.checkUnscopedListing("list-by-document");
        return repository.findByDocumentId(documentId, pageable);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<FilesAmazonS3Dto> findByBucketAwsId(Long bucketAwsId, Pageable pageable) {
        bucketCatalog.findById(bucketAwsId).ifPresent(bucket -> accessPolicy.checkBucket(bucket, "list-by-bucket"));
        return repository.findByBucketAwsId(bucketAwsId, pageable);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<FilesAmazonS3Dto> findByParentId(Long parentId, Pageable pageable) {
        accessPolicy.checkUnscopedListing("list-by-parent");
        return repository.findByParentId(parentId, pageable);
    }

    @Override
    @Transactional(readOnly = true)
    public List<FilesAmazonS3Dto> findReferences(Long fileId) {
        FilesAmazonS3Dto file = support.loadFile(fileId);
        support.authorizeFile(file, "find-references");
        if (file.getS3ObjectId() == null) {
            return List.of(file);
        }
        return repository.findByS3ObjectId(file.getS3ObjectId());
    }

    @Override
    @Transactional(readOnly = true)
    public Page<S3ObjectDto> findObjectsByBucketAwsId(Long bucketAwsId, Pageable pageable) {
        bucketCatalog.findById(bucketAwsId).ifPresent(bucket -> accessPolicy.checkBucket(bucket, "list-objects"));
        return s3ObjectRepository.findByBucketAwsId(bucketAwsId, pageable);
    }

    @Override
    public S3ObjectStream download(String bucket, String key) {
        return support.timed("download", () -> {
            accessPolicy.checkBucket(support.validateBucketRegistered(bucket), "download");
            S3ObjectStream stream = storageGateway.download(bucket, key);
            meterRegistry.counter("s3.files.download", "result", "success").increment();
            return stream;
        });
    }

    @Override
    public S3ObjectStream download(Long fileId) {
        return support.timed("download", () -> {
            FilesAmazonS3Dto file = support.loadFile(fileId);
            support.authorizeFile(file, "download");
            FileServiceSupport.ObjectLocation location = support.resolveLocation(file);
            S3ObjectStream stream = storageGateway.download(location.bucketName(), location.objectKey());
            meterRegistry.counter("s3.files.download", "result", "success").increment();
            return stream;
        });
    }

    @Override
    public String createPresignedGetUrl(String bucket, String key, Duration ttl) {
        return support.timed("presign", () -> {
            accessPolicy.checkBucket(support.validateBucketRegistered(bucket), "presign");
            return storageGateway.createPresignedGetUrl(bucket, key, support.boundedTtl(ttl));
        });
    }

    @Override
    public String createPresignedGetUrl(Long fileId, Duration ttl) {
        return support.timed("presign", () -> {
            FilesAmazonS3Dto file = support.loadFile(fileId);
            support.authorizeFile(file, "presign");
            FileServiceSupport.ObjectLocation location = support.resolveLocation(file);
            return storageGateway.createPresignedGetUrl(location.bucketName(), location.objectKey(), support.boundedTtl(ttl));
        });
    }
}
