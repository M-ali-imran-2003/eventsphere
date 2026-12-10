package com.example.eventsphere.event;

import com.example.eventsphere.enums.AppStatus;
import com.example.eventsphere.service.NotificationRecipients;
import com.example.eventsphere.service.NotificationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Turns application events into push notifications.
 * AFTER_COMMIT (only real, committed changes) + @Async (never slows the caller) + try/catch (never throws).
 */
@Slf4j
@Component
public class PushNotificationListener {

    private final NotificationService notificationService;
    private final NotificationRecipients recipients;
    private final String currencyLabel;

    public PushNotificationListener(NotificationService notificationService,
                                    NotificationRecipients recipients,
                                    @Value("${app.currency-label:PKR}") String currencyLabel) {
        this.notificationService = notificationService;
        this.recipients = recipients;
        this.currencyLabel = currencyLabel;
    }

    // ---------------- checkout: NEW_ORDER, TIER_SOLD_OUT, EVENT_ALMOST_FULL ----------------

    @Async("taskExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onCheckoutCompleted(CheckoutCompletedEvent e) {
        try {
            List<UUID> owners = recipients.owners(e.organizationId());
            log.info("Push NEW_ORDER for order {}: {} owner(s)", e.orderReference(), owners.size());
            if (owners.isEmpty()) {
                return;
            }

            String eventTitle = nz(e.eventTitle(), "your event");
            String buyer = nz(e.buyerName(), "A customer");
            String tickets = e.ticketCount() == 1 ? "1 ticket" : e.ticketCount() + " tickets";
            boolean paid = e.orderAmount() != null && e.orderAmount().signum() > 0;

            // One push per order. It also covers the wallet credit (no separate wallet push).
            String body = paid
                    ? buyer + " bought " + tickets + " for " + eventTitle + " - "
                    + currencyLabel + " " + formatAmount(e.orderAmount()) + ". Added to your wallet."
                    : buyer + " registered " + tickets + " for " + eventTitle + ".";

            Map<String, String> data = new LinkedHashMap<>();
            data.put("type", "NEW_ORDER");
            data.put("eventId", String.valueOf(e.eventId()));
            data.put("orderId", String.valueOf(e.orderId()));
            data.put("orderReference", nz(e.orderReference(), ""));
            data.put("amount", e.orderAmount() == null ? "0" : e.orderAmount().toPlainString());
            data.put("tickets", String.valueOf(e.ticketCount()));
            notificationService.sendToUsersNow(owners, "New order", body, data);

            for (CheckoutCompletedEvent.SoldOutTier tier : e.soldOutTiers()) {
                log.info("Push TIER_SOLD_OUT for tier {} of event {}", tier.tierId(), e.eventId());
                Map<String, String> soldOut = new LinkedHashMap<>();
                soldOut.put("type", "TIER_SOLD_OUT");
                soldOut.put("eventId", String.valueOf(e.eventId()));
                soldOut.put("tierId", String.valueOf(tier.tierId()));
                soldOut.put("tierName", nz(tier.tierName(), ""));
                notificationService.sendToUsersNow(owners, "Tier sold out",
                        nz(tier.tierName(), "A ticket tier") + " is sold out for " + eventTitle + ".", soldOut);
            }

            if (e.crossedAlmostFull()) {
                log.info("Push EVENT_ALMOST_FULL for event {} ({}%)", e.eventId(), e.soldPercent());
                Map<String, String> almostFull = new LinkedHashMap<>();
                almostFull.put("type", "EVENT_ALMOST_FULL");
                almostFull.put("eventId", String.valueOf(e.eventId()));
                almostFull.put("percent", String.valueOf(e.soldPercent()));
                notificationService.sendToUsersNow(owners, "Event almost full",
                        eventTitle + " is " + e.soldPercent() + "% sold.", almostFull);
            }
        } catch (Exception ex) {
            log.error("Checkout notifications failed for order {}: {}", e.orderReference(), ex.getMessage(), ex);
        }
    }

    // ---------------- organization status: ORG_STATUS_CHANGED ----------------

    @Async("taskExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onOrganizationStatusChanged(OrganizationStatusChangedEvent e) {
        try {
            List<UUID> owners = recipients.owners(e.organizationId());
            log.info("Push ORG_STATUS_CHANGED for organization {} ({}): {} owner(s)",
                    e.organizationId(), e.status(), owners.size());
            if (owners.isEmpty()) {
                return;
            }

            String orgName = nz(e.organizationName(), "Your organization");
            String body = e.status() == AppStatus.ACTIVE
                    ? "Your organization " + orgName + " is now active."
                    : "Your organization " + orgName + " has been deactivated by an administrator.";

            Map<String, String> data = new LinkedHashMap<>();
            data.put("type", "ORG_STATUS_CHANGED");
            data.put("organizationId", String.valueOf(e.organizationId()));
            data.put("status", String.valueOf(e.status()));
            notificationService.sendToUsersNow(owners, "Organization status updated", body, data);
        } catch (Exception ex) {
            log.error("Organization status notification failed for {}: {}", e.organizationId(), ex.getMessage(), ex);
        }
    }

    // ---------------- scheduler: EVENT_STARTING_SOON ----------------

    @Async("taskExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onEventStartingSoon(EventStartingSoonEvent e) {
        try {
            List<UUID> members = recipients.allMembers(e.organizationId());
            log.info("Push EVENT_STARTING_SOON for event {}: {} member(s)", e.eventId(), members.size());
            if (members.isEmpty()) {
                return;
            }

            String time = e.startDateTime() == null
                    ? "soon"
                    : "at " + e.startDateTime().format(DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH));

            Map<String, String> data = new LinkedHashMap<>();
            data.put("type", "EVENT_STARTING_SOON");
            data.put("eventId", String.valueOf(e.eventId()));
            notificationService.sendToUsersNow(members, "Event starting soon",
                    nz(e.title(), "Your event") + " starts " + time + ".", data);
        } catch (Exception ex) {
            log.error("Starting-soon notification failed for event {}: {}", e.eventId(), ex.getMessage(), ex);
        }
    }

    // ---------------- helpers ----------------

    private String formatAmount(BigDecimal amount) {
        String pattern = amount.stripTrailingZeros().scale() > 0 ? "#,##0.00" : "#,##0";
        return new DecimalFormat(pattern, DecimalFormatSymbols.getInstance(Locale.US)).format(amount);
    }

    private String nz(String value, String fallback) {
        return (value == null || value.isBlank()) ? fallback : value;
    }
}