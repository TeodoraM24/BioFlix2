package bioflix.emailfunction;

import java.time.Duration;
import java.util.Map;

/** Everything comes from environment variables (set by the KEDA ScaledJob). */
public record Config(
        String rabbitHost, int rabbitPort, String rabbitUser, String rabbitPassword,
        String jobsQueue, String resultsQueue,
        String mailHost, int mailPort, String mailUser, String mailPassword, String mailFrom,
        int maxJobs, int sendAttempts, Duration backoff
) {
    public static Config fromEnv(Map<String, String> env) {
        return new Config(
                env.getOrDefault("RABBITMQ_HOST", "localhost"),
                Integer.parseInt(env.getOrDefault("RABBITMQ_PORT", "5672")),
                env.getOrDefault("RABBITMQ_USER", "guest"),
                env.getOrDefault("RABBITMQ_PASSWORD", "guest"),
                env.getOrDefault("JOBS_QUEUE", "notification-service.email-jobs"),
                env.getOrDefault("RESULTS_QUEUE", "notification-service.email-results"),
                env.getOrDefault("MAIL_HOST", "localhost"),
                Integer.parseInt(env.getOrDefault("MAIL_PORT", "1025")),
                env.getOrDefault("MAIL_USER", ""),
                env.getOrDefault("MAIL_PASSWORD", ""),
                env.getOrDefault("MAIL_FROM", "no-reply@bioflix.local"),
                Integer.parseInt(env.getOrDefault("MAX_JOBS", "100")),
                Integer.parseInt(env.getOrDefault("SEND_ATTEMPTS", "3")),
                Duration.ofMillis(Long.parseLong(env.getOrDefault("BACKOFF_MS", "1000"))));
    }
}
