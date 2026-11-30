package bioflix.notification.messaging;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.UUID;

/** Message on notification-service.email-results, sent by the e-mail function after each job. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record EmailResult(
        UUID jobId,
        String status,
        String providerMessageId,
        String error,
        Integer attempts
) {
    public boolean sent() {
        return "SENT".equals(status);
    }
}
