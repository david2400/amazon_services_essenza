package com.essenza.aws.modules.amazonS3.infrastructure.inbound.rest;

import com.essenza.aws.modules.amazonS3.application.output.security.CallerContext;
import com.essenza.aws.modules.amazonS3.domain.model.Caller;
import com.essenza.aws.shared.config.AwsProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimitInterceptorTest {

    private static final long SECOND = 1_000_000_000L;

    private final AwsProperties properties = new AwsProperties();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final AtomicLong clock = new AtomicLong(1_000 * SECOND);
    private String application = "notificacion";
    private final CallerContext caller = () -> Optional.of(new Caller("u1", true, Map.of("application", application)));
    private RateLimitInterceptor interceptor;

    @BeforeEach
    void setUp() {
        properties.getS3().getRateLimit().setEnabled(true);
        properties.getS3().getRateLimit().setRequestsPerMinute(60); // 1 por segundo
        properties.getS3().getRateLimit().setBurst(3);
        interceptor = new RateLimitInterceptor(caller, properties, meters, clock::get);
    }

    private MockHttpServletResponse call() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        interceptor.preHandle(new MockHttpServletRequest("GET", "/api/aws/v2/documents/x"), response, new Object());
        return response;
    }

    @Test
    void permiteLaRafagaYLuegoResponde429ConRetryAfter() throws Exception {
        for (int i = 0; i < 3; i++) {
            assertThat(call().getStatus()).isEqualTo(200);
        }
        MockHttpServletResponse rejected = call();

        assertThat(rejected.getStatus()).isEqualTo(429);
        assertThat(rejected.getHeader("Retry-After")).isEqualTo("1");
        assertThat(rejected.getContentAsString()).contains("\"status\":429");
        assertThat(meters.counter("s3.rate_limited", "caller", "notificacion").count()).isEqualTo(1.0);
    }

    @Test
    void recargaConElTiempo() throws Exception {
        for (int i = 0; i < 3; i++) {
            call();
        }
        assertThat(call().getStatus()).isEqualTo(429);

        clock.addAndGet(2 * SECOND);

        assertThat(call().getStatus()).isEqualTo(200);
        assertThat(call().getStatus()).isEqualTo(200);
        assertThat(call().getStatus()).isEqualTo(429);
    }

    @Test
    void cadaAplicativoTieneSuPropioCupo() throws Exception {
        for (int i = 0; i < 3; i++) {
            call();
        }
        assertThat(call().getStatus()).isEqualTo(429);

        application = "portal";

        assertThat(call().getStatus()).isEqualTo(200);
    }

    @Test
    void overrideEnCeroQuitaElLimiteYApagadoNoLimitaANadie() throws Exception {
        properties.getS3().getRateLimit().getOverrides().put("notificacion", 0);
        for (int i = 0; i < 10; i++) {
            assertThat(call().getStatus()).isEqualTo(200);
        }

        properties.getS3().getRateLimit().getOverrides().clear();
        properties.getS3().getRateLimit().setEnabled(false);
        for (int i = 0; i < 10; i++) {
            assertThat(call().getStatus()).isEqualTo(200);
        }
    }
}
