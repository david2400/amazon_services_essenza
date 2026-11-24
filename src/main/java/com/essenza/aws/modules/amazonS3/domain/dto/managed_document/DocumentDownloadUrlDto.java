package com.essenza.aws.modules.amazonS3.domain.dto.managed_document;

import java.time.Instant;

/** URL temporal de descarga de una versión. */
public record DocumentDownloadUrlDto(String url, String fileName, Integer versionNo, Instant expiresAt) {
}
