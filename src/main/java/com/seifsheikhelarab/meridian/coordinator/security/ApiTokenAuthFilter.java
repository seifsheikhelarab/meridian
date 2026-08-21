package com.seifsheikhelarab.meridian.coordinator.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * P1 bearer-token guard (prod-readiness-plan.md): requests carrying
 * {@code Authorization: Bearer <meridian.api.token>} are authenticated; everything else stays
 * anonymous and the chain's {@code authenticated()} rule rejects it with 401. An empty token
 * disables authentication for local dev — loudly, and never under the {@code prod} profile
 * (see {@link SecurityConfig}). Comparison is constant-time so the token can't be probed
 * byte-by-byte. Constructed by {@link SecurityConfig}, NOT a bean — otherwise Boot would also
 * register it as a standalone servlet filter, running it twice per request.
 */
public class ApiTokenAuthFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(ApiTokenAuthFilter.class);
    private static final String BEARER_PREFIX = "Bearer ";

    private final String token;

    public ApiTokenAuthFilter(String token) {
        this.token = token == null ? "" : token;
        if (this.token.isBlank()) {
            log.warn("meridian.api.token is empty — API authentication is DISABLED (dev mode). "
                + "Set MERIDIAN_API_TOKEN before exposing this node.");
        }
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {
        if (token.isBlank()) {
            // Dev mode: no token configured, nothing requires one. SecurityConfig refuses to
            // boot this configuration under the prod profile.
            authenticateAs("dev");
        } else {
            var header = request.getHeader("Authorization");
            if (header != null && header.startsWith(BEARER_PREFIX)
                    && MessageDigest.isEqual(
                        header.substring(BEARER_PREFIX.length()).getBytes(StandardCharsets.UTF_8),
                        token.getBytes(StandardCharsets.UTF_8))) {
                authenticateAs("api-client");
            }
        }
        chain.doFilter(request, response);
    }

    private static void authenticateAs(String principal) {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }
}
