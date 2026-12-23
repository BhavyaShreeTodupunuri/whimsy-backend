package com.whimsy.backend;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.whimsy.backend.controller.AuthController;
import com.whimsy.backend.controller.CartController;
import com.whimsy.backend.controller.CsrfController;
import com.whimsy.backend.controller.ProductController;
import com.whimsy.backend.controller.UserController;
import com.whimsy.backend.entity.Product;
import com.whimsy.backend.entity.User;
import com.whimsy.backend.repository.ProductRepository;
import com.whimsy.backend.repository.UserRepository;
import com.whimsy.backend.security.OwnerRoleHelper;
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
import java.util.List;
import java.util.Optional;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {
        AuthController.class,
        CsrfController.class,
        ProductController.class,
        CartController.class,
        UserController.class
})
@Import(SecurityConfig.class)
class OwnerAuthAndSecurityTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @MockitoBean
    private UserRepository userRepository;

    @MockitoBean
    private ProductRepository productRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private record CsrfHeader(String headerName, String token, MockHttpSession session) {}

    private CsrfHeader fetchCsrf(MockHttpSession session) throws Exception {
        MockHttpServletRequestBuilder request = get("/api/csrf");
        if (session != null) {
            request.session(session);
        }
        MvcResult result = mockMvc.perform(request)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andExpect(jsonPath("$.headerName").value("X-CSRF-TOKEN"))
                .andReturn();

        MockHttpSession activeSession = (MockHttpSession) result.getRequest().getSession(false);
        assertNotNull(activeSession);
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
        return new CsrfHeader(body.get("headerName").asText(), body.get("token").asText(), activeSession);
    }

    private User buildUser(Long id, String name, String email, String rawPassword, String role) {
        User u = new User();
        ReflectionTestUtils.setField(u, "id", id);
        u.setName(name);
        u.setEmail(email);
        u.setPhone("9876543210");
        u.setPassword(passwordEncoder.encode(rawPassword));
        u.setRole(role);
        return u;
    }

    private Product buildProduct(Long id, String name, int stock) {
        Product p = new Product();
        ReflectionTestUtils.setField(p, "id", id);
        p.setName(name);
        p.setPrice(BigDecimal.valueOf(199));
        p.setStock(stock);
        p.setCategory("Accessories");
        return p;
    }

    @Test
    void publicRegisterAlwaysAssignsCustomerAndIgnoresSuppliedRole() throws Exception {
        when(userRepository.existsByEmail("alice@example.com")).thenReturn(false);
        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            ReflectionTestUtils.setField(u, "id", 10L);
            return u;
        });

        CsrfHeader csrf = fetchCsrf(null);

        mockMvc.perform(post("/api/auth/register")
                        .session(csrf.session())
                        .header(csrf.headerName(), csrf.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Alice",
                                  "email": "Alice@example.com",
                                  "password": "password123",
                                  "role": "OWNER"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.email").value("alice@example.com"))
                .andExpect(jsonPath("$.roles", contains("CUSTOMER")));
    }

    @Test
    void publicRegisterRejectsReservedOwnerEmail() throws Exception {
        CsrfHeader csrf = fetchCsrf(null);

        mockMvc.perform(post("/api/auth/register")
                        .session(csrf.session())
                        .header(csrf.headerName(), csrf.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Fake Owner",
                                  "email": "  ShopWithWhimsy@gmail.com ",
                                  "password": "password123"
                                }
                                """))
                .andExpect(status().isForbidden());

        verify(userRepository, never()).save(any());
    }

    @Test
    void ownerLoginRejectsNonOwnerEmail() throws Exception {
        CsrfHeader csrf = fetchCsrf(null);

        mockMvc.perform(post("/api/auth/owner-login")
                        .session(csrf.session())
                        .header(csrf.headerName(), csrf.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "customer@example.com",
                                  "password": "password123"
                                }
                                """))
                .andExpect(status().isForbidden());
    }

    @Test
    void ownerLoginRejectsWrongPassword() throws Exception {
        User owner = buildUser(1L, "Whimsy Owner", OwnerRoleHelper.OWNER_EMAIL, "CorrectPass!", "OWNER");
        when(userRepository.findByEmail(OwnerRoleHelper.OWNER_EMAIL)).thenReturn(Optional.of(owner));

        CsrfHeader csrf = fetchCsrf(null);

        mockMvc.perform(post("/api/auth/owner-login")
                        .session(csrf.session())
                        .header(csrf.headerName(), csrf.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "shopwithwhimsy@gmail.com",
                                  "password": "WrongPassword"
                                }
                                """))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void ownerLoginWorksAcrossSessionAndAllowsProductWrite() throws Exception {
        User owner = buildUser(1L, "Whimsy Owner", OwnerRoleHelper.OWNER_EMAIL, "OwnerPass!123", "OWNER");
        when(userRepository.findByEmail(OwnerRoleHelper.OWNER_EMAIL)).thenReturn(Optional.of(owner));
        when(userRepository.findById(1L)).thenReturn(Optional.of(owner));
        when(productRepository.save(any(Product.class))).thenAnswer(inv -> {
            Product p = inv.getArgument(0);
            ReflectionTestUtils.setField(p, "id", 55L);
            return p;
        });

        CsrfHeader csrf = fetchCsrf(null);

        MvcResult loginResult = mockMvc.perform(post("/api/auth/owner-login")
                        .session(csrf.session())
                        .header(csrf.headerName(), csrf.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "shopwithwhimsy@gmail.com",
                                  "password": "OwnerPass!123"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.email").value(OwnerRoleHelper.OWNER_EMAIL))
                .andExpect(jsonPath("$.user.roles", contains("OWNER")))
                .andReturn();

        MockHttpSession session = (MockHttpSession) loginResult.getRequest().getSession(false);

        mockMvc.perform(get("/api/auth/me").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roles", contains("OWNER")));

        mockMvc.perform(post("/api/products")
                        .session(session)
                        .header(csrf.headerName(), csrf.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Velvet Bow",
                                  "price": 149,
                                  "stock": 10,
                                  "category": "Hair Accessories"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(55))
                .andExpect(jsonPath("$.name").value("Velvet Bow"));

        mockMvc.perform(post("/api/auth/logout")
                        .session(session)
                        .header(csrf.headerName(), csrf.token()))
                .andExpect(status().isOk());

        assertTrue(session.isInvalid());

        // Old CSRF token from invalidated session must be rejected cleanly
        mockMvc.perform(post("/api/products")
                        .header(csrf.headerName(), csrf.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Post Logout Bow",
                                  "price": 149,
                                  "stock": 10
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));

        // Fresh CSRF token on an anonymous session hits 401 authentication requirement
        CsrfHeader freshCsrf = fetchCsrf(null);
        mockMvc.perform(post("/api/products")
                        .session(freshCsrf.session())
                        .header(freshCsrf.headerName(), freshCsrf.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Post Logout Bow",
                                  "price": 149,
                                  "stock": 10
                                }
                                """))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void customerCannotAccessProductWriteEvenWithTamperedDbRoleAndValidCsrf() throws Exception {
        User customer = buildUser(2L, "Customer", "cust@example.com", "Pass!123", "OWNER");
        when(userRepository.findByEmail("cust@example.com")).thenReturn(Optional.of(customer));
        when(userRepository.findById(2L)).thenReturn(Optional.of(customer));

        CsrfHeader csrf = fetchCsrf(null);

        MvcResult loginResult = mockMvc.perform(post("/api/auth/login")
                        .session(csrf.session())
                        .header(csrf.headerName(), csrf.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "cust@example.com",
                                  "password": "Pass!123"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.roles", contains("CUSTOMER")))
                .andReturn();

        MockHttpSession session = (MockHttpSession) loginResult.getRequest().getSession(false);

        mockMvc.perform(post("/api/products")
                        .session(session)
                        .header(csrf.headerName(), csrf.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Unauthorized Bow",
                                  "price": 99,
                                  "stock": 5
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
    }

    @Test
    void anonymousUserCanReadProductsAndUseGuestCartButCannotWriteProducts() throws Exception {
        Product bow = buildProduct(7L, "Pearl Clip", 5);
        when(productRepository.findAll()).thenReturn(List.of(bow));
        when(productRepository.findById(7L)).thenReturn(Optional.of(bow));

        mockMvc.perform(get("/api/products"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].name").value("Pearl Clip"));

        mockMvc.perform(get("/api/cart"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));

        CsrfHeader csrf = fetchCsrf(null);

        mockMvc.perform(post("/api/products")
                        .session(csrf.session())
                        .header(csrf.headerName(), csrf.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Anon Bow",
                                  "price": 99,
                                  "stock": 5
                                }
                                """))
                .andExpect(status().isUnauthorized());

        MvcResult cartResult = mockMvc.perform(post("/api/cart/items")
                        .session(csrf.session())
                        .header(csrf.headerName(), csrf.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "productId": 7,
                                  "quantity": 2
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].quantity").value(2))
                .andReturn();

        MockHttpSession guestSession = (MockHttpSession) cartResult.getRequest().getSession(false);
        mockMvc.perform(get("/api/cart").session(guestSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)));
    }

    @Test
    void profileUpdateRequiresSessionAndBlocksUpdatingAnotherUsersEmail() throws Exception {
        CsrfHeader anonCsrf = fetchCsrf(null);

        mockMvc.perform(put("/api/user/profile")
                        .session(anonCsrf.session())
                        .header(anonCsrf.headerName(), anonCsrf.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "shopwithwhimsy@gmail.com",
                                  "name": "Hijacked"
                                }
                                """))
                .andExpect(status().isUnauthorized());

        User alice = buildUser(3L, "Alice", "alice@example.com", "Pass!123", "CUSTOMER");
        when(userRepository.findById(3L)).thenReturn(Optional.of(alice));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        MockHttpSession aliceSession = new MockHttpSession();
        aliceSession.setAttribute("userId", 3L);
        CsrfHeader aliceCsrf = fetchCsrf(aliceSession);

        mockMvc.perform(put("/api/user/profile")
                        .session(aliceCsrf.session())
                        .header(aliceCsrf.headerName(), aliceCsrf.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "shopwithwhimsy@gmail.com",
                                  "name": "Hijacked"
                                }
                                """))
                .andExpect(status().isForbidden());

        mockMvc.perform(put("/api/user/profile")
                        .session(aliceCsrf.session())
                        .header(aliceCsrf.headerName(), aliceCsrf.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Alice Updated",
                                  "phone": "9999999999"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Alice Updated"))
                .andExpect(jsonPath("$.email").value("alice@example.com"))
                .andExpect(jsonPath("$.roles", contains("CUSTOMER")));
    }

    @Test
    void customerLoginRotatesSessionIdPreservesGuestCartAndMaintainsAuth() throws Exception {
        User customer = buildUser(4L, "Bob", "bob@example.com", "BobPass!123", "CUSTOMER");
        Product bow = buildProduct(8L, "Silk Scrunchie", 10);
        when(userRepository.findByEmail("bob@example.com")).thenReturn(Optional.of(customer));
        when(userRepository.findById(4L)).thenReturn(Optional.of(customer));
        when(productRepository.findById(8L)).thenReturn(Optional.of(bow));

        CsrfHeader csrf = fetchCsrf(null);

        MvcResult cartResult = mockMvc.perform(post("/api/cart/items")
                        .session(csrf.session())
                        .header(csrf.headerName(), csrf.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "productId": 8,
                                  "quantity": 3
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andReturn();

        MockHttpSession session = (MockHttpSession) cartResult.getRequest().getSession(false);
        assertNotNull(session);
        String oldSessionId = session.getId();

        MvcResult loginResult = mockMvc.perform(post("/api/auth/login")
                        .session(session)
                        .header(csrf.headerName(), csrf.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "bob@example.com",
                                  "password": "BobPass!123"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.roles", contains("CUSTOMER")))
                .andReturn();

        MockHttpSession rotatedSession = (MockHttpSession) loginResult.getRequest().getSession(false);
        assertNotNull(rotatedSession);
        assertNotEquals(oldSessionId, rotatedSession.getId());
        assertFalse(rotatedSession.isInvalid());

        mockMvc.perform(get("/api/cart").session(rotatedSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(8))
                .andExpect(jsonPath("$.items[0].quantity").value(3));

        mockMvc.perform(get("/api/auth/me").session(rotatedSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("bob@example.com"))
                .andExpect(jsonPath("$.roles", contains("CUSTOMER")));
    }

    @Test
    void ownerLoginRotatesSessionIdPreservesCartAndLogoutClearsSession() throws Exception {
        User owner = buildUser(1L, "Whimsy Owner", OwnerRoleHelper.OWNER_EMAIL, "OwnerPass!123", "OWNER");
        Product clip = buildProduct(9L, "Satin Ribbon", 10);
        when(userRepository.findByEmail(OwnerRoleHelper.OWNER_EMAIL)).thenReturn(Optional.of(owner));
        when(userRepository.findById(1L)).thenReturn(Optional.of(owner));
        when(productRepository.findById(9L)).thenReturn(Optional.of(clip));

        CsrfHeader csrf = fetchCsrf(null);

        MvcResult cartResult = mockMvc.perform(post("/api/cart/items")
                        .session(csrf.session())
                        .header(csrf.headerName(), csrf.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "productId": 9,
                                  "quantity": 1
                                }
                                """))
                .andExpect(status().isOk())
                .andReturn();

        MockHttpSession session = (MockHttpSession) cartResult.getRequest().getSession(false);
        assertNotNull(session);
        String oldSessionId = session.getId();

        MvcResult loginResult = mockMvc.perform(post("/api/auth/owner-login")
                        .session(session)
                        .header(csrf.headerName(), csrf.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "shopwithwhimsy@gmail.com",
                                  "password": "OwnerPass!123"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.roles", contains("OWNER")))
                .andReturn();

        MockHttpSession rotatedSession = (MockHttpSession) loginResult.getRequest().getSession(false);
        assertNotNull(rotatedSession);
        assertNotEquals(oldSessionId, rotatedSession.getId());

        mockMvc.perform(get("/api/cart").session(rotatedSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(9));

        mockMvc.perform(get("/api/auth/me").session(rotatedSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roles", contains("OWNER")));

        mockMvc.perform(post("/api/auth/logout")
                        .session(rotatedSession)
                        .header(csrf.headerName(), csrf.token()))
                .andExpect(status().isOk());

        assertTrue(rotatedSession.isInvalid());
    }

    @Test
    void missingOrInvalidCsrfTokenReturnsDistinctCsrfInvalidCode() throws Exception {
        CsrfHeader csrf = fetchCsrf(null);

        mockMvc.perform(post("/api/cart/items")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "productId": 7,
                                  "quantity": 1
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));

        mockMvc.perform(post("/api/cart/items")
                        .session(csrf.session())
                        .header(csrf.headerName(), "invalid-token-value")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "productId": 7,
                                  "quantity": 1
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));

        mockMvc.perform(post("/api/auth/login")
                        .session(csrf.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "bob@example.com",
                                  "password": "BobPass!123"
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));

        mockMvc.perform(post("/api/products")
                        .session(csrf.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "No CSRF Bow",
                                  "price": 99,
                                  "stock": 5
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));
    }
}
