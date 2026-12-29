package com.mcmp.slack_demo.common.security;

import jakarta.annotation.PostConstruct;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

/**
 * Enforces internal API authentication on all AlarmService endpoints (including /api/costopti/alert/**
 * and /send) using X-Alarm-Api-Key or optional HTTP Basic Auth. Only /api/costopti/alert/healthcheck
 * and CORS preflight OPTIONS are exempt.
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
@RequiredArgsConstructor
public class AlarmAuthFilter extends OncePerRequestFilter {

    public static final String API_KEY_HEADER = "X-Alarm-Api-Key";
    private static final String UNAUTHORIZED_BODY =
            "{\"status\":401,\"message\":\"Unauthorized\"}";

    private final AlarmAuthProperties authProperties;

    @PostConstruct
    void logConfiguration() {
        if (!authProperties.isEnabled()) {
            log.warn("AlarmService API authentication is DISABLED (alarm.auth.enabled=false).");
            return;
        }
        log.info("AlarmService API authentication is ENABLED.");
        if (AlarmAuthProperties.DEFAULT_API_KEY.equals(authProperties.getApiKey())) {
            log.warn(
                    "AlarmService is using the default ALARM_API_KEY. "
                            + "Set a strong random ALARM_API_KEY in production.");
        }
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {

        if (!authProperties.isEnabled() || isExempt(request)) {
            filterChain.doFilter(request, response);
            return;
        }

        if (isValidApiKey(request.getHeader(API_KEY_HEADER))
                || isValidBasicAuth(request.getHeader(HttpHeaders.AUTHORIZATION))) {
            filterChain.doFilter(request, response);
            return;
        }

        log.warn(
                "Rejected unauthenticated AlarmService request: {} {} from {}",
                request.getMethod(),
                request.getRequestURI(),
                request.getRemoteAddr());
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(UNAUTHORIZED_BODY);
    }

    private boolean isExempt(HttpServletRequest request) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String path = request.getRequestURI();
        if (path == null || path.contains("..")) {
            return false;
        }
        return path.equals("/api/costopti/alert/healthcheck");
    }

    private boolean isValidApiKey(String providedKey) {
        String expectedKey = authProperties.getApiKey();
        if (expectedKey == null
                || expectedKey.isBlank()
                || providedKey == null
                || providedKey.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(
                providedKey.getBytes(StandardCharsets.UTF_8),
                expectedKey.getBytes(StandardCharsets.UTF_8));
    }

    private boolean isValidBasicAuth(String authHeader) {
        String expectedUser = authProperties.getUsername();
        String expectedPass = authProperties.getPassword();
        if (expectedUser == null
                || expectedUser.isBlank()
                || expectedPass == null
                || expectedPass.isBlank()
                || authHeader == null
                || !authHeader.regionMatches(true, 0, "Basic ", 0, 6)) {
            return false;
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(authHeader.substring(6).trim());
            String pair = new String(decoded, StandardCharsets.UTF_8);
            int sep = pair.indexOf(':');
            if (sep <= 0) {
                return false;
            }
            String user = pair.substring(0, sep);
            String pass = pair.substring(sep + 1);
            return MessageDigest.isEqual(
                            user.getBytes(StandardCharsets.UTF_8),
                            expectedUser.getBytes(StandardCharsets.UTF_8))
                    && MessageDigest.isEqual(
                            pass.getBytes(StandardCharsets.UTF_8),
                            expectedPass.getBytes(StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
