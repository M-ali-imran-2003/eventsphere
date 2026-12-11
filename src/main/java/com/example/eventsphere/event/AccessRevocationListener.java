package com.example.eventsphere.event;

import com.example.eventsphere.config.LiveSessionRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Slf4j
@Component
@ConditionalOnProperty(name = "websocket.enabled", havingValue = "true")
@RequiredArgsConstructor
public class AccessRevocationListener {

    private final LiveSessionRegistry registry;

    @Async("taskExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onAccessRevoked(UserAccessRevokedEvent e) {
        try {
            int closed = registry.closeSessionsOf(e.userId(), e.reason());
            if (closed > 0) {
                log.info("Closed {} WebSocket session(s) of user {} ({})", closed, e.userId(), e.reason());
            }
        } catch (Exception ex) {
            log.error("Closing WebSocket sessions of user {} failed: {}", e.userId(), ex.getMessage(), ex);
        }
    }
}