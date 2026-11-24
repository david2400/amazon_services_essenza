package com.essenza.aws.modules.amazonS3.application.input.managed_document;

import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ManagedDocumentDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.CreateManagedDocumentDto;
import org.springframework.web.multipart.MultipartFile;

public interface CreateManagedDocumentUseCase {

    ManagedDocumentDto create(CreateManagedDocumentDto input, MultipartFile file);
}
