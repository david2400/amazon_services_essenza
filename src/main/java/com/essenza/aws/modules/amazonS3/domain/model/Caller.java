package com.essenza.aws.modules.amazonS3.domain.model;

import java.util.Map;
import java.util.Optional;

/**
 * Quién hace la petición, tal como lo dice el token ya validado.
 *
 * @param subject  sujeto del token (usuario o cliente de servicio)
 * @param service  {@code true} para tokens de servicio (llamadas servidor a servidor)
 * @param claims   claims relevantes para autorizar ({@code application}, {@code user_application_id},
 *                 {@code company_id}, {@code user_id}, más el resto del token)
 */
public record Caller(String subject, boolean service, Map<String, Object> claims) {

    public Optional<String> claim(String name) {
        Object value = claims == null ? null : claims.get(name);
        if (value == null) {
            return Optional.empty();
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? Optional.empty() : Optional.of(text);
    }
}
