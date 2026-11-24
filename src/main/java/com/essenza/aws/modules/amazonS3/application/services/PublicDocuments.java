package com.essenza.aws.modules.amazonS3.application.services;

import com.essenza.aws.modules.amazonS3.domain.dto.document.DocumentDto;
import com.essenza.aws.shared.config.AwsProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Documentos públicos (tipo documental con {@code visibility = PUBLIC}), p. ej. imágenes de correo:
 * se guardan bajo el primer prefijo de {@code aws.s3.prefijos-publicos} (que la bucket policy o
 * CloudFront sirven sin firma) y tienen una URL permanente.
 */
@Component
@RequiredArgsConstructor
public class PublicDocuments {

    static final String PUBLIC = "PUBLIC";

    private final AwsProperties awsProperties;
    private final Clock clock;

    public boolean isPublic(Optional<DocumentDto> documentType) {
        return documentType.map(DocumentDto::getVisibility).filter(PUBLIC::equalsIgnoreCase).isPresent();
    }

    /** {@code {prefijo público}/tipo-{id}/{aaaa}/{mm}} (UTC). */
    public String folder(Integer documentTypeId) {
        ZonedDateTime now = ZonedDateTime.now(clock.withZone(ZoneOffset.UTC));
        return publicPrefix() + "tipo-" + documentTypeId + "/" + now.getYear() + "/"
                + String.format("%02d", now.getMonthValue());
    }

    /** ¿La clave queda bajo algún prefijo público? (si no, su URL sin firma respondería 403). */
    public boolean isPublicKey(String key) {
        return key != null && prefixes().stream().anyMatch(key::startsWith);
    }

    /** URL permanente: {@code aws.s3.public-base-url} (CloudFront) o la URL regional de S3. */
    public String url(String bucketName, String key) {
        String base = awsProperties.getS3().getPublicBaseUrl();
        if (base != null && !base.isBlank()) {
            String trimmed = base.trim();
            return (trimmed.endsWith("/") ? trimmed : trimmed + "/") + key;
        }
        String region = awsProperties.getRegion();
        String domain = region.startsWith("cn-") ? "amazonaws.com.cn" : "amazonaws.com";
        return bucketName.contains(".")
                ? "https://s3." + region + "." + domain + "/" + bucketName + "/" + key
                : "https://" + bucketName + ".s3." + region + "." + domain + "/" + key;
    }

    private String publicPrefix() {
        return prefixes().stream().findFirst().orElseThrow(() -> new IllegalArgumentException(
                "No hay prefijo público configurado (aws.s3.prefijos-publicos): no se pueden crear documentos públicos"));
    }

    private List<String> prefixes() {
        List<String> configured = awsProperties.getS3().getPrefijosPublicos();
        return configured == null ? List.of() : configured.stream()
                .filter(p -> p != null && !p.isBlank())
                .map(String::trim)
                .map(p -> p.startsWith("/") ? p.substring(1) : p)
                .map(p -> p.endsWith("/") ? p : p + "/")
                .toList();
    }
}
