package bioflix.emailfunction;

public interface Mailer {

    /** Sends the e-mail and returns the provider's message id (or null if there is none). */
    String send(EmailJob job) throws Exception;
}
