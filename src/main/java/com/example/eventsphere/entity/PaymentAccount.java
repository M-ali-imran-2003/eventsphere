package com.example.eventsphere.entity;

import com.example.eventsphere.utils.EncryptedStringConverter;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.UUID;

// No @Data on purpose: secrets must never appear in toString()
@Entity
@Table(name = "organization_payment_accounts")
@Getter
@Setter
public class PaymentAccount {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "account_id")
    private UUID id;

    @Column(name = "organization_id")
    private UUID organizationId;

    @Column(name = "gateway_id")
    private UUID gatewayId;

    @Column(name = "api_key")
    private String apiKey;

    @Convert(converter = EncryptedStringConverter.class)
    @Column(name = "secret_key")
    private String secretKey;

    @Convert(converter = EncryptedStringConverter.class)
    @Column(name = "webhook_secret")
    private String webhookSecret;

    @Column(name = "is_active")
    private boolean active = true;

    @Column(name = "created_by")
    private UUID createdBy;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        this.createdAt = LocalDateTime.now();
    }
}
