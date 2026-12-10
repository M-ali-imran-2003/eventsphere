package com.example.eventsphere.service;

import com.example.eventsphere.entity.OrganizationMember;
import com.example.eventsphere.enums.OrgRole;
import com.example.eventsphere.repository.OrganizationMemberRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/** Who receives which notification: one place to change the rules. */
@Component
@RequiredArgsConstructor
public class NotificationRecipients {

    private final OrganizationMemberRepository memberRepository;

    /** Money / admin notifications: OWNER only. */
    public List<UUID> owners(UUID organizationId) {
        return memberRepository.findByOrganizationIdAndRole(organizationId, OrgRole.OWNER).stream()
                .map(OrganizationMember::getUserId)
                .distinct()
                .toList();
    }

    /** Operational notifications (e.g. event starting soon): OWNER + TEAM_MEMBER. */
    public List<UUID> allMembers(UUID organizationId) {
        return memberRepository.findByOrganizationId(organizationId).stream()
                .map(OrganizationMember::getUserId)
                .distinct()
                .toList();
    }
}