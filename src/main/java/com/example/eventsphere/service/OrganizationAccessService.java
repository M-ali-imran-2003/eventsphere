package com.example.eventsphere.service;

import com.example.eventsphere.entity.Organization;
import com.example.eventsphere.entity.OrganizationMember;
import com.example.eventsphere.enums.AppStatus;
import com.example.eventsphere.enums.OrgRole;
import com.example.eventsphere.repository.OrganizationMemberRepository;
import com.example.eventsphere.repository.OrganizationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * One place for "who may do what inside an organization".
 * Use this for all NEW code; the older copy-pasted checks can be migrated to it gradually.
 */
@Service
@RequiredArgsConstructor
public class OrganizationAccessService {

    private final OrganizationRepository organizationRepository;
    private final OrganizationMemberRepository organizationMemberRepository;

    public Organization requireActiveOrganization(UUID organizationId) {
        Organization org = organizationRepository.findById(organizationId)
                .orElseThrow(() -> new RuntimeException("Organization not found"));
        if (!AppStatus.ACTIVE.equals(org.getStatus())) {
            throw new RuntimeException("Organization is not active");
        }
        return org;
    }

    /** OWNER or TEAM_MEMBER. */
    public OrganizationMember requireMember(UUID organizationId, UUID userId) {
        return organizationMemberRepository.findByOrganizationIdAndUserId(organizationId, userId)
                .orElseThrow(() -> new RuntimeException("You do not have access to this organization."));
    }

    /** OWNER only. */
    public OrganizationMember requireOwner(UUID organizationId, UUID userId) {
        OrganizationMember member = requireMember(organizationId, userId);
        if (member.getRole() != OrgRole.OWNER) {
            throw new RuntimeException("Only Organization Owners can perform this action.");
        }
        return member;
    }
}