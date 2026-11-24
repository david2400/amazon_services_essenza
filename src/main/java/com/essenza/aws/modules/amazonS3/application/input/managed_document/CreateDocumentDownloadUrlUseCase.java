package com.essenza.aws.modules.amazonS3.application.input.managed_document;

import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ManagedDocumentDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.DocumentDownloadUrlDto;

public interface CreateDocumentDownloadUrlUseCase {

    DocumentDownloadUrlDto createDownloadUrl(String documentId, Integer versionNo, java.time.Duration ttl);
}
