package com.example.eventsphere.dto;

import lombok.Data;

@Data
public class PaymentSettingsRequest {
    private String apiKey;
    private String secretKey;
    private String webhookSecret;
}
