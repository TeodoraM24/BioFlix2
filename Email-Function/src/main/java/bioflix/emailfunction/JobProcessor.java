package bioflix.emailfunction;

import jakarta.mail.MessagingException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;

/** Turns one job message into an e-mail and a result. A job that cannot be read throws InvalidJobException. */
public class JobProcessor {

    private static final Logger log = LoggerFactory.getLogger(JobProcessor.class);

    public interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    private final JsonMapper jsonMapper;
    private final Mailer mailer;
    private final int maxAttempts;
    private final Duration backoff;
    private final Sleeper sleeper;

    public JobProcessor(JsonMapper jsonMapper, Mailer mailer, int maxAttempts, Duration backoff, Sleeper sleeper) {
        this.jsonMapper = jsonMapper;
        this.mailer = mailer;
        this.maxAttempts = maxAttempts;
        this.backoff = backoff;
        this.sleeper = sleeper;
    }

    public EmailJob parse(byte[] body) {
        EmailJob job;
        try {
            job = jsonMapper.readValue(body, EmailJob.class);
        } catch (JacksonException ex) {
            throw new InvalidJobException("Not a valid e-mail job: " + ex.getOriginalMessage(), ex);
        }
        if (job == null || job.jobId() == null || isBlank(job.to()) || isBlank(job.subject())) {
            throw new InvalidJobException("E-mail job needs jobId, to and subject");
        }
        return job;
    }

    /** Tries to send up to maxAttempts times with a growing pause (backoff, 2x backoff, ...). */
    public EmailResult process(EmailJob job) throws InterruptedException {
        String lastError = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                String providerMessageId = mailer.send(job);
                log.info("Sent job {} to {} (attempt {}, correlationId {})", job.jobId(), job.to(), attempt,
                        job.correlationId());
                return EmailResult.sent(job.jobId(), providerMessageId, attempt);
            } catch (MessagingException | RuntimeException ex) {
                lastError = describe(ex);
                log.warn("Attempt {}/{} for job {} failed: {}", attempt, maxAttempts, job.jobId(), lastError);
                if (attempt < maxAttempts) {
                    sleeper.sleep(backoff.multipliedBy(1L << (attempt - 1)));
                }
            }
        }
        return EmailResult.failed(job.jobId(), lastError, maxAttempts);
    }

    private static String describe(Throwable ex) {
        Throwable root = ex;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String message = root.getMessage() == null ? root.getClass().getSimpleName() : root.getMessage();
        return message.length() > 1000 ? message.substring(0, 1000) : message;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
