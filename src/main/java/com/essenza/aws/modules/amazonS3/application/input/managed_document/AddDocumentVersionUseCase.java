package com.essenza.aws.modules.amazonS3.application.input.managed_document;

import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ManagedDocumentDto;
import org.springframework.web.multipart.MultipartFile;

public interface AddDocumentVersionUseCase {

    ManagedDocumentDto addVersion(String documentId, MultipartFile file);
}
