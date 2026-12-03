package com.essenza.aws.modules.amazonS3.infrastructure.inbound.rest;

import com.essenza.aws.modules.amazonS3.application.output.security.CallerContext;
import com.essenza.aws.modules.amazonS3.domain.model.Caller;
import com.essenza.aws.shared.config.AwsProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class V1DeprecationInterceptorTest {

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final AwsProperties properties = new AwsProperties();
    private final CallerContext caller = () -> Optional.of(new Caller("u1", false, Map.of("application", "notificacion")));
    private final V1DeprecationInterceptor interceptor = new V1DeprecationInterceptor(caller, properties, meters);

    private MockHttpServletRequest request() {
        return request("POST");
    }

    private MockHttpServletRequest request(String method) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/api/aws/files-amazon/upload");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/files-amazon/upload");
        return request;
    }

    @Test
    void cuentaElUsoPorAplicativoSinCabecerasPorDefecto() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(request(), response, new Object())).isTrue();

        assertThat(meters.counter("s3.v1.requests", "caller", "notificacion", "operation", "POST /files-amazon/upload").count())
                .isEqualTo(1.0);
        assertThat(response.getHeader("Deprecation")).isNull();
    }

    @Test
    void conDeprecacionActivaEnviaDeprecationSunsetYLink() throws Exception {
        properties.getS3().getV1().setDeprecated(true);
        properties.getS3().getV1().setDeprecatedSince(LocalDate.of(2026, 12, 1));
        properties.getS3().getV1().setSunset(LocalDate.of(2027, 6, 30));
        properties.getS3().getV1().setMigrationGuideUrl("https://docs.essenza/api-v2");
        MockHttpServletResponse response = new MockHttpServletResponse();

        interceptor.preHandle(request(), response, new Object());

        assertThat(response.getHeader("Deprecation")).isEqualTo("@1796083200");
        assertThat(response.getHeader("Sunset")).isEqualTo("Wed, 30 Jun 2027 00:00:00 GMT");
        assertThat(response.getHeader("Link")).isEqualTo("<https://docs.essenza/api-v2>; rel=\"deprecation\"");
    }

    @Test
    void soloLecturaBloqueaEscriturasConGoneYPermiteConsultas() throws Exception {
        properties.getS3().getV1().setMode(AwsProperties.S3.V1.Mode.READ_ONLY);

        MockHttpServletResponse write = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request("POST"), write, new Object())).isFalse();
        assertThat(write.getStatus()).isEqualTo(410);
        assertThat(write.getContentAsString()).contains("/api/aws/v2/documents");
        assertThat(meters.counter("s3.v1.blocked", "caller", "notificacion", "mode", "READ_ONLY").count()).isEqualTo(1.0);

        assertThat(interceptor.preHandle(request("GET"), new MockHttpServletResponse(), new Object())).isTrue();
    }

    @Test
    void desactivadaBloqueaTodoSalvoAplicativosExentos() throws Exception {
        properties.getS3().getV1().setMode(AwsProperties.S3.V1.Mode.DISABLED);

        assertThat(interceptor.preHandle(request("GET"), new MockHttpServletResponse(), new Object())).isFalse();

        properties.getS3().getV1().getExemptCallers().add("notificacion");

        assertThat(interceptor.preHandle(request("POST"), new MockHttpServletResponse(), new Object())).isTrue();
    }
}
