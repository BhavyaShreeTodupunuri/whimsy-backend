package com.whimsy.backend.controller;

import com.whimsy.backend.entity.User;
import com.whimsy.backend.repository.UserRepository;
import com.whimsy.backend.security.OwnerRoleHelper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.Optional;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    public AuthController(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
    }

    // Register a new customer (never assigns OWNER)
    @PostMapping("/register")
    public ResponseEntity<?> register(@RequestBody User request) {

        if (request.getName() == null || request.getName().isBlank()
                || request.getEmail() == null || request.getEmail().isBlank()
                || request.getPassword() == null || request.getPassword().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "message", "Name, email and password are required."
            ));
        }

        String email = OwnerRoleHelper.normalizeEmail(request.getEmail());

        if (OwnerRoleHelper.isReservedOwnerEmail(email)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "message", "This email is reserved and cannot be registered publicly."
            ));
        }

        if (userRepository.existsByEmail(email)) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                    "message", "An account with this email already exists."
            ));
        }

        User newUser = new User();
        newUser.setName(request.getName().trim());
        newUser.setEmail(email);
        newUser.setPhone(request.getPhone() == null ? null : request.getPhone().trim());
        newUser.setPassword(passwordEncoder.encode(request.getPassword()));
        newUser.setRole(OwnerRoleHelper.ROLE_CUSTOMER);

        User savedUser = userRepository.save(newUser);

        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "id", savedUser.getId(),
                "name", savedUser.getName() == null ? "" : savedUser.getName(),
                "email", savedUser.getEmail(),
                "phone", savedUser.getPhone() == null ? "" : savedUser.getPhone(),
                "roles", OwnerRoleHelper.effectiveRoles(savedUser),
                "message", "Account created successfully."
        ));
    }

    // Log in an existing user and create a server-side session
    @PostMapping("/login")
    public ResponseEntity<?> login(
            @RequestBody User loginRequest,
            HttpServletRequest request) {

        if (loginRequest.getEmail() == null
                || loginRequest.getEmail().isBlank()
                || loginRequest.getPassword() == null
                || loginRequest.getPassword().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "message", "Email and password are required."
            ));
        }

        String email = OwnerRoleHelper.normalizeEmail(loginRequest.getEmail());

        User user = userRepository.findByEmail(email).orElse(null);

        if (user == null
                || !passwordEncoder.matches(
                        loginRequest.getPassword(),
                        user.getPassword())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                    "message", "Invalid email or password."
            ));
        }

        establishSession(user, request);

        return ResponseEntity.ok(Map.of(
                "user", publicUser(user)
        ));
    }

    // Log in strictly as the reserved shop owner
    @PostMapping("/owner-login")
    public ResponseEntity<?> ownerLogin(
            @RequestBody User loginRequest,
            HttpServletRequest request) {

        if (loginRequest.getEmail() == null
                || loginRequest.getEmail().isBlank()
                || loginRequest.getPassword() == null
                || loginRequest.getPassword().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "message", "Email and password are required."
            ));
        }

        String email = OwnerRoleHelper.normalizeEmail(loginRequest.getEmail());

        if (!OwnerRoleHelper.isReservedOwnerEmail(email)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "message", "Owner access is restricted."
            ));
        }

        User owner = userRepository.findByEmail(OwnerRoleHelper.OWNER_EMAIL).orElse(null);

        if (owner == null
                || !passwordEncoder.matches(
                        loginRequest.getPassword(),
                        owner.getPassword())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                    "message", "Invalid email or password."
            ));
        }

        if (!OwnerRoleHelper.ROLE_OWNER.equals(OwnerRoleHelper.effectiveRole(owner))) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "message", "Owner access is restricted."
            ));
        }

        establishSession(owner, request);

        return ResponseEntity.ok(Map.of(
                "user", publicUser(owner)
        ));
    }

    // Return the currently logged-in user
    @GetMapping("/me")
    public ResponseEntity<?> currentUser(HttpSession session) {

        Object userId = session.getAttribute("userId");

        if (!(userId instanceof Long)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                    "message", "Please sign in."
            ));
        }

        Optional<User> result = userRepository.findById((Long) userId);

        if (result.isEmpty()) {
            session.invalidate();
            SecurityContextHolder.clearContext();
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                    "message", "Please sign in again."
            ));
        }

        return ResponseEntity.ok(publicUser(result.get()));
    }

    // Update the logged-in user's name and phone
    @PutMapping("/me")
    public ResponseEntity<?> updateProfile(
            @RequestBody User updates,
            HttpSession session) {

        Object userId = session.getAttribute("userId");

        if (!(userId instanceof Long)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                    "message", "Please sign in."
            ));
        }

        Optional<User> result = userRepository.findById((Long) userId);

        if (result.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                    "message", "Please sign in again."
            ));
        }

        User user = result.get();

        if (updates.getName() != null && !updates.getName().isBlank()) {
            user.setName(updates.getName().trim());
        }

        if (updates.getPhone() != null) {
            user.setPhone(updates.getPhone().trim());
        }

        User savedUser = userRepository.save(user);

        return ResponseEntity.ok(Map.of(
                "user", publicUser(savedUser),
                "message", "Profile updated successfully."
        ));
    }

    // Log out the current user
    @PostMapping("/logout")
    public ResponseEntity<?> logout(HttpSession session) {
        session.invalidate();
        SecurityContextHolder.clearContext();

        return ResponseEntity.ok(Map.of(
                "message", "Logged out successfully."
        ));
    }

    private void establishSession(User user, HttpServletRequest request) {
        HttpSession session = request.getSession(true);
        request.changeSessionId();
        session.setAttribute("userId", user.getId());
        String role = OwnerRoleHelper.effectiveRole(user);
        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                user.getId(),
                null,
                List.of(new SimpleGrantedAuthority("ROLE_" + role)));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    // Never return the password to the frontend
    private Map<String, Object> publicUser(User user) {
        return Map.of(
                "id", user.getId(),
                "name", user.getName() == null ? "" : user.getName(),
                "email", user.getEmail() == null ? "" : user.getEmail(),
                "phone", user.getPhone() == null ? "" : user.getPhone(),
                "roles", OwnerRoleHelper.effectiveRoles(user)
        );
    }
}
