package com.essenza.aws.modules.amazonS3.infrastructure.inbound.rest;

import com.essenza.aws.modules.amazonS3.application.output.security.CallerContext;
import com.essenza.aws.modules.amazonS3.domain.model.Caller;
import com.essenza.aws.shared.config.AwsProperties;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Límite de peticiones por aplicativo (token bucket en memoria): evita que un aplicativo con un error
 * en un ciclo sature el servicio o dispare la factura de S3. Cada aplicativo (claim {@code application}
 * del token, o su sujeto; sin token, la IP) tiene {@code burst} peticiones de reserva que se recargan a
 * {@code requests-per-minute}. Al agotarse responde 429 con {@code Retry-After}.
 * <p>
 * El conteo es por réplica: con N réplicas el límite efectivo es N veces el configurado.
 */
@Slf4j
@Component
public class RateLimitInterceptor implements HandlerInterceptor {

    /** Por encima de este número de aplicativos se descartan los que llevan tiempo sin pedir nada. */
    static final int MAX_TRACKED = 10_000;

    private final CallerContext callerContext;
    private final AwsProperties awsProperties;
    private final MeterRegistry meterRegistry;
    private final LongSupplier nanoTime;
    private final Map<String, TokenBucket> buckets = new ConcurrentHashMap<>();

    @Autowired
    public RateLimitInterceptor(CallerContext callerContext, AwsProperties awsProperties, MeterRegistry meterRegistry) {
        this(callerContext, awsProperties, meterRegistry, System::nanoTime);
    }

    RateLimitInterceptor(CallerContext callerContext, AwsProperties awsProperties, MeterRegistry meterRegistry,
                         LongSupplier nanoTime) {
        this.callerContext = callerContext;
        this.awsProperties = awsProperties;
        this.meterRegistry = meterRegistry;
        this.nanoTime = nanoTime;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws IOException {
        AwsProperties.S3.RateLimit config = awsProperties.getS3().getRateLimit();
        if (!config.isEnabled()) {
            return true;
        }
        String caller = callerContext.current().map(RateLimitInterceptor::callerName)
                .orElseGet(() -> "ip:" + request.getRemoteAddr());
        int perMinute = config.getOverrides().getOrDefault(caller, config.getRequestsPerMinute());
        if (perMinute <= 0) {
            return true; // 0 o negativo en overrides = sin límite para ese aplicativo
        }
        long now = nanoTime.getAsLong();
        evictIdleIfNeeded(now);
        TokenBucket bucket = buckets.computeIfAbsent(caller, k -> new TokenBucket(config.getBurst(), now));
        long waitSeconds = bucket.tryConsume(config.getBurst(), perMinute, now);
        if (waitSeconds == 0) {
            return true;
        }
        meterRegistry.counter("s3.rate_limited", "caller", caller).increment();
        log.warn("[rate-limit] {} superó {} peticiones/minuto en {} {}", caller, perMinute, request.getMethod(),
                request.getRequestURI());
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader("Retry-After", String.valueOf(waitSeconds));
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"timestamp\":\"" + Instant.now() + "\",\"status\":429,"
                + "\"error\":\"Too Many Requests\",\"message\":\"Límite de peticiones superado; reintente en "
                + waitSeconds + " s\"}");
        return false;
    }

    private void evictIdleIfNeeded(long now) {
        if (buckets.size() > MAX_TRACKED) {
            long idle = 10L * 60 * 1_000_000_000L;
            buckets.entrySet().removeIf(e -> now - e.getValue().lastRefill() > idle);
        }
    }

    private static String callerName(Caller caller) {
        String name = caller.claim("application").orElse(caller.subject());
        if (name == null || name.isBlank()) {
            return "desconocido";
        }
        return name.length() > 60 ? name.substring(0, 60) : name;
    }

    /** Token bucket con recarga continua. Sincronizado: cada aplicativo tiene el suyo. */
    static final class TokenBucket {
        private double tokens;
        private long lastRefill;

        TokenBucket(int capacity, long now) {
            this.tokens = capacity;
            this.lastRefill = now;
        }

        synchronized long lastRefill() {
            return lastRefill;
        }

        /** 0 si se consumió un token; si no, los segundos hasta que haya uno (mínimo 1). */
        synchronized long tryConsume(int capacity, int perMinute, long now) {
            double perNano = perMinute / 60_000_000_000.0;
            tokens = Math.min(capacity, tokens + (now - lastRefill) * perNano);
            lastRefill = now;
            if (tokens >= 1) {
                tokens -= 1;
                return 0;
            }
            return Math.max(1, (long) Math.ceil((1 - tokens) / perNano / 1_000_000_000.0));
        }
    }
}
