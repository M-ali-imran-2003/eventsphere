package com.example.eventsphere.event;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * One event per successful checkout. Published inside the checkout transaction, delivered AFTER_COMMIT.
 * Consumers: push notifications (Day 19), WebSocket SALE message (Day 20).
 */
public record CheckoutCompletedEvent(
        UUID eventId,
        UUID organizationId,
        String eventTitle,
        UUID orderId,
        String orderReference,
        String buyerName,
        int ticketCount,
        BigDecimal orderAmount,
        List<SoldOutTier> soldOutTiers,
        long eventTicketsSold,
        long eventTotalCapacity,
        boolean crossedAlmostFull,
        int soldPercent
) {
    public record SoldOutTier(UUID tierId, String tierName) {
    }
}