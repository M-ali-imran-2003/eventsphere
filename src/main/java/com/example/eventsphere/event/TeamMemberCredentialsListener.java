package com.example.eventsphere.event;

import com.example.eventsphere.service.EmailService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Slf4j
@Component
@RequiredArgsConstructor
public class TeamMemberCredentialsListener {

    private final EmailService emailService;

    @Async("taskExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void handle(TeamMemberCredentialsEvent event) {
        try {
            String subject;
            String body;
            if (event.passwordReset()) {
                subject = "Your EventSphere password was reset";
                body = "Hi " + event.name() + ",\n\n"
                        + "The owner of " + event.organizationName() + " reset your EventSphere password.\n\n"
                        + "Username: " + event.username() + "\n"
                        + "Temporary password: " + event.temporaryPassword() + "\n\n"
                        + "Please log in and change your password from your profile.";
            } else {
                subject = "You have been added to " + event.organizationName() + " on EventSphere";
                body = "Hi " + event.name() + ",\n\n"
                        + "You have been added to " + event.organizationName() + " on EventSphere as a team member.\n\n"
                        + "Username: " + event.username() + "\n"
                        + "Temporary password: " + event.temporaryPassword() + "\n\n"
                        + "Please log in and change your password from your profile.\n"
                        + "If you did not expect this email, you can ignore it.";
            }
            emailService.sendEmail(event.email(), subject, body);
        } catch (Exception e) {
            // Never let a mail problem affect the caller; the owner still has the password from the API response.
            log.error("Failed to send team member credentials email to {}: {}", event.email(), e.getMessage());
        }
    }
}