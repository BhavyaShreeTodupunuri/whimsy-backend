package com.whimsy.backend.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.whimsy.backend.service.OrderCheckoutService;
import com.whimsy.backend.service.OrderCheckoutService.ConfirmationResult;
import com.whimsy.backend.service.OrderCheckoutService.DuplicatePaymentException;
import com.whimsy.backend.service.RazorpayService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/webhooks")
public class RazorpayWebhookController {

    private final RazorpayService razorpayService;
    private final OrderCheckoutService orderCheckoutService;
    private final ObjectMapper mapper = new ObjectMapper();

    public RazorpayWebhookController(
            RazorpayService razorpayService,
            OrderCheckoutService orderCheckoutService) {
        this.razorpayService = razorpayService;
        this.orderCheckoutService = orderCheckoutService;
    }

    @PostMapping("/razorpay")
    public ResponseEntity<?> handleRazorpayWebhook(
            @RequestBody(required = false) String rawBody,
            @RequestHeader(value = "X-Razorpay-Signature", required = false) String signature) {
        if (!razorpayService.isWebhookConfigured()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("message", "Razorpay webhook is not configured."));
        }

        if (rawBody == null || !razorpayService.verifyWebhookSignature(rawBody, signature)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("message", "Invalid webhook signature."));
        }

        try {
            JsonNode root = mapper.readTree(rawBody);
            String event = root.path("event").asText("");
            if (!"payment.captured".equals(event)) {
                return ResponseEntity.ok(Map.of("status", "ignored"));
            }

            JsonNode payment = root.path("payload").path("payment").path("entity");
            String razorpayPaymentId = payment.path("id").asText("").trim();
            String razorpayOrderId = payment.path("order_id").asText("").trim();
            String paymentStatus = payment.path("status").asText("").trim();
            long amountPaise = payment.path("amount").asLong(-1L);
            String currency = payment.path("currency").asText("").trim();

            if (razorpayPaymentId.isBlank()
                    || razorpayOrderId.isBlank()
                    || !"captured".equals(paymentStatus)
                    || amountPaise <= 0) {
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "Invalid captured payment payload."));
            }

            ConfirmationResult result = orderCheckoutService.confirmRazorpayPayment(
                    razorpayOrderId,
                    razorpayPaymentId,
                    amountPaise,
                    currency);

            return ResponseEntity.ok(Map.of(
                    "status", result.newlyConfirmed() ? "confirmed" : "already_confirmed",
                    "orderId", result.order().getId()));
        } catch (DuplicatePaymentException | DataIntegrityViolationException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("message", ex.getMessage()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest()
                    .body(Map.of("message", ex.getMessage()));
        } catch (Exception ex) {
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "Unable to process webhook."));
        }
    }
}
