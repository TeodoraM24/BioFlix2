package bioflix.emailfunction;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Attachments hold a byte[]: two attachments are equal when the bytes are, not when the arrays are the same object. */
class EmailJobTest {

    @Test
    void attachmentsWithTheSameBytesAreEqual() {
        var a = new EmailJob.Attachment("billet.png", "image/png", new byte[]{1, 2, 3});
        var b = new EmailJob.Attachment("billet.png", "image/png", new byte[]{1, 2, 3});
        UUID id = UUID.randomUUID();

        assertThat(a).isEqualTo(b).hasSameHashCodeAs(b);
        assertThat(new EmailJob(id, "a@b.dk", "s", "b", List.of(a), "c"))
                .isEqualTo(new EmailJob(id, "a@b.dk", "s", "b", List.of(b), "c"));
    }

    @Test
    void attachmentsDifferWhenAnyFieldDiffers() {
        var a = new EmailJob.Attachment("billet.png", "image/png", new byte[]{1, 2, 3});

        assertThat(a).isNotEqualTo(new EmailJob.Attachment("billet.png", "image/png", new byte[]{1, 2, 4}))
                .isNotEqualTo(new EmailJob.Attachment("andet.png", "image/png", new byte[]{1, 2, 3}))
                .isNotEqualTo(new EmailJob.Attachment("billet.png", "image/jpeg", new byte[]{1, 2, 3}))
                .isNotEqualTo("billet.png");
    }

    @Test
    void toStringShowsTheSizeNotTheBytes() {
        assertThat(new EmailJob.Attachment("billet.png", "image/png", new byte[300]))
                .hasToString("Attachment[filename=billet.png, contentType=image/png, 300 bytes]");
        assertThat(new EmailJob.Attachment("tom.png", "image/png", null).toString()).endsWith("0 bytes]");
    }
}
