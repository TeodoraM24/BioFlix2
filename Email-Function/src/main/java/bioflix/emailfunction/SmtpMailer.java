package bioflix.emailfunction;

import jakarta.activation.DataHandler;
import jakarta.mail.Authenticator;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.PasswordAuthentication;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.util.ByteArrayDataSource;

import java.util.Properties;

/** SMTP: Mailpit locally, Postmark / Amazon SES in production (both speak SMTP). */
public class SmtpMailer implements Mailer {

    private static final String UTF_8 = "UTF-8";

    private final Session session;
    private final String from;

    public SmtpMailer(String host, int port, String username, String password, String from) {
        Properties props = new Properties();
        props.put("mail.smtp.host", host);
        props.put("mail.smtp.port", String.valueOf(port));
        props.put("mail.smtp.connectiontimeout", "5000");
        props.put("mail.smtp.timeout", "10000");
        boolean auth = username != null && !username.isBlank();
        props.put("mail.smtp.auth", String.valueOf(auth));
        if (auth) {
            props.put("mail.smtp.starttls.enable", "true");
        }
        this.session = auth
                ? Session.getInstance(props, new Authenticator() {
                    @Override
                    protected PasswordAuthentication getPasswordAuthentication() {
                        return new PasswordAuthentication(username, password);
                    }
                })
                : Session.getInstance(props);
        this.from = from;
    }

    @Override
    public String send(EmailJob job) throws MessagingException {
        MimeMessage message = new MimeMessage(session);
        message.setFrom(new InternetAddress(from));
        message.setRecipients(Message.RecipientType.TO, InternetAddress.parse(job.to()));
        message.setSubject(job.subject(), UTF_8);
        // Lets the provider / support find the notification row this e-mail belongs to
        message.setHeader("X-BioFlix-Notification-Id", String.valueOf(job.jobId()));

        if (job.attachments().isEmpty()) {
            message.setText(job.body(), UTF_8);
        } else {
            MimeMultipart multipart = new MimeMultipart();
            MimeBodyPart text = new MimeBodyPart();
            text.setText(job.body(), UTF_8);
            multipart.addBodyPart(text);
            for (EmailJob.Attachment attachment : job.attachments()) {
                MimeBodyPart part = new MimeBodyPart();
                part.setDataHandler(new DataHandler(new ByteArrayDataSource(attachment.content(), attachment.contentType())));
                part.setFileName(attachment.filename());
                multipart.addBodyPart(part);
            }
            message.setContent(multipart);
        }
        message.saveChanges();
        Transport.send(message);
        return message.getMessageID();
    }
}
