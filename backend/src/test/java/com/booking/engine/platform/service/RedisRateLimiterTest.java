package com.booking.engine.platform.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class RedisRateLimiterTest {

    private LettuceConnectionFactory factory;
    private StringRedisTemplate redis;
    private RedisRateLimiter rateLimiter;
    private final String key = "rate-limit:test:" + UUID.randomUUID();

    @BeforeEach
    void setUp() {
        factory = RedisTestSupport.connect();
        redis = RedisTestSupport.template(factory);
        rateLimiter = new RedisRateLimiter(redis);
    }

    @AfterEach
    void tearDown() {
        if (redis != null) redis.delete(key);
        if (factory != null) factory.destroy();
    }

    @Test
    void allowsRequestsUpToTheLimit() {
        for (int i = 0; i < 5; i++) {
            rateLimiter.enforce(key, 5, Duration.ofSeconds(60), "too many requests");
        }
        assertThat(redis.opsForValue().get(key)).isEqualTo("5");
    }

    @Test
    void rejectsOnceTheLimitIsExceeded() {
        for (int i = 0; i < 5; i++) {
            rateLimiter.enforce(key, 5, Duration.ofSeconds(60), "too many requests");
        }

        assertThatThrownBy(() -> rateLimiter.enforce(key, 5, Duration.ofSeconds(60), "too many requests"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(exception -> assertThat(((ResponseStatusException) exception).getStatusCode())
                        .isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
    }

    @Test
    void counterAlwaysCarriesAnExpiry() {
        rateLimiter.enforce(key, 5, Duration.ofSeconds(60), "too many requests");
        assertThat(redis.getExpire(key)).isBetween(1L, 60L);
    }

    @Test
    void counterLeftWithoutAnExpiryGetsOneOnTheNextRequest() {
        // Simulates a counter left behind by the old INCR-then-EXPIRE code after a failed EXPIRE.
        redis.opsForValue().set(key, "3");

        rateLimiter.enforce(key, 5, Duration.ofSeconds(60), "too many requests");

        assertThat(redis.getExpire(key)).isBetween(1L, 60L);
    }
}
