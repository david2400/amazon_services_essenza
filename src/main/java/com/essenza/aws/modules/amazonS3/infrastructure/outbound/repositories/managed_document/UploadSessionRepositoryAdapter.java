package com.essenza.aws.modules.amazonS3.infrastructure.outbound.repositories.managed_document;

import com.essenza.aws.modules.amazonS3.application.output.repository.UploadSessionRepository;
import com.essenza.aws.modules.amazonS3.domain.model.UploadSession;
import com.essenza.aws.modules.amazonS3.infrastructure.outbound.persistence.mysql.amazon.managed_document.UploadSessionEntity;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class UploadSessionRepositoryAdapter implements UploadSessionRepository {

    private static final TypeReference<Map<String, String>> MAP_TYPE = new TypeReference<>() {
    };

    private final JpaUploadSessionRepository sessions;
    private final ObjectMapper objectMapper;

    @Override
    @Transactional
    public UploadSession create(UploadSession session) {
        UploadSessionEntity entity = new UploadSessionEntity();
        entity.setPublicId(UUID.randomUUID().toString());
        entity.setBucketAwsId(session.bucketAwsId());
        entity.setDocumentPublicId(session.documentId());
        entity.setDocumentTypeId(session.documentTypeId());
        entity.setBusinessEntity(session.businessEntity());
        entity.setBusinessId(session.businessId());
        entity.setMetadataJson(toJson(session.metadata()));
        entity.setObjectKey(session.objectKey());
        entity.setOriginalName(session.originalName());
        entity.setDeclaredContentType(session.declaredContentType());
        entity.setSizeBytes(session.sizeBytes());
        entity.setSha256(session.sha256());
        entity.setStatus(UploadSession.PENDING);
        entity.setExpiresAt(session.expiresAt());
        entity.setMultipartUploadId(session.multipartUploadId());
        entity.setPartSizeBytes(session.partSizeBytes());
        return toModel(sessions.save(entity));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UploadSession> findById(String uploadId) {
        return sessions.findByPublicId(uploadId).map(this::toModel);
    }

    @Override
    @Transactional
    public boolean transition(String uploadId, String from, String to, String resultDocumentId) {
        Optional<UploadSessionEntity> locked = sessions.findByPublicIdForUpdate(uploadId);
        if (locked.isEmpty() || !from.equals(locked.get().getStatus())) {
            return false;
        }
        UploadSessionEntity entity = locked.get();
        entity.setStatus(to);
        if (resultDocumentId != null) {
            entity.setResultDocumentPublicId(resultDocumentId);
        }
        sessions.save(entity);
        return true;
    }

    @Override
    @Transactional(readOnly = true)
    public List<UploadSession> findExpired(Instant before, int limit) {
        return sessions.findByStatusAndExpiresAtBeforeOrderByIdAsc(UploadSession.PENDING, before, PageRequest.of(0, limit))
                .stream().map(this::toModel).toList();
    }

    private UploadSession toModel(UploadSessionEntity e) {
        return new UploadSession(e.getPublicId(), e.getBucketAwsId(), e.getDocumentPublicId(), e.getDocumentTypeId(),
                e.getBusinessEntity(), e.getBusinessId(), toMap(e.getMetadataJson()), e.getObjectKey(),
                e.getOriginalName(), e.getDeclaredContentType(), e.getSizeBytes(), e.getSha256(), e.getStatus(),
                e.getExpiresAt(), e.getResultDocumentPublicId(), e.getMultipartUploadId(), e.getPartSizeBytes());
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
            throw new IllegalStateException("metadata_json inválido en upload_sessions", e);
        }
    }
}
