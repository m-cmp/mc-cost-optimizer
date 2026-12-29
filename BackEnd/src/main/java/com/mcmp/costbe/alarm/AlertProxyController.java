package com.mcmp.costbe.alarm;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.DefaultResponseErrorHandler;
import org.springframework.web.client.RestTemplate;

import javax.servlet.http.HttpServletRequest;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/**
 * 알람 서비스(AlarmService, 내부 :9000) 로 향하는 요청을 BE(:9090) 가 서버사이드로 대신 호출하는 리버스 프록시.
 *
 * 허용된 알람 API 경로만 화이트리스트로 중계하며, 내부 AlarmService 인증 헤더(X-Alarm-Api-Key)를 첨부한다.
 */
@RestController
@RequestMapping("/api/costopti/be/alert")
@Slf4j
public class AlertProxyController {

    private static final String PROXY_PREFIX = "/api/costopti/be/alert";
    private static final String ALARM_BASE_PATH = "/api/costopti/alert";
    private static final String ALARM_API_KEY_HEADER = "X-Alarm-Api-Key";

    private static final Set<String> ALLOWED_SUBPATHS =
            Set.of(
                    "/sendAlertMail",
                    "/insertMailInfo",
                    "/getMailInfo",
                    "/sendSlackAC",
                    "/insertSlackToken",
                    "/getSlackIF",
                    "/healthcheck");

    @Value("${costopti.alarmservice.url}")
    private String alarmServiceUrl;

    @Value("${costopti.alarmservice.api-key:${ALARM_API_KEY:mcmp-alarm-internal-key}}")
    private String alarmServiceApiKey;

    private final RestTemplate restTemplate;

    public AlertProxyController() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(20000);
        this.restTemplate = new RestTemplate(factory);
        this.restTemplate.setErrorHandler(new DefaultResponseErrorHandler() {
            @Override
            public boolean hasError(ClientHttpResponse response) {
                return false;
            }
        });
    }

    @RequestMapping("/**")
    public ResponseEntity<byte[]> proxy(HttpServletRequest request,
                                        @RequestBody(required = false) byte[] body) {
        String requestUri = request.getRequestURI();
        if (requestUri == null || !requestUri.startsWith(PROXY_PREFIX)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        String subPath = requestUri.substring(PROXY_PREFIX.length());
        if (!ALLOWED_SUBPATHS.contains(subPath)) {
            log.warn("[AlertProxy] blocked disallowed proxy subpath: {}", subPath);
            return new ResponseEntity<>(
                    "{\"status\":\"ERROR\",\"message\":\"Disallowed alert proxy path\"}"
                            .getBytes(StandardCharsets.UTF_8),
                    HttpStatus.FORBIDDEN);
        }

        String query = request.getQueryString();
        String targetUrl = alarmServiceUrl + ALARM_BASE_PATH + subPath
                + (query != null ? "?" + query : "");

        HttpHeaders headers = new HttpHeaders();
        String contentType = request.getContentType();
        if (contentType != null) {
            headers.set(HttpHeaders.CONTENT_TYPE, contentType);
        }
        String accept = request.getHeader(HttpHeaders.ACCEPT);
        if (accept != null) {
            headers.set(HttpHeaders.ACCEPT, accept);
        }
        if (alarmServiceApiKey != null && !alarmServiceApiKey.isBlank()) {
            headers.set(ALARM_API_KEY_HEADER, alarmServiceApiKey);
        }

        HttpMethod method = HttpMethod.valueOf(request.getMethod());
        HttpEntity<byte[]> entity = new HttpEntity<>(body, headers);

        try {
            ResponseEntity<byte[]> upstream =
                    restTemplate.exchange(URI.create(targetUrl), method, entity, byte[].class);

            HttpHeaders respHeaders = new HttpHeaders();
            MediaType respContentType = upstream.getHeaders().getContentType();
            if (respContentType != null) {
                respHeaders.setContentType(respContentType);
            }
            return new ResponseEntity<>(upstream.getBody(), respHeaders, upstream.getStatusCode());
        } catch (Exception e) {
            log.error("[AlertProxy] failed to proxy {} {} -> {}", method, subPath, e.getMessage());
            return new ResponseEntity<>(
                    ("Alarm service proxy error: " + e.getMessage()).getBytes(StandardCharsets.UTF_8),
                    HttpStatus.BAD_GATEWAY);
        }
    }
}
