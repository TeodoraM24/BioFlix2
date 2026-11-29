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

    private record Seen(String requestId, String userId) {}

    private Seen run(MockHttpServletRequest request, MockHttpServletResponse response) throws Exception {
        AtomicReference<Seen> seen = new AtomicReference<>();
        filter.doFilter(request, response,
                (req, res) -> seen.set(new Seen(MDC.get("requestId"), MDC.get("userId"))));
        return seen.get();
    }

    @Test
    @DisplayName("A request without X-Request-Id gets a generated id, also returned in the response header")
    void generatesRequestId() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        Seen seen = run(new MockHttpServletRequest("GET", "/api/v1/movies"), response);

        assertNotNull(seen.requestId());
        assertEquals(seen.requestId(), response.getHeader("X-Request-Id"));
    }

    @Test
    @DisplayName("A safe X-Request-Id from the gateway is kept")
    void keepsSafeRequestId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/movies");
        request.addHeader("X-Request-Id", "gw-1234.abc");

        Seen seen = run(request, new MockHttpServletResponse());

        assertEquals("gw-1234.abc", seen.requestId());
    }

    @Test
    @DisplayName("An X-Request-Id with spaces or odd characters is replaced, so it cannot be used to forge log lines")
    void replacesUnsafeRequestId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/movies");
        request.addHeader("X-Request-Id", "bad id INFO fake line");

        Seen seen = run(request, new MockHttpServletResponse());

        assertNotEquals("bad id INFO fake line", seen.requestId());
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

        assertNull(MDC.get("requestId"));
        assertNull(MDC.get("userId"));
    }

    @Test
    @DisplayName("Actuator calls (Kubernetes probes) are not touched")
    void skipsActuator() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        Seen seen = run(new MockHttpServletRequest("GET", "/actuator/health"), response);

        assertNull(seen.requestId());
        assertNull(response.getHeader("X-Request-Id"));
    }
}
