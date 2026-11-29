package bioflix.catalog.security;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.HandlerTypePredicate;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new AdminInterceptor());
    }

    @Override
    public void configurePathMatch(PathMatchConfigurer configurer) {
        // /movies -> /api/v1/movies, only for our controllers (not actuator or springdoc)
        configurer.addPathPrefix("/api/v1",
                HandlerTypePredicate.forBasePackage("bioflix.catalog.controller"));
    }
}
