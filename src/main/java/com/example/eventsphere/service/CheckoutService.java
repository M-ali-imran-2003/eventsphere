package com.example.eventsphere.service;

import com.example.eventsphere.dto.CheckoutRequest;
import com.example.eventsphere.dto.CheckoutResponse;
import com.example.eventsphere.dto.PaymentResult;
import com.example.eventsphere.entity.*;
import com.example.eventsphere.enums.*;
import com.example.eventsphere.repository.*;
import com.example.eventsphere.utils.SecurityUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.context.ApplicationEventPublisher;
import com.example.eventsphere.event.CheckoutCompletedEvent;
import com.example.eventsphere.event.RagIndexRequestedEvent;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

@Slf4j
@Service
public class CheckoutService {

    private final PaymentProcessor paymentProcessor;
    private final PasswordEncoder passwordEncoder;
    private final OrderRepository orderRepository;
    private final TicketTierRepository tierRepository;
    private final AttendeeTicketRepository attendeeTicketRepository;
    private final DiscountCodeRepository discountCodeRepository;
    private final SubEventRegistrationRepository subEventRegRepository;
    private final WalletTransactionRepository walletRepository;
    private final TicketService ticketService;
    private final ApplicationEventPublisher eventPublisher;
    // We need these to fetch the Workspace ID and handle Silent Registration
    private final EventRepository eventRepository;
    private final UserRepository userRepository;

    public CheckoutService(PaymentProcessor paymentProcessor, PasswordEncoder passwordEncoder, OrderRepository orderRepository, TicketTierRepository tierRepository, AttendeeTicketRepository attendeeTicketRepository, DiscountCodeRepository discountCodeRepository, SubEventRegistrationRepository subEventRegRepository, WalletTransactionRepository walletRepository, TicketService ticketService, ApplicationEventPublisher eventPublisher, EventRepository eventRepository, UserRepository userRepository) {
        this.paymentProcessor = paymentProcessor;
        this.passwordEncoder = passwordEncoder;
        this.orderRepository = orderRepository;
        this.tierRepository = tierRepository;
        this.attendeeTicketRepository = attendeeTicketRepository;
        this.discountCodeRepository = discountCodeRepository;
        this.subEventRegRepository = subEventRegRepository;
        this.walletRepository = walletRepository;
        this.ticketService = ticketService;
        this.eventPublisher = eventPublisher;
        this.eventRepository = eventRepository;
        this.userRepository = userRepository;
    }

    @Transactional
    public CheckoutResponse processCheckout(UUID eventId, CheckoutRequest request) {
        boolean tierSoldOut = false;
        log.info("Starting checkout for user {} on event {}", request.getBuyerEmail(), eventId);

        // Fetch the event to get the workspace_id later for the wallet
        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new RuntimeException("Event not found"));

        // ==========================================
        // PHASE 0: SILENT REGISTRATION
        // ==========================================

        boolean isNewUser = false;
        String rawTempPassword = null;

        User buyer = userRepository.findByEmail(request.getBuyerEmail()).orElse(null);
        if (buyer == null) {
            log.info("New email detected. Creating silent Attendee account.");
            isNewUser = true;
            User newUser = new User();
            newUser.setEmail(request.getBuyerEmail());
            newUser.setCnic(request.getBuyerCnic());
            newUser.setPhoneNo(request.getBuyerPhone());
            newUser.setName(request.getBuyerName());
            String emailPrefix = request.getBuyerEmail().split("@")[0];
            String uniqueSuffix = UUID.randomUUID().toString().substring(0, 4);
            newUser.setUsername(emailPrefix + "_" + uniqueSuffix);
            newUser.setStatus(UserStatus.ACTIVE);
            newUser.setCreatedAt(LocalDateTime.now());
            newUser.setModifiedAt(LocalDateTime.now());
            newUser.setRole(UserRole.ATTENDEE); // Or however your roles are defined
            // A real implementation would generate a random password here
            rawTempPassword = SecurityUtil.generateTempPassword();
            newUser.setPassword(passwordEncoder.encode(rawTempPassword));
            buyer = userRepository.saveAndFlush(newUser);
        }

        // ==========================================
        // PHASE 1: PRE-CHECKS & MATH
        // ==========================================

        BigDecimal totalAmount = BigDecimal.ZERO;
        List<CheckoutCompletedEvent.SoldOutTier> soldOutTiers = new ArrayList<>();
        int ticketsPurchasedForEvent = 0;

        // Lock tiers in a fixed order (by id) so two simultaneous checkouts can neither oversell nor deadlock.
        List<CheckoutRequest.TicketSelection> orderedSelections = new ArrayList<>(request.getTicketSelections());
        orderedSelections.sort(Comparator.comparing(CheckoutRequest.TicketSelection::getTierId,
                Comparator.nullsLast(Comparator.naturalOrder())));

