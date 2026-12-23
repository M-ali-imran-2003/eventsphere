package com.example.eventsphere.event;

import com.example.eventsphere.entity.User;
import com.example.eventsphere.repository.AttendeeTicketRepository;
import com.example.eventsphere.repository.UserRepository;
import com.example.eventsphere.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Component
@RequiredArgsConstructor
public class AttendeeReminderListener {

    private final AttendeeTicketRepository attendeeTicketRepository;
    private final UserRepository userRepository;
    private final NotificationService notificationService;

    @Async("taskExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onReminder(EventReminderEvent e) {
        try {
            // Only holders of paid tickets for this event.
            List<UUID> userIds = attendeeTicketRepository.findDistinctEmailsByEventId(e.eventId()).stream()
                    .map(userRepository::findByEmail)
                    .flatMap(Optional::stream)
                    .map(User::getId)
                    .toList();
            if (userIds.isEmpty()) {
                return;
            }
            String start = e.startDateTime()
                    .format(DateTimeFormatter.ofPattern("EEE, d MMM 'at' h:mm a", Locale.ENGLISH));
            notificationService.sendToUsersNow(userIds,
                    "Starts in less than " + e.hoursBefore() + " hours",
                    e.title() + " begins " + start + ". Keep your QR ticket ready.",
                    Map.of("type", "EVENT_REMINDER", "eventId", e.eventId().toString()));
        } catch (Exception ex) {
            log.error("Attendee reminder failed for event {}: {}", e.eventId(), ex.getMessage(), ex);
        }
    }
}