package com.example.eventsphere.service;

import com.example.eventsphere.config.FirebaseConfig.FirebaseMessagingHolder;
import com.example.eventsphere.entity.DeviceToken;
import com.example.eventsphere.repository.DeviceTokenRepository;
import com.google.firebase.messaging.AndroidConfig;
import com.google.firebase.messaging.AndroidNotification;
import com.google.firebase.messaging.BatchResponse;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.MessagingErrorCode;
import com.google.firebase.messaging.MulticastMessage;
import com.google.firebase.messaging.Notification;
import com.google.firebase.messaging.SendResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import com.example.eventsphere.entity.Event;
import com.example.eventsphere.repository.EventRepository;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Sends push notifications through FCM. NEVER throws into the caller: every failure is only logged.
 * If FCM is disabled/not configured it is a silent no-op (the single warning is logged at startup).
 */
@Slf4j
@Service
public class NotificationService {

    private static final int FCM_MAX_TOKENS_PER_BATCH = 500;

    public record SendResult(int tokens, int sent) {
    }

    private final FirebaseMessagingHolder firebase;
    private final DeviceTokenRepository deviceTokenRepository;
    private final String androidChannelId;
    private final EventRepository eventRepository;

    public NotificationService(FirebaseMessagingHolder firebase,
                               DeviceTokenRepository deviceTokenRepository,
                               EventRepository eventRepository,
                               @Value("${fcm.android-channel-id:eventsphere_default}") String androidChannelId) {
        this.firebase = firebase;
        this.deviceTokenRepository = deviceTokenRepository;
        this.eventRepository = eventRepository;
        this.androidChannelId = androidChannelId;
    }

    public boolean isEnabled() {
        return firebase.isAvailable();
    }

    /** Fire-and-forget push to all devices of one user. */
    @Async("taskExecutor")
    public void sendToUser(UUID userId, String title, String body, Map<String, String> data) {
        if (userId == null) {
            return;
        }
        deliver(List.of(userId), title, body, data);
    }

    /** Fire-and-forget push to all devices of several users. */
    @Async("taskExecutor")
    public void sendToUsers(Collection<UUID> userIds, String title, String body, Map<String, String> data) {
        deliver(userIds, title, body, data);
    }

    /** Synchronous multi-user variant for callers that are ALREADY on an async thread (event listeners). */
    public SendResult sendToUsersNow(Collection<UUID> userIds, String title, String body, Map<String, String> data) {
        return deliver(userIds, title, body, data);
    }

    /** Synchronous variant (used by the test endpoint, which must return how many were sent). */
    public SendResult sendNow(UUID userId, String title, String body, Map<String, String> data) {
        if (userId == null) {
            return new SendResult(0, 0);
        }
        return deliver(List.of(userId), title, body, data);
    }

    private SendResult deliver(Collection<UUID> userIds, String title, String body, Map<String, String> data) {
        if (!firebase.isAvailable()) {
            log.debug("Push skipped: FCM is not enabled.");
            return new SendResult(0, 0);
        }
        try {
            if (userIds == null || userIds.isEmpty()) {
                return new SendResult(0, 0);
            }
            Set<UUID> distinctUsers = new LinkedHashSet<>();
            for (UUID id : userIds) {
                if (id != null) {
                    distinctUsers.add(id);
                }
            }
            if (distinctUsers.isEmpty()) {
                return new SendResult(0, 0);
            }

            List<String> tokens = deviceTokenRepository.findByUserIdIn(distinctUsers).stream()
                    .map(DeviceToken::getToken)
                    .distinct()
                    .toList();
            if (tokens.isEmpty()) {
                log.debug("Push skipped: no device tokens for {} user(s).", distinctUsers.size());
                return new SendResult(0, 0);
            }

            Map<String, String> payload = sanitizeData(data);
            addEventImage(payload);
            int sent = 0;
            for (int from = 0; from < tokens.size(); from += FCM_MAX_TOKENS_PER_BATCH) {
                List<String> batch = tokens.subList(from, Math.min(from + FCM_MAX_TOKENS_PER_BATCH, tokens.size()));
                sent += sendBatch(batch, title, body, payload);
            }
            log.info("Push sent: {} of {} device(s) for {} user(s), type={}",
                    sent, tokens.size(), distinctUsers.size(), payload.get("type"));
            return new SendResult(tokens.size(), sent);

        } catch (Exception e) {
            log.error("Push delivery failed: {}", e.getMessage(), e);
            return new SendResult(0, 0);
        }
    }

