package com.example.eventsphere.filter;

import com.example.eventsphere.entity.User;
import com.example.eventsphere.enums.UserRole;
import com.example.eventsphere.security.TokenBlackList;
import com.example.eventsphere.service.CustomUserDetailsService;
import com.example.eventsphere.utils.JwtUtil;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.MalformedJwtException;
import io.jsonwebtoken.security.SignatureException;
import io.micrometer.common.lang.NonNull;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

@Slf4j
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtUtil jwtUtil;
    private final CustomUserDetailsService userDetailsService;
    private final TokenBlackList tokenBlacklist;

    public JwtAuthenticationFilter(JwtUtil jwtUtil, CustomUserDetailsService userDetailsService, TokenBlackList tokenBlacklist) {
        this.jwtUtil = jwtUtil;
        this.userDetailsService = userDetailsService;
        this.tokenBlacklist = tokenBlacklist;
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain)
            throws ServletException, IOException {

        try {
            String jwt = getJwtFromRequest(request);
            if (jwt != null) {

                // 1. Check Logout / Blacklist FIRST
                if (tokenBlacklist.isBlacklisted(jwt)) {
                    log.warn("Attempted access with REVOKED/BLACKLISTED token");
                    sendErrorResponse(response, HttpServletResponse.SC_UNAUTHORIZED, "Token is invalidated. Please log in again.");
                    return;
                }

                // 2. Validate Token and Extract Claims
                jwtUtil.validateToken(jwt);

                String id = jwtUtil.extractUserId(jwt);
                UserRole role = UserRole.valueOf(jwtUtil.extractRole(jwt));
                String username = jwtUtil.extractUsername(jwt);

                // 3. Build the "Lightweight" User (NO DATABASE CALL!)
                User lightweightUser = new User();
                lightweightUser.setId(UUID.fromString(id));
                lightweightUser.setRole(role);
                lightweightUser.setUsername(username);

                // 4. Set Authentication
                UsernamePasswordAuthenticationToken authentication =
                        new UsernamePasswordAuthenticationToken(lightweightUser, null, lightweightUser.getAuthorities());
                authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                SecurityContextHolder.getContext().setAuthentication(authentication);
            }
            filterChain.doFilter(request, response);

        } catch (ExpiredJwtException ex) {
            log.warn("Expired JWT token intercepted");
            sendErrorResponse(response, HttpServletResponse.SC_UNAUTHORIZED, "Token has expired. Please log in again.");
        } catch (SignatureException | MalformedJwtException ex) {
            log.warn("Invalid JWT signature/format intercepted");
            sendErrorResponse(response, HttpServletResponse.SC_UNAUTHORIZED, "Invalid token.");
        } catch (UsernameNotFoundException ex) {
            log.warn("Valid token received, but user no longer exists in database.");
            sendErrorResponse(response, HttpServletResponse.SC_UNAUTHORIZED, "User account no longer exists.");
        } catch (Exception ex) {
            log.error("Could not set user authentication in security context", ex);
            sendErrorResponse(response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Authentication processing error.");
        }
    }

    private String getJwtFromRequest(HttpServletRequest request) {
        String bearerToken = request.getHeader("Authorization");
        if (bearerToken != null && bearerToken.startsWith("Bearer ")) {
            return bearerToken.substring(7);
        }
        return null;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        // Tell the filter to IGNORE any requests going to the AuthController.
        // We want the Controller to manually read the tokens for these specific routes.
        // /api/auth/ is read by the controller itself; /ws is authenticated at STOMP CONNECT, not at the HTTP handshake.
        return path.startsWith("/api/auth/") || path.equals("/ws") || path.startsWith("/ws/");
    }

    private void sendErrorResponse(HttpServletResponse response, int status, String detail) throws IOException {
        response.setStatus(status);
        response.setContentType("application/problem+json"); // Official RFC 9457 Content-Type

        String title = (status == 401) ? "Unauthorized" : "Forbidden";
        String instance = response.getHeader("requestURI"); // or request.getRequestURI() if you pass the request down

        // Formatted to match ProblemDetail RFC 9457
        String json = String.format(
                "{\"type\": \"about:blank\", \"title\": \"%s\", \"status\": %d, \"detail\": \"%s\", \"instance\": \"%s\"}",
                title, status, detail, instance
        );

        response.getWriter().write(json);
    }
}