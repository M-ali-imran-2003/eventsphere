package com.example.eventsphere.dto;

public record PaymentSettingsResponse(boolean configured, String apiKey,
                                      boolean hasWebhookSecret, String webhookUrl) {
}