    @SuppressWarnings("deprecation") // firebase-admin 9.10+ deprecates registration "tokens" in favour of fids; tokens still work.
    private int sendBatch(List<String> batch, String title, String body, Map<String, String> data)
            throws FirebaseMessagingException {

        MulticastMessage message = MulticastMessage.builder()
                .addAllTokens(batch)
                .setNotification(Notification.builder()
                        .setTitle(title == null ? "EventSphere" : title)
                        .setBody(body == null ? "" : body)
                        .setImage(data.get("imageUrl"))
                        .build())
                .putAllData(data)
                .setAndroidConfig(AndroidConfig.builder()
                        .setPriority(AndroidConfig.Priority.HIGH)
                        .setNotification(AndroidNotification.builder()
                                .setChannelId(androidChannelId)
                                .build())
                        .build())
                .build();

        BatchResponse response = firebase.get().sendEachForMulticast(message);

        if (response.getFailureCount() > 0) {
            cleanUpFailedTokens(batch, response);
        }
        return response.getSuccessCount();
    }

    private void cleanUpFailedTokens(List<String> batch, BatchResponse response) {
        List<String> unregistered = new ArrayList<>();
        List<String> invalid = new ArrayList<>();
        List<SendResponse> responses = response.getResponses();

        for (int i = 0; i < responses.size(); i++) {
            SendResponse r = responses.get(i);
            if (r.isSuccessful()) {
                continue;
            }
            FirebaseMessagingException ex = r.getException();
            MessagingErrorCode code = ex != null ? ex.getMessagingErrorCode() : null;
            String token = batch.get(i);

            if (code == MessagingErrorCode.UNREGISTERED) {
                unregistered.add(token);
            } else if (code == MessagingErrorCode.INVALID_ARGUMENT) {
                invalid.add(token);
            } else {
                log.warn("FCM send failed for token ...{}: {}", tail(token), code);
            }
        }

        List<String> toDelete = new ArrayList<>(unregistered);
        // Safety net: if EVERY token of a multi-token batch is INVALID_ARGUMENT, the payload is the
        // likely culprit, not the tokens. Do not wipe the table in that case.
        if (batch.size() > 1 && invalid.size() == batch.size()) {
            log.error("All {} tokens of a batch were rejected as INVALID_ARGUMENT. Suspecting a bad payload; tokens NOT deleted.",
                    batch.size());
        } else {
            toDelete.addAll(invalid);
        }

        if (!toDelete.isEmpty()) {
            int removed = deviceTokenRepository.purgeTokens(toDelete);
            log.info("Removed {} stale/invalid device token(s) reported by FCM.", removed);
        }
    }

    /** FCM data values must be Strings; some keys are reserved by FCM. */
    private Map<String, String> sanitizeData(Map<String, String> data) {
        Map<String, String> clean = new LinkedHashMap<>();
        if (data == null) {
            return clean;
        }
        data.forEach((key, value) -> {
            if (key == null || key.isBlank() || value == null) {
                return;
            }
            String lower = key.toLowerCase(Locale.ROOT);
            if (lower.equals("from") || lower.startsWith("google") || lower.startsWith("gcm")) {
                log.warn("Skipping reserved FCM data key: {}", key);
                return;
            }
            clean.put(key, value);
        });
        return clean;
    }

    private String tail(String token) {
        return token.length() <= 6 ? token : token.substring(token.length() - 6);
    }
    private void addEventImage(Map<String, String> payload) {
        String eventId = payload.get("eventId");
        if (eventId == null) {
            return;
        }
        try {
            eventRepository.findById(UUID.fromString(eventId))
                    .map(Event::getImageUrl)
                    .filter(url -> url.startsWith("https://"))
                    .ifPresent(url -> payload.put("imageUrl", url));
        } catch (Exception e) {
            log.warn("Could not attach event image: {}", e.getMessage());
        }
    }
}