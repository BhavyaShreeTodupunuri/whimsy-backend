package com.whimsy.backend.security;

import com.whimsy.backend.entity.User;
import com.whimsy.backend.repository.UserRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

/**
 * Bridges HttpSession userId into Spring Security's SecurityContext with
 * server-derived effective roles on every request.
 */
public class SessionRoleFilter extends OncePerRequestFilter {

    private final UserRepository userRepository;

    public SessionRoleFilter(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        HttpSession session = request.getSession(false);

        if (session != null && SecurityContextHolder.getContext().getAuthentication() == null) {
            Object userIdAttr = session.getAttribute("userId");

            if (userIdAttr instanceof Long userId) {
                Optional<User> result = userRepository.findById(userId);

                if (result.isPresent()) {
                    User user = result.get();
                    String role = OwnerRoleHelper.effectiveRole(user);

                    UsernamePasswordAuthenticationToken authentication =
                            new UsernamePasswordAuthenticationToken(
                                    user.getId(),
                                    null,
                                    List.of(new SimpleGrantedAuthority("ROLE_" + role)));
                    authentication.setDetails(
                            new WebAuthenticationDetailsSource().buildDetails(request));

                    SecurityContextHolder.getContext().setAuthentication(authentication);
                } else {
                    session.invalidate();
                }
            }
        }

        filterChain.doFilter(request, response);
    }
}
