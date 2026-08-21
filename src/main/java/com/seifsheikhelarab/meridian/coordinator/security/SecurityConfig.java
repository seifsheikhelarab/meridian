package com.seifsheikhelarab.meridian.coordinator.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import java.util.List;

/**
 * P1 security chain (prod-readiness-plan.md): stateless API, no CSRF surface (no browser
 * sessions), {@code /actuator/health} open for upstream probes, everything else requires the
 * authentication the {@link ApiTokenAuthFilter} establishes. Failures are 401, not redirects.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http, Environment env,
            @Value("${meridian.api.token:}") String apiToken) throws Exception {
        if (apiToken.isBlank() && List.of(env.getActiveProfiles()).contains("prod")) {
            throw new IllegalStateException(
                "meridian.api.token is empty under the prod profile — refusing to start an "
                    + "unauthenticated API. Set MERIDIAN_API_TOKEN.");
        }
        return http
            .csrf(AbstractHttpConfigurer::disable)
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(a -> a
                .requestMatchers("/actuator/health").permitAll()
                .anyRequest().authenticated())
            .exceptionHandling(e -> e.authenticationEntryPoint((req, res, ex) -> res.sendError(401)))
            .addFilterBefore(new ApiTokenAuthFilter(apiToken), UsernamePasswordAuthenticationFilter.class)
            .build();
    }
}
