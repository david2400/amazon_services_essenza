package com.essenza.aws.modules.amazonS3.infrastructure.inbound.rest;

import com.essenza.aws.modules.amazonS3.application.output.security.CallerContext;
import com.essenza.aws.modules.amazonS3.domain.model.Caller;
import com.essenza.aws.shared.config.AwsProperties;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Retiro gradual de la v1 ({@code /files-amazon/**}): mide quién la sigue usando y, cuando se anuncia
 * la fecha de retiro, avisa con cabeceras estándar sin cambiar las respuestas.
 * <ul>
 *   <li>Métrica {@code s3.v1.requests{caller, operation}} (siempre): {@code caller} es el claim
 *       {@code application} del token, o su sujeto, o {@code anonimo}.</li>
 *   <li>Log INFO la primera vez que cada aplicativo usa cada operación (desde el arranque).</li>
 *   <li>Con {@code aws.s3.v1.deprecated=true}: {@code Deprecation} (RFC 9745), {@code Sunset}
 *       (RFC 8594, si hay fecha) y {@code Link} a la guía de migración.</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class V1DeprecationInterceptor implements HandlerInterceptor {

    private static final DateTimeFormatter HTTP_DATE = DateTimeFormatter.RFC_1123_DATE_TIME.withLocale(Locale.ENGLISH);

    private final CallerContext callerContext;
    private final AwsProperties awsProperties;
    private final MeterRegistry meterRegistry;
    private final Map<String, Boolean> seen = new ConcurrentHashMap<>();

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String caller = callerContext.current().map(V1DeprecationInterceptor::callerName).orElse("anonimo");
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        String operation = request.getMethod() + " " + (pattern != null ? pattern : "desconocida");
        meterRegistry.counter("s3.v1.requests", "caller", caller, "operation", operation).increment();
        if (seen.putIfAbsent(caller + "|" + operation, Boolean.TRUE) == null) {
            log.info("[v1-uso] {} usa la API v1: {}", caller, operation);
        }

        AwsProperties.S3.V1 v1 = awsProperties.getS3().getV1();
        if (v1.isDeprecated()) {
            LocalDate since = v1.getDeprecatedSince() != null ? v1.getDeprecatedSince() : LocalDate.now(ZoneOffset.UTC);
            response.setHeader("Deprecation", "@" + since.atStartOfDay(ZoneOffset.UTC).toEpochSecond());
            if (v1.getSunset() != null) {
                response.setHeader("Sunset", HTTP_DATE.format(v1.getSunset().atStartOfDay(ZoneOffset.UTC)));
            }
            if (v1.getMigrationGuideUrl() != null && !v1.getMigrationGuideUrl().isBlank()) {
                response.addHeader("Link", "<" + v1.getMigrationGuideUrl().trim() + ">; rel=\"deprecation\"");
            }
        }
        return true;
    }

    private static String callerName(Caller caller) {
        String name = caller.claim("application").orElse(caller.subject());
        if (name == null || name.isBlank()) {
            return "desconocido";
        }
        // Cardinalidad acotada para la métrica.
        return name.length() > 60 ? name.substring(0, 60) : name;
    }
}
