package com.whimsy.backend;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.whimsy.backend.controller.AdminOrderController;
import com.whimsy.backend.controller.AuthController;
import com.whimsy.backend.controller.CartController;
import com.whimsy.backend.controller.CsrfController;
import com.whimsy.backend.controller.ProductController;
import com.whimsy.backend.controller.UserController;
import com.whimsy.backend.entity.OrderRecord;
import com.whimsy.backend.entity.Product;
import com.whimsy.backend.entity.User;
import com.whimsy.backend.repository.OrderRepository;
import com.whimsy.backend.repository.ProductRepository;
import com.whimsy.backend.repository.UserRepository;
import com.whimsy.backend.security.OwnerRoleHelper;
import com.whimsy.backend.service.OrderCheckoutService;
import com.whimsy.backend.service.RazorpayService;
import com.whimsy.backend.service.RazorpayService.RazorpayPaymentDetails;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {
        ProductController.class,
        AdminOrderController.class,
        AuthController.class,
        CsrfController.class,
        CartController.class,
        UserController.class
})
@Import({SecurityConfig.class, OrderCheckoutService.class})
class AdminManagementTests {

    @Autowired
    private MockMvc mockMvc;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @MockitoBean
    private ProductRepository productRepository;

    @MockitoBean
    private OrderRepository orderRepository;

    @MockitoBean
    private UserRepository userRepository;

    @MockitoBean
    private PasswordEncoder passwordEncoder;

    @MockitoBean
    private RazorpayService razorpayService;

