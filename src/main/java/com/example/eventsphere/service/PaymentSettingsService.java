package com.example.eventsphere.service;

import com.example.eventsphere.dto.PaymentSettingsRequest;
import com.example.eventsphere.dto.PaymentSettingsResponse;
import com.example.eventsphere.entity.PaymentAccount;
import com.example.eventsphere.repository.PaymentAccountRepository;
import com.example.eventsphere.utils.SecurityUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentSettingsService {

    private final PaymentAccountRepository repository;
    private final OrganizationAccessService accessService;
    private final SafepayClient safepay;
    private final TransactionTemplate tx;

    @Value("${app.backend-url}")
    private String backendUrl;

    public PaymentSettingsResponse get(UUID organizationId) {
        requireOwner(organizationId);
        String webhookUrl = backendUrl + "/api/public/payments/safepay/webhook/" + organizationId;
        return repository.findByOrganizationIdAndActiveTrue(organizationId)
                .map(a -> new PaymentSettingsResponse(true, mask(a.getApiKey()), a.getWebhookSecret() != null, webhookUrl))
                .orElse(new PaymentSettingsResponse(false, null, false, webhookUrl));
    }

    public PaymentSettingsResponse save(UUID organizationId, PaymentSettingsRequest request) {
        requireOwner(organizationId);
        String apiKey = trim(request.getApiKey());
        String secretKey = trim(request.getSecretKey());
        String webhookSecret = trim(request.getWebhookSecret());
        PaymentAccount current = repository.findByOrganizationIdAndActiveTrue(organizationId).orElse(null);

        // Only adding or changing the webhook secret
        if (apiKey == null && secretKey == null) {
            if (current == null || webhookSecret == null) {
                throw new RuntimeException("Enter your Safepay API key and secret key.");
            }
            current.setWebhookSecret(webhookSecret);
            repository.save(current);
            return get(organizationId);
        }
        if (apiKey == null || secretKey == null) {
            throw new RuntimeException("Enter both the API key and the secret key.");
        }

        PaymentAccount account = new PaymentAccount();
        account.setOrganizationId(organizationId);
        account.setApiKey(apiKey);
        account.setSecretKey(secretKey);
        account.setWebhookSecret(webhookSecret != null ? webhookSecret
                : current != null && apiKey.equals(current.getApiKey()) ? current.getWebhookSecret() : null);
        account.setGatewayId(repository.findSafepayGatewayId()
                .orElseThrow(() -> new IllegalStateException("SAFEPAY row missing: run the SQL file")));
        account.setCreatedBy(SecurityUtil.getCurrentUser().getId());

        try { // creates an unpaid Rs 100 session to prove the keys work
            String tracker = safepay.createTracker(account, new BigDecimal("100.00"), "VERIFY");
            safepay.checkoutUrl(account, tracker, backendUrl, backendUrl);
        } catch (Exception e) {
            log.warn("Safepay key check failed for organization {}: {}", organizationId, e.getClass().getSimpleName());
            throw new RuntimeException("Safepay rejected these keys. Check them and try again.");
        }

        tx.executeWithoutResult(t -> {
            repository.findByOrganizationIdAndActiveTrue(organizationId).ifPresent(old -> {
                old.setActive(false);
                repository.saveAndFlush(old); // old row kept so pending orders can still be confirmed
            });
            repository.save(account);
        });
        return get(organizationId);
    }

    public void remove(UUID organizationId) {
        requireOwner(organizationId);
        if (repository.countPublishedPaidTiers(organizationId) > 0) {
            throw new RuntimeException("You have a published paid event. Unpublish it before removing payments.");
        }
        repository.findByOrganizationIdAndActiveTrue(organizationId).ifPresent(a -> {
            a.setActive(false);
            repository.save(a);
        });
    }

    private void requireOwner(UUID organizationId) {
        accessService.requireActiveOrganization(organizationId);
        accessService.requireOwner(organizationId, SecurityUtil.getCurrentUser().getId());
    }

    private static String trim(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String mask(String key) {
        return "****" + key.substring(Math.max(0, key.length() - 4));
    }
}
