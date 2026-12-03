package com.essenza.aws.modules.amazonS3.application.services;

import com.essenza.aws.modules.amazonS3.application.output.transaction.TransactionRunner;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.CreatePresignedGetUrlUseCase;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.DeleteFilesAmazonS3UseCase;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.DownloadFileUseCase;
import com.essenza.aws.modules.amazonS3.application.input.files_amazon.UploadFileUseCase;
import com.essenza.aws.modules.amazonS3.application.input.managed_document.AddDocumentVersionUseCase;
import com.essenza.aws.modules.amazonS3.application.input.managed_document.CreateDocumentDownloadUrlUseCase;
import com.essenza.aws.modules.amazonS3.application.input.managed_document.CreateManagedDocumentUseCase;
import com.essenza.aws.modules.amazonS3.application.input.managed_document.DeleteManagedDocumentUseCase;
import com.essenza.aws.modules.amazonS3.application.input.managed_document.GetManagedDocumentUseCase;
import com.essenza.aws.modules.amazonS3.application.input.managed_document.ListDocumentVersionsUseCase;
import com.essenza.aws.modules.amazonS3.application.input.managed_document.SearchManagedDocumentsUseCase;
import com.essenza.aws.modules.amazonS3.application.input.managed_document.SetLegalHoldUseCase;
import com.essenza.aws.modules.amazonS3.application.input.managed_document.StreamDocumentContentUseCase;
import com.essenza.aws.modules.amazonS3.application.output.repository.BucketAwsRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.DocumentAuditLog;
import com.essenza.aws.modules.amazonS3.application.output.repository.DocumentRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.ManagedDocumentRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.S3ObjectRepository;
import com.essenza.aws.modules.amazonS3.domain.dto.bucketaws.BucketAwsDto;
import com.essenza.aws.modules.amazonS3.domain.dto.document.DocumentDto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.CreateFilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.FilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.CreateManagedDocumentDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.DocumentContent;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.DocumentDownloadUrlDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.DocumentSearchCriteria;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.DocumentVersionDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ManagedDocumentDto;
import com.essenza.aws.modules.amazonS3.domain.dto.s3object.S3ObjectDto;
import com.essenza.aws.modules.amazonS3.domain.model.DocumentStatus;
import com.essenza.aws.modules.amazonS3.domain.model.NewDocument;
import com.essenza.aws.modules.amazonS3.domain.model.NewDocumentVersion;
import com.essenza.aws.modules.amazonS3.domain.model.VersionStatus;
import com.essenza.aws.modules.amazonS3.domain.exception.DocumentNotReadyException;
import com.essenza.aws.shared.config.AwsProperties;
import com.essenza.aws.shared.exceptions.NotFoundException;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Documentos gestionados (API v2). Construido SOBRE el módulo de archivos v1: cada versión es una
 * referencia de {@code amazon_s3_files}, así hereda deduplicación, checksum, validación de tipo,
 * SSE-KMS, autorización por aplicativo y ref-count sin duplicar esa lógica.
 *
 * <p>El consumidor nunca envía ni recibe bucket, carpeta ni clave de S3: la ubicación se deriva de
 * {@code {carpeta del proyecto}/tipo-{id}/{aaaa}/{mm}/{uuid}.{ext}}.
 *
 * <p>Las llamadas a S3 (a través de los casos de uso v1) quedan fuera de las transacciones; si el
 * registro del documento falla después de subir, se borra la referencia recién creada.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ManagedDocumentServiceImpl implements
        CreateManagedDocumentUseCase,
        AddDocumentVersionUseCase,
        GetManagedDocumentUseCase,
        ListDocumentVersionsUseCase,
        SearchManagedDocumentsUseCase,
        CreateDocumentDownloadUrlUseCase,
        StreamDocumentContentUseCase,
        DeleteManagedDocumentUseCase,
        SetLegalHoldUseCase {

    static final int MAX_METADATA_KEY = 64;
    static final int MAX_METADATA_VALUE = 255;

    private final ManagedDocumentRepository documents;
    private final DocumentAuditLog auditLog;
    private final DocumentEvents events;
    private final BucketAwsRepository bucketCatalog;
    private final DocumentRepository documentTypes;
    private final S3ObjectRepository s3Objects;
    private final FileAccessPolicy accessPolicy;
    private final UploadFileUseCase uploadFile;
    private final DeleteFilesAmazonS3UseCase deleteFile;
    private final CreatePresignedGetUrlUseCase presignFile;
    private final DownloadFileUseCase downloadFile;
    private final MeterRegistry meterRegistry;
    private final AwsProperties awsProperties;
    private final PublicDocuments publicDocuments;
    private final Clock clock;
    private final TransactionRunner transactions;

    @Override
    public ManagedDocumentDto create(CreateManagedDocumentDto input, MultipartFile file) {
        requireFile(file);
        validateMetadata(input.getMetadata());
        BucketAwsDto bucket = bucketCatalog.findById(input.getBucketAwsId())
                .orElseThrow(() -> new IllegalArgumentException("bucket_aws_id " + input.getBucketAwsId() + " no está registrado"));
        accessPolicy.checkBucket(bucket, "document-create");
        Optional<DocumentDto> type = loadType(input.getDocumentTypeId());
        boolean isPublic = publicDocuments.isPublic(type);

        FilesAmazonS3Dto stored = store(bucket, input.getDocumentTypeId(), file, isPublic);
        String publicUrl = publicUrlOf(bucket, stored, isPublic);
        NewDocument document = new NewDocument(bucket.getId(), input.getDocumentTypeId(),
                input.getBusinessEntity(), input.getBusinessId(), input.getMetadata(),
                type.map(this::expiration).orElse(null));
        ManagedDocumentDto created;
        try {
            NewDocumentVersion version = versionOf(stored, file, publicUrl);
            created = transactions.inTransaction(() -> {
                ManagedDocumentDto result = documents.createWithFirstVersion(document, version);
                if (result.getStatus() == DocumentStatus.AVAILABLE) {
                    events.available(result, 1);
                }
                return result;
            });
        } catch (RuntimeException e) {
            compensate(stored);
            throw e;
        }
        auditLog.record(created.getId(), 1, "CREATED");
        meterRegistry.counter("documents.created", "result", "success").increment();
        log.info("Documento {} creado en bucket_aws_id {} (referencia {})", created.getId(), bucket.getId(), stored.getId());
        return created;
    }

    @Override
    public ManagedDocumentDto addVersion(String documentId, MultipartFile file) {
        requireFile(file);
        ManagedDocumentDto current = loadVisible(documentId, "document-add-version");
        if (current.getStatus() == DocumentStatus.DELETED || current.getStatus() == DocumentStatus.PURGED) {
            throw new NotFoundException("Documento " + documentId + " no existe");
        }
        BucketAwsDto bucket = loadBucket(current.getBucketAwsId());
        boolean isPublic = current.getDocumentTypeId() != null
                && publicDocuments.isPublic(documentTypes.findById(current.getDocumentTypeId()));

        FilesAmazonS3Dto stored = store(bucket, current.getDocumentTypeId(), file, isPublic);
        String publicUrl = publicUrlOf(bucket, stored, isPublic);
        ManagedDocumentDto updated;
        try {
            NewDocumentVersion version = versionOf(stored, file, publicUrl);
            updated = transactions.inTransaction(() -> {
                ManagedDocumentDto result = documents.addVersion(documentId, version);
                if (version.status() == VersionStatus.AVAILABLE) {
                    events.available(result, result.getCurrentVersion());
                }
                return result;
            });
        } catch (RuntimeException e) {
            compensate(stored);
            throw e;
        }
        auditLog.record(documentId, updated.getCurrentVersion(), "VERSION_ADDED");
        meterRegistry.counter("documents.versions.added", "result", "success").increment();
        return updated;
    }

    @Override
    public ManagedDocumentDto get(String documentId) {
        return loadVisible(documentId, "document-get");
    }

    @Override
    public List<DocumentVersionDto> versions(String documentId) {
        loadVisible(documentId, "document-versions");
        return documents.findVersions(documentId);
    }

    @Override
    public Page<ManagedDocumentDto> search(DocumentSearchCriteria criteria, Pageable pageable) {
        if (criteria.bucketAwsId() == null) {
            throw new IllegalArgumentException("Debe filtrar por bucketAwsId");
        }
        bucketCatalog.findById(criteria.bucketAwsId())
                .ifPresent(bucket -> accessPolicy.checkBucket(bucket, "document-search"));
        return documents.search(criteria, pageable);
    }

    @Override
    public DocumentDownloadUrlDto createDownloadUrl(String documentId, Integer versionNo, Duration ttl) {
        loadAvailable(documentId, "document-download-url");
        DocumentVersionDto version = loadVersion(documentId, versionNo);
        Duration effectiveTtl = ttl != null ? ttl : Duration.ofMinutes(5);
        String url = presignFile.createPresignedGetUrl(version.getFileId(), effectiveTtl);
        auditLog.record(documentId, version.getVersionNo(), "DOWNLOAD_URL_ISSUED");
        return new DocumentDownloadUrlDto(url, version.getOriginalName(), version.getVersionNo(),
                Instant.now(clock).plus(effectiveTtl));
    }

    @Override
    public DocumentContent content(String documentId, Integer versionNo) {
        loadAvailable(documentId, "document-content");
        DocumentVersionDto version = loadVersion(documentId, versionNo);
        DocumentContent content = new DocumentContent(downloadFile.download(version.getFileId()),
                version.getOriginalName(), version.getVersionNo());
        auditLog.record(documentId, version.getVersionNo(), "CONTENT_STREAMED");
        return content;
    }

    @Override
    public ManagedDocumentDto delete(String documentId) {
        ManagedDocumentDto current = loadVisible(documentId, "document-delete");
        if (current.getStatus() == DocumentStatus.DELETED || current.getStatus() == DocumentStatus.PURGED) {
            return current;
        }
        ManagedDocumentDto deleted = transactions.inTransaction(() -> {
            ManagedDocumentDto result = documents.markDeleted(documentId);
            events.deleted(result);
            return result;
        });
        auditLog.record(documentId, deleted.getCurrentVersion(), "DELETED");
        meterRegistry.counter("documents.deleted", "result", "success").increment();
        return deleted;
    }

    // ----------------------------------------------------------------- helpers

    /** Sube el archivo con el caso de uso v1 en la carpeta que decide el servicio. */
    private FilesAmazonS3Dto store(BucketAwsDto bucket, Integer documentTypeId, MultipartFile file, boolean isPublic) {
        CreateFilesAmazonS3Dto meta = CreateFilesAmazonS3Dto.builder()
                .bucketAwsId(bucket.getId())
                .documentId(documentTypeId)
                .build();
        String folder = isPublic ? publicDocuments.folder(documentTypeId) : folderFor(bucket, documentTypeId);
        return uploadFile.upload(file, bucket.getBucketName(), folder, meta);
    }

    /**
     * URL permanente de un documento público. Si la deduplicación reutilizó un objeto PRIVADO con el
     * mismo contenido, su URL respondería 403: se revierte y se pide usar un proyecto solo público.
     */
    private String publicUrlOf(BucketAwsDto bucket, FilesAmazonS3Dto stored, boolean isPublic) {
        if (!isPublic) {
            return null;
        }
        if (!publicDocuments.isPublicKey(stored.getKey())) {
            compensate(stored);
            throw new IllegalArgumentException("Este contenido ya existe como archivo privado en el proyecto "
                    + bucket.getId() + "; registre los documentos públicos en un bucket_aws_id solo para contenido público");
        }
        return publicDocuments.url(bucket.getBucketName(), stored.getKey());
    }

    String folderFor(BucketAwsDto bucket, Integer documentTypeId) {
        ZonedDateTime now = ZonedDateTime.now(clock.withZone(ZoneOffset.UTC));
        String base = bucket.getBucketFolder() == null ? "" : bucket.getBucketFolder().trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String type = documentTypeId != null ? "tipo-" + documentTypeId : "general";
        String path = type + "/" + now.getYear() + "/" + String.format("%02d", now.getMonthValue());
        return base.isEmpty() ? path : base + "/" + path;
    }

    private NewDocumentVersion versionOf(FilesAmazonS3Dto stored, MultipartFile file, String publicUrl) {
        String mimeType = stored.getS3ObjectId() == null ? file.getContentType()
                : s3Objects.findById(stored.getS3ObjectId()).map(S3ObjectDto::getContentType).orElse(file.getContentType());
        return new NewDocumentVersion(stored.getId(), originalName(file), mimeType,
                stored.getSizeBytes() != null ? stored.getSizeBytes() : file.getSize(), stored.getContentHash(),
                initialVersionStatus(), publicUrl);
    }

    /** Con antivirus activo toda versión nueva espera el resultado antes de poder descargarse. */
    VersionStatus initialVersionStatus() {
        return awsProperties.getS3().getScan().getMode() == AwsProperties.S3.Scan.Mode.GUARDDUTY
                ? VersionStatus.PENDING_SCAN : VersionStatus.AVAILABLE;
    }

    @Override
    public ManagedDocumentDto setLegalHold(String documentId, boolean legalHold) {
        ManagedDocumentDto document = loadVisible(documentId, "document-legal-hold");
        if (document.getStatus() == DocumentStatus.PURGED) {
            throw new IllegalArgumentException("El documento " + documentId + " ya fue purgado");
        }
        ManagedDocumentDto updated = documents.setLegalHold(documentId, legalHold);
        auditLog.record(documentId, updated.getCurrentVersion(), legalHold ? "LEGAL_HOLD_ON" : "LEGAL_HOLD_OFF");
        return updated;
    }

    private void compensate(FilesAmazonS3Dto stored) {
        try {
            deleteFile.deleteById(stored.getId());
        } catch (RuntimeException e) {
            log.warn("No se pudo compensar la referencia {} tras fallar el registro del documento: {}",
                    stored.getId(), e.getMessage());
        }
    }

    private Optional<DocumentDto> loadType(Integer documentTypeId) {
        if (documentTypeId == null) {
            return Optional.empty();
        }
        return Optional.of(documentTypes.findById(documentTypeId)
                .orElseThrow(() -> new IllegalArgumentException("El tipo documental " + documentTypeId + " no existe")));
    }

    /** Vencimiento según {@code validity_days} del tipo documental, si lo define. */
    private Instant expiration(DocumentDto type) {
        Integer days = type.getValidityDays();
        return days != null && days > 0 ? Instant.now(clock).plus(Duration.ofDays(days)) : null;
    }

    /** Documento visible para el llamador (incluye borrados, para consultarlos). 404 si es de otro aplicativo. */
    private ManagedDocumentDto loadVisible(String documentId, String operation) {
        ManagedDocumentDto document = documents.findById(documentId)
                .orElseThrow(() -> new NotFoundException("Documento " + documentId + " no existe"));
        accessPolicy.checkBucket(loadBucket(document.getBucketAwsId()), operation);
        return document;
    }

    /**
     * Igual que {@link #loadVisible}, pero un documento borrado, purgado o rechazado responde 404 y uno
     * en análisis 409.
     */
    ManagedDocumentDto loadAvailable(String documentId, String operation) {
        ManagedDocumentDto document = loadVisible(documentId, operation);
        if (document.getStatus() == DocumentStatus.PENDING_SCAN) {
            throw new DocumentNotReadyException("El documento " + documentId + " está en análisis antivirus");
        }
        if (document.getStatus() != DocumentStatus.AVAILABLE) {
            throw new NotFoundException("Documento " + documentId + " no existe");
        }
        return document;
    }

    /** Versión descargable: 404 si no existe o fue rechazada, 409 si aún está en análisis. */
    private DocumentVersionDto loadVersion(String documentId, Integer versionNo) {
        DocumentVersionDto version = documents.findVersion(documentId, versionNo)
                .orElseThrow(() -> new NotFoundException("La versión " + versionNo + " del documento " + documentId + " no existe"));
        if (version.getStatus() == VersionStatus.PENDING_SCAN) {
            throw new DocumentNotReadyException("La versión " + version.getVersionNo() + " del documento "
                    + documentId + " está en análisis antivirus; intente de nuevo en unos minutos");
        }
        if (version.getStatus() == VersionStatus.REJECTED) {
            throw new NotFoundException("La versión " + version.getVersionNo() + " del documento " + documentId + " no existe");
        }
        return version;
    }

    private BucketAwsDto loadBucket(Long bucketAwsId) {
        return bucketCatalog.findById(bucketAwsId)
                .orElseThrow(() -> new NotFoundException("Bucket no encontrado con id " + bucketAwsId));
    }

    private static void requireFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("El archivo no puede estar vacío");
        }
    }

    private static void validateMetadata(Map<String, String> metadata) {
        if (metadata == null) {
            return;
        }
        metadata.forEach((key, value) -> {
            if (key == null || key.isBlank() || key.length() > MAX_METADATA_KEY) {
                throw new IllegalArgumentException("Las claves de metadata deben tener entre 1 y " + MAX_METADATA_KEY + " caracteres");
            }
            if (value != null && value.length() > MAX_METADATA_VALUE) {
                throw new IllegalArgumentException("El valor de metadata '" + key + "' supera " + MAX_METADATA_VALUE + " caracteres");
            }
        });
    }

    /** Nombre original sin rutas (algunos navegadores envían C:\...\archivo.pdf). */
    private static String originalName(MultipartFile file) {
        String name = file.getOriginalFilename();
        if (name == null || name.isBlank()) {
            return "archivo";
        }
        String clean = name.replace('\\', '/');
        clean = clean.substring(clean.lastIndexOf('/') + 1).trim();
        if (clean.length() > 255) {
            clean = clean.substring(clean.length() - 255);
        }
        return clean.isEmpty() ? "archivo" : clean;
    }
}
