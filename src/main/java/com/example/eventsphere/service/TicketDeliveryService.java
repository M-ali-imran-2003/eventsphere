package com.example.eventsphere.service;

import com.example.eventsphere.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.UUID;

/** Sends the ticket PDF, and retries every 5 minutes, up to 5 attempts in total. */
@Slf4j
@Service
@RequiredArgsConstructor
public class TicketDeliveryService {

    private final OrderRepository orderRepository;
    private final TicketService ticketService;

    @Async
    public void deliver(UUID orderId) {
        LocalDateTime now = LocalDateTime.now();
        if (orderRepository.claimTicketEmail(orderId, now, now.plusMinutes(5)) == 0) return;
        try {
            ticketService.sendTicketPdf(orderId);
            orderRepository.markTicketEmailSent(orderId, LocalDateTime.now());
        } catch (Exception e) {
            log.error("Ticket email failed for order {}", orderId, e);
        }
    }

    @Scheduled(fixedDelay = 60_000)
    public void retryFailed() {
        orderRepository.findTicketEmailsDue(LocalDateTime.now()).forEach(this::deliver);
    }
}
