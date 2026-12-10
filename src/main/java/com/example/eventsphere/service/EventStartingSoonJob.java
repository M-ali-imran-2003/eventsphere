package com.example.eventsphere.service;

import com.example.eventsphere.entity.Event;
import com.example.eventsphere.enums.AppStatus;
import com.example.eventsphere.enums.EventStatus;
import com.example.eventsphere.event.EventStartingSoonEvent;
import com.example.eventsphere.repository.EventRepository;
import com.example.eventsphere.repository.OrganizationRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Every 5 minutes: finds PUBLISHED/ACTIVE events starting within the next 60 minutes and sends ONE reminder
 * per event. De-duplication is a Redis key with TTL (no new table), so it also works with several instances.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EventStartingSoonJob {

    private static final String KEY_PREFIX = "notif:event-starting-soon:";
    // Longer than the 60-minute window: once an event has started it is no longer selected anyway.
    private static final Duration DEDUP_TTL = Duration.ofHours(3);
    private static final List<EventStatus> NOTIFIABLE_STATUSES = List.of(EventStatus.PUBLISHED, EventStatus.ACTIVE);

    private final EventRepository eventRepository;
    private final OrganizationRepository organizationRepository;
    private final StringRedisTemplate redis;
    private final ApplicationEventPublisher eventPublisher;

    @Scheduled(cron = "${notifications.event-starting-soon.cron:0 */5 * * * *}")
    public void notifyEventsStartingSoon() {
        try {
            LocalDateTime now = LocalDateTime.now();
            List<Event> events = eventRepository.findByStatusInAndStartDateTimeBetween(
                    NOTIFIABLE_STATUSES, now, now.plusMinutes(60));

            for (Event event : events) {
                if (!isOrganizationActive(event.getOrganizationId())) {
                    continue;
                }
                if (!markAsNotified(event.getId())) {
                    continue; // already reminded (or Redis unavailable: skip rather than risk duplicates)
                }
                eventPublisher.publishEvent(new EventStartingSoonEvent(
                        event.getId(), event.getOrganizationId(), event.getTitle(), event.getStartDateTime()));
            }
        } catch (Exception e) {
            log.error("Event starting-soon job failed: {}", e.getMessage(), e);
        }
    }

    private boolean isOrganizationActive(UUID organizationId) {
        return organizationRepository.findById(organizationId)
                .map(org -> AppStatus.ACTIVE.equals(org.getStatus()))
                .orElse(false);
    }

    /** @return true only for the first caller within the TTL. */
    private boolean markAsNotified(UUID eventId) {
        try {
            return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(KEY_PREFIX + eventId, "1", DEDUP_TTL));
        } catch (Exception e) {
            log.warn("Reminder de-duplication unavailable (Redis), skipping event {}: {}", eventId, e.getMessage());
            return false;
        }
    }
}