package com.essenza.aws.modules.amazonS3.application.input.files_amazon;

import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.FilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.UpdateFileMetadataDto;

public interface UpdateFilesAmazonS3UseCase {

    /** Actualiza solo metadatos de negocio; los datos físicos del archivo no son editables. */
    FilesAmazonS3Dto update(Long id, UpdateFileMetadataDto input);
}
