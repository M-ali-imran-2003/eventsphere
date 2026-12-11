package com.example.eventsphere.dto;

import lombok.Builder;
import lombok.Data;

import java.util.UUID;

@Data
@Builder
public class CheckInStatsDTO {
    private UUID eventId;
    private long checkedIn;
    private long total;
}