package bioflix.notification.messaging;

import java.util.List;
import java.util.UUID;

/**
 * Message on notification-service.email-jobs, consumed by the serverless e-mail function.
 * jobId is the notifications row id; the function sends it back in its EmailResult.
 * Attachment content is base64 in JSON (Jackson does that for byte[]).
 */
public record EmailJob(
        UUID jobId,
        String to,
        String subject,
        String body,
        List<Attachment> attachments,
        String correlationId
) {
    public record Attachment(String filename, String contentType, byte[] content) {
    }
}
