package com.booking.engine.platform.service;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Real-Redis fixture for the Lua-script based services: their atomicity lives in the scripts, so a
 * mock can't verify it. Uses REDIS_HOST/REDIS_PORT (default localhost:6379, which CI provides as a
 * service container) and skips the test when no Redis is reachable.
 */
public final class RedisTestSupport {
    private RedisTestSupport() { }

    public static LettuceConnectionFactory connect() {
        String host = System.getenv().getOrDefault("REDIS_HOST", "localhost");
        int port = Integer.parseInt(System.getenv().getOrDefault("REDIS_PORT", "6379"));
        LettuceConnectionFactory factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration(host, port));
        factory.afterPropertiesSet();
        factory.start();
        boolean reachable;
        try (var connection = factory.getConnection()) {
            reachable = "PONG".equals(connection.ping());
        } catch (RuntimeException exception) {
            reachable = false;
        }
        if (!reachable) factory.destroy();
        assumeTrue(reachable, "Redis is not reachable at " + host + ":" + port);
        return factory;
    }

    public static StringRedisTemplate template(LettuceConnectionFactory factory) {
        StringRedisTemplate template = new StringRedisTemplate(factory);
        template.afterPropertiesSet();
        return template;
    }
}
