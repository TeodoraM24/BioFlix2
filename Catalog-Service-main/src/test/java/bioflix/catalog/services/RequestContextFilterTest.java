package bioflix.catalog.services;

import bioflix.catalog.logging.RequestContextFilter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class RequestContextFilterTest {

    private static final String USER = "11111111-1111-4111-8111-111111111111";

    private final RequestContextFilter filter = new RequestContextFilter();

    private record Seen(String correlationId, String userId) {}

    private Seen run(MockHttpServletRequest request, MockHttpServletResponse response) throws Exception {
        AtomicReference<Seen> seen = new AtomicReference<>();
        filter.doFilter(request, response,
                (req, res) -> seen.set(new Seen(MDC.get("correlationId"), MDC.get("userId"))));
        return seen.get();
    }

    @Test
    @DisplayName("A request without X-Correlation-Id gets a generated id, also returned in the response header")
    void generatesCorrelationId() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        Seen seen = run(new MockHttpServletRequest("GET", "/api/v1/movies"), response);

        assertNotNull(seen.correlationId());
        assertEquals(seen.correlationId(), response.getHeader("X-Correlation-Id"));
    }

    @Test
    @DisplayName("A safe X-Correlation-Id from the caller is kept and returned")
    void keepsSafeCorrelationId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/movies");
        request.addHeader("X-Correlation-Id", "gw-1234.abc");
        MockHttpServletResponse response = new MockHttpServletResponse();

        Seen seen = run(request, response);

        assertEquals("gw-1234.abc", seen.correlationId());
        assertEquals("gw-1234.abc", response.getHeader("X-Correlation-Id"));
    }

    @Test
    @DisplayName("An X-Correlation-Id with spaces or odd characters is replaced, so it cannot be used to forge log lines")
    void replacesUnsafeCorrelationId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/movies");
        request.addHeader("X-Correlation-Id", "bad id INFO fake line");

        Seen seen = run(request, new MockHttpServletResponse());

        assertNotNull(seen.correlationId());
        assertNotEquals("bad id INFO fake line", seen.correlationId());
    }

    @Test
    @DisplayName("A valid UUID in X-User-Id is added to the log context, anything else is ignored")
    void userIdOnlyWhenUuid() throws Exception {
        MockHttpServletRequest valid = new MockHttpServletRequest("POST", "/api/v1/movies");
        valid.addHeader("X-User-Id", USER);
        MockHttpServletRequest invalid = new MockHttpServletRequest("POST", "/api/v1/movies");
        invalid.addHeader("X-User-Id", "42\nINFO forged");

        assertEquals(USER, run(valid, new MockHttpServletResponse()).userId());
        assertNull(run(invalid, new MockHttpServletResponse()).userId());
    }

    @Test
    @DisplayName("The log context is cleared after the request")
    void clearsContext() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/movies");
        request.addHeader("X-User-Id", USER);

        run(request, new MockHttpServletResponse());

        assertNull(MDC.get("correlationId"));
        assertNull(MDC.get("userId"));
    }

    @Test
    @DisplayName("Actuator calls (Kubernetes probes) are not touched")
    void skipsActuator() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        Seen seen = run(new MockHttpServletRequest("GET", "/actuator/health"), response);

        assertNull(seen.correlationId());
        assertNull(response.getHeader("X-Correlation-Id"));
    }
}
