package com.essenza.aws.modules.amazonS3.application.input.files_amazon;

import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.FilesAmazonS3Dto;

import java.util.List;

public interface FindFileReferencesUseCase {
    /**
     * Todas las referencias lógicas que apuntan al mismo objeto físico que el
     * archivo dado: dónde se está usando el documento (y en qué proyectos).
     */
    List<FilesAmazonS3Dto> findReferences(Long fileId);
}
