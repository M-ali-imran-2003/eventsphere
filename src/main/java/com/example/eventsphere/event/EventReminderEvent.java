package com.example.eventsphere.event;

import java.time.LocalDateTime;
import java.util.UUID;

public record EventReminderEvent(UUID eventId, String title, LocalDateTime startDateTime, int hoursBefore) {
}