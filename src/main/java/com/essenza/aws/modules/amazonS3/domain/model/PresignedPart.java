package com.essenza.aws.modules.amazonS3.domain.model;

/** URL prefirmada para subir una parte con PUT (sin cabeceras adicionales firmadas). */
public record PresignedPart(int partNumber, String url) {
}
