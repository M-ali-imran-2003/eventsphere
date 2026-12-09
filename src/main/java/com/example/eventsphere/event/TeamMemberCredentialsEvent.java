package com.example.eventsphere.event;

/** Published inside the transaction; the email is sent only AFTER the commit. */
public record TeamMemberCredentialsEvent(
        String email,
        String name,
        String organizationName,
        String username,
        String temporaryPassword,
        boolean passwordReset
) {
    // Records print every field by default; never let the password reach a log line.
    @Override
    public String toString() {
        return "TeamMemberCredentialsEvent[email=" + email + ", passwordReset=" + passwordReset + "]";
    }
}