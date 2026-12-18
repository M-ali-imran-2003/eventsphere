package com.example.eventsphere.repository;
import com.example.eventsphere.entity.Order;
import com.example.eventsphere.enums.PaymentStatus;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.Collection;
@Repository
public interface OrderRepository extends JpaRepository<Order, UUID> {
    List<Order> findByEventId(UUID eventId);

    List<Order> findByBuyerId(UUID buyerId);

    Optional<Order> findByTransactionReference(String transactionReference);

    /** Light read for the organizer's order list: only the columns the list needs, newest first. */
    @Query("SELECT o.id AS id, o.orderReference AS orderReference, o.buyerId AS buyerId, o.buyerName AS buyerName, " +
            "o.buyerEmail AS buyerEmail, o.buyerPhone AS buyerPhone, o.buyerCnic AS buyerCnic, " +
            "o.totalAmount AS totalAmount, o.paymentStatus AS paymentStatus, o.createdAt AS createdAt " +
            "FROM Order o WHERE o.eventId = :eventId AND o.paymentStatus IN :statuses ORDER BY o.createdAt DESC")
    List<OrderListRow> findOrderListRows(@Param("eventId") UUID eventId,
                                         @Param("statuses") Collection<PaymentStatus> statuses);
    interface OrderListRow {
        UUID getId();
        String getOrderReference();
        UUID getBuyerId();
        String getBuyerName();
        String getBuyerEmail();
        String getBuyerPhone();
        String getBuyerCnic();
        java.math.BigDecimal getTotalAmount();
        PaymentStatus getPaymentStatus();
        java.time.LocalDateTime getCreatedAt();
    }

    Optional<Order> findByIdempotencyKey(String idempotencyKey);

    /** Returns 1 only for the caller that may send now, so two threads never send together. */
    @Modifying
    @Transactional
    @Query("UPDATE Order o SET o.ticketEmailAttempts = o.ticketEmailAttempts + 1, o.ticketEmailNextTry = :retryAt " +
            "WHERE o.id = :id AND o.ticketEmailSentAt IS NULL AND o.ticketEmailNextTry <= :now AND o.ticketEmailAttempts < 5")
    int claimTicketEmail(@Param("id") UUID id, @Param("now") LocalDateTime now, @Param("retryAt") LocalDateTime retryAt);

    @Modifying
    @Transactional
    @Query("UPDATE Order o SET o.ticketEmailSentAt = :now WHERE o.id = :id")
    void markTicketEmailSent(@Param("id") UUID id, @Param("now") LocalDateTime now);

    @Query("SELECT o.id FROM Order o WHERE o.ticketEmailSentAt IS NULL AND o.ticketEmailNextTry <= :now " +
            "AND o.ticketEmailAttempts < 5")
    List<UUID> findTicketEmailsDue(@Param("now") LocalDateTime now);

    List<Order> findByPaymentStatusAndExpiresAtBefore(PaymentStatus paymentStatus, LocalDateTime time);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM Order o WHERE o.id = :id")
    Optional<Order> findByIdForUpdate(@Param("id") UUID id);

    // Revenue of successful payments for one event (live SALE message). Null when there are no orders.
    @Query("SELECT SUM(o.totalAmount) FROM Order o WHERE o.eventId = :eventId AND o.paymentStatus = 'SUCCESS'")
    BigDecimal sumRevenueByEventId(@Param("eventId") UUID eventId);
}