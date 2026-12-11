package com.example.eventsphere.event;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Published inside the check-in transaction; delivered AFTER_COMMIT (live dashboard).
 */
public record TicketCheckedInEvent(
        UUID eventId,
        String assignedName,
        String tierName,
        LocalDateTime checkedInAt
) {
}