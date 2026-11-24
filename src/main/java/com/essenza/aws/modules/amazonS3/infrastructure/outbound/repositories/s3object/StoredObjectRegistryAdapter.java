package com.essenza.aws.modules.amazonS3.infrastructure.outbound.repositories.s3object;

import com.essenza.aws.modules.amazonS3.application.output.repository.StoredObjectRegistry;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.CreateFilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.FilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.UpdateFilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.s3object.S3ObjectDto;
import com.essenza.aws.modules.amazonS3.domain.exception.DuplicateContentException;
import com.essenza.aws.modules.amazonS3.infrastructure.outbound.mappers.FilesAmazonS3Mapper;
import com.essenza.aws.modules.amazonS3.infrastructure.outbound.mappers.S3ObjectMapper;
import com.essenza.aws.modules.amazonS3.infrastructure.outbound.persistence.mysql.amazon.FilesAmazonS3Entity;
import com.essenza.aws.modules.amazonS3.infrastructure.outbound.persistence.mysql.amazon.S3ObjectEntity;
import com.essenza.aws.modules.amazonS3.infrastructure.outbound.repositories.files_amazon.JpaFilesAmazonS3Repository;
import com.essenza.aws.shared.exceptions.NotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class StoredObjectRegistryAdapter implements StoredObjectRegistry {

    private final JpaS3ObjectRepository objects;
    private final JpaFilesAmazonS3Repository files;
    private final S3ObjectMapper objectMapper;
    private final FilesAmazonS3Mapper fileMapper;

    @Override
    @Transactional
    public FilesAmazonS3Dto registerNewObject(S3ObjectDto object, CreateFilesAmazonS3Dto reference) {
        S3ObjectEntity saved = insertObject(object);
        reference.setS3ObjectId(saved.getId());
        return fileMapper.toDto(files.save(fileMapper.toEntity(reference)));
    }

    @Override
    @Transactional
    public Optional<FilesAmazonS3Dto> addReference(Long s3ObjectId, CreateFilesAmazonS3Dto reference) {
        return objects.findByIdForUpdate(s3ObjectId).map(object -> {
            reference.setS3ObjectId(object.getId());
            return fileMapper.toDto(files.save(fileMapper.toEntity(reference)));
        });
    }

    @Override
    @Transactional
    public Optional<FilesAmazonS3Dto> repointReference(Long fileId, Long s3ObjectId, UpdateFilesAmazonS3Dto changes) {
        if (objects.findByIdForUpdate(s3ObjectId).isEmpty()) {
            return Optional.empty();
        }
        changes.setS3ObjectId(s3ObjectId);
        return Optional.of(updateFile(fileId, changes));
    }

    @Override
    @Transactional
    public FilesAmazonS3Dto registerNewObjectForReference(Long fileId, S3ObjectDto object, UpdateFilesAmazonS3Dto changes) {
        S3ObjectEntity saved = insertObject(object);
        changes.setS3ObjectId(saved.getId());
        return updateFile(fileId, changes);
    }

    @Override
    @Transactional
    public Optional<S3ObjectDto> releaseIfUnreferenced(Long s3ObjectId) {
        Optional<S3ObjectEntity> locked = objects.findByIdForUpdate(s3ObjectId);
        if (locked.isEmpty() || files.countByS3ObjectId(s3ObjectId) > 0) {
            return Optional.empty();
        }
        S3ObjectEntity object = locked.get();
        S3ObjectDto released = objectMapper.toDto(object);
        // Libera el par único (bucket_aws_id, active_hash): el mismo contenido se podrá volver a subir.
        // content_hash se conserva para el historial (la fila queda con soft delete).
        object.setActiveHash(null);
        objects.saveAndFlush(object);
        objects.delete(object);
        return Optional.of(released);
    }

    private S3ObjectEntity insertObject(S3ObjectDto object) {
        try {
            // flush inmediato: la violación del índice único debe aparecer aquí, no al confirmar.
            S3ObjectEntity entity = objectMapper.toEntity(object);
            entity.setActiveHash(object.getContentHash());
            return objects.saveAndFlush(entity);
        } catch (DataIntegrityViolationException e) {
            throw new DuplicateContentException(object.getBucketAwsId(), object.getContentHash(), e);
        }
    }

    private FilesAmazonS3Dto updateFile(Long fileId, UpdateFilesAmazonS3Dto changes) {
        FilesAmazonS3Entity entity = files.findById(fileId)
                .orElseThrow(() -> new NotFoundException("Archivo no encontrado con id " + fileId));
        fileMapper.updateEntityFromDto(changes, entity);
        return fileMapper.toDto(files.save(entity));
    }
}
