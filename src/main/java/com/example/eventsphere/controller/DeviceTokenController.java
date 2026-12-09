package com.example.eventsphere.controller;

import com.example.eventsphere.dto.RegisterDeviceTokenRequest;
import com.example.eventsphere.dto.RemoveDeviceTokenRequest;
import com.example.eventsphere.entity.User;
import com.example.eventsphere.service.DeviceTokenService;
import com.example.eventsphere.service.NotificationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.Map;

@RestController
@RequestMapping("/api/users/device-token")
@RequiredArgsConstructor
@Slf4j
public class DeviceTokenController {

    private final DeviceTokenService deviceTokenService;
    private final NotificationService notificationService;

    @PostMapping("/register")
    public ResponseEntity<Map<String, String>> register(
            @AuthenticationPrincipal User user,
            @Valid @RequestBody RegisterDeviceTokenRequest request) {

        deviceTokenService.register(user.getId(), request.getToken(), request.getPlatform());
        return ResponseEntity.ok(Map.of(
                "message", "Device token registered",
                "status", "Success"
        ));
    }

    @DeleteMapping("/remove")
    public ResponseEntity<Map<String, String>> remove(
            @AuthenticationPrincipal User user,
            @Valid @RequestBody RemoveDeviceTokenRequest request) {

        deviceTokenService.remove(user.getId(), request.getToken());
        return ResponseEntity.ok(Map.of(
                "message", "Device token removed",
                "status", "Success"
        ));
    }

    @PostMapping("/test")
    public ResponseEntity<?> sendTestPush(@AuthenticationPrincipal User user) {
        long waitSeconds = deviceTokenService.acquireTestSlot(user.getId());
        if (waitSeconds > 0) {
            // GlobalExceptionHandler turns every RuntimeException into 400, so build the 429 here.
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS,
                    "Please wait " + waitSeconds + " second(s) before sending another test notification.");
            problem.setTitle("Too Many Requests");
            problem.setInstance(URI.create("/api/users/device-token/test"));
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .header(HttpHeaders.RETRY_AFTER, String.valueOf(waitSeconds))
                    .body(problem);
        }

        NotificationService.SendResult result = notificationService.sendNow(
                user.getId(),
                "EventSphere test",
                "Push notifications are working.",
                Map.of("type", "TEST"));

        return ResponseEntity.ok(Map.of(
                "sent", result.sent(),
                "tokens", result.tokens(),
                "fcmEnabled", notificationService.isEnabled()
        ));
    }
}