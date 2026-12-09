package com.example.eventsphere.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class RemoveDeviceTokenRequest {

    @NotBlank(message = "Token is required")
    @Size(max = 4096, message = "Token is too long")
    private String token;
}