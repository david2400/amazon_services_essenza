package com.essenza.aws.modules.amazonS3.domain.model;

/** Estado de una versión: solo las {@code AVAILABLE} se pueden descargar. */
public enum VersionStatus {
    PENDING_SCAN,
    AVAILABLE,
    REJECTED
}
