package com.whimsy.backend;

import com.whimsy.backend.repository.UserRepository;
import com.whimsy.backend.security.OwnerRoleHelper;
import com.whimsy.backend.security.SessionRoleFilter;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.security.web.csrf.XorCsrfTokenRequestAttributeHandler;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            UserRepository userRepository) throws Exception {

        http
            .cors(cors -> cors.configurationSource(corsConfigurationSource()))
            .csrf(csrf -> csrf
                .csrfTokenRepository(new HttpSessionCsrfTokenRepository())
                .csrfTokenRequestHandler(new XorCsrfTokenRequestAttributeHandler())
                .ignoringRequestMatchers("/api/webhooks/razorpay")
            )
            .addFilterBefore(
                new SessionRoleFilter(userRepository),
                UsernamePasswordAuthenticationFilter.class)
            .exceptionHandling(ex -> ex
                .authenticationEntryPoint((request, response, authException) -> {
                    response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                    response.setContentType("application/json");
                    response.getWriter().write("{\"message\":\"Please sign in.\"}");
                })
                .accessDeniedHandler((request, response, accessDeniedException) -> {
                    response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                    response.setContentType("application/json");
                    if (accessDeniedException instanceof CsrfException) {
                        response.getWriter().write(
                            "{\"code\":\"CSRF_INVALID\",\"message\":\"Invalid or missing security token. Please try again.\"}");
                    } else {
                        response.getWriter().write(
                            "{\"code\":\"ACCESS_DENIED\",\"message\":\"Owner access required.\"}");
                    }
                })
            )
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                .requestMatchers("/", "/api/health").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/webhooks/razorpay").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/csrf").permitAll()
                .requestMatchers(
                    "/api/auth/register",
                    "/api/auth/login",
                    "/api/auth/owner-login",
                    "/api/auth/logout",
                    "/api/auth/me"
                ).permitAll()
                .requestMatchers("/api/cart", "/api/cart/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/products", "/api/products/**").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/products", "/api/products/**")
                    .hasRole(OwnerRoleHelper.ROLE_OWNER)
                .requestMatchers(HttpMethod.PUT, "/api/products/**")
                    .hasRole(OwnerRoleHelper.ROLE_OWNER)
                .requestMatchers(HttpMethod.PATCH, "/api/products/**")
                    .hasRole(OwnerRoleHelper.ROLE_OWNER)
                .requestMatchers(HttpMethod.DELETE, "/api/products/**")
                    .hasRole(OwnerRoleHelper.ROLE_OWNER)
                .requestMatchers("/api/admin/**")
                    .hasRole(OwnerRoleHelper.ROLE_OWNER)
                .requestMatchers("/api/orders", "/api/orders/**").permitAll()
                .requestMatchers("/api/user/**").authenticated()
                .anyRequest().authenticated()
            )
            .httpBasic(basic -> basic.disable())
            .formLogin(form -> form.disable());

        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();

        configuration.setAllowedOrigins(List.of(
            "http://localhost:5173",
            "http://127.0.0.1:5173",
            "http://localhost:8081",
            "https://whimsy-frontend-beta.vercel.app",
            "https://shopwithwhimsy.vercel.app"
        ));

        configuration.setAllowedMethods(List.of(
            "GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"
        ));

        configuration.setAllowedHeaders(List.of("*"));
        configuration.setAllowCredentials(true);

        UrlBasedCorsConfigurationSource source =
            new UrlBasedCorsConfigurationSource();

        source.registerCorsConfiguration("/**", configuration);
        return source;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
