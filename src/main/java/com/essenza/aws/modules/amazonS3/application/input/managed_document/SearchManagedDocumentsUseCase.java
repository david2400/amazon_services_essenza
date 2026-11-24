package com.essenza.aws.modules.amazonS3.application.input.managed_document;

import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ManagedDocumentDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.DocumentSearchCriteria;

public interface SearchManagedDocumentsUseCase {

    org.springframework.data.domain.Page<ManagedDocumentDto> search(DocumentSearchCriteria criteria, org.springframework.data.domain.Pageable pageable);
}
