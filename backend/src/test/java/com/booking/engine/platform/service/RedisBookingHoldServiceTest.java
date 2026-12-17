package com.booking.engine.platform.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * Exercises the slot-hold Lua scripts against a real Redis: overlap detection, the per-user
 * binding of a hold and the atomicity of consume are the double-booking guarantees under test.
 */
class RedisBookingHoldServiceTest {

    private LettuceConnectionFactory factory;
    private StringRedisTemplate redis;
    private RedisBookingHoldService holds;

    private final UUID organizationId = UUID.randomUUID();
    private final UUID staffId = UUID.randomUUID();
    private final UUID user = UUID.randomUUID();
    private final UUID otherUser = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-01-01T08:00:00Z");
    private final Instant startTime = Instant.parse("2026-01-01T10:00:00Z");
    private final Instant endTime = Instant.parse("2026-01-01T10:30:00Z");

    @BeforeEach
    void setUp() {
        factory = RedisTestSupport.connect();
        redis = RedisTestSupport.template(factory);
        holds = new RedisBookingHoldService(redis, 300, Clock.fixed(now, ZoneOffset.UTC));
    }

    @AfterEach
    void tearDown() {
        if (redis != null) {
            var keys = redis.keys("booking:hold:*");
            if (keys != null && !keys.isEmpty()) redis.delete(keys);
        }
        if (factory != null) factory.destroy();
    }

    @Test
    void secondHoldForSameSlotIsRejectedWhileFirstIsActive() {
        holds.create(organizationId, staffId, startTime, endTime, user);

        assertThat(catchStatus(() -> holds.create(organizationId, staffId, startTime, endTime, otherUser)))
                .isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void overlappingButNotIdenticalWindowIsRejected() {
        holds.create(organizationId, staffId, startTime, endTime, user);

        assertThat(catchStatus(() -> holds.create(organizationId, staffId,
                startTime.plusSeconds(900), endTime.plusSeconds(900), otherUser)))
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(catchStatus(() -> holds.create(organizationId, staffId,
                startTime.minusSeconds(900), startTime.plusSeconds(60), otherUser)))
                .isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void adjacentSlotsAndOtherStaffCanBeHeldConcurrently() {
        RedisBookingHoldService.Hold first = holds.create(organizationId, staffId, startTime, endTime, user);
        RedisBookingHoldService.Hold adjacent = holds.create(organizationId, staffId,
                endTime, endTime.plusSeconds(1800), otherUser);
        RedisBookingHoldService.Hold otherStaff = holds.create(organizationId, UUID.randomUUID(),
                startTime, endTime, otherUser);

        assertThat(first.holdToken()).isNotEqualTo(adjacent.holdToken()).isNotEqualTo(otherStaff.holdToken());
    }

    @Test
    void holdExpiresTtlAfterCreationNotAfterTheSlotStart() {
        RedisBookingHoldService.Hold hold = holds.create(organizationId, staffId, startTime, endTime, user);

        assertThat(hold.expiresAt()).isEqualTo(now.plusSeconds(300));
    }

    @Test
    void expiredHoldNoLongerBlocksTheSlot() {
        holds.create(organizationId, staffId, startTime, endTime, user);
        RedisBookingHoldService later = new RedisBookingHoldService(redis, 300,
                Clock.fixed(now.plusSeconds(301), ZoneOffset.UTC));

        assertThat(later.create(organizationId, staffId, startTime, endTime, otherUser)).isNotNull();
    }

    @Test
    void consumeSucceedsOnlyOnceForAValidHold() {
        RedisBookingHoldService.Hold hold = holds.create(organizationId, staffId, startTime, endTime, user);

        assertThat(holds.consume(hold.holdToken(), organizationId, staffId, startTime, endTime, user)).isTrue();
        assertThat(holds.consume(hold.holdToken(), organizationId, staffId, startTime, endTime, user)).isFalse();
    }

    @Test
    void concurrentConsumesOfOneHoldHaveExactlyOneWinner() throws Exception {
        RedisBookingHoldService.Hold hold = holds.create(organizationId, staffId, startTime, endTime, user);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Boolean>> attempts = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                attempts.add(() -> holds.consume(hold.holdToken(), organizationId, staffId, startTime, endTime, user));
            }
            long winners = 0;
            for (Future<Boolean> result : pool.invokeAll(attempts)) {
                if (result.get()) winners++;
            }
            assertThat(winners).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void consumeFailsForUnknownToken() {
        assertThat(holds.consume("not-a-real-token", organizationId, staffId, startTime, endTime, user)).isFalse();
    }

    @Test
    void consumeFailsWhenSlotDetailsOrUserDoNotMatchTheHold() {
        RedisBookingHoldService.Hold hold = holds.create(organizationId, staffId, startTime, endTime, user);

        assertThat(holds.consume(hold.holdToken(), organizationId, UUID.randomUUID(), startTime, endTime, user)).isFalse();
        assertThat(holds.consume(hold.holdToken(), organizationId, staffId, startTime, endTime, otherUser)).isFalse();
        // The mismatched attempts must not have consumed the hold for its rightful owner.
        assertThat(holds.consume(hold.holdToken(), organizationId, staffId, startTime, endTime, user)).isTrue();
    }

    @Test
    void releaseFreesTheSlotForANewHold() {
        RedisBookingHoldService.Hold hold = holds.create(organizationId, staffId, startTime, endTime, user);
        holds.release(hold.holdToken(), user);

        assertThat(holds.create(organizationId, staffId, startTime, endTime, otherUser)).isNotNull();
    }

    @Test
    void releaseByAnotherUserOrUnknownTokenIsANoOp() {
        RedisBookingHoldService.Hold hold = holds.create(organizationId, staffId, startTime, endTime, user);

        holds.release("does-not-exist", user);
        holds.release(hold.holdToken(), otherUser);

        assertThat(holds.consume(hold.holdToken(), organizationId, staffId, startTime, endTime, user)).isTrue();
    }

    private static HttpStatus catchStatus(Runnable action) {
        try {
            action.run();
        } catch (ResponseStatusException exception) {
            return HttpStatus.valueOf(exception.getStatusCode().value());
        }
        throw new AssertionError("Expected ResponseStatusException");
    }
}
