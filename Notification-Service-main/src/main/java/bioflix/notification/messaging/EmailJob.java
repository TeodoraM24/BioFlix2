package bioflix.notification.messaging;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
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
    /** Compared by the bytes' content, not the array reference; toString shows the size, not the bytes. */
    public record Attachment(String filename, String contentType, byte[] content) {

        @Override
        public boolean equals(Object o) {
            return o instanceof Attachment other
                    && Objects.equals(filename, other.filename)
                    && Objects.equals(contentType, other.contentType)
                    && Arrays.equals(content, other.content);
        }

        @Override
        public int hashCode() {
            return 31 * Objects.hash(filename, contentType) + Arrays.hashCode(content);
        }

        @Override
        public String toString() {
            return "Attachment[filename=" + filename + ", contentType=" + contentType + ", "
                    + (content == null ? 0 : content.length) + " bytes]";
        }
    }
}
