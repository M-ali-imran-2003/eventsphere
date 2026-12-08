package com.example.eventsphere.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.ArrayList;
import java.util.List;

public class AssistantChatRequest {

    @NotBlank
    @Size(max = 1000)
    private String message;

    @Valid
    @Size(max = 10)
    private List<HistoryItem> history = new ArrayList<>();

    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }
    public List<HistoryItem> getHistory() { return history; }
    public void setHistory(List<HistoryItem> history) { this.history = history == null ? new ArrayList<>() : history; }

    public static class HistoryItem {
        @NotBlank
        @Pattern(regexp = "user|assistant")
        private String role;

        @NotBlank
        @Size(max = 2000)
        private String content;

        public String getRole() { return role; }
        public void setRole(String role) { this.role = role; }
        public String getContent() { return content; }
        public void setContent(String content) { this.content = content; }
    }
}
