package com.essenza.aws.modules.amazonS3.infrastructure.inbound.rest;

import com.essenza.aws.modules.amazonS3.application.input.managed_document.AddDocumentVersionUseCase;
import com.essenza.aws.modules.amazonS3.application.input.managed_document.CreateDocumentDownloadUrlUseCase;
import com.essenza.aws.modules.amazonS3.application.input.managed_document.CreateManagedDocumentUseCase;
import com.essenza.aws.modules.amazonS3.application.input.managed_document.DeleteManagedDocumentUseCase;
import com.essenza.aws.modules.amazonS3.application.input.managed_document.GetManagedDocumentUseCase;
import com.essenza.aws.modules.amazonS3.application.input.managed_document.ListDocumentVersionsUseCase;
import com.essenza.aws.modules.amazonS3.application.input.managed_document.MigrateV1FilesUseCase;
import com.essenza.aws.modules.amazonS3.application.input.managed_document.ReconcileStorageUseCase;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.OrphanCleanupRequestDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.OrphanCleanupResultDto;
import com.essenza.aws.modules.amazonS3.application.input.managed_document.SearchManagedDocumentsUseCase;
import com.essenza.aws.modules.amazonS3.application.input.managed_document.SetLegalHoldUseCase;
import com.essenza.aws.modules.amazonS3.application.input.managed_document.StreamDocumentContentUseCase;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.CreateManagedDocumentDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.DocumentContent;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.DocumentDownloadUrlDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.DocumentSearchCriteria;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.DocumentVersionDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ManagedDocumentDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.MigrationResultDto;
import com.essenza.aws.modules.amazonS3.domain.dto.managed_document.ReconciliationReportDto;
import com.essenza.aws.modules.amazonS3.domain.model.DocumentStatus;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * API v2 de documentos: el consumidor trabaja con un {@code id} de documento y nunca con bucket,
 * carpeta, clave ni URL permanente de S3. La v1 ({@code /files-amazon}) sigue disponible.
 */
@RestController
@RequestMapping("/v2/documents")
@Tag(name = "Documentos v2")
@Validated
@RequiredArgsConstructor
public class ManagedDocumentController {

    private static final String ID_PATTERN = "^[0-9a-fA-F-]{36}$";
    private static final String BUSINESS_PATTERN = "^[A-Za-z0-9_.:-]{1,100}$";
    private static final TypeReference<Map<String, String>> MAP_TYPE = new TypeReference<>() {
    };

