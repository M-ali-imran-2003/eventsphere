package com.example.eventsphere.dto;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.UUID;

@Data
@Builder
public class TeamMemberDTO {
    private UUID memberId;
    private UUID userId;
    private String name;
    private String username;
    private String email;
    private String phoneNo;
    private String role; // OWNER or TEAM_MEMBER
    private LocalDateTime joinedAt;
}