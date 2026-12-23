package com.whimsy.backend.security;

import com.whimsy.backend.entity.User;
import com.whimsy.backend.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * Provisions the single reserved OWNER account once on startup using
 * OWNER_INITIAL_PASSWORD if the account does not already exist.
 */
@Component
public class OwnerProvisioner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(OwnerProvisioner.class);

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final Environment environment;

    public OwnerProvisioner(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            Environment environment) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.environment = environment;
    }

    @Override
    public void run(ApplicationArguments args) {
        Optional<User> existing = userRepository.findByEmail(OwnerRoleHelper.OWNER_EMAIL);

        if (existing.isPresent()) {
            User owner = existing.get();
            if (owner.getRole() == null || owner.getRole().isBlank()) {
                owner.setRole(OwnerRoleHelper.ROLE_OWNER);
                userRepository.save(owner);
            }
            return;
        }

        String initialPassword = environment.getProperty("OWNER_INITIAL_PASSWORD");
        if (initialPassword == null || initialPassword.isBlank()) {
            log.info("Owner account not provisioned: OWNER_INITIAL_PASSWORD is not set.");
            return;
        }

        User owner = new User();
        owner.setName("Whimsy Owner");
        owner.setEmail(OwnerRoleHelper.OWNER_EMAIL);
        owner.setRole(OwnerRoleHelper.ROLE_OWNER);
        owner.setPassword(passwordEncoder.encode(initialPassword));

        userRepository.save(owner);
        log.info("Provisioned owner account for {}", OwnerRoleHelper.OWNER_EMAIL);
    }
}
