package com.booking.engine.platform.config;

import com.booking.engine.platform.service.AvailabilityCatalog;
import com.booking.engine.platform.service.OrganizationCatalog;
import com.booking.engine.platform.service.OrganizationServiceCatalog;
import java.time.Duration;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.JacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

// Named after Spring Data Redis's own RedisCacheConfiguration, so that type is referenced fully
// qualified below (importing it would collide with this class's own declaration).
/**
 * Each cache gets a serializer bound to the exact type it stores. The previous generic serializer
 * relied on embedded type ids, which Jackson doesn't write for records (they're final), so every
 * cache hit failed to deserialize and the endpoint answered 500 from the second request on.
 */
@Configuration
public class RedisCacheConfiguration {
    private static final Duration TTL = Duration.ofMinutes(10);
    // New key prefix so entries written by the old serializer (unreadable now) are simply ignored
    // after a deploy instead of failing until they expire.
    private static final String KEY_VERSION = "v2:";

    @Bean
    RedisCacheManager cacheManager(RedisConnectionFactory connectionFactory) {
        ObjectMapper mapper = JsonMapper.builder().build(); // Jackson 3 handles java.time natively
        return RedisCacheManager.builder(connectionFactory)
                .cacheDefaults(org.springframework.data.redis.cache.RedisCacheConfiguration.defaultCacheConfig()
                        .entryTtl(TTL)
                        .computePrefixWith(name -> KEY_VERSION + name + "::"))
                .withCacheConfiguration("organizations",
                        typed(mapper, mapper.constructType(OrganizationCatalog.OrganizationSummary.class)))
                .withCacheConfiguration("organization-services",
                        typed(mapper, mapper.getTypeFactory().constructCollectionType(List.class,
                                OrganizationServiceCatalog.ServiceSummary.class)))
                .withCacheConfiguration("organization-availability",
                        typed(mapper, mapper.getTypeFactory().constructCollectionType(List.class,
                                AvailabilityCatalog.AvailabilitySummary.class)))
                .build();
    }

    static org.springframework.data.redis.cache.RedisCacheConfiguration typed(ObjectMapper mapper, JavaType type) {
        return org.springframework.data.redis.cache.RedisCacheConfiguration.defaultCacheConfig()
                .entryTtl(TTL)
                .computePrefixWith(name -> KEY_VERSION + name + "::")
                .serializeValuesWith(RedisSerializationContext.SerializationPair
                        .fromSerializer(new JacksonJsonRedisSerializer<>(mapper, type)));
    }
}
