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
import org.springframework.stereotype.Component;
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
 * Lógica compartida por los servicios de archivos v1 ({@link FileUploadService}, {@link FileQueryService},
 * {@link FileLifecycleService}): carga y autorización, validación de buckets y tipos documentales,
 * liberación de objetos (ref-count), hash, claves y métricas.
 */
@Slf4j
@RequiredArgsConstructor
@Component
public class FileServiceSupport {

    private final FilesAmazonS3Repository repository;
    private final S3ObjectRepository s3ObjectRepository;
    private final StoredObjectRegistry objectRegistry;
    private final BucketAwsRepository bucketCatalog;
    private final DocumentBucketAwsRepository documentBucketRepository;
    private final S3StorageGateway storageGateway;
    private final FileAccessPolicy accessPolicy;
    private final AwsProperties awsProperties;
    private final MeterRegistry meterRegistry;

    /**
     * Política documento↔bucket: si el bucket declara tipos de documento permitidos
     * en {@code document_bucket_aws}, solo se aceptan esos tipos. Un bucket sin
     * tipos declarados acepta cualquiera (compatibilidad con registros anteriores).
     */
    void validateDocumentAllowed(Long bucketAwsId, Integer documentId) {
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

    /**
     * Libera el objeto físico si ya no quedan referencias activas apuntando a él: marca su
     * registro como liberado (transacción con bloqueo) y DESPUÉS lo borra de S3. Filas
     * históricas sin {@code s3_object_id} se ignoran.
     */
    void releaseObject(Long s3ObjectId) {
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
    void fillMetaFromObject(CreateFilesAmazonS3Dto meta, S3ObjectDto object, MultipartFile file) {
        meta.setFileName(fileName(file));
        meta.setKey(object.getObjectKey());
        meta.setETag(object.getETag());
        meta.setS3Url(object.getS3Url());
        meta.setS3ObjectId(object.getId());
        meta.setContentHash(object.getContentHash());
        meta.setSizeBytes(object.getSizeBytes());
    }

    /** SHA-256 del contenido en hexadecimal. Lee el stream sin cargarlo en memoria. */
    String sha256(MultipartFile file) {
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

    String fileName(MultipartFile file) {
        return file.getOriginalFilename() != null ? file.getOriginalFilename() : buildFileName(file);
    }

    /**
     * Evita subir a un bucket distinto del registrado para {@code bucket_aws_id}.
     *
     * @throws IllegalArgumentException (400) si el id no existe o el bucket no coincide.
     */
    BucketAwsDto validateBucketMatchesRegistry(String bucket, Long bucketAwsId) {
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
    BucketAwsDto validateBucketRegistered(String bucket) {
        return bucketCatalog.findByBucketName(bucket)
                .orElseThrow(() -> new IllegalArgumentException("El bucket '" + bucket + "' no está registrado"));
    }

    FilesAmazonS3Dto loadFile(Long fileId) {
        return repository.findById(fileId)
                .orElseThrow(() -> new NotFoundException("Archivo con id " + fileId + " no existe"));
    }

    BucketAwsDto loadBucket(Long bucketAwsId) {
        return bucketCatalog.findById(bucketAwsId)
                .orElseThrow(() -> new NotFoundException("Bucket no encontrado con id " + bucketAwsId));
    }

    /** La autorización se evalúa sobre el bucket de la referencia (el proyecto dueño de ese registro). */
    void authorizeFile(FilesAmazonS3Dto file, String operation) {
        accessPolicy.checkBucket(loadBucket(file.getBucketAwsId()), operation);
    }

    /**
     * Resuelve el bucket y la clave físicos de una referencia. Si la referencia
     * apunta a un {@code s3_object} (dedup/vínculo), la ubicación es la del objeto
     * — que puede ser el bucket de otro proyecto. Filas históricas sin objeto
     * usan su propio key/bucket.
     */
    ObjectLocation resolveLocation(FilesAmazonS3Dto file) {
        if (file.getS3ObjectId() != null) {
            S3ObjectDto object = s3ObjectRepository.findById(file.getS3ObjectId())
                    .orElseThrow(() -> new NotFoundException("Objeto físico " + file.getS3ObjectId() + " no existe"));
            BucketAwsDto bucket = loadBucket(object.getBucketAwsId());
            return new ObjectLocation(bucket.getBucketName(), object.getObjectKey());
        }
        BucketAwsDto bucket = loadBucket(file.getBucketAwsId());
        return new ObjectLocation(bucket.getBucketName(), file.getKey());
    }

    Duration boundedTtl(Duration ttl) {
        Duration maxTtl = awsProperties.getS3().getPresignedUrlMaxTtl();
        Duration effectiveTtl = ttl != null ? ttl : Duration.ofMinutes(10);
        if (effectiveTtl.compareTo(maxTtl) > 0) {
            throw new IllegalArgumentException("El TTL de la URL prefirmada no puede superar " + maxTtl.toMinutes() + " minutos");
        }
        return effectiveTtl;
    }

    record ObjectLocation(String bucketName, String objectKey) {
    }

    /**
     * Mide la duración de una operación: {@code s3.files.operation.duration{operation, result}}.
     * {@code result=error} incluye rechazos de validación y autorización.
     */
    <T> T timed(String operation, Supplier<T> action) {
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
    void recordSize(MultipartFile file) {
        DistributionSummary.builder("s3.files.size")
                .baseUnit("bytes")
                .register(meterRegistry)
                .record(file.getSize());
    }

    /** Borrado best-effort usado como compensación: nunca debe ocultar el error original. */
    void deleteQuietly(String bucket, String key) {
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
    String buildFileName(MultipartFile file) {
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

    String buildObjectKey(String folder, String fileName) {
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
