package com.example.eventsphere.controller;

import com.example.eventsphere.dto.AddTeamMemberRequest;
import com.example.eventsphere.dto.TeamMemberCredentialsResponse;
import com.example.eventsphere.dto.TeamMemberDTO;
import com.example.eventsphere.service.TeamMemberService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/organization/{organizationId}/members")
@PreAuthorize("hasRole('ORGANIZER')")
@RequiredArgsConstructor
@Slf4j
public class TeamMemberController {

    private final TeamMemberService teamMemberService;

    @PostMapping("/add-member")
    public ResponseEntity<TeamMemberCredentialsResponse> addMember(
            @PathVariable UUID organizationId,
            @Valid @RequestBody AddTeamMemberRequest request) {
        return ResponseEntity.ok(teamMemberService.addMember(organizationId, request));
    }

    @GetMapping("/list-members")
    public ResponseEntity<List<TeamMemberDTO>> listMembers(@PathVariable UUID organizationId) {
        return ResponseEntity.ok(teamMemberService.listMembers(organizationId));
    }

    @GetMapping("/me")
    public ResponseEntity<TeamMemberDTO> getMyMembership(@PathVariable UUID organizationId) {
        return ResponseEntity.ok(teamMemberService.getMyMembership(organizationId));
    }

    @DeleteMapping("/delete-member/{memberId}")
    public ResponseEntity<Map<String, String>> removeMember(
            @PathVariable UUID organizationId,
            @PathVariable UUID memberId) {
        teamMemberService.removeMember(organizationId, memberId);
        return ResponseEntity.ok(Map.of(
                "message", "Team member removed",
                "status", "Success"
        ));
    }

    @PostMapping("/{memberId}/reset-password")
    public ResponseEntity<TeamMemberCredentialsResponse> resetPassword(
            @PathVariable UUID organizationId,
            @PathVariable UUID memberId) {
        return ResponseEntity.ok(teamMemberService.resetMemberPassword(organizationId, memberId));
    }
}