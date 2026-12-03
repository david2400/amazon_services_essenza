package com.essenza.aws.modules.amazonS3.application.input.managed_document;

import com.essenza.aws.modules.amazonS3.domain.model.UploadedPart;
import java.util.List;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ManagedDocumentDto;

public interface CompleteDirectUploadUseCase {

    /** Carga con un solo PUT. */
    default ManagedDocumentDto complete(String uploadId) {
        return complete(uploadId, null);
    }

    /**
     * @param parts solo para cargas por partes: número y ETag de cada parte subida. Se ignora si la carga
     *              ya se había unido en S3 (un "complete" repetido).
     */
    ManagedDocumentDto complete(String uploadId, List<UploadedPart> parts);
}
