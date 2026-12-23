package com.whimsy.backend.controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.whimsy.backend.entity.OrderRecord;
import com.whimsy.backend.repository.OrderRepository;
import com.whimsy.backend.service.OrderCheckoutService;
import com.whimsy.backend.service.OrderCheckoutService.AddressDetails;
import com.whimsy.backend.service.OrderCheckoutService.CartTotals;
import com.whimsy.backend.service.OrderCheckoutService.ConfirmationResult;
import com.whimsy.backend.service.OrderCheckoutService.CustomerDetails;
import com.whimsy.backend.service.OrderCheckoutService.DuplicatePaymentException;
import com.whimsy.backend.service.RazorpayService;
import com.whimsy.backend.service.RazorpayService.RazorpayGatewayException;
import com.whimsy.backend.service.RazorpayService.RazorpayNotConfiguredException;
import com.whimsy.backend.service.RazorpayService.RazorpayOrder;
import jakarta.servlet.http.HttpSession;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.*;

@RestController
@RequestMapping("/api/orders")
public class OrderController {

    private static final String SESSION_CART_KEY = "whimsyCart";
    private static final String SESSION_PENDING_PAYMENTS_KEY = "whimsyPendingPayments";
    private static final String SESSION_GUEST_ORDERS_KEY = "whimsyGuestOrderIds";

    private final OrderRepository orderRepository;
    private final OrderCheckoutService orderCheckoutService;
    private final RazorpayService razorpayService;
    private final ObjectMapper mapper = new ObjectMapper();

    public OrderController(
            OrderRepository orderRepository,
            OrderCheckoutService orderCheckoutService,
            RazorpayService razorpayService) {
        this.orderRepository = orderRepository;
        this.orderCheckoutService = orderCheckoutService;
        this.razorpayService = razorpayService;
    }

    @SuppressWarnings("unchecked")
    private Map<Long, Integer> getCart(HttpSession session) {
        Object saved = session.getAttribute(SESSION_CART_KEY);
        if (saved instanceof Map<?, ?>) {
            return (Map<Long, Integer>) saved;
        }
        return new LinkedHashMap<>();
    }

    @SuppressWarnings("unchecked")
    private Map<String, BigDecimal> getPendingPayments(HttpSession session) {
        Object saved = session.getAttribute(SESSION_PENDING_PAYMENTS_KEY);
        if (saved instanceof Map<?, ?>) {
            return (Map<String, BigDecimal>) saved;
        }
        Map<String, BigDecimal> created = new LinkedHashMap<>();
        session.setAttribute(SESSION_PENDING_PAYMENTS_KEY, created);
        return created;
    }

    @SuppressWarnings("unchecked")
    private Set<Long> getGuestOrderIds(HttpSession session) {
        Object saved = session.getAttribute(SESSION_GUEST_ORDERS_KEY);
        if (saved instanceof Set<?>) {
            return (Set<Long>) saved;
        }
        Set<Long> created = new LinkedHashSet<>();
        session.setAttribute(SESSION_GUEST_ORDERS_KEY, created);
        return created;
    }

