package com.mcmp.slack_demo.slack.api_client;

import com.mcmp.slack_demo.common.model.costOpti.CostOptiAlarmReqModel;
import com.mcmp.slack_demo.common.service.CommonService;
import com.mcmp.slack_demo.slack.encryto.TokenService;
import com.mcmp.slack_demo.slack.model.SendSlackFormModel;
import com.slack.api.Slack;
import com.slack.api.methods.SlackApiException;
import com.slack.api.methods.request.chat.ChatPostMessageRequest;
import com.slack.api.methods.response.chat.ChatPostMessageResponse;
import com.slack.api.model.Attachment;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import lombok.extern.slf4j.Slf4j;

import javax.naming.AuthenticationException;
import java.io.IOException;
import java.time.ZonedDateTime;
import java.util.Collections;
import java.util.Map;

@Service
@Slf4j
public class SlackACService {
    private final TokenService tokenService;

    @Autowired
    public SlackACService(TokenService tokenService) {
        this.tokenService = tokenService;
    }
    @Autowired
    private CommonService commonService;

    public void sendSlack(CostOptiAlarmReqModel costOptiAlarmReqModel) throws SlackApiException, IOException {
        SendSlackFormModel slackFormModel = new SendSlackFormModel();
        BeanUtils.copyProperties(costOptiAlarmReqModel, slackFormModel);
        slackFormModel.setOccure_time(ZonedDateTime.now().toLocalDateTime());
        slackFormModel.setAlarm_impl("slack");

        try {
            int checkDuplicateMail = commonService.getSlackDuplicate(slackFormModel);
            if (checkDuplicateMail >= 1) {
                log.info("############Send OptiAlertSlack Duplicate : {} - {} - {}############",
                        slackFormModel.getEvent_type(), slackFormModel.getResource_id(),
                        (slackFormModel.getAccount_id() != null ? slackFormModel.getAccount_id() : slackFormModel.getProject_cd()));
                return;
            }
        } catch (Exception e) {
            log.warn("슬랙 중복 체크 실패 - 중복 아님으로 간주하고 진행 (resource_id: {}, cause: {})",
                    slackFormModel.getResource_id(), e.getMessage());
        }

        Slack slack = Slack.getInstance();
        String message = "[MCMP-Notice] Cost Alarm occurred";
        switch (costOptiAlarmReqModel.getEvent_type()){
            case "Unused":
                slackFormModel.setTitle("[MCMP-Notice] Cost Alarm occurred : Caution Unused Resources");
                message = "MCMP Cost has detected a caution-level unused resource alarm." +
                        "\n\n" +
                        "CSP : " + slackFormModel.getCsp_type() + "\n" +
                        "Resource ID : " + slackFormModel.getResource_id() + "\n" +
                        "Resource Type : " + slackFormModel.getResource_type() + "\n" +
                        "This resource is suspected to be unused.";
                break;
            case "Abnormal":
                slackFormModel.setTitle("[MCMP-Notice] Cost Alarm occurred : Warning Abnormal Cost");
                message = "MCMP Cost has detected an abnormal cost warning alarm." +
                        "\n\n" +
                        "CSP : " + slackFormModel.getCsp_type() + "\n" +
                        "Product : " + slackFormModel.getResource_type() + "\n" +
                        "Abnormal Cost Rating : " + slackFormModel.getPlan() + "\n" +
                        "An abnormal cost has occurred. " + slackFormModel.getNote();
                break;
            case "Resize":
                slackFormModel.setTitle("[MCMP-Notice] Cost Alarm occurred : Advise Right Size Resources");
                message = "MCMP Cost has detected a resource rightsizing recommendation alarm." +
                        "\n\n" +
                        "CSP : " + slackFormModel.getCsp_type() + "\n" +
                        "Resource ID : " + slackFormModel.getResource_id() + "\n" +
                        "Resource Type : " + slackFormModel.getResource_type() + "\n" +
                        "Recommended Plan : " + slackFormModel.getPlan() + "\n" +
                        slackFormModel.getNote();
                break;
            case "Budget":
                String urgencyLevel = "Caution".equals(slackFormModel.getUrgency()) ? "Caution" : "Critical";
                slackFormModel.setTitle("[MCMP-Notice] Cost Alarm occurred : " +
                        (urgencyLevel.equals("Critical") ? "Critical" : "Caution") + " Budget Usage");
                message = "MCMP Cost has detected a " + urgencyLevel + "-level budget exceeded alarm." +
                        "\n\n" +
                        "CSP : " + slackFormModel.getCsp_type() + "\n" +
                        "Project : " + slackFormModel.getProject_cd() + "\n" +
                        "Budget Usage Rating : " + slackFormModel.getUrgency() + "\n" +
                        slackFormModel.getNote();
                break;
            default:
                log.warn("Unknown event_type: {}", costOptiAlarmReqModel.getEvent_type());
                slackFormModel.setTitle("[MCMP-Notice] Cost Alarm occurred : Unknown Event");
                message = "MCMP Cost has detected an alarm." +
                        "\n\n" +
                        "Event Type : " + costOptiAlarmReqModel.getEvent_type() + "\n" +
                        "CSP : " + slackFormModel.getCsp_type() + "\n" +
                        slackFormModel.getNote();
                break;
        }
        try {
            Map<String, String> result = tokenService.retrieveToken("mcmp-user");
            if (result == null || isBlank(result.get("token")) || isBlank(result.get("channel"))) {
                log.warn("Slack 토큰 미등록 - 슬랙 발송 스킵 (resource_id: {})", costOptiAlarmReqModel.getResource_id());
                commonService.insertSlackHistory(slackFormModel);
                return;
            }

            Attachment attachment = Attachment.builder()
                    .title(slackFormModel.getTitle())
                    .text(message)
                    .color("#36a64f")
                    .fallback(slackFormModel.getTitle())  // fallback 추가 (레거시 필드지만 권장)
                    .build();

            ChatPostMessageRequest request = ChatPostMessageRequest.builder()
                    .channel(result.get("channel"))
                    .text(slackFormModel.getTitle())  // top-level text 추가 (best practice)
                    .attachments(Collections.singletonList(attachment))
                    .build();
            ChatPostMessageResponse response = slack.methods(result.get("token")).chatPostMessage(request);
            if (!response.isOk()) {
                switch (response.getError()) {
                    case "invalid_auth":
                        throw new AuthenticationException("Invalid authentication credentials for Slack.");
                    case "channel_not_found":
                        throw new Exception("The specified channel was not found.");
                    default:
                        throw new Exception("An error occurred with Slack API: " + response.getError());
                }
            }
        } catch (IOException | SlackApiException e) {
            log.warn("############Send Slack Fail - resource_id: {}, cause: {}############",
                    costOptiAlarmReqModel.getResource_id(), e.getMessage());
            throw e;
        } catch (Exception e) {
            log.warn("############Send Slack Fail - resource_id: {}, cause: {}############",
                    costOptiAlarmReqModel.getResource_id(), e.getMessage());
            throw new RuntimeException(e);
        }

        try {
            commonService.insertSlackHistory(slackFormModel);
        } catch (Exception e) {
            log.warn("슬랙 알람 이력 저장 실패 - resource_id: {}, cause: {}",
                    costOptiAlarmReqModel.getResource_id(), e.getMessage());
        }
    }

