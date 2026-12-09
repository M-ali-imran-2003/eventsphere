package com.example.eventsphere.service;

import com.example.eventsphere.exception.RateLimitExceededException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Reusable fixed-window rate limiter on Redis (generalised from ChatRateLimiter).
 * Fails OPEN: if Redis is unavailable the request is allowed (same policy as ChatRateLimiter).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RateLimiter {

    private final StringRedisTemplate redis;

    /** Throws RateLimitExceededException (-> HTTP 429 with Retry-After) when the limit is exceeded. */
    public void enforce(String key, int limit, Duration window) {
        long retryAfter = check(key, limit, window);
        if (retryAfter > 0) {
            throw new RateLimitExceededException(
                    "Too many requests. Please try again in " + retryAfter + " second(s).", retryAfter);
        }
    }

    /** @return 0 if the request is allowed, otherwise the seconds until the window resets. */
    public long check(String key, int limit, Duration window) {
        try {
            Long count = redis.opsForValue().increment(key);
            if (count == null) {
                return 0;
            }
            Long ttl = redis.getExpire(key, TimeUnit.SECONDS);
            // Also repairs a key that somehow lost its expiry (e.g. app died between INCR and EXPIRE).
            if (count == 1L || ttl == null || ttl < 0) {
                redis.expire(key, window);
                ttl = window.toSeconds();
            }
            if (count <= limit) {
                return 0;
            }
            return Math.max(1, ttl);
        } catch (Exception e) {
            log.warn("Rate limiter unavailable, allowing request: {}", e.getMessage());
            return 0;
        }
    }
}