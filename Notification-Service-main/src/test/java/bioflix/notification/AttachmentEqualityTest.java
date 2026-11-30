package bioflix.notification;

import bioflix.notification.messaging.EmailJob;
import bioflix.notification.service.RenderedMessage;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Attachments hold a byte[]: two attachments are equal when the bytes are, not when the arrays are the same object. */
class AttachmentEqualityTest {

    @Test
    void renderedAttachmentsWithTheSameBytesAreEqual() {
        var a = new RenderedMessage.Attachment("billet.png", "image/png", new byte[]{1, 2, 3});
        var b = new RenderedMessage.Attachment("billet.png", "image/png", new byte[]{1, 2, 3});

        assertThat(a).isEqualTo(b).hasSameHashCodeAs(b);
        assertThat(new RenderedMessage("s", "b", null, List.of(a)))
                .isEqualTo(new RenderedMessage("s", "b", null, List.of(b)));
    }

    @Test
    void renderedAttachmentsDifferWhenAnyFieldDiffers() {
        var a = new RenderedMessage.Attachment("billet.png", "image/png", new byte[]{1, 2, 3});

        assertThat(a).isNotEqualTo(new RenderedMessage.Attachment("billet.png", "image/png", new byte[]{1, 2, 4}))
                .isNotEqualTo(new RenderedMessage.Attachment("andet.png", "image/png", new byte[]{1, 2, 3}))
                .isNotEqualTo(new RenderedMessage.Attachment("billet.png", "image/jpeg", new byte[]{1, 2, 3}))
                .isNotEqualTo(null);
    }

    @Test
    void renderedAttachmentToStringShowsTheSizeNotTheBytes() {
        assertThat(new RenderedMessage.Attachment("billet.png", "image/png", new byte[300]))
                .hasToString("Attachment[filename=billet.png, contentType=image/png, 300 bytes]");
        assertThat(new RenderedMessage.Attachment("tom.png", "image/png", null).toString()).endsWith("0 bytes]");
    }

    @Test
    void jobsWithTheSameAttachmentBytesAreEqual() {
        UUID id = UUID.randomUUID();
        var a = new EmailJob(id, "a@b.dk", "s", "b",
                List.of(new RenderedMessage.Attachment("billet.png", "image/png", new byte[]{9, 8})), "c");
        var b = new EmailJob(id, "a@b.dk", "s", "b",
                List.of(new RenderedMessage.Attachment("billet.png", "image/png", new byte[]{9, 8})), "c");

        assertThat(a).isEqualTo(b).hasSameHashCodeAs(b);
    }
}
