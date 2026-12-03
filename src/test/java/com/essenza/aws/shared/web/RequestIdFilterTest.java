package com.essenza.aws.shared.web;

import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class RequestIdFilterTest {

    private final RequestIdFilter filter = new RequestIdFilter();

    private String run(String header, MockHttpServletResponse response) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/aws/v2/documents");
        if (header != null) {
            request.addHeader(RequestIds.HEADER, header);
        }
        AtomicReference<String> seen = new AtomicReference<>();
        filter.doFilter(request, response, (req, res) -> seen.set(MDC.get(RequestIds.MDC_KEY)));
        return seen.get();
    }

    @Test
    void usaElIdDelClienteYLoDevuelve() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        String inside = run("notif-1234-abcd", response);

        assertThat(inside).isEqualTo("notif-1234-abcd");
        assertThat(response.getHeader(RequestIds.HEADER)).isEqualTo("notif-1234-abcd");
        assertThat(MDC.get(RequestIds.MDC_KEY)).isNull();
    }

    @Test
    void reemplazaIdsInvalidosOAusentes() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        String inside = run("malo\r\nX-Inyectada: 1", response);

        assertThat(inside).matches("[0-9a-f-]{36}");
        assertThat(response.getHeader(RequestIds.HEADER)).isEqualTo(inside);
        assertThat(run(null, new MockHttpServletResponse())).matches("[0-9a-f-]{36}");
    }

    @Test
    void lasTareasProgramadasTienenSuPropioId() {
        AtomicReference<String> seen = new AtomicReference<>();

        RequestIds.runAsJob("purge-deleted", () -> seen.set(RequestIds.current().orElse(null)));

        assertThat(seen.get()).startsWith("job-purge-deleted-");
        assertThat(RequestIds.current()).isEmpty();
    }
}
