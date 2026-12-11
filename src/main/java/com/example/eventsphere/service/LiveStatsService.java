package com.example.eventsphere.service;

import com.example.eventsphere.dto.CheckInStatsDTO;
import com.example.eventsphere.entity.Event;
import com.example.eventsphere.entity.User;
import com.example.eventsphere.repository.AttendeeTicketRepository;
import com.example.eventsphere.repository.EventRepository;
import com.example.eventsphere.utils.SecurityUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class LiveStatsService {

    private final EventRepository eventRepository;
    private final AttendeeTicketRepository ticketRepository;
    private final OrganizationAccessService access;

    /**
     * Starting numbers for the live gate screen. OWNER + TEAM_MEMBER of the event's organization.
     */
    @Transactional(readOnly = true)
    public CheckInStatsDTO getCheckInStats(UUID eventId) {
        User user = SecurityUtil.getCurrentUser();
        if (user == null) {
            throw new RuntimeException("Unauthorized. Please log in.");
        }
        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new RuntimeException("Event not found."));
        access.requireActiveOrganization(event.getOrganizationId());
        access.requireMember(event.getOrganizationId(), user.getId());

        return CheckInStatsDTO.builder()
                .eventId(eventId)
                .checkedIn(ticketRepository.countCheckedInByEventId(eventId))
                .total(ticketRepository.countIssuedByEventId(eventId))
                .build();
    }
}