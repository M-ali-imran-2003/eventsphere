package com.example.eventsphere.event;

import com.example.eventsphere.config.WebSocketTopics;
import com.example.eventsphere.repository.AttendeeTicketRepository;
import com.example.eventsphere.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Publishes live WebSocket messages AFTER the transaction commits, on an async thread.
 * A failure here is only logged: it can never affect check-in or checkout.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "websocket.enabled", havingValue = "true")
@RequiredArgsConstructor
public class LiveUpdateListener {

    private final SimpMessagingTemplate messagingTemplate;
    private final AttendeeTicketRepository ticketRepository;
    private final OrderRepository orderRepository;

    /**
     * CHECK_IN -> /topic/events/{eventId}/live (OWNER + TEAM_MEMBER).
     */
    @Async("taskExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onTicketCheckedIn(TicketCheckedInEvent e) {
        try {
            long checkedIn = ticketRepository.countCheckedInByEventId(e.eventId());
            long total = ticketRepository.countIssuedByEventId(e.eventId());

            Map<String, Object> message = new LinkedHashMap<>();
            message.put("type", "CHECK_IN");
            message.put("eventId", e.eventId().toString());
            message.put("checkedIn", checkedIn);
            message.put("total", total);
            message.put("assignedName", e.assignedName());
            message.put("tierName", e.tierName());
            message.put("at", e.checkedInAt() == null ? null : e.checkedInAt().toString());

            messagingTemplate.convertAndSend(WebSocketTopics.live(e.eventId()), message);
            log.info("WS CHECK_IN event {}: {}/{}", e.eventId(), checkedIn, total);
        } catch (Exception ex) {
            log.error("Live CHECK_IN update failed for event {}: {}", e.eventId(), ex.getMessage(), ex);
        }
    }

    /**
     * SALE -> /topic/events/{eventId}/sales (OWNER only: it contains revenue).
     */
    @Async("taskExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onCheckoutCompleted(CheckoutCompletedEvent e) {
        try {
            BigDecimal revenue = orderRepository.sumRevenueByEventId(e.eventId());

            Map<String, Object> message = new LinkedHashMap<>();
            message.put("type", "SALE");
            message.put("eventId", e.eventId().toString());
            message.put("ticketsSold", e.eventTicketsSold());
            message.put("totalCapacity", e.eventTotalCapacity());
            message.put("revenue", revenue == null ? BigDecimal.ZERO : revenue);

            messagingTemplate.convertAndSend(WebSocketTopics.sales(e.eventId()), message);
            log.info("WS SALE event {}: {}/{} sold", e.eventId(), e.eventTicketsSold(), e.eventTotalCapacity());
        } catch (Exception ex) {
            log.error("Live SALE update failed for event {}: {}", e.eventId(), ex.getMessage(), ex);
        }
    }
}