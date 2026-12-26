package com.whimsy.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

@Service
public class RazorpayService {

    private static final String ORDERS_ENDPOINT = "https://api.razorpay.com/v1/orders";
    private static final String PAYMENTS_ENDPOINT = "https://api.razorpay.com/v1/payments/";

    private final String keyId;
    private final String keySecret;
    private final String webhookSecret;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public RazorpayService(String keyId, String keySecret) {
        this(keyId, keySecret, "");
    }

    @Autowired
    public RazorpayService(
            @Value("${razorpay.key-id:}") String keyId,
            @Value("${razorpay.key-secret:}") String keySecret,
            @Value("${razorpay.webhook-secret:}") String webhookSecret) {
        this.keyId = keyId == null ? "" : keyId.trim();
        this.keySecret = keySecret == null ? "" : keySecret.trim();
        this.webhookSecret = webhookSecret == null ? "" : webhookSecret.trim();
    }

    public boolean isConfigured() {
        return !keyId.isEmpty() && !keySecret.isEmpty();
    }

    public boolean isWebhookConfigured() {
        return !webhookSecret.isEmpty();
    }

    public String getKeyId() {
        requireConfigured();
        return keyId;
    }

    public RazorpayOrder createOrder(long amountPaise, String receipt) {
        requireConfigured();
        if (amountPaise <= 0) {
            throw new IllegalArgumentException("Order amount must be greater than zero.");
        }

        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("amount", amountPaise);
            body.put("currency", "INR");
            body.put("receipt", receipt);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(ORDERS_ENDPOINT))
                    .timeout(Duration.ofSeconds(15))
                    .header("Authorization", basicAuthHeader())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            mapper.writeValueAsString(body),
                            StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(
                    request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new RazorpayGatewayException("Unable to initiate Razorpay payment.");
            }

            JsonNode json = mapper.readTree(response.body());
            String razorpayOrderId = json.path("id").asText("");
            if (razorpayOrderId.isBlank()) {
                throw new RazorpayGatewayException("Razorpay did not return an order ID.");
            }

            return new RazorpayOrder(razorpayOrderId, amountPaise, "INR", keyId);
        } catch (RazorpayGatewayException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new RazorpayGatewayException("Unable to initiate Razorpay payment.", ex);
        }
    }

    public boolean verifySignature(
            String razorpayOrderId,
            String razorpayPaymentId,
            String razorpaySignature) {
        if (!isConfigured()
                || isBlank(razorpayOrderId)
                || isBlank(razorpayPaymentId)
                || isBlank(razorpaySignature)) {
            return false;
        }

        try {
            String payload = razorpayOrderId.trim() + "|" + razorpayPaymentId.trim();
            return verifyHmacSha256(payload, keySecret, razorpaySignature);
        } catch (Exception ex) {
            return false;
        }
    }

    public boolean verifyWebhookSignature(String rawBody, String signatureHeader) {
        if (!isWebhookConfigured()
                || rawBody == null
                || isBlank(signatureHeader)) {
            return false;
        }

        try {
            return verifyHmacSha256(rawBody, webhookSecret, signatureHeader);
        } catch (Exception ex) {
            return false;
        }
    }

    private boolean verifyHmacSha256(String payload, String secret, String providedSignature) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(
                secret.getBytes(StandardCharsets.UTF_8),
                "HmacSHA256"));
        byte[] digest = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        String expectedHex = toHex(digest);
        String providedHex = providedSignature.trim().toLowerCase(Locale.ROOT);

        return MessageDigest.isEqual(
                expectedHex.getBytes(StandardCharsets.UTF_8),
                providedHex.getBytes(StandardCharsets.UTF_8));
    }

    public boolean verifyCapturedPayment(
            String razorpayOrderId,
            String razorpayPaymentId,
            long expectedAmountPaise) {
        requireConfigured();
        if (isBlank(razorpayOrderId) || isBlank(razorpayPaymentId) || expectedAmountPaise <= 0) {
            return false;
        }

        try {
            RazorpayPaymentDetails payment = fetchPayment(razorpayPaymentId);
            return "captured".equals(payment.status())
                    && razorpayOrderId.trim().equals(payment.orderId())
                    && payment.amountPaise() == expectedAmountPaise
                    && "INR".equalsIgnoreCase(payment.currency());
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    public RazorpayPaymentDetails fetchPayment(String razorpayPaymentId) {
        requireConfigured();
        if (isBlank(razorpayPaymentId)) {
            throw new IllegalArgumentException("Razorpay payment ID is required.");
        }

        try {
            String encodedPaymentId = URLEncoder.encode(
                    razorpayPaymentId.trim(),
                    StandardCharsets.UTF_8);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(PAYMENTS_ENDPOINT + encodedPaymentId))
                    .timeout(Duration.ofSeconds(15))
                    .header("Authorization", basicAuthHeader())
                    .GET()
                    .build();

            HttpResponse<String> response = httpClient.send(
                    request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

            if (response.statusCode() == 400 || response.statusCode() == 404) {
                throw new IllegalArgumentException("Invalid or unknown Razorpay payment ID.");
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new RazorpayGatewayException("Unable to verify payment with Razorpay.");
            }

            JsonNode json = mapper.readTree(response.body());
            return new RazorpayPaymentDetails(
                    json.path("id").asText(razorpayPaymentId.trim()),
                    json.path("order_id").asText("").trim(),
                    json.path("status").asText("").trim(),
                    json.path("amount").asLong(-1L),
                    json.path("currency").asText("").trim());
        } catch (IllegalArgumentException | RazorpayGatewayException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new RazorpayGatewayException("Unable to verify payment with Razorpay.", ex);
        }
    }

    public boolean isCapturedPaymentValid(
            JsonNode paymentJson,
            String expectedOrderId,
            long expectedAmountPaise) {
        if (paymentJson == null || isBlank(expectedOrderId) || expectedAmountPaise <= 0) {
            return false;
        }

        String status = paymentJson.path("status").asText("");
        String orderId = paymentJson.path("order_id").asText("");
        long amount = paymentJson.path("amount").asLong(-1L);
        String currency = paymentJson.path("currency").asText("");

        return "captured".equals(status)
                && expectedOrderId.equals(orderId)
                && amount == expectedAmountPaise
                && "INR".equalsIgnoreCase(currency);
    }

    private String basicAuthHeader() {
        String credentials = Base64.getEncoder().encodeToString(
                (keyId + ":" + keySecret).getBytes(StandardCharsets.UTF_8));
        return "Basic " + credentials;
    }

    private void requireConfigured() {
        if (!isConfigured()) {
            throw new RazorpayNotConfiguredException("Razorpay payment gateway is not configured.");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    public record RazorpayOrder(
            String razorpayOrderId,
            long amountPaise,
            String currency,
            String keyId) {
    }

    public record RazorpayPaymentDetails(
            String id,
            String orderId,
            String status,
            long amountPaise,
            String currency) {
    }

    public static class RazorpayNotConfiguredException extends RuntimeException {
        public RazorpayNotConfiguredException(String message) {
            super(message);
        }
    }

    public static class RazorpayGatewayException extends RuntimeException {
        public RazorpayGatewayException(String message) {
            super(message);
        }

        public RazorpayGatewayException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
