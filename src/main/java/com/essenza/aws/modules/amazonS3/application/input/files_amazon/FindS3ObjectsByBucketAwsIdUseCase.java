package com.essenza.aws.modules.amazonS3.application.input.files_amazon;

import com.essenza.aws.modules.amazonS3.domain.dto.s3object.S3ObjectDto;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface FindS3ObjectsByBucketAwsIdUseCase {
    /** Inventario físico paginado de objetos alojados en un bucket registrado. */
    Page<S3ObjectDto> findObjectsByBucketAwsId(Long bucketAwsId, Pageable pageable);
}
