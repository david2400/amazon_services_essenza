package com.essenza.aws.modules.amazonS3.application.services;

import com.essenza.aws.modules.amazonS3.application.output.repository.DocumentRepository;
import com.essenza.aws.modules.amazonS3.application.output.storage.ContentInspector;
import com.essenza.aws.modules.amazonS3.domain.dto.document.DocumentDto;
import com.essenza.aws.shared.config.AwsProperties;
import com.essenza.aws.shared.exceptions.AwsServiceException;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Valida el archivo ANTES de subirlo, por su contenido real y no por la extensión ni el
 * Content-Type que declara el cliente:
 * <ol>
 *   <li>Rechaza siempre los tipos de {@code aws.s3.denied-mime-types} (ejecutables, scripts).</li>
 *   <li>Si el tipo documental define {@code max_size_bytes}, rechaza archivos más grandes.</li>
 *   <li>Si el tipo documental define {@code allowed_mime_types} (lista separada por comas, admite
 *       comodín {@code image/*}), solo acepta esos tipos.</li>
 * </ol>
 * Devuelve el tipo detectado, que es el que se guarda en S3 y en {@code s3_objects}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UploadContentValidator {

    static final String GENERIC = "application/octet-stream";

    private final ContentInspector inspector;
    private final DocumentRepository documentTypes;
    private final AwsProperties awsProperties;
    private final MeterRegistry meterRegistry;

    public String validate(MultipartFile file, Integer documentId) {
        String detected = detect(file);
        String declared = file.getContentType();

        checkPolicy(detected, file.getSize(), documentId);

        if (declared != null && !declared.isBlank() && !GENERIC.equalsIgnoreCase(declared)
                && !GENERIC.equals(detected) && !sameType(declared, detected)) {
            log.info("Content-Type declarado ({}) distinto del detectado ({}) para '{}': se usa el detectado",
                    declared, detected, file.getOriginalFilename());
        }
        // Si el contenido no es concluyente se conserva lo declarado (la política de cabeceras
        // del gateway completa por extensión cuando también es genérico).
        return GENERIC.equals(detected) && declared != null && !declared.isBlank() ? declared.trim() : detected;
    }

    /**
     * Reglas sobre un tipo ya conocido (detectado o, en la carga directa, declarado antes de subir):
     * tipos prohibidos, tamaño máximo y tipos permitidos del tipo documental.
     *
     * @throws IllegalArgumentException (400) si no se cumple alguna.
     */
    public void checkPolicy(String mediaType, long sizeBytes, Integer documentId) {
        String type = mediaType == null || mediaType.isBlank() ? GENERIC : mediaType.split(";")[0].trim().toLowerCase(Locale.ROOT);
        if (isDenied(type)) {
            reject("denied-type", "Tipo de archivo no permitido: " + type);
        }
        Optional<DocumentDto> documentType = documentId == null ? Optional.empty() : documentTypes.findById(documentId);
        if (documentType.isPresent()) {
            DocumentDto docType = documentType.get();
            if (docType.getMaxSizeBytes() != null && sizeBytes > docType.getMaxSizeBytes()) {
                reject("too-large", "El archivo supera el tamaño máximo de " + docType.getMaxSizeBytes()
                        + " bytes permitido para el documento " + documentId);
            }
            List<String> allowed = parseList(docType.getAllowedMimeTypes());
            if (!allowed.isEmpty() && allowed.stream().noneMatch(pattern -> matches(pattern, type))) {
                reject("type-not-allowed", "El tipo " + type + " no está permitido para el documento "
                        + documentId + " (permitidos: " + String.join(", ", allowed) + ")");
            }
        }
    }

    /** Tipo real a partir de los primeros bytes ya leídos (carga directa: se leen de S3). */
    public String detect(byte[] prefix, String fileName) {
        try (InputStream in = new java.io.ByteArrayInputStream(prefix)) {
            String type = inspector.detectMediaType(in, fileName);
            return type == null || type.isBlank() ? GENERIC : type.toLowerCase(Locale.ROOT);
        } catch (IOException e) {
            throw new AwsServiceException("No se pudo leer el archivo para validar su tipo", "S3_IO_ERROR", e);
        }
    }

    private String detect(MultipartFile file) {
        try (InputStream in = file.getInputStream()) {
            String type = inspector.detectMediaType(in, file.getOriginalFilename());
            return type == null || type.isBlank() ? GENERIC : type.toLowerCase(Locale.ROOT);
        } catch (IOException e) {
            throw new AwsServiceException("No se pudo leer el archivo para validar su tipo", "S3_IO_ERROR", e);
        }
    }

    private boolean isDenied(String detected) {
        List<String> denied = awsProperties.getS3().getDeniedMimeTypes();
        return denied != null && denied.stream().anyMatch(pattern -> matches(pattern, detected));
    }

    private void reject(String reason, String message) {
        meterRegistry.counter("s3.files.rejected", "reason", reason).increment();
        throw new IllegalArgumentException(message);
    }

    static List<String> parseList(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        return Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(s -> s.toLowerCase(Locale.ROOT))
                .toList();
    }

    static boolean matches(String pattern, String mediaType) {
        String p = pattern.trim().toLowerCase(Locale.ROOT);
        if (p.endsWith("/*")) {
            return mediaType.startsWith(p.substring(0, p.length() - 1));
        }
        return p.equals(mediaType);
    }

    private static boolean sameType(String declared, String detected) {
        String base = declared.split(";")[0].trim().toLowerCase(Locale.ROOT);
        return base.equals(detected);
    }
}
