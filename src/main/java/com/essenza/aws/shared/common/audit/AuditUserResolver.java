package com.essenza.aws.shared.common.audit;

import com.essenza.security.EssenzaPrincipal;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Usuario que se registra en {@code usr_crea} / {@code usr_mod}: el {@code user_id} del token
 * de access_control. Sin token de usuario (tokens de servicio, jobs, peticiones en modo
 * observación) se usa {@link #SYSTEM_USER}, que es el valor que se guardaba siempre antes.
 */
public final class AuditUserResolver {

    public static final int SYSTEM_USER = 1;

    private AuditUserResolver() {
    }

    public static Integer currentUserId() {
        try {
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            if (authentication != null && authentication.getPrincipal() instanceof EssenzaPrincipal principal) {
                Long userId = principal.userId();
                if (userId != null && userId > 0 && userId <= Integer.MAX_VALUE) {
                    return userId.intValue();
                }
            }
        } catch (RuntimeException ignored) {
            // La auditoría nunca debe impedir guardar un registro.
        }
        return SYSTEM_USER;
    }
}
