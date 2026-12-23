package com.whimsy.backend.security;

import com.whimsy.backend.entity.User;

import java.util.List;
import java.util.Locale;

/**
 * Centralizes reserved owner email checks and effective role resolution.
 */
public final class OwnerRoleHelper {

    public static final String OWNER_EMAIL = "shopwithwhimsy@gmail.com";
    public static final String ROLE_OWNER = "OWNER";
    public static final String ROLE_CUSTOMER = "CUSTOMER";

    private OwnerRoleHelper() {
    }

    public static String normalizeEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    public static boolean isReservedOwnerEmail(String email) {
        return OWNER_EMAIL.equals(normalizeEmail(email));
    }

    public static String effectiveRole(User user) {
        if (user != null
                && isReservedOwnerEmail(user.getEmail())
                && ROLE_OWNER.equalsIgnoreCase(user.getRole())) {
            return ROLE_OWNER;
        }
        return ROLE_CUSTOMER;
    }

    public static List<String> effectiveRoles(User user) {
        return List.of(effectiveRole(user));
    }
}
