package com.essenza.aws.modules.amazonS3.infrastructure.config;

import com.essenza.aws.modules.amazonS3.infrastructure.inbound.rest.RateLimitInterceptor;
import com.essenza.aws.modules.amazonS3.infrastructure.inbound.rest.V1DeprecationInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Interceptores de las APIs de archivos: límite de peticiones (v1 y v2) y seguimiento del retiro de la v1.
 */
@Configuration
@RequiredArgsConstructor
public class V1DeprecationConfig implements WebMvcConfigurer {

    private final RateLimitInterceptor rateLimit;
    private final V1DeprecationInterceptor interceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(rateLimit).addPathPatterns("/api/aws/files-amazon/**", "/api/aws/v2/documents/**");
        registry.addInterceptor(interceptor).addPathPatterns("/api/aws/files-amazon/**");
    }
}
