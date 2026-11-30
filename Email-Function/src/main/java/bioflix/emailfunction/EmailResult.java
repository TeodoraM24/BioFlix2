package bioflix.emailfunction;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.UUID;

/** Sent to notification-service.email-results after each job. status is SENT or FAILED. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record EmailResult(
        UUID jobId,
        String status,
        String providerMessageId,
        String error,
        int attempts
) {
    public static EmailResult sent(UUID jobId, String providerMessageId, int attempts) {
        return new EmailResult(jobId, "SENT", providerMessageId, null, attempts);
    }

    public static EmailResult failed(UUID jobId, String error, int attempts) {
        return new EmailResult(jobId, "FAILED", null, error, attempts);
    }
}
