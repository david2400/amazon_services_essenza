package com.essenza.aws.modules.amazonS3.application.services;

import com.essenza.aws.modules.amazonS3.domain.model.UploadedPart;
import com.essenza.aws.modules.amazonS3.domain.model.PresignedPart;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.MultipartTicketDto;
import com.essenza.aws.modules.amazonS3.application.output.transaction.TransactionRunner;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.DeleteFilesAmazonS3UseCase;
import com.essenza.aws.modules.amazonS3.application.input.managed_document.CompleteDirectUploadUseCase;
import com.essenza.aws.modules.amazonS3.application.input.managed_document.InitiateDirectUploadUseCase;
import com.essenza.aws.modules.amazonS3.application.output.repository.BucketAwsRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.DocumentAuditLog;
import com.essenza.aws.modules.amazonS3.application.output.repository.DocumentRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.ManagedDocumentRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.S3ObjectRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.StoredObjectRegistry;
import com.essenza.aws.modules.amazonS3.application.output.repository.UploadSessionRepository;
import com.essenza.aws.modules.amazonS3.application.output.storage.S3StorageGateway;
import com.essenza.aws.modules.amazonS3.domain.dto.bucketaws.BucketAwsDto;
import com.essenza.aws.modules.amazonS3.domain.dto.document.DocumentDto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.CreateFilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.FilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.InitiateUploadDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ManagedDocumentDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.UploadTicketDto;
import com.essenza.aws.modules.amazonS3.domain.dto.s3object.S3ObjectDto;
import com.essenza.aws.modules.amazonS3.domain.exception.DocumentNotReadyException;
import com.essenza.aws.modules.amazonS3.domain.exception.DuplicateContentException;
import com.essenza.aws.modules.amazonS3.domain.model.DocumentKeys;
import com.essenza.aws.modules.amazonS3.domain.model.DocumentStatus;
import com.essenza.aws.modules.amazonS3.domain.model.NewDocument;
import com.essenza.aws.modules.amazonS3.domain.model.NewDocumentVersion;
import com.essenza.aws.modules.amazonS3.domain.model.PresignedUpload;
import com.essenza.aws.modules.amazonS3.domain.model.StoredObjectInfo;
import com.essenza.aws.modules.amazonS3.domain.model.UploadSession;
import com.essenza.aws.modules.amazonS3.domain.model.VersionStatus;
import com.essenza.aws.modules.amazonS3.domain.validation.S3FolderValidator;
import com.essenza.aws.shared.config.AwsProperties;
import com.essenza.aws.shared.exceptions.AwsServiceException;
import com.essenza.aws.shared.exceptions.NotFoundException;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Carga directa a S3 (los bytes no pasan por el servicio):
 * <ol>
 *   <li>{@code initiate}: valida lo declarado (tipo, tamaño, política del tipo documental), decide la
 *       clave y firma un PUT que fija tipo, tamaño, SHA-256 y cifrado.</li>
 *   <li>El cliente sube el archivo a S3 con esa URL.</li>
 *   <li>{@code complete}: verifica en S3 tamaño y SHA-256, detecta el tipo real leyendo los primeros
 *       bytes, deduplica y registra objeto + referencia + documento/versión.</li>
 * </ol>
 * Cada paso que falla después de la subida borra el objeto subido, para no dejar huérfanos en S3.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DirectUploadServiceImpl implements InitiateDirectUploadUseCase, CompleteDirectUploadUseCase {

    /** Límite de S3: máximo 10.000 partes por carga. */
    static final int MAX_PARTS = 10_000;

    private final UploadSessionRepository sessions;
    private final ManagedDocumentRepository documents;
    private final DocumentAuditLog auditLog;
    private final DocumentEvents events;
    private final BucketAwsRepository bucketCatalog;
    private final DocumentRepository documentTypes;
    private final S3ObjectRepository s3Objects;
    private final StoredObjectRegistry objectRegistry;
    private final S3StorageGateway storage;
    private final UploadContentValidator contentValidator;
    private final FileAccessPolicy accessPolicy;
    private final DeleteFilesAmazonS3UseCase deleteFile;
    private final AwsProperties awsProperties;
    private final PublicDocuments publicDocuments;
    private final MeterRegistry meterRegistry;
    private final Clock clock;
    private final TransactionRunner transactions;

    @Override
    public UploadTicketDto initiate(InitiateUploadDto input) {
        if (input.getBucketAwsId() == null) {
            throw new IllegalArgumentException("bucketAwsId es obligatorio");
        }
        BucketAwsDto bucket = bucketCatalog.findById(input.getBucketAwsId())
                .orElseThrow(() -> new IllegalArgumentException("bucket_aws_id " + input.getBucketAwsId() + " no está registrado"));
        accessPolicy.checkBucket(bucket, "direct-upload-initiate");
        if (input.getDocumentTypeId() != null && documentTypes.findById(input.getDocumentTypeId()).isEmpty()) {
            throw new IllegalArgumentException("El tipo documental " + input.getDocumentTypeId() + " no existe");
        }
        return openSession(bucket, null, input.getDocumentTypeId(), input.getBusinessEntity(),
                input.getBusinessId(), input.getMetadata(), input);
    }

    @Override
    public UploadTicketDto initiateVersion(String documentId, InitiateUploadDto input) {
        ManagedDocumentDto document = documents.findById(documentId)
                .orElseThrow(() -> new NotFoundException("Documento " + documentId + " no existe"));
        BucketAwsDto bucket = loadBucket(document.getBucketAwsId());
        accessPolicy.checkBucket(bucket, "direct-upload-initiate-version");
        if (document.getStatus() == DocumentStatus.DELETED || document.getStatus() == DocumentStatus.PURGED) {
            throw new NotFoundException("Documento " + documentId + " no existe");
        }
        return openSession(bucket, documentId, document.getDocumentTypeId(), null, null, null, input);
    }

    @Override
    public ManagedDocumentDto complete(String uploadId, List<UploadedPart> parts) {
        UploadSession session = sessions.findById(uploadId)
                .orElseThrow(() -> new NotFoundException("Carga " + uploadId + " no existe"));
        BucketAwsDto bucket = loadBucket(session.bucketAwsId());
        accessPolicy.checkBucket(bucket, "direct-upload-complete");

        if (UploadSession.COMPLETED.equals(session.status()) && session.resultDocumentId() != null) {
            // Idempotente: un "complete" repetido devuelve el mismo documento.
            return documents.findById(session.resultDocumentId())
                    .orElseThrow(() -> new NotFoundException("Documento " + session.resultDocumentId() + " no existe"));
        }
        if (!UploadSession.PENDING.equals(session.status())) {
            throw new IllegalArgumentException("La carga " + uploadId + " no está pendiente (" + session.status() + ")");
        }
        if (Instant.now(clock).isAfter(session.expiresAt())) {
            if (sessions.transition(uploadId, UploadSession.PENDING, UploadSession.EXPIRED, null)) {
                discard(bucket, session);
            }
            throw new IllegalArgumentException("La carga " + uploadId + " venció; inicie una nueva");
        }
        if (session.multipart()) {
            // Antes de reclamar la sesión: si el cliente mandó mal las partes recibe 400 y puede corregirlas
            // sin perder lo subido (en archivos grandes, empezar de cero es caro).
            joinPartsIfNeeded(session, bucket, parts);
        }
        if (!sessions.transition(uploadId, UploadSession.PENDING, UploadSession.PROCESSING, null)) {
            throw new DocumentNotReadyException("La carga " + uploadId + " se está procesando en otra petición");
        }

        try {
            ManagedDocumentDto result = verifyAndRegister(session, bucket);
            sessions.transition(uploadId, UploadSession.PROCESSING, UploadSession.COMPLETED, result.getId());
            meterRegistry.counter("documents.direct_upload.completed", "result", "success").increment();
            return result;
        } catch (NotYetUploadedException e) {
            // El cliente aún no terminó el PUT: la sesión vuelve a PENDING para reintentar.
            sessions.transition(uploadId, UploadSession.PROCESSING, UploadSession.PENDING, null);
            throw new DocumentNotReadyException(e.getMessage());
        } catch (IllegalArgumentException e) {
            // Contenido inválido: se rechaza la carga y se borra lo subido.
            sessions.transition(uploadId, UploadSession.PROCESSING, UploadSession.REJECTED, null);
            discard(bucket, session);
            meterRegistry.counter("documents.direct_upload.completed", "result", "rejected").increment();
            throw e;
        } catch (RuntimeException e) {
            // Error técnico (S3, base de datos): se puede reintentar el "complete".
            sessions.transition(uploadId, UploadSession.PROCESSING, UploadSession.PENDING, null);
            meterRegistry.counter("documents.direct_upload.completed", "result", "error").increment();
            throw e;
        }
    }

    // ----------------------------------------------------------------- pasos

    private UploadTicketDto openSession(BucketAwsDto bucket, String documentId, Integer documentTypeId,
                                        String businessEntity, String businessId, Map<String, String> metadata,
                                        InitiateUploadDto input) {
        AwsProperties.S3.DirectUpload config = awsProperties.getS3().getDirectUpload();
        long maxSize = Math.max(config.getMaxSizeBytes(), config.getMultipartMaxSizeBytes());
        if (input.getSizeBytes() == null || input.getSizeBytes() <= 0 || input.getSizeBytes() > maxSize) {
            throw new IllegalArgumentException("sizeBytes debe estar entre 1 y " + maxSize);
        }
        boolean multipart = input.getSizeBytes() >= config.getMultipartThresholdBytes()
                || input.getSizeBytes() > config.getMaxSizeBytes();
        String sha256 = requireSha256(input.getSha256());
        String contentType = input.getContentType().split(";")[0].trim().toLowerCase(Locale.ROOT);
        // Primer filtro con lo declarado; al completar se repite con el tipo real.
        contentValidator.checkPolicy(contentType, input.getSizeBytes(), documentTypeId);

        String originalName = DocumentKeys.originalName(input.getFileName());
        boolean isPublic = documentTypeId != null && publicDocuments.isPublic(documentTypes.findById(documentTypeId));
        String folder = isPublic ? publicDocuments.folder(documentTypeId)
                : DocumentKeys.folder(bucket.getBucketFolder(), documentTypeId, clock);
        S3FolderValidator.validate(folder);
        String key = DocumentKeys.objectKey(folder, originalName);
        if (multipart) {
            return openMultipartSession(bucket, documentId, documentTypeId, businessEntity, businessId, metadata,
                    key, originalName, contentType, input.getSizeBytes(), sha256, config);
        }
        Instant expiresAt = Instant.now(clock).plus(config.getTtl());

        UploadSession session = sessions.create(new UploadSession(null, bucket.getId(), documentId, documentTypeId,
                businessEntity, businessId, metadata, key, originalName, contentType, input.getSizeBytes(), sha256,
                UploadSession.PENDING, expiresAt, null));
        PresignedUpload presigned = storage.presignPut(bucket.getBucketName(), key, contentType,
                input.getSizeBytes(), sha256, config.getTtl());
        meterRegistry.counter("documents.direct_upload.initiated").increment();
        log.info("Carga directa {} iniciada para bucket_aws_id {} ({} bytes)", session.id(), bucket.getId(), input.getSizeBytes());
        return new UploadTicketDto(session.id(), "PUT", presigned.url(), presigned.headers(), presigned.expiresAt());
    }

    private UploadTicketDto openMultipartSession(BucketAwsDto bucket, String documentId, Integer documentTypeId,
                                                 String businessEntity, String businessId, Map<String, String> metadata,
                                                 String key, String originalName, String contentType, long sizeBytes,
                                                 String sha256, AwsProperties.S3.DirectUpload config) {
        long partSize = partSize(sizeBytes, config.getPartSizeBytes());
        int partCount = (int) ((sizeBytes + partSize - 1) / partSize);
        Instant expiresAt = Instant.now(clock).plus(config.getMultipartTtl());
        String s3UploadId = storage.createMultipartUpload(bucket.getBucketName(), key, contentType);
        UploadSession session;
        List<PresignedPart> parts;
        try {
            session = sessions.create(new UploadSession(null, bucket.getId(), documentId, documentTypeId,
                    businessEntity, businessId, metadata, key, originalName, contentType, sizeBytes, sha256,
                    UploadSession.PENDING, expiresAt, null, s3UploadId, partSize));
            parts = storage.presignUploadParts(bucket.getBucketName(), key, s3UploadId, partCount, config.getMultipartTtl());
        } catch (RuntimeException e) {
            abortQuietly(bucket.getBucketName(), key, s3UploadId);
            throw e;
        }
        meterRegistry.counter("documents.direct_upload.initiated", "mode", "multipart").increment();
        log.info("Carga por partes {} iniciada para bucket_aws_id {} ({} bytes, {} partes de {} bytes)",
                session.id(), bucket.getId(), sizeBytes, partCount, partSize);
        return new UploadTicketDto(session.id(), "PUT", null, Map.of(), expiresAt,
                new MultipartTicketDto(partSize, partCount, parts));
    }

    /** Tamaño de parte: el configurado, o el necesario para no pasar de 10.000 partes (límite de S3). */
    static long partSize(long sizeBytes, long configured) {
        long minimum = (sizeBytes + MAX_PARTS - 1) / MAX_PARTS;
        long size = Math.max(configured, minimum);
        long mb = 1024L * 1024;
        return ((size + mb - 1) / mb) * mb; // redondeado a MB
    }

    /** Une las partes en S3 si aún no se hizo (un "complete" repetido ya encuentra el objeto). */
    private void joinPartsIfNeeded(UploadSession session, BucketAwsDto bucket, List<UploadedPart> parts) {
        if (storage.head(bucket.getBucketName(), session.objectKey()).isPresent()) {
            return;
        }
        int expected = (int) ((session.sizeBytes() + session.partSizeBytes() - 1) / session.partSizeBytes());
        if (parts == null || parts.size() != expected) {
            throw new IllegalArgumentException("Envíe las " + expected + " partes (partNumber y eTag) de la carga "
                    + session.id() + "; llegaron " + (parts == null ? 0 : parts.size()));
        }
        List<UploadedPart> sorted = parts.stream().sorted(Comparator.comparingInt(UploadedPart::partNumber)).toList();
        for (int i = 0; i < sorted.size(); i++) {
            UploadedPart part = sorted.get(i);
            if (part.partNumber() != i + 1 || part.eTag() == null || part.eTag().isBlank()) {
                throw new IllegalArgumentException("Las partes deben ser 1.." + expected + ", cada una con su eTag");
            }
        }
        storage.completeMultipartUpload(bucket.getBucketName(), session.objectKey(), session.multipartUploadId(), sorted);
    }

    private ManagedDocumentDto verifyAndRegister(UploadSession session, BucketAwsDto bucket) {
        StoredObjectInfo info = storage.head(bucket.getBucketName(), session.objectKey())
                .orElseThrow(() -> new NotYetUploadedException("El archivo de la carga " + session.id() + " aún no está en S3"));
        if (info.contentLength() == null || !info.contentLength().equals(session.sizeBytes())) {
            throw new IllegalArgumentException("El tamaño subido (" + info.contentLength()
                    + ") no coincide con el declarado (" + session.sizeBytes() + ")");
        }
        if (session.multipart()) {
            // En una carga por partes S3 no tiene el SHA-256 del archivo completo: se calcula leyéndolo.
            // Sin esto, un SHA-256 declarado falso podría enlazar (por deduplicación) el contenido de otro.
            if (!session.sha256().equalsIgnoreCase(storage.sha256Hex(bucket.getBucketName(), session.objectKey()))) {
                throw new IllegalArgumentException("El SHA-256 del archivo subido no coincide con el declarado");
            }
        } else {
            String expectedChecksum = Base64.getEncoder().encodeToString(HexFormat.of().parseHex(session.sha256()));
            if (info.checksumSha256() != null && !info.checksumSha256().equals(expectedChecksum)) {
                throw new IllegalArgumentException("El SHA-256 del archivo subido no coincide con el declarado");
            }
        }

        byte[] prefix = storage.readPrefix(bucket.getBucketName(), session.objectKey(),
                awsProperties.getS3().getDirectUpload().getInspectBytes());
        String detected = contentValidator.detect(prefix, session.originalName());
        String contentType = UploadContentValidator.GENERIC.equals(detected) ? session.declaredContentType() : detected;
        contentValidator.checkPolicy(contentType, session.sizeBytes(), session.documentTypeId());

        FilesAmazonS3Dto reference = registerReference(session, bucket, info, contentType);
        String publicUrl = null;
        if (publicDocuments.isPublicKey(session.objectKey())) {
            // La sesión se abrió para un tipo público. Si la dedup reutilizó un objeto privado, su URL daría 403.
            if (!publicDocuments.isPublicKey(reference.getKey())) {
                deleteFile.deleteById(reference.getId());
                throw new IllegalArgumentException("Este contenido ya existe como archivo privado en el proyecto "
                        + bucket.getId() + "; registre los documentos públicos en un bucket_aws_id solo para contenido público");
            }
            publicUrl = publicDocuments.url(bucket.getBucketName(), reference.getKey());
        }
        NewDocumentVersion version = new NewDocumentVersion(reference.getId(), session.originalName(), contentType,
                session.sizeBytes(), session.sha256(), initialVersionStatus(), publicUrl);
        try {
            Instant expiresAt = session.documentId() != null ? null : Optional.ofNullable(session.documentTypeId())
                    .flatMap(documentTypes::findById)
                    .map(DocumentDto::getValidityDays)
                    .filter(days -> days > 0)
                    .map(days -> Instant.now(clock).plus(Duration.ofDays(days)))
                    .orElse(null);
            ManagedDocumentDto result = transactions.inTransaction(() -> {
                ManagedDocumentDto saved = session.documentId() == null
                        ? documents.createWithFirstVersion(new NewDocument(bucket.getId(), session.documentTypeId(),
                                session.businessEntity(), session.businessId(), session.metadata(), expiresAt), version)
                        : documents.addVersion(session.documentId(), version);
                if (version.status() == VersionStatus.AVAILABLE) {
                    events.available(saved, saved.getCurrentVersion());
                }
                return saved;
            });
            if (session.documentId() == null) {
                auditLog.record(result.getId(), 1, "CREATED");
            } else {
                auditLog.record(result.getId(), result.getCurrentVersion(), "VERSION_ADDED");
            }
            return result;
        } catch (RuntimeException e) {
            // La referencia ya existe: se libera (y con ella el objeto, si nadie más lo usa).
            try {
                deleteFile.deleteById(reference.getId());
            } catch (RuntimeException cleanup) {
                log.warn("No se pudo liberar la referencia {}: {}", reference.getId(), cleanup.getMessage());
            }
            throw e;
        }
    }

    /** Deduplica contra el bucket; si el contenido ya existía, borra el objeto recién subido. */
    private FilesAmazonS3Dto registerReference(UploadSession session, BucketAwsDto bucket,
                                               StoredObjectInfo info, String contentType) {
        Optional<FilesAmazonS3Dto> existing = referenceExisting(session, bucket);
        if (existing.isPresent()) {
            return existing.get();
        }
        String fileName = session.objectKey().substring(session.objectKey().lastIndexOf('/') + 1);
        S3ObjectDto object = S3ObjectDto.builder()
                .bucketAwsId(bucket.getId())
                .objectKey(session.objectKey())
                .contentHash(session.sha256())
                .sizeBytes(session.sizeBytes())
                .contentType(contentType)
                .eTag(info.eTag())
                .build();
        CreateFilesAmazonS3Dto reference = CreateFilesAmazonS3Dto.builder()
                .bucketAwsId(bucket.getId())
                .documentId(session.documentTypeId())
                .fileName(fileName)
                .key(session.objectKey())
                .eTag(info.eTag())
                .contentHash(session.sha256())
                .sizeBytes(session.sizeBytes())
                .build();
        try {
            return objectRegistry.registerNewObject(object, reference);
        } catch (DuplicateContentException e) {
            return referenceExisting(session, bucket)
                    .orElseThrow(() -> new AwsServiceException("Conflicto de contenido duplicado", "S3_DEDUP_CONFLICT", e));
        }
    }

    private Optional<FilesAmazonS3Dto> referenceExisting(UploadSession session, BucketAwsDto bucket) {
        Optional<S3ObjectDto> existing = s3Objects.findByBucketAwsIdAndContentHash(bucket.getId(), session.sha256());
        if (existing.isEmpty() || session.objectKey().equals(existing.get().getObjectKey())) {
            return Optional.empty();
        }
        S3ObjectDto object = existing.get();
        CreateFilesAmazonS3Dto reference = CreateFilesAmazonS3Dto.builder()
                .bucketAwsId(bucket.getId())
                .documentId(session.documentTypeId())
                .fileName(object.getObjectKey().substring(object.getObjectKey().lastIndexOf('/') + 1))
                .key(object.getObjectKey())
                .eTag(object.getETag())
                .s3Url(object.getS3Url())
                .contentHash(object.getContentHash())
                .sizeBytes(object.getSizeBytes())
                .build();
        Optional<FilesAmazonS3Dto> saved = objectRegistry.addReference(object.getId(), reference);
        if (saved.isPresent()) {
            // El contenido ya estaba en S3: la copia recién subida sobra.
            deleteQuietly(bucket.getBucketName(), session.objectKey());
            meterRegistry.counter("s3.files.upload", "result", "deduplicated").increment();
        }
        return saved;
    }

    private VersionStatus initialVersionStatus() {
        return awsProperties.getS3().getScan().getMode() == AwsProperties.S3.Scan.Mode.GUARDDUTY
                ? VersionStatus.PENDING_SCAN : VersionStatus.AVAILABLE;
    }

    private static String requireSha256(String sha256) {
        if (sha256 == null || !sha256.matches("^[0-9a-fA-F]{64}$")) {
            throw new IllegalArgumentException("sha256 debe ser el hash SHA-256 del archivo en hexadecimal (64 caracteres)");
        }
        return sha256.toLowerCase(Locale.ROOT);
    }

    private BucketAwsDto loadBucket(Long bucketAwsId) {
        return bucketCatalog.findById(bucketAwsId)
                .orElseThrow(() -> new NotFoundException("Bucket no encontrado con id " + bucketAwsId));
    }

    /** Descarta lo subido: el objeto y, si es una carga por partes, las partes sueltas. */
    private void discard(BucketAwsDto bucket, UploadSession session) {
        if (session.multipart()) {
            abortQuietly(bucket.getBucketName(), session.objectKey(), session.multipartUploadId());
        }
        deleteQuietly(bucket.getBucketName(), session.objectKey());
    }

    private void abortQuietly(String bucket, String key, String s3UploadId) {
        try {
            storage.abortMultipartUpload(bucket, key, s3UploadId);
        } catch (RuntimeException e) {
            // El lifecycle AbortIncompleteMultipartUpload del bucket las limpia de todos modos.
            log.warn("No se pudo abortar la carga por partes de s3://{}/{}: {}", bucket, key, e.getMessage());
        }
    }

    private void deleteQuietly(String bucket, String key) {
        try {
            storage.delete(bucket, key);
        } catch (RuntimeException e) {
            log.warn("No se pudo borrar s3://{}/{}: {}", bucket, key, e.getMessage());
        }
    }

    /** El objeto aún no está en S3 (el cliente no terminó el PUT). */
    static final class NotYetUploadedException extends RuntimeException {
        NotYetUploadedException(String message) {
            super(message);
        }
    }
}
