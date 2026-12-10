package com.example.eventsphere.event;

import java.time.LocalDateTime;
import java.util.UUID;

public record EventStartingSoonEvent(
        UUID eventId,
        UUID organizationId,
        String title,
        LocalDateTime startDateTime
) {
}