package com.example.eventsphere.controller;

import com.example.eventsphere.dto.AssistantChatRequest;
import com.example.eventsphere.service.OrganizerAssistantService;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/organizer/assistant")
public class OrganizerAssistantController {

    private final OrganizerAssistantService service;

    public OrganizerAssistantController(OrganizerAssistantService service) {
        this.service = service;
    }

    // ORGANIZER only. ADMIN (super admin) and ATTENDEE accounts get 403, so the bot never runs with admin power.
    // Works because SecurityConfig already uses @EnableMethodSecurity.
    @PostMapping("/chat")
    @PreAuthorize("hasRole('ORGANIZER')")
    public ResponseEntity<JsonNode> chat(@Valid @RequestBody AssistantChatRequest request,
                                         Authentication authentication,
                                         @RequestHeader("Authorization") String authorization) {
        return ResponseEntity.ok(service.chat(authentication.getName(), authorization, request));
    }
}
