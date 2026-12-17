package com.booking.engine.platform.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Atomic Redis slot holds. Every hold for a staff member lives in one hash, so creating a hold can
 * reject any overlapping window (not only an identical one) inside a single Lua script. Each hold
 * is bound to the user who created it, and create/consume/release are each one atomic script, so
 * two concurrent requests can never both win the same hold. Unconfirmed holds expire after the TTL.
 */
@Service
public class RedisBookingHoldService {
    private static final String STAFF_PREFIX = "booking:hold:staff:";
    private static final String TOKEN_PREFIX = "booking:hold:token:";
    private static final RedisScript<Long> CREATE = script("redis/hold-create.lua");
    private static final RedisScript<Long> CONSUME = script("redis/hold-consume.lua");
    private static final RedisScript<Long> RELEASE = script("redis/hold-release.lua");

    private final StringRedisTemplate redis;
    private final Duration ttl;
    private final Clock clock;

    @Autowired
    public RedisBookingHoldService(StringRedisTemplate redis,
            @Value("${app.redis.booking-hold-ttl-seconds:300}") long ttlSeconds) {
        this(redis, ttlSeconds, Clock.systemUTC());
    }

    RedisBookingHoldService(StringRedisTemplate redis, long ttlSeconds, Clock clock) {
        this.redis = redis;
        this.ttl = Duration.ofSeconds(ttlSeconds);
        this.clock = clock;
    }

    public Hold create(UUID organizationId, UUID staffId, Instant startTime, Instant endTime, UUID userId) {
        String token = UUID.randomUUID().toString();
        Instant now = clock.instant();
        Long acquired = redis.execute(CREATE, List.of(staffKey(organizationId, staffId), TOKEN_PREFIX + token),
                token,
                String.valueOf(startTime.toEpochMilli()),
                String.valueOf(endTime.toEpochMilli()),
                String.valueOf(now.toEpochMilli()),
                String.valueOf(ttl.toMillis()),
                tokenValue(organizationId, staffId, startTime, endTime, userId));
        if (!Long.valueOf(1).equals(acquired)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This time slot is already held or booked");
        }
        return new Hold(token, now.plus(ttl));
    }

    /** Frees a hold early. Only the user who created the hold can release it. */
    public void release(String token, UUID userId) {
        String tokenKey = TOKEN_PREFIX + token;
        String value = redis.opsForValue().get(tokenKey);
        if (value == null) return;
        String[] parts = value.split(":");
        if (parts.length != 5 || !parts[4].equals(userId.toString())) return;
        redis.execute(RELEASE, List.of(tokenKey, STAFF_PREFIX + parts[0] + ':' + parts[1]), token, value);
    }

    /**
     * Burns a hold when the slot is turned into a real booking. Returns {@code true} only if
     * {@code token} still holds exactly this organization/staff/time slot and was created by
     * {@code userId}; anything else returns {@code false} and leaves the hold untouched.
     */
    public boolean consume(String token, UUID organizationId, UUID staffId, Instant startTime, Instant endTime,
            UUID userId) {
        Long consumed = redis.execute(CONSUME, List.of(TOKEN_PREFIX + token, staffKey(organizationId, staffId)),
                token, tokenValue(organizationId, staffId, startTime, endTime, userId));
        return Long.valueOf(1).equals(consumed);
    }

    private static String staffKey(UUID organizationId, UUID staffId) {
        return STAFF_PREFIX + organizationId + ':' + staffId;
    }

    private static String tokenValue(UUID organizationId, UUID staffId, Instant startTime, Instant endTime,
            UUID userId) {
        return organizationId + ":" + staffId + ':' + startTime.toEpochMilli() + ':' + endTime.toEpochMilli()
                + ':' + userId;
    }

    private static RedisScript<Long> script(String path) {
        return RedisScript.of(new ClassPathResource(path), Long.class);
    }

    public record Hold(String holdToken, Instant expiresAt) { }
}
