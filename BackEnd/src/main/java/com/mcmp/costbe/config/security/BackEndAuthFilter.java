package com.mcmp.costbe.config.security;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

/**
 * Enforces API authentication (HTTP Basic Auth and optional mc-iam-manager RS256 Bearer JWT)
 * across mc-cost-optimizer BackEnd (:9090), including the /api/costopti/be/alert/** proxy.
 */
@Slf4j
@RequiredArgsConstructor
public class BackEndAuthFilter extends OncePerRequestFilter {

    private static final String UNAUTHORIZED_BODY =
            "{\"status\":\"ERROR\",\"code\":401,\"message\":\"Unauthorized\"}";

    private final BackEndAuthProperties authProperties;
    private final JwksJwtVerifier jwksJwtVerifier;

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {

        if (!authProperties.isEnabled() || isExempt(request)) {
            filterChain.doFilter(request, response);
            return;
        }

        if (isAuthenticated(request.getHeader(HttpHeaders.AUTHORIZATION))) {
            filterChain.doFilter(request, response);
            return;
        }

        log.warn(
                "Rejected unauthenticated BackEnd request: {} {} from {}",
                request.getMethod(),
                request.getRequestURI(),
                request.getRemoteAddr());

        String origin = request.getHeader(HttpHeaders.ORIGIN);
        if (origin != null && !origin.isBlank()) {
            response.setHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin);
            response.setHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true");
            response.setHeader(HttpHeaders.VARY, HttpHeaders.ORIGIN);
        }

        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"mc-cost-optimizer\", Bearer");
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
        if ("GET".equalsIgnoreCase(request.getMethod()) && path.equals("/api/costopti/be/readyz")) {
            return true;
        }
        return path.equals("/swagger-ui")
                || path.equals("/swagger-ui.html")
                || path.startsWith("/swagger-ui/")
                || path.equals("/api-docs")
                || path.startsWith("/api-docs/")
                || path.equals("/v3/api-docs")
                || path.startsWith("/v3/api-docs/");
    }

    private boolean isAuthenticated(String authHeader) {
        if (authHeader == null || authHeader.isBlank()) {
            return false;
        }
        if (authHeader.regionMatches(true, 0, "Basic ", 0, 6)) {
            return verifyBasicAuth(authHeader.substring(6).trim());
        }
        if (authHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return jwksJwtVerifier.verify(authHeader.substring(7).trim());
        }
        return false;
    }

    private boolean verifyBasicAuth(String encodedCredentials) {
        String expectedUser = authProperties.getUsername();
        String expectedPass = authProperties.getPassword();
        if (expectedUser == null
                || expectedUser.isEmpty()
                || expectedPass == null
                || expectedPass.isEmpty()
                || encodedCredentials.isEmpty()) {
            return false;
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(encodedCredentials);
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
