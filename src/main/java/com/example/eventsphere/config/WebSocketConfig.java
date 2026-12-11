package com.example.eventsphere.config;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;

/**
 * STOMP over plain WebSocket at /ws (compatible with stomp_dart_client). Only active when websocket.enabled=true.
 * In-memory broker (single instance). Clients only RECEIVE: the server publishes.
 */
@Slf4j
@Configuration
@EnableWebSocketMessageBroker
@ConditionalOnProperty(name = "websocket.enabled", havingValue = "true")
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final WebSocketAuthInterceptor authInterceptor;
    private final WebSocketHandshakeInterceptor handshakeInterceptor;
    private final String[] allowedOrigins;
    private final ThreadPoolTaskScheduler heartbeatScheduler;

    public WebSocketConfig(WebSocketAuthInterceptor authInterceptor,
                           WebSocketHandshakeInterceptor handshakeInterceptor,
                           @Value("${websocket.allowed-origins:}") String[] allowedOrigins) {
        this.authInterceptor = authInterceptor;
        this.handshakeInterceptor = handshakeInterceptor;
        this.allowedOrigins = allowedOrigins;

        // Dedicated scheduler for STOMP heartbeats, separate from your @Scheduled jobs.
        this.heartbeatScheduler = new ThreadPoolTaskScheduler();
        this.heartbeatScheduler.setPoolSize(2);
        this.heartbeatScheduler.setThreadNamePrefix("ws-heartbeat-");
        this.heartbeatScheduler.setDaemon(true);
        this.heartbeatScheduler.initialize();
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws")
                .addInterceptors(handshakeInterceptor)
                .setAllowedOriginPatterns(allowedOrigins);
        log.info("WebSocket live updates ENABLED at /ws (STOMP over plain WebSocket)");
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        // Heartbeats 10s/10s so proxies (Heroku router closes idle sockets after 55s) do not drop the connection.
        registry.enableSimpleBroker("/topic")
                .setHeartbeatValue(new long[]{10_000, 10_000})
                .setTaskScheduler(heartbeatScheduler);
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(authInterceptor);
    }

    @Override
    public void configureWebSocketTransport(WebSocketTransportRegistration registration) {
        registration.setMessageSizeLimit(16 * 1024)        // clients only send CONNECT/SUBSCRIBE frames
                .setSendTimeLimit(15_000)                  // drop clients too slow to receive
                .setSendBufferSizeLimit(512 * 1024);
    }

    @PreDestroy
    public void shutdownScheduler() {
        heartbeatScheduler.shutdown();
    }
}