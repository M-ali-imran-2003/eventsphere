package com.example.eventsphere.service;

import com.example.eventsphere.exception.RateLimitExceededException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Locale;

/**
 * Brute-force protection that needs the request BODY (username / email), which the generic
 * interceptor cannot see: failed-login lockout and "OTP email" send limits.
 * The failed-login key is IP + username, so a stranger cannot lock a real user out from another IP.
 */
@Component
@RequiredArgsConstructor
public class AuthAbuseGuard {

    private static final int MAX_LOGIN_FAILURES = 5;
    private static final Duration LOGIN_FAILURE_WINDOW = Duration.ofMinutes(15);
    private static final int MAX_OTP_SENDS = 3;
    private static final Duration OTP_SEND_WINDOW = Duration.ofMinutes(10);

    private final RateLimiter rateLimiter;
    private final ClientIpResolver ipResolver;

    /** Call BEFORE checking the password. Throws RateLimitExceededException (HTTP 429) while locked. */
    public void assertLoginAllowed(HttpServletRequest request, String identifier) {
        long wait = rateLimiter.blockedFor(loginKey(request, identifier), MAX_LOGIN_FAILURES);
        if (wait > 0) {
            throw new RateLimitExceededException(
                    "Too many failed login attempts. Please try again in " + wait + " second(s).", wait);
        }
    }

    public void recordLoginFailure(HttpServletRequest request, String identifier) {
        rateLimiter.recordFailure(loginKey(request, identifier), LOGIN_FAILURE_WINDOW);
    }

    public void recordLoginSuccess(HttpServletRequest request, String identifier) {
        rateLimiter.clear(loginKey(request, identifier));
    }

    /** Every OTP request sends an email: cap it per address (stops email bombing and OTP re-rolling). */
    public void enforceOtpSendLimit(String email) {
        if (email == null || email.isBlank()) {
            return;
        }
        rateLimiter.enforce("rl:otp-send:" + normalize(email), MAX_OTP_SENDS, OTP_SEND_WINDOW);
    }

    private String loginKey(HttpServletRequest request, String identifier) {
        return "rl:login-fail:" + ipResolver.resolve(request) + ":" + normalize(identifier);
    }

    private String normalize(String value) {
        String clean = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        return clean.length() > 100 ? clean.substring(0, 100) : clean;
    }
}