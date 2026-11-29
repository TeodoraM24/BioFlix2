package bioflix.catalog.config;

import bioflix.catalog.security.AdminOnly;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI catalogOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("BioFlix Catalog Service API")
                        .version("v1")
                        .description("Movies, halls and showtimes. Read endpoints are public. "
                                + "Admin endpoints need the X-User-Id and X-User-Role headers "
                                + "that the API gateway sets after validating the token."))
                .components(new Components()
                        .addSecuritySchemes("userId", new SecurityScheme()
                                .type(SecurityScheme.Type.APIKEY)
                                .in(SecurityScheme.In.HEADER)
                                .name("X-User-Id"))
                        .addSecuritySchemes("userRole", new SecurityScheme()
                                .type(SecurityScheme.Type.APIKEY)
                                .in(SecurityScheme.In.HEADER)
                                .name("X-User-Role")));
    }

    /** Marks every @AdminOnly endpoint with the two headers and its 401/403 responses. */
    @Bean
    public OperationCustomizer adminOnlyCustomizer() {
        return (operation, handlerMethod) -> {
            boolean admin = handlerMethod.hasMethodAnnotation(AdminOnly.class)
                    || handlerMethod.getBeanType().isAnnotationPresent(AdminOnly.class);
            if (admin) {
                operation.addSecurityItem(new SecurityRequirement().addList("userId").addList("userRole"));
                operation.getResponses().addApiResponse("401",
                        new ApiResponse().description("Missing or invalid X-User-Id"));
                operation.getResponses().addApiResponse("403",
                        new ApiResponse().description("X-User-Role is not ADMIN"));
            }
            return operation;
        };
    }
}
