package com.whimsy.backend.security;

import com.whimsy.backend.entity.User;
import com.whimsy.backend.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class OwnerProvisionerTests {

    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    @Test
    void provisionsOwnerWhenMissingAndInitialPasswordIsSet() {
        UserRepository userRepository = mock(UserRepository.class);
        when(userRepository.findByEmail(OwnerRoleHelper.OWNER_EMAIL)).thenReturn(Optional.empty());

        MockEnvironment env = new MockEnvironment()
                .withProperty("OWNER_INITIAL_PASSWORD", "SecretOwnerPass!123");

        OwnerProvisioner provisioner = new OwnerProvisioner(userRepository, passwordEncoder, env);
        provisioner.run(new DefaultApplicationArguments());

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(captor.capture());

        User saved = captor.getValue();
        assertEquals(OwnerRoleHelper.OWNER_EMAIL, saved.getEmail());
        assertEquals(OwnerRoleHelper.ROLE_OWNER, saved.getRole());
        assertNotEquals("SecretOwnerPass!123", saved.getPassword());
        assertTrue(passwordEncoder.matches("SecretOwnerPass!123", saved.getPassword()));
    }

    @Test
    void skipsProvisioningWhenInitialPasswordIsMissing() {
        UserRepository userRepository = mock(UserRepository.class);
        when(userRepository.findByEmail(OwnerRoleHelper.OWNER_EMAIL)).thenReturn(Optional.empty());

        MockEnvironment env = new MockEnvironment();
        OwnerProvisioner provisioner = new OwnerProvisioner(userRepository, passwordEncoder, env);
        provisioner.run(new DefaultApplicationArguments());

        verify(userRepository, never()).save(any());
    }

    @Test
    void doesNotOverwritePasswordWhenOwnerAlreadyExists() {
        User existing = new User();
        existing.setEmail(OwnerRoleHelper.OWNER_EMAIL);
        existing.setRole(OwnerRoleHelper.ROLE_OWNER);
        existing.setPassword(passwordEncoder.encode("ExistingPassword"));

        UserRepository userRepository = mock(UserRepository.class);
        when(userRepository.findByEmail(OwnerRoleHelper.OWNER_EMAIL)).thenReturn(Optional.of(existing));

        MockEnvironment env = new MockEnvironment()
                .withProperty("OWNER_INITIAL_PASSWORD", "DifferentPassword");

        OwnerProvisioner provisioner = new OwnerProvisioner(userRepository, passwordEncoder, env);
        provisioner.run(new DefaultApplicationArguments());

        verify(userRepository, never()).save(any());
        assertTrue(passwordEncoder.matches("ExistingPassword", existing.getPassword()));
    }

    @Test
    void setsOwnerRoleOnLegacyExistingOwnerRecordWithNullRole() {
        User legacyOwner = new User();
        legacyOwner.setEmail(OwnerRoleHelper.OWNER_EMAIL);
        legacyOwner.setRole(null);
        legacyOwner.setPassword(passwordEncoder.encode("ExistingPassword"));

        UserRepository userRepository = mock(UserRepository.class);
        when(userRepository.findByEmail(OwnerRoleHelper.OWNER_EMAIL)).thenReturn(Optional.of(legacyOwner));

        OwnerProvisioner provisioner = new OwnerProvisioner(userRepository, passwordEncoder, new MockEnvironment());
        provisioner.run(new DefaultApplicationArguments());

        verify(userRepository).save(legacyOwner);
        assertEquals(OwnerRoleHelper.ROLE_OWNER, legacyOwner.getRole());
        assertTrue(passwordEncoder.matches("ExistingPassword", legacyOwner.getPassword()));
    }
}
