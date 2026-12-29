package com.mcmp.costbe.config.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcmp.costbe.alarm.AlertProxyController;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class BackEndSecurityTest {

    private static KeyPair rsaKeyPair;
    private static HttpServer jwksServer;
    private static HttpServer mockAlarmServer;
    private static String jwksUrl;
    private static String mockAlarmUrl;
    private static final AtomicReference<String> receivedApiKey = new AtomicReference<>();

    private BackEndAuthFilter filter;
    private MockMvc proxyMvc;

    @BeforeAll
    static void startMockServers() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        rsaKeyPair = gen.generateKeyPair();

        RSAPublicKey pub = (RSAPublicKey) rsaKeyPair.getPublic();
        String jwksJson =
                "{\"keys\":[{\"kty\":\"RSA\",\"use\":\"sig\",\"kid\":\"be-key-1\",\"alg\":\"RS256\",\"n\":\""
                        + base64UrlUnsigned(pub.getModulus())
                        + "\",\"e\":\""
                        + base64UrlUnsigned(pub.getPublicExponent())
                        + "\"}]}";

        jwksServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        jwksServer.createContext(
                "/api/auth/certs",
                exchange -> {
                    byte[] body = jwksJson.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(body);
                    }
                });
        jwksServer.start();
        jwksUrl = "http://127.0.0.1:" + jwksServer.getAddress().getPort() + "/api/auth/certs";

        mockAlarmServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockAlarmServer.createContext(
                "/api/costopti/alert/getMailInfo",
                exchange -> {
                    receivedApiKey.set(exchange.getRequestHeaders().getFirst("X-Alarm-Api-Key"));
                    byte[] body =
                            "{\"status\":\"OK\",\"data\":{\"username\":\"a@b.com\",\"password\":null,\"passwordConfigured\":true}}"
                                    .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(body);
                    }
                });
        mockAlarmServer.start();
        mockAlarmUrl = "http://127.0.0.1:" + mockAlarmServer.getAddress().getPort();
    }

    @AfterAll
    static void stopMockServers() {
        if (jwksServer != null) {
            jwksServer.stop(0);
        }
        if (mockAlarmServer != null) {
            mockAlarmServer.stop(0);
        }
    }

    @BeforeEach
    void setUp() {
        receivedApiKey.set(null);

        BackEndAuthProperties props = new BackEndAuthProperties();
        props.setEnabled(true);
        props.setUsername("costbe-admin");
        props.setPassword("costbe-secret");
        props.setIamCertsUrl(jwksUrl);
        JwksJwtVerifier verifier = new JwksJwtVerifier(props, new ObjectMapper());
        filter = new BackEndAuthFilter(props, verifier);

        AlertProxyController proxyController = new AlertProxyController();
        ReflectionTestUtils.setField(proxyController, "alarmServiceUrl", mockAlarmUrl);
        ReflectionTestUtils.setField(proxyController, "alarmServiceApiKey", "proxy-shared-key");

        proxyMvc = MockMvcBuilders.standaloneSetup(proxyController).addFilters(filter).build();
    }

    @Test
    @DisplayName("Unauthenticated requests to BackEnd APIs (including /alert proxy) return 401")
    void unauthenticatedRequestsRejected() throws Exception {
        proxyMvc.perform(
                        get("/api/costopti/be/alert/getMailInfo")
                                .header(HttpHeaders.ORIGIN, "https://console.example.com"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "https://console.example.com"));

        MockHttpServletRequest changeReadyz =
                new MockHttpServletRequest("POST", "/api/costopti/be/change/readyz");
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(changeReadyz, res, chain);
        assertEquals(401, res.getStatus());
        assertNull(chain.getRequest());
    }

    @Test
    @DisplayName("GET /api/costopti/be/readyz and OPTIONS preflight are exempt from auth")
    void readyzAndOptionsExempt() throws Exception {
        MockHttpServletRequest readyz = new MockHttpServletRequest("GET", "/api/costopti/be/readyz");
        MockHttpServletResponse readyzRes = new MockHttpServletResponse();
        MockFilterChain readyzChain = new MockFilterChain();
        filter.doFilter(readyz, readyzRes, readyzChain);
        assertEquals(200, readyzRes.getStatus());
        assertNotNull(readyzChain.getRequest());

        MockHttpServletRequest options =
                new MockHttpServletRequest("OPTIONS", "/api/costopti/be/alert/getMailInfo");
        MockHttpServletResponse optRes = new MockHttpServletResponse();
        MockFilterChain optChain = new MockFilterChain();
        filter.doFilter(options, optRes, optChain);
        assertEquals(200, optRes.getStatus());
        assertNotNull(optChain.getRequest());
    }

    @Test
    @DisplayName("Authenticated proxy request forwards X-Alarm-Api-Key and blocks disallowed paths")
    void authenticatedProxyAllowlistAndHeaderInjection() throws Exception {
        String jwt =
                signRs256Jwt(
                        "be-key-1",
                        "{\"sub\":\"mcmp-user\",\"exp\":"
                                + (Instant.now().getEpochSecond() + 300)
                                + "}");

        // Allowed path succeeds with valid RS256 Bearer JWT and forwards X-Alarm-Api-Key
        proxyMvc.perform(
                        get("/api/costopti/be/alert/getMailInfo")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.username").value("a@b.com"));
        assertEquals("proxy-shared-key", receivedApiKey.get());

        // Disallowed debug path /test is blocked by allowlist (403)
        proxyMvc.perform(
                        post("/api/costopti/be/alert/test")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt))
                .andExpect(status().isForbidden());

        // Basic Auth also works for internal service callers
        String basic =
                "Basic "
                        + Base64.getEncoder()
                                .encodeToString("costbe-admin:costbe-secret".getBytes(StandardCharsets.UTF_8));
        proxyMvc.perform(
                        get("/api/costopti/be/alert/getMailInfo")
                                .header(HttpHeaders.AUTHORIZATION, basic))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("Expired or alg=none JWT is rejected with 401")
    void invalidJwtRejected() throws Exception {
        String expired =
                signRs256Jwt(
                        "be-key-1",
                        "{\"sub\":\"mcmp-user\",\"exp\":"
                                + (Instant.now().getEpochSecond() - 120)
                                + "}");
        proxyMvc.perform(
                        get("/api/costopti/be/alert/getMailInfo")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + expired))
                .andExpect(status().isUnauthorized());

        String noneHeader =
                Base64.getUrlEncoder()
                        .withoutPadding()
                        .encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));
        String payload =
                Base64.getUrlEncoder()
                        .withoutPadding()
                        .encodeToString(
                                ("{\"sub\":\"x\",\"exp\":" + (Instant.now().getEpochSecond() + 300) + "}")
                                        .getBytes(StandardCharsets.UTF_8));
        proxyMvc.perform(
                        get("/api/costopti/be/alert/getMailInfo")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + noneHeader + "." + payload + "."))
                .andExpect(status().isUnauthorized());
    }

    private static String signRs256Jwt(String kid, String payloadJson) throws Exception {
        String headerJson = "{\"alg\":\"RS256\",\"typ\":\"JWT\",\"kid\":\"" + kid + "\"}";
        Base64.Encoder enc = Base64.getUrlEncoder().withoutPadding();
        String h = enc.encodeToString(headerJson.getBytes(StandardCharsets.UTF_8));
        String p = enc.encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));
        String signingInput = h + "." + p;
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(rsaKeyPair.getPrivate());
        sig.update(signingInput.getBytes(StandardCharsets.US_ASCII));
        return signingInput + "." + enc.encodeToString(sig.sign());
    }

    private static String base64UrlUnsigned(BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            byte[] trimmed = new byte[bytes.length - 1];
            System.arraycopy(bytes, 1, trimmed, 0, trimmed.length);
            bytes = trimmed;
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
