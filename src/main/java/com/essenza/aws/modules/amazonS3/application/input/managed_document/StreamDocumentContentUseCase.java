package com.essenza.aws.modules.amazonS3.application.input.managed_document;

import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ManagedDocumentDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.DocumentContent;

public interface StreamDocumentContentUseCase {

    DocumentContent content(String documentId, Integer versionNo);
}
