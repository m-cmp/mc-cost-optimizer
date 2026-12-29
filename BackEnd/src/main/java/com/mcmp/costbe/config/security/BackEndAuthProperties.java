package com.mcmp.costbe.config.security;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "costbe.auth")
public class BackEndAuthProperties {

    private boolean enabled = true;

    private String username = "default";

    private String password = "default";

    private String iamCertsUrl = "";

    private long jwksCacheTtlSeconds = 300;

    private int jwksConnectTimeoutMs = 3000;

    private int jwksReadTimeoutMs = 3000;
}
