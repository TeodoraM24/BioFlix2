package bioflix.catalog.security;

import bioflix.catalog.exception.ForbiddenException;
import bioflix.catalog.exception.UnauthorizedException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.UUID;

/**
 * The API gateway validates the token and sets X-User-Id and X-User-Role. Catalog never sees the token itself,
 * but it still refuses admin endpoints unless the headers say the caller is an admin.
 */
public class AdminInterceptor implements HandlerInterceptor {

    public static final String USER_ID = "X-User-Id";
    public static final String USER_ROLE = "X-User-Role";

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod method) || !isAdminOnly(method)) {
            return true;
        }
        requireUserId(request.getHeader(USER_ID));
        if (!"ADMIN".equalsIgnoreCase(request.getHeader(USER_ROLE))) {
            throw new ForbiddenException("Only admins can change the catalog");
        }
        return true;
    }

    private static boolean isAdminOnly(HandlerMethod method) {
        return method.hasMethodAnnotation(AdminOnly.class)
                || AnnotatedElementUtils.hasAnnotation(method.getBeanType(), AdminOnly.class);
    }

    private static void requireUserId(String value) {
        if (value == null || value.isBlank()) {
            throw new UnauthorizedException("Missing header " + USER_ID + " (should be set by the API gateway)");
        }
        try {
            UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            throw new UnauthorizedException("Invalid " + USER_ID + " header");
        }
    }
}