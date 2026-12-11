package com.example.eventsphere.config;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Destinations clients may subscribe to. Anything else is denied.
 */
public final class WebSocketTopics {

    /**
     * /topic/events/{eventId}/live  (CHECK_IN, OWNER + TEAM_MEMBER)  or  /sales (SALE, OWNER only).
     */
    public static final Pattern EVENT_TOPIC = Pattern.compile(
            "^/topic/events/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/(live|sales)$");

    private WebSocketTopics() {
    }

    public static String live(UUID eventId) {
        return "/topic/events/" + eventId + "/live";
    }

    public static String sales(UUID eventId) {
        return "/topic/events/" + eventId + "/sales";
    }
}