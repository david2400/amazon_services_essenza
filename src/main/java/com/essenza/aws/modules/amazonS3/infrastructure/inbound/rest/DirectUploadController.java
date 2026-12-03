package com.essenza.aws.modules.amazonS3.infrastructure.inbound.rest;

import com.essenza.aws.modules.amazonS3.application.input.managed_document.CompleteDirectUploadUseCase;
import com.essenza.aws.modules.amazonS3.application.input.managed_document.InitiateDirectUploadUseCase;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.CompleteUploadDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.InitiateUploadDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ManagedDocumentDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.UploadTicketDto;
import com.essenza.aws.modules.amazonS3.domain.model.UploadedPart;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Carga directa a S3: el archivo viaja del cliente a S3 sin pasar por el servicio.
 * <ol>
 *   <li>{@code POST /v2/documents/uploads} (o {@code /v2/documents/{id}/uploads} para una versión nueva)</li>
 *   <li>{@code PUT} a la URL devuelta, con exactamente las cabeceras devueltas</li>
 *   <li>{@code POST /v2/documents/uploads/{uploadId}/complete}</li>
 * </ol>
 */
@RestController
@RequestMapping("/v2/documents")
@Tag(name = "Documentos v2 - Carga directa")
@Validated
@RequiredArgsConstructor
public class DirectUploadController {

    private static final String ID_PATTERN = "^[0-9a-fA-F-]{36}$";

    private final InitiateDirectUploadUseCase initiateUpload;
    private final CompleteDirectUploadUseCase completeUpload;

    @PostMapping("/uploads")
    @Operation(summary = "Iniciar carga directa de un documento nuevo",
            description = "Devuelve una URL PUT prefirmada. El SHA-256 y el tamaño declarados se verifican al completar.")
    public ResponseEntity<UploadTicketDto> initiate(@Valid @RequestBody InitiateUploadDto input) {
        return ResponseEntity.status(HttpStatus.CREATED).body(initiateUpload.initiate(input));
    }

    @PostMapping("/{id}/uploads")
    @Operation(summary = "Iniciar carga directa de una versión nueva")
    public ResponseEntity<UploadTicketDto> initiateVersion(@PathVariable("id") @Pattern(regexp = ID_PATTERN) String id,
                                                           @Valid @RequestBody InitiateUploadDto input) {
        return ResponseEntity.status(HttpStatus.CREATED).body(initiateUpload.initiateVersion(id, input));
    }

    @PostMapping("/uploads/{uploadId}/complete")
    @Operation(summary = "Completar carga directa",
            description = "Verifica tamaño, SHA-256 y tipo real en S3 y registra el documento. 409 si el archivo "
                    + "aún no está en S3 (reintentar). Idempotente: repetirlo devuelve el mismo documento. "
                    + "Cargas por partes: cuerpo {\"parts\":[{\"partNumber\":1,\"eTag\":\"...\"}, ...]} con el ETag "
                    + "de cada PUT; el servicio lee el archivo para verificar su SHA-256 (≈ 30–60 s por cada 5 GB).")
    public ManagedDocumentDto complete(@PathVariable("uploadId") @Pattern(regexp = ID_PATTERN) String uploadId,
                                       @Valid @RequestBody(required = false) CompleteUploadDto body) {
        List<UploadedPart> parts = body == null || body.parts() == null ? null
                : body.parts().stream().map(part -> new UploadedPart(part.partNumber(), part.eTag())).toList();
        return completeUpload.complete(uploadId, parts);
    }
}
