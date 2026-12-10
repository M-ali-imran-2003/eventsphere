package com.example.eventsphere.event;

import com.example.eventsphere.enums.AppStatus;

import java.util.UUID;

public record OrganizationStatusChangedEvent(
        UUID organizationId,
        String organizationName,
        AppStatus status
) {
}