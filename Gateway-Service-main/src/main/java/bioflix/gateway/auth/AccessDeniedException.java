package bioflix.gateway.auth;

import org.springframework.http.HttpStatusCode;

public class AccessDeniedException extends RuntimeException {

    private final HttpStatusCode status;
    private final String body;

    public AccessDeniedException(HttpStatusCode status, String body) {
        super("user-service answered " + status.value());
        this.status = status;
        this.body = body;
    }

    public HttpStatusCode status() {
        return status;
    }

    public String body() {
        return body;
    }
}
