package com.example.eventsphere.config;

import com.example.eventsphere.entity.Event;
import com.example.eventsphere.entity.User;
import com.example.eventsphere.enums.UserRole;
import com.example.eventsphere.repository.EventRepository;
import com.example.eventsphere.security.TokenBlackList;
import com.example.eventsphere.service.OrganizationAccessService;
import com.example.eventsphere.utils.JwtUtil;
import io.jsonwebtoken.ExpiredJwtException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.security.Principal;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;

/**
 * Security for the STOMP channel:
 * CONNECT   -> validates "Authorization: Bearer <accessToken>" (same rules as JwtAuthenticationFilter)
 * SUBSCRIBE -> only /topic/events/{id}/live (OWNER + TEAM_MEMBER) and /sales (OWNER) of the user's own active organization
 * SEND      -> always rejected: only the server publishes
 * A rejection is sent to the client as a STOMP ERROR frame.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "websocket.enabled", havingValue = "true")
@RequiredArgsConstructor
public class WebSocketAuthInterceptor implements ChannelInterceptor {

    private static final String ATTR_TOKEN_EXPIRES_AT = "tokenExpiresAt";

    private final JwtUtil jwtUtil;
    private final TokenBlackList tokenBlackList;
    private final EventRepository eventRepository;
    private final OrganizationAccessService access;
    private final LiveSessionRegistry liveSessionRegistry;
    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message;
        }

        StompCommand command = accessor.getCommand();
        if (StompCommand.CONNECT.equals(command) || StompCommand.STOMP.equals(command)) {
            authenticate(accessor, message);
        } else if (StompCommand.SUBSCRIBE.equals(command)) {
            authorizeSubscribe(accessor, message);
        } else if (StompCommand.SEND.equals(command)) {
            throw deny(message, "Clients are not allowed to send messages.");
        }
        return message;
    }

    // ---------------- CONNECT ----------------

    private void authenticate(StompHeaderAccessor accessor, Message<?> message) {
        String header = accessor.getFirstNativeHeader("Authorization");
        if (header == null) {
            header = accessor.getFirstNativeHeader("authorization");
        }
        if (header == null || !header.startsWith("Bearer ")) {
            throw deny(message, "Missing or invalid Authorization header.");
        }
        String token = header.substring(7).trim();

        User user;
        long remainingMs;
        try {
            if (tokenBlackList.isBlacklisted(token)) {
                throw deny(message, "Token is invalidated. Please log in again.");
            }
            jwtUtil.validateToken(token);

            String roleClaim = jwtUtil.extractRole(token);
            if (roleClaim == null) { // registration / reset tokens have no role
                throw deny(message, "Invalid token.");
            }

            user = new User(); // "lightweight" user, no database call (same as JwtAuthenticationFilter)
            user.setId(UUID.fromString(jwtUtil.extractUserId(token)));
            user.setRole(UserRole.valueOf(roleClaim));
            user.setUsername(jwtUtil.extractUsername(token));
            remainingMs = jwtUtil.getRemainingTimeInMilliseconds(token);
        } catch (MessageDeliveryException e) {
            throw e;
        } catch (ExpiredJwtException e) {
            throw deny(message, "Token has expired. Please log in again.");
        } catch (Exception e) {
            throw deny(message, "Invalid token.");
        }

        if (user.getRole() != UserRole.ORGANIZER) {
            throw deny(message, "Only organizers can use live updates.");
        }

        Authentication authentication = new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities());
        accessor.setUser(authentication);
        liveSessionRegistry.bindUser(accessor.getSessionId(), user.getId()); // so the socket can be closed if access is revoked
        Map<String, Object> sessionAttributes = accessor.getSessionAttributes();
        if (sessionAttributes != null) {
            sessionAttributes.put(ATTR_TOKEN_EXPIRES_AT, System.currentTimeMillis() + remainingMs);
        }
        log.info("WebSocket CONNECT accepted for user {}", user.getId());
    }

    // ---------------- SUBSCRIBE ----------------

    private void authorizeSubscribe(StompHeaderAccessor accessor, Message<?> message) {
        Principal principal = accessor.getUser();
        if (!(principal instanceof Authentication authentication)
                || !(authentication.getPrincipal() instanceof User user)) {
            throw deny(message, "Not authenticated.");
        }

        // A long-lived socket must not keep opening new subscriptions with an expired token.
        Map<String, Object> sessionAttributes = accessor.getSessionAttributes();
        Object expiresAt = sessionAttributes == null ? null : sessionAttributes.get(ATTR_TOKEN_EXPIRES_AT);
        if (expiresAt instanceof Long exp && exp < System.currentTimeMillis()) {
            throw deny(message, "Access token expired. Reconnect with a fresh token.");
        }

        String destination = accessor.getDestination();
        Matcher matcher = WebSocketTopics.EVENT_TOPIC.matcher(destination == null ? "" : destination);
        if (!matcher.matches()) {
            throw deny(message, "Unknown destination.");
        }
        UUID eventId = UUID.fromString(matcher.group(1));
        String kind = matcher.group(2);

        try {
            Event event = eventRepository.findById(eventId)
                    .orElseThrow(() -> new RuntimeException("Event not found."));
            access.requireActiveOrganization(event.getOrganizationId());
            if ("sales".equals(kind)) {
                access.requireOwner(event.getOrganizationId(), user.getId()); // revenue: OWNER only
            } else {
                access.requireMember(event.getOrganizationId(), user.getId()); // OWNER + TEAM_MEMBER
            }
        } catch (RuntimeException e) {
            log.warn("WebSocket SUBSCRIBE denied for user {} on {}: {}", user.getId(), destination, e.getMessage());
            throw deny(message, "Access denied."); // do not leak the reason to the client
        }
    }

    private MessageDeliveryException deny(Message<?> message, String reason) {
        return new MessageDeliveryException(message, reason);
    }
}