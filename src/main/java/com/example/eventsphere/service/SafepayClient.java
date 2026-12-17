package com.example.eventsphere.service;

import com.example.eventsphere.entity.PaymentAccount;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

@Component
public class SafepayClient {

    private final RestClient http;
    private final String checkoutUrl;
    private final String environment;

    public SafepayClient(@Value("${safepay.base-url}") String baseUrl,
                         @Value("${safepay.checkout-url}") String checkoutUrl,
                         @Value("${safepay.environment}") String environment) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5_000);
        factory.setReadTimeout(15_000);
        this.http = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
        this.checkoutUrl = checkoutUrl;
        this.environment = environment;
    }

    /** Safepay wants the smallest unit: Rs 1000 = 100000 paisa. */
    public static long paisa(BigDecimal rupees) {
        return rupees.movePointRight(2).longValueExact();
    }

    public String createTracker(PaymentAccount account, BigDecimal amount, String orderRef) {
        Map<String, Object> body = Map.of(
                "merchant_api_key", account.getApiKey(),
                "intent", "CYBERSOURCE",
                "mode", "payment",
                "entry_mode", "raw",
                "currency", "PKR",
                "amount", paisa(amount),
                "include_fees", false,
                "metadata", Map.of("source", "hosted", "order_id", orderRef));
        JsonNode res = http.post().uri("/order/payments/v3/")
                .header("X-SFPY-MERCHANT-SECRET", account.getSecretKey())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve().body(JsonNode.class);
        String token = res == null ? "" : res.path("data").path("tracker").path("token").asText();
        if (token.isBlank()) throw new IllegalStateException("Safepay returned no tracker");
        return token;
    }

    public String checkoutUrl(PaymentAccount account, String tracker, String successUrl, String cancelUrl) {
        JsonNode res = http.post().uri("/client/passport/v1/token")
                .header("X-SFPY-MERCHANT-SECRET", account.getSecretKey())
                .retrieve().body(JsonNode.class);
        String tbt = res == null ? "" : res.path("data").asText();
        if (tbt.isBlank()) throw new IllegalStateException("Safepay returned no auth token");
        return checkoutUrl + "?environment=" + environment
                + "&tracker=" + enc(tracker) + "&tbt=" + enc(tbt) + "&source=hosted"
                + "&redirect_url=" + enc(successUrl) + "&cancel_url=" + enc(cancelUrl);
    }

    public record TrackerStatus(String state, long amount, String currency) {
        public boolean paid() {
            return "TRACKER_ENDED".equals(state);
        }
    }

    public TrackerStatus fetch(PaymentAccount account, String tracker) {
        JsonNode res = http.get().uri("/reporter/api/v1/payments/{tracker}", tracker)
                .header("X-SFPY-MERCHANT-SECRET", account.getSecretKey())
                .retrieve().body(JsonNode.class);
        if (res == null) throw new IllegalStateException("Empty response from Safepay");
        JsonNode data = res.path("data");
        JsonNode t = data.has("tracker") && data.path("tracker").isObject() ? data.path("tracker") : data;
        JsonNode q = t.path("purchase_totals").path("quote_amount");
        return new TrackerStatus(t.path("state").asText(), q.path("amount").asLong(), q.path("currency").asText());
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
