package com.mcmp.slack_demo.mail.model;

import lombok.Data;

@Data
public class MailingInfoModel {
    private String username;
    private String password;
    private Boolean passwordConfigured;
}
