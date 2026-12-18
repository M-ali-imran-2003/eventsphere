package com.example.eventsphere.service;

import com.example.eventsphere.dto.CheckoutRequest;
import com.example.eventsphere.dto.CheckoutResponse;
import com.example.eventsphere.entity.*;
import com.example.eventsphere.enums.*;
import com.example.eventsphere.event.RagIndexRequestedEvent;
import com.example.eventsphere.repository.*;
import com.example.eventsphere.utils.SecurityUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.*;

/** Step 1 of checkout: hold the seats, then send the buyer to Safepay. */
@Slf4j
@Service
@RequiredArgsConstructor
public class CheckoutService {

    private final EventRepository eventRepository;
    private final TicketTierRepository ticketTierRepository;
    private final DiscountCodeRepository discountCodeRepository;
    private final OrderRepository orderRepository;
    private final PaymentAccountRepository paymentAccountRepository;
    private final PaymentService paymentService;
    private final SafepayClient safepay;
    private final TransactionTemplate tx;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;

    @Value("${app.frontend-url}")
    private String frontendUrl;

    @Value("${checkout.hold-minutes}")
    private int holdMinutes;

    public CheckoutResponse processCheckout(UUID eventId, CheckoutRequest request, String key) {
        validate(request);
        if (key == null || !key.matches("[A-Za-z0-9-]{16,64}")) {
            throw new RuntimeException("A valid Idempotency-Key header is required.");
        }
        String hash = hash(eventId, request);
        Order existing = orderRepository.findByIdempotencyKey(key).orElse(null);
        if (existing != null) return replay(existing, request, hash);

        Order order;
        try {
            order = tx.execute(t -> reserve(eventId, request, key, hash)); // committed before calling Safepay
        } catch (RuntimeException e) {
            // A twin request with the same key may have finished first
            return orderRepository.findByIdempotencyKey(key)
                    .map(o -> replay(o, request, hash))
                    .orElseThrow(() -> e);
        }

        if (order.getTotalAmount().signum() == 0) { // free ticket or 100% discount
            paymentService.fulfil(order.getId());
            return response(order, request, null, "Checkout successful! Your tickets have been emailed.");
        }

        try {
            PaymentAccount account = paymentAccountRepository.findById(order.getPaymentAccountId()).orElseThrow();
            String tracker = safepay.createTracker(account, order.getTotalAmount(), order.getOrderReference());
            tx.executeWithoutResult(t ->
                    orderRepository.findById(order.getId()).orElseThrow().setTransactionReference(tracker));
            String url = safepay.checkoutUrl(account, tracker,
                    frontendUrl + "/payment/success", frontendUrl + "/payment/cancel");
            tx.executeWithoutResult(t ->
                    orderRepository.findById(order.getId()).orElseThrow().setCheckoutUrl(url));
            return response(order, request, url, "Continue to payment.");
        } catch (Exception e) {
            log.error("Could not start payment for {}", order.getOrderReference(), e);
            paymentService.release(order.getId(), PaymentStatus.FAILED);
            throw new RuntimeException("Could not start the payment. Please try again.");
        }
    }

    /** Same key again: return the first result and never create a second order. */
    private CheckoutResponse replay(Order found, CheckoutRequest request, String hash) {
        if (!hash.equals(found.getRequestHash())) {
            throw new RuntimeException("This checkout key was already used for a different order.");
        }
        Order order = found.getPaymentStatus() == PaymentStatus.PENDING && found.getTransactionReference() != null
                ? paymentService.confirm(found.getTransactionReference()) // it may be paid already
                : found;
        if (order.getPaymentStatus() == PaymentStatus.SUCCESS) {
            return response(order, request, null, "Checkout already completed.");
        }
        if (order.getPaymentStatus() != PaymentStatus.PENDING) {
            throw new RuntimeException("CHECKOUT_CLOSED: Please start checkout again.");
        }
        if (order.getTotalAmount().signum() == 0) {
            paymentService.fulfil(order.getId());
            return response(order, request, null, "Checkout successful!");
        }
        if (order.getCheckoutUrl() == null) {
            throw new RuntimeException("CHECKOUT_IN_PROGRESS: Please try again in a few seconds.");
        }
        return response(order, request, order.getCheckoutUrl(), "Continue to payment.");
    }

