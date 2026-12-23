package com.whimsy.backend.controller;

import com.whimsy.backend.entity.User;
import com.whimsy.backend.repository.UserRepository;
import com.whimsy.backend.security.OwnerRoleHelper;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.Optional;

@RestController
@RequestMapping("/api/user")
public class UserController {

    private final UserRepository userRepository;

    public UserController(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @PutMapping("/profile")
    public ResponseEntity<?> updateProfile(
            @RequestBody Map<String, Object> data,
            HttpSession session) {

        Object userId = session.getAttribute("userId");

        if (!(userId instanceof Long)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                "message", "Please sign in."
            ));
        }

        Optional<User> optionalUser = userRepository.findById((Long) userId);

        if (optionalUser.isEmpty()) {
            session.invalidate();
            SecurityContextHolder.clearContext();
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                "message", "Please sign in again."
            ));
        }

        User user = optionalUser.get();

        Object emailValue = data.get("email");
        if (emailValue != null && !emailValue.toString().isBlank()) {
            String requestedEmail = OwnerRoleHelper.normalizeEmail(emailValue.toString());
            String signedInEmail = OwnerRoleHelper.normalizeEmail(user.getEmail());
            if (!requestedEmail.equals(signedInEmail)) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "message", "You can only update your own profile."
                ));
            }
        }

        if (data.get("name") instanceof String name && !name.isBlank()) {
            user.setName(name.trim());
        }

        if (data.get("phone") instanceof String phone) {
            user.setPhone(phone.trim());
        }

        User savedUser = userRepository.save(user);

        return ResponseEntity.ok(Map.of(
            "id", savedUser.getId(),
            "name", savedUser.getName() == null ? "" : savedUser.getName(),
            "email", savedUser.getEmail(),
            "phone", savedUser.getPhone() == null ? "" : savedUser.getPhone(),
            "roles", OwnerRoleHelper.effectiveRoles(savedUser),
            "message", "Profile updated successfully."
        ));
    }
}
