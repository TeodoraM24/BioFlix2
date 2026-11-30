package bioflix.notification.service;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * A notification ready to send.
 *
 * @param smsText short text for SMS, or null if this notification is e-mail only
 */
public record RenderedMessage(
        String subject,
        String body,
        String smsText,
        List<Attachment> attachments
) {
    public RenderedMessage {
        attachments = attachments == null ? List.of() : List.copyOf(attachments);
    }

    public static RenderedMessage email(String subject, String body) {
        return new RenderedMessage(subject, body, null, List.of());
    }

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
