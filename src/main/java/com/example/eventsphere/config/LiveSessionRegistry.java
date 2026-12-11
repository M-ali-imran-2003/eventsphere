package com.example.eventsphere.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Remembers which open WebSocket session belongs to which user, so a session can be closed when that
 * user loses access. Entries are removed automatically when a socket closes.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "websocket.enabled", havingValue = "true")
public class LiveSessionRegistry {

    private final Map<String, WebSocketSession> sessionsById = new ConcurrentHashMap<>();
    private final Map<String, UUID> userBySession = new ConcurrentHashMap<>();

    public void sessionOpened(WebSocketSession session) {
        sessionsById.put(session.getId(), session);
    }

    public void sessionClosed(String sessionId) {
        sessionsById.remove(sessionId);
        userBySession.remove(sessionId);
    }

    /** Called at STOMP CONNECT, once the token is validated. */
    public void bindUser(String sessionId, UUID userId) {
        if (sessionId != null && userId != null) {
            userBySession.put(sessionId, userId);
        }
    }

    /** @return how many sessions were closed. */
    public int closeSessionsOf(UUID userId, String reason) {
        int closed = 0;
        for (Map.Entry<String, UUID> entry : userBySession.entrySet()) {
            if (!userId.equals(entry.getValue())) {
                continue;
            }
            WebSocketSession session = sessionsById.get(entry.getKey());
            if (session == null) {
                continue;
            }
            try {
                session.close(new CloseStatus(CloseStatus.POLICY_VIOLATION.getCode(), reason));
                closed++;
            } catch (Exception e) {
                log.warn("Could not close WebSocket session {}: {}", entry.getKey(), e.getMessage());
            }
        }
        return closed;
    }
}