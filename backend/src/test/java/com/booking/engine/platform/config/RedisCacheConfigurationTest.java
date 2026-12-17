package com.booking.engine.platform.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.booking.engine.platform.service.AvailabilityCatalog;
import com.booking.engine.platform.service.OrganizationCatalog;
import com.booking.engine.platform.service.OrganizationServiceCatalog;
import com.booking.engine.platform.service.RedisTestSupport;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.cache.Cache;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;

/** Cache hits must read back what was written — the old generic serializer failed on records. */
class RedisCacheConfigurationTest {
    private LettuceConnectionFactory factory;
    private RedisCacheManager cacheManager;
    private final UUID key = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        factory = RedisTestSupport.connect();
        cacheManager = new RedisCacheConfiguration().cacheManager(factory);
        cacheManager.afterPropertiesSet();
    }

    @AfterEach
    void tearDown() {
        if (cacheManager != null) {
            for (String name : List.of("organizations", "organization-services", "organization-availability")) {
                cacheManager.getCache(name).evict(key);
            }
        }
        if (factory != null) factory.destroy();
    }

    @Test
    void everyCachedTypeRoundTrips() {
        var organization = new OrganizationCatalog.OrganizationSummary(key, "Salon", "Europe/Dublin");
        var services = List.of(new OrganizationServiceCatalog.ServiceSummary(UUID.randomUUID(), "Cut", 30, new BigDecimal("25.50")));
        var availability = List.of(new AvailabilityCatalog.AvailabilitySummary(UUID.randomUUID(), UUID.randomUUID(),
                DayOfWeek.MONDAY, LocalTime.of(9, 0), LocalTime.of(17, 30)));

        assertThat(roundTrip("organizations", organization)).isEqualTo(organization);
        assertThat(roundTrip("organization-services", services)).isEqualTo(services);
        assertThat(roundTrip("organization-availability", availability)).isEqualTo(availability);
    }

    private Object roundTrip(String cacheName, Object value) {
        Cache cache = cacheManager.getCache(cacheName);
        cache.put(key, value);
        // Lettuce may apply the write on another connection a moment later; wait briefly for it.
        for (int attempt = 0; attempt < 50; attempt++) {
            Cache.ValueWrapper hit = cache.get(key);
            if (hit != null) return hit.get();
            try {
                Thread.sleep(20);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        throw new AssertionError("value was never written to " + cacheName);
    }
}
