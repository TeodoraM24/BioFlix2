package bioflix.emailfunction;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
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

    /** Compared by the bytes' content, not the array reference; toString shows the size, not the bytes. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Attachment(String filename, String contentType, byte[] content) {

        @Override
        public boolean equals(Object o) {
            return o instanceof Attachment(String otherName, String otherType, byte[] otherContent)
                    && Objects.equals(filename, otherName)
                    && Objects.equals(contentType, otherType)
                    && Arrays.equals(content, otherContent);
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
