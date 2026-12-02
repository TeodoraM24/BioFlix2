package bioflix.payment.config;

import bioflix.payment.service.PaymentService;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The filter that puts X-Correlation-Id in the logging MDC for one request – and always removes it again. */
class CorrelationIdFilterTest {

    private final CorrelationIdFilter filter = new CorrelationIdFilter();
    private final AtomicReference<String> seenInsideRequest = new AtomicReference<>();
    private final FilterChain chain = (req, res) -> seenInsideRequest.set(MDC.get(PaymentService.CORRELATION_ID));

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void incomingHeaderIsUsedDuringTheRequestAndRemovedAfterwards() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/payments/me");
        request.addHeader(CorrelationIdFilter.HEADER, "abc-123");

        filter.doFilter(request, new MockHttpServletResponse(), chain);

        assertThat(seenInsideRequest.get()).isEqualTo("abc-123");
        assertThat(MDC.get(PaymentService.CORRELATION_ID)).isNull();   // thread is clean for the next request
    }

    @Test
    void missingBlankOrTooLongHeaderIsIgnored() throws Exception {
        filter.doFilter(new MockHttpServletRequest("GET", "/"), new MockHttpServletResponse(), chain);
        assertThat(seenInsideRequest.get()).isNull();

        MockHttpServletRequest blank = new MockHttpServletRequest("GET", "/");
        blank.addHeader(CorrelationIdFilter.HEADER, "   ");
        filter.doFilter(blank, new MockHttpServletResponse(), chain);
        assertThat(seenInsideRequest.get()).isNull();

        MockHttpServletRequest tooLong = new MockHttpServletRequest("GET", "/");
        tooLong.addHeader(CorrelationIdFilter.HEADER, "x".repeat(101));
        filter.doFilter(tooLong, new MockHttpServletResponse(), chain);
        assertThat(seenInsideRequest.get()).isNull();
    }

    @Test
    void mdcIsClearedEvenWhenTheRequestFails() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/payments/webhook/stripe");
        request.addHeader(CorrelationIdFilter.HEADER, "abc-123");
        FilterChain failing = (req, res) -> {
            throw new IllegalStateException("boom");
        };

        assertThatThrownBy(() -> filter.doFilter(request, new MockHttpServletResponse(), failing))
                .isInstanceOf(IllegalStateException.class).hasMessage("boom");
        assertThat(MDC.get(PaymentService.CORRELATION_ID)).isNull();
    }
}
