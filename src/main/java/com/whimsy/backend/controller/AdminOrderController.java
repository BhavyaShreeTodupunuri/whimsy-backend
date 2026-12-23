package com.whimsy.backend.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.whimsy.backend.entity.OrderRecord;
import com.whimsy.backend.repository.OrderRepository;
import com.whimsy.backend.service.OrderCheckoutService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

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
    private final ObjectMapper mapper = new ObjectMapper();

    public AdminOrderController(OrderRepository orderRepository) {
        this.orderRepository = orderRepository;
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
}
