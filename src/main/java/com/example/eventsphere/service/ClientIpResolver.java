package com.example.eventsphere.service;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Finds the real client IP behind your reverse proxy.
 * Each trusted proxy APPENDS the address it received the request from at the END of X-Forwarded-For,
 * so with N trusted proxies the real client is the N-th entry from the end (the first entries can be faked).
 * hops=1 behaves exactly like ChatRateLimiter; hops=0 ignores the header (app exposed directly).
 */
@Component
public class ClientIpResolver {

    private final int trustedProxyHops;

    public ClientIpResolver(@Value("${rate-limit.trusted-proxy-hops:1}") int trustedProxyHops) {
        this.trustedProxyHops = Math.max(0, trustedProxyHops);
    }

    public String resolve(HttpServletRequest request) {
        if (trustedProxyHops > 0) {
            String forwarded = request.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                String[] parts = forwarded.split(",");
                int index = Math.max(0, parts.length - trustedProxyHops);
                return parts[index].trim();
            }
        }
        return request.getRemoteAddr();
    }
}