        for (CheckoutRequest.TicketSelection selection : orderedSelections) {
            // FOR UPDATE: waits if another checkout is buying from this tier right now.
            TicketTier tier = tierRepository.findByIdForUpdate(selection.getTierId())
                    .orElseThrow(() -> new RuntimeException("Ticket Tier Not Found"));

            // A tier of another event must never be bought through this event's checkout.
            if (!eventId.equals(tier.getEventId())) {
                throw new RuntimeException("Ticket Tier Not Found");
            }

            // Check capacity
            int availableTickets = tier.getTotalCapacity() - tier.getQuantitySold();
            if (availableTickets < selection.getQuantity()) {
                throw new RuntimeException("Not enough tickets available for tier: " + tier.getTierName());
            }

            // UPDATE DB: Lock in the quantity so no one else can buy them during this transaction
            int newSold = tier.getQuantitySold() + selection.getQuantity();
            if (newSold >= tier.getTotalCapacity()) {
                tierSoldOut = true;
                if (eventId.equals(tier.getEventId())) {
                    soldOutTiers.add(new CheckoutCompletedEvent.SoldOutTier(tier.getId(), tier.getTierName()));
                }
            }
            if (eventId.equals(tier.getEventId())) {
                ticketsPurchasedForEvent += selection.getQuantity();
            }
            tier.setQuantitySold(newSold);
            tierRepository.saveAndFlush(tier);

            // Calculate cost
            BigDecimal selectionQuantity = BigDecimal.valueOf(selection.getQuantity());
            BigDecimal selectionCost = tier.getPrice().multiply(selectionQuantity);
            totalAmount = totalAmount.add(selectionCost);
        }
        if (tierSoldOut) {
            eventPublisher.publishEvent(new RagIndexRequestedEvent(eventId));
        }

        // 2. Apply Discount Code (If provided)
        if (request.getPromoCode() != null && !request.getPromoCode().isBlank()) {
            DiscountCode discount = discountCodeRepository.findByCodeAndEventId(request.getPromoCode(), eventId)
                    .orElseThrow(() -> new RuntimeException("Invalid Promo Code"));

            // Check 1: Is it manually deactivated?
            if (!discount.getStatus().equals(AppStatus.ACTIVE)) {
                throw new RuntimeException("This promo code is no longer active.");
            }

            // Check 2: Has it reached its usage limit?
            if (discount.getTimesUsed() >= discount.getMaxUses()) {
                throw new RuntimeException("This promo code has reached its usage limit.");
            }

            // Check 3: Has it expired? (Assuming you have a valid_until column)
            LocalDateTime now = LocalDateTime.now();
            if (discount.getValidUntil() != null && now.isAfter(discount.getValidUntil())) {
                throw new RuntimeException("This promo code has expired.");
            }

            log.info("Applying promo code: {}", request.getPromoCode());

            // Calculate the actual discount.
            // Assuming your table has a 'discount_percentage' column (e.g., 15 for 15% off)
            BigDecimal percentage = discount.getDiscountValue();

            // Use scale of 2 and RoundingMode to prevent ArithmeticException on weird percentages!
            BigDecimal discountFraction = percentage.divide(new BigDecimal("100"), 2, java.math.RoundingMode.HALF_UP);
            BigDecimal discountMultiplier = BigDecimal.ONE.subtract(discountFraction);

            // Also round the final amount to 2 decimal places so the payment gateway doesn't reject it
            totalAmount = totalAmount.multiply(discountMultiplier).setScale(2, java.math.RoundingMode.HALF_UP);

            // UPDATE DB: Lock in the usage so people can't abuse it!
            // Because this is inside your @Transactional method, it will safely rollback if the payment fails.
            discount.setTimesUsed(discount.getTimesUsed() + 1);
            discountCodeRepository.saveAndFlush(discount);
        }

        // ==========================================
        // PHASE 2: TAKE THE MONEY
        // ==========================================

        PaymentResult payment = paymentProcessor.processPayment(totalAmount, null);

        if (!payment.isSuccessful()) {
            log.warn("Payment failed for {}. Reason: {}", request.getBuyerEmail(), payment.getErrorMessage());
            throw new RuntimeException("Checkout failed: " + payment.getErrorMessage());
        }

        // ==========================================
        // PHASE 3: FULFILLMENT (Database Writes)
        // ==========================================

        // 1. Create the Order
        Order order = new Order();
        order.setBuyerId(buyer.getId());
        order.setEventId(eventId);
        order.setTotalAmount(totalAmount);
        order.setPaymentStatus(PaymentStatus.SUCCESS);
        order.setOrderReference(SecurityUtil.generateHumanReadableId("ORD"));
        order.setTransactionReference(payment.getTransactionId());
        // order.setGatewayId(...); // Set if you track which gateway was used
        order.setCreatedAt(LocalDateTime.now());

        Order savedOrder = orderRepository.saveAndFlush(order);

        // 2. Generate the Tickets
        String buyerName = request.getBuyerName();