    private String hash(UUID eventId, CheckoutRequest request) {
        try {
            byte[] data = (eventId + objectMapper.writeValueAsString(request))
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(data));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void validate(CheckoutRequest r) {
        if (blank(r.getBuyerName()) || blank(r.getBuyerEmail()) || blank(r.getBuyerPhone()) || blank(r.getBuyerCnic())) {
            throw new RuntimeException("Name, email, phone and CNIC are required.");
        }
        if (r.getBuyerName().length() > 255 || r.getBuyerPhone().length() > 20 || r.getBuyerCnic().length() > 15) {
            throw new RuntimeException("Name, phone or CNIC is too long.");
        }
        if (r.getTicketSelections() == null || r.getTicketSelections().isEmpty()
                || r.getTicketSelections().stream().anyMatch(s -> s.getTierId() == null || s.getQuantity() < 1)) {
            throw new RuntimeException("Select at least one ticket.");
        }
    }

    private Order reserve(UUID eventId, CheckoutRequest request, String key, String hash) {
        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new RuntimeException("Event not found"));
        if (event.getStatus() != EventStatus.PUBLISHED) {
            throw new RuntimeException("Tickets for this event are not on sale.");
        }

        BigDecimal subtotal = BigDecimal.ZERO;
        boolean soldOut = false;

        // Same lock order for everyone, so two buyers cannot deadlock
        List<CheckoutRequest.TicketSelection> selections = request.getTicketSelections().stream()
                .sorted(Comparator.comparing(CheckoutRequest.TicketSelection::getTierId))
                .toList();
        for (CheckoutRequest.TicketSelection s : selections) {
            TicketTier tier = ticketTierRepository.findByIdForUpdate(s.getTierId())
                    .orElseThrow(() -> new RuntimeException("Tier not found"));
            if (!tier.getEventId().equals(eventId)) throw new RuntimeException("Tier does not belong to this event.");
            if (tier.getQuantitySold() + s.getQuantity() > tier.getTotalCapacity()) {
                throw new RuntimeException("Not enough seats available for: " + tier.getTierName());
            }
            subtotal = subtotal.add(tier.getPrice().multiply(BigDecimal.valueOf(s.getQuantity())));
            tier.setQuantitySold(tier.getQuantitySold() + s.getQuantity());
            ticketTierRepository.saveAndFlush(tier);
            if (tier.getQuantitySold() >= tier.getTotalCapacity()) soldOut = true;
        }

        BigDecimal total = subtotal;
        UUID discountCodeId = null;
        if (!blank(request.getPromoCode())) {
            DiscountCode code = discountCodeRepository
                    .findForUpdateByCode(request.getPromoCode().trim().toUpperCase(), eventId)
                    .orElseThrow(() -> new RuntimeException("Invalid or expired promo code."));
            boolean expired = code.getValidUntil() != null && code.getValidUntil().isBefore(LocalDateTime.now());
            if (code.getStatus() != AppStatus.ACTIVE || expired || code.getTimesUsed() >= code.getMaxUses()) {
                throw new RuntimeException("Promo code is no longer valid or has reached its usage limit.");
            }
            BigDecimal off = subtotal.multiply(code.getDiscountValue().movePointLeft(2))
                    .setScale(2, RoundingMode.HALF_UP);
            total = subtotal.subtract(off).max(BigDecimal.ZERO);
            code.setTimesUsed(code.getTimesUsed() + 1);
            discountCodeId = code.getId();
        }

        Order order = new Order();
        order.setIdempotencyKey(key);
        order.setRequestHash(hash);
        order.setOrderReference(SecurityUtil.generateHumanReadableId("ORD"));
        order.setEventId(eventId);
        order.setTotalAmount(total.setScale(2, RoundingMode.HALF_UP));
        order.setSubtotalAmount(subtotal.setScale(2, RoundingMode.HALF_UP));
        order.setDiscountCodeId(discountCodeId);
        order.setPaymentStatus(PaymentStatus.PENDING);
        order.setBuyerName(request.getBuyerName().trim());
        order.setBuyerEmail(request.getBuyerEmail().trim());
        order.setBuyerPhone(request.getBuyerPhone().trim());
        order.setBuyerCnic(request.getBuyerCnic().trim());
        order.setExpiresAt(LocalDateTime.now().plusMinutes(holdMinutes));
        try {
            order.setCheckoutPayload(objectMapper.writeValueAsString(request));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }

        if (total.signum() > 0) {
            PaymentAccount account = paymentAccountRepository
                    .findByOrganizationIdAndActiveTrue(event.getOrganizationId())
                    .orElseThrow(() -> new RuntimeException("The organizer has not set up payments yet."));
            order.setPaymentAccountId(account.getId());
            order.setGatewayId(account.getGatewayId());
        }

        if (soldOut) eventPublisher.publishEvent(new RagIndexRequestedEvent(eventId));
        return orderRepository.save(order);
    }

    private CheckoutResponse response(Order order, CheckoutRequest request, String url, String message) {
        return CheckoutResponse.builder()
                .success(url == null) // true only when the order is already complete
                .orderReference(order.getOrderReference())
                .totalPaid(order.getTotalAmount())
                .subtotal(order.getSubtotalAmount())
                .discountAmount(order.getSubtotalAmount().subtract(order.getTotalAmount()))
                .totalTickets(request.getTicketSelections().stream().mapToInt(CheckoutRequest.TicketSelection::getQuantity).sum())
                .receiptEmail(order.getBuyerEmail())
                .paymentRequired(url != null)
                .checkoutUrl(url)
                .message(message)
                .build();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
