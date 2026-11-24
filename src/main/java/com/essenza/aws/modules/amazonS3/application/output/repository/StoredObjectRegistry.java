package com.essenza.aws.modules.amazonS3.application.output.repository;

import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.CreateFilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.FilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.UpdateFilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.s3object.S3ObjectDto;
import com.essenza.aws.modules.amazonS3.domain.exception.DuplicateContentException;

import java.util.Optional;

/**
 * Operaciones que deben ser atómicas entre {@code s3_objects} (objeto físico) y
 * {@code amazon_s3_files} (referencia lógica). Cada método es UNA transacción de base de
 * datos; ninguno llama a S3 (las llamadas a AWS siempre quedan fuera de la transacción).
 *
 * <p>Las operaciones sobre un objeto existente lo bloquean ({@code SELECT ... FOR UPDATE})
 * para que una referencia nueva y la liberación del objeto no se crucen: o la referencia
 * llega primero y el objeto no se libera, o la liberación llega primero y la referencia
 * no se crea (el método devuelve vacío y el llamador sube el contenido de nuevo).
 */
public interface StoredObjectRegistry {

    /**
     * Registra un objeto físico recién subido y su primera referencia.
     *
     * @throws DuplicateContentException si ya existe un objeto con el mismo (bucket, hash).
     */
    FilesAmazonS3Dto registerNewObject(S3ObjectDto object, CreateFilesAmazonS3Dto reference);

    /** Crea una referencia a un objeto existente. Vacío si el objeto ya fue liberado. */
    Optional<FilesAmazonS3Dto> addReference(Long s3ObjectId, CreateFilesAmazonS3Dto reference);

    /** Repunta una referencia existente a otro objeto existente. Vacío si ese objeto ya fue liberado. */
    Optional<FilesAmazonS3Dto> repointReference(Long fileId, Long s3ObjectId, UpdateFilesAmazonS3Dto changes);

    /**
     * Registra un objeto físico recién subido y repunta a él una referencia existente.
     *
     * @throws DuplicateContentException si ya existe un objeto con el mismo (bucket, hash).
     */
    FilesAmazonS3Dto registerNewObjectForReference(Long fileId, S3ObjectDto object, UpdateFilesAmazonS3Dto changes);

    /**
     * Si el objeto ya no tiene referencias activas, lo marca como liberado y lo devuelve para
     * que el llamador lo borre de S3 (después de que esta transacción haya confirmado).
     * Vacío si aún tiene referencias o ya no existe.
     */
    Optional<S3ObjectDto> releaseIfUnreferenced(Long s3ObjectId);
}
