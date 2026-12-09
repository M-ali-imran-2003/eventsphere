package com.example.eventsphere.service;

import com.example.eventsphere.repository.DeviceTokenRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
@RequiredArgsConstructor
public class DeviceTokenService {

    private static final String DEFAULT_PLATFORM = "ANDROID";
    private static final String TEST_KEY_PREFIX = "rl:push-test:";
    private static final Duration TEST_COOLDOWN = Duration.ofSeconds(10);

    private final DeviceTokenRepository deviceTokenRepository;
    private final StringRedisTemplate redis;

    /** Upsert by token. If the token belonged to another user it is moved to this user. */
    public void register(UUID userId, String token, String platform) {
        String cleanToken = token.trim();
        String cleanPlatform = (platform == null || platform.isBlank())
                ? DEFAULT_PLATFORM
                : platform.trim().toUpperCase(Locale.ROOT);

        deviceTokenRepository.upsert(UUID.randomUUID(), userId, cleanToken, cleanPlatform, LocalDateTime.now());
        log.info("Device token registered for user {} (platform={}, token=...{})", userId, cleanPlatform, tail(cleanToken));
    }

    /** Idempotent: removing a token that is not there (or belongs to someone else) is not an error. */
    public void remove(UUID userId, String token) {
        String cleanToken = token.trim();
        int deleted = deviceTokenRepository.deleteByUserIdAndToken(userId, cleanToken);
        log.info("Device token removal for user {}: {} row(s) deleted (token=...{})", userId, deleted, tail(cleanToken));
    }

    /**
     * Rate limit for the test endpoint: once per 10 seconds per user.
     * @return 0 if allowed, otherwise the number of seconds the caller must wait.
     * If Redis is down we allow the request (same policy as ChatRateLimiter).
     */
    public long acquireTestSlot(UUID userId) {
        String key = TEST_KEY_PREFIX + userId;
        try {
            Boolean acquired = redis.opsForValue().setIfAbsent(key, "1", TEST_COOLDOWN);
            if (Boolean.TRUE.equals(acquired)) {
                return 0;
            }
            Long ttl = redis.getExpire(key, TimeUnit.SECONDS);
            return (ttl == null || ttl <= 0) ? 1 : ttl;
        } catch (Exception e) {
            log.warn("Test-push rate limiter unavailable, allowing request: {}", e.getMessage());
            return 0;
        }
    }

    private String tail(String token) {
        return token.length() <= 6 ? token : token.substring(token.length() - 6);
    }
}