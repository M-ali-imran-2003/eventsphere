package com.example.eventsphere.controller;

import com.example.eventsphere.entity.Order;
import com.example.eventsphere.entity.PaymentAccount;
import com.example.eventsphere.repository.PaymentAccountRepository;
import com.example.eventsphere.service.PaymentService;
import com.example.eventsphere.utils.WebhookSignature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;

@Slf4j
@RestController
@RequestMapping("/api/public")
@RequiredArgsConstructor
public class PaymentController {

    private final PaymentService paymentService;
    private final PaymentAccountRepository paymentAccountRepository;
    private final ObjectMapper objectMapper;

    @GetMapping("/checkout/status")
    public ResponseEntity<?> status(@RequestParam String tracker) {
        Order order = paymentService.confirm(tracker);
        return ResponseEntity.ok(Map.of(
                "status", order.getPaymentStatus().name(),
                "orderReference", order.getOrderReference(),
                "totalPaid", order.getTotalAmount(),
                "subtotal", order.getSubtotalAmount()));
    }

    @PostMapping("/payments/safepay/webhook/{organizationId}")
    public ResponseEntity<Void> webhook(@PathVariable UUID organizationId,
                                        @RequestHeader(value = "X-SFPY-SIGNATURE", required = false) String signature,
                                        @RequestBody byte[] body) throws IOException {
        boolean valid = paymentAccountRepository.findByOrganizationId(organizationId).stream()
                .map(PaymentAccount::getWebhookSecret)
                .anyMatch(secret -> WebhookSignature.matches(body, secret, signature));
        if (!valid) {
            log.warn("Rejected Safepay webhook for organization {}: bad signature", organizationId);
            return ResponseEntity.status(401).build();
        }
        JsonNode event = objectMapper.readTree(body);
        // payment.failed needs no action: the buyer can retry until the hold expires
        if ("payment.succeeded".equals(event.path("type").asText())) {
                        paymentService.confirmFromWebhook(event.path("data").path("tracker").asText());
        }
        return ResponseEntity.ok().build();
    }
}
