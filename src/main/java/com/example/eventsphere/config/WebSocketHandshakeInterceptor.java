package com.example.eventsphere.config;

import com.example.eventsphere.service.ClientIpResolver;
import com.example.eventsphere.service.RateLimiter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.time.Duration;
import java.util.Map;

/**
 * HTTP-level protection of the /ws handshake: connection attempts are rate limited per IP.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "websocket.enabled", havingValue = "true")
public class WebSocketHandshakeInterceptor implements HandshakeInterceptor {

    private static final int MAX_CONNECTS_PER_MINUTE = 20;

    private final RateLimiter rateLimiter;
    private final ClientIpResolver ipResolver;
    private final boolean rateLimitEnabled;

    public WebSocketHandshakeInterceptor(RateLimiter rateLimiter,
                                         ClientIpResolver ipResolver,
                                         @Value("${rate-limit.enabled:true}") boolean rateLimitEnabled) {
        this.rateLimiter = rateLimiter;
        this.ipResolver = ipResolver;
        this.rateLimitEnabled = rateLimitEnabled;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        if (!rateLimitEnabled || !(request instanceof ServletServerHttpRequest servletRequest)) {
            return true;
        }
        String ip = ipResolver.resolve(servletRequest.getServletRequest());
        long retryAfter = rateLimiter.check("rl:ws-connect:ip:" + ip, MAX_CONNECTS_PER_MINUTE, Duration.ofMinutes(1));
        if (retryAfter > 0) {
            log.warn("Rate limit 'ws-connect' exceeded by ip:{}", ip);
            response.setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
            response.getHeaders().set("Retry-After", String.valueOf(retryAfter));
            return false;
        }
        return true; // authentication happens at STOMP CONNECT
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) {
        // nothing to do
    }
}