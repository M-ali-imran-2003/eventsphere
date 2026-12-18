package com.example.eventsphere.service;

import com.example.eventsphere.dto.CheckoutRequest;
import com.example.eventsphere.entity.*;
import com.example.eventsphere.enums.*;
import com.example.eventsphere.event.CheckoutCompletedEvent;
import com.example.eventsphere.event.RagIndexRequestedEvent;
import com.example.eventsphere.repository.*;
import com.example.eventsphere.utils.SecurityUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

/** Everything that happens after a payment session exists. Safe to call many times. */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentService {

    private final OrderRepository orderRepository;
    private final PaymentAccountRepository paymentAccountRepository;
    private final TicketTierRepository ticketTierRepository;
    private final DiscountCodeRepository discountCodeRepository;
    private final UserRepository userRepository;
    private final AttendeeTicketRepository attendeeTicketRepository;
    private final SubEventRegistrationRepository registrationRepository;
    private final WalletTransactionRepository walletRepository;
    private final EventRepository eventRepository;
    private final PasswordEncoder passwordEncoder;
    private final TicketService ticketService;
    private final TicketDeliveryService ticketDeliveryService;
    private final SafepayClient safepay;
    private final TransactionTemplate tx;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;

    /** Asks Safepay whether the tracker is paid, and issues tickets if it is. */
    public Order confirm(String tracker) {
        Order order = orderRepository.findByTransactionReference(tracker)
                .orElseThrow(() -> new RuntimeException("Order not found"));
        if (order.getPaymentStatus() == PaymentStatus.SUCCESS
                || order.getPaymentStatus() == PaymentStatus.NEEDS_REFUND
                || order.getPaymentAccountId() == null) {
            return order;
        }
        PaymentAccount account = paymentAccountRepository.findById(order.getPaymentAccountId()).orElseThrow();
        SafepayClient.TrackerStatus status = safepay.fetch(account, tracker); // no DB lock held here
        if (!status.paid()) return order;

        if (status.amount() != SafepayClient.paisa(order.getTotalAmount()) || !"PKR".equals(status.currency())) {
            log.error("Amount mismatch on {}: Safepay says {} {}", order.getOrderReference(), status.amount(), status.currency());
            release(order.getId(), PaymentStatus.NEEDS_REFUND);
        } else {
            fulfil(order.getId());
        }
        return orderRepository.findById(order.getId()).orElseThrow();
    }

        /** Webhooks for trackers we don't know (for example Safepay's test button) are ignored. */
    public void confirmFromWebhook(String tracker) {
        if (tracker.isBlank() || orderRepository.findByTransactionReference(tracker).isEmpty()) {
            log.warn("Ignoring webhook for unknown tracker '{}'", tracker);
            return;
        }
        confirm(tracker);
    }

    /** Creates the buyer, tickets and wallet record. Only call for a paid or free order. */
    public void fulfil(UUID orderId) {
        tx.executeWithoutResult(t -> {
            Order order = orderRepository.findByIdForUpdate(orderId).orElseThrow();
            PaymentStatus before = order.getPaymentStatus();
            if (before == PaymentStatus.SUCCESS || before == PaymentStatus.NEEDS_REFUND) return;

            CheckoutRequest request = readPayload(order);

            // Paid after the hold was released: take the seats again if they are still free
            if (before != PaymentStatus.PENDING && !holdAgain(order, request)) {
                order.setPaymentStatus(PaymentStatus.NEEDS_REFUND);
                order.setFailureReason("Paid after the seats were released and sold");
                return;
            }

            // 1. Buyer account
            User existing = userRepository.findByEmail(order.getBuyerEmail()).orElse(null);
            final boolean isNewUser = existing == null;
            final String tempPassword = isNewUser ? SecurityUtil.generateTempPassword() : null;
            final User buyer = isNewUser ? createBuyer(order, tempPassword) : existing;
            order.setBuyerId(buyer.getId());

            // 2. Tickets and sub-event registrations
            int quantity = 0;
            for (CheckoutRequest.TicketSelection selection : request.getTicketSelections()) {
                for (int i = 0; i < selection.getQuantity(); i++) {
                    AttendeeTicket ticket = new AttendeeTicket();
                    ticket.setOrderId(order.getId());
                    ticket.setTierId(selection.getTierId());
                    ticket.setTicketReference(SecurityUtil.generateHumanReadableId("TKT"));
                    ticket.setAssignedName(order.getBuyerName());
                    ticket.setAssignedCnic(order.getBuyerCnic());
                    ticket.setAssignedPhone(order.getBuyerPhone());
                    ticket.setAssignedEmail(buyer.getEmail());
                    ticket.setQrCodeHash(UUID.randomUUID().toString());
                    ticket.setCheckedIn(false);
                    AttendeeTicket saved = attendeeTicketRepository.saveAndFlush(ticket);
                    quantity++;

                    if (request.getSelectedSubEventIds() == null) continue;
                    for (UUID subEventId : request.getSelectedSubEventIds()) {
                        SubEventRegistration registration = new SubEventRegistration();
                        registration.setTicketId(saved.getId());
                        registration.setSubEventId(subEventId);
                        registrationRepository.saveAndFlush(registration);
                    }
                }
            }

            order.setPaymentStatus(PaymentStatus.SUCCESS);
            order.setPaidAt(LocalDateTime.now());
            order.setFailureReason(null);
            order.setTicketEmailNextTry(LocalDateTime.now()); // marks the email as still to be sent

            // 3. Wallet: a record of sales, the money itself is in the organizer's Safepay account
            Event event = eventRepository.findById(order.getEventId()).orElseThrow();
            if (order.getTotalAmount().signum() > 0) {
                WalletTransactions entry = new WalletTransactions();
                entry.setOrganizationId(event.getOrganizationId());
                entry.setAmount(order.getTotalAmount());
                entry.setTransactionType(TransactionType.CREDIT);
                entry.setDescription("Revenue from Order: " + order.getOrderReference());
                entry.setReferenceId(order.getId());
                entry.setStatus(PaymentStatus.SUCCESS);
                walletRepository.save(entry);
            }

            publishCompleted(event, order, request, quantity);

            // 4. Email only after everything is saved
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    ticketDeliveryService.deliver(order.getId());
                    if (isNewUser) ticketService.sendWelcomeAsync(buyer, tempPassword);
                }
            });
        });
    }

    /** Gives back held seats and the promo use. Does nothing unless the order is still PENDING. */
    public void release(UUID orderId, PaymentStatus finalStatus) {
        tx.executeWithoutResult(t -> {
            Order order = orderRepository.findByIdForUpdate(orderId).orElseThrow();
            if (order.getPaymentStatus() != PaymentStatus.PENDING) return;
            boolean reopened = false;
            for (CheckoutRequest.TicketSelection s : sorted(readPayload(order))) {
                TicketTier tier = ticketTierRepository.findByIdForUpdate(s.getTierId()).orElse(null);
                if (tier == null) continue;
                if (tier.getQuantitySold() >= tier.getTotalCapacity()) reopened = true;
                tier.setQuantitySold(Math.max(0, tier.getQuantitySold() - s.getQuantity()));
            }
            if (order.getDiscountCodeId() != null) {
                discountCodeRepository.findForUpdateById(order.getDiscountCodeId())
                        .ifPresent(c -> c.setTimesUsed(Math.max(0, c.getTimesUsed() - 1)));
            }
            order.setPaymentStatus(finalStatus);
            if (reopened) {
                eventPublisher.publishEvent(new RagIndexRequestedEvent(order.getEventId()));
            }
        });
    }

    private boolean holdAgain(Order order, CheckoutRequest request) {
        List<CheckoutRequest.TicketSelection> selections = sorted(request);
        Map<UUID, Integer> wanted = new LinkedHashMap<>();
        selections.forEach(s -> wanted.merge(s.getTierId(), s.getQuantity(), Integer::sum));
        List<TicketTier> tiers = new ArrayList<>();
        for (Map.Entry<UUID, Integer> e : wanted.entrySet()) {
            TicketTier tier = ticketTierRepository.findByIdForUpdate(e.getKey()).orElse(null);
            if (tier == null || tier.getQuantitySold() + e.getValue() > tier.getTotalCapacity()) return false;
            tiers.add(tier);
        }
        tiers.forEach(tier -> tier.setQuantitySold(tier.getQuantitySold() + wanted.get(tier.getId())));
        if (order.getDiscountCodeId() != null) {
            discountCodeRepository.findForUpdateById(order.getDiscountCodeId())
                    .ifPresent(c -> c.setTimesUsed(c.getTimesUsed() + 1));
        }
        return true;
    }

    private User createBuyer(Order order, String tempPassword) {
        String email = order.getBuyerEmail();
        String prefix = email.split("@")[0];
        User user = new User();
        user.setName(cut(order.getBuyerName(), 30));
        user.setUsername(cut(prefix, 15) + "_" + UUID.randomUUID().toString().substring(0, 4));
        user.setEmail(email);
        // phone and cnic are unique on users: leave empty if another account has them.
        // The values typed for this purchase are saved on the order and tickets anyway.
        if (!userRepository.existsByPhoneNo(order.getBuyerPhone())) user.setPhoneNo(order.getBuyerPhone());
        if (!userRepository.existsByCnic(order.getBuyerCnic())) user.setCnic(order.getBuyerCnic());
        user.setPassword(passwordEncoder.encode(tempPassword));
        user.setRole(UserRole.ATTENDEE);
        user.setStatus(UserStatus.ACTIVE);
        user.setCreatedAt(LocalDateTime.now());
        user.setModifiedAt(LocalDateTime.now());
        return userRepository.saveAndFlush(user);
    }

    /** Same notification your old checkout sent. A problem here never breaks a purchase. */
    private void publishCompleted(Event event, Order order, CheckoutRequest request, int quantity) {
        try {
            Set<UUID> bought = new HashSet<>();
            request.getTicketSelections().forEach(s -> bought.add(s.getTierId()));
            List<CheckoutCompletedEvent.SoldOutTier> soldOut = new ArrayList<>();
            long capacity = 0;
            long sold = 0;
            for (TicketTier tier : ticketTierRepository.findByEventId(event.getId())) {
                int c = tier.getTotalCapacity() == null ? 0 : tier.getTotalCapacity();
                int s = tier.getQuantitySold() == null ? 0 : tier.getQuantitySold();
                capacity += c;
                sold += s;
                if (bought.contains(tier.getId()) && s >= c) {
                    soldOut.add(new CheckoutCompletedEvent.SoldOutTier(tier.getId(), tier.getTierName()));
                }
            }
            boolean almostFull = capacity > 0 && (sold - quantity) * 100 < capacity * 90 && sold * 100 >= capacity * 90;
            int percent = capacity > 0 ? (int) (sold * 100 / capacity) : 0;
            eventPublisher.publishEvent(new CheckoutCompletedEvent(
                    event.getId(), event.getOrganizationId(), event.getTitle(), order.getId(),
                    order.getOrderReference(), order.getBuyerName(), quantity, order.getTotalAmount(),
                    List.copyOf(soldOut), sold, capacity, almostFull, percent));
        } catch (Exception e) {
            log.error("Could not publish checkout notification for order {}", order.getOrderReference(), e);
        }
    }

    private CheckoutRequest readPayload(Order order) {
        try {
            return objectMapper.readValue(order.getCheckoutPayload(), CheckoutRequest.class);
        } catch (Exception e) {
            throw new IllegalStateException("Bad checkout payload on order " + order.getOrderReference(), e);
        }
    }

    private static List<CheckoutRequest.TicketSelection> sorted(CheckoutRequest request) {
        return request.getTicketSelections().stream()
                .sorted(Comparator.comparing(CheckoutRequest.TicketSelection::getTierId))
                .toList();
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
