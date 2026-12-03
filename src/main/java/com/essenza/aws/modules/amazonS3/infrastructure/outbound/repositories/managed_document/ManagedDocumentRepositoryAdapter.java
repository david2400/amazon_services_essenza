package com.essenza.aws.modules.amazonS3.infrastructure.outbound.repositories.managed_document;

import com.essenza.aws.modules.amazonS3.application.output.repository.ManagedDocumentRepository;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.DocumentSearchCriteria;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.DocumentVersionDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ManagedDocumentDto;
import com.essenza.aws.modules.amazonS3.domain.model.DocumentStatus;
import com.essenza.aws.modules.amazonS3.domain.model.NewDocument;
import com.essenza.aws.modules.amazonS3.domain.model.NewDocumentVersion;
import com.essenza.aws.modules.amazonS3.domain.model.VersionStatus;
import com.essenza.aws.modules.amazonS3.infrastructure.outbound.persistence.mysql.amazon.managed_document.DocumentVersionEntity;
import com.essenza.aws.modules.amazonS3.infrastructure.outbound.persistence.mysql.amazon.managed_document.ManagedDocumentEntity;
import com.essenza.aws.shared.exceptions.NotFoundException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Mapeo manual entidad ↔ DTO (el metadato JSON y la versión vigente no encajan en MapStruct). */
@Repository
@RequiredArgsConstructor
public class ManagedDocumentRepositoryAdapter implements ManagedDocumentRepository {

    private static final TypeReference<Map<String, String>> MAP_TYPE = new TypeReference<>() {
    };

    private final JpaManagedDocumentRepository documents;
    private final JpaDocumentVersionRepository versions;
    private final ObjectMapper objectMapper;

    @Override
    @Transactional
    public ManagedDocumentDto createWithFirstVersion(NewDocument document, NewDocumentVersion version) {
        return create(document, version, null);
    }

