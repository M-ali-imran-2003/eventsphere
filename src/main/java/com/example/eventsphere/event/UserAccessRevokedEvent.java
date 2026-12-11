package com.example.eventsphere.event;

import java.util.UUID;

/** A user lost access (removed from an organization, password reset): open live sockets must be closed. */
public record UserAccessRevokedEvent(UUID userId, String reason) {
}