package com.mcmp.slack_demo.common.security;

import com.mcmp.slack_demo.common.CommonController;
import com.mcmp.slack_demo.mail.MailController;
import com.mcmp.slack_demo.mail.dao.MailingDao;
import com.mcmp.slack_demo.mail.model.MailingInfoModel;
import com.mcmp.slack_demo.mail.service.MailService;
import com.mcmp.slack_demo.slack.api_client.SlackACController;
import com.mcmp.slack_demo.slack.api_client.SlackACService;
import com.mcmp.slack_demo.slack.encryto.TokenDao;
import com.mcmp.slack_demo.slack.encryto.TokenService;
import com.mcmp.slack_demo.slack.webhook.SlackController;
import com.mcmp.slack_demo.slack.webhook.SlackService;
import org.jasypt.encryption.pbe.StandardPBEStringEncryptor;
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

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AlarmSecurityTest {

    private static final String TEST_API_KEY = "unit-test-alarm-api-key-1234";
    private static final String TEST_ENC_KEY = "unit-test-encryption-master-key";

    private AlarmAuthFilter authFilter;
    private SecretCipher secretCipher;
    private MailingDao mailingDao;
    private TokenDao tokenDao;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        AlarmAuthProperties props = new AlarmAuthProperties();
        props.setEnabled(true);
        props.setApiKey(TEST_API_KEY);
        props.setUsername("alarm-user");
        props.setPassword("alarm-pass");
        authFilter = new AlarmAuthFilter(props);

        secretCipher = new SecretCipher(TEST_ENC_KEY, TEST_API_KEY);

        mailingDao = mock(MailingDao.class);
        MailService mailService = new MailService();
        ReflectionTestUtils.setField(mailService, "mailingDao", mailingDao);
        ReflectionTestUtils.setField(mailService, "secretCipher", secretCipher);

        MailController mailController = new MailController();
        ReflectionTestUtils.setField(mailController, "mailService", mailService);

        tokenDao = mock(TokenDao.class);
        TokenService tokenService = new TokenService(tokenDao, secretCipher);
        SlackACService slackACService = new SlackACService(tokenService);
        SlackACController slackACController = new SlackACController(slackACService, tokenService);

        CommonController commonController = new CommonController();
        SlackController slackController = new SlackController(new SlackService());

        mockMvc =
                MockMvcBuilders.standaloneSetup(
                                mailController, slackACController, commonController, slackController)
                        .addFilters(authFilter)
                        .build();
    }

    @Test
    @DisplayName("Unauthenticated requests to all sensitive AlarmService endpoints return 401")
    void unauthenticatedRequestsRejected() throws Exception {
        mockMvc.perform(get("/api/costopti/alert/getMailInfo"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/costopti/alert/getSlackIF").param("userId", "mcmp-user"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(
                        post("/api/costopti/alert/insertMailInfo")
                                .contentType("application/json")
                                .content("{\"username\":\"a@b.com\",\"password\":\"pw\"}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(
                        post("/api/costopti/alert/insertSlackToken")
                                .contentType("application/json")
                                .content("{\"id\":\"u\",\"token\":\"t\",\"channel\":\"c\"}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(
                        post("/send")
                                .param("webhookUrl", "https://hooks.slack.com/services/T/B/X")
                                .param("message", "hi"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Healthcheck is accessible without authentication, but path traversal is blocked")
    void healthcheckExemptAndTraversalBlocked() throws Exception {
        mockMvc.perform(get("/api/costopti/alert/healthcheck"))
                .andExpect(status().isOk())
                .andExpect(content().string("OK"));

        MockHttpServletRequest req =
                new MockHttpServletRequest("GET", "/api/costopti/alert/healthcheck/../getMailInfo");
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        authFilter.doFilter(req, res, chain);
        assertEquals(401, res.getStatus());
        assertNull(chain.getRequest());
    }

    @Test
    @DisplayName("Authenticated getMailInfo never returns plaintext password")
    void getMailInfoRedactsPassword() throws Exception {
        MailingInfoModel stored = new MailingInfoModel();
        stored.setUsername("alerts@example.com");
        stored.setPassword(secretCipher.encrypt("my-super-secret-gmail-app-password"));
        when(mailingDao.getMailingInfo()).thenReturn(stored);

        mockMvc.perform(
                        get("/api/costopti/alert/getMailInfo")
                                .header(AlarmAuthFilter.API_KEY_HEADER, TEST_API_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.Data.username").value("alerts@example.com"))
                .andExpect(jsonPath("$.Data.password").value(nullValue()))
                .andExpect(jsonPath("$.Data.passwordConfigured").value(true))
                .andExpect(content().string(not(containsString("my-super-secret-gmail-app-password"))));
    }

    @Test
    @DisplayName("Authenticated getSlackIF masks OAuth token and never returns plaintext")
    void getSlackIfMasksToken() throws Exception {
        String realToken = "xoxb-1234567890-secret-token-9999";
        when(tokenDao.getEncryptedToken("mcmp-user")).thenReturn(secretCipher.encrypt(realToken));
        when(tokenDao.getEncryptedChannel("mcmp-user")).thenReturn(secretCipher.encrypt("C01234567"));

        mockMvc.perform(
                        get("/api/costopti/alert/getSlackIF")
                                .param("userId", "mcmp-user")
                                .header(AlarmAuthFilter.API_KEY_HEADER, TEST_API_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.Data.channel").value("C01234567"))
                .andExpect(jsonPath("$.Data.token").value("****9999"))
                .andExpect(jsonPath("$.Data.tokenConfigured").value("true"))
                .andExpect(content().string(not(containsString("xoxb-1234567890"))));
    }

    @Test
    @DisplayName("Debug endpoint POST /api/costopti/alert/test is removed (404)")
    void debugTestEndpointRemoved() throws Exception {
        mockMvc.perform(
                        post("/api/costopti/alert/test")
                                .header(AlarmAuthFilter.API_KEY_HEADER, TEST_API_KEY)
                                .param("id", "mcmp-user")
                                .param("token", "xoxb-hijack")
                                .param("channel", "C123"))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("Optional Basic Auth also works on AlarmService when configured")
    void basicAuthWorksWhenConfigured() throws Exception {
        String basic =
                "Basic "
                        + Base64.getEncoder()
                                .encodeToString("alarm-user:alarm-pass".getBytes(StandardCharsets.UTF_8));
        when(mailingDao.getMailingInfo()).thenReturn(null);

        mockMvc.perform(
                        get("/api/costopti/alert/getMailInfo")
                                .header(HttpHeaders.AUTHORIZATION, basic))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("SecretCipher encrypts with AES-256-GCM (v2:) and supports legacy Jasypt/plaintext read")
    void secretCipherRoundTripAndLegacyCompat() {
        String plain = "xoxb-secret-slack-bot-token-value";
        String enc1 = secretCipher.encrypt(plain);
        String enc2 = secretCipher.encrypt(plain);

        assertTrue(enc1.startsWith(SecretCipher.V2_PREFIX));
        assertNotEquals(enc1, enc2, "Random IV must produce distinct ciphertexts");
        assertEquals(plain, secretCipher.decrypt(enc1));
        assertEquals(plain, secretCipher.decrypt(enc2));

        // Legacy Jasypt compatibility
        StandardPBEStringEncryptor legacy = new StandardPBEStringEncryptor();
        legacy.setPassword("mcmp");
        legacy.setAlgorithm("PBEWITHMD5ANDDES");
        String legacyEnc = legacy.encrypt(plain);
        assertEquals(plain, secretCipher.decrypt(legacyEnc));

        // Legacy plaintext mail password compatibility
        assertEquals("legacy-plain-pw", secretCipher.decrypt("legacy-plain-pw"));

        // Tampered v2 ciphertext must fail closed
        assertThrows(
                IllegalStateException.class,
                () -> secretCipher.decrypt(enc1.substring(0, enc1.length() - 2) + "AA"));
    }

    @Test
    @DisplayName("SlackService webhook endpoint rejects non-Slack SSRF URLs")
    void slackWebhookSsrfBlocked() throws Exception {
        mockMvc.perform(
                        post("/send")
                                .header(AlarmAuthFilter.API_KEY_HEADER, TEST_API_KEY)
                                .param("webhookUrl", "http://169.254.169.254/latest/meta-data/")
                                .param("message", "ssrf"))
                .andExpect(status().isBadRequest());
    }
}
