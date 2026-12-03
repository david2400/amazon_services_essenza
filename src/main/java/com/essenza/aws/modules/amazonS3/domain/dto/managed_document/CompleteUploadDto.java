package com.essenza.aws.modules.amazonS3.domain.dto.managed_document;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

/** Cuerpo de {@code complete}: solo para cargas por partes (en un PUT simple se omite). */
public record CompleteUploadDto(@Valid @Size(max = 10_000) List<Part> parts) {

    public record Part(@Min(1) @Max(10_000) int partNumber, @NotBlank @Size(max = 200) String eTag) {
    }
}
