package com.essenza.aws.modules.amazonS3.application.input.managed_document;

import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ManagedDocumentDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.DocumentVersionDto;

public interface ListDocumentVersionsUseCase {

    java.util.List<DocumentVersionDto> versions(String documentId);
}
