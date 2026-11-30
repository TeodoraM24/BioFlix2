package bioflix.emailfunction;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;
import java.util.UUID;

/** One e-mail from notification-service.email-jobs. Attachment content is base64 in the JSON. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record EmailJob(
        UUID jobId,
        String to,
        String subject,
        String body,
        List<Attachment> attachments,
        String correlationId
) {
    public EmailJob {
        attachments = attachments == null ? List.of() : List.copyOf(attachments);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Attachment(String filename, String contentType, byte[] content) {
    }
}
