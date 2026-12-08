package com.example.eventsphere.controller;

import com.example.eventsphere.dto.AssistantChatRequest;
import com.example.eventsphere.service.OrganizerAssistantService;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/organizer/assistant")
public class OrganizerAssistantController {

    private final OrganizerAssistantService service;

    public OrganizerAssistantController(OrganizerAssistantService service) {
        this.service = service;
    }

    // ORGANIZER only. ADMIN (super admin) and ATTENDEE accounts get 403, so the bot never runs with admin power.
    // Works because SecurityConfig already uses @EnableMethodSecurity.

    // Existing endpoint: one JSON answer (unchanged).
    @PostMapping("/chat")
    @PreAuthorize("hasRole('ORGANIZER')")
    public ResponseEntity<JsonNode> chat(@Valid @RequestBody AssistantChatRequest body,
                                         Authentication authentication,
                                         HttpServletRequest http) {
        return ResponseEntity.ok(service.chat(authentication.getName(), http.getHeader("Authorization"), body));
    }

    // NEW: same request body, but the answer arrives word by word (Server-Sent Events).
    // No "produces" on purpose, so error replies (429, 503...) stay normal JSON.
    @PostMapping("/chat/stream")
    @PreAuthorize("hasRole('ORGANIZER')")
    public SseEmitter chatStream(@Valid @RequestBody AssistantChatRequest body,
                                 Authentication authentication,
                                 HttpServletRequest http) {
        return service.chatStream(authentication.getName(), http.getHeader("Authorization"), body);
    }
}
