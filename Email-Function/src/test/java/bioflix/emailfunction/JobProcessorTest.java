package bioflix.emailfunction;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JobProcessorTest {

    private static final UUID JOB = UUID.fromString("11111111-2222-3333-4444-555555555555");

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final List<Duration> pauses = new ArrayList<>();

    @Test
    void parsesAJobWithABase64Attachment() {
        String png = java.util.Base64.getEncoder().encodeToString(new byte[]{(byte) 0x89, 'P', 'N', 'G'});
        EmailJob job = processor(j -> "id").parse(bytes("""
                {"jobId":"%s","to":"anna@example.com","subject":"Dine billetter","body":"Hej",
                 "correlationId":"c-1","extra":"ignored",
                 "attachments":[{"filename":"billet-T-1.png","contentType":"image/png","content":"%s"}]}
                """.formatted(JOB, png)));

        assertThat(job.jobId()).isEqualTo(JOB);
        assertThat(job.attachments()).hasSize(1);
        assertThat(job.attachments().get(0).content()).startsWith((byte) 0x89, (byte) 'P');
    }

    @Test
    void jobWithoutAttachmentsGetsAnEmptyList() {
        EmailJob job = processor(j -> "id").parse(bytes("""
                {"jobId":"%s","to":"anna@example.com","subject":"Velkommen","body":"Hej"}
                """.formatted(JOB)));

        assertThat(job.attachments()).isEmpty();
    }

    @Test
    void unreadableJobsAreInvalid() {
        JobProcessor processor = processor(j -> "id");

        byte[] notJson = bytes("hello");
        byte[] noJobId = bytes("{\"to\":\"a@b.dk\",\"subject\":\"x\"}");
        byte[] noRecipient = bytes("{\"jobId\":\"%s\",\"subject\":\"x\"}".formatted(JOB));

        assertThatThrownBy(() -> processor.parse(notJson)).isInstanceOf(InvalidJobException.class);
        assertThatThrownBy(() -> processor.parse(noJobId)).isInstanceOf(InvalidJobException.class);
        assertThatThrownBy(() -> processor.parse(noRecipient)).isInstanceOf(InvalidJobException.class);
    }

    @Test
    void sentOnFirstAttempt() throws Exception {
        EmailResult result = processor(j -> "<msg@mailpit>").process(job());

        assertThat(result).isEqualTo(EmailResult.sent(JOB, "<msg@mailpit>", 1));
        assertThat(pauses).isEmpty();
    }

    @Test
    void retriesWithGrowingPausesUntilItWorks() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        EmailResult result = processor(j -> {
            if (calls.incrementAndGet() < 3) {
                throw new IllegalStateException("SMTP busy");
            }
            return "<msg@mailpit>";
        }).process(job());

        assertThat(result.status()).isEqualTo("SENT");
        assertThat(result.attempts()).isEqualTo(3);
        assertThat(pauses).containsExactly(Duration.ofMillis(100), Duration.ofMillis(200));
    }

    @Test
    void givesUpAfterAllAttemptsAndReportsTheError() throws Exception {
        EmailResult result = processor(j -> {
            throw new IllegalStateException("outer", new java.io.IOException("Connection refused"));
        }).process(job());

        assertThat(result).isEqualTo(EmailResult.failed(JOB, "Connection refused", 3));
    }

    private JobProcessor processor(Mailer mailer) {
        return new JobProcessor(jsonMapper, mailer, 3, Duration.ofMillis(100), pauses::add);
    }

    private static EmailJob job() {
        return new EmailJob(JOB, "anna@example.com", "Velkommen", "Hej", null, "c-1");
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }
}