    @Override
    @Transactional
    public ManagedDocumentDto createMigrated(NewDocument document, NewDocumentVersion version, Long sourceFileId) {
        return create(document, version, sourceFileId);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isMigrated(Long sourceFileId) {
        return documents.existsBySourceFileId(sourceFileId);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isVersionFile(Long fileId) {
        return versions.existsByFileId(fileId);
    }

    private ManagedDocumentDto create(NewDocument document, NewDocumentVersion version, Long sourceFileId) {
        ManagedDocumentEntity entity = new ManagedDocumentEntity();
        entity.setSourceFileId(sourceFileId);
        entity.setPublicId(UUID.randomUUID().toString());
        entity.setBucketAwsId(document.bucketAwsId());
        entity.setDocumentTypeId(document.documentTypeId());
        entity.setBusinessEntity(document.businessEntity());
        entity.setBusinessId(document.businessId());
        entity.setStatus(version.status() == VersionStatus.PENDING_SCAN
                ? DocumentStatus.PENDING_SCAN.name() : DocumentStatus.AVAILABLE.name());
        entity.setCurrentVersion(1);
        entity.setMetadataJson(toJson(document.metadata()));
        entity.setExpiresAt(document.expiresAt());
        ManagedDocumentEntity saved = documents.save(entity);
        DocumentVersionEntity first = versions.save(newVersion(saved.getId(), 1, version));
        return toDto(saved, first);
    }

    @Override
    @Transactional
    public ManagedDocumentDto addVersion(String documentId, NewDocumentVersion version) {
        ManagedDocumentEntity entity = documents.findByPublicIdForUpdate(documentId)
                .orElseThrow(() -> notFound(documentId));
        int next = entity.getCurrentVersion() + 1;
        DocumentVersionEntity saved = versions.save(newVersion(entity.getId(), next, version));
        entity.setCurrentVersion(next);
        if (version.status() == VersionStatus.AVAILABLE
                && (DocumentStatus.PENDING_SCAN.name().equals(entity.getStatus())
                || DocumentStatus.REJECTED.name().equals(entity.getStatus()))) {
            entity.setStatus(DocumentStatus.AVAILABLE.name());
        }
        ManagedDocumentEntity updated = documents.save(entity);
        return toDto(updated, saved);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ManagedDocumentDto> findById(String documentId) {
        return documents.findByPublicId(documentId).map(this::toDtoWithCurrentVersion);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<ManagedDocumentDto> search(DocumentSearchCriteria criteria, Pageable pageable) {
        DocumentStatus status = criteria.status() != null ? criteria.status() : DocumentStatus.AVAILABLE;
        return documents.search(criteria.bucketAwsId(), status.name(), criteria.businessEntity(),
                        criteria.businessId(), criteria.documentTypeId(), pageable)
                .map(this::toDtoWithCurrentVersion);
    }

    @Override
    @Transactional(readOnly = true)
    public List<DocumentVersionDto> findVersions(String documentId) {
        ManagedDocumentEntity entity = documents.findByPublicId(documentId).orElseThrow(() -> notFound(documentId));
        return versions.findByDocumentIdOrderByVersionNoDesc(entity.getId()).stream()
                .map(ManagedDocumentRepositoryAdapter::toVersionDto)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<DocumentVersionDto> findVersion(String documentId, Integer versionNo) {
        return documents.findByPublicId(documentId)
                .flatMap(entity -> versions.findByDocumentIdAndVersionNo(entity.getId(),
                        versionNo != null ? versionNo : entity.getCurrentVersion()))
                .map(ManagedDocumentRepositoryAdapter::toVersionDto);
    }

    @Override
    @Transactional
    public ManagedDocumentDto markDeleted(String documentId) {
        ManagedDocumentEntity entity = documents.findByPublicIdForUpdate(documentId)
                .orElseThrow(() -> notFound(documentId));
        if (!DocumentStatus.DELETED.name().equals(entity.getStatus())
                && !DocumentStatus.PURGED.name().equals(entity.getStatus())) {
            entity.setStatus(DocumentStatus.DELETED.name());
            entity.setDeletedAt(Instant.now());
            entity = documents.save(entity);
        }
        return toDtoWithCurrentVersion(entity);
    }

    private static DocumentVersionEntity newVersion(Long documentId, int versionNo, NewDocumentVersion version) {
        DocumentVersionEntity entity = new DocumentVersionEntity();
        entity.setDocumentId(documentId);
        entity.setVersionNo(versionNo);
        entity.setFileId(version.fileId());
        entity.setOriginalName(version.originalName());
        entity.setMimeType(version.mimeType());
        entity.setSizeBytes(version.sizeBytes());
        entity.setSha256(version.sha256());
        entity.setStatus((version.status() != null ? version.status() : VersionStatus.AVAILABLE).name());
        entity.setPublicUrl(version.publicUrl());
        return entity;
    }

    private ManagedDocumentDto toDtoWithCurrentVersion(ManagedDocumentEntity entity) {
        DocumentVersionEntity current = versions
                .findByDocumentIdAndVersionNo(entity.getId(), entity.getCurrentVersion())
                .orElse(null);
        return toDto(entity, current);
    }

    private ManagedDocumentDto toDto(ManagedDocumentEntity entity, DocumentVersionEntity current) {
        return ManagedDocumentDto.builder()
                .id(entity.getPublicId())
                .bucketAwsId(entity.getBucketAwsId())
                .documentTypeId(entity.getDocumentTypeId())
                .businessEntity(entity.getBusinessEntity())
                .businessId(entity.getBusinessId())
                .status(DocumentStatus.valueOf(entity.getStatus()))
                .currentVersion(entity.getCurrentVersion())
                .version(current != null ? toVersionDto(current) : null)
                .metadata(toMap(entity.getMetadataJson()))
                .expiresAt(entity.getExpiresAt())
                .legalHold(Boolean.TRUE.equals(entity.getLegalHold()))
                .createdBy(entity.getUsrCrea())
                .createdAt(entity.getCreatedAt())
                .updatedAt(entity.getUpdatedAt())
                .build();
    }

    private static DocumentVersionDto toVersionDto(DocumentVersionEntity entity) {
        return DocumentVersionDto.builder()
                .versionNo(entity.getVersionNo())
                .originalName(entity.getOriginalName())
                .mimeType(entity.getMimeType())
                .sizeBytes(entity.getSizeBytes())
                .sha256(entity.getSha256())
                .status(versionStatus(entity))
                // La URL pública solo se entrega cuando la versión pasó el antivirus: la clave lleva un
                // UUID aleatorio, así que nadie puede abrir la imagen antes de recibir la URL.
                .publicUrl(versionStatus(entity) == VersionStatus.AVAILABLE ? entity.getPublicUrl() : null)
                .createdBy(entity.getUsrCrea())
                .createdAt(entity.getCreatedAt())
                .fileId(entity.getFileId())
                .build();
    }

    @Override
    @Transactional
    public ManagedDocumentDto setLegalHold(String documentId, boolean legalHold) {
        ManagedDocumentEntity entity = documents.findByPublicIdForUpdate(documentId)
                .orElseThrow(() -> notFound(documentId));
        entity.setLegalHold(legalHold);
        return toDtoWithCurrentVersion(documents.save(entity));
    }

    @Override
    @Transactional(readOnly = true)
    public List<PendingScan> findPendingScans(int limit) {
        return versions.findByStatusOrderByCreatedAtAsc(VersionStatus.PENDING_SCAN.name(), PageRequest.of(0, limit))
                .stream()
                .map(v -> documents.findById(v.getDocumentId())
                        .map(d -> new PendingScan(v.getId(), d.getPublicId(), v.getVersionNo(), v.getFileId(), v.getCreatedAt()))
                        .orElse(null))
                .filter(java.util.Objects::nonNull)
                .toList();
    }

    @Override
    @Transactional
    public void resolveScan(Long versionId, boolean clean) {
        DocumentVersionEntity version = versions.findById(versionId).orElse(null);
        if (version == null || !VersionStatus.PENDING_SCAN.name().equals(version.getStatus())) {
            return;
        }
        String publicId = documents.findById(version.getDocumentId()).map(ManagedDocumentEntity::getPublicId).orElse(null);
        if (publicId == null) {
            return;
        }
        ManagedDocumentEntity document = documents.findByPublicIdForUpdate(publicId).orElseThrow(() -> notFound(publicId));
        version.setStatus((clean ? VersionStatus.AVAILABLE : VersionStatus.REJECTED).name());
        versions.save(version);

        boolean active = DocumentStatus.AVAILABLE.name().equals(document.getStatus())
                || DocumentStatus.PENDING_SCAN.name().equals(document.getStatus())
                || DocumentStatus.REJECTED.name().equals(document.getStatus());
        if (!active) {
            return; // borrado o purgado: no se cambia su estado
        }
        List<DocumentVersionEntity> available = versions.findByDocumentIdOrderByVersionNoDesc(document.getId()).stream()
                .filter(v -> VersionStatus.AVAILABLE.name().equals(v.getStatus()) || v.getStatus() == null)
                .toList();
        if (clean) {
            document.setStatus(DocumentStatus.AVAILABLE.name());
        } else if (available.isEmpty()) {
            boolean stillScanning = versions.findByDocumentIdOrderByVersionNoDesc(document.getId()).stream()
                    .anyMatch(v -> VersionStatus.PENDING_SCAN.name().equals(v.getStatus()));
            document.setStatus((stillScanning ? DocumentStatus.PENDING_SCAN : DocumentStatus.REJECTED).name());
        } else if (version.getVersionNo().equals(document.getCurrentVersion())) {
            // La versión vigente fue rechazada: se vuelve a la última disponible.
            document.setCurrentVersion(available.stream()
                    .map(DocumentVersionEntity::getVersionNo)
                    .max(Comparator.naturalOrder())
                    .orElse(document.getCurrentVersion()));
        }
        documents.save(document);
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> findPurgeCandidates(Instant deletedBefore, int limit) {
        return documents.findPurgeCandidates(DocumentStatus.DELETED.name(), deletedBefore, PageRequest.of(0, limit));
    }

    @Override
    @Transactional
    public List<Long> markPurged(String documentId) {
        ManagedDocumentEntity entity = documents.findByPublicIdForUpdate(documentId).orElse(null);
        if (entity == null || !DocumentStatus.DELETED.name().equals(entity.getStatus())
                || Boolean.TRUE.equals(entity.getLegalHold())) {
            return List.of();
        }
        entity.setStatus(DocumentStatus.PURGED.name());
        entity.setPurgedAt(Instant.now());
        documents.save(entity);
        return versions.findByDocumentIdOrderByVersionNoDesc(entity.getId()).stream()
                .filter(v -> !VersionStatus.REJECTED.name().equals(v.getStatus()))
                .map(DocumentVersionEntity::getFileId)
                .toList();
    }

    private static VersionStatus versionStatus(DocumentVersionEntity entity) {
        return entity.getStatus() == null ? VersionStatus.AVAILABLE : VersionStatus.valueOf(entity.getStatus());
    }

    private String toJson(Map<String, String> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(metadata);
        } catch (IOException e) {
            throw new IllegalArgumentException("metadata no se puede serializar", e);
        }
    }

    private Map<String, String> toMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (IOException e) {
            throw new IllegalStateException("metadata_json inválido en managed_documents", e);
        }
    }

    private static NotFoundException notFound(String documentId) {
        return new NotFoundException("Documento " + documentId + " no existe");
    }
}
