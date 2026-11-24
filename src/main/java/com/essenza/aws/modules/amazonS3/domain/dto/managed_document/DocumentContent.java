package com.essenza.aws.modules.amazonS3.domain.dto.managed_document;

import com.essenza.aws.modules.amazonS3.domain.model.S3ObjectStream;

/** Contenido de una versión para descarga en streaming, con su nombre original. */
public record DocumentContent(S3ObjectStream stream, String fileName, Integer versionNo) {
}
