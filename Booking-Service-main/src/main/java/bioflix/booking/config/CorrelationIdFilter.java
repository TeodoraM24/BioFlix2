package bioflix.booking.config;

import bioflix.booking.service.BookingService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Puts a correlationId in the logging MDC for each HTTP request and removes it afterwards (threads are reused).
 * <ul>
 *   <li>If the caller sends X-Correlation-Id, that value is used.</li>
 *   <li>When BookingService knows the booking, it replaces it with the bookingId – the same value the
 *       booking.* events carry as correlationId, so one booking can be followed across all services.</li>
 * </ul>
 */
@Component
public class CorrelationIdFilter extends OncePerRequestFilter {

    static final String HEADER = "X-Correlation-Id";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String incoming = request.getHeader(HEADER);
        if (incoming != null && !incoming.isBlank() && incoming.length() <= 100) {
            MDC.put(BookingService.CORRELATION_ID, incoming);
        }
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(BookingService.CORRELATION_ID);
        }
    }
}
