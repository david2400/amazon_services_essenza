package com.essenza.aws.modules.amazonS3.application.output.repository;

import com.essenza.aws.modules.amazonS3.domain.model.UploadSession;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface UploadSessionRepository {

    /** Guarda una sesión nueva en estado PENDING y devuelve su uploadId. */
    UploadSession create(UploadSession session);

    Optional<UploadSession> findById(String uploadId);

    /**
     * Cambia el estado de {@code from} a {@code to} bajo bloqueo. Devuelve {@code false} si la sesión
     * no estaba en {@code from} (otra petición la tomó): así un "complete" repetido no registra dos veces.
     */
    boolean transition(String uploadId, String from, String to, String resultDocumentId);

    /** Sesiones PENDING vencidas antes de {@code before}, para limpiar sus objetos de S3. */
    List<UploadSession> findExpired(Instant before, int limit);
}
