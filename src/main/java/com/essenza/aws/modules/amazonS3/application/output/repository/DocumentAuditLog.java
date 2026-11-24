package com.essenza.aws.modules.amazonS3.application.output.repository;

/**
 * Bitácora append-only de operaciones sobre documentos (quién, qué, cuándo). El adaptador
 * completa usuario y aplicativo desde el token de la petición.
 */
public interface DocumentAuditLog {

    void record(String documentId, Integer versionNo, String action);
}
