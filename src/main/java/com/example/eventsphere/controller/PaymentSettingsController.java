package com.example.eventsphere.controller;

import com.example.eventsphere.dto.PaymentSettingsRequest;
import com.example.eventsphere.dto.PaymentSettingsResponse;
import com.example.eventsphere.service.PaymentSettingsService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/organization/{organizationId}/payment-settings")
@PreAuthorize("hasRole('ORGANIZER')")
@RequiredArgsConstructor
public class PaymentSettingsController {

    private final PaymentSettingsService service;

    @GetMapping
    public PaymentSettingsResponse get(@PathVariable UUID organizationId) {
        return service.get(organizationId);
    }

    @PutMapping
    public PaymentSettingsResponse save(@PathVariable UUID organizationId, @RequestBody PaymentSettingsRequest request) {
        return service.save(organizationId, request);
    }

    @DeleteMapping
    public void remove(@PathVariable UUID organizationId) {
        service.remove(organizationId);
    }
}
