package com.example.eventsphere.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Duration;

@Slf4j
@Service
public class OtpService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final int MAX_WRONG_ATTEMPTS = 5;
    private static final String ATTEMPTS_PREFIX = "otp-attempts:";

    private final StringRedisTemplate redisTemplate;
    private final int otpExpirationMinutes;

    @Autowired
    public OtpService(StringRedisTemplate redisTemplate, @Value("${otp.expiration.minutes}") int otpExpirationMinutes) {
        this.redisTemplate = redisTemplate;
        this.otpExpirationMinutes = otpExpirationMinutes;
    }

    // 1. Generate a 6-digit code (cryptographically secure) and save it to Redis
    public String generateAndSaveOtp(String email) {
        String otp = String.format("%06d", SECURE_RANDOM.nextInt(1_000_000));

        redisTemplate.opsForValue().set(email, otp, Duration.ofMinutes(otpExpirationMinutes));
        redisTemplate.delete(ATTEMPTS_PREFIX + email); // a new code starts with a fresh attempt counter

        log.info("Generated new OTP for {}, expires in {} minutes", email, otpExpirationMinutes);
        return otp;
    }

    // 2. Verify the code the user typed in. After 5 wrong guesses the code is destroyed.
    public boolean verifyOtp(String email, String inputOtp) {
        String savedOtp = redisTemplate.opsForValue().get(email);

        if (savedOtp != null && savedOtp.equals(inputOtp)) {
            redisTemplate.delete(email);
            redisTemplate.delete(ATTEMPTS_PREFIX + email);
            log.info("OTP successfully verified and deleted for {}", email);
            return true;
        }

        if (savedOtp != null) {
            // A code exists and the guess was wrong: count it.
            String attemptsKey = ATTEMPTS_PREFIX + email;
            Long attempts = redisTemplate.opsForValue().increment(attemptsKey);
            if (attempts != null && attempts == 1L) {
                redisTemplate.expire(attemptsKey, Duration.ofMinutes(otpExpirationMinutes));
            }
            if (attempts != null && attempts >= MAX_WRONG_ATTEMPTS) {
                redisTemplate.delete(email);
                redisTemplate.delete(attemptsKey);
                log.warn("OTP for {} destroyed after {} wrong attempts", email, MAX_WRONG_ATTEMPTS);
                throw new RuntimeException("Too many incorrect attempts. Please request a new code.");
            }
        }

        log.warn("Invalid or expired OTP attempt for {}", email);
        return false;
    }
}