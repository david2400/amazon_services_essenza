package com.essenza.aws.modules.amazonS3.application.services;

import com.essenza.aws.modules.amazonS3.application.output.security.CallerContext;
import com.essenza.aws.modules.amazonS3.domain.dto.bucketaws.BucketAwsDto;
import com.essenza.aws.modules.amazonS3.domain.model.Caller;
import com.essenza.aws.shared.config.AwsProperties;
import com.essenza.aws.shared.exceptions.NotFoundException;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.Optional;

/**
 * Autorización por aplicativo: un llamador solo opera sobre buckets registrados con su
 * {@code application_id}.
 *
 * <p>Modos ({@code aws.s3.authorization.mode}, variable {@code AWS_S3_AUTHZ_MODE}):
 * <ul>
 *   <li>{@code OFF}: no se evalúa nada.</li>
 *   <li>{@code OBSERVE} (por defecto): no bloquea; registra en el log y en la métrica
 *       {@code s3.authorization.denied} cada acceso que se rechazaría, con los claims del token,
 *       para confirmar qué claim corresponde a {@code bucket_aws.application_id}.</li>
 *   <li>{@code ENFORCE}: rechaza. Un bucket o archivo ajeno responde 404 (no revela que existe);
 *       un listado sin filtrar por {@code bucket_aws_id} responde 400. Requiere también
 *       {@code AWS_SERVICES_ENFORCE_AUTH=true}: sin token el acceso se rechaza.</li>
 * </ul>
 * Los tokens de servicio (servidor a servidor) quedan fuera mientras
 * {@code service-tokens-bypass=true}, porque hoy actúan en nombre de varios aplicativos.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FileAccessPolicy {

    static final String DENIED_METRIC = "s3.authorization.denied";

    private final CallerContext callerContext;
    private final AwsProperties awsProperties;
    private final MeterRegistry meterRegistry;

    /** Verifica que el llamador puede operar sobre el bucket registrado. */
    public void checkBucket(BucketAwsDto bucket, String operation) {
        AwsProperties.S3.Authorization config = config();
        if (config.getMode() == AwsProperties.S3.Authorization.Mode.OFF) {
            return;
        }
        Optional<Caller> caller = callerContext.current();
        if (caller.isPresent() && caller.get().service() && config.isServiceTokensBypass()) {
            return;
        }
        if (bucket.getApplicationId() == null) {
            log.debug("Bucket {} sin application_id: no se puede evaluar la autorización ({})", bucket.getId(), operation);
            return;
        }
        String reason;
        if (caller.isEmpty()) {
            reason = "petición sin token válido";
        } else {
            Optional<String> claim = caller.get().claim(config.getApplicationClaim());
            if (claim.isPresent() && Objects.equals(claim.get(), String.valueOf(bucket.getApplicationId()))) {
                return;
            }
            reason = "claim " + config.getApplicationClaim() + "=" + claim.orElse("(ausente)")
                    + " distinto de application_id=" + bucket.getApplicationId();
        }
        deny(config, operation, "bucket_aws_id=" + bucket.getId(), reason, caller,
                () -> new NotFoundException("Recurso no encontrado"));
    }

    /** Listados que no filtran por bucket: en ENFORCE solo los pueden pedir tokens de servicio. */
    public void checkUnscopedListing(String operation) {
        AwsProperties.S3.Authorization config = config();
        if (config.getMode() == AwsProperties.S3.Authorization.Mode.OFF) {
            return;
        }
        Optional<Caller> caller = callerContext.current();
        if (caller.isPresent() && caller.get().service() && config.isServiceTokensBypass()) {
            return;
        }
        deny(config, operation, "sin bucket_aws_id", "listado sin filtrar por bucket", caller,
                () -> new IllegalArgumentException("Debe filtrar por bucket_aws_id"));
    }

    private void deny(AwsProperties.S3.Authorization config,
                      String operation,
                      String target,
                      String reason,
                      Optional<Caller> caller,
                      java.util.function.Supplier<RuntimeException> error) {
        boolean enforce = config.getMode() == AwsProperties.S3.Authorization.Mode.ENFORCE;
        meterRegistry.counter(DENIED_METRIC, "mode", enforce ? "enforce" : "observe", "operation", operation).increment();
        String who = caller.map(c -> "sub=" + c.subject()
                        + " servicio=" + c.service()
                        + " application=" + c.claim("application").orElse("-")
                        + " user_application_id=" + c.claim("user_application_id").orElse("-")
                        + " company_id=" + c.claim("company_id").orElse("-"))
                .orElse("anónimo");
        if (enforce) {
            log.warn("[authz] Acceso rechazado: {} sobre {} ({}). Llamador: {}", operation, target, reason, who);
            throw error.get();
        }
        log.warn("[authz-observacion] Se rechazaría: {} sobre {} ({}). Llamador: {}", operation, target, reason, who);
    }

    private AwsProperties.S3.Authorization config() {
        return awsProperties.getS3().getAuthorization();
    }
}
