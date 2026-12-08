package com.example.eventsphere.service;

import com.example.eventsphere.dto.AssistantChatRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Talks to the separate Python assistant service.
 * - Sends the organizer's OWN token, so every backend call the assistant makes is checked by your normal security.
 * - Blocks any proposed action that is not on the allow-list (second wall, after Python's own policy.py).
 * - Rate limit per user, and (streaming) only ONE open answer per user and a small fixed number of streams overall,
 *   so a busy moment returns a polite 503 instead of overloading the server.
 * It never executes a proposed action. The dashboard does that after the organizer clicks Confirm.
 */
@Service
public class OrganizerAssistantService {

    private static final Logger log = LoggerFactory.getLogger(OrganizerAssistantService.class);
    private static final int MAX_PER_MINUTE = 20;
    private static final String UUID = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";
    private static final String ERROR_JSON = "{\"message\":\"The assistant is unavailable right now. Please try again.\"}";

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

    // Streaming: a small, fixed pool (4-16 workers, 16 waiting). More than that is refused with 503, not queued forever.
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(
            4, 16, 60L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(16), new ThreadPoolExecutor.AbortPolicy());
    private final Set<String> active = ConcurrentHashMap.newKeySet();

    @Value("${assistant.service.url:}")
    private String baseUrl;

    @Value("${assistant.service.api-key:}")
    private String apiKey;

    public OrganizerAssistantService(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    // ------------------------------------------------------------------ normal JSON answer (unchanged behaviour)
    public JsonNode chat(String userKey, String authorization, AssistantChatRequest request) {
        ensureConfigured();
        checkRateLimit(userKey);
        final String bearer = bearerOf(authorization);
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url("/assistant/chat")))
                    .timeout(Duration.ofSeconds(55))
                    .header("Content-Type", "application/json")
                    .header("X-Internal-Key", apiKey)
                    .header("Authorization", bearer)
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(request)))
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) {
                String b = res.body() == null ? "" : res.body();
                log.warn("Assistant service returned HTTP {}: {}", res.statusCode(), b.substring(0, Math.min(200, b.length())));
                throw unavailable();
            }
            JsonNode body = mapper.readTree(res.body());
            ObjectNode out = mapper.createObjectNode();
            out.put("answer", body.path("answer").asText(""));
            out.set("actions", filterActions(body.path("actions")));
            return out;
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

    // ------------------------------------------------------------------ streaming answer (Server-Sent Events)
    public SseEmitter chatStream(String userKey, String authorization, AssistantChatRequest request) {
        ensureConfigured();
        checkRateLimit(userKey);
        final String bearer = bearerOf(authorization);
        if (!active.add(userKey)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Please wait for the previous answer to finish.");
        }
        SseEmitter emitter = new SseEmitter(120_000L);
        emitter.onTimeout(emitter::complete);
        try {
            executor.execute(() -> relay(userKey, bearer, request, emitter));
        } catch (RejectedExecutionException e) {
            active.remove(userKey);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The assistant is busy. Please try again in a moment.");
        }
        return emitter;   // the request thread is released here; a worker keeps relaying
    }

    private void relay(String userKey, String bearer, AssistantChatRequest request, SseEmitter emitter) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url("/assistant/chat/stream")))
                    .timeout(Duration.ofSeconds(90))
                    .header("Content-Type", "application/json")
                    .header("Accept", "text/event-stream")
                    .header("X-Internal-Key", apiKey)
                    .header("Authorization", bearer)
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(request)))
                    .build();
            HttpResponse<Stream<String>> res = http.send(req, HttpResponse.BodyHandlers.ofLines());
            try (Stream<String> lines = res.body()) {      // closing this also cancels the call to Python if the user left
                if (res.statusCode() != 200) {
                    String first = lines.limit(3).reduce("", (a, b) -> a + b);
                    log.warn("Assistant stream returned HTTP {}: {}", res.statusCode(), first.substring(0, Math.min(200, first.length())));
                    sendQuietly(emitter, "error", ERROR_JSON);
                } else {
                    pump(lines, emitter);
                }
            }
        } catch (IOException | IllegalStateException e) {
            log.debug("Assistant stream ended early: {}", e.getClass().getSimpleName());   // usually: the user closed the page
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("Assistant stream failed: {}", e.getClass().getSimpleName());
            sendQuietly(emitter, "error", ERROR_JSON);
        } finally {
            active.remove(userKey);
            try { emitter.complete(); } catch (Exception ignored) { }
        }
    }

    /** Reads Python's event lines and forwards each event to the browser. Proposed actions are re-checked here. */
    private void pump(Stream<String> lines, SseEmitter emitter) throws IOException {
        String event = "message";
        StringBuilder data = new StringBuilder();
        long deadline = System.currentTimeMillis() + 100_000;
        for (Iterator<String> it = lines.iterator(); it.hasNext(); ) {
            if (System.currentTimeMillis() > deadline) {
                sendQuietly(emitter, "error", ERROR_JSON);
                return;
            }
            String line = it.next();
            if (line.startsWith("event:")) {
                event = line.substring(6).trim();
            } else if (line.startsWith("data:")) {
                if (data.length() > 0) data.append('\n');
                data.append(line.substring(5).trim());
            } else if (line.isEmpty()) {
                if (data.length() > 0) {
                    String payload = "actions".equals(event) ? guardActionsPayload(data.toString()) : data.toString();
                    emitter.send(SseEmitter.event().name(event).data(payload));
                }
                event = "message";
                data.setLength(0);
            }
        }
    }

    private String guardActionsPayload(String json) {
        try {
            ObjectNode out = mapper.createObjectNode();
            out.set("actions", filterActions(mapper.readTree(json).path("actions")));
            return mapper.writeValueAsString(out);
        } catch (Exception e) {
            return "{\"actions\":[]}";
        }
    }

    private void sendQuietly(SseEmitter emitter, String name, String json) {
        try {
            emitter.send(SseEmitter.event().name(name).data(json));
        } catch (Exception ignored) {
            // client already gone
        }
    }

    // ------------------------------------------------------------------ shared helpers
    private ArrayNode filterActions(JsonNode actions) {
        ArrayNode ok = mapper.createArrayNode();
        for (JsonNode a : actions) {
            String method = a.path("method").asText("");
            String path = a.path("path").asText("");
            if (isAllowed(method, path)) {
                ok.add(a);
            } else {
                log.warn("Blocked assistant action {} {}", method, path);
            }
        }
        return ok;
    }

    private boolean isAllowed(String method, String path) {
        return ALLOWED.stream().anyMatch(x -> x.method().equals(method) && x.path().matcher(path).matches());
    }

    private void ensureConfigured() {
        if (baseUrl == null || baseUrl.isBlank() || apiKey == null || apiKey.isBlank()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The assistant is not configured.");
        }
    }

    private String url(String path) {
        return baseUrl.replaceAll("/+$", "") + path;
    }

    private String bearerOf(String authorization) {
        if (authorization == null || authorization.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Missing token.");
        }
        return authorization.regionMatches(true, 0, "Bearer ", 0, 7) ? authorization : "Bearer " + authorization;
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
