package com.essenza.aws.modules.amazonS3.application.input.managed_document;

import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ManagedDocumentDto;

public interface SetLegalHoldUseCase {

    /** Con retención legal activa el documento no se purga, aunque esté borrado. */
    ManagedDocumentDto setLegalHold(String documentId, boolean legalHold);
}
