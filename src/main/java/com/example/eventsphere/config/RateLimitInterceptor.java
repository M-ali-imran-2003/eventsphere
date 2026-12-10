package com.example.eventsphere.config;

import com.example.eventsphere.entity.User;
import com.example.eventsphere.service.ClientIpResolver;
import com.example.eventsphere.service.RateLimiter;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Applies RateLimitRules to every /api/** request. Runs after Spring Security, so the logged-in user is known.
 * It writes the 429 response itself (also fine for streaming endpoints) and fails OPEN if Redis is down.
 */
@Slf4j
@Component
public class RateLimitInterceptor implements HandlerInterceptor {

    private final RateLimiter rateLimiter;
    private final ClientIpResolver ipResolver;
    private final ObjectMapper objectMapper;
    private final boolean enabled;
    private final AntPathMatcher matcher = new AntPathMatcher();

    public RateLimitInterceptor(RateLimiter rateLimiter,
                                ClientIpResolver ipResolver,
                                ObjectMapper objectMapper,
                                @Value("${rate-limit.enabled:true}") boolean enabled) {
        this.rateLimiter = rateLimiter;
        this.ipResolver = ipResolver;
        this.objectMapper = objectMapper;
        this.enabled = enabled;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws IOException {
        if (!enabled || "OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true; // CORS preflight is never limited
        }

        String method = request.getMethod();
        String path = request.getRequestURI();
        String ip = null;
        String userId = null;
        boolean userResolved = false;

        for (RateLimitRules.Rule rule : RateLimitRules.ALL) {
            if (!rule.matches(method, path, matcher)) {
                continue;
            }

            String subject;
            if (rule.keyBy() == RateLimitRules.KeyBy.USER) {
                if (!userResolved) {
                    userId = currentUserId();
                    userResolved = true;
                }
                if (userId == null) {
                    continue; // anonymous: user-based rules do not apply
                }
                subject = "user:" + userId;
            } else {
                if (ip == null) {
                    ip = ipResolver.resolve(request);
                }
                subject = "ip:" + ip;
            }

            long retryAfter = rateLimiter.check("rl:" + rule.name() + ":" + subject, rule.limit(), rule.window());
            if (retryAfter > 0) {
                log.warn("Rate limit '{}' exceeded by {} on {} {}", rule.name(), subject, method, path);
                reject(response, path, retryAfter);
                return false;
            }
        }
        return true;
    }

    private String currentUserId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof User user && user.getId() != null) {
            return user.getId().toString();
        }
        return null;
    }

    private void reject(HttpServletResponse response, String path, long retryAfter) throws IOException {
        response.setStatus(429);
        response.setHeader("Retry-After", String.valueOf(retryAfter));
        response.setContentType("application/problem+json");
        response.setCharacterEncoding("UTF-8");

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "about:blank");
        body.put("title", "Too Many Requests");
        body.put("status", 429);
        body.put("detail", "Too many requests. Please try again in " + retryAfter + " second(s).");
        body.put("instance", path);
        objectMapper.writeValue(response.getWriter(), body);
    }
}