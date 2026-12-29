package com.mcmp.slack_demo.common.security;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "alarm.auth")
public class AlarmAuthProperties {

    public static final String DEFAULT_API_KEY = "mcmp-alarm-internal-key";

    private boolean enabled = true;

    private String apiKey = DEFAULT_API_KEY;

    private String username = "";

    private String password = "";
}
