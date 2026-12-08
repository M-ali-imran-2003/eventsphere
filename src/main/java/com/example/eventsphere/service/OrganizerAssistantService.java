package com.example.eventsphere.service;

import com.example.eventsphere.dto.AssistantChatRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Talks to the separate Python assistant service.
 * - Sends the organizer's OWN token, so every backend call the assistant makes is checked by your normal security.
 * - Blocks any proposed action that is not on the allow-list (second wall, after Python's own policy.py).
 * - Simple per-user rate limit.
 * It never executes a proposed action. The dashboard does that after the organizer clicks Confirm.
 */
@Service
public class OrganizerAssistantService {

    private static final Logger log = LoggerFactory.getLogger(OrganizerAssistantService.class);
    private static final int MAX_PER_MINUTE = 20;
    private static final String UUID = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";

    private record Allowed(String method, Pattern path) {}

    // Keep identical to ALLOWED_ACTIONS in policy.py. Nothing under /api/admin or /api/users is here.
    private static final List<Allowed> ALLOWED = List.of(
            new Allowed("POST",  Pattern.compile("^/api/event/add-discount/" + UUID + "$")),
            new Allowed("PATCH", Pattern.compile("^/api/event/toggle-discount-status/" + UUID + "/" + UUID + "$")),
            new Allowed("POST",  Pattern.compile("^/api/event/add-ticket-tier/" + UUID + "$")),
            new Allowed("PATCH", Pattern.compile("^/api/event/update-ticket-tier/" + UUID + "/" + UUID + "$")),
            new Allowed("POST",  Pattern.compile("^/api/event/create-draft/" + UUID + "$")),
            new Allowed("PATCH", Pattern.compile("^/api/event/update-event/" + UUID + "$")),
            new Allowed("POST",  Pattern.compile("^/api/event/send-broadcast-email/" + UUID + "$")),
            new Allowed("POST",  Pattern.compile("^/api/event/publish/" + UUID + "$")),
            new Allowed("POST",  Pattern.compile("^/api/event/unpublish/" + UUID + "$"))
    );

    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final Map<String, Deque<Long>> hits = new ConcurrentHashMap<>();

    @Value("${assistant.service.url:}")
    private String baseUrl;

    @Value("${assistant.service.api-key:}")
    private String apiKey;

    public OrganizerAssistantService(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public JsonNode chat(String userKey, String authorization, AssistantChatRequest request) {
        if (baseUrl == null || baseUrl.isBlank() || apiKey == null || apiKey.isBlank()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The assistant is not configured.");
        }
        checkRateLimit(userKey);
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl.replaceAll("/+$", "") + "/assistant/chat"))
                    .timeout(Duration.ofSeconds(55))
                    .header("Content-Type", "application/json")
                    .header("X-Internal-Key", apiKey)
                    .header("Authorization", authorization)
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(request)))
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) {
                log.warn("Assistant service returned HTTP {}", res.statusCode());
                throw unavailable();
            }
            return guard(mapper.readTree(res.body()));
        } catch (ResponseStatusException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (Exception e) {
            log.warn("Assistant call failed: {}", e.getClass().getSimpleName());   // never log the token
            throw unavailable();
        }
    }

    private JsonNode guard(JsonNode body) {
        ObjectNode out = mapper.createObjectNode();
        out.put("answer", body.path("answer").asText(""));
        ArrayNode actions = out.putArray("actions");
        for (JsonNode a : body.path("actions")) {
            String method = a.path("method").asText("");
            String path = a.path("path").asText("");
            if (isAllowed(method, path)) {
                actions.add(a);
            } else {
                log.warn("Blocked assistant action {} {}", method, path);
            }
        }
        return out;
    }

    private boolean isAllowed(String method, String path) {
        return ALLOWED.stream().anyMatch(x -> x.method().equals(method) && x.path().matcher(path).matches());
    }

    private void checkRateLimit(String userKey) {
        long now = System.currentTimeMillis();
        Deque<Long> q = hits.computeIfAbsent(userKey, k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && now - q.peekFirst() > 60_000) q.pollFirst();
            if (q.size() >= MAX_PER_MINUTE) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many messages. Please wait a minute.");
            }
            q.addLast(now);
        }
    }

    private ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The assistant is unavailable right now. Please try again.");
    }
}
