package com.whimsy.backend.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.whimsy.backend.entity.OrderRecord;
import com.whimsy.backend.repository.OrderRepository;
import com.whimsy.backend.service.OrderCheckoutService;
import com.whimsy.backend.service.OrderCheckoutService.ConfirmationResult;
import com.whimsy.backend.service.OrderCheckoutService.DuplicatePaymentException;
import com.whimsy.backend.service.RazorpayService;
import com.whimsy.backend.service.RazorpayService.RazorpayGatewayException;
import com.whimsy.backend.service.RazorpayService.RazorpayNotConfiguredException;
import com.whimsy.backend.service.RazorpayService.RazorpayPaymentDetails;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@RestController
@RequestMapping("/api/admin/orders")
@PreAuthorize("hasRole('OWNER')")
public class AdminOrderController {

    private static final Set<String> ALLOWED_STATUSES = Set.of(
            "PLACED",
            "PACKED",
            "SHIPPED",
            "DELIVERED");

    private final OrderRepository orderRepository;
    private final OrderCheckoutService orderCheckoutService;
    private final RazorpayService razorpayService;
    private final ObjectMapper mapper = new ObjectMapper();

    public AdminOrderController(
            OrderRepository orderRepository,
            OrderCheckoutService orderCheckoutService,
            RazorpayService razorpayService) {
        this.orderRepository = orderRepository;
        this.orderCheckoutService = orderCheckoutService;
        this.razorpayService = razorpayService;
    }

    @GetMapping
    public ResponseEntity<List<Map<String, Object>>> listAllOrders() {
        List<Map<String, Object>> orders = orderRepository
                .findAllByOrderByCreatedAtDesc()
                .stream()
                .filter(OrderCheckoutService::isConfirmedOrder)
                .map(order -> OrderController.toOrderResponse(order, mapper))
                .toList();

        return ResponseEntity.ok(orders);
    }

    @PatchMapping("/{id}/status")
    public ResponseEntity<?> updateOrderStatus(
            @PathVariable Long id,
            @RequestBody Map<String, Object> request) {
        Object rawStatus = request != null ? request.get("status") : null;
        String nextStatus = rawStatus == null
                ? ""
                : rawStatus.toString().trim().toUpperCase(Locale.ROOT);

        if (nextStatus.isEmpty() || !ALLOWED_STATUSES.contains(nextStatus)) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of(
                            "message",
                            "Invalid order status. Allowed values: PLACED, PACKED, SHIPPED, DELIVERED."));
        }

        OrderRecord order = orderRepository.findById(id).orElse(null);
        if (order == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("message", "Order not found."));
        }

        order.setStatus(nextStatus);
        OrderRecord saved = orderRepository.save(order);
        return ResponseEntity.ok(OrderController.toOrderResponse(saved, mapper));
    }

    @PostMapping("/reconcile")
    public ResponseEntity<?> reconcileRazorpayPayment(
            @RequestBody(required = false) Map<String, Object> request) {
        Object rawPaymentId = request != null ? request.get("razorpayPaymentId") : null;
        String razorpayPaymentId = rawPaymentId == null ? "" : rawPaymentId.toString().trim();

        if (razorpayPaymentId.isEmpty()) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("message", "Razorpay payment ID is required."));
        }

        try {
            RazorpayPaymentDetails payment = razorpayService.fetchPayment(razorpayPaymentId);

            if (!"captured".equals(payment.status())) {
                return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                        .body(Map.of("message", "Payment has not been captured."));
            }
            if (!"INR".equalsIgnoreCase(payment.currency())) {
                return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                        .body(Map.of("message", "Invalid payment currency."));
            }
            if (payment.orderId() == null || payment.orderId().isBlank() || payment.amountPaise() <= 0) {
                return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                        .body(Map.of("message", "Invalid Razorpay payment details."));
            }

            ConfirmationResult result = orderCheckoutService.confirmRazorpayPayment(
                    payment.orderId(),
                    payment.id(),
                    payment.amountPaise(),
                    payment.currency());
            OrderRecord order = result.order();

            Map<String, Object> response = new LinkedHashMap<>();
            response.put("status", result.newlyConfirmed() ? "reconciled" : "already_confirmed");
            response.put("orderId", order.getId());
            response.put("orderReference", OrderController.formatOrderReference(
                    order.getId(), order.getCreatedAt()));
            response.put("orderStatus", order.getStatus());
            response.put("paymentStatus", order.getPaymentStatus());
            response.put("razorpayOrderId", order.getRazorpayOrderId());
            response.put("razorpayPaymentId", order.getRazorpayPaymentId());

            return ResponseEntity.ok(response);
        } catch (DuplicatePaymentException | DataIntegrityViolationException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("message", "Payment has already been verified."));
        } catch (RazorpayNotConfiguredException ex) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("message", ex.getMessage()));
        } catch (RazorpayGatewayException ex) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(Map.of("message", ex.getMessage()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("message", ex.getMessage()));
        }
    }
}