    public void sendMessage(String userId, String message, String linkUrl, String linkText) throws SlackApiException, IOException {
        Slack slack = Slack.getInstance();
        String fullMessage = message;
        if(message.isEmpty()){
            fullMessage = "Slack Test Message";
        }

        if (linkUrl != null && !linkUrl.isEmpty() && linkText != null && !linkText.isEmpty()) {
            fullMessage += " <" + linkUrl + "|" + linkText + ">";
        }

        try {
            Map<String, String> result = tokenService.retrieveToken(userId);
            if (result == null || isBlank(result.get("token")) || isBlank(result.get("channel"))) {
                throw new IllegalStateException("Slack token is not registered.");
            }

            ChatPostMessageRequest request = ChatPostMessageRequest.builder()
                    .channel(result.get("channel"))
                    .text(fullMessage)
                    .build();
            ChatPostMessageResponse response = slack.methods(result.get("token")).chatPostMessage(request);
            if (!response.isOk()) {
                switch (response.getError()) {
                    case "invalid_auth":
                        throw new AuthenticationException("Invalid authentication credentials for Slack.");
                    case "channel_not_found":
                        throw new Exception("The specified channel was not found.");
                    default:
                        throw new Exception("An error occurred with Slack API: " + response.getError());
                }
            }
        } catch (IOException | SlackApiException e) {
            e.printStackTrace();
            throw e;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public Map<String, String> getSlackToken(String userId) throws Exception {
        return tokenService.retrieveToken(userId);
    }

    public Map<String, String> getMaskedSlackToken(String userId) throws Exception {
        return tokenService.retrieveMaskedToken(userId);
    }

    private boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
