package com.example.eventsphere.service;

import com.example.eventsphere.dto.AddTeamMemberRequest;
import com.example.eventsphere.dto.TeamMemberCredentialsResponse;
import com.example.eventsphere.dto.TeamMemberDTO;
import com.example.eventsphere.entity.Organization;
import com.example.eventsphere.entity.OrganizationMember;
import com.example.eventsphere.entity.User;
import com.example.eventsphere.enums.OrgRole;
import com.example.eventsphere.enums.UserRole;
import com.example.eventsphere.enums.UserStatus;
import com.example.eventsphere.event.TeamMemberCredentialsEvent;
import com.example.eventsphere.event.UserAccessRevokedEvent;
import com.example.eventsphere.repository.DeviceTokenRepository;
import com.example.eventsphere.repository.OrganizationMemberRepository;
import com.example.eventsphere.repository.UserRepository;
import com.example.eventsphere.utils.SecurityUtil;
import com.example.eventsphere.utils.TempPasswordGenerator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class TeamMemberService {

    // add-member and reset-password share one counter per organization: 10 actions per hour.
    private static final String RATE_KEY_PREFIX = "rl:team-member:";
    private static final int MAX_ACTIONS_PER_HOUR = 10;
    private static final Duration RATE_WINDOW = Duration.ofHours(1);

    private final OrganizationAccessService access;
    private final OrganizationMemberRepository memberRepository;
    private final UserRepository userRepository;
    private final DeviceTokenRepository deviceTokenRepository;
    private final TokenService tokenService;
    private final PasswordEncoder passwordEncoder;
    private final RateLimiter rateLimiter;
    private final ApplicationEventPublisher eventPublisher;

    @Transactional
    public TeamMemberCredentialsResponse addMember(UUID organizationId, AddTeamMemberRequest request) {
        User owner = currentUser();
        Organization org = access.requireActiveOrganization(organizationId);
        access.requireOwner(organizationId, owner.getId());
        rateLimiter.enforce(RATE_KEY_PREFIX + organizationId, MAX_ACTIONS_PER_HOUR, RATE_WINDOW);

        String name = request.getName().trim();
        String username = request.getUsername().trim();
        String email = request.getEmail().trim();
        String phone = request.getPhoneNo().trim();
        String cnic = request.getCnic().trim();

        assertNoConflicts(username, email, phone, cnic);

        String temporaryPassword = TempPasswordGenerator.generate();
        LocalDateTime now = LocalDateTime.now();

        User user = new User();
        user.setName(name);
        user.setUsername(username);
        user.setEmail(email);
        user.setPhoneNo(phone);
        user.setCnic(cnic);
        user.setPassword(passwordEncoder.encode(temporaryPassword));
        user.setRole(UserRole.ORGANIZER);
        user.setStatus(UserStatus.ACTIVE);
        user.setCreatedAt(now);
        user.setCreatedBy(owner.getId());
        user.setModifiedAt(now);
        user.setModifiedBy(owner.getId());
        User savedUser = userRepository.saveAndFlush(user);

        OrganizationMember member = new OrganizationMember();
        member.setOrganizationId(organizationId);
        member.setUserId(savedUser.getId());
        member.setRole(OrgRole.TEAM_MEMBER);
        member.setJoinedAt(now);
        OrganizationMember savedMember = memberRepository.save(member);

        eventPublisher.publishEvent(new TeamMemberCredentialsEvent(
                email, name, org.getName(), username, temporaryPassword, false));

        log.info("Team member {} added to organization {} by owner {}", savedUser.getId(), organizationId, owner.getId());

        return TeamMemberCredentialsResponse.builder()
                .member(toDto(savedMember, savedUser))
                .temporaryPassword(temporaryPassword)
                .emailQueued(true)
                .message("Team member added. Share the temporary password if the email does not arrive.")
                .build();
    }

    @Transactional(readOnly = true)
    public List<TeamMemberDTO> listMembers(UUID organizationId) {
        User owner = currentUser();
        access.requireActiveOrganization(organizationId);
        access.requireOwner(organizationId, owner.getId());

        List<OrganizationMember> members = memberRepository.findByOrganizationId(organizationId);
        Map<UUID, User> users = userRepository
                .findAllById(members.stream().map(OrganizationMember::getUserId).toList())
                .stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));

        return members.stream()
                .map(m -> toDto(m, users.get(m.getUserId())))
                .sorted(Comparator.comparing(TeamMemberDTO::getJoinedAt, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
    }

    /** The caller's own membership: the apps use this to know whether to show owner-only screens. */
    @Transactional(readOnly = true)
    public TeamMemberDTO getMyMembership(UUID organizationId) {
        User me = currentUser();
        OrganizationMember member = access.requireMember(organizationId, me.getId());
        User user = userRepository.findById(me.getId()).orElse(null);
        return toDto(member, user);
    }

    @Transactional
    public void removeMember(UUID organizationId, UUID memberId) {
        User owner = currentUser();
        access.requireActiveOrganization(organizationId);
        access.requireOwner(organizationId, owner.getId());

        OrganizationMember member = findTeamMember(organizationId, memberId);
        memberRepository.delete(member);
        eventPublisher.publishEvent(new UserAccessRevokedEvent(member.getUserId(), "Removed from organization"));
        // They must stop receiving this organization's push notifications.
        int removedTokens = deviceTokenRepository.deleteByUserId(member.getUserId());
        log.info("Team member {} removed from organization {} by owner {} ({} device token(s) deleted)",
                member.getUserId(), organizationId, owner.getId(), removedTokens);
    }

    @Transactional
    public TeamMemberCredentialsResponse resetMemberPassword(UUID organizationId, UUID memberId) {
        User owner = currentUser();
        Organization org = access.requireActiveOrganization(organizationId);
        access.requireOwner(organizationId, owner.getId());
        rateLimiter.enforce(RATE_KEY_PREFIX + organizationId, MAX_ACTIONS_PER_HOUR, RATE_WINDOW);

        OrganizationMember member = findTeamMember(organizationId, memberId);
        User user = userRepository.findById(member.getUserId())
                .orElseThrow(() -> new RuntimeException("Team member account not found."));

        String temporaryPassword = TempPasswordGenerator.generate();
        user.setPassword(passwordEncoder.encode(temporaryPassword));
        user.setModifiedAt(LocalDateTime.now());
        user.setModifiedBy(owner.getId());
        userRepository.save(user);

        // Old sessions (refresh tokens) die; an old access token expires on its own within minutes.
        tokenService.revokeAllUserTokens(user.getId());
        eventPublisher.publishEvent(new UserAccessRevokedEvent(user.getId(), "Password reset"));
        eventPublisher.publishEvent(new TeamMemberCredentialsEvent(
                user.getEmail(), user.getName(), org.getName(), user.getUsername(), temporaryPassword, true));

        log.info("Password reset for team member {} of organization {} by owner {}", user.getId(), organizationId, owner.getId());

        return TeamMemberCredentialsResponse.builder()
                .member(toDto(member, user))
                .temporaryPassword(temporaryPassword)
                .emailQueued(true)
                .message("Password reset. Share the temporary password if the email does not arrive.")
                .build();
    }

    // ---------------- helpers ----------------

    private User currentUser() {
        User user = SecurityUtil.getCurrentUser();
        if (user == null) {
            throw new RuntimeException("Unauthorized. Please log in.");
        }
        return user;
    }

    /** A TEAM_MEMBER row that really belongs to this organization (blocks cross-organization tampering). */
    private OrganizationMember findTeamMember(UUID organizationId, UUID memberId) {
        OrganizationMember member = memberRepository.findById(memberId)
                .filter(m -> organizationId.equals(m.getOrganizationId()))
                .orElseThrow(() -> new RuntimeException("Team member not found."));
        if (member.getRole() == OrgRole.OWNER) {
            throw new RuntimeException("This action is not allowed on the organization owner.");
        }
        return member;
    }

    private void assertNoConflicts(String username, String email, String phone, String cnic) {
        if (userRepository.existsByEmailIgnoreCase(email)) {
            throw new RuntimeException("This email is already registered.");
        }
        if (userRepository.existsByUsernameIgnoreCase(username)) {
            throw new RuntimeException("This username is already taken.");
        }
        List<User> conflicts = userRepository.findConflicts(username, email, phone, cnic, null);
        for (User existing : conflicts) {
            if (cnic.equals(existing.getCnic())) {
                throw new RuntimeException("This CNIC is already registered to another account.");
            }
            if (phone.equals(existing.getPhoneNo())) {
                throw new RuntimeException("This phone number is already registered.");
            }
        }
        if (!conflicts.isEmpty()) {
            throw new RuntimeException("An account with these details already exists.");
        }
    }

    private TeamMemberDTO toDto(OrganizationMember member, User user) {
        return TeamMemberDTO.builder()
                .memberId(member.getId())
                .userId(member.getUserId())
                .name(user != null ? user.getName() : null)
                .username(user != null ? user.getUsername() : null)
                .email(user != null ? user.getEmail() : null)
                .phoneNo(user != null ? user.getPhoneNo() : null)
                .role(member.getRole().name())
                .joinedAt(member.getJoinedAt())
                .build();
    }
}