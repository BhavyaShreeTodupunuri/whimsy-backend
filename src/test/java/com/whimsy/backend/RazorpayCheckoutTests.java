package com.whimsy.backend;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.whimsy.backend.controller.OrderController;
import com.whimsy.backend.controller.RazorpayWebhookController;
import com.whimsy.backend.entity.OrderRecord;
import com.whimsy.backend.entity.Product;
import com.whimsy.backend.repository.OrderRepository;
import com.whimsy.backend.repository.ProductRepository;
import com.whimsy.backend.service.OrderCheckoutService;
import com.whimsy.backend.service.OrderCheckoutService.AddressDetails;
import com.whimsy.backend.service.OrderCheckoutService.ConfirmationResult;
import com.whimsy.backend.service.OrderCheckoutService.CustomerDetails;
import com.whimsy.backend.service.OrderCheckoutService.DuplicatePaymentException;
import com.whimsy.backend.service.RazorpayService;
import com.whimsy.backend.service.RazorpayService.RazorpayGatewayException;
import com.whimsy.backend.service.RazorpayService.RazorpayNotConfiguredException;
import com.whimsy.backend.service.RazorpayService.RazorpayOrder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RazorpayCheckoutTests {

    private static final String TEST_KEY_ID = "rzp_test_123456";
    private static final String TEST_KEY_SECRET = "test_secret_abcdef";
    private static final String TEST_WEBHOOK_SECRET = "whsec_test_987654";

    private final ObjectMapper mapper = new ObjectMapper();
    private OrderRepository orderRepository;
    private ProductRepository productRepository;
    private OrderCheckoutService checkoutService;
    private RazorpayService razorpayService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        orderRepository = mock(OrderRepository.class);
        productRepository = mock(ProductRepository.class);
        checkoutService = new OrderCheckoutService(orderRepository, productRepository);
        razorpayService = spy(new RazorpayService(TEST_KEY_ID, TEST_KEY_SECRET, TEST_WEBHOOK_SECRET));

        OrderController orderController = new OrderController(
                orderRepository, checkoutService, razorpayService);
        RazorpayWebhookController webhookController = new RazorpayWebhookController(
                razorpayService, checkoutService);
        mockMvc = MockMvcBuilders.standaloneSetup(orderController, webhookController).build();
    }

    @Test
    void orderRecordDefaultsPaymentStatusToPending() {
        OrderRecord fresh = new OrderRecord();
        assertEquals("PENDING", fresh.getPaymentStatus());
        assertEquals("RAZORPAY", fresh.getPaymentMethod());
    }

    @Test
    void lockingQueriesUseTidbCompatibleNativeForUpdateWithoutLockAnnotation() throws Exception {
        var orderMethod = OrderRepository.class.getMethod("findByRazorpayOrderIdForUpdate", String.class);
        assertNull(orderMethod.getAnnotation(org.springframework.data.jpa.repository.Lock.class));
        var orderQuery = orderMethod.getAnnotation(org.springframework.data.jpa.repository.Query.class);
        assertNotNull(orderQuery);
        assertTrue(orderQuery.nativeQuery());
        assertTrue(orderQuery.value().endsWith("FOR UPDATE"));
        assertFalse(orderQuery.value().toUpperCase().contains("FOR UPDATE OF"));

        var productMethod = ProductRepository.class.getMethod("findByIdForUpdate", Long.class);
        assertNull(productMethod.getAnnotation(org.springframework.data.jpa.repository.Lock.class));
        var productQuery = productMethod.getAnnotation(org.springframework.data.jpa.repository.Query.class);
        assertNotNull(productQuery);
        assertTrue(productQuery.nativeQuery());
        assertTrue(productQuery.value().endsWith("FOR UPDATE"));
        assertFalse(productQuery.value().toUpperCase().contains("FOR UPDATE OF"));
    }

    @Test
    void formatsBrandedOrderReferenceFromCreatedAtYearAndId() {
        assertEquals("WHM-2026-0004",
                OrderController.formatOrderReference(4L, java.time.LocalDateTime.of(2026, 12, 22, 10, 0)));
        assertEquals("WHM-2027-0005",
                OrderController.formatOrderReference(5L, java.time.LocalDateTime.of(2027, 1, 15, 9, 30)));
        assertEquals("WHM-2026-0025",
                OrderController.formatOrderReference(25L, java.time.LocalDateTime.of(2026, 5, 1, 0, 0)));
        assertEquals("WHM-2026-12345",
                OrderController.formatOrderReference(12345L, java.time.LocalDateTime.of(2026, 5, 1, 0, 0)));
    }

    @Test
    void razorpaySignatureAndWebhookSignatureValidation() throws Exception {
        String orderId = "order_RzpTest1";
        String paymentId = "pay_RzpTest1";
        String validSig = sign(orderId + "|" + paymentId, TEST_KEY_SECRET);

        assertTrue(razorpayService.verifySignature(orderId, paymentId, validSig));
        assertFalse(razorpayService.verifySignature(orderId, paymentId, "deadbeef"));
        assertFalse(razorpayService.verifySignature("order_other", paymentId, validSig));

        String rawWebhook = "{\"event\":\"payment.captured\"}";
        String validWebhookSig = sign(rawWebhook, TEST_WEBHOOK_SECRET);
        assertTrue(razorpayService.verifyWebhookSignature(rawWebhook, validWebhookSig));
        assertFalse(razorpayService.verifyWebhookSignature(rawWebhook, "bad_sig"));
        assertFalse(razorpayService.verifyWebhookSignature("{\"event\":\"tampered\"}", validWebhookSig));

        assertTrue(razorpayService.isCapturedPaymentValid(
                mapper.readTree("""
                        {"id":"pay_RzpTest1","status":"captured","order_id":"order_RzpTest1","amount":43000,"currency":"INR"}
                        """),
                orderId,
                43000L));
        assertFalse(razorpayService.isCapturedPaymentValid(
                mapper.readTree("""
                        {"id":"pay_RzpTest1","status":"authorized","order_id":"order_RzpTest1","amount":43000,"currency":"INR"}
                        """),
                orderId,
                43000L));

        RazorpayService unconfigured = new RazorpayService("", "", "");
        assertFalse(unconfigured.isConfigured());
        assertFalse(unconfigured.isWebhookConfigured());
        assertThrows(RazorpayNotConfiguredException.class,
                () -> unconfigured.createOrder(10000L, "rcpt_1"));
    }

    @Test
    void pendingOrderCreationIsIdempotentAndDoesNotDeductStock() {
        Product product = product(1L, "Ribbon Clip", "150.00", 5);
        when(productRepository.findById(1L)).thenReturn(Optional.of(product));
        when(orderRepository.findByRazorpayOrderId("order_pending_1")).thenReturn(Optional.empty());
        when(orderRepository.save(any(OrderRecord.class))).thenAnswer(inv -> {
            OrderRecord r = inv.getArgument(0);
            ReflectionTestUtils.setField(r, "id", 11L);
            return r;
        });

        OrderRecord created = checkoutService.createPendingRazorpayOrder(
                null,
                Map.of(1L, 2),
                new CustomerDetails("Asha", "asha@example.com", "9876543210"),
                new AddressDetails("12 Rose St", "Pune", "MH", "411001"),
                "order_pending_1");

        assertEquals("PENDING", created.getPaymentStatus());
        assertEquals("PENDING_PAYMENT", created.getStatus());
        assertEquals("order_pending_1", created.getRazorpayOrderId());
        assertNull(created.getRazorpayPaymentId());
        assertEquals(new BigDecimal("330.00"), created.getTotal());
        assertEquals(5, product.getStock());
        assertFalse(OrderCheckoutService.isConfirmedOrder(created));

        // Retry with same razorpayOrderId returns existing record without creating a duplicate
        when(orderRepository.findByRazorpayOrderId("order_pending_1")).thenReturn(Optional.of(created));
        OrderRecord retried = checkoutService.createPendingRazorpayOrder(
                null,
                Map.of(1L, 2),
                new CustomerDetails("Asha", "asha@example.com", "9876543210"),
                new AddressDetails("12 Rose St", "Pune", "MH", "411001"),
                "order_pending_1");

        assertSame(created, retried);
        verify(orderRepository, times(1)).save(any(OrderRecord.class));
    }

    @Test
    void sharedConfirmationDeductsStockOnceAndIsIdempotentAcrossBrowserAndWebhook() {
        Product product = product(1L, "Ribbon Clip", "150.00", 5);
        when(productRepository.findById(1L)).thenReturn(Optional.of(product));
        when(productRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(product));
        when(orderRepository.save(any(OrderRecord.class))).thenAnswer(inv -> {
            OrderRecord r = inv.getArgument(0);
            if (r.getId() == null) {
                ReflectionTestUtils.setField(r, "id", 12L);
            }
            return r;
        });

        OrderRecord pending = checkoutService.createPendingRazorpayOrder(
                null,
                Map.of(1L, 2),
                new CustomerDetails("Asha", "asha@example.com", "9876543210"),
                new AddressDetails("12 Rose St", "Pune", "MH", "411001"),
                "order_shared_1");
        when(orderRepository.findByRazorpayOrderIdForUpdate("order_shared_1"))
                .thenReturn(Optional.of(pending));

        ConfirmationResult first = checkoutService.confirmRazorpayPayment(
                "order_shared_1", "pay_shared_1", 33000L, "INR");
        assertTrue(first.newlyConfirmed());
        assertEquals("PAID", first.order().getPaymentStatus());
        assertEquals("PLACED", first.order().getStatus());
        assertEquals(3, product.getStock());
        assertTrue(OrderCheckoutService.isConfirmedOrder(first.order()));

        // Second confirmation with same paymentId does NOT deduct stock again
        ConfirmationResult duplicate = checkoutService.confirmRazorpayPayment(
                "order_shared_1", "pay_shared_1", 33000L, "INR");
        assertFalse(duplicate.newlyConfirmed());
        assertEquals(3, product.getStock());

        // Different paymentId for already-paid order throws DuplicatePaymentException
        assertThrows(DuplicatePaymentException.class, () ->
                checkoutService.confirmRazorpayPayment(
                        "order_shared_1", "pay_other_99", 33000L, "INR"));
    }

    @Test
    void webhookRecoversOrderWhenBrowserClosedAndIgnoresDuplicates() throws Exception {
        Product product = product(10L, "Pearl Pin", "200.00", 4);
        when(productRepository.findById(10L)).thenReturn(Optional.of(product));
        when(productRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(product));

        AtomicReference<OrderRecord> storedRef = new AtomicReference<>();
        when(orderRepository.save(any(OrderRecord.class))).thenAnswer(inv -> {
            OrderRecord rec = inv.getArgument(0);
            if (rec.getId() == null) {
                ReflectionTestUtils.setField(rec, "id", 88L);
            }
            storedRef.set(rec);
            return rec;
        });

        OrderRecord pending = checkoutService.createPendingRazorpayOrder(
                null,
                Map.of(10L, 2),
                new CustomerDetails("Guest Buyer", "guest@example.com", "9876543210"),
                new AddressDetails("42 Lane", "Jaipur", "RJ", "302001"),
                "order_webhook_88");
        when(orderRepository.findByRazorpayOrderIdForUpdate("order_webhook_88"))
                .thenAnswer(inv -> Optional.ofNullable(storedRef.get()));

        String webhookBody = """
                {
                  "event": "payment.captured",
                  "payload": {
                    "payment": {
                      "entity": {
                        "id": "pay_webhook_88",
                        "order_id": "order_webhook_88",
                        "status": "captured",
                        "amount": 43000,
                        "currency": "INR"
                      }
                    }
                  }
                }
                """;

        // Invalid signature rejected
        mockMvc.perform(post("/api/webhooks/razorpay")
                        .header("X-Razorpay-Signature", "invalid_signature")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(webhookBody))
                .andExpect(status().isUnauthorized());
        assertEquals(4, product.getStock());

        // Valid signature confirms pending order without browser session
        String validWebhookSig = sign(webhookBody, TEST_WEBHOOK_SECRET);
        mockMvc.perform(post("/api/webhooks/razorpay")
                        .header("X-Razorpay-Signature", validWebhookSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(webhookBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("confirmed"))
                .andExpect(jsonPath("$.orderId").value(88));
        assertEquals(2, product.getStock());
        assertEquals("PAID", storedRef.get().getPaymentStatus());
        assertEquals("PLACED", storedRef.get().getStatus());

        // Duplicate webhook delivery returns already_confirmed without deducting stock again
        mockMvc.perform(post("/api/webhooks/razorpay")
                        .header("X-Razorpay-Signature", validWebhookSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(webhookBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("already_confirmed"));
        assertEquals(2, product.getStock());
    }

    @Test
    void codPostOrdersEndpointIsDisabled() throws Exception {
        mockMvc.perform(post("/api/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isMethodNotAllowed());
    }

    @Test
    void missingPendingOrderIsRejectedAndErrorsMapTo503And502() throws Exception {
        Product product = product(10L, "Pearl Pin", "200.00", 4);
        when(productRepository.findById(10L)).thenReturn(Optional.of(product));

        MockHttpSession session = new MockHttpSession();
        Map<Long, Integer> cart = new LinkedHashMap<>();
        cart.put(10L, 1);
        session.setAttribute("whimsyCart", cart);

        String customerAddressJson = """
                "customer":{"fullName":"Guest Buyer","email":"guest@example.com","phone":"9876543210"},
                "address":{"street":"42 Lane","city":"Jaipur","state":"RJ","pincode":"302001"}
                """;

        doThrow(new RazorpayNotConfiguredException("Razorpay payment gateway is not configured."))
                .when(razorpayService).createOrder(anyLong(), any());
        mockMvc.perform(post("/api/orders/razorpay/create")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{" + customerAddressJson + "}"))
                .andExpect(status().isServiceUnavailable());

        doThrow(new RazorpayGatewayException("Unable to initiate Razorpay payment."))
                .when(razorpayService).createOrder(anyLong(), any());
        mockMvc.perform(post("/api/orders/razorpay/create")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{" + customerAddressJson + "}"))
                .andExpect(status().isBadGateway());

        String sig = sign("order_unknown|pay_1", TEST_KEY_SECRET);
        mockMvc.perform(post("/api/orders/razorpay/verify")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"razorpayOrderId\":\"order_unknown\",\"razorpayPaymentId\":\"pay_1\",\"razorpaySignature\":\"" + sig + "\"," + customerAddressJson + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Payment session is invalid or expired. Please try again."));
    }

    @Test
    void guestRazorpayCreateAndVerifyFlowPreservesCartUntilCapturedAndHandles409() throws Exception {
        Product product = product(10L, "Pearl Pin", "200.00", 4);
        when(productRepository.findById(10L)).thenReturn(Optional.of(product));
        when(productRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(product));
        doReturn(new RazorpayOrder("order_rzp_100", 43000L, "INR", TEST_KEY_ID))
                .when(razorpayService).createOrder(eq(43000L), any());

        AtomicReference<OrderRecord> storedRef = new AtomicReference<>();
        when(orderRepository.save(any(OrderRecord.class))).thenAnswer(inv -> {
            OrderRecord rec = inv.getArgument(0);
            if (rec.getId() == null) {
                ReflectionTestUtils.setField(rec, "id", 77L);
            }
            storedRef.set(rec);
            return rec;
        });
        when(orderRepository.findByRazorpayOrderIdForUpdate("order_rzp_100"))
                .thenAnswer(inv -> Optional.ofNullable(storedRef.get()));

        MockHttpSession session = new MockHttpSession();
        Map<Long, Integer> cart = new LinkedHashMap<>();
        cart.put(10L, 2);
        session.setAttribute("whimsyCart", cart);

        String customerAddressJson = """
                "customer":{"fullName":"Guest Buyer","email":"guest@example.com","phone":"9876543210"},
                "address":{"street":"42 Lane","city":"Jaipur","state":"RJ","pincode":"302001"}
                """;

        mockMvc.perform(post("/api/orders/razorpay/create")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{" + customerAddressJson + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.razorpayOrderId").value("order_rzp_100"))
                .andExpect(jsonPath("$.amount").value(43000))
                .andExpect(jsonPath("$.total").value(430.00));

        assertNotNull(storedRef.get());
        assertEquals("PENDING", storedRef.get().getPaymentStatus());
        assertEquals("PENDING_PAYMENT", storedRef.get().getStatus());
        assertEquals(4, product.getStock());

        String validSig = sign("order_rzp_100|pay_1", TEST_KEY_SECRET);

        // Uncaptured payment must fail without clearing cart
        doReturn(false).when(razorpayService)
                .verifyCapturedPayment("order_rzp_100", "pay_1", 43000L);
        mockMvc.perform(post("/api/orders/razorpay/verify")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"razorpayOrderId\":\"order_rzp_100\",\"razorpayPaymentId\":\"pay_1\",\"razorpaySignature\":\"" + validSig + "\"," + customerAddressJson + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Payment has not been captured."));

        @SuppressWarnings("unchecked")
        Map<Long, Integer> cartAfterUncaptured = (Map<Long, Integer>) session.getAttribute("whimsyCart");
        assertEquals(1, cartAfterUncaptured.size());

        // Captured payment with concurrent duplicate DB exception -> 409
        doReturn(true).when(razorpayService)
                .verifyCapturedPayment("order_rzp_100", "pay_1", 43000L);
        when(orderRepository.save(any(OrderRecord.class)))
                .thenThrow(new DataIntegrityViolationException("Duplicate entry"));

        mockMvc.perform(post("/api/orders/razorpay/verify")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"razorpayOrderId\":\"order_rzp_100\",\"razorpayPaymentId\":\"pay_1\",\"razorpaySignature\":\"" + validSig + "\"," + customerAddressJson + "}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Payment has already been verified."));

        // Reset save & stock to verify full success + cart clear + guest order retrieval
        product.setStock(4);
        storedRef.get().setPaymentStatus("PENDING");
        storedRef.get().setStatus("PENDING_PAYMENT");
        storedRef.get().setRazorpayPaymentId(null);
        reset(orderRepository);
        when(orderRepository.findByRazorpayOrderIdForUpdate("order_rzp_100"))
                .thenAnswer(inv -> Optional.ofNullable(storedRef.get()));
        when(orderRepository.save(any(OrderRecord.class))).thenAnswer(inv -> {
            OrderRecord rec = inv.getArgument(0);
            storedRef.set(rec);
            return rec;
        });

        mockMvc.perform(post("/api/orders/razorpay/verify")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"razorpayOrderId\":\"order_rzp_100\",\"razorpayPaymentId\":\"pay_1\",\"razorpaySignature\":\"" + validSig + "\"," + customerAddressJson + "}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(77))
                .andExpect(jsonPath("$.paymentMethod").value("RAZORPAY"))
                .andExpect(jsonPath("$.paymentStatus").value("PAID"))
                .andExpect(jsonPath("$.status").value("PLACED"));

        assertEquals(2, product.getStock());

        @SuppressWarnings("unchecked")
        Map<Long, Integer> cartAfterSuccess = (Map<Long, Integer>) session.getAttribute("whimsyCart");
        assertTrue(cartAfterSuccess.isEmpty());

        when(orderRepository.findById(77L)).thenReturn(Optional.of(storedRef.get()));
        mockMvc.perform(get("/api/orders/77").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(77))
                .andExpect(jsonPath("$.paymentMethod").value("RAZORPAY"))
                .andExpect(jsonPath("$.paymentStatus").value("PAID"));
    }

    private static Product product(Long id, String name, String price, int stock) {
        Product p = new Product();
        ReflectionTestUtils.setField(p, "id", id);
        p.setName(name);
        p.setPrice(new BigDecimal(price));
        p.setStock(stock);
        return p;
    }

    private static String sign(String payload, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] digest = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
