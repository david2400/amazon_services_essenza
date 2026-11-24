package com.essenza.aws.modules.amazonS3.infrastructure.outbound.security;

import com.essenza.aws.modules.amazonS3.application.output.security.CallerContext;
import com.essenza.aws.modules.amazonS3.domain.model.Caller;
import com.essenza.security.EssenzaPrincipal;
import com.essenza.security.TokenValidado;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** Lee el token que {@code AccessControlAuthenticationFilter} (essenza-security) dejó en el SecurityContext. */
@Component
public class EssenzaCallerContext implements CallerContext {

    @Override
    public Optional<Caller> current() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof EssenzaPrincipal principal)) {
            return Optional.empty();
        }
        TokenValidado token = principal.token();
        Map<String, Object> claims = new HashMap<>();
        if (token.claims() != null) {
            claims.putAll(token.claims());
        }
        // Los campos tipados ganan: el validador ya los extrajo (algunos vienen anidados en "ctx").
        putIfPresent(claims, "application", token.application());
        putIfPresent(claims, "user_application_id", token.userApplicationId());
        putIfPresent(claims, "company_id", token.companyId());
        putIfPresent(claims, "user_id", token.userId());
        return Optional.of(new Caller(token.subject(), token.servicio(), claims));
    }

    private static void putIfPresent(Map<String, Object> claims, String name, Object value) {
        if (value != null) {
            claims.put(name, value);
        }
    }
}
