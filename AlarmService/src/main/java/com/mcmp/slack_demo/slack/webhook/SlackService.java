package com.mcmp.slack_demo.slack.webhook;

import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.util.Map;

@Service
public class SlackService {

    private static final String ALLOWED_SLACK_WEBHOOK_HOST = "hooks.slack.com";

    private final RestTemplate restTemplate;

    public SlackService() {
        this.restTemplate = new RestTemplate();
    }

    public void sendSlackNotification(String webhookUrl, String message, String linkUrl, String linkText) {
        URI targetUri = validateSlackWebhookUrl(webhookUrl);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);

        String text = message != null ? message : "";
        if (linkUrl != null && !linkUrl.isEmpty() && linkText != null && !linkText.isEmpty()) {
            text = text + " <" + linkUrl + "|" + linkText + ">";
        }

        HttpEntity<Map<String, String>> request = new HttpEntity<>(Map.of("text", text), headers);
        restTemplate.postForObject(targetUri, request, String.class);
    }

    static URI validateSlackWebhookUrl(String webhookUrl) {
        if (webhookUrl == null || webhookUrl.isBlank()) {
            throw new IllegalArgumentException("Webhook URL must not be empty");
        }
        URI uri = URI.create(webhookUrl.trim());
        if (!"https".equalsIgnoreCase(uri.getScheme())
                || !ALLOWED_SLACK_WEBHOOK_HOST.equalsIgnoreCase(uri.getHost())
                || uri.getPath() == null
                || !uri.getPath().startsWith("/services/")) {
            throw new IllegalArgumentException(
                    "Invalid Slack webhook URL: only https://hooks.slack.com/services/... is permitted");
        }
        return uri;
    }
}
