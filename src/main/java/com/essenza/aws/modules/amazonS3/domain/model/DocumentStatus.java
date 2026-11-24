package com.essenza.aws.modules.amazonS3.domain.model;

/**
 * Estado de un documento gestionado.
 * <ul>
 *   <li>{@code PENDING_SCAN}: su única versión está en análisis antivirus; aún no se descarga.</li>
 *   <li>{@code AVAILABLE}: tiene al menos una versión disponible.</li>
 *   <li>{@code REJECTED}: ninguna versión pasó la validación o el antivirus.</li>
 *   <li>{@code DELETED}: borrado lógico; el contenido se conserva hasta la purga.</li>
 *   <li>{@code PURGED}: contenido borrado físicamente; queda solo el registro (auditoría).</li>
 * </ul>
 */
public enum DocumentStatus {
    PENDING_SCAN,
    AVAILABLE,
    REJECTED,
    DELETED,
    PURGED
}
