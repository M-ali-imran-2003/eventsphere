package com.example.eventsphere.entity;

import com.example.eventsphere.enums.AppStatus;
import com.example.eventsphere.enums.PaymentStatus;
import jakarta.persistence.*;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "orders")
@Data
public class Order {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "order_id")
    private UUID id;

    @Column(name = "buyer_id")
    private UUID buyerId;

    @Column(name = "event_id")
    private UUID eventId;

    @Column(name = "order_ref")
    private String orderReference;

    @Column(name = "total_amount")
    private BigDecimal totalAmount;

    @Column(name = "gateway_id")
    private UUID gatewayId;

    @Column(name = "transaction_reference")
    private String transactionReference;

    @Enumerated(EnumType.STRING)
    @Column(name = "payment_status")
    private PaymentStatus paymentStatus;

    // What the buyer typed for THIS purchase (their account may hold older details)
    @Column(name = "buyer_name")
    private String buyerName;
    @Column(name = "buyer_email")
    private String buyerEmail;
    @Column(name = "buyer_phone")
    private String buyerPhone;
    @Column(name = "buyer_cnic")
    private String buyerCnic;

    @Column(name = "payment_account_id")
    private UUID paymentAccountId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "checkout_payload", columnDefinition = "jsonb")
    private String checkoutPayload;

    @Column(name = "subtotal_amount")
    private BigDecimal subtotalAmount;
    @Column(name = "discount_code_id")
    private UUID discountCodeId;
    @Column(name = "expires_at")
    private LocalDateTime expiresAt;
    @Column(name = "paid_at")
    private LocalDateTime paidAt;
    @Column(name = "failure_reason")
    private String failureReason;

    @Column(name = "idempotency_key")
    private String idempotencyKey;
    @Column(name = "request_hash")
    private String requestHash;
    @Column(name = "checkout_url")
    private String checkoutUrl;
    @Column(name = "ticket_email_next_try")
    private LocalDateTime ticketEmailNextTry;
    @Column(name = "ticket_email_sent_at")
    private LocalDateTime ticketEmailSentAt;
    @Column(name = "ticket_email_attempts")
    private int ticketEmailAttempts;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        this.createdAt = LocalDateTime.now();
    }
}