    private final CreateManagedDocumentUseCase createDocument;
    private final AddDocumentVersionUseCase addVersion;
    private final GetManagedDocumentUseCase getDocument;
    private final ListDocumentVersionsUseCase listVersions;
    private final SearchManagedDocumentsUseCase searchDocuments;
    private final CreateDocumentDownloadUrlUseCase downloadUrl;
    private final StreamDocumentContentUseCase streamContent;
    private final DeleteManagedDocumentUseCase deleteDocument;
    private final SetLegalHoldUseCase legalHold;
    private final MigrateV1FilesUseCase migrateV1;
    private final ReconcileStorageUseCase reconcileStorage;
    private final ObjectMapper objectMapper;

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Crear documento (versión 1)",
            description = "El servicio decide dónde se guarda en S3. metadata es un objeto JSON de texto, p. ej. {\"origen\":\"portal\"}.")
    public ResponseEntity<ManagedDocumentDto> create(
            @RequestParam("file") @NotNull MultipartFile file,
            @RequestParam("bucketAwsId") @NotNull @Min(1) Long bucketAwsId,
            @RequestParam(value = "documentTypeId", required = false) @Min(1) Integer documentTypeId,
            @RequestParam(value = "businessEntity", required = false) @Pattern(regexp = BUSINESS_PATTERN) String businessEntity,
            @RequestParam(value = "businessId", required = false) @Pattern(regexp = BUSINESS_PATTERN) String businessId,
            @Parameter(description = "Objeto JSON de metadatos (máx. 50 pares)")
            @RequestParam(value = "metadata", required = false) String metadata) {
        CreateManagedDocumentDto input = CreateManagedDocumentDto.builder()
                .bucketAwsId(bucketAwsId)
                .documentTypeId(documentTypeId)
                .businessEntity(businessEntity)
                .businessId(businessId)
                .metadata(parseMetadata(metadata))
                .build();
        return ResponseEntity.status(HttpStatus.CREATED).body(createDocument.create(input, file));
    }

    @GetMapping
    @Operation(summary = "Buscar documentos de un proyecto",
            description = "bucketAwsId es obligatorio. Por defecto solo documentos AVAILABLE.")
    public Page<ManagedDocumentDto> search(
            @RequestParam("bucketAwsId") @NotNull @Min(1) Long bucketAwsId,
            @RequestParam(value = "businessEntity", required = false) @Pattern(regexp = BUSINESS_PATTERN) String businessEntity,
            @RequestParam(value = "businessId", required = false) @Pattern(regexp = BUSINESS_PATTERN) String businessId,
            @RequestParam(value = "documentTypeId", required = false) @Min(1) Integer documentTypeId,
            @RequestParam(value = "status", required = false) DocumentStatus status,
            @ParameterObject @PageableDefault(size = 20) Pageable pageable) {
        return searchDocuments.search(
                new DocumentSearchCriteria(bucketAwsId, businessEntity, businessId, documentTypeId, status), pageable);
    }

    @GetMapping("/{id}")
    @Operation(summary = "Metadatos del documento y su versión vigente")
    public ManagedDocumentDto get(@PathVariable("id") @Pattern(regexp = ID_PATTERN) String id) {
        return getDocument.get(id);
    }

    @GetMapping("/{id}/versions")
    @Operation(summary = "Historial de versiones (más reciente primero)")
    public List<DocumentVersionDto> versions(@PathVariable("id") @Pattern(regexp = ID_PATTERN) String id) {
        return listVersions.versions(id);
    }

    @PostMapping(value = "/{id}/versions", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Agregar una nueva versión", description = "Las versiones anteriores se conservan.")
    public ResponseEntity<ManagedDocumentDto> addVersion(@PathVariable("id") @Pattern(regexp = ID_PATTERN) String id,
                                                         @RequestParam("file") @NotNull MultipartFile file) {
        return ResponseEntity.status(HttpStatus.CREATED).body(addVersion.addVersion(id, file));
    }

    @PostMapping("/{id}/download-url")
    @Operation(summary = "URL temporal de descarga",
            description = "Sin versionNo devuelve la versión vigente. TTL entre 1 y 60 minutos (por defecto 5).")
    public DocumentDownloadUrlDto downloadUrl(@PathVariable("id") @Pattern(regexp = ID_PATTERN) String id,
                                              @RequestParam(value = "versionNo", required = false) @Min(1) Integer versionNo,
                                              @RequestParam(value = "minutes", defaultValue = "5") @Min(1) @Max(60) int minutes) {
        return downloadUrl.createDownloadUrl(id, versionNo, Duration.ofMinutes(minutes));
    }

    @GetMapping("/{id}/content")
    @Operation(summary = "Descargar el contenido a través del servicio",
            description = "Para clientes que no pueden usar la URL temporal. Preferir download-url.")
    public ResponseEntity<StreamingResponseBody> content(@PathVariable("id") @Pattern(regexp = ID_PATTERN) String id,
                                                         @RequestParam(value = "versionNo", required = false) @Min(1) Integer versionNo) {
        DocumentContent content = streamContent.content(id, versionNo);
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(content.fileName(), StandardCharsets.UTF_8).build().toString());
        headers.add(HttpHeaders.CACHE_CONTROL, "no-store");
        headers.add("X-Content-Type-Options", "nosniff");
        MediaType type = StringUtils.hasText(content.stream().getContentType())
                ? MediaType.parseMediaType(content.stream().getContentType())
                : MediaType.APPLICATION_OCTET_STREAM;
        StreamingResponseBody body = out -> {
            try (var in = content.stream().getInputStream()) {
                in.transferTo(out);
            }
        };
        ResponseEntity.BodyBuilder response = ResponseEntity.ok().headers(headers).contentType(type);
        if (content.stream().getContentLength() != null) {
            response.contentLength(content.stream().getContentLength());
        }
        return response.body(body);
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "Borrado lógico",
            description = "El documento deja de aparecer y de descargarse. El contenido se conserva hasta la purga.")
    public ManagedDocumentDto delete(@PathVariable("id") @Pattern(regexp = ID_PATTERN) String id) {
        return deleteDocument.delete(id);
    }

    @PutMapping("/{id}/legal-hold")
    @Operation(summary = "Activar o quitar la retención legal",
            description = "Con retención legal el documento no se purga, aunque esté borrado.")
    public ManagedDocumentDto legalHold(@PathVariable("id") @Pattern(regexp = ID_PATTERN) String id,
                                        @RequestParam("enabled") boolean enabled) {
        return legalHold.setLegalHold(id, enabled);
    }

    @PostMapping("/migrations/v1")
    @Operation(summary = "Migrar archivos v1 de un proyecto a documentos v2",
            description = "Crea un documento por archivo v1 (reference → businessId). No copia bytes ni afecta a la v1. "
                    + "Idempotente: repetir hasta que hasMore sea false.")
    public MigrationResultDto migrateV1(@RequestParam("bucketAwsId") @NotNull @Min(1) Long bucketAwsId,
                                        @RequestParam(value = "businessEntity", required = false) @Pattern(regexp = BUSINESS_PATTERN) String businessEntity,
                                        @RequestParam(value = "maxFiles", defaultValue = "500") @Min(1) @Max(5000) int maxFiles) {
        return migrateV1.migrate(bucketAwsId, businessEntity, maxFiles);
    }

    @GetMapping("/reconciliation")
    @Operation(summary = "Conciliar S3 con la base de datos (solo lectura)",
            description = "Lista objetos de S3 sin registro (huérfanos, >24 h) y registros sin objeto en S3. No borra nada.")
    public ReconciliationReportDto reconcile(@RequestParam("bucketAwsId") @NotNull @Min(1) Long bucketAwsId,
                                             @RequestParam(value = "maxObjects", defaultValue = "10000") @Min(1) @Max(100000) int maxObjects) {
        return reconcileStorage.reconcile(bucketAwsId, maxObjects);
    }

    @PostMapping("/reconciliation/orphans/delete")
    @Operation(summary = "Borrar huérfanos de S3 (simulación por defecto)",
            description = "Recibe claves de orphanKeys del reporte. Cada una se verifica de nuevo (dentro de la carpeta "
                    + "del proyecto, sin registro en s3_objects ni amazon_s3_files, más de 24 h) antes de borrar. "
                    + "dryRun=true (por defecto) no borra: muestra lo que haría. Con versionado en el bucket, el borrado "
                    + "deja un marcador y la versión anterior se puede recuperar hasta que la expire el lifecycle.")
    public OrphanCleanupResultDto deleteOrphans(@RequestParam("bucketAwsId") @NotNull @Min(1) Long bucketAwsId,
                                                @RequestParam(value = "dryRun", defaultValue = "true") boolean dryRun,
                                                @Valid @RequestBody OrphanCleanupRequestDto request) {
        return reconcileStorage.deleteOrphans(bucketAwsId, request.keys(), dryRun);
    }

    private Map<String, String> parseMetadata(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            Map<String, String> map = objectMapper.readValue(json, MAP_TYPE);
            if (map.size() > 50) {
                throw new IllegalArgumentException("metadata admite máximo 50 pares");
            }
            return map;
        } catch (IOException e) {
            throw new IllegalArgumentException("metadata debe ser un objeto JSON de texto, p. ej. {\"origen\":\"portal\"}");
        }
    }
}