        for (CheckoutRequest.TicketSelection selection : request.getTicketSelections()) {
            for (int i = 0; i < selection.getQuantity(); i++) {

                AttendeeTicket ticket = new AttendeeTicket();
                ticket.setOrderId(savedOrder.getId());
                ticket.setTierId(selection.getTierId());
                ticket.setTicketReference(SecurityUtil.generateHumanReadableId("TKT"));
                ticket.setAssignedName(buyerName);
                ticket.setAssignedCnic(request.getBuyerCnic()); // Default assignment
                ticket.setAssignedPhone(request.getBuyerPhone()); // Default assignment
                ticket.setAssignedEmail(buyer.getEmail());
                ticket.setQrCodeHash(UUID.randomUUID().toString()); // The magic scan code
                ticket.setCheckedIn(false);

                AttendeeTicket savedTicket = attendeeTicketRepository.saveAndFlush(ticket);

                // 3. Reserve Sub-Events (If any)
                if (request.getSelectedSubEventIds() != null && !request.getSelectedSubEventIds().isEmpty()) {
                    for (UUID subEventId : request.getSelectedSubEventIds()) {
                        SubEventRegistration subReg = new SubEventRegistration();
                        // Assuming your entity uses an embedded ID or just fields
                        subReg.setTicketId(savedTicket.getId());
                        subReg.setSubEventId(subEventId);
                        subEventRegRepository.saveAndFlush(subReg);
                    }
                }
            }
        }

        // 4. Update Organizer's Wallet
        WalletTransactions walletTx = new WalletTransactions();
        walletTx.setOrganizationId(event.getOrganizationId()); // Assuming Event has workspace_id
        walletTx.setAmount(totalAmount); // Give the money to the organizer
        walletTx.setTransactionType(TransactionType.CREDIT);
        walletTx.setDescription("Revenue from Order: " + savedOrder.getOrderReference());
        walletTx.setReferenceId(savedOrder.getId());
        walletTx.setStatus(PaymentStatus.SUCCESS);
        walletTx.setCreatedAt(LocalDateTime.now());

        walletRepository.saveAndFlush(walletTx);
        ticketService.generateAndSendTickets(savedOrder, buyer, isNewUser, rawTempPassword);

        // Push notifications (and later the WebSocket SALE message): delivered only AFTER the commit.
        int totalTicketsInOrder = request.getTicketSelections().stream().mapToInt(CheckoutRequest.TicketSelection::getQuantity).sum();
        publishCheckoutCompleted(event, savedOrder, buyerName, totalTicketsInOrder, ticketsPurchasedForEvent, soldOutTiers);
        log.info("Checkout successful! Order ID generated: {}", savedOrder.getId());

        return CheckoutResponse.builder()
                .success(true)
                .message("Payment successful. Kindly check your email for Ticket details.")
                .orderReference(order.getOrderReference())
                .totalPaid(totalAmount)
                .totalTickets(request.getTicketSelections().stream().mapToInt(CheckoutRequest.TicketSelection::getQuantity).sum())
                .receiptEmail(buyer.getEmail())
                .build();
    }

    /**
     * Builds ONE event describing the finished checkout. It is published inside the transaction but only
     * delivered AFTER_COMMIT, and any problem here is swallowed so a notification can never break a purchase.
     */
    private void publishCheckoutCompleted(Event event, Order order, String buyerName, int ticketsInOrder,
                                          int ticketsOfThisEvent, List<CheckoutCompletedEvent.SoldOutTier> soldOutTiers) {
        try {
            long capacity = 0;
            long soldAfter = 0;
            for (TicketTier t : tierRepository.findByEventId(event.getId())) {
                capacity += t.getTotalCapacity() == null ? 0 : t.getTotalCapacity();
                soldAfter += t.getQuantitySold() == null ? 0 : t.getQuantitySold();
            }
            long soldBefore = soldAfter - ticketsOfThisEvent;

            // "Almost full" = total sold crosses 90% of total capacity, only on the transition.
            boolean crossedAlmostFull = capacity > 0
                    && soldBefore * 100 < capacity * 90
                    && soldAfter * 100 >= capacity * 90;
            int soldPercent = capacity > 0 ? (int) (soldAfter * 100 / capacity) : 0;
            log.info("Event {} totals after order {}: {}/{} sold ({}%), crossedAlmostFull={}",
                    event.getId(), order.getOrderReference(), soldAfter, capacity, soldPercent, crossedAlmostFull);
            eventPublisher.publishEvent(new CheckoutCompletedEvent(
                    event.getId(),
                    event.getOrganizationId(),
                    event.getTitle(),
                    order.getId(),
                    order.getOrderReference(),
                    buyerName,
                    ticketsInOrder,
                    order.getTotalAmount(),
                    List.copyOf(soldOutTiers),
                    soldAfter,
                    capacity,
                    crossedAlmostFull,
                    soldPercent));
        } catch (Exception e) {
            log.error("Could not publish checkout notification event for order {}: {}",
                    order.getOrderReference(), e.getMessage());
        }
    }

}