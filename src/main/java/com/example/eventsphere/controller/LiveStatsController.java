package com.example.eventsphere.controller;

import com.example.eventsphere.dto.CheckInStatsDTO;
import com.example.eventsphere.service.LiveStatsService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/event/checkin-stats")
@PreAuthorize("hasRole('ORGANIZER')")
@RequiredArgsConstructor
public class LiveStatsController {

    private final LiveStatsService liveStatsService;

    @GetMapping("/{eventId}")
    public ResponseEntity<CheckInStatsDTO> getCheckInStats(@PathVariable UUID eventId) {
        return ResponseEntity.ok(liveStatsService.getCheckInStats(eventId));
    }
}