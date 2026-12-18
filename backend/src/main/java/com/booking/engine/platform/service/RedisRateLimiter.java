package com.booking.engine.platform.service;

import java.time.Duration;
import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** Generic fixed-window request counter. The increment and its expiry are set atomically in one
 * Lua script, so a failure between the two can never leave a counter that never expires. */
@Component
public class RedisRateLimiter {
    private static final RedisScript<Long> INCREMENT =
            RedisScript.of(new ClassPathResource("redis/rate-limit.lua"), Long.class);

    private final StringRedisTemplate redis;

    public RedisRateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /**
     * Increments the counter for {@code key} and throws 429 once {@code maxAttempts} is exceeded
     * within {@code window}. The window resets once the counter expires.
     */
    public void enforce(String key, long maxAttempts, Duration window, String message) {
        Long attempts = redis.execute(INCREMENT, List.of(key), String.valueOf(window.toMillis()));
        if (attempts != null && attempts > maxAttempts) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, message);
        }
    }
}
