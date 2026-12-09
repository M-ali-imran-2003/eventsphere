package com.example.eventsphere.dto;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class TeamMemberCredentialsResponse {
    private TeamMemberDTO member;
    private String temporaryPassword; // shown ONLY in this response, never stored in plain text
    private boolean emailQueued;
    private String message;
}