    @Test
    void guestsReceive401AndCustomersReceive403OnAllOwnerManagementEndpoints() throws Exception {
        MockHttpSession guestSession = new MockHttpSession();
        String validProductJson = """
                {"name":"Bow Clip","description":"Cute","price":199.00,"category":"Hair Accessories","stock":5,"imageUrl":"https://example.com/bow.jpg"}
                """;

        mockMvc.perform(withCsrf(post("/api/products"), guestSession)
                        .contentType(MediaType.APPLICATION_JSON).content(validProductJson))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(withCsrf(put("/api/products/1"), guestSession)
                        .contentType(MediaType.APPLICATION_JSON).content(validProductJson))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(withCsrf(delete("/api/products/1"), guestSession))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/admin/orders").session(guestSession))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(withCsrf(patch("/api/admin/orders/1/status"), guestSession)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"PACKED\"}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(withCsrf(post("/api/admin/orders/reconcile"), guestSession)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"razorpayPaymentId\":\"pay_1\"}"))
                .andExpect(status().isUnauthorized());

        MockHttpSession customerSession = signedInSession(20L, "buyer@example.com", OwnerRoleHelper.ROLE_CUSTOMER);
        mockMvc.perform(withCsrf(post("/api/products"), customerSession)
                        .contentType(MediaType.APPLICATION_JSON).content(validProductJson))
                .andExpect(status().isForbidden());
        mockMvc.perform(withCsrf(put("/api/products/1"), customerSession)
                        .contentType(MediaType.APPLICATION_JSON).content(validProductJson))
                .andExpect(status().isForbidden());
        mockMvc.perform(withCsrf(delete("/api/products/1"), customerSession))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/admin/orders").session(customerSession))
                .andExpect(status().isForbidden());
        mockMvc.perform(withCsrf(patch("/api/admin/orders/1/status"), customerSession)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"PACKED\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(withCsrf(post("/api/admin/orders/reconcile"), customerSession)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"razorpayPaymentId\":\"pay_1\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void ownerCanCreateEditDeleteAndValidateProducts() throws Exception {
        MockHttpSession ownerSession = signedInSession(1L, OwnerRoleHelper.OWNER_EMAIL, OwnerRoleHelper.ROLE_OWNER);

        when(productRepository.save(any(Product.class))).thenAnswer(inv -> {
            Product p = inv.getArgument(0);
            if (p.getId() == null) {
                ReflectionTestUtils.setField(p, "id", 15L);
            }
            return p;
        });

        // Create valid product
        mockMvc.perform(withCsrf(post("/api/products"), ownerSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Pearl Clip","description":"Handmade","price":249.00,"category":"Hair Accessories","stock":8,"imageUrl":"https://example.com/p.jpg"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(15))
                .andExpect(jsonPath("$.name").value("Pearl Clip"))
                .andExpect(jsonPath("$.stock").value(8));

        // Validation errors on create (non-positive price, negative stock, missing name)
        mockMvc.perform(withCsrf(post("/api/products"), ownerSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"","price":100,"category":"Hair Accessories","stock":1}
                                """))
                .andExpect(status().isBadRequest());
        mockMvc.perform(withCsrf(post("/api/products"), ownerSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Pin","price":0,"category":"Hair Accessories","stock":1}
                                """))
                .andExpect(status().isBadRequest());
        mockMvc.perform(withCsrf(post("/api/products"), ownerSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Pin","price":100,"category":"Hair Accessories","stock":-1}
                                """))
                .andExpect(status().isBadRequest());

        // Edit existing product
        Product existing = new Product();
        ReflectionTestUtils.setField(existing, "id", 15L);
        existing.setName("Pearl Clip");
        existing.setPrice(new BigDecimal("249.00"));
        existing.setCategory("Hair Accessories");
        existing.setStock(8);
        when(productRepository.findById(15L)).thenReturn(Optional.of(existing));

        mockMvc.perform(withCsrf(put("/api/products/15"), ownerSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Silk Pearl Clip","description":"Updated","price":299.00,"category":"Hair Accessories","stock":12,"imageUrl":"https://example.com/p2.jpg"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Silk Pearl Clip"))
                .andExpect(jsonPath("$.price").value(299.00))
                .andExpect(jsonPath("$.stock").value(12));

        // 404 on missing product edit/delete/get
        when(productRepository.findById(999L)).thenReturn(Optional.empty());
        mockMvc.perform(get("/api/products/999"))
                .andExpect(status().isNotFound());
        mockMvc.perform(withCsrf(put("/api/products/999"), ownerSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"X","price":100,"category":"Hair Accessories","stock":1}
                                """))
                .andExpect(status().isNotFound());
        mockMvc.perform(withCsrf(delete("/api/products/999"), ownerSession))
                .andExpect(status().isNotFound());

        // Delete existing product
        mockMvc.perform(withCsrf(delete("/api/products/15"), ownerSession))
                .andExpect(status().isNoContent());
        verify(productRepository).delete(existing);
    }

    @Test
    void ownerCanListOrdersAndUpdateValidStatuses() throws Exception {
        MockHttpSession ownerSession = signedInSession(1L, OwnerRoleHelper.OWNER_EMAIL, OwnerRoleHelper.ROLE_OWNER);

        OrderRecord newer = order(4L, "PLACED", LocalDateTime.of(2026, 12, 22, 18, 0));
        OrderRecord pending = order(5L, "PENDING_PAYMENT", LocalDateTime.of(2026, 12, 22, 19, 0));
        pending.setPaymentStatus("PENDING");
        OrderRecord older = order(2L, "SHIPPED", LocalDateTime.of(2026, 12, 20, 10, 0));
        when(orderRepository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(pending, newer, older));

        mockMvc.perform(get("/api/admin/orders").session(ownerSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].id").value(4))
                .andExpect(jsonPath("$[0].orderReference").value("WHM-2026-0004"))
                .andExpect(jsonPath("$[0].customer.fullName").value("Asha"))
                .andExpect(jsonPath("$[0].customer.email").value("asha@example.com"))
                .andExpect(jsonPath("$[0].address.pincode").value("411001"))
                .andExpect(jsonPath("$[0].paymentMethod").value("RAZORPAY"))
                .andExpect(jsonPath("$[0].paymentStatus").value("PAID"))
                .andExpect(jsonPath("$[0].razorpayPaymentId").value("pay_test_4"))
                .andExpect(jsonPath("$[0].status").value("PLACED"))
                .andExpect(jsonPath("$[1].orderReference").value("WHM-2026-0002"));

        when(orderRepository.findById(4L)).thenReturn(Optional.of(newer));
        when(orderRepository.save(any(OrderRecord.class))).thenAnswer(inv -> inv.getArgument(0));

        mockMvc.perform(withCsrf(patch("/api/admin/orders/4/status"), ownerSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"packed\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PACKED"))
                .andExpect(jsonPath("$.orderReference").value("WHM-2026-0004"));

        // Unsupported status (e.g. CANCELLED) -> 400
        mockMvc.perform(withCsrf(patch("/api/admin/orders/4/status"), ownerSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"CANCELLED\"}"))
                .andExpect(status().isBadRequest());

        // Missing order -> 404
        when(orderRepository.findById(404L)).thenReturn(Optional.empty());
        mockMvc.perform(withCsrf(patch("/api/admin/orders/404/status"), ownerSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"SHIPPED\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void ownerCanReconcileCapturedPaymentIdempotentlyWithoutExposingPii() throws Exception {
        MockHttpSession ownerSession = signedInSession(1L, OwnerRoleHelper.OWNER_EMAIL, OwnerRoleHelper.ROLE_OWNER);

        Product product = new Product();
        ReflectionTestUtils.setField(product, "id", 1L);
        product.setName("Bow Clip");
        product.setPrice(new BigDecimal("100.00"));
        product.setStock(5);
        when(productRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(product));

        OrderRecord pending = order(9L, "PENDING_PAYMENT", LocalDateTime.of(2026, 12, 24, 0, 20));
        pending.setPaymentStatus("PENDING");
        pending.setRazorpayOrderId("order_rec_9");
        pending.setRazorpayPaymentId(null);
        pending.setSubtotal(new BigDecimal("200.00"));
        pending.setTotal(new BigDecimal("230.00"));
        pending.setItemsJson("[{\"id\":1,\"quantity\":2}]");

        when(orderRepository.findByRazorpayOrderIdForUpdate("order_rec_9"))
                .thenReturn(Optional.of(pending));
        when(orderRepository.save(any(OrderRecord.class))).thenAnswer(inv -> inv.getArgument(0));

        // Missing/blank payment ID -> 400
        mockMvc.perform(withCsrf(post("/api/admin/orders/reconcile"), ownerSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"razorpayPaymentId\":\"  \"}"))
                .andExpect(status().isBadRequest());

        // Invalid/unknown payment ID -> 400
        when(razorpayService.fetchPayment("pay_missing"))
                .thenThrow(new IllegalArgumentException("Invalid or unknown Razorpay payment ID."));
        mockMvc.perform(withCsrf(post("/api/admin/orders/reconcile"), ownerSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"razorpayPaymentId\":\"pay_missing\"}"))
                .andExpect(status().isBadRequest());

        // Uncaptured payment -> 400
        when(razorpayService.fetchPayment("pay_auth_only"))
                .thenReturn(new RazorpayPaymentDetails("pay_auth_only", "order_rec_9", "authorized", 23000L, "INR"));
        mockMvc.perform(withCsrf(post("/api/admin/orders/reconcile"), ownerSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"razorpayPaymentId\":\"pay_auth_only\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Payment has not been captured."));
        assertEquals(5, product.getStock());

        // Amount mismatch -> 400
        when(razorpayService.fetchPayment("pay_wrong_amt"))
                .thenReturn(new RazorpayPaymentDetails("pay_wrong_amt", "order_rec_9", "captured", 10000L, "INR"));
        mockMvc.perform(withCsrf(post("/api/admin/orders/reconcile"), ownerSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"razorpayPaymentId\":\"pay_wrong_amt\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Payment amount does not match order total."));
        assertEquals(5, product.getStock());

        // Valid captured payment -> 200 reconciled, stock deducted once, no customer PII in response
        when(razorpayService.fetchPayment("pay_valid_9"))
                .thenReturn(new RazorpayPaymentDetails("pay_valid_9", "order_rec_9", "captured", 23000L, "INR"));
        mockMvc.perform(withCsrf(post("/api/admin/orders/reconcile"), ownerSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"razorpayPaymentId\":\"pay_valid_9\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("reconciled"))
                .andExpect(jsonPath("$.orderId").value(9))
                .andExpect(jsonPath("$.orderReference").value("WHM-2026-0009"))
                .andExpect(jsonPath("$.orderStatus").value("PLACED"))
                .andExpect(jsonPath("$.paymentStatus").value("PAID"))
                .andExpect(jsonPath("$.razorpayOrderId").value("order_rec_9"))
                .andExpect(jsonPath("$.razorpayPaymentId").value("pay_valid_9"))
                .andExpect(jsonPath("$.customer").doesNotExist())
                .andExpect(jsonPath("$.address").doesNotExist());
        assertEquals(3, product.getStock());

        // Duplicate reconciliation -> 200 already_confirmed, stock NOT deducted again
        mockMvc.perform(withCsrf(post("/api/admin/orders/reconcile"), ownerSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"razorpayPaymentId\":\"pay_valid_9\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("already_confirmed"))
                .andExpect(jsonPath("$.orderId").value(9));
        assertEquals(3, product.getStock());
    }

    private MockHttpSession signedInSession(Long userId, String email, String role) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("userId", userId);

        User user = new User();
        ReflectionTestUtils.setField(user, "id", userId);
        user.setName(email);
        user.setEmail(email);
        user.setPassword("encoded");
        user.setRole(role);
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));

        return session;
    }

    private MockHttpServletRequestBuilder withCsrf(
            MockHttpServletRequestBuilder builder,
            MockHttpSession session) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/csrf").session(session))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return builder.session(session)
                .header(json.get("headerName").asText(), json.get("token").asText());
    }

    private OrderRecord order(Long id, String status, LocalDateTime createdAt) {
        OrderRecord order = new OrderRecord();
        ReflectionTestUtils.setField(order, "id", id);
        order.setFullName("Asha");
        order.setEmail("asha@example.com");
        order.setPhone("9876543210");
        order.setStreet("12 Rose St");
        order.setCity("Pune");
        order.setState("MH");
        order.setPincode("411001");
        order.setSubtotal(new BigDecimal("300.00"));
        order.setTotal(new BigDecimal("330.00"));
        order.setStatus(status);
        order.setPaymentMethod("RAZORPAY");
        order.setPaymentStatus("PAID");
        order.setRazorpayOrderId("order_test_" + id);
        order.setRazorpayPaymentId("pay_test_" + id);
        order.setCreatedAt(createdAt);
        order.setItemsJson("[{\"id\":1,\"quantity\":2}]");
        return order;
    }
}
