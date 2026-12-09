package com.example.eventsphere.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class RegisterDeviceTokenRequest {

    @NotBlank(message = "Token is required")
    @Size(max = 4096, message = "Token is too long")
    private String token;

    // Optional: defaults to ANDROID when omitted.
    @Pattern(regexp = "(?i)ANDROID|IOS|WEB", message = "Platform must be ANDROID, IOS or WEB")
    private String platform;
}