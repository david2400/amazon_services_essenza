package com.essenza.aws.modules.amazonS3.application.input.managed_document;

import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ManagedDocumentDto;

public interface CompleteDirectUploadUseCase {

    ManagedDocumentDto complete(String uploadId);
}
