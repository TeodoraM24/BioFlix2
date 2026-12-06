package bioflix.catalog.logging;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Puts a correlationId (and the caller's user id, when the gateway sent a valid one) into the
 * logging context, so every log line of a request carries them. Uses the same header (X-Correlation-Id)
 * and MDC key (correlationId) as booking- and payment-service, so one id can be searched for across all
 * services in the log system. If the caller sends no usable id, a new one is generated. The id is
 * returned in the X-Correlation-Id response header, and one access line is logged per request.
 *
 * Incoming header values are only used if they look safe, so a caller cannot inject new log lines.
 */
@Slf4j
@Component("catalogRequestContextFilter")
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestContextFilter extends OncePerRequestFilter {

    public static final String CORRELATION_ID_HEADER = "X-Correlation-Id";
    public static final String CORRELATION_ID_KEY = "correlationId";
    static final String USER_ID_HEADER = "X-User-Id";
    static final String USER_ID_KEY = "userId";

    /** Also used for the gRPC metadata x-correlation-id (see CorrelationIdServerInterceptor). */
    public static final Pattern SAFE_CORRELATION_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    /** Kubernetes probes and Prometheus call the actuator every few seconds; logging them is only noise. */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getRequestURI().startsWith("/actuator");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String correlationId = safeHeader(request, CORRELATION_ID_HEADER, SAFE_CORRELATION_ID);
        if (correlationId == null) {
            correlationId = UUID.randomUUID().toString();
        }
        String userId = safeHeader(request, USER_ID_HEADER, UUID_PATTERN);

        MDC.put(CORRELATION_ID_KEY, correlationId);
        if (userId != null) {
            MDC.put(USER_ID_KEY, userId);
        }
        response.setHeader(CORRELATION_ID_HEADER, correlationId);

        long started = System.nanoTime();
        try {
            chain.doFilter(request, response);
        } finally {
            long millis = (System.nanoTime() - started) / 1_000_000;
            log.info("{} {} -> {} ({} ms)", request.getMethod(), request.getRequestURI(),
                    response.getStatus(), millis);
            MDC.remove(CORRELATION_ID_KEY);
            MDC.remove(USER_ID_KEY);
        }
    }

    private static String safeHeader(HttpServletRequest request, String name, Pattern allowed) {
        String value = request.getHeader(name);
        return value != null && allowed.matcher(value).matches() ? value : null;
    }
}
