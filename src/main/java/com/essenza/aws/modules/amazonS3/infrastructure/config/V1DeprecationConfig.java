package com.essenza.aws.modules.amazonS3.infrastructure.config;

import com.essenza.aws.modules.amazonS3.infrastructure.inbound.rest.V1DeprecationInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Aplica {@link V1DeprecationInterceptor} solo a la API v1 de archivos. */
@Configuration
@RequiredArgsConstructor
public class V1DeprecationConfig implements WebMvcConfigurer {

    private final V1DeprecationInterceptor interceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(interceptor).addPathPatterns("/api/aws/files-amazon/**");
    }
}
