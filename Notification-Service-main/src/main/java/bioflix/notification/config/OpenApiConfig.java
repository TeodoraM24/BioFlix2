package bioflix.notification.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI notificationOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("BioFlix Notification Service API")
                        .version("v1")
                        .description("Read-only log of the e-mails and SMS sent to customers. Notifications are only "
                                + "triggered by events on RabbitMQ (cinema.events). X-User-Id and X-User-Role are set "
                                + "by the API gateway after it has validated the token with user-service."));
    }
}
