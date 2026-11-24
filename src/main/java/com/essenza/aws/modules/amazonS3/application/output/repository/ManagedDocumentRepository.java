package com.essenza.aws.modules.amazonS3.application.output.repository;

import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.DocumentSearchCriteria;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.DocumentVersionDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ManagedDocumentDto;
import com.essenza.aws.modules.amazonS3.domain.model.NewDocument;
import com.essenza.aws.modules.amazonS3.domain.model.NewDocumentVersion;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Optional;

/** Persistencia de documentos gestionados y sus versiones. Cada método es una transacción. */
public interface ManagedDocumentRepository {

    /** Crea el documento con su versión 1. */
    ManagedDocumentDto createWithFirstVersion(NewDocument document, NewDocumentVersion version);

    /** Igual que {@link #createWithFirstVersion}, recordando el archivo v1 de origen (migración). */
    ManagedDocumentDto createMigrated(NewDocument document, NewDocumentVersion version, Long sourceFileId);

    /** ¿Ya se migró este archivo v1? */
    boolean isMigrated(Long sourceFileId);

    /** ¿Esta referencia de amazon_s3_files ya es el contenido de una versión v2? */
    boolean isVersionFile(Long fileId);

    /**
     * Agrega la siguiente versión bloqueando el documento ({@code SELECT ... FOR UPDATE}), para que
     * dos versiones simultáneas no reciban el mismo número.
     */
    ManagedDocumentDto addVersion(String documentId, NewDocumentVersion version);

    Optional<ManagedDocumentDto> findById(String documentId);

    Page<ManagedDocumentDto> search(DocumentSearchCriteria criteria, Pageable pageable);

    /** Versiones del documento, de la más reciente a la más antigua. */
    List<DocumentVersionDto> findVersions(String documentId);

    Optional<DocumentVersionDto> findVersion(String documentId, Integer versionNo);

    /** Borrado lógico: estado DELETED y fecha de borrado. */
    ManagedDocumentDto markDeleted(String documentId);

    /** Activa o quita la retención legal (impide la purga). */
    ManagedDocumentDto setLegalHold(String documentId, boolean legalHold);

    /** Versiones en análisis antivirus, las más antiguas primero. */
    List<PendingScan> findPendingScans(int limit);

    /**
     * Aplica el resultado del antivirus bajo bloqueo del documento. Si se rechaza la versión vigente,
     * el documento vuelve a la última versión disponible o queda REJECTED si no hay ninguna.
     */
    void resolveScan(Long versionId, boolean clean);

    /** Documentos DELETED antes de {@code deletedBefore}, sin retención legal. */
    List<String> findPurgeCandidates(java.time.Instant deletedBefore, int limit);

    /**
     * Marca el documento PURGED (si sigue DELETED y sin retención legal) y devuelve las referencias de
     * archivo de sus versiones para liberarlas. Lista vacía si ya no aplica.
     */
    List<Long> markPurged(String documentId);

    /** Versión en análisis antivirus. */
    record PendingScan(Long versionId, String documentId, Integer versionNo, Long fileId, java.time.Instant createdAt) {
    }
}
