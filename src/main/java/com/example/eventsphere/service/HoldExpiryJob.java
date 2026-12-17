package com.example.eventsphere.service;

import com.example.eventsphere.entity.Order;
import com.example.eventsphere.enums.PaymentStatus;
import com.example.eventsphere.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

@Slf4j
@Component
@RequiredArgsConstructor
public class HoldExpiryJob {

    private final OrderRepository orderRepository;
    private final PaymentService paymentService;

    @Scheduled(fixedDelay = 60_000)
    public void expireHolds() {
        for (Order order : orderRepository.findByPaymentStatusAndExpiresAtBefore(PaymentStatus.PENDING, LocalDateTime.now())) {
            try {
                if (order.getTransactionReference() != null) paymentService.confirm(order.getTransactionReference());
                paymentService.release(order.getId(), PaymentStatus.EXPIRED); // no-op if it was just paid
            } catch (Exception e) {
                log.error("Could not close order {}, will retry", order.getOrderReference(), e);
            }
        }
    }
}
