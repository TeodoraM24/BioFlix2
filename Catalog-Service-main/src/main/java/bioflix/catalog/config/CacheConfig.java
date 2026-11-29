package bioflix.catalog.config;

import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Configuration;

/** Kept in its own class so the @WebMvcTest slices do not try to set up caching. */
@Configuration
@EnableCaching
public class CacheConfig { }