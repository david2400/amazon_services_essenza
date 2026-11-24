package com.essenza.aws.modules.amazonS3.application.input.managed_document;

import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ManagedDocumentDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.UploadTicketDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.InitiateUploadDto;

public interface InitiateDirectUploadUseCase {

    UploadTicketDto initiate(InitiateUploadDto input);

    /** Carga directa de una versión nueva de un documento existente. */
    UploadTicketDto initiateVersion(String documentId, InitiateUploadDto input);
}
