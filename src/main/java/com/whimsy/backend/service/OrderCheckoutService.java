package com.whimsy.backend.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.whimsy.backend.entity.OrderRecord;
import com.whimsy.backend.entity.Product;
import com.whimsy.backend.repository.OrderRepository;
import com.whimsy.backend.repository.ProductRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class OrderCheckoutService {

    public static final BigDecimal SHIPPING_FEE = BigDecimal.valueOf(30);
    public static final String PAYMENT_METHOD_RAZORPAY = "RAZORPAY";
    public static final String PAYMENT_STATUS_PENDING = "PENDING";
    public static final String PAYMENT_STATUS_PAID = "PAID";
    public static final String STATUS_PENDING_PAYMENT = "PENDING_PAYMENT";
    public static final String STATUS_PLACED = "PLACED";

    private final OrderRepository orderRepository;
    private final ProductRepository productRepository;
    private final ObjectMapper mapper = new ObjectMapper();

    public OrderCheckoutService(
            OrderRepository orderRepository,
            ProductRepository productRepository) {
        this.orderRepository = orderRepository;
        this.productRepository = productRepository;
    }

    public static boolean isConfirmedOrder(OrderRecord order) {
        if (order == null) {
            return false;
        }
        String payStatus = order.getPaymentStatus();
        String status = order.getStatus();
        return !PAYMENT_STATUS_PENDING.equalsIgnoreCase(payStatus)
                && !"FAILED".equalsIgnoreCase(payStatus)
                && !STATUS_PENDING_PAYMENT.equalsIgnoreCase(status);
    }

    public CartTotals calculateCartTotals(Map<Long, Integer> cart) {
        if (cart == null || cart.isEmpty()) {
            throw new IllegalArgumentException("Your bag is empty.");
        }

        BigDecimal subtotal = BigDecimal.ZERO;
        for (Map.Entry<Long, Integer> entry : cart.entrySet()) {
            Long productId = entry.getKey();
            int quantity = entry.getValue() == null ? 0 : entry.getValue();
            Product product = productRepository.findById(productId).orElse(null);

            if (product == null || quantity < 1 || quantity > product.getStock()) {
                throw new IllegalArgumentException(
                        "A cart item is unavailable or has insufficient stock.");
            }

            subtotal = subtotal.add(
                    product.getPrice().multiply(BigDecimal.valueOf(quantity)));
        }

        return new CartTotals(subtotal, subtotal.add(SHIPPING_FEE));
    }

    @Transactional
    public OrderRecord createPendingRazorpayOrder(
            Long userId,
            Map<Long, Integer> cart,
            CustomerDetails customer,
            AddressDetails address,
            String razorpayOrderId) {
        if (cart == null || cart.isEmpty()) {
            throw new IllegalArgumentException("Your bag is empty.");
        }
        if (razorpayOrderId == null || razorpayOrderId.isBlank()) {
            throw new IllegalArgumentException("Razorpay order ID is required.");
        }

        OrderRecord existing = orderRepository.findByRazorpayOrderId(razorpayOrderId).orElse(null);
        if (existing != null) {
            return existing;
        }

        List<Map.Entry<Long, Integer>> sortedEntries = cart.entrySet().stream()
                .sorted(Comparator.comparing(Map.Entry::getKey))
                .toList();

        List<Map<String, Object>> items = new ArrayList<>();
        BigDecimal subtotal = BigDecimal.ZERO;

        for (Map.Entry<Long, Integer> entry : sortedEntries) {
            Long productId = entry.getKey();
            int quantity = entry.getValue() == null ? 0 : entry.getValue();

            Product product = productRepository.findById(productId).orElse(null);
            if (product == null || quantity < 1 || quantity > product.getStock()) {
                throw new IllegalArgumentException(
                        "A cart item is unavailable or has insufficient stock.");
            }

            BigDecimal lineTotal = product.getPrice()
                    .multiply(BigDecimal.valueOf(quantity));
            subtotal = subtotal.add(lineTotal);

            items.add(buildItemSnapshot(product, quantity, lineTotal));
        }

        BigDecimal total = subtotal.add(SHIPPING_FEE);

        OrderRecord order = new OrderRecord();
        order.setUserId(userId);
        order.setFullName(customer.fullName());
        order.setEmail(customer.email().trim().toLowerCase());
        order.setPhone(customer.phone());
        order.setStreet(address.street());
        order.setCity(address.city());
        order.setState(address.state());
        order.setPincode(address.pincode());
        order.setSubtotal(subtotal);
        order.setTotal(total);
        order.setStatus(STATUS_PENDING_PAYMENT);
        order.setPaymentMethod(PAYMENT_METHOD_RAZORPAY);
        order.setPaymentStatus(PAYMENT_STATUS_PENDING);
        order.setRazorpayOrderId(razorpayOrderId);
        order.setRazorpayPaymentId(null);
        order.setCreatedAt(LocalDateTime.now());
        try {
            order.setItemsJson(mapper.writeValueAsString(items));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Unable to serialize order items.", ex);
        }

        return orderRepository.save(order);
    }

    @Transactional
    public ConfirmationResult confirmRazorpayPayment(
            String razorpayOrderId,
            String razorpayPaymentId,
            long amountPaise,
            String currency) {
        if (razorpayOrderId == null || razorpayOrderId.isBlank()
                || razorpayPaymentId == null || razorpayPaymentId.isBlank()) {
            throw new IllegalArgumentException("Missing payment verification details.");
        }

        OrderRecord order = orderRepository.findByRazorpayOrderIdForUpdate(razorpayOrderId)
                .orElse(null);
        if (order == null) {
            throw new IllegalArgumentException("Order not found for Razorpay order ID.");
        }

        if (PAYMENT_STATUS_PAID.equalsIgnoreCase(order.getPaymentStatus())) {
            if (razorpayPaymentId.equals(order.getRazorpayPaymentId())) {
                return new ConfirmationResult(order, false);
            }
            throw new DuplicatePaymentException("Payment has already been verified.");
        }

        OrderRecord existingByPayment = orderRepository
                .findByRazorpayPaymentId(razorpayPaymentId)
                .orElse(null);
        if (existingByPayment != null && !existingByPayment.getId().equals(order.getId())) {
            throw new DuplicatePaymentException("Payment has already been verified.");
        }

        if (!"INR".equalsIgnoreCase(currency)) {
            throw new IllegalArgumentException("Invalid payment currency.");
        }

        long expectedPaise = order.getTotal()
                .multiply(BigDecimal.valueOf(100))
                .longValueExact();
        if (amountPaise != expectedPaise) {
            throw new IllegalArgumentException("Payment amount does not match order total.");
        }

        List<Map<String, Object>> items = parseOrderItems(order.getItemsJson());
        if (items.isEmpty()) {
            throw new IllegalArgumentException("Order has no items.");
        }

        List<ItemQty> itemQuantities = items.stream()
                .map(item -> new ItemQty(
                        Long.valueOf(item.get("id").toString()),
                        Integer.parseInt(item.get("quantity").toString())))
                .sorted(Comparator.comparing(ItemQty::productId))
                .toList();

        for (ItemQty iq : itemQuantities) {
            Product product = productRepository.findByIdForUpdate(iq.productId()).orElse(null);
            if (product == null || iq.quantity() < 1 || iq.quantity() > product.getStock()) {
                throw new IllegalArgumentException(
                        "A cart item is unavailable or has insufficient stock.");
            }
            product.setStock(product.getStock() - iq.quantity());
            productRepository.save(product);
        }

        order.setPaymentMethod(PAYMENT_METHOD_RAZORPAY);
        order.setPaymentStatus(PAYMENT_STATUS_PAID);
        order.setStatus(STATUS_PLACED);
        order.setRazorpayPaymentId(razorpayPaymentId);

        return new ConfirmationResult(orderRepository.save(order), true);
    }

    @Transactional
    public OrderRecord finalizeRazorpayOrder(
            Long userId,
            Map<Long, Integer> cart,
            CustomerDetails customer,
            AddressDetails address,
            String razorpayOrderId,
            String razorpayPaymentId,
            BigDecimal expectedTotal) {

        if (cart == null || cart.isEmpty()) {
            throw new IllegalArgumentException("Your bag is empty.");
        }

        if (expectedTotal == null) {
            throw new IllegalArgumentException(
                    "Payment session is invalid or expired. Please try again.");
        }

        if (orderRepository.existsByRazorpayOrderIdOrRazorpayPaymentId(
                razorpayOrderId, razorpayPaymentId)) {
            throw new DuplicatePaymentException("Payment has already been verified.");
        }

        List<Map.Entry<Long, Integer>> sortedEntries = cart.entrySet().stream()
                .sorted(Comparator.comparing(Map.Entry::getKey))
                .toList();

        List<Map<String, Object>> items = new ArrayList<>();
        BigDecimal subtotal = BigDecimal.ZERO;

        for (Map.Entry<Long, Integer> entry : sortedEntries) {
            Long productId = entry.getKey();
            int quantity = entry.getValue() == null ? 0 : entry.getValue();

            Product product = productRepository.findByIdForUpdate(productId).orElse(null);
            if (product == null || quantity < 1 || quantity > product.getStock()) {
                throw new IllegalArgumentException(
                        "A cart item is unavailable or has insufficient stock.");
            }

            product.setStock(product.getStock() - quantity);
            productRepository.save(product);

            BigDecimal lineTotal = product.getPrice()
                    .multiply(BigDecimal.valueOf(quantity));
            subtotal = subtotal.add(lineTotal);

            items.add(buildItemSnapshot(product, quantity, lineTotal));
        }

        BigDecimal total = subtotal.add(SHIPPING_FEE);
        if (expectedTotal.compareTo(total) != 0) {
            throw new IllegalArgumentException(
                    "Your bag changed during checkout. Please try again.");
        }

        OrderRecord order = new OrderRecord();
        order.setUserId(userId);
        order.setFullName(customer.fullName());
        order.setEmail(customer.email().trim().toLowerCase());
        order.setPhone(customer.phone());
        order.setStreet(address.street());
        order.setCity(address.city());
        order.setState(address.state());
        order.setPincode(address.pincode());
        order.setSubtotal(subtotal);
        order.setTotal(total);
        order.setStatus(STATUS_PLACED);
        order.setPaymentMethod(PAYMENT_METHOD_RAZORPAY);
        order.setPaymentStatus(PAYMENT_STATUS_PAID);
        order.setRazorpayOrderId(razorpayOrderId);
        order.setRazorpayPaymentId(razorpayPaymentId);
        order.setCreatedAt(LocalDateTime.now());
        try {
            order.setItemsJson(mapper.writeValueAsString(items));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Unable to serialize order items.", ex);
        }

        return orderRepository.save(order);
    }

    private Map<String, Object> buildItemSnapshot(
            Product product, int quantity, BigDecimal lineTotal) {
        Map<String, Object> productData = new LinkedHashMap<>();
        productData.put("id", product.getId());
        productData.put("name", product.getName());
        productData.put("price", product.getPrice());
        productData.put("imageUrl", product.getImageUrl());
        productData.put("stock", product.getStock());

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", product.getId());
        item.put("quantity", quantity);
        item.put("product", productData);
        item.put("lineTotal", lineTotal);
        return item;
    }

    private List<Map<String, Object>> parseOrderItems(String itemsJson) {
        if (itemsJson == null || itemsJson.isBlank()) {
            return List.of();
        }
        try {
            return mapper.readValue(
                    itemsJson,
                    new TypeReference<List<Map<String, Object>>>() {});
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Unable to read order items.", ex);
        }
    }

    private record ItemQty(Long productId, int quantity) {
    }

    public record ConfirmationResult(OrderRecord order, boolean newlyConfirmed) {
    }

    public record CartTotals(BigDecimal subtotal, BigDecimal total) {
    }

    public record CustomerDetails(String fullName, String email, String phone) {
    }

    public record AddressDetails(String street, String city, String state, String pincode) {
    }

    public static class DuplicatePaymentException extends RuntimeException {
        public DuplicatePaymentException(String message) {
            super(message);
        }
    }
}
