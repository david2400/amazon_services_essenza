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
 * Las llamadas a AWS S3 se ejecutan FUERA de transacciones de base de datos: los métodos que
 * hablan con S3 no son transaccionales y la persistencia se delega a los puertos, que manejan
 * su propia transacción por operación.
 *
 * <p><b>Deduplicación por contenido</b>: cada objeto físico se registra una vez en
 * {@code s3_objects} (SHA-256 + bucket, con índice único). Si el contenido ya existe en el
 * bucket registrado, la subida solo crea una nueva referencia lógica en {@code amazon_s3_files}
 * sin transferir bytes a S3. El objeto físico se borra de S3 únicamente cuando su última
 * referencia activa desaparece (ref-count).
 *
 * <p><b>Atomicidad</b>: objeto + referencia se registran en una sola transacción
 * ({@link StoredObjectRegistry}), y las referencias nuevas y la liberación de un objeto se
 * serializan con un bloqueo de fila, para que no queden referencias apuntando a objetos borrados.
 *
 * <p><b>Autorización</b>: cada operación pasa por {@link FileAccessPolicy} (aplicativo del token
 * frente al {@code application_id} del bucket), en modo observación por defecto.
 */
@Slf4j
@RequiredArgsConstructor
@Service
public class FilesAmazonS3ServiceImpl implements
        UploadFileUseCase,
        DownloadFileUseCase,
        CreatePresignedGetUrlUseCase,
        LinkFileToBucketUseCase,
        ReplaceFileUseCase,
        UpdateDocumentIdUseCase,
        DeleteFileByKeyAndBucketUseCase,
        CreateFilesAmazonS3UseCase,
        UpdateFilesAmazonS3UseCase,
        DeleteFilesAmazonS3UseCase,
        FindFilesAmazonS3ByIdUseCase,
        FindFilesAmazonS3UseCase,
        FindFilesAmazonS3ByDocumentIdUseCase,
        FindFilesAmazonS3ByBucketAwsIdUseCase,
        FindFilesAmazonS3ByParentIdUseCase,
        FindFileReferencesUseCase,
        FindS3ObjectsByBucketAwsIdUseCase {

    private final FilesAmazonS3Repository repository;
    private final S3ObjectRepository s3ObjectRepository;
    private final StoredObjectRegistry objectRegistry;
    private final BucketAwsRepository bucketCatalog;
    private final DocumentBucketAwsRepository documentBucketRepository;
    private final S3StorageGateway storageGateway;
    private final FileAccessPolicy accessPolicy;
    private final UploadContentValidator contentValidator;
    private final AwsProperties awsProperties;
    private final MeterRegistry meterRegistry;

    @Override
    public FilesAmazonS3Dto create(CreateFilesAmazonS3Dto input) {
        accessPolicy.checkBucket(loadBucket(input.getBucketAwsId()), "create");
        return repository.create(input);
    }

    @Override
    public FilesAmazonS3Dto update(Long id, UpdateFileMetadataDto input) {
        FilesAmazonS3Dto file = loadFile(id);
        authorizeFile(file, "update");
        validateDocumentAllowed(file.getBucketAwsId(), input.getDocumentId());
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
        authorizeFile(file, "delete");
        boolean deleted = repository.deleteById(id);
        if (deleted) {
            releaseObject(file.getS3ObjectId());
        }
        return deleted;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<FilesAmazonS3Dto> findById(Long id) {
        Optional<FilesAmazonS3Dto> file = repository.findById(id);
        file.ifPresent(f -> authorizeFile(f, "find"));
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
        FilesAmazonS3Dto file = loadFile(fileId);
        authorizeFile(file, "find-references");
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

    // --- S3 logic methods (Use cases) ---

    @Override
    public FilesAmazonS3Dto upload(MultipartFile file,
                                   String bucket,
                                   String folder,
                                   CreateFilesAmazonS3Dto meta) {
        return timed("upload", () -> doUpload(file, bucket, folder, meta));
    }

    private FilesAmazonS3Dto doUpload(MultipartFile file,
                                      String bucket,
                                      String folder,
                                      CreateFilesAmazonS3Dto meta) {
        S3FolderValidator.validate(folder);
        BucketAwsDto registered = validateBucketMatchesRegistry(bucket, meta.getBucketAwsId());
        accessPolicy.checkBucket(registered, "upload");
        validateDocumentAllowed(meta.getBucketAwsId(), meta.getDocumentId());
        // Tipo real por contenido (no por extensión) + política del tipo documental.
        String contentType = contentValidator.validate(file, meta.getDocumentId());
        recordSize(file);

        String contentHash = sha256(file);

        // Dedup por contenido dentro del mismo bucket registrado: cero bytes transferidos.
        Optional<FilesAmazonS3Dto> deduplicated = referenceExistingContent(meta, contentHash, file);
        if (deduplicated.isPresent()) {
            return deduplicated.get();
        }

        String fileName = buildFileName(file);
        String key = buildObjectKey(folder, fileName);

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
            deleteQuietly(bucket, key);
            return referenceExistingContent(meta, contentHash, file)
                    .orElseThrow(() -> new AwsServiceException(
                            "No se pudo registrar el archivo: conflicto de contenido duplicado", "S3_DEDUP_CONFLICT", e));
        } catch (RuntimeException e) {
            // Compensación: si la persistencia falla, no dejar el objeto huérfano en S3.
            deleteQuietly(bucket, key);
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
        fillMetaFromObject(meta, object, file);
        Optional<FilesAmazonS3Dto> saved = objectRegistry.addReference(object.getId(), meta);
        saved.ifPresent(ref -> {
            meterRegistry.counter("s3.files.upload", "result", "deduplicated").increment();
            log.info("Upload deduplicated: reference {} points to existing s3_object {} ({})",
                    ref.getId(), object.getId(), object.getObjectKey());
        });
        return saved;
    }

    @Override
    public S3ObjectStream download(String bucket, String key) {
        return timed("download", () -> {
            accessPolicy.checkBucket(validateBucketRegistered(bucket), "download");
            S3ObjectStream stream = storageGateway.download(bucket, key);
            meterRegistry.counter("s3.files.download", "result", "success").increment();
            return stream;
        });
    }

    @Override
    public S3ObjectStream download(Long fileId) {
        return timed("download", () -> {
            FilesAmazonS3Dto file = loadFile(fileId);
            authorizeFile(file, "download");
            ObjectLocation location = resolveLocation(file);
            S3ObjectStream stream = storageGateway.download(location.bucketName(), location.objectKey());
            meterRegistry.counter("s3.files.download", "result", "success").increment();
            return stream;
        });
    }

    @Override
    public String createPresignedGetUrl(String bucket, String key, Duration ttl) {
        return timed("presign", () -> {
            accessPolicy.checkBucket(validateBucketRegistered(bucket), "presign");
            return storageGateway.createPresignedGetUrl(bucket, key, boundedTtl(ttl));
        });
    }

    @Override
    public String createPresignedGetUrl(Long fileId, Duration ttl) {
        return timed("presign", () -> {
            FilesAmazonS3Dto file = loadFile(fileId);
            authorizeFile(file, "presign");
            ObjectLocation location = resolveLocation(file);
            return storageGateway.createPresignedGetUrl(location.bucketName(), location.objectKey(), boundedTtl(ttl));
        });
    }

    @Override
    public FilesAmazonS3Dto link(Long fileId, Long targetBucketAwsId, LinkFilesAmazonS3Dto input) {
        FilesAmazonS3Dto source = loadFile(fileId);
        BucketAwsDto target = bucketCatalog.findById(targetBucketAwsId)
                .orElseThrow(() -> new IllegalArgumentException("bucket_aws_id " + targetBucketAwsId + " no está registrado"));
        authorizeFile(source, "link-source");
        accessPolicy.checkBucket(target, "link-target");
        Integer documentId = input.getDocumentId() != null ? input.getDocumentId() : source.getDocumentId();
        validateDocumentAllowed(targetBucketAwsId, documentId);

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

    /**
     * Política documento↔bucket: si el bucket declara tipos de documento permitidos
     * en {@code document_bucket_aws}, solo se aceptan esos tipos. Un bucket sin
     * tipos declarados acepta cualquiera (compatibilidad con registros anteriores).
     */
    private void validateDocumentAllowed(Long bucketAwsId, Integer documentId) {
        if (documentId == null) {
            return;
        }
        boolean declaresTypes = !documentBucketRepository
                .findByBucketAwsId(bucketAwsId, Pageable.ofSize(1)).isEmpty();
        if (declaresTypes && documentBucketRepository.findById(documentId, bucketAwsId).isEmpty()) {
            throw new IllegalArgumentException(
                    "El documento " + documentId + " no está habilitado para bucket_aws_id " + bucketAwsId);
        }
    }

    @Override
    public FilesAmazonS3Dto replace(Long id, MultipartFile file) {
        return timed("replace", () -> doReplace(id, file));
    }

    private FilesAmazonS3Dto doReplace(Long id, MultipartFile file) {
        FilesAmazonS3Dto current = loadFile(id);
        BucketAwsDto bucket = loadBucket(current.getBucketAwsId());
        accessPolicy.checkBucket(bucket, "replace");
        String contentType = contentValidator.validate(file, current.getDocumentId());
        recordSize(file);
        String bucketName = bucket.getBucketName();
        String folder = bucket.getBucketFolder() != null ? bucket.getBucketFolder() : "";

        String contentHash = sha256(file);

        // Dedup también en el reemplazo: si el contenido ya existe, solo se repunta la referencia.
        Optional<FilesAmazonS3Dto> repointed = repointToExistingContent(id, current.getBucketAwsId(), contentHash, file);
        FilesAmazonS3Dto updated;
        if (repointed.isPresent()) {
            updated = repointed.get();
        } else {
            String newName = buildFileName(file);
            String newKey = buildObjectKey(folder, newName);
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
                deleteQuietly(bucketName, newKey);
                updated = repointToExistingContent(id, current.getBucketAwsId(), contentHash, file)
                        .orElseThrow(() -> new AwsServiceException(
                                "No se pudo reemplazar el archivo: conflicto de contenido duplicado", "S3_DEDUP_CONFLICT", e));
            } catch (RuntimeException e) {
                // Compensación: si la referencia no se actualizó, el objeto nuevo no debe quedar en S3.
                deleteQuietly(bucketName, newKey);
                meterRegistry.counter("s3.files.replace", "result", "error").increment();
                throw e;
            }
        }

        // El objeto anterior queda libre solo después de que la referencia se actualizó.
        if (!Objects.equals(current.getS3ObjectId(), updated.getS3ObjectId())) {
            releaseObject(current.getS3ObjectId());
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
        upd.setFileName(fileName(file));
        upd.setKey(object.getObjectKey());
        upd.setETag(object.getETag());
        upd.setS3Url(object.getS3Url());
        upd.setContentHash(object.getContentHash());
        upd.setSizeBytes(object.getSizeBytes());
        return objectRegistry.repointReference(fileId, object.getId(), upd);
    }

    @Override
    public FilesAmazonS3Dto updateDocumentId(Long id, Integer documentId) {
        FilesAmazonS3Dto file = loadFile(id);
        authorizeFile(file, "update-document");
        validateDocumentAllowed(file.getBucketAwsId(), documentId);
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
        BucketAwsDto bucket = loadBucket(bucketAwsId);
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
        objectIds.forEach(this::releaseObject);
        if (legacyRows && objectIds.isEmpty()) {
            // Filas históricas sin s3_object: se mantiene el comportamiento anterior (borrar la clave).
            storageGateway.delete(bucket.getBucketName(), key);
        }

        meterRegistry.counter("s3.files.delete", "result", "success").increment();
        log.info("References deleted for s3://{}/{} ({} referencias)", bucket.getBucketName(), key, refs.size());
        return refs.get(0);
    }

    /**
     * Libera el objeto físico si ya no quedan referencias activas apuntando a él: marca su
     * registro como liberado (transacción con bloqueo) y DESPUÉS lo borra de S3. Filas
     * históricas sin {@code s3_object_id} se ignoran.
     */
    private void releaseObject(Long s3ObjectId) {
        if (s3ObjectId == null) {
            return;
        }
        objectRegistry.releaseIfUnreferenced(s3ObjectId).ifPresent(object -> {
            bucketCatalog.findById(object.getBucketAwsId()).ifPresent(bucket ->
                    deleteQuietly(bucket.getBucketName(), object.getObjectKey()));
            meterRegistry.counter("s3.objects.released", "result", "success").increment();
            log.info("s3_object {} released (no references left)", s3ObjectId);
        });
    }

    /** Copia los datos del objeto físico existente a la nueva referencia lógica. */
    private void fillMetaFromObject(CreateFilesAmazonS3Dto meta, S3ObjectDto object, MultipartFile file) {
        meta.setFileName(fileName(file));
        meta.setKey(object.getObjectKey());
        meta.setETag(object.getETag());
        meta.setS3Url(object.getS3Url());
        meta.setS3ObjectId(object.getId());
        meta.setContentHash(object.getContentHash());
        meta.setSizeBytes(object.getSizeBytes());
    }

    /** SHA-256 del contenido en hexadecimal. Lee el stream sin cargarlo en memoria. */
    private String sha256(MultipartFile file) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = new DigestInputStream(file.getInputStream(), digest)) {
                in.transferTo(OutputStreamNull.INSTANCE);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 no disponible en la JVM", e);
        } catch (IOException e) {
            meterRegistry.counter("s3.files.upload", "result", "error").increment();
            throw new AwsServiceException("Failed to read file content for hashing", "S3_IO_ERROR", e);
        }
    }

    private String fileName(MultipartFile file) {
        return file.getOriginalFilename() != null ? file.getOriginalFilename() : buildFileName(file);
    }

    /**
     * Evita subir a un bucket distinto del registrado para {@code bucket_aws_id}.
     *
     * @throws IllegalArgumentException (400) si el id no existe o el bucket no coincide.
     */
    private BucketAwsDto validateBucketMatchesRegistry(String bucket, Long bucketAwsId) {
        BucketAwsDto registered = bucketCatalog.findById(bucketAwsId)
                .orElseThrow(() -> new IllegalArgumentException("bucket_aws_id " + bucketAwsId + " no está registrado"));
        if (!Objects.equals(registered.getBucketName(), bucket)) {
            throw new IllegalArgumentException("El bucket indicado no corresponde al bucket_aws_id " + bucketAwsId);
        }
        return registered;
    }

    /**
     * Solo se puede leer/pre-firmar objetos de buckets registrados en el catálogo,
     * para no exponer buckets arbitrarios accesibles con las credenciales del servicio.
     */
    private BucketAwsDto validateBucketRegistered(String bucket) {
        return bucketCatalog.findByBucketName(bucket)
                .orElseThrow(() -> new IllegalArgumentException("El bucket '" + bucket + "' no está registrado"));
    }

    private FilesAmazonS3Dto loadFile(Long fileId) {
        return repository.findById(fileId)
                .orElseThrow(() -> new NotFoundException("Archivo con id " + fileId + " no existe"));
    }

    private BucketAwsDto loadBucket(Long bucketAwsId) {
        return bucketCatalog.findById(bucketAwsId)
                .orElseThrow(() -> new NotFoundException("Bucket no encontrado con id " + bucketAwsId));
    }

    /** La autorización se evalúa sobre el bucket de la referencia (el proyecto dueño de ese registro). */
    private void authorizeFile(FilesAmazonS3Dto file, String operation) {
        accessPolicy.checkBucket(loadBucket(file.getBucketAwsId()), operation);
    }

    /**
     * Resuelve el bucket y la clave físicos de una referencia. Si la referencia
     * apunta a un {@code s3_object} (dedup/vínculo), la ubicación es la del objeto
     * — que puede ser el bucket de otro proyecto. Filas históricas sin objeto
     * usan su propio key/bucket.
     */
    private ObjectLocation resolveLocation(FilesAmazonS3Dto file) {
        if (file.getS3ObjectId() != null) {
            S3ObjectDto object = s3ObjectRepository.findById(file.getS3ObjectId())
                    .orElseThrow(() -> new NotFoundException("Objeto físico " + file.getS3ObjectId() + " no existe"));
            BucketAwsDto bucket = loadBucket(object.getBucketAwsId());
            return new ObjectLocation(bucket.getBucketName(), object.getObjectKey());
        }
        BucketAwsDto bucket = loadBucket(file.getBucketAwsId());
        return new ObjectLocation(bucket.getBucketName(), file.getKey());
    }

    private Duration boundedTtl(Duration ttl) {
        Duration maxTtl = awsProperties.getS3().getPresignedUrlMaxTtl();
        Duration effectiveTtl = ttl != null ? ttl : Duration.ofMinutes(10);
        if (effectiveTtl.compareTo(maxTtl) > 0) {
            throw new IllegalArgumentException("El TTL de la URL prefirmada no puede superar " + maxTtl.toMinutes() + " minutos");
        }
        return effectiveTtl;
    }

    private record ObjectLocation(String bucketName, String objectKey) {
    }

    /**
     * Mide la duración de una operación: {@code s3.files.operation.duration{operation, result}}.
     * {@code result=error} incluye rechazos de validación y autorización.
     */
    private <T> T timed(String operation, Supplier<T> action) {
        Timer.Sample sample = Timer.start(meterRegistry);
        String result = "error";
        try {
            T value = action.get();
            result = "success";
            return value;
        } finally {
            sample.stop(Timer.builder("s3.files.operation.duration")
                    .tag("operation", operation)
                    .tag("result", result)
                    .register(meterRegistry));
        }
    }

    /** Distribución de tamaños subidos ({@code s3.files.size}, en bytes). */
    private void recordSize(MultipartFile file) {
        DistributionSummary.builder("s3.files.size")
                .baseUnit("bytes")
                .register(meterRegistry)
                .record(file.getSize());
    }

    /** Borrado best-effort usado como compensación: nunca debe ocultar el error original. */
    private void deleteQuietly(String bucket, String key) {
        try {
            storageGateway.delete(bucket, key);
        } catch (RuntimeException e) {
            log.warn("Compensation delete failed for s3://{}/{}: {}", bucket, key, e.getMessage());
        }
    }

    /**
     * Nombre físico: UUID + extensión del original. La extensión solo admite letras y dígitos
     * (máx. 10): un nombre como {@code a.b/c} no puede inyectar una ruta en la clave.
     */
    private String buildFileName(MultipartFile file) {
        String original = file.getOriginalFilename();
        String extension = "bin";
        if (original != null && original.contains(".")) {
            String candidate = original.substring(original.lastIndexOf('.') + 1).toLowerCase(java.util.Locale.ROOT);
            if (candidate.matches("[a-z0-9]{1,10}")) {
                extension = candidate;
            }
        }
        return UUID.randomUUID() + "." + extension;
    }

    private String buildObjectKey(String folder, String fileName) {
        if (folder == null || folder.isBlank()) {
            return fileName;
        }
        String sanitized = folder.endsWith("/") ? folder : folder + "/";
        return sanitized + fileName;
    }

    /** Sink que descarta los bytes (para el cálculo del hash sin cargar el archivo en memoria). */
    private static final class OutputStreamNull extends java.io.OutputStream {
        private static final OutputStreamNull INSTANCE = new OutputStreamNull();

        @Override
        public void write(int b) {
        }

        @Override
        public void write(byte[] b, int off, int len) {
        }
    }
}
