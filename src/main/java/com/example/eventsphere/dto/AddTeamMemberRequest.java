package com.example.eventsphere.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class AddTeamMemberRequest {

    @NotBlank(message = "Name is required")
    @Size(max = 30, message = "Name must be under 30 characters")
    private String name;

    @NotBlank(message = "Username is required")
    @Size(max = 30, message = "Username must be under 30 characters")
    private String username;

    @NotBlank(message = "Email is required")
    @Email(message = "Please provide a valid email")
    @Size(max = 30, message = "Email must be under 30 characters")
    private String email;

    @NotBlank(message = "Phone number is required")
    @Size(max = 13, message = "Phone Number should be less than 13")
    private String phoneNo;

    @NotBlank(message = "CNIC is required")
    @Size(max = 13, message = "CNIC must be under 13 characters")
    private String cnic;
}