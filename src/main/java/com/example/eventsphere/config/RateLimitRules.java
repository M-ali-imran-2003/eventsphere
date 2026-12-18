package com.example.eventsphere.config;

import org.springframework.util.AntPathMatcher;

import java.time.Duration;
import java.util.List;

/** The whole rate-limit policy in one place. Change a number here to tune a limit. */
public final class RateLimitRules {

    /** IP = anyone (public routes). USER = logged-in user id; the rule is skipped for anonymous requests. */
    public enum KeyBy { IP, USER }

    public record Rule(String name, String method, List<String> patterns, KeyBy keyBy, int limit, Duration window) {

        public boolean matches(String requestMethod, String path, AntPathMatcher matcher) {
            if (method != null && !method.equalsIgnoreCase(requestMethod)) {
                return false;
            }
            for (String pattern : patterns) {
                if (matcher.match(pattern, path)) {
                    return true;
                }
            }
            return false;
        }
    }

    private static final Duration MINUTE = Duration.ofMinutes(1);
    private static final Duration TEN_MINUTES = Duration.ofMinutes(10);
    private static final Duration HOUR = Duration.ofHours(1);

    public static final List<Rule> ALL = List.of(

            // ---------- Authentication (by IP) ----------
            rule("auth-login", "POST", KeyBy.IP, 10, MINUTE, "/api/auth/login", "/api/auth/admin/login"),
            rule("auth-otp-verify", "POST", KeyBy.IP, 10, MINUTE, "/api/auth/signup/verify", "/api/auth/forgot-password/verify"),
            rule("auth-otp-send", "POST", KeyBy.IP, 5, TEN_MINUTES, "/api/auth/signup/initiate", "/api/auth/forgot-password/initiate"),
            rule("auth-finish", "POST", KeyBy.IP, 10, MINUTE, "/api/auth/signup/complete", "/api/auth/forgot-password/reset"),
            rule("auth-refresh", "POST", KeyBy.IP, 30, MINUTE, "/api/auth/refresh"),

            // ---------- Public (by IP). The chatbot keeps its own ChatRateLimiter. ----------
            rule("public-checkout", "POST", KeyBy.IP, 20, MINUTE, "/api/public/checkout/*"),
            rule("public-promo", "GET", KeyBy.IP, 20, MINUTE, "/api/public/discount-code/validate/*"),
            rule("public-ticket-recover", "POST", KeyBy.IP, 5, TEN_MINUTES, "/api/public/tickets/recover/*"),
            rule("public-read", "GET", KeyBy.IP, 300, MINUTE, "/api/public/event/*", "/api/public/get-published-events"),
            rule("public-chat-poll", "GET", KeyBy.IP, 120, MINUTE, "/api/public/event/chat/**"),

            // ---------- Logged-in users (by user id) ----------
            rule("org-email-blast", "POST", KeyBy.USER, 10, HOUR,
                    "/api/event/send-broadcast-email/*", "/api/event/send-custom-email/*"),
            rule("uploads", null, KeyBy.USER, 30, MINUTE,
                    "/api/event/update-event/*", "/api/event/add-sub-event/*", "/api/event/update-sub-event/*/*",
                    "/api/event/add-sponsor/*", "/api/users/update-profile", "/api/users/add-admin",
                    "/api/organization/create-organization", "/api/organization/update-organization/*"),
            rule("scan-ticket", "POST", KeyBy.USER, 120, MINUTE, "/api/event/scan-ticket/*"),
            rule("predictions", "GET", KeyBy.USER, 20, MINUTE,
                    "/api/predictions/**", "/api/analytics/events/*/demand-forecast"),
            rule("device-token", null, KeyBy.USER, 30, MINUTE, "/api/users/device-token/**"),
            rule("ticket-transfer", "POST", KeyBy.USER, 10, MINUTE, "/api/attendee/tickets/transfer-ticket/*"),

            rule("public-checkout-status", "GET", KeyBy.IP, 60, MINUTE, "/api/public/checkout/status"),

            // ---------- Safety net for every logged-in user ----------
            rule("api-default", null, KeyBy.USER, 300, MINUTE, "/api/**")
    );

    private static Rule rule(String name, String method, KeyBy keyBy, int limit, Duration window, String... patterns) {
        return new Rule(name, method, List.of(patterns), keyBy, limit, window);
    }

    private RateLimitRules() {
    }
}