    @PostMapping("/razorpay/create")
    public ResponseEntity<?> createRazorpayOrder(
            @RequestBody Map<String, Object> request,
            HttpSession session) {
        try {
            Map<Long, Integer> cart = getCart(session);
            if (cart.isEmpty()) {
                return error(HttpStatus.BAD_REQUEST, "Your bag is empty.");
            }

            ValidatedCheckout details = validateCheckoutDetails(request);
            if (details == null) {
                return error(
                        HttpStatus.BAD_REQUEST,
                        "Please provide all required delivery details.");
            }

            CartTotals totals = orderCheckoutService.calculateCartTotals(cart);
            long amountPaise = totals.total()
                    .multiply(BigDecimal.valueOf(100))
                    .longValueExact();

            String receipt = "whimsy_" + UUID.randomUUID()
                    .toString()
                    .replace("-", "")
                    .substring(0, 12);

            RazorpayOrder razorpayOrder = razorpayService.createOrder(amountPaise, receipt);

            Object sessionUserId = session.getAttribute("userId");
            Long userId = sessionUserId instanceof Long uid ? uid : null;
            orderCheckoutService.createPendingRazorpayOrder(
                    userId,
                    cart,
                    details.customer(),
                    details.address(),
                    razorpayOrder.razorpayOrderId());

            Map<String, BigDecimal> pendingPayments = getPendingPayments(session);
            pendingPayments.put(razorpayOrder.razorpayOrderId(), totals.total());
            session.setAttribute(SESSION_PENDING_PAYMENTS_KEY, pendingPayments);

            Map<String, Object> response = new LinkedHashMap<>();
            response.put("razorpayOrderId", razorpayOrder.razorpayOrderId());
            response.put("amount", razorpayOrder.amountPaise());
            response.put("currency", razorpayOrder.currency());
            response.put("keyId", razorpayOrder.keyId());
            response.put("subtotal", totals.subtotal());
            response.put("shipping", OrderCheckoutService.SHIPPING_FEE);
            response.put("total", totals.total());

            return ResponseEntity.ok(response);
        } catch (IllegalArgumentException ex) {
            return error(HttpStatus.BAD_REQUEST, ex.getMessage());
        } catch (RazorpayNotConfiguredException ex) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
        } catch (RazorpayGatewayException ex) {
            return error(HttpStatus.BAD_GATEWAY, ex.getMessage());
        } catch (Exception ex) {
            return error(
                    HttpStatus.BAD_REQUEST,
                    "Unable to initiate payment. Please check your details and try again.");
        }
    }

    @PostMapping("/razorpay/verify")
    public ResponseEntity<?> verifyRazorpayPayment(
            @RequestBody Map<String, Object> request,
            HttpSession session) {
        try {
            String razorpayOrderId = value(request, "razorpayOrderId");
            String razorpayPaymentId = value(request, "razorpayPaymentId");
            String razorpaySignature = value(request, "razorpaySignature");

            if (razorpayOrderId.isBlank()
                    || razorpayPaymentId.isBlank()
                    || razorpaySignature.isBlank()) {
                return error(
                        HttpStatus.BAD_REQUEST,
                        "Missing payment verification details.");
            }

            Map<String, BigDecimal> pendingPayments = getPendingPayments(session);
            BigDecimal expectedTotal = pendingPayments.get(razorpayOrderId);
            if (expectedTotal == null) {
                return error(
                        HttpStatus.BAD_REQUEST,
                        "Payment session is invalid or expired. Please try again.");
            }

            if (!razorpayService.verifySignature(
                    razorpayOrderId, razorpayPaymentId, razorpaySignature)) {
                return error(
                        HttpStatus.BAD_REQUEST,
                        "Payment verification failed.");
            }

            long expectedAmountPaise = expectedTotal
                    .multiply(BigDecimal.valueOf(100))
                    .longValueExact();
            if (!razorpayService.verifyCapturedPayment(
                    razorpayOrderId, razorpayPaymentId, expectedAmountPaise)) {
                return error(
                        HttpStatus.BAD_REQUEST,
                        "Payment has not been captured.");
            }

            ConfirmationResult confirmation = orderCheckoutService.confirmRazorpayPayment(
                    razorpayOrderId,
                    razorpayPaymentId,
                    expectedAmountPaise,
                    "INR");
            OrderRecord saved = confirmation.order();

            session.setAttribute(SESSION_CART_KEY, new LinkedHashMap<Long, Integer>());
            pendingPayments.remove(razorpayOrderId);
            session.setAttribute(SESSION_PENDING_PAYMENTS_KEY, pendingPayments);

            Set<Long> guestOrderIds = getGuestOrderIds(session);
            guestOrderIds.add(saved.getId());
            session.setAttribute(SESSION_GUEST_ORDERS_KEY, guestOrderIds);

            return ResponseEntity.status(HttpStatus.CREATED)
                    .body(toResponse(saved));
        } catch (DuplicatePaymentException | DataIntegrityViolationException ex) {
            return error(HttpStatus.CONFLICT, "Payment has already been verified.");
        } catch (RazorpayNotConfiguredException ex) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
        } catch (RazorpayGatewayException ex) {
            return error(HttpStatus.BAD_GATEWAY, ex.getMessage());
        } catch (IllegalArgumentException ex) {
            return error(HttpStatus.BAD_REQUEST, ex.getMessage());
        } catch (Exception ex) {
            return error(
                    HttpStatus.BAD_REQUEST,
                    "Unable to complete order. Please try again.");
        }
    }

    @GetMapping
    public ResponseEntity<?> getOrders(HttpSession session) {
        Object userId = session.getAttribute("userId");
        if (!(userId instanceof Long)) {
            return error(HttpStatus.UNAUTHORIZED, "Please sign in.");
        }

        List<Map<String, Object>> orders = orderRepository
                .findAllByUserIdOrderByCreatedAtDesc((Long) userId)
                .stream()
                .filter(OrderCheckoutService::isConfirmedOrder)
                .map(this::toResponse)
                .toList();

        return ResponseEntity.ok(orders);
    }

    @GetMapping("/{id}")
    public ResponseEntity<?> getOrder(
            @PathVariable Long id, HttpSession session) {
        Object sessionUserId = session.getAttribute("userId");
        Long userId = sessionUserId instanceof Long uid ? uid : null;
        Set<Long> guestOrderIds = getGuestOrderIds(session);

        if (userId == null && !guestOrderIds.contains(id)) {
            return error(HttpStatus.UNAUTHORIZED, "Please sign in.");
        }

        OrderRecord order = orderRepository.findById(id).orElse(null);
        boolean ownerMatch = userId != null && userId.equals(order != null ? order.getUserId() : null);
        boolean guestMatch = guestOrderIds.contains(id);

        if (order == null || (!ownerMatch && !guestMatch)) {
            return error(HttpStatus.NOT_FOUND, "Order not found.");
        }

        return ResponseEntity.ok(toResponse(order));
    }

    private ValidatedCheckout validateCheckoutDetails(Map<String, Object> request) {
        Object rawCustomer = request.get("customer");
        Object rawAddress = request.get("address");
        if (!(rawCustomer instanceof Map<?, ?> customer)
                || !(rawAddress instanceof Map<?, ?> address)) {
            return null;
        }

        String fullName = value(customer, "fullName");
        String email = value(customer, "email");
        String phone = value(customer, "phone");
        String street = value(address, "street");
        String city = value(address, "city");
        String state = value(address, "state");
        String pincode = value(address, "pincode");

        if (fullName.isBlank() || email.isBlank()
                || phone.isBlank() || street.isBlank()
                || city.isBlank() || state.isBlank()
                || !pincode.matches("[0-9]{6}")) {
            return null;
        }

        return new ValidatedCheckout(
                new CustomerDetails(fullName, email, phone),
                new AddressDetails(street, city, state, pincode));
    }

    public static String formatOrderReference(Long id, java.time.LocalDateTime createdAt) {
        int year = (createdAt != null ? createdAt : java.time.LocalDateTime.now()).getYear();
        long numericId = id != null ? id : 0L;
        return String.format("WHM-%04d-%04d", year, numericId);
    }

    private Map<String, Object> toResponse(OrderRecord order) {
        return toOrderResponse(order, mapper);
    }

    public static Map<String, Object> toOrderResponse(
            OrderRecord order,
            ObjectMapper mapper) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", order.getId());
        result.put("orderReference", formatOrderReference(order.getId(), order.getCreatedAt()));
        result.put("createdAt", order.getCreatedAt());
        result.put("status", order.getStatus());
        result.put("subtotal", order.getSubtotal());
        result.put("total", order.getTotal());
        result.put("paymentMethod", order.getPaymentMethod() != null
                ? order.getPaymentMethod()
                : OrderCheckoutService.PAYMENT_METHOD_RAZORPAY);
        result.put("paymentStatus", order.getPaymentStatus());
        result.put("razorpayOrderId", order.getRazorpayOrderId());
        result.put("razorpayPaymentId", order.getRazorpayPaymentId());
        result.put("customer", Map.of(
                "fullName", order.getFullName(),
                "email", order.getEmail(),
                "phone", order.getPhone()));
        result.put("address", Map.of(
                "street", order.getStreet(),
                "city", order.getCity(),
                "state", order.getState(),
                "pincode", order.getPincode()));

        try {
            List<Map<String, Object>> items = mapper.readValue(
                    order.getItemsJson(),
                    new TypeReference<List<Map<String, Object>>>() {});
            result.put("items", items);
        } catch (Exception ex) {
            result.put("items", List.of());
        }

        return result;
    }

    private String value(Map<?, ?> data, String key) {
        Object v = data.get(key);
        return v == null ? "" : v.toString().trim();
    }

    private ResponseEntity<Map<String, String>> error(
            HttpStatus status, String message) {
        return ResponseEntity.status(status)
                .body(Map.of("message", message));
    }

    private record ValidatedCheckout(
            CustomerDetails customer,
            AddressDetails address) {
    }
}
