package bioflix.booking.config;

import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Configuration;

/**
 * Turns on Spring's cache abstraction. The cache itself (Caffeine, cache "showtimes", 30 s TTL) is configured
 * in application.yml under spring.cache. Kept out of the main class so @WebMvcTest slices don't need a
 * CacheManager.
 */
@Configuration(proxyBeanMethods = false)
@EnableCaching
public class CacheConfig {
}
